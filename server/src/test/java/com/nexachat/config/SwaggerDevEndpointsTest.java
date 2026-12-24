package com.nexachat.config;


import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.config.filter.SecurityHeadersFilter;
import com.nexachat.admin.service.AdminAuditService;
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
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Verifies OpenAPI docs and Swagger UI are served in non-production environments when enabled. */
@WebMvcTest(controllers = SwaggerDevEndpointsTest.SwaggerProbeController.class)
@Import({SecurityConfig.class, OpenApiConfig.class, SwaggerDevEndpointsTest.SwaggerProbeController.class})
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
        "nexachat.swagger.enabled=true",
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=true",
        "springdoc.swagger-ui.path=/swagger-ui.html"
})
class SwaggerDevEndpointsTest {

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

    @RestController
    static class SwaggerProbeController {
        @GetMapping("/api/v1/probe/me")
        public String me(@AuthenticationPrincipal JwtPrincipal principal) {
            return "ok";
        }
    }

    @Test
    void openApiJsonAndSwaggerUiAreAccessibleAndHideJwtPrincipal() throws Exception {
        passThrough(jwtAuthFilter);
        passThrough(securityHeadersFilter);

        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("NexaChat API"))
                .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
                .andExpect(jsonPath("$.paths['/api/v1/probe/me'].get.parameters").doesNotExist());

        mockMvc.perform(get("/swagger-ui.html"))
                .andExpect(status().is3xxRedirection());

        mockMvc.perform(get("/swagger-ui/index.html"))
                .andExpect(status().isOk());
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
