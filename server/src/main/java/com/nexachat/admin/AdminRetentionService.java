package com.nexachat.admin;

import com.nexachat.auth.QuotaStore;
import com.nexachat.auth.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.retention.RetentionJobRunner;
import com.nexachat.user.User;
import org.springframework.beans.factory.ObjectProvider;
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

/**
 * ADMIN-only read-only retention preview: reuses each retention job's dry-run
 * predicate/count path, never deletes rows, records an audit row and is rate
 * limited + optionally purpose-bound.
 */
@Service
public class AdminRetentionService {

    private static final long PREVIEW_PER_MINUTE = 30;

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

    public AdminRetentionService(JdbcTemplate jdbc,
                                 ObjectProvider<RetentionJobRunner> runnerProvider,
                                 AdminAuditService audit,
                                 QuotaStore limits) {
        this.jdbc = jdbc;
        this.runnerProvider = runnerProvider;
        this.audit = audit;
        this.limits = limits;
    }

    public record RetentionJobPreview(String job, String table, boolean enabled,
                                      int eligibleRows, String error) {
    }

    public record RetentionPreview(Instant generatedAt, boolean readOnly, String note,
                                   long totalEligible, List<RetentionJobPreview> jobs) {
    }

    @Transactional
    public RetentionPreview preview(UUID actorId, String rawPurpose, String ip) {
        AdminLiveRole.requireActiveAdmin(jdbc, actorId);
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
}
