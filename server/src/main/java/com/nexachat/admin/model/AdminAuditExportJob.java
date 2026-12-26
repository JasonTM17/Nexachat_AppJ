package com.nexachat.admin.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.ops.support.ScheduledAdvisoryLock;
import com.nexachat.ops.support.ScheduledLockIds;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import java.sql.Connection;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import com.nexachat.admin.config.AdminAuditProperties;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.support.AdminAuditCsv;
/**
 * Background worker for asynchronous audit CSV exports.
 *
 * <p>The poll runs on a dedicated single-thread scheduler (not the shared
 * {@code @Scheduled} executor), so a long export never delays the
 * sub-second alert/safety drains or the quota flush. Each poll drains
 * {@code QUEUED} jobs under a cluster advisory lock, stops claiming further
 * jobs once a short wall-clock budget is spent (after at least one job), and
 * releases the lock so other instances can make progress.
 *
 * <p>Jobs are claimed atomically with {@code FOR UPDATE SKIP LOCKED}, read the
 * audit log in keyset chunks (never one unbounded query), persist progress per
 * chunk and cap output at {@link AdminAuditProperties#HARD_MAX_ROWS} rows and
 * the configured UTF-8 content budget ({@code export-max-content-bytes}, 16 MiB
 * default, 8 MiB on Render). The CSV is built once and bound once, with its
 * UTF-8 length counted without allocating a separate encoded copy. Stale
 * {@code RUNNING} jobs are re-queued after ten minutes; expired {@code READY}
 * jobs lose their content and become {@code EXPIRED}.
 */
@Component
@Profile("!test")
public class AdminAuditExportJob {

    private static final Logger log = LoggerFactory.getLogger(AdminAuditExportJob.class);

    static final int CHUNK_SIZE = 500;
    private static final int MAX_JOBS_PER_POLL = 10;
    static final long POLL_BUDGET_NANOS = Duration.ofSeconds(2).toNanos();
    public static final String SCHEDULER_THREAD_PREFIX = "admin-audit-export-";
    private static final Duration STALE_RUNNING_AFTER = Duration.ofMinutes(10);
    private static final Duration TERMINAL_RETENTION = Duration.ofDays(30);
    private static final long HOUSEKEEPING_INTERVAL_NANOS = Duration.ofSeconds(60).toNanos();
    private volatile long lastHousekeepingNanos;

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final ObjectMapper objectMapper;
    private final AdminAuditProperties properties;
    private final ScheduledAdvisoryLock advisoryLock;
    private final Object lifecycleLock = new Object();
    private ThreadPoolTaskScheduler scheduler;
    private ScheduledFuture<?> pollFuture;

    public AdminAuditExportJob(JdbcTemplate jdbc, AdminAuditService audit,
                               ObjectMapper objectMapper, AdminAuditProperties properties,
                               ScheduledAdvisoryLock advisoryLock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.advisoryLock = advisoryLock;
    }

    @PostConstruct
    public void start() {
        if (!properties.exportEnabled()) {
            return;
        }
        ThreadPoolTaskScheduler taskScheduler = newTaskScheduler();
        synchronized (lifecycleLock) {
            scheduler = taskScheduler;
            pollFuture = taskScheduler.scheduleWithFixedDelay(
                    this::scheduledPoll,
                    Instant.now(),
                    Duration.ofMillis(properties.exportPollIntervalMs()));
            if (pollFuture == null) {
                log.warn("Audit export poller was not accepted by its scheduler");
            }
        }
    }

    @PreDestroy
    public void stop() {
        ThreadPoolTaskScheduler taskScheduler;
        synchronized (lifecycleLock) {
            taskScheduler = scheduler;
            scheduler = null;
            pollFuture = null;
        }
        if (taskScheduler != null) {
            taskScheduler.shutdown();
        }
    }

