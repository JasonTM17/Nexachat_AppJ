package com.nexachat.admin.service;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.retention.service.RetentionJobRunner;
import com.nexachat.retention.config.RetentionProperties;
import com.nexachat.user.entity.User;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.dto.AdminAuditRequests;
import com.nexachat.admin.model.AdminLiveRole;
/**
 * ADMIN-only read-only retention preview: reuses each retention job's dry-run
 * predicate/count path, never deletes rows, records an audit row and is rate
 * limited + optionally purpose-bound.
 */
@Service
public class AdminRetentionService {

    private static final long PREVIEW_PER_MINUTE = 30;
    private static final long STATUS_PER_MINUTE = 60;

    private static final Map<String, String> TABLES = Map.ofEntries(
            Map.entry("join-requests", "group_join_requests"),
            Map.entry("invite-bans", "group_invite_bans"),
            Map.entry("invite-links", "group_invite_links"),
            Map.entry("idempotency", "request_idempotency"),
            Map.entry("refresh-tokens", "refresh_tokens"),
            Map.entry("device-tokens", "user_device_tokens"),
            Map.entry("reminders", "conversation_reminders"),
            Map.entry("polls", "polls"),
            Map.entry("call-records", "call_records"),
            Map.entry("attachments", "message_attachments, public_images"),
            Map.entry("message-tombstones", "messages"),
            Map.entry("reaction-events", "reaction_events"),
            Map.entry("summaries", "message_summaries"),
            Map.entry("summary-limits", "summary_request_limits"),
            Map.entry("rag-cache", "rag_ask_cache"),
            Map.entry("rag-limits", "rag_ask_request_limits"),
            Map.entry("translation-cache", "message_translations"),
            Map.entry("translation-limits", "translate_request_limits"),
            Map.entry("public-feed", "public_posts, public_comments, public_images"),
            Map.entry("presigned-uploads", "pending_presigned_uploads"));

    private final JdbcTemplate jdbc;
    private final ObjectProvider<RetentionJobRunner> runnerProvider;
    private final AdminAuditService audit;
    private final QuotaStore limits;
    private final RetentionProperties retentionProperties;
    private final MeterRegistry meterRegistry;

    @Autowired
    public AdminRetentionService(JdbcTemplate jdbc,
                                 ObjectProvider<RetentionJobRunner> runnerProvider,
                                 AdminAuditService audit,
                                 QuotaStore limits,
                                 RetentionProperties retentionProperties,
                                 MeterRegistry meterRegistry) {
        this.jdbc = jdbc;
        this.runnerProvider = runnerProvider;
        this.audit = audit;
        this.limits = limits;
        this.retentionProperties = retentionProperties;
        this.meterRegistry = meterRegistry;
    }

    public record RetentionJobPreview(String job, String table, boolean enabled,
                                      int eligibleRows, String error) {
    }

    public record RetentionPreview(Instant generatedAt, boolean readOnly, String note,
                                   long totalEligible, List<RetentionJobPreview> jobs) {
    }

    /** One retention job's configuration plus process-local execution counters. */
    public record RetentionJobStatus(String job, String table, boolean enabled,
                                     Map<String, Object> parameters,
                                     long runs, long dryRuns, long failures,
                                     long rowsDeleted, long rowsObserved,
                                     long filesDeleted, long errors) {
    }

    /** Read-only retention configuration and job counters (no rows are touched). */
    public record RetentionStatus(Instant generatedAt, boolean enabled, boolean dryRun,
                                  int batchSize, long intervalMs, int statementTimeoutMs,
                                  int transactionTimeoutSeconds, int totalJobs,
                                  int enabledJobs, String metricsScope,
                                  List<RetentionJobStatus> jobs) {
    }

