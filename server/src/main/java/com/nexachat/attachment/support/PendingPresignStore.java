package com.nexachat.attachment.support;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
/**
 * JDBC store for {@code pending_presigned_uploads} (V63): the persistent
 * reservation behind every direct-to-S3 presigned PUT.
 *
 * <p>A presigned URL is issued before any {@code message_attachments} or
 * {@code public_images} row exists, so without this table an unfinalized upload
 * is invisible to the unbound quota and its object leaks in S3. Presign paths
 * insert one row per upload under the owner lock, finalize deletes it when the
 * upload is bound to a real row, account deletion removes the owner's rows, and
 * the retention sweep purges expired rows plus their objects.</p>
 *
 * <p>Lock ordering follows the canonical {@code users -> ...} order: callers
 * lock the {@code users} row first (or the feed advisory lock), then touch this
 * table, so this store never takes a parent lock after a child lock.</p>
 */
@Component
public class PendingPresignStore {

    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;

    @Autowired
    public PendingPresignStore(ObjectProvider<JdbcTemplate> jdbcTemplateProvider) {
        this.jdbcTemplateProvider = jdbcTemplateProvider;
    }

    private JdbcTemplate jdbc() {
        return jdbcTemplateProvider == null ? null : jdbcTemplateProvider.getIfAvailable();
    }

