package com.nexachat.report.admin;

import com.nexachat.admin.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.report.Report;
import com.nexachat.user.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Staff triage queue for safety-domain abuse reports ({@code USER},
 * {@code MESSAGE}, {@code CONVERSATION}). The public submission endpoints
 * accept all six target types; the feed queue only sees feed targets, so
 * without this service chat/account reports had no operator surface.
 *
 * <p>Every resolution writes one {@code admin_audit_log} row in the same
 * transaction as the status update. Dismissing requires a reason.
 */
@Service
public class AdminSafetyReportService {

    private static final Logger log = LoggerFactory.getLogger(AdminSafetyReportService.class);

    static final int MAX_PAGE_SIZE = 100;
    static final int DEFAULT_PAGE_SIZE = 25;

    private static final String SAFETY_TARGETS =
            "('USER', 'MESSAGE', 'CONVERSATION')";

    private static final String REPORT_COLUMNS = """
            SELECT r.id, r.target_type, r.target_id, r.reason, r.details, r.message_snapshot,
                   r.snapshot_reporter_provided, r.status, r.created_at,
                   r.reporter_id, ru.display_name AS reporter_name,
                   r.assignee_id, assignee.display_name AS assignee_name, r.assignment_revision,
                   tu.display_name AS target_user_name,
                   (tu.id IS NOT NULL AND tu.deleted_at IS NOT NULL) AS target_user_deleted,
                   (tu.id IS NOT NULL AND tu.suspended_at IS NOT NULL) AS target_user_suspended,
                   c.id AS target_conversation_id,
                   c.type AS target_conversation_type,
                   c.title AS target_conversation_title,
                   m.conversation_id AS target_message_conversation_id,
                   m.sender_id AS target_message_sender_id,
                   mu.display_name AS target_message_sender_name,
                   m.type AS target_message_type,
                   m.seq AS target_message_seq,
                   COALESCE(c.created_at, m.created_at) AS target_created_at,
                   (m.id IS NOT NULL AND m.deleted_at IS NOT NULL) AS target_message_deleted,
                   (m.expires_at IS NOT NULL AND m.expires_at <= now()) AS target_message_expired
            """;

    private static final String REPORT_FROM = """
            FROM reports r
            JOIN users ru ON ru.id = r.reporter_id
            LEFT JOIN users tu ON r.target_type = 'USER' AND tu.id = r.target_id
            LEFT JOIN conversations c ON r.target_type = 'CONVERSATION' AND c.id = r.target_id
            LEFT JOIN messages m ON r.target_type = 'MESSAGE' AND m.id = r.target_id
            LEFT JOIN users mu ON mu.id = m.sender_id
            LEFT JOIN users assignee ON assignee.id = r.assignee_id
            WHERE r.target_type IN """ + SAFETY_TARGETS + "\n";

    public record Assignee(UUID userId, String displayName, User.Role role) {
    }

    private record LockedReport(Report.TargetType type, Report.Status status,
                                UUID assignee, long assignmentRevision) {
    }

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final AdminAuditService auditService;

