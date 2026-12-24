package com.nexachat.attachment;

import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.PendingPresignStore;
/**
 * B-H1 DB-level coverage of {@link PendingPresignStore} (V63
 * {@code pending_presigned_uploads}): reservations count toward the active
 * quota, finalize deletes by upload id, and the bounded SKIP LOCKED retention
 * purge returns exactly the expired keys — with the S3 object deleted only when
 * no attachment/feed row references the key. Flyway migrates the fresh test
 * database through V63, which also proves the migration applies cleanly.
 */
public class AttachmentPendingPresignStoreTest {

    @Test
    public void reservationsCountTowardActiveQuotaAndFinalizeDeletesByUploadId() throws Exception {
        try (PostgresTestDatabase testDatabase = PostgresTestDatabase.create("p01-presign-store")) {
            DataSource dataSource = testDatabase.dataSource();
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            PendingPresignStore store = store(jdbc);
            UUID ownerId = seedUser(jdbc, "+84901112233");

            UUID active1 = UUID.randomUUID();
            UUID expired1 = UUID.randomUUID();
            store.insert(active1, ownerId, "ATTACHMENT", "attachments/active.png",
                    Instant.now().plusSeconds(300));
            store.insert(expired1, ownerId, "ATTACHMENT", "attachments/expired.png",
                    Instant.now().minusSeconds(3600));

            Instant now = Instant.now();
            assertThat(store.countActive(ownerId, "ATTACHMENT", now)).isEqualTo(1L);
            assertThat(store.countActiveExcluding(ownerId, "ATTACHMENT", active1, now)).isEqualTo(0L);
            assertThat(store.countActive(ownerId, "FEED", now)).isEqualTo(0L);
            // M-04: expired rows stay outstanding until reclaimed; only an
            // explicit owner-scoped scan may delete their objects.
            assertThat(store.countOutstanding(ownerId, "ATTACHMENT")).isEqualTo(2L);
            assertThat(store.countOutstandingExcluding(ownerId, "ATTACHMENT", active1)).isEqualTo(1L);
            assertThat(store.findExpiredByOwner(ownerId, "ATTACHMENT",
                    OffsetDateTime.now(ZoneOffset.UTC), 10))
                    .extracting(PendingPresignStore.ExpiredReservation::uploadId)
                    .containsExactly(expired1);
            assertThat(store.findExpiredByOwner(ownerId, "ATTACHMENT",
                    OffsetDateTime.now(ZoneOffset.UTC).minusHours(2), 10)).isEmpty();

            assertThat(store.deleteByUploadId(active1)).isEqualTo(1);
            assertThat(store.countActive(ownerId, "ATTACHMENT", now)).isEqualTo(0L);
            // The expired reservation still counts until its row is deleted.
            assertThat(store.countOutstanding(ownerId, "ATTACHMENT")).isEqualTo(1L);
        }
    }

    @Test
    public void retentionPurgeReturnsOnlyExpiredKeysAndReferenceGuardProtectsBoundRows() throws Exception {
        try (PostgresTestDatabase testDatabase = PostgresTestDatabase.create("p01-presign-purge")) {
            DataSource dataSource = testDatabase.dataSource();
            Flyway.configure()
                    .dataSource(dataSource)
                    .locations("classpath:db/migration")
                    .load()
                    .migrate();
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            PendingPresignStore store = store(jdbc);
            UUID ownerId = seedUser(jdbc, "+84901112234");

            UUID expiredOrphan = UUID.randomUUID();
            UUID expiredBound = UUID.randomUUID();
            UUID active = UUID.randomUUID();
            store.insert(expiredOrphan, ownerId, "FEED", "feed/orphan.png",
                    Instant.now().minusSeconds(7200));
            store.insert(expiredBound, ownerId, "FEED", "feed/bound.png",
                    Instant.now().minusSeconds(7200));
            store.insert(active, ownerId, "FEED", "feed/active.png",
                    Instant.now().plusSeconds(300));
            // A finalized upload referencing one of the expired keys.
            jdbc.update("""
                    INSERT INTO public_images (id, owner_id, storage_key, mime_type, size_bytes)
                    VALUES (?, ?, ?, 'image/png', 16)
                    """, UUID.randomUUID(), ownerId, "feed/bound.png");

            OffsetDateTime cutoff = OffsetDateTime.now(ZoneOffset.UTC).minusHours(1);
            List<String> purged = store.deleteExpiredReturningStorageKeys(cutoff, 100);

            assertThat(purged).containsExactlyInAnyOrder("feed/orphan.png", "feed/bound.png");
            // The active reservation survives.
            assertThat(store.countActive(ownerId, "FEED", Instant.now())).isEqualTo(1L);
            // Reference guard: only the orphan may have its S3 object deleted.
            assertThat(store.isStorageKeyReferenced("feed/bound.png")).isTrue();
            assertThat(store.isStorageKeyReferenced("feed/orphan.png")).isFalse();

            // Simulate the retention pass: DB row deleted first, then the object
            // deleted only when unreferenced.
            StorageService storageService = mock(StorageService.class);
            for (String key : purged) {
                if (!store.isStorageKeyReferenced(key)) {
                    storageService.deleteIfExists(key);
                }
            }
            verify(storageService).deleteIfExists("feed/orphan.png");
            verify(storageService, never()).deleteIfExists("feed/bound.png");

            // Batch limit is honored.
            store.insert(UUID.randomUUID(), ownerId, "ATTACHMENT", "attachments/e1.png",
                    Instant.now().minusSeconds(7200));
            store.insert(UUID.randomUUID(), ownerId, "ATTACHMENT", "attachments/e2.png",
                    Instant.now().minusSeconds(7200));
            assertThat(store.deleteExpiredReturningStorageKeys(cutoff, 1)).hasSize(1);
            assertThat(store.countExpired(cutoff, 100)).isEqualTo(1);
        }
    }

    @SuppressWarnings("unchecked")
    private static PendingPresignStore store(JdbcTemplate jdbc) {
        ObjectProvider<JdbcTemplate> provider = mock(ObjectProvider.class);
        Mockito.lenient().when(provider.getIfAvailable()).thenReturn(jdbc);
        return new PendingPresignStore(provider);
    }

    private static UUID seedUser(JdbcTemplate jdbc, String phone) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, phone, password_hash, display_name) VALUES (?, ?, ?, ?)",
                id, phone, "x".repeat(60), "Owner");
        return id;
    }
}
