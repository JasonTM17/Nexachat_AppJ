package com.nexachat.admin;

import com.nexachat.auth.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.ClientIpResolver;
import com.nexachat.summary.SafetyConsentLock;
import com.nexachat.user.UserAuthValidity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Per-sender investigations. No message body, preview, file URL or key material in the timeline. */
@RestController
@RequestMapping("/api/v1/admin/users/{userId}/messages")
public class AdminMessageMonitorController {
    private static final int SIZE = 25;
    private static final String PURPOSE = "FRAUD|IMPERSONATION|HARASSMENT|SECURITY";
    private static final String STATE = """
            CASE
              WHEN m.deleted_at IS NOT NULL THEN 'REMOVED'
              WHEN m.expires_at <= clock_timestamp() THEN 'EXPIRED'
              WHEN c.e2ee_enabled OR m.encryption IS NOT NULL THEN 'ENCRYPTED'
              WHEN m.type <> 'TEXT' OR m.content IS NULL OR m.peer_suppressed
                OR EXISTS (SELECT 1 FROM conversation_ai_opt_outs o
                    WHERE o.conversation_id=m.conversation_id AND o.user_id=m.sender_id)
                THEN 'PROTECTED'
              ELSE 'AVAILABLE'
            END
            """;
    private static final String SOURCE = """
            FROM messages m JOIN conversations c ON c.id=m.conversation_id
            JOIN users u ON u.id=m.sender_id
            WHERE m.sender_id=? AND u.deleted_at IS NULL AND m.type <> 'SYSTEM'
            """;

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final ClientIpResolver resolver;
    private final RateLimitService limits;
    private final AdminProperties properties;

