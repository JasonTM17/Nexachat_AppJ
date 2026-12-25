package com.nexachat.retention.service;

import com.nexachat.attachment.support.PendingPresignStore;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.ops.support.ScheduledAdvisoryLock;
import com.nexachat.ops.support.ScheduledLockIds;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.Connection;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import com.nexachat.retention.config.RetentionProperties;
import com.nexachat.retention.exception.RetentionFeedCleaner;
import com.nexachat.retention.support.RetentionStorageDeleteQueue;
/** Runs one bounded, skip-locked batch for each enabled retention job. */
@Component("retentionJobRunner")
@Profile("!test")
public class RetentionJobRunner {

    private static final Logger log = LoggerFactory.getLogger(RetentionJobRunner.class);

    private static final String ROWS_DELETED = "nexachat.retention.rows.deleted";
    private static final String ROWS_OBSERVED = "nexachat.retention.rows.observed";
    private static final String FILES_DELETED = "nexachat.retention.files.deleted";
    private static final String JOB_RUNS = "nexachat.retention.job.runs";
    private static final String JOB_ERRORS = "nexachat.retention.job.errors";

    private final JdbcTemplate jdbcTemplate;
    private final RetentionProperties properties;
    private final SyncProperties syncProperties;
    private final RetentionAttachmentCleaner attachmentCleaner;
    private final RetentionPollCleaner pollCleaner;
    private final RetentionFeedCleaner feedCleaner;
    private final MeterRegistry meterRegistry;
    private final TransactionTemplate transactionTemplate;
    private final ScheduledAdvisoryLock advisoryLock;
    private final ObjectProvider<StorageService> storageServiceProvider;
    private final ObjectProvider<PendingPresignStore> pendingPresignStoreProvider;