    @Transactional
    public RetentionPreview preview(UUID actorId, String rawPurpose, String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        String purpose = AdminAuditRequests.optionalPurpose(rawPurpose);
        RateLimitService.Consumption consumption = limits.tryConsume(
                "admin-retention-preview:" + actorId, PREVIEW_PER_MINUTE, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many retention preview requests",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        RetentionJobRunner runner = runnerProvider == null ? null : runnerProvider.getIfAvailable();
        if (runner == null) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Retention runner is unavailable");
        }
        List<RetentionJobRunner.JobPreview> raw = runner.previewAll();
        List<RetentionJobPreview> jobs = new ArrayList<>(raw.size());
        long total = 0;
        for (RetentionJobRunner.JobPreview preview : raw) {
            jobs.add(new RetentionJobPreview(
                    preview.job(),
                    TABLES.getOrDefault(preview.job(), preview.job()),
                    preview.enabled(),
                    preview.eligibleRows(),
                    preview.error()));
            if (preview.eligibleRows() > 0) {
                total += preview.eligibleRows();
            }
        }
        Map<String, Object> byJob = new LinkedHashMap<>();
        for (RetentionJobPreview job : jobs) {
            byJob.put(job.job(), job.eligibleRows());
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("totalEligible", total);
        detail.put("jobs", byJob);
        audit.record(actorId, User.Role.ADMIN, "RETENTION_PREVIEW", "RETENTION", null,
                purpose, detail, ip);
        return new RetentionPreview(Instant.now(), true,
                "Read-only dry-run counts from each retention job's existing predicate, bounded "
                        + "by the configured batch size; no rows were deleted.",
                total, List.copyOf(jobs));
    }

    /**
     * ADMIN-only read-only retention status: configured global/job switches,
     * bounded batch settings and per-job counters since this process started.
     * Never runs a job predicate and never deletes rows.
     */
    @Transactional
    public RetentionStatus status(UUID actorId, String rawPurpose, String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        String purpose = AdminAuditRequests.optionalPurpose(rawPurpose);
        RateLimitService.Consumption consumption = limits.tryConsume(
                "admin-retention-status:" + actorId, STATUS_PER_MINUTE, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many retention status requests",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        RetentionStatus status = statusView();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("enabled", status.enabled());
        detail.put("dryRun", status.dryRun());
        detail.put("enabledJobs", status.enabledJobs());
        detail.put("totalJobs", status.totalJobs());
        audit.record(actorId, User.Role.ADMIN, "RETENTION_STATUS_VIEW", "RETENTION", null,
                purpose, detail, ip);
        return status;
    }

    /** Snapshot builder shared with status(); callers enforce ADMIN + audit. */
    public RetentionStatus statusView() {
        if (retentionProperties == null) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR,
                    "Retention configuration is unavailable");
        }
        List<RetentionJobStatus> jobs = new ArrayList<>(RetentionJobRunner.Job.values().length);
        int enabledJobs = 0;
        for (RetentionJobRunner.Job job : RetentionJobRunner.Job.values()) {
            boolean enabled = retentionProperties.isJobEnabled(job);
            if (enabled) {
                enabledJobs++;
            }
            Map<String, Long> outcomes = retentionOutcomes(job.id());
            long runs = outcomes.values().stream().mapToLong(Long::longValue).sum();
            jobs.add(new RetentionJobStatus(
                    job.id(),
                    TABLES.getOrDefault(job.id(), job.id()),
                    enabled,
                    jobParameters(job, retentionProperties),
                    runs,
                    outcomes.getOrDefault("dry_run", 0L),
                    outcomes.getOrDefault("failure", 0L),
                    counter("nexachat.retention.rows.deleted", job.id()),
                    counter("nexachat.retention.rows.observed", job.id()),
                    counter("nexachat.retention.files.deleted", job.id()),
                    counter("nexachat.retention.job.errors", job.id())));
        }
        return new RetentionStatus(
                Instant.now(),
                retentionProperties.isEnabled(),
                retentionProperties.isDryRun(),
                retentionProperties.getBatchSize(),
                retentionProperties.getIntervalMs(),
                retentionProperties.getStatementTimeoutMs(),
                retentionProperties.getTransactionTimeoutSeconds(),
                RetentionJobRunner.Job.values().length,
                enabledJobs,
                "process_start; run counters include RETENTION_PREVIEW dry-run observations",
                List.copyOf(jobs));
    }

