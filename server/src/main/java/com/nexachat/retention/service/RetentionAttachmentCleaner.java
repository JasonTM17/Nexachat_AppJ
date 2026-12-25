package com.nexachat.retention.service;

import com.nexachat.attachment.service.StorageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.transaction.support.TransactionTemplate;
import com.nexachat.retention.config.RetentionProperties;
import com.nexachat.retention.support.RetentionStorageDeleteQueue;
/** Removes only expired attachment rows whose server-owned files are unreferenced. */
@Component
@Profile("!test")
public class RetentionAttachmentCleaner {

    private static final Logger log = LoggerFactory.getLogger(RetentionAttachmentCleaner.class);

    private static final String REFERENCE_GUARD = """
            AND NOT EXISTS (
                SELECT 1 FROM message_attachments other
                WHERE other.storage_key = a.storage_key AND other.id <> a.id
            )
            """
            + avatarReferenceGuard("users", "u")
            + avatarReferenceGuard("conversations", "c");

    private static final String CANDIDATE_PREDICATE = """
            a.storage_key ~ '^attachments/[0-9a-fA-F-]{36}[.][a-z0-9]+$'
            AND (
                (a.message_id IS NULL AND a.created_at <= ?)
                OR (m.deleted_at IS NOT NULL AND m.deleted_at <= ?)
            )
            """ + REFERENCE_GUARD;

    private static String avatarReferenceGuard(String table, String alias) {
        String avatarPath = "split_part(split_part(" + alias + ".avatar_url, '#', 1), '?', 1)";
        String expectedPath = "'/api/v1/files/' || a.storage_key";
        return """
            AND NOT EXISTS (
                SELECT 1 FROM __TABLE__ __ALIAS__
                WHERE __AVATAR_PATH__ ~* (
                    SELECT string_agg(
                        '(?:' || CASE
                            WHEN substr(__EXPECTED_PATH__, positions.pos, 1) = '.' THEN '[.]'
                            ELSE substr(__EXPECTED_PATH__, positions.pos, 1)
                        END || '|%' || lpad(to_hex(ascii(substr(__EXPECTED_PATH__, positions.pos, 1))), 2, '0') || ')',
                        '' ORDER BY positions.pos
                    ) || '$'
                    FROM generate_series(1, char_length(__EXPECTED_PATH__)) AS positions(pos)
                )
            )
            """.replace("__TABLE__", table)
                .replace("__ALIAS__", alias)
                .replace("__AVATAR_PATH__", avatarPath)
                .replace("__EXPECTED_PATH__", expectedPath);
    }

