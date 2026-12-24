package com.nexachat.admin.controller;

import com.nexachat.auth.support.LoginEventStore;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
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
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.support.AdminGuard;
/** Purpose-bound reads. Keep the target address out of URLs and the staff-readable audit trail. */
@RestController
@RequestMapping("/api/v1/admin/users/{userId}/login-history")
public class AdminLoginAuditController {
    private static final int SIZE = 10;

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final ClientIpResolver resolver;
    private final QuotaStore limits;
    private final AdminProperties properties;

    public AdminLoginAuditController(JdbcTemplate jdbc, AdminAuditService audit, ClientIpResolver resolver,
                                     QuotaStore limits, AdminProperties properties) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.resolver = resolver;
        this.limits = limits;
        this.properties = properties;
    }

    public record Query(@NotBlank @Pattern(regexp = "FRAUD|IMPERSONATION|HARASSMENT|SECURITY") String purpose,
                        @Min(1) @Max(LoginEventStore.RETENTION_DAYS) int days,
                        @Min(0) @Max(10000) int page) { }

    public record Login(UUID id, Instant occurredAt, String method, boolean registration, String ip) { }

    public record Match(UUID userId, String displayName, boolean suspended, boolean registeredHere,
                        long occurrences, Instant firstSeen, Instant lastSeen) { }

    public record Results<T>(List<T> items, boolean hasMore) { }

    @PostMapping
    @Transactional
    public ResponseEntity<Results<Login>> history(@PathVariable UUID userId, @Valid @RequestBody Query query,
                                                   HttpServletRequest request) {
        authorize(userId, query, null, request);
        List<Login> rows = jdbc.query("""
                SELECT e.id, e.occurred_at, e.method, e.registration, host(e.ip) AS ip
                FROM account_login_events e JOIN users u ON u.id = e.user_id
                WHERE u.id = ? AND u.deleted_at IS NULL AND e.occurred_at >= now() - ? * interval '24 hours'
                ORDER BY e.occurred_at DESC, e.id DESC LIMIT ? OFFSET ?
                """, (rs, i) -> new Login(rs.getObject("id", UUID.class), rs.getTimestamp("occurred_at").toInstant(),
                rs.getString("method"), rs.getBoolean("registration"), rs.getString("ip")),
                userId, query.days(), SIZE + 1, SIZE * query.page());
        return page(rows);
    }

    @PostMapping("/{eventId}/shared-ip")
    @Transactional
    public ResponseEntity<Results<Match>> sharedIp(@PathVariable UUID userId, @PathVariable UUID eventId,
                                                   @Valid @RequestBody Query query, HttpServletRequest request) {
        authorize(userId, query, eventId, request);
        // Resolve the address from an actual event in this user's window. Never accept a caller-supplied IP.
        List<Match> rows = jdbc.query("""
                SELECT u.id, u.display_name, u.suspended_at IS NOT NULL AS suspended,
                       bool_or(e.registration) AS registered_here, count(*) AS occurrences,
                       min(e.occurred_at) AS first_seen, max(e.occurred_at) AS last_seen
                FROM account_login_events anchor
                JOIN users owner ON owner.id = anchor.user_id AND owner.deleted_at IS NULL
                JOIN account_login_events e ON e.ip = anchor.ip AND e.user_id <> anchor.user_id
                JOIN users u ON u.id = e.user_id AND u.deleted_at IS NULL
                WHERE anchor.user_id = ? AND anchor.id = ? AND anchor.ip IS NOT NULL
                  AND anchor.occurred_at >= now() - ? * interval '24 hours'
                  AND e.occurred_at >= now() - ? * interval '24 hours'
                GROUP BY u.id
                ORDER BY last_seen DESC, u.id LIMIT ? OFFSET ?
                """, (rs, i) -> new Match(rs.getObject("id", UUID.class), rs.getString("display_name"),
                rs.getBoolean("suspended"), rs.getBoolean("registered_here"), rs.getLong("occurrences"),
                rs.getTimestamp("first_seen").toInstant(), rs.getTimestamp("last_seen").toInstant()),
                userId, eventId, query.days(), query.days(), SIZE + 1, SIZE * query.page());
        return page(rows);
    }

    private void authorize(UUID userId, Query query, UUID eventId, HttpServletRequest request) {
        UUID actor = AdminGuard.requireAdmin().userId();
        // JWT validity may be cached. Check the live role and serialize with demotion/suspension.
        if (jdbc.queryForList("""
                SELECT id FROM users WHERE id = ? AND role = 'ADMIN'
                    AND suspended_at IS NULL AND deleted_at IS NULL FOR SHARE
                """, UUID.class, actor).isEmpty()) {
            throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
        }
        long capacity = Math.max(1, properties.reveal().perMinute());
        RateLimitService.Consumption consumption = limits.tryConsume(
                "login-audit:" + actor, capacity, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many login history requests",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        Map<String, Object> detail = eventId == null
                ? Map.of("days", query.days(), "page", query.page())
                : Map.of("days", query.days(), "page", query.page(), "eventId", eventId);
        audit.record(actor, AdminGuard.role(), eventId == null ? "LOGIN_HISTORY_VIEW" : "LOGIN_IP_COMPARE",
                "USER", userId.toString(), query.purpose(), detail, resolver.rateLimitClientIp(request));
    }

    private static <T> ResponseEntity<Results<T>> page(List<T> rows) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Results<>(rows.subList(0, Math.min(SIZE, rows.size())), rows.size() > SIZE));
    }
}
