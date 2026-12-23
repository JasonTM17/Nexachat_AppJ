package com.nexachat.feed.admin;

import com.nexachat.admin.AdminAuditService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.auth.RateLimitService;
import com.nexachat.feed.FeedImageService;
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
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Staff moderation of the public feed: the report queue over posts and
 * comments, hide/unhide, and report resolution.
 *
 * <p>Every mutation writes one {@code admin_audit_log} row in the same
 * transaction through {@link AdminAuditService}, so a hide that cannot be
 * audited does not commit. Hiding is idempotent: hiding an already-hidden row
 * succeeds without a second audit row, and unhiding a visible row is a no-op.
 */
@Service
public class AdminFeedService {

    private static final Logger log = LoggerFactory.getLogger(AdminFeedService.class);

    static final int MAX_PAGE_SIZE = 100;
    static final int DEFAULT_PAGE_SIZE = 25;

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
                   r.assignee_id, assignee.display_name AS assignee_name, r.assignment_revision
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
            """ + POST_VIDEO_JOIN + """
            WHERE r.target_type IN ('POST', 'COMMENT', 'NOTE')
            """;

    public enum ContentFilter { ALL, POST, COMMENT, NOTE, SHORT_VIDEO }

    public record Assignee(UUID userId, String displayName, User.Role role) {}

    private record LockedReport(UUID targetId, Report.TargetType type, Report.Status status,
                                Integer noteRevision, UUID assignee, long assignmentRevision) {}

    private record NoteState(int revision, boolean hidden) {}

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final AdminAuditService auditService;
    private final RateLimitService rateLimitService;

    public AdminFeedService(JdbcTemplate jdbc, AdminAuditService auditService,
                            RateLimitService rateLimitService) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.auditService = auditService;
        this.rateLimitService = rateLimitService;
    }

    private static MapSqlParameterSource videoParams() {
        return new MapSqlParameterSource()
                .addValue("videoMime", FeedImageService.VIDEO_MIME)
                .addValue("maxVideoBytes", FeedImageService.MAX_VIDEO_BYTES);
    }

    /** Omitting content keeps the queue shape used by earlier Admin bundles. */
    @Transactional(readOnly = true)
    public AdminAuditService.Page<AdminFeedReportResponse> reports(String status, ContentFilter content,
            UUID assigneeId, boolean unassigned, int page, int size) {
        int pageNumber = Math.max(page, 0);
        int pageSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);
        Report.Status filter = parseStatus(status);
        MapSqlParameterSource params = videoParams()
                .addValue("limit", pageSize)
                .addValue("offset", (long) pageNumber * pageSize);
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
        String selection = REPORT_FROM + where;
        Long total = named.queryForObject(
                "SELECT count(*) " + selection, params, Long.class);
        List<AdminFeedReportResponse> items = named.query(
                REPORT_COLUMNS + selection + " ORDER BY r.created_at DESC, r.id DESC LIMIT :limit OFFSET :offset",
                params, reportMapper());
        long totalCount = total == null ? 0 : total;
        return new AdminAuditService.Page<>(items, pageNumber, pageSize, totalCount,
                ((long) pageNumber + 1) * pageSize < totalCount);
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
        // to avoid AB-BA deadlocks with account deletion.
        boolean validAssignee = assigneeId == null || !jdbc.queryForList("""
                SELECT id FROM users WHERE id = ? AND role IN ('ADMIN', 'MODERATOR')
                AND deleted_at IS NULL AND suspended_at IS NULL FOR SHARE
                """, UUID.class, assigneeId).isEmpty();
        LockedReport report = lockSocialReport(reportId);
        UUID previous = report.assignee();
        if (report.status() != Report.Status.OPEN || report.assignmentRevision() != expectedRevision) {
            throw ApiException.of(ApiErrorCode.REPORT_ASSIGNMENT_CONFLICT, "The report changed. Reload and try again");
        }
        if (role == User.Role.MODERATOR && !(actorId.equals(assigneeId)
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
        jdbc.update("UPDATE reports SET assignee_id = ?, assignment_revision = assignment_revision + 1 WHERE id = ?",
                assigneeId, reportId);
        auditService.record(actorId, role, "FEED_REPORT_ASSIGN", "REPORT", reportId.toString(), null,
                Map.of("fromAssigneeId", previous == null ? "" : previous.toString(),
                        "toAssigneeId", assigneeId == null ? "" : assigneeId.toString(),
                        "assignmentRevision", expectedRevision + 1), ip);
    }

    @Transactional
    public void setNoteHidden(UUID actorId, User.Role role, UUID reportId, boolean hidden,
                              String reason, String ip) {
        String cleanReason = requireReason(reason);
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
                UPDATE account_notes SET hidden_at = CASE WHEN ? THEN clock_timestamp() ELSE NULL END
                WHERE id = ?
                """, hidden, report.targetId());
        if (hidden) {
            jdbc.update("""
                    DELETE FROM activity_notifications
                    WHERE kind = 'NOTE_REPLY' AND NOT superseded AND secondary_id = ?
                    """, report.targetId());
        }
        auditService.record(actorId, role, hidden ? "NOTE_REPORT_HIDE" : "NOTE_REPORT_UNHIDE",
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

    /** Hides a post; idempotent, audited. */
    @Transactional
    public void hidePost(UUID actorId, User.Role actorRole, UUID postId, String reason, String ip) {
        String cleanReason = requireReason(reason);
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
            auditService.record(actorId, actorRole, "FEED_POST_HIDE", "POST", postId.toString(),
                    cleanReason, Map.of("reason", cleanReason), ip);
            log.info("Feed post {} hidden by {}", postId, actorId);
        }
    }

    /** Unhides a post; idempotent, audited. */
    @Transactional
    public void unhidePost(UUID actorId, User.Role actorRole, UUID postId, String reason, String ip) {
        String cleanReason = optionalReason(reason);
        int updated = jdbc.update("""
                        UPDATE public_posts
                        SET hidden_at = NULL, hidden_by = NULL, hidden_reason = NULL
                        WHERE id = ? AND hidden_at IS NOT NULL
                        """, postId);
        requireTargetExists(updated, "public_posts", postId, ApiErrorCode.POST_NOT_FOUND);
        if (updated == 1) {
            auditService.record(actorId, actorRole, "FEED_POST_UNHIDE", "POST", postId.toString(),
                    cleanReason, null, ip);
            log.info("Feed post {} unhidden by {}", postId, actorId);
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
        auditService.record(actorId, actorRole, "FEED_COMMENT_HIDE", "COMMENT",
                commentId.toString(), cleanReason, Map.of("reason", cleanReason), ip);
        log.info("Feed comment {} hidden by {}", commentId, actorId);
    }

    /**
     * Unhides a comment; idempotent, audited, and moves the post's comment
     * count. Like hide, it skips comments the author already deleted.
     */
    @Transactional
    public void unhideComment(UUID actorId, User.Role actorRole, UUID commentId, String reason,
                              String ip) {
        String cleanReason = optionalReason(reason);
        List<UUID> changed = jdbc.queryForList("""
                        UPDATE public_comments
                        SET hidden_at = NULL, hidden_by = NULL, hidden_reason = NULL
                        WHERE id = ? AND hidden_at IS NOT NULL AND deleted_at IS NULL
                        RETURNING post_id
                        """, UUID.class, commentId);
        if (changed.isEmpty()) {
            requireTargetExists(0, "public_comments", commentId, ApiErrorCode.COMMENT_NOT_FOUND);
            return;
        }
        jdbc.update("UPDATE public_posts SET comment_count = comment_count + 1 WHERE id = ?",
                changed.get(0));
        auditService.record(actorId, actorRole, "FEED_COMMENT_UNHIDE", "COMMENT",
                commentId.toString(), cleanReason, null, ip);
        log.info("Feed comment {} unhidden by {}", commentId, actorId);
    }

    /** Resolves a feed report to {@code REVIEWED} or {@code DISMISSED}; audited. */
    @Transactional
    public void resolveReport(UUID actorId, User.Role actorRole, UUID reportId, String status,
                              String reason, String ip) {
        Report.Status target = parseResolution(status);
        LockedReport report = lockSocialReport(reportId);
        String cleanReason = report.type() == Report.TargetType.NOTE ? requireReason(reason) : optionalReason(reason);
        jdbc.update("UPDATE reports SET status = ? WHERE id = ?", target.name(), reportId);
        auditService.record(actorId, actorRole, "FEED_REPORT_RESOLVE", "REPORT",
                reportId.toString(), cleanReason,
                Map.of("status", target.name(), "previousStatus", report.status().name()), ip);
        log.info("Feed report {} resolved as {} by {}", reportId, target, actorId);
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
        var consumption = rateLimitService.tryConsume("admin:feed:video:" + actorId, 20, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many video preview requests",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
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
        auditService.record(actorId, actorRole, "FEED_REPORT_VIDEO_VIEW", "REPORT", reportId.toString(), null, null, ip);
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
        if (reason.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "reason must not contain NUL bytes");
        }
        return reason;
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
                rs.getLong("assignment_revision"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
