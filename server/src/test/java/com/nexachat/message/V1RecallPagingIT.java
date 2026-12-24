package com.nexachat.message;

import com.nexachat.conversation.ConcurrentDatabaseITSupport;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.message.dto.SyncRequest;
import com.nexachat.message.dto.SyncResponse;
import com.nexachat.user.entity.User;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.message.service.MessageService;
/** Real PostgreSQL read budget and legacy timestamp-cursor invariants. */
public class V1RecallPagingIT extends ConcurrentDatabaseITSupport {
    @Autowired private MessageService messages;
    @Autowired private EntityManagerFactory entityManagerFactory;

    private final Instant since = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MICROS);

    @Test
    public void boundedRecallReadUsesOnePageAndWitness() {
        User owner = user("Owner");
        User reader = user("Reader");
        UUID conversation = group(owner, reader);
        List<UUID> deleted = recalls(owner, conversation, 1, 1, 1, 2, 3, 4, 5, 6, 7, 8);
        SyncRequest.ConversationWatermark watermark = watermark(conversation);

        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean previous = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        try {
            SyncResponse response = sync(reader, since, watermark);
            assertThat(response.deltas()).hasSize(1);
            assertThat(response.deltas().getFirst().deletedMessageIds())
                    .containsExactlyInAnyOrderElementsOf(deleted.subList(0, 3));
            assertThat(response.deltas().getFirst().hasMore()).isTrue();
            assertThat(response.serverTime()).isEqualTo(since.plusSeconds(1));

            long executions = 0;
            long rows = 0;
            for (String query : statistics.getQueries()) {
                String normalized = query.toLowerCase(Locale.ROOT);
                if (normalized.contains("deletedat >") || normalized.contains("deleted_at >")) {
                    var queryStatistics = statistics.getQueryStatistics(query);
                    executions += queryStatistics.getExecutionCount();
                    rows += queryStatistics.getExecutionRowCount();
                }
            }
            System.out.printf("V1_RECALL_DB_BUDGET queries=%d rows=%d%n", executions, rows);
            // 3 rows tied across the boundary plus exactly one later witness.
            // The original implementation transfers both complete lists of 10.
            assertThat(List.of(executions, rows)).as("V1 recall DB budget (queries, rows)")
                    .containsExactly(1L, 4L);
        } finally {
            statistics.clear();
            statistics.setStatisticsEnabled(previous);
        }
    }

    @Test
    public void emptyRecallPageDoesNotCapTheCursor() {
        User owner = user("Owner");
        User reader = user("Reader");
        UUID conversation = group(owner, reader);
        SyncResponse response = sync(reader, since, watermark(conversation));
        assertThat(response.deltas().getFirst().deletedMessageIds()).isEmpty();
        assertThat(response.deltas().getFirst().hasMore()).isFalse();
        assertThat(response.serverTime()).isAfter(since);
    }

    @Test
    public void allTiedRowsAreReturnedWithoutFalseContinuation() {
        User owner = user("Owner");
        User reader = user("Reader");
        UUID conversation = group(owner, reader);
        List<UUID> deleted = recalls(owner, conversation, 1, 1, 1, 1);
        SyncResponse response = sync(reader, since, watermark(conversation));
        assertThat(response.deltas().getFirst().deletedMessageIds()).containsExactlyInAnyOrderElementsOf(deleted);
        assertThat(response.deltas().getFirst().hasMore()).isFalse();
        assertThat(response.serverTime()).isAfter(since.plusSeconds(1));
    }

    @Test
    public void sharedCursorDrainsBothStreamsWithoutLeakingPreAdmissionOrSuppressedRows() {
        User owner = user("Owner");
        User reader = user("Reader");
        UUID first = group(owner, reader);
        UUID second = group(owner, reader);
        List<UUID> firstDeleted = recalls(owner, first, 1, 1, 1, 3, 5);
        List<UUID> secondDeleted = recalls(owner, second, 2, 2, 2, 4, 6);
        UUID preAdmission = recalls(owner, first, 1).getFirst();
        UUID suppressed = recalls(owner, first, 1).getFirst();
        jdbc.update("UPDATE messages SET created_at=? WHERE id=?",
                Timestamp.from(since.minusSeconds(30)), preAdmission);
        jdbc.update("UPDATE messages SET peer_suppressed=true WHERE id=?", suppressed);
        // Unknown membership must not produce a delta or contribute a cursor.
        UUID denied = group(owner, user("Other member"));
        recalls(owner, denied, 1, 1, 1, 2);

        SyncRequest.ConversationWatermark firstWatermark = watermark(first);
        SyncRequest.ConversationWatermark secondWatermark = watermark(second);
        SyncRequest.ConversationWatermark deniedWatermark = watermark(denied);
        // seq beyond the client's watermark cannot be reported as a recall.
        UUID beyondWatermark = recalls(owner, first, 1).getFirst();

        Instant cursor = since;
        Set<UUID> firstSeen = new HashSet<>();
        Set<UUID> secondSeen = new HashSet<>();
        boolean more = true;
        for (int page = 0; page < 8 && more; page++) {
            SyncResponse response = sync(reader, cursor, firstWatermark, secondWatermark, deniedWatermark);
            assertThat(response.deltas()).extracting(SyncResponse.ConversationDelta::conversationId)
                    .containsExactly(first, second);
            if (page == 0) {
                assertThat(response.serverTime()).isEqualTo(since.plusSeconds(1));
                assertThat(response.deltas().get(0).deletedMessageIds())
                        .containsExactlyInAnyOrderElementsOf(firstDeleted.subList(0, 3));
                assertThat(response.deltas().get(1).deletedMessageIds())
                        .containsExactlyInAnyOrderElementsOf(secondDeleted.subList(0, 3));
            }
            firstSeen.addAll(response.deltas().get(0).deletedMessageIds());
            secondSeen.addAll(response.deltas().get(1).deletedMessageIds());
            more = response.deltas().stream().anyMatch(SyncResponse.ConversationDelta::hasMore);
            if (more) {
                assertThat(response.serverTime()).isAfter(cursor);
            }
            cursor = response.serverTime();
        }
        assertThat(more).isFalse();
        assertThat(firstSeen).containsExactlyInAnyOrderElementsOf(firstDeleted)
                .doesNotContain(preAdmission, suppressed, beyondWatermark);
        assertThat(secondSeen).containsExactlyInAnyOrderElementsOf(secondDeleted);
        // The sender retains visibility of their own peer-suppressed recall.
        SyncResponse sender = sync(owner, since, firstWatermark);
        assertThat(sender.deltas().getFirst().deletedMessageIds())
                .contains(suppressed)
                .doesNotContain(preAdmission, beyondWatermark);
    }

    private List<UUID> recalls(User owner, UUID conversation, int... offsets) {
        jdbc.update("UPDATE conversation_members SET joined_at=? WHERE conversation_id=?",
                Timestamp.from(since.minusSeconds(20)), conversation);
        return java.util.Arrays.stream(offsets).mapToObj(offset -> {
            UUID id = messages.send(owner.getId(), conversation,
                    new SendMessageRequest(UUID.randomUUID(), "TEXT", "fixture", null, List.of()))
                    .message().id();
            messages.delete(owner.getId(), conversation, id);
            jdbc.update("UPDATE messages SET created_at=?, deleted_at=? WHERE id=?",
                    Timestamp.from(since.minusSeconds(10)), Timestamp.from(since.plusSeconds(offset)), id);
            return id;
        }).toList();
    }

    private SyncRequest.ConversationWatermark watermark(UUID conversation) {
        return new SyncRequest.ConversationWatermark(conversation,
                count("SELECT COALESCE(MAX(seq), 0) FROM messages WHERE conversation_id=?", conversation));
    }

    private SyncResponse sync(User user, Instant cursor, SyncRequest.ConversationWatermark... watermarks) {
        return messages.syncDelta(user.getId(), new SyncRequest(List.of(watermarks), 2, cursor));
    }
}
