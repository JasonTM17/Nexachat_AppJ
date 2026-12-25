package com.nexachat.feed.admin.service;

import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.event.ContentSafetyEvent;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.report.entity.Report;
import com.nexachat.report.admin.dto.AdminReportPage;
import com.nexachat.report.admin.dto.ReportBulkResult;
import com.nexachat.report.admin.dto.ReportQueueSummary;
import com.nexachat.report.admin.dto.ReportTimelineResponse;
import com.nexachat.report.admin.support.ReportWorkflowSupport;
import com.nexachat.user.entity.User;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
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
import com.nexachat.feed.admin.dto.AdminFeedReportResponse;
/**
 * Staff moderation of the public feed: the report queue over posts, comments
 * and notes, hide/unhide, and report resolution.
 *
 * <p>Every mutation writes one {@code admin_audit_log} row in the same
 * transaction through {@link AdminAuditService}, so a hide that cannot be
 * audited does not commit. Report resolutions additionally append a
 * {@code report_events} timeline row and are optimistic on
 * {@code resolution_revision}. Hiding is idempotent: hiding an already-hidden
 * row succeeds without a second audit row, and unhiding a visible row is a
 * no-op.
 */
@Service
public class AdminFeedService {

    private static final Logger log = LoggerFactory.getLogger(AdminFeedService.class);

    public static final int MAX_PAGE_SIZE = 100;
    public static final int DEFAULT_PAGE_SIZE = 25;

    private static final String FEED_TARGETS = "('POST', 'COMMENT', 'NOTE')";

    /**
     * Eligibility join for a reported post's video: the single media slot
     * holds a bound, undeleted, in-size-limit MP4 owned by the post author.
     * Shared verbatim by the queue listing and the preview authorization so
     * both answer the same question.
     */
    private static final String POST_VIDEO_JOIN = """
            LEFT JOIN public_images v ON v.id = p.image_id AND v.owner_id = p.author_id
                AND v.bound_at IS NOT NULL AND p.deleted_at IS NULL
                AND v.mime_type = :videoMime AND v.size_bytes BETWEEN 1 AND :maxVideoBytes
            """;

    private static final String REPORT_COLUMNS = """
            SELECT r.id, r.target_type, r.target_id, r.reason, r.details, r.message_snapshot,
                   r.status, r.created_at, r.reporter_id, ru.display_name AS reporter_name,
                   COALESCE(p.author_id, c.author_id, r.note_author_id) AS author_id,
                   COALESCE(pu.display_name, cu.display_name, nu.display_name) AS author_name,
                   COALESCE(p.body, c.body) AS target_body,
                   (p.id IS NOT NULL AND p.deleted_at IS NOT NULL)
                       OR (c.id IS NOT NULL AND c.deleted_at IS NOT NULL)
                       OR (r.target_type = 'NOTE' AND n.id IS NULL) AS target_deleted,
                   (p.id IS NOT NULL AND p.hidden_at IS NOT NULL)
                       OR (c.id IS NOT NULL AND c.hidden_at IS NOT NULL)
                       OR (n.id IS NOT NULL AND n.hidden_at IS NOT NULL) AS target_hidden,
                   COALESCE(p.created_at, c.created_at, n.created_at) AS target_created_at,
                   v.id IS NOT NULL AS target_has_video, r.short_video,
                   n.id IS NOT NULL AND n.revision IS DISTINCT FROM r.note_revision AS target_changed,
                   r.assignee_id, assignee.display_name AS assignee_name, r.assignment_revision,
                   r.resolved_by, resolver.display_name AS resolved_by_name, r.resolved_at,
                   r.resolution_reason, r.resolution_revision, r.updated_at,
                   (r.status = 'OPEN'
                       AND r.created_at < now() - make_interval(hours => :slaHours)) AS overdue,
                   r.created_at + make_interval(hours => :slaHours) AS sla_due_at,
                   COALESCE(p.hidden_by, c.hidden_by, n.hidden_by) AS hidden_by,
                   hu.display_name AS hidden_by_name,
                   COALESCE(p.hidden_at, c.hidden_at, n.hidden_at) AS hidden_at,
                   COALESCE(p.hidden_reason, c.hidden_reason, n.hidden_reason) AS hidden_reason
            """;