    /**
     * One scheduled poll. Kept public so integration tests can drive it
     * deterministically without waiting for the dedicated scheduler thread.
     */
    public void scheduledPoll() {
        if (!properties.exportEnabled()) {
            return;
        }
        try {
            long nowNanos = System.nanoTime();
            boolean housekeepingDue = lastHousekeepingNanos == 0L
                    || nowNanos - lastHousekeepingNanos >= HOUSEKEEPING_INTERVAL_NANOS;
            // Run every statement on the connection that owns the session
            // advisory lock: opening a second pooled connection while this one
            // is pinned idle can starve or time out under pool saturation.
            Boolean acquired = advisoryLock.withLock(ScheduledLockIds.ADMIN_AUDIT_EXPORT, connection -> {
                JdbcTemplate lockedJdbc = onLockedConnection(connection);
                if (housekeepingDue) {
                    housekeeping(lockedJdbc);
                }
                processQueued(lockedJdbc, POLL_BUDGET_NANOS);
                return Boolean.TRUE;
            });
            if (housekeepingDue && Boolean.TRUE.equals(acquired)) {
                lastHousekeepingNanos = nowNanos;
            }
        } catch (RuntimeException failure) {
            log.warn("Audit export poll failed ({})", failure.getClass().getSimpleName());
        }
    }

    /**
     * Expires stale artifacts, re-queues abandoned jobs and processes queued
     * jobs (at most {@value #MAX_JOBS_PER_POLL} per call). Public so tests can
     * drive the worker deterministically without the scheduler.
     *
     * @return number of jobs attempted in this drain
     */
    public int drainQueue() {
        housekeeping(jdbc);
        return processQueued(jdbc, 0L);
    }

    /** JdbcTemplate over the lock-owning connection; close() is suppressed so withLock releases it. */
    private static JdbcTemplate onLockedConnection(Connection connection) {
        return new JdbcTemplate(new SingleConnectionDataSource(connection, true));
    }

    /**
     * Processes queued jobs up to {@value #MAX_JOBS_PER_POLL} per call. A
     * positive {@code budgetNanos} bounds scheduled polls: after the first job
     * no new job is claimed once the wall-clock budget is spent, so the lock
     * and connection are released for the next tick.
     */
    private int processQueued(JdbcTemplate jdbc, long budgetNanos) {
        long startedNanos = budgetNanos > 0L ? System.nanoTime() : 0L;
        int processed = 0;
        for (int i = 0; i < MAX_JOBS_PER_POLL; i++) {
            if (budgetNanos > 0L && processed > 0
                    && System.nanoTime() - startedNanos >= budgetNanos) {
                break;
            }
            if (!processNextQueued(jdbc)) {
                break;
            }
            processed++;
        }
        return processed;
    }

    private void housekeeping(JdbcTemplate jdbc) {
        Instant staleCutoff = Timestamp.from(Instant.now().minus(STALE_RUNNING_AFTER)).toInstant();
        jdbc.update("""
                UPDATE admin_audit_exports
                SET status = 'QUEUED', started_at = NULL
                WHERE status = 'RUNNING' AND started_at < ?
                """, Timestamp.from(staleCutoff));
        jdbc.update("""
                UPDATE admin_audit_exports
                SET status = 'EXPIRED', content = NULL, byte_size = NULL
                WHERE status = 'READY' AND expires_at IS NOT NULL AND expires_at <= now()
                """);
        jdbc.update("""
                DELETE FROM admin_audit_exports
                WHERE status IN ('EXPIRED', 'FAILED')
                  AND COALESCE(finished_at, created_at) < ?
                """, Timestamp.from(Instant.now().minus(TERMINAL_RETENTION)));
    }

    private boolean processNextQueued(JdbcTemplate jdbc) {
        List<ClaimedJob> claimed = jdbc.query("""
                UPDATE admin_audit_exports
                SET status = 'RUNNING', started_at = now()
                WHERE id = (
                    SELECT id FROM admin_audit_exports
                    WHERE status = 'QUEUED'
                    ORDER BY created_at, id
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                )
                RETURNING id, filters::text AS filters, max_rows
                """, (rs, rowNum) -> new ClaimedJob(
                rs.getObject("id", UUID.class),
                rs.getString("filters"),
                rs.getInt("max_rows")));
        if (claimed.isEmpty()) {
            return false;
        }
        ClaimedJob job = claimed.getFirst();
        try {
            runJob(job, jdbc);
        } catch (RuntimeException failure) {
            markFailed(job.id(), failure, jdbc);
        }
        return true;
    }

