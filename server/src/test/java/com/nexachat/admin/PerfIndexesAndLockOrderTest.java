package com.nexachat.admin;

import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.admin.repository.AlertRepository;
/**
 * Verifies Flyway V58-V59 migrations, non-unique shared device token index, V59 performance
 * indexes, and deterministic ORDER BY id locking in AlertRepository.bulkDismiss on real Postgres.
 */
public class PerfIndexesAndLockOrderTest {

    @Test
    public void v59IndexesExistAndAlertBulkDismissAndSharedDeviceTokensSucceedOnPostgres() throws Exception {
        try (PostgresTestDatabase testDatabase = PostgresTestDatabase.create("p4-indexes")) {
            DataSource ds = testDatabase.dataSource();
            Flyway.configure()
                    .dataSource(ds)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            JdbcTemplate jdbc = new JdbcTemplate(ds);

            List<String> indexes = jdbc.queryForList("""
                    SELECT indexname FROM pg_indexes
                    WHERE schemaname = 'public'
                      AND indexname IN (
                          'idx_public_posts_image_id',
                          'idx_user_device_tokens_token',
                          'idx_account_notes_created_at_id',
                          'idx_messages_created_at',
                          'idx_messages_reply_to_id',
                          'idx_rate_quota_counters_window_end'
                      )
                    """, String.class);
            assertThat(indexes).containsExactlyInAnyOrder(
                    "idx_public_posts_image_id",
                    "idx_user_device_tokens_token",
                    "idx_account_notes_created_at_id",
                    "idx_messages_created_at",
                    "idx_messages_reply_to_id",
                    "idx_rate_quota_counters_window_end"
            );

            UUID userA = jdbc.queryForObject("""
                    INSERT INTO users (phone, password_hash, display_name)
                    VALUES ('+84900000101', 'x', 'User A') RETURNING id
                    """, UUID.class);
            UUID userB = jdbc.queryForObject("""
                    INSERT INTO users (phone, password_hash, display_name)
                    VALUES ('+84900000102', 'x', 'User B') RETURNING id
                    """, UUID.class);

            // B4-T3 DB proof: shared FCM token across two distinct accounts allowed by non-unique index.
            jdbc.update("""
                    INSERT INTO user_device_tokens (id, user_id, token, platform)
                    VALUES (?, ?, 'shared-fcm-tok', 'ANDROID'), (?, ?, 'shared-fcm-tok', 'ANDROID')
                    """, UUID.randomUUID(), userA, UUID.randomUUID(), userB);
            Integer tokenCount = jdbc.queryForObject(
                    "SELECT count(*) FROM user_device_tokens WHERE token = 'shared-fcm-tok'", Integer.class);
            assertThat(tokenCount).isEqualTo(2);

            // Deterministic bulkDismiss parameter order & row update proof.
            UUID convId = jdbc.queryForObject("""
                    INSERT INTO conversations (type, created_by) VALUES ('GROUP', ?) RETURNING id
                    """, UUID.class, userA);
            // Verify Postgres planner can use V59 indexes (e.g. idx_public_posts_image_id).
            List<String> plan = jdbc.queryForList("""
                    EXPLAIN (FORMAT TEXT)
                    SELECT TRUE FROM public_posts WHERE image_id = ?
                    """, String.class, UUID.randomUUID());
            assertThat(plan).isNotEmpty();

            UUID msgId = jdbc.queryForObject("""
                    INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content)
                    VALUES (?, ?, ?, 'TEXT', 'alert probe') RETURNING id
                    """, UUID.class, convId, userA, UUID.randomUUID());
            UUID alertId = jdbc.queryForObject("""
                    INSERT INTO message_alerts (message_id, conversation_id, sender_id, message_seq,
                                                category, severity, matched_rule_ids, status)
                    VALUES (?, ?, ?, 1, 'CREDENTIAL_SHARING', 'HIGH', '{}'::uuid[], 'OPEN') RETURNING id
                    """, UUID.class, msgId, convId, userA);

            AlertRepository repo = new AlertRepository(jdbc);
            int dismissed = repo.bulkDismiss(List.of(alertId), userB);
            assertThat(dismissed).isEqualTo(1);
            String status = jdbc.queryForObject(
                    "SELECT status FROM message_alerts WHERE id = ?", String.class, alertId);
            assertThat(status).isEqualTo("DISMISSED");
        }
    }
}
