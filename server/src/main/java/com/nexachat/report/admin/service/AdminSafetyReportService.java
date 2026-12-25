package com.nexachat.report.admin.service;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.report.entity.Report;
import com.nexachat.user.entity.User;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import com.nexachat.report.admin.dto.AdminReportPage;
import com.nexachat.report.admin.dto.AdminSafetyReportResponse;
import com.nexachat.report.admin.dto.ReportBulkResult;
import com.nexachat.report.admin.dto.ReportQueueSummary;
import com.nexachat.report.admin.dto.ReportTimelineResponse;
import com.nexachat.report.admin.support.ReportWorkflowSupport;
/**
 * Staff triage queue for safety-domain abuse reports ({@code USER},
 * {@code MESSAGE}, {@code CONVERSATION}). The public submission endpoints
 * accept all six target types; the feed queue only sees feed targets, so
 * without this service chat/account reports had no operator surface.
 *
 * <p>Every resolution writes one {@code admin_audit_log} row and one
 * {@code report_events} timeline row in the same transaction as the status
 * update. Dismissing requires a reason. Resolution is optimistic on
 * {@code resolution_revision}; a second resolve or stale revision returns
 * {@code REPORT_RESOLUTION_CONFLICT} (409).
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
                   (m.expires_at IS NOT NULL AND m.expires_at <= now()) AS target_message_expired,
                   r.resolved_by, resolver.display_name AS resolved_by_name, r.resolved_at,
                   r.resolution_reason, r.resolution_revision, r.updated_at,
                   (r.status = 'OPEN'
                       AND r.created_at < now() - make_interval(hours => :slaHours)) AS overdue,
                   r.created_at + make_interval(hours => :slaHours) AS sla_due_at
            """;

    private static final String REPORT_FROM = """
            FROM reports r
            JOIN users ru ON ru.id = r.reporter_id
            LEFT JOIN users tu ON r.target_type = 'USER' AND tu.id = r.target_id
            LEFT JOIN conversations c ON r.target_type = 'CONVERSATION' AND c.id = r.target_id
            LEFT JOIN messages m ON r.target_type = 'MESSAGE' AND m.id = r.target_id
            LEFT JOIN users mu ON mu.id = m.sender_id
            LEFT JOIN users assignee ON assignee.id = r.assignee_id
            LEFT JOIN users resolver ON resolver.id = r.resolved_by
            WHERE r.target_type IN """ + SAFETY_TARGETS + "\n";

    private static final String SUMMARY_SELECT = """
            SELECT count(*) AS total_count,
                   count(*) FILTER (WHERE r.status = 'OPEN') AS open_count,
                   count(*) FILTER (WHERE r.status = 'REVIEWED') AS reviewed_count,
                   count(*) FILTER (WHERE r.status = 'DISMISSED') AS dismissed_count,
                   count(*) FILTER (WHERE r.status = 'OPEN'
                       AND r.created_at < now() - make_interval(hours => :slaHours)) AS overdue_count,
                   count(*) FILTER (WHERE r.status = 'OPEN' AND r.assignee_id IS NULL) AS unassigned_count
            FROM reports r
            WHERE r.target_type IN """ + SAFETY_TARGETS;

    public record Assignee(UUID userId, String displayName, User.Role role) {
    }

    private record LockedReport(Report.TargetType type, Report.Status status,
                                UUID assignee, long assignmentRevision) {
    }

    private record LockedResolution(UUID id, Report.TargetType type, Report.Status status,
                                    UUID assignee, long assignmentRevision, long resolutionRevision) {
    }

    private record BulkLockedReport(UUID id, Report.TargetType type, Report.Status status,
                                    UUID assignee, long assignmentRevision) {
    }

    private record StaffLock(User.Role effectiveRole, boolean assigneeValid) {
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
    public AdminReportPage<AdminSafetyReportResponse> reports(
            String status, String targetType, int page, int size) {
        return reports(status, targetType, null, false, false, null, page, size);
    }

    /**
     * Newest-first offset page with optional assignee filtering. {@code unassigned}
     * wins over {@code assigneeId}, mirroring the feed queue contract.
     */
    @Transactional(readOnly = true)
    public AdminReportPage<AdminSafetyReportResponse> reports(
            String status, String targetType, UUID assigneeId, boolean unassigned,
            int page, int size) {
        return reports(status, targetType, assigneeId, unassigned, false, null, page, size);
    }

    /**
     * Newest-first offset page with assignee, overdue and SLA filters plus a
     * queue summary. {@code overdue=true} narrows to OPEN reports older than
     * {@code slaHours} (default 24); the summary keeps queue-wide counters.
     */
    @Transactional(readOnly = true)
    public AdminReportPage<AdminSafetyReportResponse> reports(
            String status, String targetType, UUID assigneeId, boolean unassigned,
            boolean overdue, Integer slaHours, int page, int size) {
        int pageNumber = Math.max(page, 0);
        int pageSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        Report.Status statusFilter = parseStatus(status);
        Report.TargetType typeFilter = parseTargetType(targetType);
        int effectiveSlaHours = ReportWorkflowSupport.normalizeSlaHours(slaHours);
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("limit", pageSize)
                .addValue("offset", (long) pageNumber * pageSize)
                .addValue("slaHours", effectiveSlaHours);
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
        if (overdue) {
            where.append(" AND r.status = 'OPEN' AND r.created_at < now() - make_interval(hours => :slaHours)");
        }
        String selection = REPORT_FROM + where;
        Long total = named.queryForObject("SELECT count(*) " + selection, params, Long.class);
        List<AdminSafetyReportResponse> items = named.query(
                REPORT_COLUMNS + selection
                        + " ORDER BY r.created_at DESC, r.id DESC LIMIT :limit OFFSET :offset",
                params, reportMapper());
        ReportQueueSummary summary = named.queryForObject(SUMMARY_SELECT, params,
                (rs, rowNum) -> new ReportQueueSummary(
                        rs.getLong("open_count"), rs.getLong("reviewed_count"),
                        rs.getLong("dismissed_count"), rs.getLong("overdue_count"),
                        rs.getLong("unassigned_count"), rs.getLong("total_count"),
                        effectiveSlaHours));
        long totalCount = total == null ? 0 : total;
        return new AdminReportPage<>(items, pageNumber, pageSize, totalCount,
                ((long) pageNumber + 1) * pageSize < totalCount, summary);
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
    @Transactional
    public void assign(UUID actorId, User.Role role, UUID reportId, UUID assigneeId,
                       long expectedRevision, String ip) {
        StaffLock staff = lockStaff(actorId, role, assigneeId);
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
        jdbc.update("UPDATE reports SET assignee_id = ?, assignment_revision = assignment_revision + 1, "
                + "updated_at = now() WHERE id = ?", assigneeId, reportId);
        auditService.record(actorId, staff.effectiveRole(), "SAFETY_REPORT_ASSIGN", "REPORT", reportId.toString(), null,
                Map.of("fromAssigneeId", previous == null ? "" : previous.toString(),
                        "toAssigneeId", assigneeId == null ? "" : assigneeId.toString(),
                        "assignmentRevision", expectedRevision + 1), ip);
    }

    /**
     * Locks actor and assignee together in canonical UUID order (FOR SHARE)
     * before the report row. Separate actor→assignee lock calls could
     * deadlock with suspend/demote/account-deletion, which lock all admin
     * rows in id order. Never lock by caller-supplied order.
     */
    private StaffLock lockStaff(UUID actorId, User.Role role, UUID assigneeId) {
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
        Map<UUID, User.Role> liveRoles = new HashMap<>();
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
        if (liveActor != User.Role.ADMIN && liveActor != User.Role.MODERATOR) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Staff role required");
        }
        if (role == User.Role.ADMIN && liveActor != User.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        User.Role liveAssignee = assigneeId == null ? null : liveRoles.get(assigneeId);
        boolean validAssignee = assigneeId == null
                || liveAssignee == User.Role.ADMIN || liveAssignee == User.Role.MODERATOR;
        return new StaffLock(liveActor, validAssignee);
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

    private LockedResolution lockResolution(UUID id) {
        return jdbc.query("""
                SELECT id, target_type, status, assignee_id, assignment_revision, resolution_revision
                FROM reports WHERE id = ? AND target_type IN """ + SAFETY_TARGETS + " FOR UPDATE",
                resolutionMapper(), id).stream().findFirst()
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Report not found"));
    }

    private static RowMapper<LockedResolution> resolutionMapper() {
        return (rs, row) -> new LockedResolution(
                rs.getObject("id", UUID.class),
                Report.TargetType.valueOf(rs.getString("target_type")),
                Report.Status.valueOf(rs.getString("status")),
                rs.getObject("assignee_id", UUID.class),
                rs.getLong("assignment_revision"),
                rs.getLong("resolution_revision"));
    }

    /**
     * Resolves one safety report to {@code REVIEWED} or {@code DISMISSED}.
     * Dismissing requires a reason; the audit row, timeline event and update
     * commit together. Existing clients without expectedRevision/expectedStatus
     * still resolve OPEN reports once; any later resolve is 409.
     */
    @Transactional
    public void resolve(UUID actorId, User.Role actorRole, UUID reportId,
                        String status, String reason, String ip) {
        resolve(actorId, actorRole, reportId, status, reason, null, null, ip);
    }

    @Transactional
    public void resolve(UUID actorId, User.Role actorRole, UUID reportId,
                        String status, String reason, Long expectedRevision,
                        String expectedStatus, String ip) {
        Report.Status target = parseResolution(status);
        String cleanReason = optionalReason(reason);
        if (target == Report.Status.DISMISSED && cleanReason == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "reason is required when dismissing a report");
        }
        Report.Status expected = parseExpectedStatus(expectedStatus);
        validateExpectedRevision(expectedRevision);
        User.Role liveRole = requireLiveActor(actorId, actorRole);
        LockedResolution report = lockResolution(reportId);
        requireResolvable(report.status(), report.resolutionRevision(), expectedRevision, expected);
        applyResolution(actorId, liveRole, "SAFETY_REPORT_RESOLVE", reportId, report.type(),
                report.status(), report.resolutionRevision(), target, cleanReason, ip);
        log.info("Safety report {} ({}) resolved as {} by {}",
                reportId, report.type(), target, actorId);
    }

    /** Bulk resolve: 1..50 ids, canonical lock order, per-target results/audit rows. */
    @Transactional
    public ReportBulkResult bulkResolve(UUID actorId, User.Role actorRole, List<UUID> reportIds,
                                        String status, String reason, Long expectedRevision,
                                        String expectedStatus, String ip) {
        List<UUID> ids = ReportWorkflowSupport.validateBulkIds(reportIds);
        Report.Status target = parseResolution(status);
        String cleanReason = optionalReason(reason);
        if (target == Report.Status.DISMISSED && cleanReason == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "reason is required when dismissing a report");
        }
        Report.Status expected = parseExpectedStatus(expectedStatus);
        validateExpectedRevision(expectedRevision);
        User.Role liveRole = requireLiveActor(actorId, actorRole);
        List<LockedResolution> locked = named.query("""
                SELECT id, target_type, status, assignee_id, assignment_revision, resolution_revision
                FROM reports WHERE id IN (:ids) AND target_type IN """ + SAFETY_TARGETS + """
                 ORDER BY id FOR UPDATE
                """, new MapSqlParameterSource("ids", ids), resolutionMapper());
        Map<UUID, LockedResolution> byId = new HashMap<>();
        for (LockedResolution row : locked) {
            byId.put(row.id(), row);
        }
        List<ReportBulkResult.Item> results = new ArrayList<>();
        for (UUID id : ids) {
            LockedResolution report = byId.get(id);
            if (report == null) {
                results.add(ReportBulkResult.Item.failed(id, "NOT_FOUND",
                        ApiErrorCode.NOT_FOUND, "Report not found"));
                continue;
            }
            if (report.status() != Report.Status.OPEN) {
                results.add(ReportBulkResult.Item.failed(id, "CONFLICT",
                        ApiErrorCode.REPORT_RESOLUTION_CONFLICT, "Report is already resolved"));
                continue;
            }
            if ((expectedRevision != null && report.resolutionRevision() != expectedRevision)
                    || (expected != null && report.status() != expected)) {
                results.add(ReportBulkResult.Item.failed(id, "CONFLICT",
                        ApiErrorCode.REPORT_RESOLUTION_CONFLICT,
                        "The report changed. Reload and try again"));
                continue;
            }
            applyResolution(actorId, liveRole, "SAFETY_REPORT_RESOLVE", id, report.type(),
                    report.status(), report.resolutionRevision(), target, cleanReason, ip);
            results.add(ReportBulkResult.Item.succeeded(id, "RESOLVED"));
            log.info("Safety report {} ({}) bulk-resolved as {} by {}",
                    id, report.type(), target, actorId);
        }
        return ReportBulkResult.of(results);
    }

    /** Bulk claim/assign/release: 1..50 ids, canonical lock order, per-target results. */
    @Transactional
    public ReportBulkResult bulkAssign(UUID actorId, User.Role role, List<UUID> reportIds,
                                       UUID assigneeId, Long expectedRevision, String ip) {
        List<UUID> ids = ReportWorkflowSupport.validateBulkIds(reportIds);
        validateExpectedRevision(expectedRevision);
        StaffLock staff = lockStaff(actorId, role, assigneeId);
        if (!staff.assigneeValid()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Select an active staff member");
        }
        List<BulkLockedReport> locked = named.query("""
                SELECT id, target_type, status, assignee_id, assignment_revision
                FROM reports WHERE id IN (:ids) AND target_type IN """ + SAFETY_TARGETS + """
                 ORDER BY id FOR UPDATE
                """, new MapSqlParameterSource("ids", ids), (rs, row) -> new BulkLockedReport(
                rs.getObject("id", UUID.class),
                Report.TargetType.valueOf(rs.getString("target_type")),
                Report.Status.valueOf(rs.getString("status")),
                rs.getObject("assignee_id", UUID.class),
                rs.getLong("assignment_revision")));
        Map<UUID, BulkLockedReport> byId = new HashMap<>();
        for (BulkLockedReport row : locked) {
            byId.put(row.id(), row);
        }
        List<ReportBulkResult.Item> results = new ArrayList<>();
        for (UUID id : ids) {
            BulkLockedReport report = byId.get(id);
            if (report == null) {
                results.add(ReportBulkResult.Item.failed(id, "NOT_FOUND",
                        ApiErrorCode.NOT_FOUND, "Report not found"));
                continue;
            }
            UUID previous = report.assignee();
            if (report.status() != Report.Status.OPEN
                    || (expectedRevision != null && report.assignmentRevision() != expectedRevision)) {
                results.add(ReportBulkResult.Item.failed(id, "CONFLICT",
                        ApiErrorCode.REPORT_ASSIGNMENT_CONFLICT,
                        "The report changed. Reload and try again"));
                continue;
            }
            if (staff.effectiveRole() == User.Role.MODERATOR && !(actorId.equals(assigneeId)
                    ? previous == null || previous.equals(actorId)
                    : assigneeId == null && actorId.equals(previous))) {
                results.add(ReportBulkResult.Item.failed(id, "FORBIDDEN",
                        ApiErrorCode.FORBIDDEN,
                        "Moderators can claim unassigned reports or release their own"));
                continue;
            }
            if (Objects.equals(previous, assigneeId)) {
                results.add(ReportBulkResult.Item.succeeded(id, "UNCHANGED"));
                continue;
            }
            jdbc.update("UPDATE reports SET assignee_id = ?, assignment_revision = assignment_revision + 1, "
                    + "updated_at = now() WHERE id = ?", assigneeId, id);
            auditService.record(actorId, staff.effectiveRole(), "SAFETY_REPORT_ASSIGN", "REPORT",
                    id.toString(), null,
                    Map.of("fromAssigneeId", previous == null ? "" : previous.toString(),
                            "toAssigneeId", assigneeId == null ? "" : assigneeId.toString(),
                            "assignmentRevision", report.assignmentRevision() + 1), ip);
            results.add(ReportBulkResult.Item.succeeded(id,
                    assigneeId == null ? "RELEASED" : "ASSIGNED"));
        }
        return ReportBulkResult.of(results);
    }

    private void applyResolution(UUID actorId, User.Role actorRole, String auditAction,
                                 UUID reportId, Report.TargetType type,
                                 Report.Status previousStatus, long previousRevision,
                                 Report.Status target, String cleanReason, String ip) {
        List<Instant> updated = jdbc.query("""
                UPDATE reports
                SET status = ?, resolved_by = ?, resolved_at = now(), resolution_reason = ?,
                    resolution_revision = resolution_revision + 1, updated_at = now()
                WHERE id = ?
                RETURNING resolved_at
                """, (rs, row) -> {
            OffsetDateTime value = rs.getObject(1, OffsetDateTime.class);
            return value == null ? null : value.toInstant();
        }, target.name(), actorId, cleanReason, reportId);
        Instant resolvedAt = updated.isEmpty() || updated.getFirst() == null
                ? Instant.now() : updated.getFirst();
        long newRevision = previousRevision + 1;
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("status", target.name());
        detail.put("targetType", type.name());
        detail.put("previousStatus", previousStatus.name());
        detail.put("previousRevision", previousRevision);
        detail.put("resolutionRevision", newRevision);
        detail.put("resolutionReason", cleanReason);
        detail.put("resolvedBy", actorId.toString());
        detail.put("resolvedAt", resolvedAt.toString());
        auditService.record(actorId, actorRole, auditAction, "REPORT", reportId.toString(),
                cleanReason, detail, ip);
        ReportWorkflowSupport.appendResolvedEvent(jdbc, reportId, actorId, cleanReason, target,
                previousStatus, newRevision, previousRevision);
    }

    private static void requireResolvable(Report.Status current, long revision,
                                          Long expectedRevision, Report.Status expectedStatus) {
        if (current != Report.Status.OPEN) {
            throw ApiException.of(ApiErrorCode.REPORT_RESOLUTION_CONFLICT,
                    "Report is already resolved");
        }
        if ((expectedRevision != null && revision != expectedRevision)
                || (expectedStatus != null && current != expectedStatus)) {
            throw ApiException.of(ApiErrorCode.REPORT_RESOLUTION_CONFLICT,
                    "The report changed. Reload and try again");
        }
    }

    private static void validateExpectedRevision(Long expectedRevision) {
        if (expectedRevision != null && expectedRevision < 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "expectedRevision must not be negative");
        }
    }

    private static Report.Status parseExpectedStatus(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return parseStatus(raw);
    }

    /** Report timeline: workflow events plus staff notes. */
    @Transactional(readOnly = true)
    public ReportTimelineResponse timeline(UUID reportId) {
        return ReportWorkflowSupport.timeline(jdbc, SAFETY_TARGETS, reportId);
    }

    /** Appends one staff note to the report timeline; audited. */
    @Transactional
    public ReportTimelineResponse.Note addNote(UUID actorId, User.Role actorRole,
                                               UUID reportId, String body, String ip) {
        ReportWorkflowSupport.cleanNoteBody(body);
        User.Role liveRole = requireLiveActor(actorId, actorRole);
        return ReportWorkflowSupport.addNote(jdbc, auditService, SAFETY_TARGETS,
                "SAFETY_REPORT_NOTE", actorId, liveRole, reportId, body, ip);
    }

    /**
     * Re-checks the caller's live role inside the transaction. The JWT filter's
     * validity cache is per node, so a demoted/suspended staff token on another
     * node could otherwise still assign or resolve reports for up to its TTL.
     * Locks the actor row FOR SHARE before any report row lock.
     */
    private User.Role requireLiveActor(UUID actorId, User.Role claimedRole) {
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
        // AUDITOR and SUPPORT are staff for read-only console routes but never
        // mutate the safety-report triage queue; only live operators pass.
        if (live != User.Role.ADMIN && live != User.Role.MODERATOR) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Staff role required");
        }
        if (claimedRole == User.Role.ADMIN && live != User.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        return live;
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
                    isMessage && rs.getBoolean("target_message_expired"),
                    rs.getObject("resolved_by", UUID.class),
                    rs.getString("resolved_by_name"),
                    instant(rs, "resolved_at"),
                    rs.getString("resolution_reason"),
                    rs.getLong("resolution_revision"),
                    instant(rs, "updated_at"),
                    rs.getBoolean("overdue"),
                    instant(rs, "sla_due_at"));
        };
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
