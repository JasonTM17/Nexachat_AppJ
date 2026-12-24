package com.nexachat.config.interceptor;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.ErrorResponse;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.testutil.MutableTimeMeter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.util.ServletRequestPathUtils;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import com.nexachat.config.OperationalRateLimitWebConfig;
public class OperationalRateLimitInterceptorTest {

    private final MutableTimeMeter meter = new MutableTimeMeter();
    private final OperationalRateLimitInterceptor interceptor =
            new OperationalRateLimitInterceptor(new RateLimitService(meter));

    @AfterEach
    public void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void enforcesPerUserLimitsAcrossAvatarGroupAvatarWallpaperPresenceAndDeviceTokens() {
        authenticate(UUID.randomUUID());

        assertLimitEnforced("POST", "/api/v1/users/me/avatar", 10);
        assertLimitEnforced("POST", "/api/v1/conversations/" + UUID.randomUUID() + "/avatar", 10);
        assertLimitEnforced("POST", "/api/v1/conversations/" + UUID.randomUUID() + "/wallpaper/photo", 10);
        assertLimitEnforced("POST", "/api/v1/presence/active-conversation", 60);
        assertLimitEnforced("POST", "/api/v1/users/device-token", 20);
        assertLimitEnforced("POST", "/api/v1/users/" + UUID.randomUUID() + "/block", 60);
        assertThat(OperationalRateLimitInterceptor.matchRule("DELETE", "/api/v1/devices/token")).isNotNull();
    }

    @Test
    public void blockAndUnblockSharePerUserBucketWhileGetStaysUnthrottled() {
        UUID first = UUID.randomUUID();
        authenticate(first);
        String path = "/api/v1/users/" + UUID.randomUUID() + "/block";
        MockHttpServletResponse response = new MockHttpServletResponse();

        // 30 block + 30 unblock calls consume the shared 60/min bucket.
        for (int i = 0; i < 30; i++) {
            assertThat(interceptor.preHandle(
                    new MockHttpServletRequest("POST", path), response, new Object())).isTrue();
            assertThat(interceptor.preHandle(
                    new MockHttpServletRequest("DELETE", path), response, new Object())).isTrue();
        }
        ApiException limited = catchThrowableOfType(ApiException.class,
                () -> interceptor.preHandle(
                        new MockHttpServletRequest("POST", path), response, new Object()));
        assertThat(limited).isNotNull();
        assertThat(limited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(limited.getHttpStatus()).isEqualTo(429);
        assertThat(limited.getDetails()).containsKey("retryAfterSeconds");
        ResponseEntity<ErrorResponse> rendered = new GlobalExceptionHandler().handleApi(limited);
        assertThat(rendered.getStatusCode().value()).isEqualTo(429);
        assertThat(rendered.getBody().error().code()).isEqualTo("RATE_LIMITED");
        assertThat(rendered.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))
                .isEqualTo(String.valueOf(limited.getDetails().get("retryAfterSeconds")));
        assertThatThrownBy(() -> interceptor.preHandle(
                new MockHttpServletRequest("DELETE", path), response, new Object()))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.RATE_LIMITED);