    private Map<String, Long> retentionOutcomes(String jobId) {
        Map<String, Long> outcomes = new LinkedHashMap<>();
        if (meterRegistry == null) {
            return outcomes;
        }
        for (Counter counter : meterRegistry.find("nexachat.retention.job.runs")
                .tag("job", jobId).counters()) {
            String outcome = counter.getId().getTag("outcome");
            outcomes.merge(outcome == null ? "unknown" : outcome,
                    Math.round(counter.count()), Long::sum);
        }
        return outcomes;
    }

    private long counter(String name, String jobId) {
        if (meterRegistry == null) {
            return 0L;
        }
        double total = 0;
        for (Counter counter : meterRegistry.find(name).tag("job", jobId).counters()) {
            total += counter.count();
        }
        return Math.round(total);
    }

    private static Map<String, Object> jobParameters(RetentionJobRunner.Job job,
                                                     RetentionProperties properties) {
        RetentionProperties.Jobs jobs = properties.getJobs();
        Map<String, Object> out = new LinkedHashMap<>();
        switch (job) {
            case JOIN_REQUESTS -> out.put("retentionDays", jobs.getJoinRequests().getRetentionDays());
            case INVITE_BANS -> {
                // Default grace is stored on invite links; no per-job parameter.
            }
            case INVITE_LINKS -> out.put("graceDays", jobs.getInviteLinks().getGraceDays());
            case IDEMPOTENCY -> out.put("ttlHours", jobs.getIdempotency().getTtlHours());
            case REFRESH_TOKENS ->
                    out.put("retentionDays", jobs.getRefreshTokens().getRetentionDays());
            case DEVICE_TOKENS -> out.put("staleDays", jobs.getDeviceTokens().getStaleDays());
            case REMINDERS -> out.put("retentionDays", jobs.getReminders().getRetentionDays());
            case POLLS -> out.put("retentionDays", jobs.getPolls().getRetentionDays());
            case CALL_RECORDS -> out.put("retentionDays", jobs.getCallRecords().getRetentionDays());
            case ATTACHMENTS -> {
                out.put("unboundHours", jobs.getAttachments().getUnboundHours());
                out.put("deletedMessageDays", jobs.getAttachments().getDeletedMessageDays());
            }
            case MESSAGE_TOMBSTONES ->
                    out.put("retentionDays", jobs.getMessageTombstones().getRetentionDays());
            case REACTION_EVENTS -> {
                // Enabled switch only; retention comes from sync settings.
            }
            case SUMMARIES -> {
                // Enabled switch only; row expiry drives deletion.
            }
            case SUMMARY_LIMITS -> {
                out.put("minuteRetentionDays", jobs.getSummaryLimits().getMinuteRetentionDays());
                out.put("dayRetentionDays", jobs.getSummaryLimits().getDayRetentionDays());
            }
            case RAG_CACHE -> {
                // Enabled switch only; row expiry drives deletion.
            }
            case RAG_LIMITS -> {
                out.put("minuteRetentionDays", jobs.getRagLimits().getMinuteRetentionDays());
                out.put("dayRetentionDays", jobs.getRagLimits().getDayRetentionDays());
            }
            case TRANSLATION_CACHE -> {
                // Enabled switch only; row expiry drives deletion.
            }
            case TRANSLATION_LIMITS -> {
                out.put("minuteRetentionDays",
                        jobs.getTranslationLimits().getMinuteRetentionDays());
                out.put("dayRetentionDays", jobs.getTranslationLimits().getDayRetentionDays());
            }
            case PUBLIC_FEED -> {
                out.put("retentionDays", jobs.getPublicFeed().getRetentionDays());
                out.put("unboundHours", jobs.getPublicFeed().getUnboundHours());
            }
            case PRESIGNED_UPLOADS -> out.put("graceHours", jobs.getPresignedUploads().getGraceHours());
        }
        return java.util.Collections.unmodifiableMap(out);
    }
}
