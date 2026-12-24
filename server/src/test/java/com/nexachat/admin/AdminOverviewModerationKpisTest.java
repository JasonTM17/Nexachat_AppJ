package com.nexachat.admin;

import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.service.AdminOverviewService;
/**
 * Overview workload KPIs stay truthful in the default reference-only mode:
 * open safety/feed reports, overdue reports and active message/content safety
 * signals are counted while hidden/deleted/stale/expired rows are excluded.
 */
class AdminOverviewModerationKpisTest {

    @Test
    void countsOpenReportsOverdueReportsAndActiveSignals() throws Exception {
        try (PostgresTestDatabase testDatabase =
                     PostgresTestDatabase.create("overview-moderation-kpis")) {
            DataSource dataSource = testDatabase.dataSource();
            Flyway.configure().dataSource(dataSource).locations("classpath:db/migration")
                    .load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            Instant now = Instant.now();
            UUID reporter = jdbc.queryForObject("""
                    INSERT INTO users (phone, password_hash, display_name)
                    VALUES ('+84900000801', 'x', 'Overview Reporter') RETURNING id
                    """, UUID.class);
            UUID chat = jdbc.queryForObject("""
                    INSERT INTO conversations (type, created_by)
                    VALUES ('GROUP', ?) RETURNING id
                    """, UUID.class, reporter);
            UUID e2eeChat = jdbc.queryForObject("""
                    INSERT INTO conversations (type, direct_key, created_by, e2ee_enabled)
                    VALUES ('DIRECT', ?, ?, TRUE) RETURNING id
                    """, UUID.class, "overview-e2ee-" + UUID.randomUUID(), reporter);

            insertReport(jdbc, reporter, "MESSAGE", "HARASSMENT", "OPEN",
                    now.minus(1, ChronoUnit.HOURS));
            insertReport(jdbc, reporter, "CONVERSATION", "SCAM", "OPEN",
                    now.minus(30, ChronoUnit.HOURS));
            insertReport(jdbc, reporter, "USER", "OTHER", "DISMISSED",
                    now.minus(50, ChronoUnit.HOURS));

            insertReport(jdbc, reporter, "POST", "SPAM", "OPEN",
                    now.minus(1, ChronoUnit.HOURS));
            insertReport(jdbc, reporter, "COMMENT", "VIOLENCE", "OPEN",
                    now.minus(30, ChronoUnit.HOURS));
            insertReport(jdbc, reporter, "POST", "SPAM", "REVIEWED",
                    now.minus(50, ChronoUnit.HOURS));

            UUID visiblePost = insertPost(jdbc, reporter, "visible post", null, null, now);
            insertSignal(jdbc, visiblePost, "POST", reporter, "SCAM_PHISHING",
                    now.minus(1, ChronoUnit.HOURS));
            UUID hiddenPost = insertPost(jdbc, reporter, "hidden post", now.minus(10, ChronoUnit.MINUTES),
                    null, now);
            insertSignal(jdbc, hiddenPost, "POST", reporter, "SCAM_PHISHING",
                    now.minus(1, ChronoUnit.HOURS));
            UUID oldPost = insertPost(jdbc, reporter, "old post", null, null,
                    now.minus(8, ChronoUnit.DAYS));
            insertSignal(jdbc, oldPost, "POST", reporter, "SCAM_PHISHING",
                    now.minus(8, ChronoUnit.DAYS));
            jdbc.update("""
                    INSERT INTO public_comments (id, post_id, author_id, client_comment_id, body, created_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, UUID.randomUUID(), visiblePost, reporter, UUID.randomUUID(), "visible comment",
                    Timestamp.from(now.minus(2, ChronoUnit.HOURS)));
            UUID visibleComment = jdbc.queryForObject(
                    "SELECT id FROM public_comments WHERE post_id = ?", UUID.class, visiblePost);
            insertSignal(jdbc, visibleComment, "COMMENT", reporter, "HARASSMENT",
                    now.minus(2, ChronoUnit.HOURS));

            UUID eligibleMessage = insertMessage(jdbc, chat, reporter, "TEXT", "send code",
                    now.minus(1, ChronoUnit.HOURS));
            insertSafetySignal(jdbc, eligibleMessage, "SCAM_PHISHING", null,
                    now.minus(1, ChronoUnit.HOURS));
            UUID e2eeMessage = insertMessage(jdbc, e2eeChat, reporter, "TEXT", "cipher",
                    now.minus(1, ChronoUnit.HOURS));
            insertSafetySignal(jdbc, e2eeMessage, "SCAM_PHISHING", null,
                    now.minus(1, ChronoUnit.HOURS));
            UUID staleMessage = insertMessage(jdbc, chat, reporter, "TEXT", "edited text",
                    now.minus(2, ChronoUnit.HOURS));
            jdbc.update("UPDATE messages SET edited_at = ? WHERE id = ?",
                    Timestamp.from(now.minus(10, ChronoUnit.MINUTES)), staleMessage);
            insertSafetySignal(jdbc, staleMessage, "SCAM_PHISHING",
                    now.minus(1, ChronoUnit.HOURS), now.minus(2, ChronoUnit.HOURS));
            UUID oldMessage = insertMessage(jdbc, chat, reporter, "TEXT", "old text",
                    now.minus(8, ChronoUnit.DAYS));
            insertSafetySignal(jdbc, oldMessage, "SCAM_PHISHING", null,
                    now.minus(8, ChronoUnit.DAYS));

            AdminOverviewService service = new AdminOverviewService(
                    jdbc, null, null, null, new AdminProperties(null, null, null, null),
                    "non-existent-overview-kpis-uploads");
            AdminOverviewService.Kpis kpis = service.overview(7).kpis();

            assertThat(kpis.openSafetyReports()).isEqualTo(2);
            assertThat(kpis.openFeedReports()).isEqualTo(2);
            assertThat(kpis.overdueReports()).isEqualTo(2);
            assertThat(kpis.activeContentSignals()).isEqualTo(2);
            assertThat(kpis.activeSafetySignals()).isEqualTo(1);
        }
    }

    private static void insertReport(JdbcTemplate jdbc, UUID reporter, String targetType,
                                     String reason, String status, Instant createdAt) {
        jdbc.update("""
                INSERT INTO reports (reporter_id, target_type, target_id, reason, status, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, reporter, targetType, UUID.randomUUID(), reason, status,
                Timestamp.from(createdAt));
    }

    private static UUID insertPost(JdbcTemplate jdbc, UUID authorId, String body,
                                   Instant hiddenAt, Instant deletedAt, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_posts (id, author_id, client_post_id, body, created_at,
                                          hidden_at, deleted_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, authorId, UUID.randomUUID(), body, Timestamp.from(createdAt),
                hiddenAt == null ? null : Timestamp.from(hiddenAt),
                deletedAt == null ? null : Timestamp.from(deletedAt));
        return id;
    }

    private static void insertSignal(JdbcTemplate jdbc, UUID sourceId, String sourceType,
                                     UUID userId, String category, Instant createdAt) {
        jdbc.update("""
                INSERT INTO content_safety_signals
                    (reference, source_type, source_id, user_id, category, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, UUID.randomUUID(), sourceType, sourceId, userId, category,
                Timestamp.from(createdAt));
    }

    private static UUID insertMessage(JdbcTemplate jdbc, UUID conversationId, UUID senderId,
                                      String type, String content, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type,
                                      content, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, conversationId, senderId, UUID.randomUUID(), type, content,
                Timestamp.from(createdAt));
        return id;
    }

    private static void insertSafetySignal(JdbcTemplate jdbc, UUID messageId, String category,
                                           Instant editedAt, Instant createdAt) {
        jdbc.update("""
                INSERT INTO safety_signals (message_id, reference, category, edited_at, created_at)
                VALUES (?, ?, ?, ?, ?)
                """, messageId, UUID.randomUUID(), category,
                editedAt == null ? null : Timestamp.from(editedAt),
                Timestamp.from(createdAt));
    }
}