    private static final String REPORT_FROM = """
            FROM reports r
            JOIN users ru ON ru.id = r.reporter_id
            LEFT JOIN public_posts p ON r.target_type = 'POST' AND p.id = r.target_id
            LEFT JOIN users pu ON pu.id = p.author_id
            LEFT JOIN public_comments c ON r.target_type = 'COMMENT' AND c.id = r.target_id
            LEFT JOIN users cu ON cu.id = c.author_id
            LEFT JOIN users nu ON nu.id = r.note_author_id
            LEFT JOIN account_notes n ON r.target_type = 'NOTE' AND n.id = r.target_id
                AND n.expires_at > now() AND nu.deleted_at IS NULL
            LEFT JOIN users assignee ON assignee.id = r.assignee_id
            LEFT JOIN users resolver ON resolver.id = r.resolved_by
            LEFT JOIN users hu ON hu.id = COALESCE(p.hidden_by, c.hidden_by, n.hidden_by)
            """ + POST_VIDEO_JOIN + """
            WHERE r.target_type IN ('POST', 'COMMENT', 'NOTE')
            """;

    public enum ContentFilter { ALL, POST, COMMENT, NOTE, SHORT_VIDEO }

    public record Assignee(UUID userId, String displayName, User.Role role) {}

    private record LockedReport(UUID targetId, Report.TargetType type, Report.Status status,
                                Integer noteRevision, UUID assignee, long assignmentRevision) {}

    private record LockedResolution(UUID id, UUID targetId, Report.TargetType type, Report.Status status,
                                    Integer noteRevision, UUID assignee, long assignmentRevision,
                                    long resolutionRevision) {}

    private record BulkLockedReport(UUID id, Report.TargetType type, Report.Status status,
                                    UUID assignee, long assignmentRevision) {}

    private record StaffLock(User.Role effectiveRole, boolean assigneeValid) {}

    private record NoteState(int revision, boolean hidden) {}

    private record UnhiddenPost(UUID authorId, String body) {}

    private record UnhiddenComment(UUID postId, UUID authorId, String body) {}

    private record RescanComment(UUID id, UUID authorId, String body) {}

    /** Upper bound on live comments re-queued when a hidden post is restored. */
    private static final int MAX_UNHIDE_RESCAN_COMMENTS = 200;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final AdminAuditService auditService;
    private final QuotaStore quotaStore;
    private final AdminAuthorityService authority;
    private final ApplicationEventPublisher eventPublisher;

