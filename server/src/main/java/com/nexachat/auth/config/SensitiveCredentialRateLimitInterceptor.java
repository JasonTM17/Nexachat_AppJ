package com.nexachat.auth.config;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.RequestPaths;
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
import com.nexachat.auth.service.RateLimitService;
/**
 * Per-user rate limit on credential-confirming writes: PATCH
 * {@code /api/v1/auth/password}, DELETE {@code /api/v1/users/me},
 * PUT/DELETE {@code /api/v1/users/me/phone}, and PUT/DELETE {@code /api/v1/users/me/email}.
 * A single budget stops brute-forcing any surface in isolation.
 */
@Component
public class SensitiveCredentialRateLimitInterceptor implements HandlerInterceptor {

    public static final long CAPACITY = 10;
    public static final Duration PERIOD = Duration.ofMinutes(5);
    public static final String BUCKET_PREFIX = "credential-confirm|";

    private final RateLimitService rateLimitService;

    public SensitiveCredentialRateLimitInterceptor(RateLimitService rateLimitService) {
        this.rateLimitService = rateLimitService;
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request,
                             @NonNull HttpServletResponse response,
                             @NonNull Object handler) {
        String uri = RequestPaths.normalizedPath(request);
        String method = request.getMethod();
        boolean passwordChange = HttpMethod.PATCH.matches(method)
                && "/api/v1/auth/password".equals(uri);
        boolean accountDeletion = HttpMethod.DELETE.matches(method)
                && "/api/v1/users/me".equals(uri);
        boolean phoneMutation = (HttpMethod.PUT.matches(method) || HttpMethod.DELETE.matches(method))
                && "/api/v1/users/me/phone".equals(uri);
        boolean emailMutation = (HttpMethod.PUT.matches(method) || HttpMethod.DELETE.matches(method))
                && "/api/v1/users/me/email".equals(uri);
        if (!passwordChange && !accountDeletion && !phoneMutation && !emailMutation) {
            return true;
        }
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof JwtPrincipal principal)) {
            return true;
        }
        String key = BUCKET_PREFIX + principal.userId();
        RateLimitService.Consumption consumption = rateLimitService.tryConsume(key, CAPACITY, PERIOD);
        if (!consumption.allowed()) {
            throw ApiException.of(
                    ApiErrorCode.RATE_LIMITED,
                    "Rate limit exceeded, try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
        return true;
    }
}
