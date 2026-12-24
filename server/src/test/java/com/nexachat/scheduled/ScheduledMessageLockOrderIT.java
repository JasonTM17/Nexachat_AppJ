package com.nexachat.scheduled;

import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.service.GroupService;
import com.nexachat.conversation.dto.CreateGroupRequest;
import com.nexachat.scheduled.dto.CreateScheduledMessageRequest;
import com.nexachat.scheduled.dto.UpdateScheduledMessageRequest;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.scheduled.scheduler.ScheduledMessageScheduler;
import com.nexachat.scheduled.service.ScheduledMessageService;
/**
 * B-M5 regression: {@code ScheduledMessageDispatchService.sendAndMark} and
 * {@code ScheduledMessageService.update/cancel} must take the canonical
 * {@code users -> conversations -> scheduled_messages} lock order, so a dispatch
 * racing edits/cancels completes without a deadlock and every row ends in one
 * consistent state (never sent twice, never half-updated).
 */
@SpringBootTest
@ActiveProfiles("it")
public class ScheduledMessageLockOrderIT {

    private static final String PHONE_PREFIX = ItPhoneRanges.prefixFor(ScheduledMessageLockOrderIT.class);

    @DynamicPropertySource
    public static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
        registry.add("nexachat.scheduled.enabled", () -> "false");
        registry.add("nexachat.scheduled.claim-lease-seconds", () -> "60");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Autowired
    private UserRepository users;
    @Autowired
    private GroupService groups;
    @Autowired
    private ScheduledMessageService scheduledService;
    @Autowired
    private ScheduledMessageScheduler scheduler;
    @Autowired
    private JdbcTemplate jdbc;

    private final AtomicInteger phones = new AtomicInteger();

    @BeforeEach
    public void cleanFixtures() {
        // Conversations first (members/messages/events cascade), then users.
        jdbc.update("DELETE FROM conversations WHERE id IN ("
                + "SELECT DISTINCT m.conversation_id FROM conversation_members m "
                + "JOIN users u ON u.id = m.user_id WHERE u.phone LIKE ?)", PHONE_PREFIX + "%");
        jdbc.update("DELETE FROM users WHERE phone LIKE ?", PHONE_PREFIX + "%");
    }

    private User user(String name) {
        return users.save(User.create(
                PHONE_PREFIX + String.format("%05d", phones.incrementAndGet()),
                "x".repeat(60), name));
    }

    @Test
    public void concurrentDispatchUpdateAndCancelCompleteWithoutDeadlock() throws Exception {
        User alice = user("Alice");
        User bob = user("Bob");
        User fixture = user("Passive fixture");
        UUID conversationId = groups.createGroup(alice.getId(),
                new CreateGroupRequest("Lock order", List.of(bob.getId(), fixture.getId()))).id();

        int rows = 6;
        List<UUID> scheduledIds = new ArrayList<>();
        for (int i = 0; i < rows; i++) {
            var created = scheduledService.create(bob.getId(), conversationId,
                    new CreateScheduledMessageRequest(UUID.randomUUID(), "payload " + i,
                            Instant.now().plus(2, ChronoUnit.HOURS)));
            UUID id = created.scheduledMessage().id();
            makeDue(id, Instant.now().minus(1, ChronoUnit.MINUTES));
            scheduledIds.add(id);
        }

        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            List<Future<?>> futures = new ArrayList<>();
            // The dispatcher claims and sends due rows through sendAndMark.
            futures.add(pool.submit(() -> {
                scheduler.runOnce();
                return null;
            }));
            // Concurrent edits and cancels race the dispatch on the same rows.
            for (UUID id : scheduledIds) {
                futures.add(pool.submit(() -> {
                    try {
                        scheduledService.update(bob.getId(), conversationId, id,
                                new UpdateScheduledMessageRequest("edited", null));
                    } catch (ApiException expected) {
                        // DISPATCHING / NOT_FOUND are legal race outcomes.
                    }
                    return null;
                }));
                futures.add(pool.submit(() -> {
                    try {
                        scheduledService.cancel(bob.getId(), conversationId, id);
                    } catch (ApiException expected) {
                        // DISPATCHING / NOT_FOUND are legal race outcomes.
                    }
                    return null;
                }));
            }
            // A lock-order deadlock would surface as a timeout here.
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        // Every row reached one consistent state: each SENT row was sent
        // exactly once (one TEXT message per SENT row), and no terminal row
        // kept its body or lost its sent_message_id.
        Integer sent = jdbc.queryForObject(
                "SELECT COUNT(*) FROM scheduled_messages WHERE conversation_id = ?"
                        + " AND status = 'SENT'", Integer.class, conversationId);
        Integer sentMessages = jdbc.queryForObject(
                "SELECT COUNT(*) FROM messages WHERE conversation_id = ? AND type = 'TEXT'",
                Integer.class, conversationId);
        assertThat(sent).isEqualTo(sentMessages);
        Long inconsistent = jdbc.queryForObject(
                "SELECT COUNT(*) FROM scheduled_messages WHERE conversation_id = ?"
                        + " AND status = 'SENT' AND (sent_message_id IS NULL OR body <> '')",
                Long.class, conversationId);
        assertThat(inconsistent).isZero();
    }

    private void makeDue(UUID scheduledId, Instant sendAt) {
        jdbc.update("""
                UPDATE scheduled_messages
                SET send_at = ?
                WHERE id = ?
                """, timestamptz(sendAt), scheduledId);
    }

    private static OffsetDateTime timestamptz(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