    public AdminFeedService(JdbcTemplate jdbc, AdminAuditService auditService,
                            QuotaStore quotaStore, AdminAuthorityService authority,
                            ApplicationEventPublisher eventPublisher) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.auditService = auditService;
        this.quotaStore = quotaStore;
        this.authority = authority;
        this.eventPublisher = eventPublisher;
    }

    private static MapSqlParameterSource videoParams() {
        return new MapSqlParameterSource()
                .addValue("videoMime", FeedImageService.VIDEO_MIME)
                .addValue("maxVideoBytes", FeedImageService.MAX_VIDEO_BYTES);
    }

    /** Omitting content keeps the queue shape used by earlier Admin bundles. */
    @Transactional(readOnly = true)
    public AdminReportPage<AdminFeedReportResponse> reports(String status, ContentFilter content,
            UUID assigneeId, boolean unassigned, int page, int size) {
        return reports(status, content, assigneeId, unassigned, false, null, page, size);
    }

    /**
     * Feed report queue with content/status/assignee/overdue filters and a
     * queue summary. {@code overdue=true} narrows to OPEN reports older than
     * {@code slaHours} (default 24).
     */
    @Transactional(readOnly = true)
    public AdminReportPage<AdminFeedReportResponse> reports(String status, ContentFilter content,
            UUID assigneeId, boolean unassigned, boolean overdue, Integer slaHours,
            int page, int size) {
        int pageNumber = Math.max(page, 0);
        int pageSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        Report.Status filter = parseStatus(status);
        int effectiveSlaHours = ReportWorkflowSupport.normalizeSlaHours(slaHours);
        MapSqlParameterSource params = videoParams()
                .addValue("limit", pageSize)
                .addValue("offset", (long) pageNumber * pageSize)
                .addValue("slaHours", effectiveSlaHours);
        StringBuilder where = new StringBuilder();
        if (content == null) {
            where.append(" AND r.target_type IN ('POST', 'COMMENT')");
        } else if (content == ContentFilter.SHORT_VIDEO) {
            where.append(" AND r.short_video");
        } else if (content != ContentFilter.ALL) {
            where.append(" AND r.target_type = :content");
            params.addValue("content", content.name());
        }
        if (filter != null) {
            where.append(" AND r.status = :status");
            params.addValue("status", filter.name());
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
        Long total = named.queryForObject(
                "SELECT count(*) " + selection, params, Long.class);
        List<AdminFeedReportResponse> items = named.query(
                REPORT_COLUMNS + selection + " ORDER BY r.created_at DESC, r.id DESC LIMIT :limit OFFSET :offset",
                params, reportMapper());
        StringBuilder summaryWhere = new StringBuilder(" WHERE r.target_type IN ('POST', 'COMMENT', 'NOTE')");
        if (content == null) {
            summaryWhere.append(" AND r.target_type IN ('POST', 'COMMENT')");
        } else if (content == ContentFilter.SHORT_VIDEO) {
            summaryWhere.append(" AND r.short_video");
        } else if (content != ContentFilter.ALL) {
            summaryWhere.append(" AND r.target_type = :content");
        }
        ReportQueueSummary summary = named.queryForObject("""
                SELECT count(*) AS total_count,
                       count(*) FILTER (WHERE r.status = 'OPEN') AS open_count,
                       count(*) FILTER (WHERE r.status = 'REVIEWED') AS reviewed_count,
                       count(*) FILTER (WHERE r.status = 'DISMISSED') AS dismissed_count,
                       count(*) FILTER (WHERE r.status = 'OPEN'
                           AND r.created_at < now() - make_interval(hours => :slaHours)) AS overdue_count,
                       count(*) FILTER (WHERE r.status = 'OPEN' AND r.assignee_id IS NULL) AS unassigned_count
                FROM reports r
                """ + summaryWhere, params,
                (rs, rowNum) -> new ReportQueueSummary(
                        rs.getLong("open_count"), rs.getLong("reviewed_count"),
                        rs.getLong("dismissed_count"), rs.getLong("overdue_count"),
                        rs.getLong("unassigned_count"), rs.getLong("total_count"),
                        effectiveSlaHours));
        long totalCount = total == null ? 0 : total;
        return new AdminReportPage<>(items, pageNumber, pageSize, totalCount,
                ((long) pageNumber + 1) * pageSize < totalCount, summary);
    }

    @Transactional(readOnly = true)
    public List<Assignee> assignees() {
        return jdbc.query("""
                SELECT id, display_name, role FROM users
                WHERE role IN ('ADMIN', 'MODERATOR') AND deleted_at IS NULL AND suspended_at IS NULL
                ORDER BY display_name, id
                """, (rs, row) -> new Assignee(rs.getObject("id", UUID.class),
                rs.getString("display_name"), User.Role.valueOf(rs.getString("role"))));
    }

    @Transactional
    public void assign(UUID actorId, User.Role role, UUID reportId, UUID assigneeId,
                       long expectedRevision, String ip) {
        // Lock canonical parent order: users (FOR SHARE) before reports (FOR UPDATE)
        // to avoid AB-BA deadlocks with account deletion. Actor and assignee are
        // locked together in canonical UUID order and the live actor role is used
        // for the moderator claim restriction.
        User.Role liveRole = authority.lockActiveStaffWithUser(actorId, assigneeId, false,
                User.Role.ADMIN, User.Role.MODERATOR);
        boolean validAssignee = assigneeId == null || !jdbc.queryForList("""
                SELECT id FROM users WHERE id = ? AND role IN ('ADMIN', 'MODERATOR')
                AND deleted_at IS NULL AND suspended_at IS NULL
                """, UUID.class, assigneeId).isEmpty();
        LockedReport report = lockSocialReport(reportId);
        UUID previous = report.assignee();
        if (report.status() != Report.Status.OPEN || report.assignmentRevision() != expectedRevision) {
            throw ApiException.of(ApiErrorCode.REPORT_ASSIGNMENT_CONFLICT, "The report changed. Reload and try again");
        }
        if (liveRole == User.Role.MODERATOR && !(actorId.equals(assigneeId)
                ? previous == null || previous.equals(actorId)
                : assigneeId == null && actorId.equals(previous))) {
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Moderators can claim unassigned reports or release their own");
        }
        if (Objects.equals(previous, assigneeId)) {
            return;
        }
        if (!validAssignee) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Select an active staff member");
        }
        jdbc.update("UPDATE reports SET assignee_id = ?, assignment_revision = assignment_revision + 1, "
                + "updated_at = now() WHERE id = ?", assigneeId, reportId);
        auditService.record(actorId, liveRole, "FEED_REPORT_ASSIGN", "REPORT", reportId.toString(), null,
                Map.of("fromAssigneeId", previous == null ? "" : previous.toString(),
                        "toAssigneeId", assigneeId == null ? "" : assigneeId.toString(),
                        "assignmentRevision", expectedRevision + 1), ip);
    }

    @Transactional
    public void setNoteHidden(UUID actorId, User.Role role, UUID reportId, boolean hidden,
                              String reason, String ip) {
        String cleanReason = requireReason(reason);
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        LockedReport report = lockSocialReport(reportId);
        if (report.type() != Report.TargetType.NOTE) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Note report not found");
        }
        NoteState note = jdbc.query("""
                SELECT revision, hidden_at IS NOT NULL AS hidden FROM account_notes
                WHERE id = ? AND expires_at > clock_timestamp() FOR UPDATE
                """, (rs, row) -> new NoteState(rs.getInt("revision"), rs.getBoolean("hidden")), report.targetId())
                .stream().findFirst().orElseThrow(() -> ApiException.of(ApiErrorCode.NOTE_UNAVAILABLE));
        if (!Objects.equals(report.noteRevision(), note.revision())) {
            throw ApiException.of(ApiErrorCode.NOTE_CONFLICT, "The note was edited after this report");
        }
        if (note.hidden() == hidden) {
            return;
        }
        jdbc.update("""
                UPDATE account_notes
                SET hidden_at = CASE WHEN ? THEN clock_timestamp() ELSE NULL END,
                    hidden_by = CASE WHEN ? THEN ? ELSE NULL END,
                    hidden_reason = CASE WHEN ? THEN ? ELSE NULL END
                WHERE id = ?
                """, hidden, hidden, actorId, hidden, cleanReason, report.targetId());
        if (hidden) {
            jdbc.update("""
                    DELETE FROM activity_notifications
                    WHERE kind = 'NOTE_REPLY' AND NOT superseded AND secondary_id = ?
                    """, report.targetId());
        }
        auditService.record(actorId, liveRole, hidden ? "NOTE_REPORT_HIDE" : "NOTE_REPORT_UNHIDE",
                "NOTE", report.targetId().toString(), cleanReason, Map.of("reportId", reportId), ip);
    }

    private LockedReport lockSocialReport(UUID id) {
        return jdbc.query("""
                SELECT target_id, target_type, status, note_revision, assignee_id, assignment_revision
                FROM reports WHERE id = ? AND target_type IN ('POST', 'COMMENT', 'NOTE') FOR UPDATE
                """, (rs, row) -> new LockedReport(rs.getObject("target_id", UUID.class),
                Report.TargetType.valueOf(rs.getString("target_type")), Report.Status.valueOf(rs.getString("status")),
                rs.getObject("note_revision", Integer.class), rs.getObject("assignee_id", UUID.class),
                rs.getLong("assignment_revision")), id).stream().findFirst()
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Report not found"));
    }

    private LockedResolution lockResolution(UUID id) {
        return jdbc.query("""
                SELECT id, target_id, target_type, status, note_revision, assignee_id,
                       assignment_revision, resolution_revision
                FROM reports WHERE id = ? AND target_type IN ('POST', 'COMMENT', 'NOTE') FOR UPDATE
                """, resolutionMapper(), id).stream().findFirst()
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "Report not found"));
    }

    private static RowMapper<LockedResolution> resolutionMapper() {
        return (rs, row) -> new LockedResolution(
                rs.getObject("id", UUID.class),
                rs.getObject("target_id", UUID.class),
                Report.TargetType.valueOf(rs.getString("target_type")),
                Report.Status.valueOf(rs.getString("status")),
                rs.getObject("note_revision", Integer.class),
                rs.getObject("assignee_id", UUID.class),
                rs.getLong("assignment_revision"),
                rs.getLong("resolution_revision"));
    }

    /** Hides a post; idempotent, audited. */
    @Transactional
    public void hidePost(UUID actorId, User.Role actorRole, UUID postId, String reason, String ip) {
        String cleanReason = requireReason(reason);
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        int updated = jdbc.update("""
                        UPDATE public_posts
                        SET hidden_at = now(), hidden_by = ?, hidden_reason = ?
                        WHERE id = ? AND hidden_at IS NULL
                        """, actorId, cleanReason, postId);
        requireTargetExists(updated, "public_posts", postId, ApiErrorCode.POST_NOT_FOUND);
        if (updated == 1) {
            jdbc.update("""
                    DELETE FROM content_safety_signals
                    WHERE (source_type = 'POST' AND source_id = ?)
                       OR (source_type = 'COMMENT' AND source_id IN
                           (SELECT id FROM public_comments WHERE post_id = ?))
                    """, postId, postId);
            jdbc.update("""
                    DELETE FROM activity_notifications
                    WHERE target_id = ? AND kind IN ('POST_REACTION', 'POST_COMMENT')
                    """, postId);
            auditService.record(actorId, liveRole, "FEED_POST_HIDE", "POST", postId.toString(),
                    cleanReason, Map.of("reason", cleanReason), ip);
            log.info("Feed post {} hidden by {}", postId, actorId);
        }
    }

    /**
     * Unhides a post; idempotent, audited. Restoring a live, nonblank body
     * publishes a {@link ContentSafetyEvent} inside the transaction so the
     * existing after-commit content-safety listener re-scans content whose
     * signal was removed when it was hidden. Live comments whose signals
     * {@link #hidePost} deleted are re-queued too, newest first and bounded so
     * one restore cannot flood the event list or bounded scan queue.
     */
    @Transactional
    public void unhidePost(UUID actorId, User.Role actorRole, UUID postId, String reason, String ip) {
        String cleanReason = optionalReason(reason);
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        List<UnhiddenPost> changed = jdbc.query("""
                        UPDATE public_posts
                        SET hidden_at = NULL, hidden_by = NULL, hidden_reason = NULL
                        WHERE id = ? AND hidden_at IS NOT NULL AND deleted_at IS NULL
                        RETURNING author_id, body
                        """, (rs, row) -> new UnhiddenPost(
                        rs.getObject("author_id", UUID.class),
                        rs.getString("body")), postId);
        requireTargetExists(changed.size(), "public_posts", postId, ApiErrorCode.POST_NOT_FOUND);
        if (!changed.isEmpty()) {
            UnhiddenPost post = changed.getFirst();
            auditService.record(actorId, liveRole, "FEED_POST_UNHIDE", "POST", postId.toString(),
                    cleanReason, null, ip);
            publishContentRescan(ContentSafetyEvent.SourceType.POST, postId,
                    post.authorId(), post.body());
            publishCommentRescans(postId);
            log.info("Feed post {} unhidden by {}", postId, actorId);
        }
    }

    /**
     * Publishes comment scan events for the restored post's live nonblank
     * comments. {@code hidePost} deletes the post's and its comments' signals
     * in one statement, so restoring only the post event would leave flagged
     * comments without signals. Each event is delivered to the existing
     * AFTER_COMMIT listener after the unhide commits; the query is bounded so
     * a huge thread cannot create unbounded in-transaction events.
     */
    private void publishCommentRescans(UUID postId) {
        if (eventPublisher == null) {
            return;
        }
        List<RescanComment> comments = jdbc.query("""
                        SELECT id, author_id, body
                        FROM public_comments
                        WHERE post_id = ? AND deleted_at IS NULL AND hidden_at IS NULL
                          AND body IS NOT NULL AND btrim(body) <> ''
                        ORDER BY created_at DESC, id DESC
                        LIMIT ?
                        """, (rs, row) -> new RescanComment(
                        rs.getObject("id", UUID.class),
                        rs.getObject("author_id", UUID.class),
                        rs.getString("body")), postId, MAX_UNHIDE_RESCAN_COMMENTS);
        if (comments == null || comments.isEmpty()) {
            return;
        }
        for (RescanComment comment : comments) {
            publishContentRescan(ContentSafetyEvent.SourceType.COMMENT, comment.id(),
                    comment.authorId(), comment.body());
        }
    }

    /**
     * Hides a comment; idempotent, audited, and moves the post's comment count.
     * A comment its author already deleted is left alone: the delete already
     * moved the count, so hiding it must not decrement a second time.
     */
    @Transactional
    public void hideComment(UUID actorId, User.Role actorRole, UUID commentId, String reason,
                            String ip) {
        String cleanReason = requireReason(reason);
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        List<UUID> changed = jdbc.queryForList("""
                        UPDATE public_comments
                        SET hidden_at = now(), hidden_by = ?, hidden_reason = ?
                        WHERE id = ? AND hidden_at IS NULL AND deleted_at IS NULL
                        RETURNING post_id
                        """, UUID.class, actorId, cleanReason, commentId);
        if (changed.isEmpty()) {
            requireTargetExists(0, "public_comments", commentId, ApiErrorCode.COMMENT_NOT_FOUND);
            return;
        }
        jdbc.update("""
                        DELETE FROM content_safety_signals
                        WHERE source_type = 'COMMENT' AND source_id = ?
                        """, commentId);
        jdbc.update("""
                        UPDATE public_posts
                        SET comment_count = GREATEST(comment_count - 1, 0)
                        WHERE id = ?
                        """, changed.get(0));
        jdbc.update("""
                        DELETE FROM activity_notifications
                        WHERE kind = 'POST_COMMENT' AND secondary_id = ?
                        """, commentId);
        auditService.record(actorId, liveRole, "FEED_COMMENT_HIDE", "COMMENT",
                commentId.toString(), cleanReason, Map.of("reason", cleanReason), ip);
        log.info("Feed comment {} hidden by {}", commentId, actorId);
    }

    /**
     * Unhides a comment; idempotent, audited, and moves the post's comment
     * count. Like hide, it skips comments the author already deleted. A
     * restored nonblank body publishes a {@link ContentSafetyEvent} for an
     * after-commit rescan, matching post unhide.
     */
    @Transactional
    public void unhideComment(UUID actorId, User.Role actorRole, UUID commentId, String reason,
                              String ip) {
        String cleanReason = optionalReason(reason);
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        List<UnhiddenComment> changed = jdbc.query("""
                        UPDATE public_comments
                        SET hidden_at = NULL, hidden_by = NULL, hidden_reason = NULL
                        WHERE id = ? AND hidden_at IS NOT NULL AND deleted_at IS NULL
                        RETURNING post_id, author_id, body
                        """, (rs, row) -> new UnhiddenComment(
                        rs.getObject("post_id", UUID.class),
                        rs.getObject("author_id", UUID.class),
                        rs.getString("body")), commentId);
        if (changed.isEmpty()) {
            requireTargetExists(0, "public_comments", commentId, ApiErrorCode.COMMENT_NOT_FOUND);
            return;
        }
        UnhiddenComment comment = changed.getFirst();
        jdbc.update("UPDATE public_posts SET comment_count = comment_count + 1 WHERE id = ?",
                comment.postId());
        auditService.record(actorId, liveRole, "FEED_COMMENT_UNHIDE", "COMMENT",
                commentId.toString(), cleanReason, null, ip);
        publishContentRescan(ContentSafetyEvent.SourceType.COMMENT, commentId,
                comment.authorId(), comment.body());
        log.info("Feed comment {} unhidden by {}", commentId, actorId);
    }

    /** Best-effort rescan hand-off: the existing listener enqueues AFTER_COMMIT. */
    private void publishContentRescan(ContentSafetyEvent.SourceType sourceType, UUID sourceId,
                                      UUID authorId, String body) {
        if (eventPublisher == null || authorId == null || body == null || body.isBlank()) {
            return;
        }
        eventPublisher.publishEvent(new ContentSafetyEvent(sourceType, sourceId, authorId, body));
    }

    /** Resolves a feed report to {@code REVIEWED} or {@code DISMISSED}; audited. */
    @Transactional
    public void resolveReport(UUID actorId, User.Role actorRole, UUID reportId, String status,
                              String reason, String ip) {
        resolveReport(actorId, actorRole, reportId, status, reason, null, null, ip);
    }

    @Transactional
    public void resolveReport(UUID actorId, User.Role actorRole, UUID reportId, String status,
                              String reason, Long expectedRevision, String expectedStatus, String ip) {
        Report.Status target = parseResolution(status);
        String prelimReason = optionalReason(reason);
        Report.Status expected = parseExpectedStatus(expectedStatus);
        validateExpectedRevision(expectedRevision);
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        LockedResolution report = lockResolution(reportId);
        String cleanReason = report.type() == Report.TargetType.NOTE
                ? requireReason(reason) : prelimReason;
        if (report.status() != Report.Status.OPEN) {
            throw ApiException.of(ApiErrorCode.REPORT_RESOLUTION_CONFLICT,
                    "Report is already resolved");
        }
        if ((expectedRevision != null && report.resolutionRevision() != expectedRevision)
                || (expected != null && report.status() != expected)) {
            throw ApiException.of(ApiErrorCode.REPORT_RESOLUTION_CONFLICT,
                    "The report changed. Reload and try again");
        }
        applyResolution(actorId, liveRole, "FEED_REPORT_RESOLVE", reportId, report.type(),
                report.status(), report.resolutionRevision(), target, cleanReason, ip);
        log.info("Feed report {} resolved as {} by {}", reportId, target, actorId);
    }

    /** Bulk resolve: 1..50 ids, canonical lock order, per-target results/audit rows. */
    @Transactional
    public ReportBulkResult bulkResolve(UUID actorId, User.Role actorRole, List<UUID> reportIds,
                                        String status, String reason, Long expectedRevision,
                                        String expectedStatus, String ip) {
        List<UUID> ids = ReportWorkflowSupport.validateBulkIds(reportIds);
        Report.Status target = parseResolution(status);
        String prelimReason = optionalReason(reason);
        Report.Status expected = parseExpectedStatus(expectedStatus);
        validateExpectedRevision(expectedRevision);
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        List<LockedResolution> locked = named.query("""
                SELECT id, target_id, target_type, status, note_revision, assignee_id,
                       assignment_revision, resolution_revision
                FROM reports WHERE id IN (:ids) AND target_type IN """ + FEED_TARGETS + """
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
            String cleanReason = prelimReason;
            if (report.type() == Report.TargetType.NOTE) {
                if (prelimReason == null || prelimReason.isBlank()) {
                    results.add(ReportBulkResult.Item.failed(id, "VALIDATION_FAILED",
                            ApiErrorCode.VALIDATION_FAILED, "reason is required"));
                    continue;
                }
                cleanReason = prelimReason.strip();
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
            applyResolution(actorId, liveRole, "FEED_REPORT_RESOLVE", id, report.type(),
                    report.status(), report.resolutionRevision(), target, cleanReason, ip);
            results.add(ReportBulkResult.Item.succeeded(id, "RESOLVED"));
            log.info("Feed report {} bulk-resolved as {} by {}", id, target, actorId);
        }
        return ReportBulkResult.of(results);
    }

    /** Bulk claim/assign/release: 1..50 ids, canonical lock order, per-target results. */
    @Transactional
    public ReportBulkResult bulkAssign(UUID actorId, User.Role role, List<UUID> reportIds,
                                       UUID assigneeId, Long expectedRevision, String ip) {
        List<UUID> ids = ReportWorkflowSupport.validateBulkIds(reportIds);
        validateExpectedRevision(expectedRevision);
        StaffLock staff = lockBulkStaff(actorId, role, assigneeId);
        if (!staff.assigneeValid()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Select an active staff member");
        }
        List<BulkLockedReport> locked = named.query("""
                SELECT id, target_type, status, assignee_id, assignment_revision
                FROM reports WHERE id IN (:ids) AND target_type IN """ + FEED_TARGETS + """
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
            auditService.record(actorId, staff.effectiveRole(), "FEED_REPORT_ASSIGN", "REPORT",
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

    private StaffLock lockBulkStaff(UUID actorId, User.Role claimedRole, UUID assigneeId) {
        if (actorId == null) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        UUID first = actorId;
        UUID second = actorId;
        if (assigneeId != null && !assigneeId.equals(actorId)) {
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
        if (claimedRole == User.Role.ADMIN && liveActor != User.Role.ADMIN) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        User.Role liveAssignee = assigneeId == null ? null : liveRoles.get(assigneeId);
        boolean validAssignee = assigneeId == null
                || liveAssignee == User.Role.ADMIN || liveAssignee == User.Role.MODERATOR;
        return new StaffLock(liveActor, validAssignee);
    }

    /** Report timeline: workflow events plus staff notes. */
    @Transactional(readOnly = true)
    public ReportTimelineResponse timeline(UUID reportId) {
        return ReportWorkflowSupport.timeline(jdbc, FEED_TARGETS, reportId);
    }

    /** Appends one staff note to a feed report timeline; audited. */
    @Transactional
    public ReportTimelineResponse.Note addNote(UUID actorId, User.Role actorRole,
                                               UUID reportId, String body, String ip) {
        ReportWorkflowSupport.cleanNoteBody(body);
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        return ReportWorkflowSupport.addNote(jdbc, auditService, FEED_TARGETS,
                "FEED_REPORT_NOTE", actorId, liveRole, reportId, body, ip);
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

    /**
     * Authorizes one staff preview of the video attached to a reported post
     * and returns its storage key. The audit row <em>is</em> the preview
     * grant: it is written in the same transaction before the key leaves the
     * service, so a preview that cannot be audited yields no bytes. The row
     * proves the bytes were released to staff, not that a human watched them.
     * Hidden and already-reviewed reports stay eligible — triage often needs
     * the video exactly then — but a deleted post or a comment/other-target
     * report has nothing to preview.
     */
    @Transactional
    public String authorizeVideoPreview(UUID actorId, User.Role actorRole, UUID reportId, String ip) {
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        var keys = named.queryForList("""
                SELECT v.storage_key
                FROM reports r
                JOIN public_posts p ON r.target_type = 'POST' AND p.id = r.target_id
                """ + POST_VIDEO_JOIN + """
                WHERE r.id = :reportId AND v.id IS NOT NULL
                """, videoParams().addValue("reportId", reportId), String.class);
        if (keys.isEmpty()) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        var consumption = quotaStore.tryConsume("admin:feed:video:" + actorId, 20, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many video preview requests",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        auditService.record(actorId, liveRole, "FEED_REPORT_VIDEO_VIEW", "REPORT", reportId.toString(), null, null, ip);
        return keys.getFirst();
    }

    private void requireTargetExists(int updated, String table, UUID id, ApiErrorCode missing) {
        if (updated == 1) {
            return;
        }
        Integer exists = jdbc.queryForObject(
                "SELECT count(*) FROM " + table + " WHERE id = ?", Integer.class, id);
        if (exists == null || exists == 0) {
            throw ApiException.of(missing);
        }
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "reason is required");
        }
        String clean = reason.strip();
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

    private static Report.Status parseResolution(String raw) {
        Report.Status status = parseStatus(raw);
        if (status == null || status == Report.Status.OPEN) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "status must be REVIEWED or DISMISSED");
        }
        return status;
    }

    private static RowMapper<AdminFeedReportResponse> reportMapper() {
        return (rs, rowNum) -> new AdminFeedReportResponse(
                rs.getObject("id", UUID.class),
                Report.TargetType.valueOf(rs.getString("target_type")),
                rs.getObject("target_id", UUID.class),
                Report.Reason.valueOf(rs.getString("reason")),
                rs.getString("details"),
                rs.getString("message_snapshot"),
                Report.Status.valueOf(rs.getString("status")),
                instant(rs, "created_at"),
                rs.getObject("reporter_id", UUID.class),
                rs.getString("reporter_name"),
                rs.getObject("author_id", UUID.class),
                rs.getString("author_name"),
                rs.getString("target_body"),
                rs.getBoolean("target_deleted"),
                rs.getBoolean("target_hidden"),
                instant(rs, "target_created_at"),
                rs.getBoolean("target_has_video"),
                rs.getBoolean("short_video"),
                rs.getBoolean("target_changed"),
                rs.getObject("assignee_id", UUID.class),
                rs.getString("assignee_name"),
                rs.getLong("assignment_revision"),
                rs.getObject("resolved_by", UUID.class),
                rs.getString("resolved_by_name"),
                instant(rs, "resolved_at"),
                rs.getString("resolution_reason"),
                rs.getLong("resolution_revision"),
                instant(rs, "updated_at"),
                rs.getBoolean("overdue"),
                instant(rs, "sla_due_at"),
                rs.getObject("hidden_by", UUID.class),
                rs.getString("hidden_by_name"),
                instant(rs, "hidden_at"),
                rs.getString("hidden_reason"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
