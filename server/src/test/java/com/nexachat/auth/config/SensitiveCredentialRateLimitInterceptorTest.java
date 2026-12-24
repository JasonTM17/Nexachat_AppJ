package com.nexachat.auth.config;

import com.nexachat.auth.google.config.GoogleSignInGateInterceptor;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.config.WebConfig;
import com.nexachat.contact.config.ContactAddRateLimitInterceptor;
import com.nexachat.message.config.MessageRateLimitInterceptor;
import com.nexachat.social.config.SocialFeatureInterceptor;
import com.nexachat.user.config.UserSearchRateLimitInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.util.ServletRequestPathUtils;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import com.nexachat.auth.service.RateLimitService;
public class SensitiveCredentialRateLimitInterceptorTest {

    private RateLimitService rateLimitService;
    private SensitiveCredentialRateLimitInterceptor interceptor;

    @BeforeEach
    public void setUp() {
        rateLimitService = new RateLimitService(100, Duration.ofMinutes(10));
        interceptor = new SensitiveCredentialRateLimitInterceptor(rateLimitService);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new JwtPrincipal(UUID.randomUUID()), null, List.of()));
    }

    @AfterEach
    public void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    public void accountDeletionRouteSharesTheCredentialConfirmBucket() {
        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/api/v1/users/me");
        for (int attempt = 0; attempt < SensitiveCredentialRateLimitInterceptor.CAPACITY; attempt++) {
            assertThat(interceptor.preHandle(request, new MockHttpServletResponse(), new Object())).isTrue();
        }
        assertThatThrownBy(() -> interceptor.preHandle(request, new MockHttpServletResponse(), new Object()))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.RATE_LIMITED);
    }

    @Test
    public void phoneAndEmailCredentialRoutesShareThePerUserConfirmBucket() {
        MockHttpServletRequest putPhone = new MockHttpServletRequest("PUT", "/api/v1/users/me/phone");
        MockHttpServletRequest deletePhone = new MockHttpServletRequest("DELETE", "/api/v1/users/me/phone");
        MockHttpServletRequest putEmail = new MockHttpServletRequest("PUT", "/api/v1/users/me/email");
        MockHttpServletRequest deleteEmail = new MockHttpServletRequest("DELETE", "/api/v1/users/me/email");
        MockHttpServletRequest patchPassword = new MockHttpServletRequest("PATCH", "/api/v1/auth/password");

        // Consume CAPACITY across all credential-confirming routes in the same per-user bucket.
        for (int i = 0; i < 2; i++) {
            assertThat(interceptor.preHandle(putPhone, new MockHttpServletResponse(), new Object())).isTrue();
            assertThat(interceptor.preHandle(deletePhone, new MockHttpServletResponse(), new Object())).isTrue();
            assertThat(interceptor.preHandle(putEmail, new MockHttpServletResponse(), new Object())).isTrue();
            assertThat(interceptor.preHandle(deleteEmail, new MockHttpServletResponse(), new Object())).isTrue();
        }
        assertThat(interceptor.preHandle(putEmail, new MockHttpServletResponse(), new Object())).isTrue();
        assertThat(interceptor.preHandle(patchPassword, new MockHttpServletResponse(), new Object())).isTrue();

        for (MockHttpServletRequest blocked : List.of(putPhone, deletePhone, putEmail, deleteEmail, patchPassword)) {
            assertThatThrownBy(() -> interceptor.preHandle(blocked, new MockHttpServletResponse(), new Object()))
                    .isInstanceOf(ApiException.class)
                    .extracting(e -> ((ApiException) e).getCode())
                    .isEqualTo(ApiErrorCode.RATE_LIMITED);
        }

        // Unrelated methods/paths do not consume or get blocked by this interceptor.
        assertThat(interceptor.preHandle(
                new MockHttpServletRequest("GET", "/api/v1/users/me"),
                new MockHttpServletResponse(), new Object())).isTrue();
    }

    @Test
    @SuppressWarnings("unchecked")
    public void webConfigRegistersRateLimitInterceptorsForPhoneAndDeletionCodeRoutes() {
        RateLimitInterceptor rateLimitInterceptor = mock(RateLimitInterceptor.class);
        MessageRateLimitInterceptor messageRateLimitInterceptor = mock(MessageRateLimitInterceptor.class);
        WebConfig webConfig = new WebConfig(
                rateLimitInterceptor,
                mock(UserSearchRateLimitInterceptor.class),
                mock(ContactAddRateLimitInterceptor.class),
                messageRateLimitInterceptor,
                interceptor,
                mock(SocialFeatureInterceptor.class),
                mock(ObjectProvider.class));
        ExposingInterceptorRegistry registry = new ExposingInterceptorRegistry();
        webConfig.addInterceptors(registry);

        assertThat(matchesInterceptor(registry, rateLimitInterceptor, "PUT", "/api/v1/users/me/phone")).isTrue();
        assertThat(matchesInterceptor(registry, rateLimitInterceptor, "DELETE", "/api/v1/users/me/phone")).isTrue();
        assertThat(matchesInterceptor(registry, rateLimitInterceptor, "POST", "/api/v1/users/me/deletion-code")).isTrue();
        assertThat(matchesInterceptor(registry, rateLimitInterceptor, "DELETE", "/api/v1/users/me/email")).isTrue();

        assertThat(matchesInterceptor(registry, interceptor, "PUT", "/api/v1/users/me/phone")).isTrue();
        assertThat(matchesInterceptor(registry, interceptor, "DELETE", "/api/v1/users/me/phone")).isTrue();
        assertThat(matchesInterceptor(registry, interceptor, "PUT", "/api/v1/users/me/email")).isTrue();
        assertThat(matchesInterceptor(registry, interceptor, "DELETE", "/api/v1/users/me/email")).isTrue();
        assertThat(matchesInterceptor(registry, interceptor, "POST", "/api/v1/users/me/deletion-code")).isFalse();

        assertThat(matchesInterceptor(registry, messageRateLimitInterceptor, "PUT", "/api/v1/notes/me")).isTrue();
        assertThat(matchesInterceptor(registry, messageRateLimitInterceptor, "DELETE", "/api/v1/notes/" + UUID.randomUUID())).isTrue();
        assertThat(matchesInterceptor(registry, messageRateLimitInterceptor, "PUT", "/api/v1/notes/close-friends/" + UUID.randomUUID())).isTrue();
        assertThat(matchesInterceptor(registry, messageRateLimitInterceptor, "PUT", "/api/social/v1/notes/me")).isTrue();
        assertThat(matchesInterceptor(registry, messageRateLimitInterceptor, "POST", "/api/v1/attachments")).isTrue();
    }

    private static boolean matchesInterceptor(ExposingInterceptorRegistry registry,
                                              HandlerInterceptor target,
                                              String method,
                                              String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        ServletRequestPathUtils.parseAndCache(request);
        for (Object item : registry.exposed()) {
            if (item instanceof MappedInterceptor mapped && mapped.getInterceptor() == target) {
                return mapped.matches(request);
            }
        }
        return false;
    }

    private static final class ExposingInterceptorRegistry extends InterceptorRegistry {
        public List<Object> exposed() {
            return super.getInterceptors();
        }
    }
}