    /** Active (unexpired) reservations of one owner in one scope. */
    public long countActive(UUID ownerId, String scope, Instant now) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return 0L;
        }
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM pending_presigned_uploads "
                        + "WHERE owner_id = ? AND scope = ? AND expires_at > ?",
                Long.class, ownerId, scope, Timestamp.from(now));
        return count == null ? 0L : count;
    }

    /** Active reservations of one owner in one scope, excluding one upload id (the finalizing upload). */
    public long countActiveExcluding(UUID ownerId, String scope, UUID excludedUploadId, Instant now) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return 0L;
        }
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM pending_presigned_uploads "
                        + "WHERE owner_id = ? AND scope = ? AND expires_at > ? AND upload_id <> ?",
                Long.class, ownerId, scope, Timestamp.from(now), excludedUploadId);
        return count == null ? 0L : count;
    }

    /**
     * Every outstanding reservation of one owner in one scope, regardless of
     * expiry. M-04: an expired reservation only stops counting once its row has
     * been removed AND its object deleted (or found referenced), so an
     * unfinalized upload cannot free quota by simply waiting out the TTL.
     */
    public long countOutstanding(UUID ownerId, String scope) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return 0L;
        }
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM pending_presigned_uploads WHERE owner_id = ? AND scope = ?",
                Long.class, ownerId, scope);
        return count == null ? 0L : count;
    }

    /** Outstanding reservations excluding the finalizing upload. */
    public long countOutstandingExcluding(UUID ownerId, String scope, UUID excludedUploadId) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return 0L;
        }
        Long count = jdbc.queryForObject(
                "SELECT count(*) FROM pending_presigned_uploads "
                        + "WHERE owner_id = ? AND scope = ? AND upload_id <> ?",
                Long.class, ownerId, scope, excludedUploadId);
        return count == null ? 0L : count;
    }

    /** Reserves one presigned upload; the UNIQUE storage_key also serializes duplicate presigns of one key. */
    public void insert(UUID uploadId, UUID ownerId, String scope, String storageKey, Instant expiresAt) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            throw new IllegalStateException("pending_presigned_uploads requires a JdbcTemplate");
        }
        jdbc.update(
                "INSERT INTO pending_presigned_uploads (upload_id, owner_id, scope, storage_key, expires_at) "
                        + "VALUES (?, ?, ?, ?, ?)",
                uploadId, ownerId, scope, storageKey, Timestamp.from(expiresAt));
    }

    /** Drops the reservation of a finalized (or replayed) upload. */
    public int deleteByUploadId(UUID uploadId) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return 0;
        }
        return jdbc.update("DELETE FROM pending_presigned_uploads WHERE upload_id = ?", uploadId);
    }

    public record ExpiredReservation(UUID uploadId, String storageKey) {
    }

    /**
     * Lists bounded expired reservations so S3 object deletion can happen
     * outside any DB lock before removing the rows.
     */
    public List<ExpiredReservation> findExpired(OffsetDateTime cutoff, int limit) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return List.of();
        }
        List<ExpiredReservation> rows = jdbc.query("""
                SELECT upload_id, storage_key
                FROM pending_presigned_uploads
                WHERE expires_at < ?
                ORDER BY expires_at, upload_id
                LIMIT ?
                """,
                (rs, rowNum) -> new ExpiredReservation(
                        rs.getObject("upload_id", UUID.class),
                        rs.getString("storage_key")),
                cutoff, limit);
        return rows == null ? List.of() : rows;
    }

    /**
     * Bounded expired reservations of one owner/scope for inline reclaim by the
     * presign/finalize path. Rows are ordered oldest first so a bounded batch
     * makes progress even when the owner keeps creating new reservations.
     */
    public List<ExpiredReservation> findExpiredByOwner(UUID ownerId, String scope,
                                                       OffsetDateTime cutoff, int limit) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return List.of();
        }
        List<ExpiredReservation> rows = jdbc.query("""
                SELECT upload_id, storage_key
                FROM pending_presigned_uploads
                WHERE owner_id = ? AND scope = ? AND expires_at < ?
                ORDER BY expires_at, upload_id
                LIMIT ?
                """,
                (rs, rowNum) -> new ExpiredReservation(
                        rs.getObject("upload_id", UUID.class),
                        rs.getString("storage_key")),
                ownerId, scope, cutoff, limit);
        return rows == null ? List.of() : rows;
    }

    /** Deletes expired reservations whose S3 cleanup already succeeded or is skipped. */
    public int deleteByIds(List<UUID> uploadIds) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null || uploadIds == null || uploadIds.isEmpty()) {
            return 0;
        }
        return new NamedParameterJdbcTemplate(jdbc).update(
                "DELETE FROM pending_presigned_uploads WHERE upload_id IN (:ids)",
                new MapSqlParameterSource("ids", uploadIds));
    }

    /**
     * Bounded {@code SKIP LOCKED} purge of expired reservations: deletes the
     * rows and returns their storage keys so the caller can remove the S3
     * objects after the transaction commits.
     */
    public List<String> deleteExpiredReturningStorageKeys(OffsetDateTime cutoff, int limit) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return List.of();
        }
        return deleteExpiredReturningStorageKeys(cutoff, limit, jdbc);
    }

    /**
     * Variant running on the caller-supplied template so the retention sweep
     * executes on the connection that owns its session advisory lock.
     */
    public List<String> deleteExpiredReturningStorageKeys(OffsetDateTime cutoff, int limit,
                                                          JdbcTemplate jdbc) {
        List<String> keys = jdbc.query("""
                WITH candidates AS MATERIALIZED (
                    SELECT upload_id
                    FROM pending_presigned_uploads
                    WHERE expires_at < ?
                    ORDER BY expires_at, upload_id
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                ), deleted AS (
                    DELETE FROM pending_presigned_uploads p
                    USING candidates c
                    WHERE p.upload_id = c.upload_id
                    RETURNING p.storage_key
                )
                SELECT storage_key FROM deleted
                """, (rs, rowNum) -> rs.getString("storage_key"), cutoff, limit);
        return keys == null ? List.of() : keys;
    }

    /** Count of expired reservations inside one batch (dry-run). */
    public int countExpired(OffsetDateTime cutoff, int limit) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return 0;
        }
        return countExpired(cutoff, limit, jdbc);
    }

    /** Dry-run count variant on the caller-supplied (advisory-lock-owning) template. */
    public int countExpired(OffsetDateTime cutoff, int limit, JdbcTemplate jdbc) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM ("
                        + "SELECT 1 FROM pending_presigned_uploads WHERE expires_at < ? "
                        + "ORDER BY expires_at, upload_id LIMIT ?"
                        + ") selected",
                Integer.class, cutoff, limit);
        return count == null ? 0 : count;
    }

    /**
     * Whether a live attachment or feed row still references the storage key —
     * only unreferenced keys may have their S3 object deleted.
     */
    public boolean isStorageKeyReferenced(String storageKey) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return true;
        }
        return isStorageKeyReferenced(storageKey, jdbc);
    }

    /** Reference check variant on the caller-supplied (advisory-lock-owning) template. */
    public boolean isStorageKeyReferenced(String storageKey, JdbcTemplate jdbc) {
        Boolean referenced = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM message_attachments WHERE storage_key = ?)
                    OR EXISTS (SELECT 1 FROM public_images WHERE storage_key = ?)
                """, Boolean.class, storageKey, storageKey);
        return Boolean.TRUE.equals(referenced);
    }
}
