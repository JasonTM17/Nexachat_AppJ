package com.nexachat.admin.config;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.config.RequestPaths;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.support.AdminGuard;
/** Captures authenticated rejections in Spring Security and MVC before a monitor action can be audited. */
public final class MessageMonitorDenialFilter extends OncePerRequestFilter {
    public static final String RECORDED = MessageMonitorDenialFilter.class.getName() + ".recorded";
    private static final String ID = "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})";
    private static final Pattern PATH = Pattern.compile("/api/v1/admin/users/" + ID
            + "/messages(?:/" + ID + "/reveal)?");

    private final AdminAuditService audit;
    private final QuotaStore quotaStore;
    private final RateLimitService fallbackLimits;
    private final ClientIpResolver resolver;

    public MessageMonitorDenialFilter(AdminAuditService audit, QuotaStore limits, ClientIpResolver resolver) {
        this.audit = audit;
        this.quotaStore = limits;
        this.fallbackLimits = null;
        this.resolver = resolver;
    }

    /** Slice-test constructor when the durable store is not part of the web slice. */
    public MessageMonitorDenialFilter(AdminAuditService audit, RateLimitService limits, ClientIpResolver resolver) {
        this.audit = audit;
        this.quotaStore = null;
        this.fallbackLimits = limits;
        this.resolver = resolver;
    }

    private boolean allow(String bucketKey, long capacity, Duration period) {
        if (quotaStore != null) {
            return quotaStore.tryConsume(bucketKey, capacity, period).allowed();
        }
        return fallbackLimits != null
                && fallbackLimits.tryConsume(bucketKey, capacity, period).allowed();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        chain.doFilter(request, response);
        int status = response.getStatus();
        if (!"POST".equals(request.getMethod()) || request.getAttribute(RECORDED) != null
                || (status != 400 && status != 403 && status != 429)) {
            return;
        }
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getPrincipal() instanceof JwtPrincipal actor)) {
            return;
        }
        var path = PATH.matcher(RequestPaths.normalizedPath(request));
        if (!path.matches() || !allow("monitor-denials:" + actor.userId(),
                30, Duration.ofMinutes(1))) {
            return;
        }
        UUID sender = UUID.fromString(path.group(1));
        boolean reveal = path.group(2) != null;
        // Never parse or retain a rejected request body. UUIDs identify requested targets only.
        String cause = switch (status) {
            case 400 -> "invalid-request";
            case 429 -> "rate-limited";
            default -> "access-denied";
        };
        audit.recordAttempt(actor.userId(), AdminGuard.role(),
                reveal ? "MESSAGE_REVEAL_DENIED" : "MESSAGE_TIMELINE_DENIED",
                reveal ? "MESSAGE" : "USER", reveal ? UUID.fromString(path.group(2)).toString() : sender.toString(),
                null, Map.of("userId", sender, "status", status, "denied", cause), resolver.loginClientIp(request));
    }
}