        for (int i = 0; i < 65; i++) {
            assertThat(interceptor.preHandle(
                    new MockHttpServletRequest("GET", path), response, new Object())).isTrue();
        }
        authenticate(UUID.randomUUID());
        assertThat(interceptor.preHandle(
                new MockHttpServletRequest("POST", path), response, new Object())).isTrue();
    }

    @Test
    public void blockRuleMatchesOnlySingleSegmentUserBlockMutations() {
        String path = "/api/v1/users/" + UUID.randomUUID() + "/block";
        OperationalRateLimitInterceptor.Rule post = OperationalRateLimitInterceptor.matchRule("POST", path);
        assertThat(post).isNotNull();
        assertThat(post.capacity()).isEqualTo(60L);
        assertThat(OperationalRateLimitInterceptor.matchRule("DELETE", path)).isNotNull();
        assertThat(OperationalRateLimitInterceptor.matchRule("GET", path)).isNull();
        assertThat(OperationalRateLimitInterceptor.matchRule("PUT", path)).isNull();
        assertThat(OperationalRateLimitInterceptor.matchRule("POST", "/api/v1/users/blocked")).isNull();
        assertThat(OperationalRateLimitInterceptor.matchRule("POST", "/api/v1/users/a/b/block")).isNull();
        assertThat(OperationalRateLimitInterceptor.matchRule("POST", "/api/v1/users//block")).isNull();
        assertThat(OperationalRateLimitInterceptor.matchRule("POST", "/api/v1/users/me/block/extra")).isNull();
        assertThat(OperationalRateLimitInterceptor.matchRule("POST", "/api/v1/users/me/avatar")).isNotNull();
    }

    @Test
    public void wallpaperPhotoUploadRejectsOverLimitWithRetryAfterButNeverLimitsGet() {
        authenticate(UUID.randomUUID());
        String path = "/api/v1/conversations/" + UUID.randomUUID() + "/wallpaper/photo";
        MockHttpServletResponse response = new MockHttpServletResponse();

        for (int i = 0; i < 10; i++) {
            assertThat(interceptor.preHandle(
                    new MockHttpServletRequest("POST", path), response, new Object())).isTrue();
        }
        ApiException limited = catchThrowableOfType(ApiException.class,
                () -> interceptor.preHandle(
                        new MockHttpServletRequest("POST", path), response, new Object()));

        assertThat(limited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(limited.getHttpStatus()).isEqualTo(429);
        assertThat(limited.getDetails()).containsKey("retryAfterSeconds");
        ResponseEntity<ErrorResponse> rendered = new GlobalExceptionHandler().handleApi(limited);
        assertThat(rendered.getStatusCode().value()).isEqualTo(429);
        assertThat(rendered.getBody().error().code()).isEqualTo("RATE_LIMITED");
        assertThat(rendered.getHeaders().getFirst(HttpHeaders.RETRY_AFTER))
                .isEqualTo(String.valueOf(limited.getDetails().get("retryAfterSeconds")));

        for (int i = 0; i < 15; i++) {
            assertThat(interceptor.preHandle(
                    new MockHttpServletRequest("GET", path), response, new Object())).isTrue();
        }
        authenticate(UUID.randomUUID());
        assertThat(interceptor.preHandle(
                new MockHttpServletRequest("POST", path), response, new Object())).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void operationalWebConfigRegistersWallpaperPhotoUploadRoute() {
        InterceptorRegistry registry = new InterceptorRegistry();
        new OperationalRateLimitWebConfig(interceptor).addInterceptors(registry);
        List<Object> interceptors = (List<Object>) ReflectionTestUtils.invokeMethod(
                registry, "getInterceptors");
        MappedInterceptor mapped = interceptors.stream()
                .filter(MappedInterceptor.class::isInstance)
                .map(MappedInterceptor.class::cast)
                .filter(m -> m.getInterceptor() == interceptor)
                .findFirst()
                .orElseThrow(() -> new AssertionError("operational interceptor was not registered"));

        assertThat(mapped.matches(routeRequest(
                "POST", "/api/v1/conversations/" + UUID.randomUUID() + "/wallpaper/photo"))).isTrue();
        assertThat(mapped.matches(routeRequest(
                "GET", "/api/v1/conversations/" + UUID.randomUUID() + "/wallpaper/photo"))).isTrue();
        assertThat(mapped.matches(routeRequest("PUT", "/api/v1/users/me/wallpaper"))).isTrue();
        assertThat(mapped.matches(routeRequest("GET", "/api/v1/users/me/avatar"))).isTrue();
        assertThat(mapped.matches(routeRequest(
                "PUT", "/api/v1/conversations/" + UUID.randomUUID() + "/wallpaper"))).isFalse();
        assertThat(mapped.matches(routeRequest("POST", "/api/v1/conversations/direct"))).isFalse();
        String blockPath = "/api/v1/users/" + UUID.randomUUID() + "/block";
        assertThat(mapped.matches(routeRequest("POST", blockPath))).isTrue();
        assertThat(mapped.matches(routeRequest("DELETE", blockPath))).isTrue();
        assertThat(mapped.matches(routeRequest("POST", "/api/v1/users/blocked"))).isFalse();
        assertThat(mapped.matches(routeRequest("POST", "/api/v1/users/a/b/block"))).isFalse();
    }

    private static MockHttpServletRequest routeRequest(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        ServletRequestPathUtils.parseAndCache(request);
        return request;
    }

    private void assertLimitEnforced(String method, String uri, int capacity) {
        MockHttpServletResponse response = new MockHttpServletResponse();
        Object handler = new Object();
        for (int i = 0; i < capacity; i++) {
            assertThat(interceptor.preHandle(new MockHttpServletRequest(method, uri), response, handler)).isTrue();
        }
        assertThatThrownBy(() -> interceptor.preHandle(new MockHttpServletRequest(method, uri), response, handler))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.RATE_LIMITED);
    }

    private static void authenticate(UUID userId) {
        var auth = new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null, List.of());
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
