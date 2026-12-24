package com.nexachat.report.admin.service;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.support.AdminMessageDisclosure;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.report.entity.Report;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
/**
 * Audited evidence view for a {@code MESSAGE} report. Plaintext is disclosed
 * only under the same protections as {@code AdminMessageMonitorController}:
 * live active ADMIN re-check inside the transaction, rate limiting, plaintext
 * conversation/message, no opt-out, not deleted/expired/recalled/suppressed,
 * and the reported message id must match the sender's TEXT message. Other
 * target types never expose content.
 */
@Service
public class AdminReportEvidenceService {

    private static final Set<String> PURPOSES =
            Set.of("FRAUD", "IMPERSONATION", "HARASSMENT", "SECURITY");

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final QuotaStore limits;
    private final AdminProperties properties;

    public AdminReportEvidenceService(JdbcTemplate jdbc, AdminAuditService audit,
                                      QuotaStore limits, AdminProperties properties) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.limits = limits;
        this.properties = properties;
    }

    public record Evidence(UUID reportId, UUID messageId, UUID senderId, UUID conversationId,
                           String purpose, String content, Instant expiresAt) {
    }

    private record ReportTarget(Report.TargetType type, UUID targetId) {
    }

    private record MessageRef(UUID senderId, UUID conversationId) {
    }

    @Transactional
    public Evidence viewEvidence(JwtPrincipal principal, User.Role claimedRole, UUID reportId,
                                 String purpose, String reason, String ip) {
        if (principal == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        UUID actorId = principal.userId();
        if (claimedRole != User.Role.ADMIN
                || !AdminMessageDisclosure.isLiveAdmin(jdbc, principal)) {
            deny(actorId, claimedRole, reportId, purpose, ip, "not-admin");
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
        if (purpose == null || !PURPOSES.contains(purpose)) {
            deny(actorId, claimedRole, reportId, purpose, ip, "invalid-purpose");
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown evidence purpose");
        }
        String cleanReason = cleanReason(reason);
        if (cleanReason == null) {
            deny(actorId, claimedRole, reportId, purpose, ip, "invalid-reason");
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        long perMinute = Math.max(1L, properties.reveal().perMinute());
        RateLimitService.Consumption revealBudget = limits.tryConsume(
                "admin:content-reveal:" + actorId, perMinute, Duration.ofMinutes(1));
        if (!revealBudget.allowed()) {
            deny(actorId, claimedRole, reportId, purpose, ip, "rate-limited");
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many evidence requests",
                    Map.of("retryAfterSeconds", revealBudget.retryAfterSeconds()));
        }
        List<ReportTarget> targets = jdbc.query("""
                SELECT target_type, target_id FROM reports WHERE id = ?
                """, (rs, rowNum) -> new ReportTarget(
                Report.TargetType.valueOf(rs.getString("target_type")),
                rs.getObject("target_id", UUID.class)), reportId);
        if (targets.isEmpty()) {
            deny(actorId, claimedRole, reportId, purpose, ip, "not-found");
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Report not found");
        }
        ReportTarget target = targets.getFirst();
        if (target.type() != Report.TargetType.MESSAGE) {
            deny(actorId, claimedRole, reportId, purpose, ip, "unsupported-target");
            throw ApiException.of(ApiErrorCode.FORBIDDEN,
                    "Evidence is only available for MESSAGE reports");
        }
        List<MessageRef> messages = jdbc.query("""
                SELECT sender_id, conversation_id FROM messages WHERE id = ?
                """, (rs, rowNum) -> new MessageRef(
                rs.getObject("sender_id", UUID.class),
                rs.getObject("conversation_id", UUID.class)), target.targetId());
        if (messages.isEmpty()) {
            deny(actorId, claimedRole, reportId, purpose, ip, "unavailable");
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Message unavailable");
        }
        MessageRef message = messages.getFirst();
        List<AdminMessageDisclosure.Body> bodies =
                AdminMessageDisclosure.eligibleBody(jdbc, message.senderId(), target.targetId());
        if (bodies.isEmpty()) {
            deny(actorId, claimedRole, reportId, purpose, ip, "unavailable");
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Message unavailable");
        }
        AdminMessageDisclosure.Body body = bodies.getFirst();
        audit.record(actorId, User.Role.ADMIN, "REPORT_EVIDENCE_VIEW", "REPORT",
                reportId.toString(), cleanReason,
                Map.of("purpose", purpose,
                        "messageId", target.targetId().toString(),
                        "conversationId", message.conversationId().toString(),
                        "senderId", message.senderId().toString()), ip);
        return new Evidence(reportId, target.targetId(), message.senderId(),
                message.conversationId(), purpose, body.content(), body.expiresAt());
    }

    private static String cleanReason(String reason) {
        if (reason == null || reason.indexOf('\0') >= 0) {
            return null;
        }
        String clean = reason.strip();
        if (clean.isEmpty() || clean.length() > 500) {
            return null;
        }
        return clean;
    }

    private void deny(UUID actorId, User.Role actorRole, UUID reportId, String purpose,
                      String ip, String cause) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("purpose", purpose == null ? "" : purpose);
        detail.put("denied", cause);
        audit.recordAttempt(actorId, actorRole, "REPORT_EVIDENCE_VIEW_DENIED", "REPORT",
                reportId.toString(), null, detail, ip);
    }
}
