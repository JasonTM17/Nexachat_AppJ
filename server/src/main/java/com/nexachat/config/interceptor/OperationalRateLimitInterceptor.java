package com.nexachat.config.interceptor;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpMethod;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import java.time.Duration;
import java.util.Map;
import com.nexachat.config.RequestPaths;
/**
 * Per-user short-burst limits on write endpoints previously missing throttling:
 * self avatar (10/min), group avatar (10/min), conversation wallpaper photo
 * upload (10/min), presence focus (60/min), FCM device token
 * register/unregister (20/min), and user block/unblock (60/min).
 */
@Component
public class OperationalRateLimitInterceptor implements HandlerInterceptor {

    public static final long AVATAR_PER_MINUTE = 10;
    public static final long GROUP_AVATAR_PER_MINUTE = 10;
    public static final long WALLPAPER_UPLOAD_PER_MINUTE = 10;
    public static final long PRESENCE_PER_MINUTE = 60;
    public static final long DEVICE_TOKEN_PER_MINUTE = 20;
    public static final long BLOCK_PER_MINUTE = 60;
    private static final Duration ONE_MINUTE = Duration.ofMinutes(1);

    private final RateLimitService rateLimitService;

    public OperationalRateLimitInterceptor(RateLimitService rateLimitService) {
        this.rateLimitService = rateLimitService;
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) {
        Rule rule = matchRule(request.getMethod(), RequestPaths.normalizedPath(request));
        if (rule == null) {
            return true;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtPrincipal principal)) {
            return true;
        }
        String key = rule.prefix() + "|user:" + principal.userId();
        RateLimitService.Consumption consumption = rateLimitService.tryConsume(key, rule.capacity(), ONE_MINUTE);
        if (!consumption.allowed()) {
            throw ApiException.of(
                    ApiErrorCode.RATE_LIMITED,
                    "Rate limit exceeded, try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        return true;
    }

    public static Rule matchRule(String method, String uri) {
        if (method == null || uri == null) {
            return null;
        }
        if ("/api/v1/users/me/wallpaper".equals(uri) && HttpMethod.PUT.matches(method)) {
            return new Rule("personal-wallpaper", AVATAR_PER_MINUTE);
        }
        if ("/api/v1/users/me/cover".equals(uri)
                && (HttpMethod.POST.matches(method) || HttpMethod.DELETE.matches(method))) {
            return new Rule("cover-user", AVATAR_PER_MINUTE);
        }
        if (HttpMethod.POST.matches(method)) {
            if ("/api/v1/users/me/avatar".equals(uri)) {
                return new Rule("avatar-user", AVATAR_PER_MINUTE);
            }
            if (uri.startsWith("/api/v1/conversations/") && uri.endsWith("/avatar")) {
                return new Rule("avatar-group", GROUP_AVATAR_PER_MINUTE);
            }
            if (uri.startsWith("/api/v1/conversations/") && uri.endsWith("/wallpaper/photo")) {
                return new Rule("wallpaper-conversation", WALLPAPER_UPLOAD_PER_MINUTE);
            }
            if ("/api/v1/presence/active-conversation".equals(uri)) {
                return new Rule("presence-active", PRESENCE_PER_MINUTE);
            }
            if ("/api/v1/users/device-token".equals(uri) || "/api/v1/devices/token".equals(uri)) {
                return new Rule("device-token", DEVICE_TOKEN_PER_MINUTE);
            }
        } else if (HttpMethod.DELETE.matches(method)) {
            if ("/api/v1/presence/active-conversation".equals(uri)) {
                return new Rule("presence-active", PRESENCE_PER_MINUTE);
            }
            if ("/api/v1/users/device-token".equals(uri) || "/api/v1/devices/token".equals(uri)) {
                return new Rule("device-token", DEVICE_TOKEN_PER_MINUTE);
            }
        }
        // Block and unblock share one per-user bucket: both run block-edge
        // writes, publish projection events and flush the STOMP frame auth
        // cache after commit, so alternating them is the expensive pattern.
        if ((HttpMethod.POST.matches(method) || HttpMethod.DELETE.matches(method))
                && isUserBlockPath(uri)) {
            return new Rule("user-block", BLOCK_PER_MINUTE);
        }
        return null;
    }

    /** Matches exactly {@code /api/v1/users/<single-segment>/block}. */
    private static boolean isUserBlockPath(String uri) {
        String prefix = "/api/v1/users/";
        String suffix = "/block";
        if (!uri.startsWith(prefix) || !uri.endsWith(suffix)
                || uri.length() <= prefix.length() + suffix.length()) {
            return false;
        }
        String target = uri.substring(prefix.length(), uri.length() - suffix.length());
        return !target.isEmpty() && target.indexOf('/') < 0;
    }

    public record Rule(String prefix, long capacity) {
    }
}