    private void runJob(ClaimedJob job, JdbcTemplate jdbc) {
        AdminAuditFilters filters = AdminAuditFilters.parseJson(job.filtersJson(), objectMapper);
        int maxRows = Math.min(Math.max(job.maxRows(), 1), AdminAuditProperties.HARD_MAX_ROWS);
        int maxContentBytes = properties.exportMaxContentBytes();
        long counted = audit.count(filters, jdbc);
        int totalRows = (int) Math.min(counted, maxRows);
        jdbc.update("UPDATE admin_audit_exports SET total_rows = ? WHERE id = ? AND status = 'RUNNING'",
                totalRows, job.id());

        StringBuilder csv = new StringBuilder(AdminAuditCsv.headerLine());
        long contentBytes = AdminAuditCsv.utf8Length(csv);
        int written = 0;
        Long beforeId = null;
        while (written < maxRows) {
            int want = Math.min(CHUNK_SIZE, maxRows - written);
            List<AdminAuditService.Entry> chunk = audit.exportChunk(filters, beforeId, want, jdbc);
            if (chunk.isEmpty()) {
                break;
            }
            contentBytes += AdminAuditCsv.appendRows(csv, chunk, objectMapper);
            written += chunk.size();
            beforeId = chunk.getLast().id();
            if (contentBytes > maxContentBytes) {
                throw new IllegalStateException("Export exceeds maximum content size");
            }
            jdbc.update("""
                    UPDATE admin_audit_exports
                    SET processed_rows = ?, row_count = ?
                    WHERE id = ? AND status = 'RUNNING'
                    """, written, written, job.id());
            if (chunk.size() < want) {
                break;
            }
        }

        // Bind one String and its pre-counted UTF-8 length: no getBytes() copy,
        // no second toString(), and the builder buffer is released before the
        // JDBC driver encodes the parameter.
        String content = csv.toString();
        csv = null;
        if (contentBytes > maxContentBytes) {
            throw new IllegalStateException("Export exceeds maximum content size");
        }
        Instant now = Instant.now();
        Instant expiresAt = now.plus(Duration.ofHours(properties.exportExpiryHours()));
        jdbc.update("""
                UPDATE admin_audit_exports
                SET status = 'READY', row_count = ?, processed_rows = ?, total_rows = ?,
                    content = ?, byte_size = ?, error = NULL, finished_at = ?, expires_at = ?
                WHERE id = ? AND status = 'RUNNING'
                """, written, written, totalRows, content, contentBytes,
                Timestamp.from(now), Timestamp.from(expiresAt), job.id());
    }

    private void markFailed(UUID jobId, RuntimeException failure, JdbcTemplate jdbc) {
        String message = failure.getClass().getSimpleName();
        if (failure.getMessage() != null && !failure.getMessage().isBlank()) {
            String detail = failure.getMessage().replaceAll("[\\p{Cntrl}]", " ");
            message = message + ": " + detail;
        }
        if (message.length() > 500) {
            message = message.substring(0, 500);
        }
        try {
            jdbc.update("""
                    UPDATE admin_audit_exports
                    SET status = 'FAILED', error = ?, content = NULL, byte_size = NULL,
                        finished_at = now(), expires_at = NULL
                    WHERE id = ? AND status = 'RUNNING'
                    """, message, jobId);
        } catch (RuntimeException updateFailure) {
            log.warn("Could not mark audit export failed ({})",
                    updateFailure.getClass().getSimpleName());
        }
        log.warn("Audit export {} failed ({})", jobId, failure.getClass().getSimpleName());
    }

    private static ThreadPoolTaskScheduler newTaskScheduler() {
        ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
        taskScheduler.setPoolSize(1);
        taskScheduler.setThreadNamePrefix(SCHEDULER_THREAD_PREFIX);
        taskScheduler.setRemoveOnCancelPolicy(true);
        taskScheduler.setWaitForTasksToCompleteOnShutdown(false);
        taskScheduler.initialize();
        return taskScheduler;
    }

    private record ClaimedJob(UUID id, String filtersJson, int maxRows) {
    }
}