    public AdminMessageMonitorController(JdbcTemplate jdbc, AdminAuditService audit,
            ClientIpResolver resolver, RateLimitService limits, AdminProperties properties) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.resolver = resolver;
        this.limits = limits;
        this.properties = properties;
    }

    public record Query(@NotBlank @Pattern(regexp = PURPOSE) String purpose, @Positive Long before) {}
    public record Reveal(@NotBlank @Pattern(regexp = PURPOSE) String purpose,
                         @NotBlank @Size(max = 500) String reason) {}
    public record Item(UUID id, String seq, UUID conversationId, String conversationType,
                       String type, Instant createdAt, Instant editedAt, String state) {}
    public record Page(List<Item> items, boolean hasMore) {}
    public record Body(String content, Instant expiresAt) {}

    @PostMapping
    @Transactional
    public ResponseEntity<Page> timeline(@PathVariable UUID userId, @Valid @RequestBody Query query,
                                         HttpServletRequest request) {
        UUID actor = requireLiveAdmin();
        if (!limits.tryConsume("message-list:" + actor, 30, Duration.ofMinutes(1)).allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many timeline requests");
        }
        long before = query.before() == null ? Long.MAX_VALUE : query.before();
        List<Item> rows = jdbc.query("""
                SELECT m.id, m.seq, m.conversation_id, c.type AS chat_type, m.type,
                       m.created_at, m.edited_at,
                """ + STATE + SOURCE + " AND m.seq < ? ORDER BY m.seq DESC LIMIT ?",
                (rs, i) -> new Item(rs.getObject("id", UUID.class), rs.getString("seq"),
                        rs.getObject("conversation_id", UUID.class), rs.getString("chat_type"),
                        rs.getString("type"), rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("edited_at") == null ? null : rs.getTimestamp("edited_at").toInstant(),
                        rs.getString(8)), userId, before, SIZE + 1);
        audit.record(actor, AdminGuard.role(), "MESSAGE_TIMELINE", "USER", userId.toString(),
                query.purpose(), Map.of("older", query.before() != null), resolver.loginClientIp(request));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Page(rows.subList(0, Math.min(SIZE, rows.size())), rows.size() > SIZE));
    }

    @PostMapping("/{messageId}/reveal")
    @Transactional
    public ResponseEntity<Body> reveal(@PathVariable UUID userId, @PathVariable UUID messageId,
                                        @Valid @RequestBody Reveal input, HttpServletRequest request) {
        UUID actor = requireLiveAdmin();
        String ip = resolver.loginClientIp(request);
        String reason = input.reason().strip();
        AdminText.rejectNul(reason, "reason");
        if (!limits.tryConsume("message-reveal:" + actor, Math.max(1, properties.reveal().perMinute()),
                Duration.ofMinutes(1)).allowed()) {
            deny(request, actor, userId, messageId, input.purpose(), reason, ip, "rate-limited");
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many reveals");
        }
        List<Body> rows = eligibleBody(userId, messageId);
        if (rows.isEmpty()) {
            deny(request, actor, userId, messageId, input.purpose(), reason, ip, "unavailable");
            throw ApiException.of(ApiErrorCode.FORBIDDEN, "Message unavailable");
        }
        audit.record(actor, AdminGuard.role(), "MESSAGE_REVEAL", "MESSAGE", messageId.toString(),
                reason, Map.of("userId", userId, "purpose", input.purpose()), ip);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows.getFirst());
    }

    private List<Body> eligibleBody(UUID sender, UUID message) {
        List<UUID> chats = jdbc.queryForList(
                "SELECT conversation_id FROM messages WHERE id=? AND sender_id=?", UUID.class, message, sender);
        if (chats.isEmpty() || !SafetyConsentLock.tryScan(jdbc, chats.getFirst(), sender)) {
            return List.of();
        }
        UUID chat = chats.getFirst();
        // Preserve user -> conversation -> message lock order. The separate final SELECT
        // gets a fresh snapshot, including opt-outs, recalls and time spent waiting.
        if (jdbc.queryForList("SELECT id FROM users WHERE id=? AND deleted_at IS NULL FOR SHARE",
                UUID.class, sender).isEmpty()
                || jdbc.queryForList("SELECT id FROM conversations WHERE id=? AND NOT e2ee_enabled FOR SHARE",
                        UUID.class, chat).isEmpty()
                || jdbc.queryForList("SELECT id FROM messages WHERE id=? AND conversation_id=? AND sender_id=? FOR SHARE",
                        UUID.class, message, chat, sender).isEmpty()) {
            return List.of();
        }
        return jdbc.query("SELECT m.content, m.expires_at " + SOURCE +
                        " AND m.id=? AND m.conversation_id=? AND (" + STATE + ")='AVAILABLE'",
                (rs, i) -> new Body(rs.getString(1),
                        rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant()), sender, message, chat);
    }

    private void deny(HttpServletRequest request, UUID actor, UUID userId, UUID id, String purpose,
                      String reason, String ip, String cause) {
        audit.recordAttempt(actor, AdminGuard.role(), "MESSAGE_REVEAL", "MESSAGE", id.toString(),
                reason, Map.of("userId", userId, "purpose", purpose, "denied", cause), ip);
        request.setAttribute(MessageMonitorDenialFilter.RECORDED, true);
    }

    private UUID requireLiveAdmin() {
        var principal = AdminGuard.requireAdmin();
        // The filter can cache a prior session. A concurrent revocation must win
        // before any metadata or body is returned, even when the role is unchanged.
        List<Boolean> valid = jdbc.query("""
                SELECT tokens_valid_after, access_token_version FROM users WHERE id=? AND role='ADMIN'
                  AND suspended_at IS NULL AND deleted_at IS NULL FOR SHARE
                """, (rs, i) -> UserAuthValidity.matchesAccessToken(principal.issuedAt(),
                        principal.accessTokenVersion(), rs.getTimestamp(1) == null ? null : rs.getTimestamp(1).toInstant(),
                        rs.getLong(2)), principal.userId());
        if (valid.isEmpty() || !valid.getFirst() || principal.expiresAt() == null
                || !principal.expiresAt().isAfter(Instant.now())) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
        return principal.userId();
    }
}
