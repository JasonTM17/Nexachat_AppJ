package com.nexachat.admin.service;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.model.AlertStatus;
import com.nexachat.admin.repository.AlertRepository;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.admin.support.AdminText;
/**
 * Analyst workflow over {@code message_alerts}: queue reads, status/assignment
 * mutations, notes, escalation, warn-user, bulk dismiss and — most sensitive —
 * the authorized plaintext reveal.
 *
 * <p>Every mutation is audited inside the mutation's own transaction
 * ({@link AdminAuditService#record}); every reveal is additionally
 * rate-limited per actor and re-checks the privacy boundary — E2EE
 * conversations and opted-out senders refuse, because the stored redacted
 * snippet is the only evidence those flows may produce.
 */
@Service
public class AlertService {

    private final AlertRepository alertRepository;
    private final AlertRuleRepository ruleRepository;
    private final AdminAuditService auditService;
    private final AdminUserService userService;
    private final ConversationRepository conversationRepository;
    private final JdbcTemplate jdbcTemplate;
    private final AdminProperties properties;
    private final AdminAuthorityService authority;
    private final QuotaStore quotaStore;

    public AlertService(AlertRepository alertRepository,
                        AlertRuleRepository ruleRepository,
                        AdminAuditService auditService,
                        AdminUserService userService,
                        ConversationRepository conversationRepository,
                        JdbcTemplate jdbcTemplate,
                        AdminProperties properties,
                        AdminAuthorityService authority,
                        QuotaStore quotaStore) {
        this.alertRepository = alertRepository;
        this.ruleRepository = ruleRepository;
        this.auditService = auditService;
        this.userService = userService;
        this.conversationRepository = conversationRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.authority = authority;
        this.quotaStore = quotaStore;
    }

    /** Queue row plus the display names of the rules that matched. */
    public record AlertSummary(UUID id, UUID messageId, UUID conversationId, UUID senderId,
                               long messageSeq, String category, String severity,
                               List<String> ruleNames, String snippet, boolean snippetTombstoned,
                               String status, UUID assigneeId, boolean escalated, boolean dryRun,
                               Instant createdAt, String resolutionReason,
                               long assignmentRevision, String assigneeName) {
        /** Legacy shape for callers that predate triage metadata. */
        public AlertSummary(UUID id, UUID messageId, UUID conversationId, UUID senderId,
                            long messageSeq, String category, String severity,
                            List<String> ruleNames, String snippet, boolean snippetTombstoned,
                            String status, UUID assigneeId, boolean escalated, boolean dryRun,
                            Instant createdAt) {
            this(id, messageId, conversationId, senderId, messageSeq, category, severity,
                    ruleNames, snippet, snippetTombstoned, status, assigneeId, escalated, dryRun,
                    createdAt, null, 0L, null);
        }
    }

    public record AlertDetail(AlertSummary alert, List<AlertRepository.NoteRow> notes,
                              String senderDisplayName) {
    }

    /** One active staff account eligible to own alerts. */
    public record Assignee(UUID userId, String displayName, User.Role role) {
    }

    public record RevealedMessage(UUID id, long seq, UUID senderId, String content,
                                  Instant createdAt) {
    }

    public record RevealResult(UUID alertId, List<RevealedMessage> messages) {
    }