    public AdminSafetyReportService(JdbcTemplate jdbc, AdminAuditService auditService) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.auditService = auditService;
    }

    /** Newest-first offset page over safety reports. Feed targets are excluded. */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<AdminSafetyReportResponse> reports(
            String status, String targetType, int page, int size) {
        return reports(status, targetType, null, false, page, size);
    }

    /**
     * Newest-first offset page with optional assignee filtering. {@code unassigned}
     * wins over {@code assigneeId}, mirroring the feed queue contract.
     */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<AdminSafetyReportResponse> reports(
            String status, String targetType, UUID assigneeId, boolean unassigned,
            int page, int size) {
        int pageNumber = Math.max(page, 0);
        int pageSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        Report.Status statusFilter = parseStatus(status);
        Report.TargetType typeFilter = parseTargetType(targetType);
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("limit", pageSize)
                .addValue("offset", (long) pageNumber * pageSize);
        StringBuilder where = new StringBuilder();
        if (statusFilter != null) {
            where.append(" AND r.status = :status");
            params.addValue("status", statusFilter.name());
        }
        if (typeFilter != null) {
            where.append(" AND r.target_type = :targetType");
            params.addValue("targetType", typeFilter.name());
        }
        if (unassigned) {
            where.append(" AND r.assignee_id IS NULL");
        } else if (assigneeId != null) {
            where.append(" AND r.assignee_id = :assignee");
            params.addValue("assignee", assigneeId);
        }
        String selection = REPORT_FROM + where;
        Long total = named.queryForObject("SELECT count(*) " + selection, params, Long.class);
        List<AdminSafetyReportResponse> items = named.query(
                REPORT_COLUMNS + selection
                        + " ORDER BY r.created_at DESC, r.id DESC LIMIT :limit OFFSET :offset",
                params, reportMapper());
        long totalCount = total == null ? 0 : total;
        return new AdminAuditService.Page<>(items, pageNumber, pageSize, totalCount,
                ((long) pageNumber + 1) * pageSize < totalCount);
    }

    /** Active staff who can own a safety report. */
    @Transactional(readOnly = true)
    public List<Assignee> assignees() {
        return jdbc.query("""
                SELECT id, display_name, role FROM users
                WHERE role IN ('ADMIN', 'MODERATOR') AND deleted_at IS NULL AND suspended_at IS NULL
                ORDER BY display_name, id
                """, (rs, row) -> new Assignee(rs.getObject("id", UUID.class),
                rs.getString("display_name"), User.Role.valueOf(rs.getString("role"))));
    }

    /**
     * Assigns or releases one safety report. ADMIN may assign any active staff
     * member or release; MODERATOR may only claim an unassigned report or
     * release their own. The revision check rejects stale queue views, and the
     * audit row commits with the update.
     */
    private record StaffLock(User.Role effectiveRole, boolean assigneeValid) {
    }

    @Transactional
    public void assign(UUID actorId, User.Role role, UUID reportId, UUID assigneeId,
                       long expectedRevision, String ip) {
        // Lock actor and assignee together in canonical UUID order (FOR SHARE)
        // before the report row. Separate actor→assignee lock calls could
        // deadlock with suspend/demote/account-deletion, which lock all admin
        // rows in id order. Never lock by caller-supplied order.
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        UUID first = actorId;
        UUID second = actorId;
        if (assigneeId != null && !assigneeId.equals(actorId)) {
            // Compare the canonical hex form (PostgreSQL uuid ordering), not
            // UUID.compareTo's signed-long ordering.
            boolean actorFirst = actorId.toString().compareTo(assigneeId.toString()) < 0;
            first = actorFirst ? actorId : assigneeId;
            second = actorFirst ? assigneeId : actorId;
        }
        List<Map<String, Object>> staffRows = jdbc.queryForList("""
                SELECT id, role FROM users
                WHERE id IN (?, ?) AND suspended_at IS NULL AND deleted_at IS NULL
                ORDER BY id FOR SHARE
                """, first, second);
        Map<UUID, User.Role> liveRoles = new java.util.HashMap<>();
        for (Map<String, Object> row : staffRows) {
            Object id = row.get("id");
            Object liveRole = row.get("role");
            if (id instanceof UUID uuid && liveRole != null) {
                liveRoles.put(uuid, User.Role.valueOf(liveRole.toString()));
            }
        }
        User.Role liveActor = liveRoles.get(actorId);
        if (liveActor == null) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Actor account is not active");
        }
        if (liveActor == User.Role.USER) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Staff role required");
        }
        if (role == User.Role.ADMIN && liveActor != User.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        User.Role liveAssignee = assigneeId == null ? null : liveRoles.get(assigneeId);
        boolean validAssignee = assigneeId == null
                || liveAssignee == User.Role.ADMIN || liveAssignee == User.Role.MODERATOR;
        StaffLock staff = new StaffLock(liveActor, validAssignee);
        LockedReport report = lockReport(reportId);
        UUID previous = report.assignee();
        if (report.status() != Report.Status.OPEN || report.assignmentRevision() != expectedRevision) {
            throw ApiException.of(ApiErrorCode.REPORT_ASSIGNMENT_CONFLICT,
                    "The report changed. Reload and try again");
        }
        if (staff.effectiveRole() == User.Role.MODERATOR && !(actorId.equals(assigneeId)
                ? previous == null || previous.equals(actorId)
                : assigneeId == null && actorId.equals(previous))) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN,
                    "Moderators can claim unassigned reports or release their own");
        }
        if (Objects.equals(previous, assigneeId)) {
            return;
        }
        if (!staff.assigneeValid()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Select an active staff member");
        }
        jdbc.update("UPDATE reports SET assignee_id = ?, assignment_revision = assignment_revision + 1 WHERE id = ?",
                assigneeId, reportId);
        auditService.record(actorId, staff.effectiveRole(), "SAFETY_REPORT_ASSIGN", "REPORT", reportId.toString(), null,
                Map.of("fromAssigneeId", previous == null ? "" : previous.toString(),
                        "toAssigneeId", assigneeId == null ? "" : assigneeId.toString(),
                        "assignmentRevision", expectedRevision + 1), ip);
    }

    private LockedReport lockReport(UUID id) {
        return jdbc.query("""
                SELECT target_type, status, assignee_id, assignment_revision
                FROM reports WHERE id = ? AND target_type IN """ + SAFETY_TARGETS + " FOR UPDATE",
                (rs, row) -> new LockedReport(
                        Report.TargetType.valueOf(rs.getString("target_type")),
                        Report.Status.valueOf(rs.getString("status")),
                        rs.getObject("assignee_id", UUID.class),
                        rs.getLong("assignment_revision")),
                id).stream().findFirst()
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Report not found"));
    }

    /**
     * Resolves one safety report to {@code REVIEWED} or {@code DISMISSED}.
     * Dismissing requires a reason; the audit row and update commit together.
     */
    @Transactional
    public void resolve(UUID actorId, User.Role actorRole, UUID reportId,
                        String status, String reason, String ip) {
        Report.Status target = parseResolution(status);
        String cleanReason = optionalReason(reason);
        if (target == Report.Status.DISMISSED && cleanReason == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "reason is required when dismissing a report");
        }
        requireLiveActor(actorId, actorRole);
        List<LockedReport> rows = jdbc.query("""
                SELECT target_type, status, assignee_id, assignment_revision FROM reports
                WHERE id = ? AND target_type IN """ + SAFETY_TARGETS + " FOR UPDATE",
                (rs, row) -> new LockedReport(
                        Report.TargetType.valueOf(rs.getString("target_type")),
                        Report.Status.valueOf(rs.getString("status")),
                        rs.getObject("assignee_id", UUID.class),
                        rs.getLong("assignment_revision")),
                reportId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Report not found");
        }
        LockedReport report = rows.getFirst();
        jdbc.update("UPDATE reports SET status = ? WHERE id = ?", target.name(), reportId);
        auditService.record(actorId, actorRole, "SAFETY_REPORT_RESOLVE", "REPORT",
                reportId.toString(), cleanReason,
                Map.of("status", target.name(),
                        "targetType", report.type().name(),
                        "previousStatus", report.status().name()), ip);
        log.info("Safety report {} ({}) resolved as {} by {}",
                reportId, report.type(), target, actorId);
    }

    /**
     * Re-checks the caller's live role inside the transaction. The JWT filter's
     * validity cache is per node, so a demoted/suspended staff token on another
     * node could otherwise still assign or resolve reports for up to its TTL.
     * Locks the actor row FOR SHARE before any report row lock.
     */
    private void requireLiveActor(UUID actorId, User.Role claimedRole) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        List<User.Role> roles = jdbc.query("""
                SELECT role FROM users
                WHERE id = ? AND suspended_at IS NULL AND deleted_at IS NULL FOR SHARE
                """, (rs, row) -> User.Role.valueOf(rs.getString(1)), actorId);
        if (roles.isEmpty()) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Actor account is not active");
        }
        User.Role live = roles.getFirst();
        if (live == User.Role.USER) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Staff role required");
        }
        if (claimedRole == User.Role.ADMIN && live != User.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
    }

    private static Report.Status parseStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Report.Status.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown report status");
        }
    }

    private static Report.TargetType parseTargetType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Report.TargetType type;
        try {
            type = Report.TargetType.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException failure) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown report target type");
        }
        if (type != Report.TargetType.USER && type != Report.TargetType.MESSAGE
                && type != Report.TargetType.CONVERSATION) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Feed reports are listed under /api/v1/admin/feed/reports");
        }
        return type;
    }

    private static Report.Status parseResolution(String raw) {
        Report.Status status = parseStatus(raw);
        if (status == null || status == Report.Status.OPEN) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "status must be REVIEWED or DISMISSED");
        }
        return status;
    }

    private static String optionalReason(String reason) {
        if (reason == null) {
            return null;
        }
        String clean = reason.strip();
        if (clean.isEmpty()) {
            return null;
        }
        if (clean.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "reason must not contain NUL bytes");
        }
        if (clean.length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "reason must be at most 500 characters");
        }
        return clean;
    }

    private static RowMapper<AdminSafetyReportResponse> reportMapper() {
        return (rs, rowNum) -> {
            Report.TargetType type = Report.TargetType.valueOf(rs.getString("target_type"));
            UUID targetId = rs.getObject("target_id", UUID.class);
            boolean isUser = type == Report.TargetType.USER;
            boolean isMessage = type == Report.TargetType.MESSAGE;
            boolean isConversation = type == Report.TargetType.CONVERSATION;
            UUID targetUserId = isUser
                    ? targetId
                    : isMessage ? rs.getObject("target_message_sender_id", UUID.class) : null;
            String targetUserName = isUser
                    ? rs.getString("target_user_name")
                    : isMessage ? rs.getString("target_message_sender_name") : null;
            UUID messageSenderId = isMessage
                    ? rs.getObject("target_message_sender_id", UUID.class) : null;
            UUID conversationId = isConversation
                    ? rs.getObject("target_conversation_id", UUID.class)
                    : isMessage ? rs.getObject("target_message_conversation_id", UUID.class) : null;
            boolean userDeleted = rs.getBoolean("target_user_deleted");
            boolean messageDeleted = rs.getBoolean("target_message_deleted");
            return new AdminSafetyReportResponse(
                    rs.getObject("id", UUID.class),
                    type,
                    targetId,
                    Report.Reason.valueOf(rs.getString("reason")),
                    rs.getString("details"),
                    rs.getString("message_snapshot"),
                    rs.getBoolean("snapshot_reporter_provided"),
                    Report.Status.valueOf(rs.getString("status")),
                    instant(rs, "created_at"),
                    rs.getObject("reporter_id", UUID.class),
                    rs.getString("reporter_name"),
                    rs.getObject("assignee_id", UUID.class),
                    rs.getString("assignee_name"),
                    rs.getLong("assignment_revision"),
                    targetUserId,
                    targetUserName,
                    userDeleted,
                    rs.getBoolean("target_user_suspended"),
                    conversationId,
                    isConversation ? rs.getString("target_conversation_type") : null,
                    isConversation ? rs.getString("target_conversation_title") : null,
                    messageSenderId,
                    isMessage ? targetUserName : null,
                    isMessage ? rs.getString("target_message_type") : null,
                    isMessage ? rs.getObject("target_message_seq", Long.class) : null,
                    instant(rs, "target_created_at"),
                    isUser ? userDeleted : messageDeleted,
                    isMessage && rs.getBoolean("target_message_expired"));
        };
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
