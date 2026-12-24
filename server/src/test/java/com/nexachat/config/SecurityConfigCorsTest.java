package com.nexachat.config;


import com.nexachat.config.properties.SecurityProperties;
import com.nexachat.admin.config.AdminProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CORS exposure contract of {@link SecurityConfig}: the admin console reads
 * the {@code Retry-After} header off 429 responses, so both the admin
 * registration and the public account-deletion registration must expose it
 * alongside {@code Authorization}.
 */
class SecurityConfigCorsTest {

    private static final String ADMIN_ORIGIN = "https://admin.nexachat.test";
    private static final String PUBLIC_ORIGIN = "https://app.example.com";

    private CorsConfigurationSource newSource() {
        SecurityProperties securityProperties = new SecurityProperties(
                List.of(PUBLIC_ORIGIN), List.of(), List.of(), "X-Forwarded-For");
        AdminProperties adminProperties = new AdminProperties(List.of(ADMIN_ORIGIN), null, null, null);
        SecurityConfig config = new SecurityConfig(
                null, null, null, null, securityProperties, adminProperties, null, null, null);
        return config.corsConfigurationSource();
    }

    private static CorsConfiguration corsFor(CorsConfigurationSource source, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setServletPath(path);
        return source.getCorsConfiguration(request);
    }

    @Test
    void adminRoutesExposeRetryAfterForRateLimitHints() {
        CorsConfigurationSource source = newSource();
        for (String path : new String[]{
                "/api/v1/admin/me",
                "/api/v1/admin/overview",
                "/api/v1/auth/login",
                "/api/v1/auth/refresh",
                "/api/v1/auth/logout",
        }) {
            CorsConfiguration config = corsFor(source, path);
            assertThat(config).as("CORS config for %s", path).isNotNull();
            assertThat(config.getExposedHeaders())
                    .as("exposed headers for %s", path)
                    .containsExactly("Authorization", "Retry-After");
        }
    }

    @Test
    void publicAccountDeletionRoutesExposeRetryAfter() {
        CorsConfigurationSource source = newSource();
        for (String path : new String[]{
                "/api/v1/account-deletion/request",
                "/api/v1/account-deletion/confirm",
        }) {
            CorsConfiguration config = corsFor(source, path);
            assertThat(config).as("CORS config for %s", path).isNotNull();
            assertThat(config.getExposedHeaders())
                    .as("exposed headers for %s", path)
                    .containsExactly("Authorization", "Retry-After");
        }
    }

    @Test
    void adminRegistrationStillKeepsItsOwnOriginAllowList() {
        CorsConfiguration admin = corsFor(newSource(), "/api/v1/admin/me");
        assertThat(admin.getAllowedOrigins()).containsExactly(ADMIN_ORIGIN);
        assertThat(admin.getAllowCredentials()).isFalse();
        CorsConfiguration other = corsFor(newSource(), "/api/v1/auth/login");
        assertThat(other.getAllowedOrigins()).containsExactly(ADMIN_ORIGIN);
        assertThat(other.getAllowCredentials()).isTrue();
        assertThat(other.checkOrigin(PUBLIC_ORIGIN)).isNull();
    }
}
