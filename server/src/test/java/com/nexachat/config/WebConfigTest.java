package com.nexachat.config;

import com.nexachat.auth.config.RateLimitInterceptor;
import com.nexachat.auth.config.SensitiveCredentialRateLimitInterceptor;
import com.nexachat.auth.google.config.GoogleSignInGateInterceptor;
import com.nexachat.contact.config.ContactAddRateLimitInterceptor;
import com.nexachat.message.config.MessageRateLimitInterceptor;
import com.nexachat.social.config.SocialFeatureInterceptor;
import com.nexachat.user.config.UserSearchRateLimitInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.util.ServletRequestPathUtils;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.handler.MappedInterceptor;
import java.util.List;
import java.util.function.Consumer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
/**
 * B-L2: the {@link GoogleSignInGateInterceptor} must also cover the social
 * Google session endpoint {@code /api/social/v1/session/google}, so a
 * disabled Google sign-in answers 404 there too.
 */
public class WebConfigTest {

    @Test
    @SuppressWarnings("unchecked")
    public void googleSignInGateCoversTheSocialSessionGoogleEndpoint() {
        GoogleSignInGateInterceptor googleGate = mock(GoogleSignInGateInterceptor.class);
        ObjectProvider<GoogleSignInGateInterceptor> provider = mock(ObjectProvider.class);
        doAnswer(invocation -> {
            Consumer<GoogleSignInGateInterceptor> consumer = invocation.getArgument(0);
            consumer.accept(googleGate);
            return null;
        }).when(provider).ifAvailable(any());

        WebConfig config = new WebConfig(
                mock(RateLimitInterceptor.class),
                mock(UserSearchRateLimitInterceptor.class),
                mock(ContactAddRateLimitInterceptor.class),
                mock(MessageRateLimitInterceptor.class),
                mock(SensitiveCredentialRateLimitInterceptor.class),
                mock(SocialFeatureInterceptor.class),
                provider);

        InterceptorRegistry registry = new InterceptorRegistry();
        config.addInterceptors(registry);

        List<Object> interceptors = (List<Object>) ReflectionTestUtils.invokeMethod(registry, "getInterceptors");
        assertThat(interceptors).isNotNull();
        MappedInterceptor mapped = interceptors.stream()
                .filter(MappedInterceptor.class::isInstance)
                .map(MappedInterceptor.class::cast)
                .filter(m -> m.getInterceptor() == googleGate)
                .findFirst()
                .orElseThrow(() -> new AssertionError("google gate interceptor was not registered"));

        assertThat(mapped.matches(request("/api/v1/auth/google"))).isTrue();
        assertThat(mapped.matches(request("/api/social/v1/session/google"))).isTrue();
        assertThat(mapped.matches(request("/api/social/v1/session/login"))).isFalse();
        assertThat(mapped.matches(request("/api/social/v1/session/register"))).isFalse();
    }

    private static MockHttpServletRequest request(String path) {
        var request = new MockHttpServletRequest("POST", path);
        ServletRequestPathUtils.parseAndCache(request);
        return request;
    }

    @Test
    @SuppressWarnings("unchecked")
    public void messageRateLimitCoversStreakCheckIn() {
        MessageRateLimitInterceptor messageInterceptor = mock(MessageRateLimitInterceptor.class);
        ObjectProvider<GoogleSignInGateInterceptor> provider = mock(ObjectProvider.class);
        WebConfig config = new WebConfig(
                mock(RateLimitInterceptor.class),
                mock(UserSearchRateLimitInterceptor.class),
                mock(ContactAddRateLimitInterceptor.class),
                messageInterceptor,
                mock(SensitiveCredentialRateLimitInterceptor.class),
                mock(SocialFeatureInterceptor.class),
                provider);

        InterceptorRegistry registry = new InterceptorRegistry();
        config.addInterceptors(registry);

        List<Object> interceptors = (List<Object>) ReflectionTestUtils.invokeMethod(registry, "getInterceptors");
        MappedInterceptor mapped = interceptors.stream()
                .filter(MappedInterceptor.class::isInstance)
                .map(MappedInterceptor.class::cast)
                .filter(m -> m.getInterceptor() == messageInterceptor)
                .findFirst()
                .orElseThrow(() -> new AssertionError("message rate limit interceptor was not registered"));
        assertThat(mapped.matches(request("/api/v1/streaks/check-in"))).isTrue();
        assertThat(mapped.matches(request("/api/v1/conversations/room/disappearing"))).isTrue();
        assertThat(mapped.matches(request("/api/v1/conversations/direct"))).isTrue();
    }
}
