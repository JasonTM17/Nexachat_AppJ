package com.nexachat.admin.service;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.event.ContentSafetyEvent;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.support.AdminText;
import com.nexachat.admin.support.AlertScanQueue;
import com.nexachat.admin.support.ContentSafetyScanQueue;
/**
 * Staff-triggered content-safety rescan for one public post/comment or one
 * private text message. The endpoint only validates the target and queues the
 * existing bounded scan pipeline ({@link ContentSafetyScanQueue} for public
 * content, {@link AlertScanQueue} for messages) — scanner rules and privacy
 * gates stay in {@link ContentSafetyScanService}/{@link AlertScanService}.
 * Every accepted request is audited in the same transaction.
 *
 * <p>The operator role is re-checked against the live database row under lock
 * inside the call, and accepted rescans consume a durable per-actor quota so
 * a stale token or a request loop cannot flood the bounded scan queues.
 */
@Service
public class ContentSafetyRescanService {

    static final int RESCAN_LIMIT_PER_MINUTE = 30;

    public enum TargetType {
        POST,
        COMMENT,
        MESSAGE,
        NOTE
    }

    public record RescanResponse(String status, String targetType, UUID targetId) {
    }

    private record PostTarget(UUID authorId, String body, boolean deleted, boolean hidden) {
    }

    private record CommentTarget(UUID authorId, String body, boolean deleted, boolean hidden,
                                 boolean postDeleted, boolean postHidden) {
    }

    private record MessageTarget(UUID conversationId, UUID senderId, long seq, String content,
                                 Instant createdAt, boolean eligible) {
    }

    private final JdbcTemplate jdbc;
    private final ContentSafetyScanQueue contentQueue;
    private final AlertScanQueue alertQueue;
    private final AdminAuditService auditService;
    private final AdminProperties properties;
    private final AdminAuthorityService authority;
    private final QuotaStore quotaStore;

    public ContentSafetyRescanService(JdbcTemplate jdbc, ContentSafetyScanQueue contentQueue,
                                      AlertScanQueue alertQueue, AdminAuditService auditService,
                                      AdminProperties properties, AdminAuthorityService authority,
                                      QuotaStore quotaStore) {
        this.jdbc = jdbc;
        this.contentQueue = contentQueue;
        this.alertQueue = alertQueue;
        this.auditService = auditService;
        this.properties = properties;
        this.authority = authority;
        this.quotaStore = quotaStore;
    }

