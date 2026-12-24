package com.nexachat.config;

import com.nexachat.auth.config.RateLimitInterceptor;
import com.nexachat.auth.google.config.GoogleSignInGateInterceptor;
import com.nexachat.auth.config.SensitiveCredentialRateLimitInterceptor;
import com.nexachat.contact.config.ContactAddRateLimitInterceptor;
import com.nexachat.user.config.UserSearchRateLimitInterceptor;
import com.nexachat.message.config.MessageRateLimitInterceptor;
import com.nexachat.social.config.SocialFeatureInterceptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
/**
 * MVC wiring: registers the Bucket4j rate-limit interceptors. The auth
 * interceptor covers the credential endpoints; the search interceptor adds a
 * per-user bucket on /api/v1/users/search. Both run inside the
 * DispatcherServlet, so their {@code ApiException}s keep the standard error
 * envelope via {@code GlobalExceptionHandler}.
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final RateLimitInterceptor rateLimitInterceptor;
    private final UserSearchRateLimitInterceptor userSearchRateLimitInterceptor;
    private final ContactAddRateLimitInterceptor contactAddRateLimitInterceptor;
    private final MessageRateLimitInterceptor messageRateLimitInterceptor;
    private final SensitiveCredentialRateLimitInterceptor sensitiveCredentialRateLimitInterceptor;
    private final SocialFeatureInterceptor socialFeatureInterceptor;
    private final ObjectProvider<GoogleSignInGateInterceptor> googleSignInGateInterceptor;

    public WebConfig(RateLimitInterceptor rateLimitInterceptor,
                     UserSearchRateLimitInterceptor userSearchRateLimitInterceptor,
                     ContactAddRateLimitInterceptor contactAddRateLimitInterceptor,
                     MessageRateLimitInterceptor messageRateLimitInterceptor,
                     SensitiveCredentialRateLimitInterceptor sensitiveCredentialRateLimitInterceptor,
                     SocialFeatureInterceptor socialFeatureInterceptor,
                     ObjectProvider<GoogleSignInGateInterceptor> googleSignInGateInterceptor) {
        this.rateLimitInterceptor = rateLimitInterceptor;
        this.userSearchRateLimitInterceptor = userSearchRateLimitInterceptor;
        this.contactAddRateLimitInterceptor = contactAddRateLimitInterceptor;
        this.messageRateLimitInterceptor = messageRateLimitInterceptor;
        this.sensitiveCredentialRateLimitInterceptor = sensitiveCredentialRateLimitInterceptor;
        this.socialFeatureInterceptor = socialFeatureInterceptor;
        this.googleSignInGateInterceptor = googleSignInGateInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        googleSignInGateInterceptor.ifAvailable(interceptor -> registry.addInterceptor(interceptor)
                .addPathPatterns("/api/v1/auth/google", "/api/v1/auth/google/nonce",
                        "/api/v1/auth/identities", "/api/v1/auth/identities/google",
                        "/api/v1/auth/identities/google/nonce",
                        "/api/social/v1/session/google"));
        registry.addInterceptor(rateLimitInterceptor)
                .addPathPatterns("/api/v1/auth/**", "/api/social/v1/session/**", "/api/v1/account-deletion/**",
                        "/api/v1/users/me/phone", "/api/v1/users/me/deletion-code",
                        "/api/v1/users/me/email", "/api/v1/users/me/email/verify");
        registry.addInterceptor(userSearchRateLimitInterceptor)
                .addPathPatterns("/api/v1/users/search", "/api/v1/friends/overview", "/api/v1/friends/active");
        registry.addInterceptor(contactAddRateLimitInterceptor)
                .addPathPatterns("/api/v1/contacts", "/api/v1/friends/**");
        registry.addInterceptor(messageRateLimitInterceptor)
                .addPathPatterns("/api/v1/conversations/**", "/api/v1/messages/**", "/api/v1/notes/**",
                        "/api/social/v1/notes/**",
                        "/api/v1/attachments", "/api/v1/attachments/**",
                        "/api/v1/feed/media/**", "/api/social/v1/media/**",
                        "/api/v1/links/preview",
                        "/api/v1/realtime/firebase-token", "/api/v1/realtime/firebase-lease",
                        "/api/v1/streaks/**");
        registry.addInterceptor(sensitiveCredentialRateLimitInterceptor)
                .addPathPatterns("/api/v1/auth/password", "/api/v1/users/me",
                        "/api/v1/users/me/phone", "/api/v1/users/me/email");
        // The web alias kill switch covers every Social feed route; the
        // public config bootstrap stays reachable so the page can learn the
        // surface is disabled. /api/v1/feed is deliberately not listed.
        registry.addInterceptor(socialFeatureInterceptor)
                .addPathPatterns("/api/social/v1/**")
                .excludePathPatterns("/api/social/v1/config", "/api/social/v1/session/logout");
    }
}
