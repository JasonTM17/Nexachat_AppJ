package com.nexachat.admin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.user.model.UserAuthValidity;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.jdbc.core.JdbcTemplate;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.nexachat.admin.support.ActivityText;
import com.nexachat.admin.support.AdminGuard;
/**
 * ADMIN-only, purpose-bound, audited user activity timeline.
 *
 * <p>Unifies public posts/comments, message metadata (never bodies, including
 * encrypted rows marked {@code ENCRYPTED}), friend requests, reports and
 * reference-only safety signals into one newest-first page. Reads are rate
 * limited per actor and write one {@code USER_ACTIVITY_VIEW} audit row.
 */
@Service
public class AdminUserActivityService {

    public static final int RATE_LIMIT_PER_MINUTE = 30;
    public static final int DEFAULT_SIZE = 25;
    public static final int MAX_SIZE = 50;

    private static final Set<String> PURPOSES =
            Set.of("FRAUD", "IMPERSONATION", "HARASSMENT", "SECURITY");

    public enum ActivityKind { ALL, POST, COMMENT, MESSAGE, FRIEND_REQUEST, REPORT, SAFETY_SIGNAL }

    public record ActivityItem(UUID id, String kind, Instant createdAt, String state,
                               String text, Map<String, Object> meta) {
    }

    public record ActivityPage(List<ActivityItem> items, int page, int size, long total) {
    }

    private static final String POST_BRANCH = """
            SELECT p.id AS id, 'POST' AS kind, p.created_at AS created_at,
                   CASE WHEN p.deleted_at IS NOT NULL THEN 'DELETED'
                        WHEN p.hidden_at IS NOT NULL THEN 'HIDDEN'
                        ELSE 'VISIBLE' END AS state,
                   p.body AS text,
                   jsonb_build_object('postId', p.id, 'audience', p.audience,
                                      'commentCount', p.comment_count,
                                      'hasImage', (p.image_id IS NOT NULL)) AS meta
            FROM public_posts p
            WHERE p.author_id = :userId
            """;

    private static final String COMMENT_BRANCH = """
            SELECT c.id AS id, 'COMMENT' AS kind, c.created_at AS created_at,
                   CASE WHEN c.deleted_at IS NOT NULL THEN 'DELETED'
                        WHEN c.hidden_at IS NOT NULL THEN 'HIDDEN'
                        ELSE 'VISIBLE' END AS state,
                   c.body AS text,
                   jsonb_build_object('commentId', c.id, 'postId', c.post_id) AS meta
            FROM public_comments c
            WHERE c.author_id = :userId
            """;

    /**
     * Message metadata only. The STATE CASE mirrors AdminMessageMonitorController
     * so encrypted, protected, expired and removed rows share one vocabulary;
     * text is always NULL and no ciphertext or plaintext leaves this query.
     */
    private static final String MESSAGE_BRANCH = """
            SELECT m.id AS id, 'MESSAGE' AS kind, m.created_at AS created_at,
                   CASE
                     WHEN m.deleted_at IS NOT NULL THEN 'REMOVED'
                     WHEN m.expires_at <= clock_timestamp() THEN 'EXPIRED'
                     WHEN c.e2ee_enabled OR m.encryption IS NOT NULL THEN 'ENCRYPTED'
                     WHEN m.type <> 'TEXT' OR m.content IS NULL OR m.peer_suppressed
                       OR EXISTS (SELECT 1 FROM conversation_ai_opt_outs o
                                  WHERE o.conversation_id = m.conversation_id
                                    AND o.user_id = m.sender_id)
                       THEN 'PROTECTED'
                     ELSE 'AVAILABLE'
                   END AS state,
                   CAST(NULL AS text) AS text,
                   jsonb_build_object('messageId', m.id, 'conversationId', m.conversation_id,
                                      'conversationType', c.type, 'type', m.type, 'seq', m.seq,
                                      'editedAt', CASE WHEN m.edited_at IS NULL THEN NULL
                                          ELSE to_char(m.edited_at AT TIME ZONE 'UTC',
                                                       'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') END) AS meta
            FROM messages m
            JOIN conversations c ON c.id = m.conversation_id
            WHERE m.sender_id = :userId AND m.type <> 'SYSTEM'
            """;

