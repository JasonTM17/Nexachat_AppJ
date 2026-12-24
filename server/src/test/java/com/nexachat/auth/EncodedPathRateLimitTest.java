package com.nexachat.auth;

import com.nexachat.auth.google.config.GoogleSignInProperties;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.config.interceptor.OperationalRateLimitInterceptor;
import com.nexachat.config.properties.SecurityProperties;
import com.nexachat.message.config.MessageRateLimitInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import com.nexachat.auth.config.RateLimitInterceptor;
import com.nexachat.auth.config.SensitiveCredentialRateLimitInterceptor;
import com.nexachat.auth.service.RateLimitService;
/** Security checks must use the decoded path Spring MVC routes, not the raw URI. */
public class EncodedPathRateLimitTest {

    @AfterEach
    public void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void credentialRateLimitCannotBeBypassedByEncodingPathLetters() {
        RateLimitService limits = new RateLimitService(100, Duration.ofMinutes(10));
        ClientIpResolver resolver = new ClientIpResolver(new SecurityProperties(
                List.of(), List.of(), List.of(), null, List.of()));
        @SuppressWarnings("unchecked")
        ObjectProvider<GoogleSignInProperties> google = mock(ObjectProvider.class);
        RateLimitInterceptor interceptor = new RateLimitInterceptor(limits, resolver, google);

        consumeThenLimit(
                () -> interceptor.preHandle(
                        new MockHttpServletRequest("POST", "/api/v1/auth/%6cogin"),
                        new MockHttpServletResponse(), new Object()),
                10);
    }

    @Test
    public void sensitiveCredentialRateLimitCannotBeBypassedByEncodingPathLetters() {
        SensitiveCredentialRateLimitInterceptor interceptor = new SensitiveCredentialRateLimitInterceptor(
                new RateLimitService(100, Duration.ofMinutes(10)));
        authenticate();
        consumeThenLimit(
                () -> interceptor.preHandle(
                        new MockHttpServletRequest("PATCH", "/api/v1/auth/%70assword"),
                        new MockHttpServletResponse(), new Object()),
                (int) SensitiveCredentialRateLimitInterceptor.CAPACITY);
    }

    @Test
    public void messageAndLinkPreviewRateLimitCannotBeBypassedByEncodingPathLetters() {
        MessageRateLimitInterceptor interceptor = new MessageRateLimitInterceptor(
                new RateLimitService(100, Duration.ofMinutes(10)), 1, 10, 1, 1, 60, 60, 30, 120, 10, 10, 30, 10);
        consumeThenLimit(
                () -> interceptor.preHandle(
                        new MockHttpServletRequest("POST", "/api/v1/links/%70review"),
                        new MockHttpServletResponse(), new Object()),
                1);
    }

    @Test
    public void operationalRateLimitCannotBeBypassedByEncodingPathLetters() {
        OperationalRateLimitInterceptor interceptor = new OperationalRateLimitInterceptor(
                new RateLimitService(100, Duration.ofMinutes(10)));
        authenticate();
        consumeThenLimit(
                () -> interceptor.preHandle(
                        new MockHttpServletRequest("POST", "/api/v1/users/me/%61vatar"),
                        new MockHttpServletResponse(), new Object()),
                10);
    }

    @Test
    public void userBlockRateLimitCannotBeBypassedByEncodingPathLetters() {
        OperationalRateLimitInterceptor interceptor = new OperationalRateLimitInterceptor(
                new RateLimitService(100, Duration.ofMinutes(10)));
        authenticate();
        consumeThenLimit(
                () -> interceptor.preHandle(
                        new MockHttpServletRequest("POST",
                                "/api/v1/users/123e4567-e89b-12d3-a456-426614174000/%62lock"),
                        new MockHttpServletResponse(), new Object()),
                60);
    }

    @Test
    public void directConversationRateLimitCannotBeBypassedByEncodingPathLetters() {
        MessageRateLimitInterceptor interceptor = new MessageRateLimitInterceptor(
                new RateLimitService(100, Duration.ofMinutes(10)), 1, 10, 1, 1, 60, 60, 30, 120, 10, 10, 30, 10);
        authenticate();
        consumeThenLimit(
                () -> interceptor.preHandle(
                        new MockHttpServletRequest("POST", "/api/v1/conversations/%64irect"),
                        new MockHttpServletResponse(), new Object()),
                10);
    }

    private static void consumeThenLimit(BooleanSupplier call, int capacity) {
        for (int i = 0; i < capacity; i++) {
            assertThat(call.getAsBoolean()).isTrue();
        }
        assertThatThrownBy(call::getAsBoolean)
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.RATE_LIMITED);
    }

    private static void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtPrincipal(UUID.randomUUID()), null, List.of()));
    }
}