    @Transactional
    public RescanResponse rescan(String rawTargetType, UUID targetId, String reason,
                                 UUID actorId, User.Role actorRole, String ip) {
        AdminText.rejectNul(reason, "reason");
        String cleanReason = cleanReason(reason);
        if (targetId == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "targetId is required");
        }
        TargetType type = parseTargetType(rawTargetType);
        User.Role liveRole = authority.lockActiveStaff(actorId,
                User.Role.ADMIN, User.Role.MODERATOR);
        RateLimitService.Consumption budget = quotaStore.tryConsume(
                "admin:content-rescan:" + actorId, RESCAN_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
        if (!budget.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many rescan requests",
                    Map.of("retryAfterSeconds", budget.retryAfterSeconds()));
        }
        return switch (type) {
            case POST -> rescanPost(targetId, cleanReason, actorId, liveRole, ip);
            case COMMENT -> rescanComment(targetId, cleanReason, actorId, liveRole, ip);
            case MESSAGE -> rescanMessage(targetId, cleanReason, actorId, liveRole, ip);
            case NOTE -> throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Unsupported target type");
        };
    }

    private RescanResponse rescanPost(UUID targetId, String reason, UUID actorId,
                                      User.Role actorRole, String ip) {
        List<PostTarget> rows = jdbc.query("""
                SELECT author_id, body, deleted_at IS NOT NULL AS deleted,
                       hidden_at IS NOT NULL AS hidden
                FROM public_posts WHERE id = ?
                """, (rs, row) -> new PostTarget(
                rs.getObject("author_id", UUID.class),
                rs.getString("body"),
                rs.getBoolean("deleted"),
                rs.getBoolean("hidden")), targetId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.POST_NOT_FOUND);
        }
        PostTarget post = rows.getFirst();
        if (post.deleted() || post.hidden()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Post is not eligible for scanning");
        }
        if (post.body() == null || post.body().isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Post has no text to scan");
        }
        requireScanningEnabled();
        ContentSafetyEvent task = new ContentSafetyEvent(ContentSafetyEvent.SourceType.POST,
                targetId, post.authorId(), post.body());
        if (!contentQueue.enqueue(task)) {
            throw queueUnavailable();
        }
        auditService.record(actorId, actorRole, "CONTENT_SAFETY_RESCAN", "POST",
                targetId.toString(), reason, Map.of("targetType", "POST"), ip);
        return new RescanResponse("ACCEPTED", TargetType.POST.name(), targetId);
    }

    private RescanResponse rescanComment(UUID targetId, String reason, UUID actorId,
                                         User.Role actorRole, String ip) {
        List<CommentTarget> rows = jdbc.query("""
                SELECT c.author_id, c.body, c.deleted_at IS NOT NULL AS deleted,
                       c.hidden_at IS NOT NULL AS hidden,
                       p.deleted_at IS NOT NULL AS post_deleted,
                       p.hidden_at IS NOT NULL AS post_hidden
                FROM public_comments c
                JOIN public_posts p ON p.id = c.post_id
                WHERE c.id = ?
                """, (rs, row) -> new CommentTarget(
                rs.getObject("author_id", UUID.class),
                rs.getString("body"),
                rs.getBoolean("deleted"),
                rs.getBoolean("hidden"),
                rs.getBoolean("post_deleted"),
                rs.getBoolean("post_hidden")), targetId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.COMMENT_NOT_FOUND);
        }
        CommentTarget comment = rows.getFirst();
        if (comment.deleted() || comment.hidden() || comment.postDeleted() || comment.postHidden()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Comment is not eligible for scanning");
        }
        if (comment.body() == null || comment.body().isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Comment has no text to scan");
        }
        requireScanningEnabled();
        ContentSafetyEvent task = new ContentSafetyEvent(ContentSafetyEvent.SourceType.COMMENT,
                targetId, comment.authorId(), comment.body());
        if (!contentQueue.enqueue(task)) {
            throw queueUnavailable();
        }
        auditService.record(actorId, actorRole, "CONTENT_SAFETY_RESCAN", "COMMENT",
                targetId.toString(), reason, Map.of("targetType", "COMMENT"), ip);
        return new RescanResponse("ACCEPTED", TargetType.COMMENT.name(), targetId);
    }

    private RescanResponse rescanMessage(UUID targetId, String reason, UUID actorId,
                                         User.Role actorRole, String ip) {
        List<MessageTarget> rows = jdbc.query("""
                SELECT m.conversation_id, m.sender_id, m.seq, m.content, m.created_at,
                       (m.deleted_at IS NULL
                        AND (m.expires_at IS NULL OR m.expires_at > now())
                        AND m.encryption IS NULL
                        AND NOT m.peer_suppressed
                        AND m.type = 'TEXT'
                        AND m.content IS NOT NULL AND btrim(m.content) <> ''
                        AND NOT c.e2ee_enabled
                        AND NOT EXISTS (
                            SELECT 1 FROM conversation_ai_opt_outs o
                            WHERE o.conversation_id = m.conversation_id
                              AND o.user_id = m.sender_id)) AS eligible
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                WHERE m.id = ?
                """, (rs, row) -> new MessageTarget(
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("sender_id", UUID.class),
                rs.getLong("seq"),
                rs.getString("content"),
                instant(rs, "created_at"),
                rs.getBoolean("eligible")), targetId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.MESSAGE_NOT_FOUND);
        }
        MessageTarget message = rows.getFirst();
        if (!message.eligible()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Message is not eligible for scanning");
        }
        requireScanningEnabled();
        AlertScanQueue.ScanTask task = new AlertScanQueue.ScanTask(targetId,
                message.conversationId(), message.senderId(), message.seq(),
                message.content(), message.createdAt(), true);
        if (!alertQueue.enqueue(task)) {
            throw queueUnavailable();
        }
        auditService.record(actorId, actorRole, "CONTENT_SAFETY_RESCAN", "MESSAGE",
                targetId.toString(), reason, Map.of("targetType", "MESSAGE"), ip);
        return new RescanResponse("ACCEPTED", TargetType.MESSAGE.name(), targetId);
    }

    private static TargetType parseTargetType(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "targetType is required");
        }
        String clean = raw.trim().toUpperCase(Locale.ROOT);
        TargetType type;
        try {
            type = TargetType.valueOf(clean);
        } catch (IllegalArgumentException failure) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unknown target type");
        }
        if (type == TargetType.NOTE) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Unsupported target type");
        }
        return type;
    }

    private static String cleanReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        String clean = reason.trim();
        if (clean.length() > 500) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason must be at most 500 characters");
        }
        return clean;
    }

    private void requireScanningEnabled() {
        if (properties == null || properties.alerts() == null || !properties.alerts().enabled()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Content safety scanning is disabled");
        }
    }

    private static ApiException queueUnavailable() {
        return ApiException.of(ApiErrorCode.RATE_LIMITED,
                "Scan queue is busy — try again later");
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
