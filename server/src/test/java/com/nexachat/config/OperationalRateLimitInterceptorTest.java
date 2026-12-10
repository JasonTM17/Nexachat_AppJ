package com.nexachat.config;

import com.nexachat.auth.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.testutil.MutableTimeMeter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OperationalRateLimitInterceptorTest {

    private final MutableTimeMeter meter = new MutableTimeMeter();
    private final OperationalRateLimitInterceptor interceptor =
            new OperationalRateLimitInterceptor(new RateLimitService(meter));

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void enforcesPerUserLimitsAcrossAvatarGroupAvatarPresenceAndDeviceTokens() {
        authenticate(UUID.randomUUID());

        assertLimitEnforced("POST", "/api/v1/users/me/avatar", 10);
        assertLimitEnforced("POST", "/api/v1/conversations/" + UUID.randomUUID() + "/avatar", 10);
        assertLimitEnforced("POST", "/api/v1/presence/active-conversation", 60);
        assertLimitEnforced("POST", "/api/v1/users/device-token", 20);
        assertThat(OperationalRateLimitInterceptor.matchRule("DELETE", "/api/v1/devices/token")).isNotNull();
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