    @Transactional(readOnly = true)
    public AdminAuditService.Page<AlertSummary> list(String status, String severity,
                                                     String category, UUID assigneeId,
                                                     boolean unassigned, Instant from, Instant to,
                                                     int page, int size) {
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "from must not be after to");
        }
        int safeSize = size <= 0 ? 25 : Math.min(size, 100);
        int safePage = Math.max(0, page);
        AdminAuditService.Page<AlertRepository.AlertRow> rows = alertRepository.search(
                status, severity, category, assigneeId, unassigned, from, to, safePage, safeSize);
        Map<UUID, String> ruleNames = ruleNamesFor(rows.items());
        return new AdminAuditService.Page<>(
                rows.items().stream().map(row -> toSummary(row, ruleNames)).toList(),
                rows.page(), rows.size(), rows.total(), rows.hasMore());
    }

    @Transactional(readOnly = true)
    public AlertDetail detail(UUID alertId) {
        AlertRepository.AlertRow row = requireAlert(alertId);
        String senderName = jdbcTemplate.query(
                        "SELECT display_name FROM users WHERE id = ?",
                        (rs, rowNum) -> rs.getString(1), row.senderId())
                .stream().findFirst().orElse(null);
        return new AlertDetail(toSummary(row, ruleNamesFor(List.of(row))),
                alertRepository.notes(alertId), senderName);
    }

    /** Active staff who can own an alert; mirrors the report assignee pickers. */
    @Transactional(readOnly = true)
    public List<Assignee> assignees() {
        return jdbcTemplate.query("""
                SELECT id, display_name, role FROM users
                WHERE role IN ('ADMIN', 'MODERATOR') AND deleted_at IS NULL AND suspended_at IS NULL
                ORDER BY display_name, id
                """, (rs, row) -> new Assignee(rs.getObject("id", UUID.class),
                rs.getString("display_name"), User.Role.valueOf(rs.getString("role"))));
    }

    /**
     * Assigns or releases one alert under an optimistic revision guard. ADMIN
     * and MODERATOR may assign any active staff account or unassign; the audit
     * row commits in the same transaction as the update.
     */
    @Transactional
    public AlertDetail assign(UUID alertId, UUID assigneeId, long expectedRevision, String reason,
                              UUID actorId, User.Role actorRole, String ip) {
        AdminText.rejectNul(reason, "reason");
        String cleanReason = optionalReason(reason);
        // Authorize and lock staff in canonical UUID order before looking up
        // the target alert or checking revisions.
        User.Role liveRole = assigneeId != null && !assigneeId.equals(actorId)
                ? authority.lockActiveStaffWithUser(actorId, assigneeId, false,
                        User.Role.ADMIN, User.Role.MODERATOR)
                : authority.lockActiveStaff(actorId, User.Role.ADMIN, User.Role.MODERATOR);
        AlertRepository.AlertRow row = requireAlert(alertId);
        if (row.assignmentRevision() != expectedRevision) {
            throw ApiException.of(ApiErrorCode.REPORT_ASSIGNMENT_CONFLICT,
                    "The alert changed. Reload and try again");
        }
        boolean assigneeChanged = assigneeId != null && !assigneeId.equals(row.assigneeId());
        if (assigneeChanged) {
            List<User.Role> assigneeRoles = jdbcTemplate.query("""
                    SELECT role FROM users
                    WHERE id = ? AND deleted_at IS NULL AND suspended_at IS NULL
                    """, (rs, rowNum) -> User.Role.valueOf(rs.getString(1)), assigneeId);
            if (assigneeRoles.isEmpty()
                    || (assigneeRoles.getFirst() != User.Role.ADMIN
                    && assigneeRoles.getFirst() != User.Role.MODERATOR)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Assignee must be an active staff account");
            }
        }
        if (java.util.Objects.equals(row.assigneeId(), assigneeId)) {
            return detail(alertId);
        }
        if (!alertRepository.assignIfRevision(alertId, assigneeId, expectedRevision)) {
            throw ApiException.of(ApiErrorCode.REPORT_ASSIGNMENT_CONFLICT,
                    "The alert changed. Reload and try again");
        }
        auditService.record(actorId, liveRole, "ALERT_ASSIGN", "alert", alertId.toString(),
                cleanReason, Map.of(
                        "fromAssigneeId", row.assigneeId() == null ? "" : row.assigneeId().toString(),
                        "toAssigneeId", assigneeId == null ? "" : assigneeId.toString(),
                        "assignmentRevision", expectedRevision + 1), ip);
        return detail(alertId);
    }

    /** Status and/or assignment change; either field may be null to keep it. */
    @Transactional
    public AlertDetail update(UUID alertId, String status, UUID assigneeId, String reason,
                              UUID actorId, User.Role actorRole, String ip) {
        AdminText.rejectNul(reason, "reason");
        if (reason != null && reason.trim().length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason must be at most 500 characters");
        }
        String cleanReason = optionalReason(reason);
        AlertStatus next = status == null || status.isBlank() ? null : AlertStatus.parse(status);
        // Lock the live actor FOR SHARE (plus assignee in canonical UUID order
        // when assigning another staff member) before target lookup.
        User.Role liveRole = assigneeId != null && !assigneeId.equals(actorId)
                ? authority.lockActiveStaffWithUser(actorId, assigneeId, false,
                        User.Role.ADMIN, User.Role.MODERATOR)
                : authority.lockActiveStaff(actorId, User.Role.ADMIN, User.Role.MODERATOR);
        AlertRepository.AlertRow row = requireAlert(alertId);
        boolean statusChange = next != null && next != AlertStatus.parse(row.status());
        if (statusChange && cleanReason == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required for a status change");
        }
        boolean assigneeChanged = assigneeId != null && !assigneeId.equals(row.assigneeId());
        if (assigneeChanged) {
            List<User.Role> assigneeRoles = jdbcTemplate.query("""
                    SELECT role FROM users
                    WHERE id = ? AND deleted_at IS NULL AND suspended_at IS NULL
                    """, (rs, rowNum) -> User.Role.valueOf(rs.getString(1)), assigneeId);
            if (assigneeRoles.isEmpty()
                    || (assigneeRoles.getFirst() != User.Role.ADMIN
                    && assigneeRoles.getFirst() != User.Role.MODERATOR)) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                        "Assignee must be an active staff account");
            }
        }
        List<String> changes = new ArrayList<>();
        if (statusChange) {
            boolean resolved = next == AlertStatus.RESOLVED || next == AlertStatus.DISMISSED;
            alertRepository.updateStatus(alertId, next.name(), actorId, resolved, cleanReason);
            changes.add("status=" + next.name());
        }
        if (assigneeChanged) {
            alertRepository.assign(alertId, assigneeId);
            changes.add("assignee=" + assigneeId);
        }
        if (!changes.isEmpty()) {
            auditService.record(actorId, liveRole, "ALERT_UPDATE", "alert", alertId.toString(),
                    cleanReason, Map.of("changes", String.join(",", changes)), ip);
        }
        return detail(alertId);
    }

    @Transactional
    public void addNote(UUID alertId, String body, UUID actorId, User.Role actorRole, String ip) {
        if (body == null || body.isBlank() || body.trim().length() > 1000) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A note between 1 and 1000 characters is required");
        }
        AdminText.rejectNul(body, "body");
        // SUPPORT may add internal alert notes; AUDITOR remains read-only.
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR, User.Role.SUPPORT);
        requireAlert(alertId);
        alertRepository.addNote(alertId, actorId, body.trim());
        auditService.record(actorId, liveRole, "ALERT_NOTE", "alert", alertId.toString(),
                null, Map.of(), ip);
    }

    /**
     * {@code ESCALATE} flags the alert for senior review; {@code WARN_USER}
     * files a staff warning against the alert's sender through the same
     * audited path the user drawer uses.
     */
    @Transactional
    public AlertDetail action(UUID alertId, String action, String reason,
                              UUID actorId, User.Role actorRole, String ip) {
        AdminText.rejectNul(reason, "reason");
        if (reason == null || reason.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        String cleanReason = optionalReason(reason);
        if (cleanReason == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        switch (action == null ? "" : action.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "ESCALATE" -> {
                User.Role liveRole = authority.lockActiveStaff(actorId,
                        User.Role.ADMIN, User.Role.MODERATOR);
                requireAlert(alertId);
                alertRepository.escalate(alertId, true, cleanReason);
                auditService.record(actorId, liveRole, "ALERT_ESCALATE", "alert",
                        alertId.toString(), cleanReason, Map.of(), ip);
            }
            case "WARN_USER" -> {
                // Pre-check operator authority before reading the alert so
                // unauthorized callers cannot probe alert existence, while
                // keeping the canonical sorted actor+sender lock order below.
                requireActiveOperatorPreCheck(actorId);
                AlertRepository.AlertRow row = requireAlert(alertId);
                User.Role liveRole = authority.lockActiveStaffWithUser(actorId, row.senderId(),
                        true, User.Role.ADMIN, User.Role.MODERATOR);
                userService.warnUser(row.senderId(), alertId, cleanReason, actorId, liveRole, ip);
            }
            default -> throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown action");
        }
        return detail(alertId);
    }

    private void requireActiveOperatorPreCheck(UUID actorId) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        List<User.Role> roles = jdbcTemplate.query("""
                SELECT role FROM users
                WHERE id = ? AND suspended_at IS NULL AND deleted_at IS NULL
                """, (rs, rowNum) -> User.Role.valueOf(rs.getString(1)), actorId);
        if (roles.isEmpty()) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Actor account is not active");
        }
        User.Role live = roles.getFirst();
        if (live != User.Role.ADMIN && live != User.Role.MODERATOR) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Insufficient staff role");
        }
    }

    /** Bulk dismiss; only open/acknowledged rows transition. */
    @Transactional
    public int bulkDismiss(List<UUID> ids, String reason, UUID actorId,
                           User.Role actorRole, String ip) {
        if (ids == null || ids.isEmpty() || ids.size() > 200 || ids.stream().anyMatch(java.util.Objects::isNull)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Between 1 and 200 non-null alert ids are required");
        }
        AdminText.rejectNul(reason, "reason");
        if (reason == null || reason.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A dismissal reason is required");
        }
        String cleanReason = optionalReason(reason);
        if (cleanReason == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A dismissal reason is required");
        }
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        int dismissed = alertRepository.bulkDismiss(ids, actorId, cleanReason);
        List<String> idStrings = ids.stream().map(UUID::toString).toList();
        // Keep target_id well under PostgreSQL's 2704-byte B-tree index limit while
        // preserving exact ids in JSONB detail (and single/small batches in target_id).
        String auditTargetId = idStrings.size() <= 50
                ? String.join(",", idStrings)
                : "bulk:" + idStrings.size() + ":" + idStrings.get(0);
        auditService.record(actorId, liveRole, "ALERT_BULK_DISMISS", "alert",
                auditTargetId,
                cleanReason, Map.of("dismissed", dismissed, "alertIds", idStrings), ip);
        return dismissed;
    }

    /** Trims an optional reason and enforces the shared 500-character ceiling. */
    private static String optionalReason(String reason) {
        if (reason == null) {
            return null;
        }
        String clean = reason.trim();
        if (clean.isEmpty()) {
            return null;
        }
        if (clean.length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason must be at most 500 characters");
        }
        return clean;
    }

    /**
     * Non-sensitive pre-check run by the controller before it redeems a
     * {@code CONTENT_REVEAL} step-up token: a missing alert is audited as a
     * {@code not-found} denial and answered with 404 without spending the
     * password + TOTP/passkey ceremony. Content-eligibility guards stay in
     * {@link #reveal} after redemption, so those refusals still burn the
     * single-use step-up token (matching message-monitor reveal).
     */
    public void requireRevealTarget(UUID alertId, String reason, UUID actorId,
                                    User.Role actorRole, String ip) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        try {
            requireAlert(alertId);
        } catch (ApiException missing) {
            if (missing.getCode() == ApiErrorCode.ALERT_NOT_FOUND) {
                denyReveal(actorId, actorRole, alertId, reason, ip, "not-found");
            }
            throw missing;
        }
    }

    /**
     * Authorized plaintext reveal. Guards, in order: alert exists → reason →
     * conversation is not E2EE → sender has not opted out of AI analysis →
     * reference-only mode → the per-actor reveal budget → the neighboring
     * plaintext window. Refusals run before the reveal budget is spent so
     * probing never drains the budget, and the context query is last so a
     * denied request never touches plaintext. Every outcome — success and
     * refusal — lands in the audit log.
     *
     * <p>The controller redeems the {@code CONTENT_REVEAL} step-up token after
     * the non-sensitive target-existence pre-check and before this method
     * runs; eligibility refusals below therefore leave that single-use token
     * burned by design, consistent with the message-monitor reveal path.</p>
     */
    public RevealResult reveal(UUID alertId, String reason, UUID actorId,
                               User.Role actorRole, String ip) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        // Plaintext disclosure is an ADMIN-only investigation power. The
        // controller already gates on the request-scoped authority; this
        // second check uses the live database row (FOR SHARE) so a cached,
        // demoted or suspended administrator on another node cannot reveal content.
        if (actorRole != User.Role.ADMIN) {
            denyReveal(actorId, actorRole, alertId, reason, ip, "not-admin");
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
        final User.Role liveRole;
        try {
            liveRole = authority.lockActiveStaff(actorId, User.Role.ADMIN);
        } catch (ApiException notAdmin) {
            denyReveal(actorId, actorRole, alertId, reason, ip, "not-admin");
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
        AlertRepository.AlertRow row;
        try {
            row = requireAlert(alertId);
        } catch (ApiException missing) {
            if (missing.getCode() == ApiErrorCode.ALERT_NOT_FOUND) {
                denyReveal(actorId, actorRole, alertId, reason, ip, "not-found");
            }
            throw missing;
        }
        if (reason == null || reason.isBlank() || reason.trim().length() > 500
                || reason.indexOf('\0') >= 0) {
            denyReveal(actorId, actorRole, alertId, reason, ip, "reason-required");
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reveal reason between 1 and 500 characters is required");
        }
        Boolean e2ee = conversationRepository.findById(row.conversationId())
                .map(com.nexachat.conversation.entity.Conversation::isE2eeEnabled)
                .orElse(null);
        if (Boolean.TRUE.equals(e2ee)) {
            denyReveal(actorId, actorRole, alertId, reason, ip, "e2ee-conversation");
            throw ApiException.of(ApiErrorCode.FORBIDDEN,
                    "This conversation is end-to-end encrypted — there is nothing to reveal");
        }
        // Opt-out gate re-checked here, not only at scan time: an opt-out taken
        // after the alert was filed still suppresses this sender's content.
        boolean optedOut = jdbcTemplate.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM conversation_ai_opt_outs
                    WHERE conversation_id = ? AND user_id = ?
                )
                """, Boolean.class, row.conversationId(), row.senderId());
        if (Boolean.TRUE.equals(optedOut)) {
            denyReveal(actorId, actorRole, alertId, reason, ip, "sender-opted-out");
            throw ApiException.of(ApiErrorCode.FORBIDDEN,
                    "The sender opted this conversation out of analysis");
        }
        if (properties.alerts().referenceOnly()) {
            denyReveal(actorId, actorRole, alertId, reason, ip, "reference-only");
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Message disclosure is disabled");
        }
        int revealLimit = (int) Math.max(1, properties.reveal().perMinute());
        // Durable per-actor budget shared with the message-monitor reveal path.
        RateLimitService.Consumption revealBudget = quotaStore.tryConsume(
                "admin:content-reveal:" + actorId, revealLimit, Duration.ofMinutes(1));
        if (!revealBudget.allowed()) {
            auditService.recordAttempt(actorId, liveRole, "ALERT_REVEAL", "alert",
                    alertId.toString(), reason, Map.of("denied", "rate-limited"), ip);
            throw ApiException.of(ApiErrorCode.RATE_LIMITED,
                    "Too many reveal requests — try again later",
                    Map.of("retryAfterSeconds", revealBudget.retryAfterSeconds()));
        }
        int radius = Math.max(0, properties.alerts().revealContextRadius());
        List<RevealedMessage> messages = jdbcTemplate.query("""
                        SELECT id, seq, sender_id, content, created_at FROM (
                            (SELECT id, seq, sender_id, content, created_at
                             FROM messages
                             WHERE conversation_id = ? AND seq <= ?
                               AND deleted_at IS NULL AND type = 'TEXT'
                               AND (expires_at IS NULL OR expires_at > now())
                               AND encryption IS NULL AND content IS NOT NULL
                               AND NOT peer_suppressed
                               AND sender_id NOT IN (
                                   SELECT user_id FROM conversation_ai_opt_outs
                                   WHERE conversation_id = ?)
                             ORDER BY seq DESC LIMIT ?)
                            UNION ALL
                            (SELECT id, seq, sender_id, content, created_at
                             FROM messages
                             WHERE conversation_id = ? AND seq > ?
                               AND deleted_at IS NULL AND type = 'TEXT'
                               AND (expires_at IS NULL OR expires_at > now())
                               AND encryption IS NULL AND content IS NOT NULL
                               AND NOT peer_suppressed
                               AND sender_id NOT IN (
                                   SELECT user_id FROM conversation_ai_opt_outs
                                   WHERE conversation_id = ?)
                             ORDER BY seq ASC LIMIT ?)
                        ) window_msgs
                        ORDER BY seq ASC
                        """,
                (rs, rowNum) -> new RevealedMessage(
                        rs.getObject("id", UUID.class), rs.getLong("seq"),
                        rs.getObject("sender_id", UUID.class), rs.getString("content"),
                        timestamp(rs, "created_at")),
                row.conversationId(), row.messageSeq(), row.conversationId(), radius + 1,
                row.conversationId(), row.messageSeq(), row.conversationId(), radius);
        // Audit log persists synchronously in its own transaction without holding a reader connection open.
        auditService.recordAttempt(actorId, liveRole, "ALERT_REVEAL", "alert",
                alertId.toString(), reason.trim(), Map.of("revealed", messages.size()), ip);
        return new RevealResult(alertId, messages);
    }

    private void denyReveal(UUID actorId, User.Role actorRole, UUID alertId,
                            String reason, String ip, String denial) {
        // PostgreSQL text rejects NUL bytes; sanitize rejected input so a bad
        // reason cannot turn the denial audit itself into a 500 error.
        String auditReason = reason == null ? null : reason.replace("\0", "\\0");
        auditService.recordAttempt(actorId, actorRole, "ALERT_REVEAL", "alert",
                alertId.toString(), auditReason, Map.of("denied", denial), ip);
    }

    private AlertRepository.AlertRow requireAlert(UUID alertId) {
        return alertRepository.findById(alertId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.ALERT_NOT_FOUND, "Alert not found"));
    }

    /** One batched rule-name query for a page or a single alert row. */
    private Map<UUID, String> ruleNamesFor(List<AlertRepository.AlertRow> rows) {
        List<UUID> ids = rows.stream()
                .flatMap(row -> row.matchedRuleIds().stream())
                .distinct()
                .toList();
        return ruleRepository.findNamesByIds(ids);
    }

    private AlertSummary toSummary(AlertRepository.AlertRow row, Map<UUID, String> ruleNames) {
        List<String> names = row.matchedRuleIds().stream()
                .map(id -> ruleNames.containsKey(id) ? ruleNames.get(id) : id.toString())
                .toList();
        return new AlertSummary(row.id(), row.messageId(), row.conversationId(), row.senderId(),
                row.messageSeq(), row.category(), row.severity(), names,
                row.snippet(), row.snippetTombstoned(), row.status(), row.assigneeId(),
                row.escalated(), row.dryRun(), row.createdAt(), row.resolutionReason(),
                row.assignmentRevision(), row.assigneeName());
    }

    private static Instant timestamp(java.sql.ResultSet rs, String column)
            throws java.sql.SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
