package com.nexachat.config;

import com.nexachat.auth.RateLimitInterceptor;
import com.nexachat.auth.SensitiveCredentialRateLimitInterceptor;
import com.nexachat.auth.google.GoogleSignInGateInterceptor;
import com.nexachat.contact.ContactAddRateLimitInterceptor;
import com.nexachat.message.MessageRateLimitInterceptor;
import com.nexachat.social.SocialFeatureInterceptor;
import com.nexachat.user.UserSearchRateLimitInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.AntPathMatcher;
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
class WebConfigTest {

    @Test
    @SuppressWarnings("unchecked")
    void googleSignInGateCoversTheSocialSessionGoogleEndpoint() {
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

        AntPathMatcher pathMatcher = new AntPathMatcher();
        assertThat(mapped.matches("/api/v1/auth/google", pathMatcher)).isTrue();
        assertThat(mapped.matches("/api/social/v1/session/google", pathMatcher)).isTrue();
        assertThat(mapped.matches("/api/social/v1/session/login", pathMatcher)).isFalse();
        assertThat(mapped.matches("/api/social/v1/session/register", pathMatcher)).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void messageRateLimitCoversStreakCheckIn() {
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
        AntPathMatcher pathMatcher = new AntPathMatcher();
        assertThat(mapped.matches("/api/v1/streaks/check-in", pathMatcher)).isTrue();
        assertThat(mapped.matches("/api/v1/conversations/room/disappearing", pathMatcher)).isTrue();
    }
}
