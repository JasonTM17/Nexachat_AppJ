package com.nexachat.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import com.nexachat.config.interceptor.OperationalRateLimitInterceptor;
/** Registers per-user write limits without changing {@link WebConfig}'s constructor contract. */
@Configuration
public class OperationalRateLimitWebConfig implements WebMvcConfigurer {

    private final OperationalRateLimitInterceptor operationalRateLimitInterceptor;

    public OperationalRateLimitWebConfig(OperationalRateLimitInterceptor operationalRateLimitInterceptor) {
        this.operationalRateLimitInterceptor = operationalRateLimitInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(operationalRateLimitInterceptor)
                .addPathPatterns(
                        "/api/v1/users/me/avatar", "/api/v1/users/me/cover", "/api/v1/users/me/wallpaper",
                        "/api/v1/conversations/*/avatar",
                        "/api/v1/conversations/*/wallpaper/photo",
                        "/api/v1/presence/active-conversation",
                        "/api/v1/users/device-token",
                        "/api/v1/devices/token",
                        "/api/v1/users/*/block"
                );
    }
}
