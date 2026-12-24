package com.nexachat.config;


import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.config.filter.SecurityHeadersFilter;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.auth.service.AuthSecurityErrorHandler;
import com.nexachat.auth.config.JwtAuthFilter;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.bot.security.BotTokenAuthFilter;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.social.service.SocialSettingsService;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.core.properties.SwaggerUiConfigProperties;
import org.springdoc.core.properties.SwaggerUiOAuthProperties;
import org.springdoc.webmvc.core.configuration.MultipleOpenApiSupportConfiguration;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springdoc.webmvc.ui.SwaggerConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Verifies Swagger/OpenAPI routes remain unexposed and fail closed under {@code prod}:
 * unauthenticated calls receive 401 and even authenticated callers receive 404 (no endpoints
 * registered).
 */
@WebMvcTest(controllers = ActuatorMetricsProbeController.class)
@ActiveProfiles("prod")
@Import({SecurityConfig.class, OpenApiConfig.class, ProductionSwaggerGuard.class})
@ImportAutoConfiguration({
        SpringDocConfiguration.class,
        SpringDocWebMvcConfiguration.class,
        MultipleOpenApiSupportConfiguration.class,
        SwaggerConfig.class,
        SpringDocConfigProperties.class,
        SwaggerUiConfigProperties.class,
        SwaggerUiOAuthProperties.class
})
@TestPropertySource(properties = {
        "nexachat.swagger.enabled=false",
        "springdoc.api-docs.enabled=false",
        "springdoc.swagger-ui.enabled=false"
})
class SwaggerProdBlockedTest {

    @Autowired
    private MockMvc mockMvc;
    @MockitoBean
    private RagStatsAuthorizationManager adminAuthorizationManager;
    @MockitoBean
    private BotTokenAuthFilter botTokenAuthFilter;
    @MockitoBean
    private JwtAuthFilter jwtAuthFilter;
    @MockitoBean
    private SecurityHeadersFilter securityHeadersFilter;
    @MockitoBean
    private AuthSecurityErrorHandler securityErrorHandler;
    @MockitoBean
    private RateLimitService rateLimitService;
    @MockitoBean
    private ClientIpResolver clientIpResolver;
    @MockitoBean
    private AdminAuditService auditService;
    @MockitoBean
    private SocialSettingsService socialSettingsService;

    @Test
    void openApiAndSwaggerUiRejectRequestsInProd() throws Exception {
        passThrough(jwtAuthFilter);
        passThrough(securityHeadersFilter);
        doAnswer(invocation -> {
            ((HttpServletResponse) invocation.getArgument(1))
                    .setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return null;
        }).when(securityErrorHandler).commence(any(), any(), any());
        doAnswer(invocation -> {
            ((HttpServletResponse) invocation.getArgument(1))
                    .setStatus(HttpServletResponse.SC_FORBIDDEN);
            return null;
        }).when(securityErrorHandler).handle(any(), any(), any());

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/swagger-ui.html"))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isUnauthorized());

        Authentication user = UsernamePasswordAuthenticationToken.authenticated(
                new JwtPrincipal(new UUID(1L, 1L)), null, AuthorityUtils.NO_AUTHORITIES);
        mockMvc.perform(get("/v3/api-docs").with(authentication(user)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/swagger-ui/index.html").with(authentication(user)))
                .andExpect(status().isNotFound());
    }

    private static void passThrough(Filter filter) throws Exception {
        doAnswer(invocation -> {
            ServletRequest request = invocation.getArgument(0);
            ServletResponse response = invocation.getArgument(1);
            FilterChain chain = invocation.getArgument(2);
            chain.doFilter(request, response);
            return null;
        }).when(filter).doFilter(any(), any(), any());
    }
}
