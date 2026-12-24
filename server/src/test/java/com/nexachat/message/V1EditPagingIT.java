package com.nexachat.message;

import com.nexachat.conversation.ConcurrentDatabaseITSupport;
import com.nexachat.message.dto.EditMessageRequest;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.message.dto.SyncRequest;
import com.nexachat.message.dto.SyncResponse;
import com.nexachat.user.entity.User;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.message.service.MessageService;
/** PostgreSQL read budget and full-row hydration for the legacy edit timestamp stream. */
public class V1EditPagingIT extends ConcurrentDatabaseITSupport {
    @Autowired private MessageService messages;
    @Autowired private EntityManagerFactory entityManagerFactory;

    private final Instant since = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MICROS);
    private final Instant createdAt = since.minusSeconds(10);
    private final Instant liveExpiry = since.plusSeconds(600);

    @Test
    public void boundedEditReadUsesOnePageAndWitness() {
        User owner = user("Owner");
        User reader = user("Reader");
        UUID conversation = group(owner, reader);
        List<MessageResponse> edited = edits(owner, conversation, 1, 1, 1, 2, 3, 4, 5, 6, 7, 8);
        SyncRequest.ConversationWatermark watermark = watermark(conversation);

        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean previous = statistics.isStatisticsEnabled();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        try {
            SyncResponse response = sync(reader, since, watermark);
            var delta = response.deltas().getFirst();
            assertThat(delta.editedMessages()).extracting(MessageResponse::id)
                    .containsExactlyInAnyOrderElementsOf(ids(edited.subList(0, 3)));
            assertThat(delta.hasMore()).isTrue();
            assertThat(response.serverTime()).isEqualTo(since.plusSeconds(1));
            assertThat(delta.editedMessages()).extracting(row -> row.id().toString()).isSorted();
            // Check the native projection, including quote hydration and fields
            // which are not needed to compute the timestamp cursor itself.
            for (MessageResponse actual : delta.editedMessages()) {
                MessageResponse expected = edited.stream().filter(row -> row.id().equals(actual.id()))
                        .findFirst().orElseThrow();
                assertThat(actual.conversationId()).isEqualTo(expected.conversationId());
                assertThat(actual.seq()).isEqualTo(expected.seq());
                assertThat(actual.senderId()).isEqualTo(owner.getId());
                assertThat(actual.senderDisplayName()).isEqualTo(expected.senderDisplayName());
                assertThat(actual.type()).isEqualTo("TEXT");
                assertThat(actual.content()).isEqualTo(expected.content());
                assertThat(actual.clientMessageId()).isEqualTo(expected.clientMessageId());
                assertThat(actual.replyToId()).isEqualTo(expected.replyToId());
                if (expected.replyToId() != null) {
                    assertThat(actual.replyTo()).isNotNull();
                    assertThat(actual.replyTo().content()).isEqualTo("edited-0");
                }
                assertThat(actual.mentionAll()).isEqualTo(expected.mentionAll());
                assertThat(actual.changeVersion()).isEqualTo(expected.changeVersion());
                assertThat(actual.generation()).isEqualTo(expected.generation());
                assertThat(actual.createdAt()).isEqualTo(createdAt);
                assertThat(actual.editedAt()).isEqualTo(since.plusSeconds(1));
                assertThat(actual.deletedAt()).isNull();
                assertThat(actual.expiresAt()).isEqualTo(liveExpiry);
            }

            long executions = 0;
            long rows = 0;
            for (String query : statistics.getQueries()) {
                String normalized = query.toLowerCase(Locale.ROOT);
                if (normalized.contains("editedat >") || normalized.contains("edited_at >")) {
                    var queryStatistics = statistics.getQueryStatistics(query);
                    executions += queryStatistics.getExecutionCount();
                    rows += queryStatistics.getExecutionRowCount();
                }
            }
            System.out.printf("V1_EDIT_DB_BUDGET queries=%d rows=%d%n", executions, rows);
            // 3 tied edits and exactly one later witness, not all 10 eligible rows.
            assertThat(List.of(executions, rows)).as("V1 edit DB budget (queries, rows)")
                    .containsExactly(1L, 4L);
        } finally {
            statistics.clear();
            statistics.setStatisticsEnabled(previous);
        }
    }

    @Test
    public void emptyEditPageDoesNotCapTheCursor() {
        User owner = user("Owner");
        User reader = user("Reader");
        UUID conversation = group(owner, reader);
        SyncResponse response = sync(reader, since, watermark(conversation));
        assertThat(response.deltas().getFirst().editedMessages()).isEmpty();
        assertThat(response.deltas().getFirst().hasMore()).isFalse();
        assertThat(response.serverTime()).isAfter(since);
    }

    @Test
    public void allTiedRowsAreReturnedWithoutFalseContinuation() {
        User owner = user("Owner");
        User reader = user("Reader");
        UUID conversation = group(owner, reader);
        List<MessageResponse> edited = edits(owner, conversation, 1, 1, 1, 1);
        SyncResponse response = sync(reader, since, watermark(conversation));
        assertThat(response.deltas().getFirst().editedMessages()).extracting(MessageResponse::id)
                .containsExactlyInAnyOrderElementsOf(ids(edited));
        assertThat(response.deltas().getFirst().hasMore()).isFalse();
        assertThat(response.serverTime()).isAfter(since.plusSeconds(1));
    }

    @Test
    public void sharedCursorDrainsEditsAndRecallsWithoutLeakingExcludedRows() {
        User owner = user("Owner");
        User reader = user("Reader");
        UUID first = group(owner, reader);
        UUID second = group(owner, reader);
        List<MessageResponse> firstEdited = edits(owner, first, 1, 1, 1, 3, 5);
        List<MessageResponse> secondEdited = edits(owner, second, 2, 2, 2, 4, 6);
        UUID preAdmission = edits(owner, first, 1).getFirst().id();
        UUID suppressed = edits(owner, first, 1).getFirst().id();
        UUID expired = edits(owner, first, 1).getFirst().id();
        UUID recalled = edits(owner, first, 1).getFirst().id();
        jdbc.update("UPDATE messages SET created_at=? WHERE id=?",
                Timestamp.from(since.minusSeconds(30)), preAdmission);
        jdbc.update("UPDATE messages SET peer_suppressed=true WHERE id=?", suppressed);
        jdbc.update("UPDATE messages SET expires_at=? WHERE id=?",
                Timestamp.from(since.plusSeconds(2)), expired);
        messages.delete(owner.getId(), first, recalled);
        jdbc.update("UPDATE messages SET deleted_at=? WHERE id=?",
                Timestamp.from(since.plusSeconds(2)), recalled);
        // Force two recall timestamps, earlier than the second conversation's
        // edit boundary, so the same response-wide serverTime still applies.
        UUID recall2 = edits(owner, first, 1).getFirst().id();
        UUID recall3 = edits(owner, first, 1).getFirst().id();
        messages.delete(owner.getId(), first, recall2);
        messages.delete(owner.getId(), first, recall3);
        jdbc.update("UPDATE messages SET deleted_at=? WHERE id=?", Timestamp.from(since.plusSeconds(2)), recall2);
        jdbc.update("UPDATE messages SET deleted_at=? WHERE id=?", Timestamp.from(since.plusSeconds(4)), recall3);

        UUID denied = group(owner, user("Other member"));
        edits(owner, denied, 1, 1, 1, 2);

        SyncRequest.ConversationWatermark firstWatermark = watermark(first);
        SyncRequest.ConversationWatermark secondWatermark = watermark(second);
        SyncRequest.ConversationWatermark deniedWatermark = watermark(denied);
        UUID beyondWatermark = edits(owner, first, 1).getFirst().id();

        Instant cursor = since;
        Set<UUID> firstSeen = new HashSet<>();
        Set<UUID> secondSeen = new HashSet<>();
        Set<UUID> recallsSeen = new HashSet<>();
        boolean more = true;
        for (int page = 0; page < 8 && more; page++) {
            SyncResponse response = sync(reader, cursor, firstWatermark, secondWatermark, deniedWatermark);
            assertThat(response.deltas()).extracting(SyncResponse.ConversationDelta::conversationId)
                    .containsExactly(first, second);
            if (page == 0) {
                assertThat(response.serverTime()).isEqualTo(since.plusSeconds(1));
                assertThat(response.deltas().get(0).editedMessages()).extracting(MessageResponse::id)
                        .containsExactlyInAnyOrderElementsOf(ids(firstEdited.subList(0, 3)));
                assertThat(response.deltas().get(1).editedMessages()).extracting(MessageResponse::id)
                        .containsExactlyInAnyOrderElementsOf(ids(secondEdited.subList(0, 3)));
                assertThat(response.deltas().get(0).deletedMessageIds())
                        .containsExactlyInAnyOrder(recalled, recall2);
            }
            firstSeen.addAll(ids(response.deltas().get(0).editedMessages()));
            secondSeen.addAll(ids(response.deltas().get(1).editedMessages()));
            recallsSeen.addAll(response.deltas().get(0).deletedMessageIds());
            more = response.deltas().stream().anyMatch(SyncResponse.ConversationDelta::hasMore);
            if (more) {
                assertThat(response.serverTime()).isAfter(cursor);
            }
            cursor = response.serverTime();
        }
        assertThat(more).isFalse();
        assertThat(firstSeen).containsExactlyInAnyOrderElementsOf(ids(firstEdited))
                .doesNotContain(preAdmission, suppressed, expired, recalled, recall2, recall3, beyondWatermark);
        assertThat(secondSeen).containsExactlyInAnyOrderElementsOf(ids(secondEdited));
        assertThat(recallsSeen).containsExactlyInAnyOrder(recalled, recall2, recall3);
        // A sender retains their own suppressed edit, but not an expired edit.
        SyncResponse sender = sync(owner, since, firstWatermark);
        assertThat(sender.deltas().getFirst().editedMessages()).extracting(MessageResponse::id)
                .contains(suppressed).doesNotContain(preAdmission, expired, beyondWatermark);
    }

    private List<MessageResponse> edits(User owner, UUID conversation, int... offsets) {
        jdbc.update("UPDATE conversation_members SET joined_at=? WHERE conversation_id=?",
                Timestamp.from(since.minusSeconds(20)), conversation);
        List<MessageResponse> rows = new ArrayList<>();
        for (int i = 0; i < offsets.length; i++) {
            UUID replyToId = rows.isEmpty() ? null : rows.getFirst().id();
            UUID id = messages.send(owner.getId(), conversation,
                    new SendMessageRequest(UUID.randomUUID(), "TEXT", "fixture", replyToId, List.of()))
                    .message().id();
            MessageResponse edited = messages.edit(owner.getId(), conversation, id,
                    new EditMessageRequest("edited-" + i, List.of(), i == 1));
            jdbc.update("UPDATE messages SET created_at=?, edited_at=?, expires_at=? WHERE id=?",
                    Timestamp.from(createdAt), Timestamp.from(since.plusSeconds(offsets[i])),
                    Timestamp.from(liveExpiry), id);
            rows.add(edited);
        }
        return rows;
    }

    private static List<UUID> ids(List<MessageResponse> rows) {
        return rows.stream().map(MessageResponse::id).toList();
    }

    private SyncRequest.ConversationWatermark watermark(UUID conversation) {
        return new SyncRequest.ConversationWatermark(conversation,
                count("SELECT COALESCE(MAX(seq), 0) FROM messages WHERE conversation_id=?", conversation));
    }

    private SyncResponse sync(User user, Instant cursor, SyncRequest.ConversationWatermark... watermarks) {
        return messages.syncDelta(user.getId(), new SyncRequest(List.of(watermarks), 2, cursor));
    }
}