    private static final String FRIEND_REQUEST_BRANCH = """
            SELECT frs.id AS id, 'FRIEND_REQUEST' AS kind, frs.created_at AS created_at,
                   frs.state AS state,
                   CAST(NULL AS text) AS text,
                   jsonb_build_object('peerId', frs.id, 'peerName', frs.peer_name,
                                      'direction', frs.direction, 'status', frs.state) AS meta
            FROM (
                SELECT COALESCE(peer.id,
                                CASE WHEN fr.sender_id = :userId
                                     THEN fr.recipient_id ELSE fr.sender_id END) AS id,
                       fr.created_at,
                       CASE
                         WHEN EXISTS (
                           SELECT 1 FROM contacts mine
                           JOIN contacts theirs
                             ON theirs.owner_id = mine.contact_user_id
                            AND theirs.contact_user_id = mine.owner_id
                           WHERE mine.owner_id = :userId AND mine.contact_user_id = peer.id
                         ) THEN 'ACCEPTED'
                         WHEN fr.closed_at IS NULL THEN 'PENDING'
                         ELSE 'CLOSED'
                       END AS state,
                       CASE WHEN peer.id IS NULL OR peer.deleted_at IS NOT NULL
                            THEN 'Deleted account' ELSE peer.display_name END AS peer_name,
                       CASE WHEN fr.sender_id = :userId THEN 'SENT' ELSE 'RECEIVED' END AS direction
                FROM friend_requests fr
                LEFT JOIN users peer
                  ON peer.id = CASE WHEN fr.sender_id = :userId
                                    THEN fr.recipient_id ELSE fr.sender_id END
                WHERE fr.sender_id = :userId OR fr.recipient_id = :userId
            ) frs
            """;

    private static final String REPORT_BRANCH = """
            SELECT r.id AS id, 'REPORT' AS kind, r.created_at AS created_at,
                   r.status AS state, r.details AS text,
                   jsonb_build_object('reportId', r.id, 'targetType', r.target_type,
                                      'targetId', r.target_id, 'reason', r.reason,
                                      'direction', CASE WHEN r.reporter_id = :userId
                                                        THEN 'FILED' ELSE 'AGAINST' END) AS meta
            FROM reports r
            WHERE r.reporter_id = :userId
               OR (r.target_type = 'USER' AND r.target_id = :userId)
            """;

    private static final String MESSAGE_SIGNAL_BRANCH = """
            SELECT s.reference AS id, 'SAFETY_SIGNAL' AS kind, s.created_at AS created_at,
                   CASE WHEN s.created_at > now() - interval '7 days'
                             AND s.edited_at IS NOT DISTINCT FROM m.edited_at
                        THEN 'ACTIVE' ELSE 'STALE' END AS state,
                   CAST(NULL AS text) AS text,
                   jsonb_build_object('reference', s.reference, 'category', s.category,
                                      'sourceType', 'MESSAGE', 'sourceId', s.message_id,
                                      'conversationId', m.conversation_id) AS meta
            FROM safety_signals s
            JOIN messages m ON m.id = s.message_id
            WHERE m.sender_id = :userId
            """;

    private static final String CONTENT_SIGNAL_BRANCH = """
            SELECT s.reference AS id, 'SAFETY_SIGNAL' AS kind, s.created_at AS created_at,
                   CASE
                     WHEN s.source_type = 'POST' THEN
                       CASE WHEN p.id IS NULL THEN 'STALE'
                            WHEN p.deleted_at IS NOT NULL THEN 'DELETED'
                            WHEN p.hidden_at IS NOT NULL THEN 'HIDDEN'
                            ELSE 'ACTIVE' END
                     ELSE
                       CASE WHEN c.id IS NULL THEN 'STALE'
                            WHEN c.deleted_at IS NOT NULL THEN 'DELETED'
                            WHEN c.hidden_at IS NOT NULL THEN 'HIDDEN'
                            WHEN cp.id IS NULL THEN 'STALE'
                            WHEN cp.deleted_at IS NOT NULL THEN 'DELETED'
                            WHEN cp.hidden_at IS NOT NULL THEN 'HIDDEN'
                            ELSE 'ACTIVE' END
                   END AS state,
                   CASE WHEN s.source_type = 'POST' THEN p.body ELSE c.body END AS text,
                   jsonb_build_object('reference', s.reference, 'category', s.category,
                                      'sourceType', s.source_type, 'sourceId', s.source_id,
                                      'snippet', CAST(NULL AS text)) AS meta
            FROM content_safety_signals s
            LEFT JOIN public_posts p ON s.source_type = 'POST' AND p.id = s.source_id
            LEFT JOIN public_comments c ON s.source_type = 'COMMENT' AND c.id = s.source_id
            LEFT JOIN public_posts cp ON s.source_type = 'COMMENT' AND cp.id = c.post_id
            WHERE s.user_id = :userId
            """;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final ObjectMapper objectMapper;
    private final AdminAuditService audit;
    private final ClientIpResolver resolver;
    private final QuotaStore limits;