    public RetentionJobRunner(JdbcTemplate jdbcTemplate,
                              RetentionProperties properties,
                              SyncProperties syncProperties,
                              RetentionAttachmentCleaner attachmentCleaner,
                              RetentionPollCleaner pollCleaner,
                              RetentionFeedCleaner feedCleaner,
                              MeterRegistry meterRegistry,
                              PlatformTransactionManager transactionManager,
                              ScheduledAdvisoryLock advisoryLock,
                              ObjectProvider<StorageService> storageServiceProvider,
                              ObjectProvider<PendingPresignStore> pendingPresignStoreProvider) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.syncProperties = syncProperties;
        this.attachmentCleaner = attachmentCleaner;
        this.pollCleaner = pollCleaner;
        this.feedCleaner = feedCleaner;
        this.meterRegistry = meterRegistry;
        this.advisoryLock = advisoryLock;
        this.storageServiceProvider = storageServiceProvider;
        this.pendingPresignStoreProvider = pendingPresignStoreProvider;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.transactionTemplate.setTimeout(properties.getTransactionTimeoutSeconds());
    }

    @Scheduled(fixedDelayString = "${nexachat.retention.interval-ms:3600000}")
    public void scheduledSweep() {
        // Hold the session advisory lock and run every job statement (including
        // each job's transaction) on the same physical connection: pinning one
        // pooled connection idle while jobs check out others can starve or time
        // out under pool saturation.
        advisoryLock.withLock(ScheduledLockIds.RETENTION_SWEEP, connection ->
                runEnabledJobs(RunContext.onConnection(
                        connection, properties.getTransactionTimeoutSeconds())));
    }

    /**
     * Execution scope for one job run. {@code singleConnection} scopes run on
     * a {@link SingleConnectionDataSource} built over the connection that owns
     * the retention advisory lock, so every statement and per-job transaction
     * uses that one connection; the pooled scope keeps the legacy field-backed
     * templates for direct {@code runNow}/{@code runEnabledJobs} callers.
     */
    private record RunContext(JdbcTemplate jdbc, TransactionTemplate transaction, boolean singleConnection) {
        static RunContext onConnection(Connection connection, int transactionTimeoutSeconds) {
            SingleConnectionDataSource dataSource = new SingleConnectionDataSource(connection, true);
            TransactionTemplate transaction = new TransactionTemplate(
                    new DataSourceTransactionManager(dataSource));
            transaction.setTimeout(transactionTimeoutSeconds);
            return new RunContext(new JdbcTemplate(dataSource), transaction, true);
        }
    }

    private RunContext pooledContext() {
        return new RunContext(jdbcTemplate, transactionTemplate, false);
    }

    /**
     * Read-only dry-run preview of every retention policy: executes each job's
     * existing dry-run count path (same predicates, bounded by the configured
     * batch size) without deleting rows, regardless of the global/job enable
     * switches so operators can see what would be eligible.
     */
    public List<JobPreview> previewAll() {
        List<JobPreview> previews = new ArrayList<>(Job.values().length);
        for (Job job : Job.values()) {
            try {
                JobRunResult result = runNow(job, true);
                previews.add(new JobPreview(job.id(), result.rowsAffected(),
                        properties.isJobEnabled(job), null));
            } catch (RuntimeException failure) {
                log.warn("Retention preview failed for {} ({})", job.id(),
                        failure.getClass().getSimpleName());
                previews.add(new JobPreview(job.id(), 0, properties.isJobEnabled(job),
                        failure.getClass().getSimpleName()));
            }
        }
        return List.copyOf(previews);
    }

    /** One policy's dry-run preview row. */
    public record JobPreview(String job, int eligibleRows, boolean enabled, String error) {
    }

    /** Returns no results while the global safety switch is off. */
    public Map<Job, JobRunResult> runEnabledJobs() {
        return runEnabledJobs(pooledContext());
    }

    private Map<Job, JobRunResult> runEnabledJobs(RunContext context) {
        if (!properties.isEnabled()) {
            return Map.of();
        }
        Map<Job, JobRunResult> results = new EnumMap<>(Job.class);
        for (Job job : Job.values()) {
            if (!properties.isJobEnabled(job)) {
                continue;
            }
            try {
                results.put(job, runNow(job, properties.isDryRun(), context));
            } catch (RuntimeException failure) {
                log.warn("Retention job {} failed ({})", job.id(), failure.getClass().getSimpleName());
            }
        }
        return Map.copyOf(results);
    }

    /** Executes one job batch; package visibility keeps it an internal operator/test seam. */
    public JobRunResult runNow(Job job, boolean dryRun) {
        return runNow(job, dryRun, pooledContext());
    }

    private JobRunResult runNow(Job job, boolean dryRun, RunContext context) {
        JdbcTemplate jdbc = context.jdbc();
        TransactionTemplate transaction = context.transaction();
        try {
            JobRunResult result;
            if (job == Job.PRESIGNED_UPLOADS) {
                // Reservation rows commit before object removal; failed object cleanup stays queued.
                result = purgeExpiredPresignedUploads(dryRun, context);
            } else if (!dryRun && job == Job.ATTACHMENTS) {
                result = context.singleConnection()
                        ? attachmentCleaner.run(transaction, properties.getStatementTimeoutMs(), jdbc)
                        : attachmentCleaner.run(transaction, properties.getStatementTimeoutMs());
            } else if (!dryRun && job == Job.PUBLIC_FEED) {
                result = context.singleConnection()
                        ? feedCleaner.run(transaction, properties.getStatementTimeoutMs(), jdbc)
                        : feedCleaner.run(transaction, properties.getStatementTimeoutMs());
            } else {
                result = transaction.execute(status -> {
                    jdbc.execute("SET LOCAL statement_timeout = " + properties.getStatementTimeoutMs());
                    return execute(job, dryRun, context);
                });
            }
            if (result == null) {
                throw new IllegalStateException("Retention transaction returned no result");
            }
            recordSuccess(job, result, dryRun);
            return result;
        } catch (RuntimeException failure) {
            meterRegistry.counter(JOB_RUNS, "job", job.id(), "outcome", "failure").increment();
            meterRegistry.counter(JOB_ERRORS, "job", job.id()).increment();
            log.warn("Retention job {} failed ({})", job.id(), failure.getClass().getSimpleName());
            throw failure;
        }
    }

    private JobRunResult execute(Job job, boolean dryRun, RunContext context) {
        JdbcTemplate jdbc = context.jdbc();
        return switch (job) {
            case JOIN_REQUESTS -> deleteBatch(jdbc, "group_join_requests",
                    "candidate.status IN ('APPROVED', 'REJECTED') AND candidate.reviewed_at <= ?",
                    "candidate.reviewed_at, candidate.id",
                    cutoffDays(properties.getJobs().getJoinRequests().getRetentionDays()), dryRun);
            case INVITE_BANS -> deleteBatch(jdbc, "group_invite_bans", """
                            candidate.invite_link_id IS NOT NULL
                            AND NOT EXISTS (
                                SELECT 1 FROM group_join_requests pending
                                WHERE pending.conversation_id = candidate.conversation_id
                                  AND pending.user_id = candidate.user_id
                                  AND pending.invite_link_id = candidate.invite_link_id
                                  AND pending.status = 'PENDING'
                            )
                            AND EXISTS (
                                SELECT 1 FROM group_invite_links l
                                WHERE l.id = candidate.invite_link_id AND (
                                    l.revoked_at <= ? OR l.expires_at <= ?
                                    OR (l.max_uses IS NOT NULL AND l.use_count >= l.max_uses AND l.updated_at <= ?)
                                )
                            )
                            """, "candidate.created_at, candidate.id",
                    repeat(cutoffDays(properties.getJobs().getInviteLinks().getGraceDays()), 3), dryRun);
            case INVITE_LINKS -> deleteBatch(jdbc, "group_invite_links", """
                            (
                                candidate.revoked_at <= ? OR candidate.expires_at <= ?
                                OR (candidate.max_uses IS NOT NULL AND candidate.use_count >= candidate.max_uses
                                    AND candidate.updated_at <= ?)
                            )
                            AND NOT EXISTS (
                                SELECT 1 FROM group_join_requests jr WHERE jr.invite_link_id = candidate.id
                            )
                            AND NOT EXISTS (
                                SELECT 1 FROM group_invite_bans b WHERE b.invite_link_id = candidate.id
                            )
                            """, "candidate.updated_at, candidate.id",
                    repeat(cutoffDays(properties.getJobs().getInviteLinks().getGraceDays()), 3), dryRun);
            case IDEMPOTENCY -> deleteBatch(jdbc, "request_idempotency",
                    "candidate.created_at <= ?", "candidate.created_at, candidate.user_id, candidate.key",
                    cutoffHours(properties.getJobs().getIdempotency().getTtlHours()), dryRun);
            case REFRESH_TOKENS -> deleteBatch(jdbc, "refresh_tokens",
                    "candidate.expires_at <= ? OR candidate.revoked_at <= ?",
                    "LEAST(candidate.expires_at, COALESCE(candidate.revoked_at, 'infinity'::timestamptz)), candidate.id",
                    repeat(cutoffDays(properties.getJobs().getRefreshTokens().getRetentionDays()), 2), dryRun);
            case DEVICE_TOKENS -> deleteBatch(jdbc, "user_device_tokens", """
                            (candidate.last_used_at IS NOT NULL AND candidate.last_used_at <= ?)
                            OR (candidate.last_used_at IS NULL AND candidate.updated_at <= ?)
                            """, "COALESCE(candidate.last_used_at, candidate.updated_at), candidate.id",
                    repeat(cutoffDays(properties.getJobs().getDeviceTokens().getStaleDays()), 2), dryRun);
            case REMINDERS -> deleteBatch(jdbc, "conversation_reminders",
                    "candidate.repeat_rule = 'NONE' AND candidate.fired_at IS NOT NULL AND candidate.fired_at <= ?",
                    "candidate.fired_at, candidate.id",
                    cutoffDays(properties.getJobs().getReminders().getRetentionDays()), dryRun);
            case POLLS -> context.singleConnection() ? pollCleaner.run(dryRun, jdbc) : pollCleaner.run(dryRun);
            case CALL_RECORDS -> deleteBatch(jdbc, "call_records",
                    "candidate.state = 'ENDED' AND candidate.ended_at <= ?",
                    "candidate.ended_at, candidate.call_id",
                    cutoffDays(properties.getJobs().getCallRecords().getRetentionDays()), dryRun);
            case ATTACHMENTS -> context.singleConnection() ? attachmentCleaner.run(dryRun, jdbc) : attachmentCleaner.run(dryRun);
            case MESSAGE_TOMBSTONES -> purgeMessageTombstones(dryRun, jdbc);
            case REACTION_EVENTS -> deleteBatch(jdbc, "reaction_events",
                    "candidate.created_at <= ?", "candidate.created_at, candidate.id",
                    cutoffDays(syncProperties.getReactionRetentionDays()), dryRun);
            case SUMMARIES -> deleteBatch(jdbc, "message_summaries",
                    "candidate.expires_at <= ?", "candidate.expires_at, candidate.id", now(), dryRun);
            case SUMMARY_LIMITS -> deleteLimits(jdbc, "summary_request_limits",
                    properties.getJobs().getSummaryLimits(), dryRun);
            case RAG_CACHE -> deleteBatch(jdbc, "rag_ask_cache",
                    "candidate.expires_at <= ?", "candidate.expires_at, candidate.id", now(), dryRun);
            case RAG_LIMITS -> deleteLimits(jdbc, "rag_ask_request_limits",
                    properties.getJobs().getRagLimits(), dryRun);
            case TRANSLATION_CACHE -> deleteBatch(jdbc, "message_translations",
                    "candidate.expires_at <= ?", "candidate.expires_at, candidate.message_id", now(), dryRun);
            case TRANSLATION_LIMITS -> deleteLimits(jdbc, "translate_request_limits",
                    properties.getJobs().getTranslationLimits(), dryRun);
            case PUBLIC_FEED -> context.singleConnection() ? feedCleaner.run(dryRun, jdbc) : feedCleaner.run(dryRun);
            case PRESIGNED_UPLOADS -> purgeExpiredPresignedUploads(dryRun, context);
        };
    }

    /**
     * Bounded {@code SKIP LOCKED} purge of expired presigned-upload reservations
     * (V63). Allow at least an hour after expiry for in-flight finalization.
     * Reservation rows are deleted and unreferenced storage keys are enqueued
     * on {@code pending_storage_deletions} in one transaction, so a rollback
     * keeps the reservation and object intact; queued objects are removed only
     * after that commit.
     */
    private JobRunResult purgeExpiredPresignedUploads(boolean dryRun, RunContext context) {
        JdbcTemplate jdbc = context.jdbc();
        TransactionTemplate transaction = context.transaction();
        boolean singleConnection = context.singleConnection();
        PendingPresignStore store = pendingPresignStoreProvider == null
                ? null : pendingPresignStoreProvider.getIfAvailable();
        if (store == null) {
            return new JobRunResult(0, 0, 0);
        }
        StorageService storageService = storageServiceProvider == null
                ? null : storageServiceProvider.getIfAvailable();
        OffsetDateTime cutoff = OffsetDateTime.now(ZoneOffset.UTC)
                .minusHours(properties.getJobs().getPresignedUploads().getGraceHours());
        int batchSize = properties.getBatchSize();
        if (dryRun) {
            Integer observed = transaction.execute(status -> {
                jdbc.execute("SET LOCAL statement_timeout = " + properties.getStatementTimeoutMs());
                return singleConnection
                        ? store.countExpired(cutoff, batchSize, jdbc)
                        : store.countExpired(cutoff, batchSize);
            });
            return new JobRunResult(observed == null ? 0 : observed, 0, 0);
        }
        RetentionStorageDeleteQueue storageDeleteQueue = storageService == null
                ? null : new RetentionStorageDeleteQueue(jdbc, storageService);
        List<String> deletedKeys = transaction.execute(status -> {
            jdbc.execute("SET LOCAL statement_timeout = " + properties.getStatementTimeoutMs());
            List<String> keys = singleConnection
                    ? store.deleteExpiredReturningStorageKeys(cutoff, batchSize, jdbc)
                    : store.deleteExpiredReturningStorageKeys(cutoff, batchSize);
            if (keys == null || keys.isEmpty()) {
                return List.of();
            }
            if (storageDeleteQueue != null) {
                for (String key : keys) {
                    if (key == null || key.isBlank()) {
                        continue;
                    }
                    boolean referenced = singleConnection
                            ? store.isStorageKeyReferenced(key, jdbc)
                            : store.isStorageKeyReferenced(key);
                    if (!referenced) {
                        storageDeleteQueue.enqueue(key);
                    }
                }
            }
            return keys;
        });
        int rows = deletedKeys == null ? 0 : deletedKeys.size();
        int files = 0;
        int errors = 0;
        if (storageDeleteQueue != null) {
            int[] attachments = storageDeleteQueue.drain("attachments/", batchSize);
            int[] feed = storageDeleteQueue.drain("feed/", batchSize);
            int[] wallpapers = storageDeleteQueue.drain("wallpapers/", batchSize);
            files = attachments[0] + feed[0] + wallpapers[0];
            errors = attachments[1] + feed[1] + wallpapers[1];
        }
        return new JobRunResult(rows, files, errors);
    }

    private JobRunResult deleteLimits(JdbcTemplate jdbcTemplate, String table,
                                      RetentionProperties.Limits limits, boolean dryRun) {
        return deleteBatch(jdbcTemplate, table, """
                        (candidate.window_type = 'MINUTE' AND candidate.window_start <= ?)
                        OR (candidate.window_type = 'DAY' AND candidate.window_start <= ?)
                        """, "candidate.window_start, candidate.window_type, candidate.user_id",
                cutoffDays(limits.getMinuteRetentionDays()),
                cutoffDays(limits.getDayRetentionDays()), dryRun);
    }

    private JobRunResult purgeMessageTombstones(boolean dryRun, JdbcTemplate jdbcTemplate) {
        OffsetDateTime cutoff = cutoffDays(properties.getJobs().getMessageTombstones().getRetentionDays());
        String predicate = """
                candidate.deleted_at IS NOT NULL AND candidate.deleted_at <= ?
                AND (
                    candidate.content IS NOT NULL OR candidate.mention_all
                    OR EXISTS (SELECT 1 FROM message_embeddings e WHERE e.message_id = candidate.id)
                    OR EXISTS (SELECT 1 FROM message_mentions m WHERE m.message_id = candidate.id)
                )
                """;
        if (dryRun) {
            Integer candidates = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM (
                        SELECT candidate.id FROM messages candidate WHERE %s
                        ORDER BY candidate.deleted_at, candidate.id LIMIT ?
                    ) selected
                    """.formatted(predicate), Integer.class, cutoff, properties.getBatchSize());
            return new JobRunResult(candidates == null ? 0 : candidates, 0, 0);
        }

        // Lock order must match the writers': every message-writing
        // transaction locks the conversation row first, then the message.
        // The V47 ai-context trigger makes the UPDATE below take the parent
        // lock through the trigger, so locking candidates first would be an
        // messages->conversations inversion against delete/send transactions
        // (deadlock). parent_locks takes the distinct conversation rows in id
        // order before any message row is locked; locked then forces the
        // evaluation order through the join.
        Integer purged = jdbcTemplate.queryForObject("""
                WITH candidates AS MATERIALIZED (
                    SELECT candidate.id, candidate.conversation_id
                    FROM messages candidate
                    WHERE %s
                    ORDER BY candidate.deleted_at, candidate.id
                    LIMIT ?
                ), parent_locks AS MATERIALIZED (
                    SELECT conv.id
                    FROM conversations conv
                    WHERE conv.id IN (SELECT DISTINCT conversation_id FROM candidates)
                    ORDER BY conv.id
                    FOR UPDATE
                ), locked AS MATERIALIZED (
                    SELECT m.id
                    FROM candidates c
                    JOIN parent_locks pl ON pl.id = c.conversation_id
                    JOIN messages m ON m.id = c.id
                    ORDER BY m.id
                    FOR UPDATE OF m SKIP LOCKED
                ), cleared AS (
                    UPDATE messages m SET content = NULL, mention_all = FALSE
                    FROM locked c
                    WHERE m.id = c.id AND (m.content IS NOT NULL OR m.mention_all)
                    RETURNING 1
                ), embeddings AS (
                    DELETE FROM message_embeddings e USING locked c
                    WHERE e.message_id = c.id
                    RETURNING 1
                ), mentions AS (
                    DELETE FROM message_mentions mm USING locked c
                    WHERE mm.message_id = c.id
                    RETURNING 1
                )
                SELECT (SELECT count(*) FROM cleared)
                     + (SELECT count(*) FROM embeddings)
                     + (SELECT count(*) FROM mentions)
                """.formatted(predicate), Integer.class, cutoff, properties.getBatchSize());
        return new JobRunResult(purged == null ? 0 : purged, 0, 0);
    }

    private JobRunResult deleteBatch(JdbcTemplate jdbcTemplate,
                                    String table,
                                    String predicate,
                                    String orderBy,
                                    Object[] parameters,
                                    boolean dryRun) {
        int batchSize = properties.getBatchSize();
        if (dryRun) {
            Integer count = jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM (
                        SELECT 1 FROM %s candidate
                        WHERE %s
                        ORDER BY %s
                        LIMIT ?
                    ) selected
                    """.formatted(table, predicate, orderBy), Integer.class,
                    append(parameters, batchSize));
            return new JobRunResult(count == null ? 0 : count, 0, 0);
        }

        Integer count = jdbcTemplate.queryForObject("""
                WITH candidates AS MATERIALIZED (
                    SELECT candidate.ctid AS row_tid
                    FROM %s candidate
                    WHERE %s
                    ORDER BY %s
                    LIMIT ?
                    FOR UPDATE OF candidate SKIP LOCKED
                ), deleted AS (
                    DELETE FROM %s target USING candidates c
                    WHERE target.ctid = c.row_tid
                    RETURNING 1
                )
                SELECT count(*) FROM deleted
                """.formatted(table, predicate, orderBy, table), Integer.class,
                append(parameters, batchSize));
        return new JobRunResult(count == null ? 0 : count, 0, 0);
    }

    private JobRunResult deleteBatch(JdbcTemplate jdbcTemplate,
                                    String table,
                                    String predicate,
                                    String orderBy,
                                    Object parameter,
                                    boolean dryRun) {
        return deleteBatch(jdbcTemplate, table, predicate, orderBy,
                new Object[] {parameter}, dryRun);
    }

    private JobRunResult deleteBatch(JdbcTemplate jdbcTemplate,
                                    String table,
                                    String predicate,
                                    String orderBy,
                                    Object first,
                                    Object second,
                                    boolean dryRun) {
        return deleteBatch(jdbcTemplate, table, predicate, orderBy,
                new Object[] {first, second}, dryRun);
    }

    private JobRunResult deleteBatch(JdbcTemplate jdbcTemplate,
                                    String table,
                                    String predicate,
                                    String orderBy,
                                    Object first,
                                    Object second,
                                    Object third,
                                    boolean dryRun) {
        return deleteBatch(jdbcTemplate, table, predicate, orderBy,
                new Object[] {first, second, third}, dryRun);
    }

    private void recordSuccess(Job job, JobRunResult result, boolean dryRun) {
        String outcome = dryRun ? "dry_run" : result.errors() > 0 ? "partial" : "success";
        meterRegistry.counter(JOB_RUNS, "job", job.id(), "outcome", outcome).increment();
        if (dryRun) {
            increment(ROWS_OBSERVED, job, result.rowsAffected());
        } else {
            increment(ROWS_DELETED, job, result.rowsAffected());
            increment(FILES_DELETED, job, result.filesDeleted());
        }
        increment(JOB_ERRORS, job, result.errors());
    }

    private void increment(String metric, Job job, int amount) {
        if (amount > 0) {
            meterRegistry.counter(metric, "job", job.id()).increment(amount);
        }
    }

    private OffsetDateTime cutoffDays(int days) {
        return OffsetDateTime.now(ZoneOffset.UTC).minusDays(days);
    }

    private OffsetDateTime cutoffHours(int hours) {
        return OffsetDateTime.now(ZoneOffset.UTC).minus(Duration.ofHours(hours));
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    private static Object[] repeat(Object value, int times) {
        Object[] result = new Object[times];
        Arrays.fill(result, value);
        return result;
    }

    private static Object[] append(Object[] values, Object last) {
        Object[] result = Arrays.copyOf(values, values.length + 1);
        result[values.length] = last;
        return result;
    }

    public enum Job {
        JOIN_REQUESTS("join-requests"),
        INVITE_BANS("invite-bans"),
        INVITE_LINKS("invite-links"),
        IDEMPOTENCY("idempotency"),
        REFRESH_TOKENS("refresh-tokens"),
        DEVICE_TOKENS("device-tokens"),
        REMINDERS("reminders"),
        POLLS("polls"),
        CALL_RECORDS("call-records"),
        ATTACHMENTS("attachments"),
        MESSAGE_TOMBSTONES("message-tombstones"),
        REACTION_EVENTS("reaction-events"),
        SUMMARIES("summaries"),
        SUMMARY_LIMITS("summary-limits"),
        RAG_CACHE("rag-cache"),
        RAG_LIMITS("rag-limits"),
        TRANSLATION_CACHE("translation-cache"),
        TRANSLATION_LIMITS("translation-limits"),
        PUBLIC_FEED("public-feed"),
        PRESIGNED_UPLOADS("presigned-uploads");

        private final String id;

        Job(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }
    }

    public record JobRunResult(int rowsAffected, int filesDeleted, int errors) {
    }
}