    private static final String SELECT_CANDIDATES = """
            SELECT a.id, a.storage_key
            FROM message_attachments a
            LEFT JOIN messages m ON m.id = a.message_id
            WHERE %s
            ORDER BY a.created_at, a.id
            LIMIT ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final StorageService storageService;
    private final RetentionProperties properties;

    public RetentionAttachmentCleaner(JdbcTemplate jdbcTemplate,
                               StorageService storageService,
                               RetentionProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.storageService = storageService;
        this.properties = properties;
    }

    public RetentionJobRunner.JobRunResult run(boolean dryRun) {
        return run(dryRun, null, 0L, jdbcTemplate, queue(jdbcTemplate));
    }

    /** Dry-run/plain variant on the supplied template (advisory-lock-owning connection). */
    public RetentionJobRunner.JobRunResult run(boolean dryRun, JdbcTemplate jdbc) {
        return run(dryRun, null, 0L, jdbc, queue(jdbc));
    }

    public RetentionJobRunner.JobRunResult run(TransactionTemplate transactionTemplate, long statementTimeoutMs) {
        return run(false, transactionTemplate, statementTimeoutMs, jdbcTemplate, queue(jdbcTemplate));
    }

    /**
     * Runs on a transaction template and template that share the connection
     * owning the retention sweep advisory lock, so no second pooled connection
     * is needed while the lock is held.
     */
    public RetentionJobRunner.JobRunResult run(TransactionTemplate transactionTemplate, long statementTimeoutMs,
                                               JdbcTemplate jdbc) {
        return run(false, transactionTemplate, statementTimeoutMs, jdbc, queue(jdbc));
    }

    private RetentionStorageDeleteQueue queue(JdbcTemplate jdbc) {
        return new RetentionStorageDeleteQueue(jdbc, storageService);
    }

    private RetentionJobRunner.JobRunResult run(
            boolean dryRun, TransactionTemplate transactionTemplate, long statementTimeoutMs,
            JdbcTemplate jdbcTemplate, RetentionStorageDeleteQueue storageDeleteQueue) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime unboundCutoff = now.minusHours(properties.getJobs().getAttachments().getUnboundHours());
        OffsetDateTime tombstoneCutoff = now.minusDays(
                properties.getJobs().getAttachments().getDeletedMessageDays());
        int batchSize = properties.getBatchSize();

        if (dryRun) {
            String countSql = "SELECT count(*) FROM (" + SELECT_CANDIDATES.formatted(CANDIDATE_PREDICATE)
                    + ") candidates";
            Integer count = jdbcTemplate.queryForObject(countSql, Integer.class,
                    unboundCutoff, tombstoneCutoff, batchSize);
            return new RetentionJobRunner.JobRunResult(count == null ? 0 : count, 0, 0);
        }

        String candidateSql = transactionTemplate == null
                ? """
                    WITH candidates AS MATERIALIZED (
                        SELECT a.ctid, a.id, a.storage_key
                        FROM message_attachments a
                        LEFT JOIN messages m ON m.id = a.message_id
                        WHERE %s
                        ORDER BY a.created_at, a.id
                        LIMIT ?
                        FOR UPDATE OF a SKIP LOCKED
                    )
                    SELECT id, storage_key FROM candidates
                    """.formatted(CANDIDATE_PREDICATE)
                : SELECT_CANDIDATES.formatted(CANDIDATE_PREDICATE);
        List<FileRow> candidates = jdbcTemplate.query(candidateSql,
                (rs, rowNum) -> new FileRow(rs.getObject("id", UUID.class), rs.getString("storage_key")),
                unboundCutoff, tombstoneCutoff, batchSize);

        int rows = 0;
        int files = 0;
        int errors = 0;
        int[] retried = storageDeleteQueue.drain("attachments/", batchSize);
        files += retried[0];
        errors += retried[1];
        for (FileRow row : candidates) {
            try {
                String deletedKey;
                if (transactionTemplate != null) {
                    deletedKey = transactionTemplate.execute(status -> {
                        jdbcTemplate.execute("SET LOCAL statement_timeout = " + statementTimeoutMs);
                        return deleteAttachmentInTransaction(row, unboundCutoff, tombstoneCutoff,
                                jdbcTemplate, storageDeleteQueue);
                    });
                } else {
                    deletedKey = deleteAttachmentInTransaction(row, unboundCutoff, tombstoneCutoff,
                            jdbcTemplate, storageDeleteQueue);
                }
                if (deletedKey != null) {
                    rows++;
                    if (storageDeleteQueue.deletePending(deletedKey)) {
                        files++;
                    } else {
                        errors++;
                    }
                }
            } catch (RuntimeException failure) {
                errors++;
                log.warn("Retention attachment cleanup skipped one file ({})",
                        failure.getClass().getSimpleName());
            }
        }
        return new RetentionJobRunner.JobRunResult(rows, files, errors);
    }

    private String deleteAttachmentInTransaction(
            FileRow row, OffsetDateTime unboundCutoff, OffsetDateTime tombstoneCutoff,
            JdbcTemplate jdbcTemplate, RetentionStorageDeleteQueue storageDeleteQueue) {
        List<String> lockedKeys = jdbcTemplate.query("""
                SELECT a.storage_key
                FROM message_attachments a
                LEFT JOIN messages m ON m.id = a.message_id
                WHERE a.id = ? AND a.storage_key = ?
                  AND %s
                FOR UPDATE OF a SKIP LOCKED
                """.formatted(CANDIDATE_PREDICATE),
                (rs, n) -> rs.getString(1), row.id(), row.storageKey(), unboundCutoff, tombstoneCutoff);
        if (lockedKeys.isEmpty()) {
            return null;
        }
        int updated = jdbcTemplate.update("""
                DELETE FROM message_attachments a
                WHERE a.id = ? AND a.storage_key = ?
                  AND (
                      (a.message_id IS NULL AND a.created_at <= ?)
                      OR EXISTS (
                          SELECT 1 FROM messages m
                          WHERE m.id = a.message_id AND m.deleted_at IS NOT NULL AND m.deleted_at <= ?
                      )
                  )
                  %s
                """.formatted(REFERENCE_GUARD),
                row.id(), row.storageKey(), unboundCutoff, tombstoneCutoff);
        if (updated != 1) {
            return null;
        }
        // Enqueue in the deleting transaction so the cleanup obligation commits
        // with the row; the object is removed only after this commit returns.
        storageDeleteQueue.enqueue(lockedKeys.get(0));
        return lockedKeys.get(0);
    }

    private record FileRow(UUID id, String storageKey) {
    }
}