    public AdminUserActivityService(JdbcTemplate jdbc, ObjectMapper objectMapper,
                                    AdminAuditService audit, ClientIpResolver resolver,
                                    QuotaStore limits) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.objectMapper = objectMapper;
        this.audit = audit;
        this.resolver = resolver;
        this.limits = limits;
    }

    @Transactional
    public ActivityPage read(UUID userId, String rawPurpose, String rawKind, int page, int size,
                             HttpServletRequest request) {
        UUID actor = requireLiveAdmin();
        String purpose = validatePurpose(rawPurpose);
        ActivityKind kind = parseKind(rawKind);
        int safePage = Math.max(0, page);
        int safeSize = Math.min(MAX_SIZE, Math.max(1, size));

        RateLimitService.Consumption consumption = limits.tryConsume("user-activity:" + actor,
                RATE_LIMIT_PER_MINUTE, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many activity requests");
        }
        Integer exists = jdbc.queryForObject(
                "SELECT CASE WHEN EXISTS (SELECT 1 FROM users WHERE id = ?) THEN 1 ELSE 0 END",
                Integer.class, userId);
        if (exists == null || exists != 1) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }

        List<String> branches = branches(kind);
        String union = String.join("\nUNION ALL\n", branches);
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("userId", userId)
                .addValue("limit", safeSize)
                .addValue("offset", (long) safePage * safeSize);
        Long total = named.queryForObject(
                "SELECT count(*) FROM (" + union + ") activity", params, Long.class);
        List<ActivityItem> items = named.query(
                "SELECT id, kind, created_at, state, text, meta FROM (" + union
                        + ") activity ORDER BY created_at DESC, kind ASC, id ASC LIMIT :limit OFFSET :offset",
                params, this::mapRow);

        audit.record(actor, AdminGuard.role(), "USER_ACTIVITY_VIEW", "USER", userId.toString(),
                purpose, Map.of("page", safePage, "kind", kind.name()),
                resolver.loginClientIp(request));
        return new ActivityPage(items, safePage, safeSize, total == null ? 0 : total);
    }

    private static String validatePurpose(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "purpose is required");
        }
        if (!PURPOSES.contains(raw)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid purpose");
        }
        return raw;
    }

    private static ActivityKind parseKind(String raw) {
        if (raw == null) {
            return ActivityKind.ALL;
        }
        try {
            return ActivityKind.valueOf(raw);
        } catch (IllegalArgumentException failure) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid kind");
        }
    }

    private static List<String> branches(ActivityKind kind) {
        List<String> branches = new ArrayList<>();
        if (kind == ActivityKind.ALL || kind == ActivityKind.POST) {
            branches.add(POST_BRANCH);
        }
        if (kind == ActivityKind.ALL || kind == ActivityKind.COMMENT) {
            branches.add(COMMENT_BRANCH);
        }
        if (kind == ActivityKind.ALL || kind == ActivityKind.MESSAGE) {
            branches.add(MESSAGE_BRANCH);
        }
        if (kind == ActivityKind.ALL || kind == ActivityKind.FRIEND_REQUEST) {
            branches.add(FRIEND_REQUEST_BRANCH);
        }
        if (kind == ActivityKind.ALL || kind == ActivityKind.REPORT) {
            branches.add(REPORT_BRANCH);
        }
        if (kind == ActivityKind.ALL || kind == ActivityKind.SAFETY_SIGNAL) {
            branches.add(MESSAGE_SIGNAL_BRANCH);
            branches.add(CONTENT_SIGNAL_BRANCH);
        }
        return branches;
    }

    private ActivityItem mapRow(ResultSet rs, int rowNum) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        String kind = rs.getString("kind");
        OffsetDateTime createdAt = rs.getObject("created_at", OffsetDateTime.class);
        String state = rs.getString("state");
        String rawText = rs.getString("text");
        Map<String, Object> meta = parseMeta(rs.getString("meta"));
        String text = null;
        if ("POST".equals(kind) || "COMMENT".equals(kind) || "REPORT".equals(kind)) {
            text = ActivityText.snippet(rawText);
        } else if ("MESSAGE".equals(kind)) {
            Object edited = meta.get("editedAt");
            if (edited instanceof String value && !value.isBlank()) {
                meta.put("editedAt", Instant.parse(value));
            } else {
                meta.put("editedAt", null);
            }
        } else if ("SAFETY_SIGNAL".equals(kind) && !"MESSAGE".equals(meta.get("sourceType"))) {
            text = ActivityText.snippet(rawText);
            meta.put("snippet", text);
        }
        return new ActivityItem(id, kind, createdAt == null ? null : createdAt.toInstant(),
                state, text, meta);
    }

    private Map<String, Object> parseMeta(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json,
                    new TypeReference<LinkedHashMap<String, Object>>() { });
        } catch (JsonProcessingException failure) {
            return new LinkedHashMap<>();
        }
    }

    private UUID requireLiveAdmin() {
        var principal = AdminGuard.requireAdmin();
        // Re-check the live role and token validity on every read; the JWT
        // filter's cached answer must not outlive a revocation race.
        List<Boolean> valid = jdbc.query("""
                SELECT tokens_valid_after, access_token_version FROM users
                WHERE id = ? AND role = 'ADMIN'
                  AND suspended_at IS NULL AND deleted_at IS NULL FOR SHARE
                """, (rs, i) -> UserAuthValidity.matchesAccessToken(principal.issuedAt(),
                        principal.accessTokenVersion(),
                        rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant(),
                        rs.getLong(2)), principal.userId());
        if (valid.isEmpty() || !valid.getFirst() || principal.expiresAt() == null
                || !principal.expiresAt().isAfter(Instant.now())) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
        return principal.userId();
    }
}
