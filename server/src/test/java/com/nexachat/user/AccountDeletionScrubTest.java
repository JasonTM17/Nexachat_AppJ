package com.nexachat.user;

import com.nexachat.rag.support.VectorCache;
import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.AccountDeletionJdbcSupport;
/**
 * B-M3 DB-level coverage of {@link AccountDeletionJdbcSupport}: account
 * deletion must also remove {@code activity_notifications} (as recipient or
 * actor), {@code user_notices}, and {@code pending_presigned_uploads} rows, and
 * must capture the blocked peers BEFORE {@code user_blocks} rows disappear.
 */
public class AccountDeletionScrubTest {

    @Test
    public void deletionScrubsNoticesNotificationsAndPendingPresignsAndCapturesBlockedPeers() throws Exception {
        try (PostgresTestDatabase testDatabase = PostgresTestDatabase.create("p01-delete-scrub")) {
            DataSource dataSource = testDatabase.dataSource();
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            AccountDeletionJdbcSupport support = support(jdbc);

            UUID userId = seedUser(jdbc, "+84901112240");
            UUID peerId = seedUser(jdbc, "+84901112241");
            jdbc.update("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)", userId, peerId);
            jdbc.update("""
                    INSERT INTO activity_notifications
                        (id, recipient_id, actor_id, kind, target_id)
                    VALUES (?, ?, ?, 'CONTACT_ADDED', ?)
                    """, UUID.randomUUID(), userId, peerId, UUID.randomUUID());
            jdbc.update("""
                    INSERT INTO activity_notifications
                        (id, recipient_id, actor_id, kind, target_id)
                    VALUES (?, ?, ?, 'POST_REACTION', ?)
                    """, UUID.randomUUID(), peerId, userId, UUID.randomUUID());
            jdbc.update("INSERT INTO user_notices (id, user_id, kind, body) VALUES (?, ?, 'WARNING', 'review')",
                    UUID.randomUUID(), userId);
            jdbc.update("""
                    INSERT INTO pending_presigned_uploads (upload_id, owner_id, scope, storage_key, expires_at)
                    VALUES (?, ?, 'ATTACHMENT', 'attachments/gone.png', ?)
                    """, UUID.randomUUID(), userId,
                    java.sql.Timestamp.from(Instant.now().plusSeconds(300)));

            // Captured BEFORE the user_blocks rows are removed.
            List<UUID> blockedPeers = support.findBlockedPeerIds(userId);
            assertThat(blockedPeers).containsExactly(peerId);

            List<String> returnedKeys = support.deleteRemainingUserRecords(userId);
            assertThat(returnedKeys).contains("attachments/gone.png");

            assertThat(count(jdbc, "SELECT count(*) FROM activity_notifications WHERE recipient_id = ? OR actor_id = ?",
                    userId, userId)).isZero();
            assertThat(count(jdbc, "SELECT count(*) FROM user_notices WHERE user_id = ?", userId)).isZero();
            assertThat(count(jdbc, "SELECT count(*) FROM pending_presigned_uploads WHERE owner_id = ?",
                    userId)).isZero();
            assertThat(count(jdbc, "SELECT count(*) FROM user_blocks WHERE blocker_id = ? OR blocked_id = ?",
                    userId, userId)).isZero();
        }
    }

    @Test
    public void markDeletedAlsoScrubsTheBio() {
        // B-M3: users.bio is PII and must not survive the tombstone.
        User user = User.create("+84901112242", "x".repeat(60), "Owner");
        user.changeBio("my private bio");
        assertThat(user.getBio()).isEqualTo("my private bio");

        user.markDeleted(Instant.parse("2026-12-12T00:00:00Z"));

        assertThat(user.getBio()).isNull();
        assertThat(user.getDeletedAt()).isEqualTo(Instant.parse("2026-12-12T00:00:00Z"));
        assertThat(user.getPhone()).isNull();
    }

    @SuppressWarnings("unchecked")
    private static AccountDeletionJdbcSupport support(JdbcTemplate jdbc) {
        ObjectProvider<JdbcTemplate> jdbcProvider = mock(ObjectProvider.class);
        Mockito.lenient().when(jdbcProvider.getIfAvailable()).thenReturn(jdbc);
        ObjectProvider<VectorCache> vectorCacheProvider = mock(ObjectProvider.class);
        Mockito.lenient().when(vectorCacheProvider.getIfAvailable()).thenReturn(null);
        return new AccountDeletionJdbcSupport(jdbcProvider, vectorCacheProvider);
    }

    private static UUID seedUser(JdbcTemplate jdbc, String phone) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, ?, ?)",
                id, phone, "x".repeat(60), "Owner");
        return id;
    }

    private static int count(JdbcTemplate jdbc, String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
