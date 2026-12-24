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
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.Import;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = ActuatorMetricsProbeController.class)
@Import(SecurityConfig.class)
class ActuatorAuthorizationTest {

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

    @BeforeEach
    void configureTestDoubles() throws Exception {
        passThrough(jwtAuthFilter);
        passThrough(securityHeadersFilter);
        doAnswer(invocation -> {
            ((HttpServletResponse) invocation.getArgument(1)).setStatus(HttpServletResponse.SC_FORBIDDEN);
            return null;
        }).when(securityErrorHandler).handle(any(), any(), any());
    }

    @Test
    void actuatorMetricsUsesTheAdminPhoneAuthorizationManager() throws Exception {
        when(adminAuthorizationManager.authorize(any(), any())).thenReturn(new AuthorizationDecision(false));
        Authentication user = authenticationFor(new UUID(1L, 1L));

        mockMvc.perform(get("/actuator/metrics").with(authentication(user)))
                .andExpect(status().isForbidden());

        verify(adminAuthorizationManager).authorize(any(), any());
    }

    @Test
    void actuatorMetricsAllowsTheConfiguredAdminDecision() throws Exception {
        when(adminAuthorizationManager.authorize(any(), any())).thenReturn(new AuthorizationDecision(true));

        mockMvc.perform(get("/actuator/metrics").with(authentication(authenticationFor(new UUID(2L, 2L)))))
                .andExpect(status().isOk());

        verify(adminAuthorizationManager).authorize(any(), any());
    }

    private static Authentication authenticationFor(UUID userId) {
        return UsernamePasswordAuthenticationToken.authenticated(
                new JwtPrincipal(userId), null, AuthorityUtils.NO_AUTHORITIES);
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
