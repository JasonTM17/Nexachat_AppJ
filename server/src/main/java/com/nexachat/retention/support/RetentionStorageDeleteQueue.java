package com.nexachat.retention.support;

import com.nexachat.attachment.service.StorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.List;
/**
 * Durable two-phase cleanup for storage objects owned by retention rows.
 *
 * <p>{@link #enqueue(String)} runs inside the transaction that deletes the
 * owning database row, so the cleanup obligation commits with the row delete.
 * The object is removed only after that commit, and the queue row is retired
 * only after the object removal succeeds. A rollback therefore never leaves a
 * database row whose file is already gone, while a failed storage delete is
 * retried by the next sweep instead of leaking the object.</p>
 *
 * <p>Repeated failures back off per key (V65): the first retry stays
 * immediately eligible, then {@code next_attempt_at} moves into the future so
 * a small set of permanently failing keys cannot occupy every batch and starve
 * newer pending deletes. Backoff is capped so failed keys are still retried
 * eventually.</p>
 */
public final class RetentionStorageDeleteQueue {

    private static final Logger log = LoggerFactory.getLogger(RetentionStorageDeleteQueue.class);

    private static final String ENQUEUE = """
            INSERT INTO pending_storage_deletions (storage_key)
            VALUES (?)
            ON CONFLICT (storage_key) DO NOTHING
            """;

    private static final String SELECT_PENDING = """
            SELECT storage_key
            FROM pending_storage_deletions
            WHERE storage_key LIKE ?
              AND next_attempt_at <= now()
            ORDER BY created_at, storage_key
            LIMIT ?
            """;

    private static final String DELETE_PENDING = """
            DELETE FROM pending_storage_deletions WHERE storage_key = ?
            """;

    private static final String RECORD_FAILURE = """
            UPDATE pending_storage_deletions
            SET attempts = attempts + 1,
                next_attempt_at = now() + (
                    CASE
                        WHEN attempts + 1 < 2 THEN 0
                        ELSE LEAST(86400, 300 * (1 << LEAST(GREATEST(attempts, 0), 10)))
                    END
                ) * interval '1 second'
            WHERE storage_key = ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final StorageService storageService;

    public RetentionStorageDeleteQueue(JdbcTemplate jdbcTemplate, StorageService storageService) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageService = storageService;
    }

    /** Must run in the same transaction as the owning-row delete. */
    public void enqueue(String storageKey) {
        jdbcTemplate.update(ENQUEUE, storageKey);
    }

    /** Retries queued object deletes for one key prefix; returns {files, errors}. */
    public int[] drain(String keyPrefix, int batchSize) {
        List<String> keys = jdbcTemplate.query(SELECT_PENDING,
                (rs, rowNum) -> rs.getString(1), keyPrefix + "%", batchSize);
        if (keys == null || keys.isEmpty()) {
            return new int[] {0, 0};
        }
        int files = 0;
        int errors = 0;
        for (String key : keys) {
            if (deletePending(key)) {
                files++;
            } else {
                errors++;
            }
        }
        return new int[] {files, errors};
    }

    /** Deletes one object after its row transaction committed. */
    public boolean deletePending(String storageKey) {
        try {
            storageService.deleteIfExists(storageKey);
        } catch (RuntimeException failure) {
            recordFailure(storageKey);
            log.warn("Retention storage cleanup could not delete one object ({})",
                    failure.getClass().getSimpleName());
            return false;
        }
        try {
            jdbcTemplate.update(DELETE_PENDING, storageKey);
            return true;
        } catch (RuntimeException failure) {
            recordFailure(storageKey);
            log.warn("Retention storage cleanup could not retire one queue row ({})",
                    failure.getClass().getSimpleName());
            return false;
        }
    }

    private void recordFailure(String storageKey) {
        try {
            jdbcTemplate.update(RECORD_FAILURE, storageKey);
        } catch (RuntimeException failure) {
            log.warn("Retention storage cleanup could not record one retry ({})",
                    failure.getClass().getSimpleName());
        }
    }
}
