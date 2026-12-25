package com.nexachat.admin.controller;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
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
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.config.MessageMonitorDenialFilter;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.support.AdminMessageDisclosure;
import com.nexachat.admin.support.AdminText;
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
    private final QuotaStore quotaStore;
    private final AdminStepUpService stepUpService;
    private final AdminProperties properties;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;

    public AdminMessageMonitorController(JdbcTemplate jdbc, AdminAuditService audit,
            ClientIpResolver resolver, QuotaStore quotaStore, AdminStepUpService stepUpService,
            AdminProperties properties) {
        this(jdbc, audit, resolver, quotaStore, stepUpService, properties, null);
    }

    @Autowired
    public AdminMessageMonitorController(JdbcTemplate jdbc, AdminAuditService audit,
            ClientIpResolver resolver, QuotaStore quotaStore, AdminStepUpService stepUpService,
            AdminProperties properties,
            ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.resolver = resolver;
        this.quotaStore = quotaStore;
        this.stepUpService = stepUpService;
        this.properties = properties;
        this.transactionManagerProvider = transactionManagerProvider;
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
        JwtPrincipal principal = requireLiveAdmin();
        UUID actor = principal.userId();
        if (!quotaStore.tryConsume("admin:message-list:" + actor, 30, Duration.ofMinutes(1)).allowed()) {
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
    public ResponseEntity<Body> reveal(@PathVariable UUID userId, @PathVariable UUID messageId,
                                        @Valid @RequestBody Reveal input, HttpServletRequest request) {
        JwtPrincipal principal = AdminGuard.requireAdmin();
        // Request-syntax and live-authority pre-checks run before the step-up
        // token is redeemed, so an invalid reason or a stale/demoted admin does
        // not burn a fresh password + TOTP/passkey ceremony. Content-eligibility
        // refusals (rate limit, unavailable/removed/E2EE/opted-out message) run
        // inside the transaction after redemption and deliberately leave the
        // single-use token consumed so a refused probe cannot be replayed
        // against another target.
        String reason = input.reason().strip();
        AdminText.rejectNul(reason, "reason");
        if (!AdminMessageDisclosure.isLiveAdmin(jdbc, principal)) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
        // Step-up token consumption must commit on its own: if it ran inside
        // the per-request transaction, any later refusal (unavailable message,
        // rate limit) would roll it back and leave the token replayable.
        stepUpService.require(request, principal, AdminStepUpService.PURPOSE_CONTENT_REVEAL);
        UUID actor = principal.userId();
        String ip = resolver.loginClientIp(request);
        PlatformTransactionManager txManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        if (txManager == null) {
            return revealInTransaction(principal, actor, userId, messageId, input, request, ip, reason);
        }
        return new TransactionTemplate(txManager).execute(status ->
                revealInTransaction(principal, actor, userId, messageId, input, request, ip, reason));
    }

    private ResponseEntity<Body> revealInTransaction(JwtPrincipal principal, UUID actor,
            UUID userId, UUID messageId, Reveal input, HttpServletRequest request, String ip,
            String reason) {
        if (!AdminMessageDisclosure.isLiveAdmin(jdbc, principal)) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
        // Same durable per-actor bucket as AlertService.reveal: both plaintext
        // disclosure surfaces share one configurable per-minute reveal budget.
        RateLimitService.Consumption revealBudget = quotaStore.tryConsume(
                "admin:content-reveal:" + actor, Math.max(1, properties.reveal().perMinute()),
                Duration.ofMinutes(1));
        if (!revealBudget.allowed()) {
            deny(request, actor, userId, messageId, input.purpose(), reason, ip, "rate-limited");
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many reveals",
                    Map.of("retryAfterSeconds", revealBudget.retryAfterSeconds()));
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
        return AdminMessageDisclosure.eligibleBody(jdbc, sender, message).stream()
                .map(body -> new Body(body.content(), body.expiresAt()))
                .toList();
    }

    private void deny(HttpServletRequest request, UUID actor, UUID userId, UUID id, String purpose,
                      String reason, String ip, String cause) {
        audit.recordAttempt(actor, AdminGuard.role(), "MESSAGE_REVEAL", "MESSAGE", id.toString(),
                reason, Map.of("userId", userId, "purpose", purpose, "denied", cause), ip);
        request.setAttribute(MessageMonitorDenialFilter.RECORDED, true);
    }

    private JwtPrincipal requireLiveAdmin() {
        var principal = AdminGuard.requireAdmin();
        // The filter can cache a prior session. A concurrent revocation must win
        // before any metadata or body is returned, even when the role is unchanged.
        if (!AdminMessageDisclosure.isLiveAdmin(jdbc, principal)) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Active administrator required");
        }
        return principal;
    }
}
