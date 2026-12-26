package com.nexachat.config;


import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.config.filter.SecurityHeadersFilter;
import com.nexachat.config.properties.SecurityProperties;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.config.MessageMonitorDenialFilter;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.auth.service.AuthSecurityErrorHandler;
import com.nexachat.auth.support.BcryptBoundedPasswordEncoder;
import com.nexachat.auth.config.JwtAuthFilter;
import com.nexachat.auth.config.JwtProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.bot.security.BotTokenAuthFilter;
import com.nexachat.social.controller.SocialSessionController;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.ExceptionTranslationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Stateless JWT security for the REST API (plan T13/T14, §13):
 * <ul>
 *   <li>CSRF disabled — token-in-header API, no cookie session to forge.</li>
 *   <li>permitAll: POST /auth/register|login|refresh, /actuator/health, /error;
 *       every other request requires a valid Bearer token.</li>
 *   <li>{@link JwtAuthFilter} runs before {@link UsernamePasswordAuthenticationFilter};
 *       failures are rendered by {@link AuthSecurityErrorHandler} as the standard
 *       error envelope (401 UNAUTHORIZED / TOKEN_EXPIRED / TOKEN_INVALID, 403 FORBIDDEN).</li>
 *   <li>bcrypt cost 10 ({@link #PASSWORD_ENCODER_COST}); owner-approved reduction
 *       from the original cost 12 to cut login latency, with rehash-on-login.</li>
 *   <li>CORS is an explicit per-environment allow-list; credentials are never
 *       enabled, so no origin can ride a logged-in browser session.</li>
 *   <li>Operator telemetry and non-health Actuator endpoints are restricted
 *       to the configured admin phones.</li>
 * </ul>
 */
@Configuration
@EnableWebSecurity
@EnableConfigurationProperties({JwtProperties.class, SecurityProperties.class, AdminProperties.class})
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final AuthSecurityErrorHandler securityErrorHandler;
    private final SecurityHeadersFilter securityHeadersFilter;
    private final RagStatsAuthorizationManager ragStatsAuthorizationManager;
    private final SecurityProperties securityProperties;
    private final AdminProperties adminProperties;
    private final BotTokenAuthFilter botTokenAuthFilter;
    private final ObjectMapper objectMapper;
    private final Environment environment;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter,
                          AuthSecurityErrorHandler securityErrorHandler,
                          SecurityHeadersFilter securityHeadersFilter,
                          RagStatsAuthorizationManager ragStatsAuthorizationManager,
                          SecurityProperties securityProperties,
                          AdminProperties adminProperties,
                          BotTokenAuthFilter botTokenAuthFilter,
                          ObjectMapper objectMapper,
                          Environment environment) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.securityErrorHandler = securityErrorHandler;
        this.securityHeadersFilter = securityHeadersFilter;
        this.ragStatsAuthorizationManager = ragStatsAuthorizationManager;
        this.securityProperties = securityProperties;
        this.adminProperties = adminProperties;
        this.botTokenAuthFilter = botTokenAuthFilter;
        this.objectMapper = objectMapper;
        this.environment = environment;
    }

    private boolean isSwaggerExposed() {
        if (environment.acceptsProfiles(Profiles.of("prod", "render"))) {
            return false;
        }
        return Boolean.parseBoolean(environment.getProperty("nexachat.swagger.enabled", "false"));
    }

    /**
     * Work factor for newly encoded passwords. Owner-approved on 2026-12-20:
     * lowered from 12 to 10 after the production performance audit measured
     * login p50 352 ms on Azure and 2.63 s on Render, dominated by bcrypt cost 12.
     * Cost 10 is about 4x faster and still meets OWASP guidance (work factor >= 10).
     *
     * <p>Rehash strategy: existing cost-10/cost-12 hashes keep verifying unchanged.
     * {@code AuthService.login} detects hashes whose embedded cost differs from
     * this value (Spring's {@code upgradeEncoding} only flags weaker hashes) and
     * re-encodes them at this cost on the next successful login, using a
     * conditional update so a concurrent password change is never overwritten.
     */
    public static final int PASSWORD_ENCODER_COST = 10;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BcryptBoundedPasswordEncoder(new BCryptPasswordEncoder(PASSWORD_ENCODER_COST));
    }

    /**
     * Bot API has its own isolated servlet filter; preventing Boot's implicit
     * filter auto-registration guarantees it only runs inside the ordered bot
     * chain (never as an unauthenticated global filter).
     */
    @Bean
    public FilterRegistrationBean<BotTokenAuthFilter> botTokenAuthFilterRegistration(
            BotTokenAuthFilter filter) {
        FilterRegistrationBean<BotTokenAuthFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    /**
     * Order 1: isolated {@code /api/v1/bot-api} chain authenticated only by
     * {@code X-NexaChat-Bot-Token} through {@link BotTokenAuthFilter}. No human
     * JWT parsing or human authorities are installed here.
     */
    @Bean
    @Order(1)
    public SecurityFilterChain botApiSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher(BotTokenAuthFilter.BOT_API_PREFIX,
                        BotTokenAuthFilter.BOT_API_PREFIX + "/**")
                .csrf(csrf -> csrf.disable())
                .cors(cors -> cors.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint((request, response, failure) ->
                                BotTokenAuthFilter.writeError(response, objectMapper,
                                        HttpServletResponse.SC_UNAUTHORIZED, "BOT_TOKEN_INVALID",
                                        "Bot token is not valid"))
                        .accessDeniedHandler((request, response, denied) ->
                                BotTokenAuthFilter.writeError(response, objectMapper,
                                        HttpServletResponse.SC_FORBIDDEN, "BOT_UNAVAILABLE",
                                        "Bot is unavailable")))
                .addFilterBefore(botTokenAuthFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(securityHeadersFilter, HeaderWriterFilter.class);
        return http.build();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain securityFilterChain(HttpSecurity http, AdminAuditService audit,
                                                   RateLimitService fallbackLimits,
                                                   ObjectProvider<QuotaStore> quotaStoreProvider,
                                                   ClientIpResolver resolver) throws Exception {
        QuotaStore quotaStore = quotaStoreProvider != null ? quotaStoreProvider.getIfAvailable() : null;
        MessageMonitorDenialFilter monitorDenialFilter = quotaStore != null
                ? new MessageMonitorDenialFilter(audit, quotaStore, resolver)
                : new MessageMonitorDenialFilter(audit, fallbackLimits, resolver);
        http
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    if (isSwaggerExposed()) {
                        auth.requestMatchers(HttpMethod.GET,
                                "/swagger-ui.html",
                                "/swagger-ui/**",
                                "/v3/api-docs",
                                "/v3/api-docs/**",
                                "/v3/api-docs.yaml").permitAll();
                    }
                    auth
                        // The exact Social logout action independently verifies the browser session proof.
                        .requestMatchers(SocialSessionController::isProtectedLogout).permitAll()
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/auth/register",
                                "/api/v1/auth/register/email-code",
                                "/api/v1/auth/register/email",
                                "/api/v1/auth/login",
                                "/api/v1/auth/refresh",
                                "/api/v1/auth/password-reset/request",
                                "/api/v1/auth/password-reset/confirm",
                                "/api/v1/account-deletion/request",
                                "/api/v1/account-deletion/confirm",
                                "/api/v1/auth/google",
                                "/api/v1/auth/google/nonce",
                                "/api/social/v1/session/login",
                                "/api/social/v1/session/register",
                                "/api/social/v1/session/register/email",
                                "/api/social/v1/session/google",
                                "/api/social/v1/session/refresh",
                                "/api/social/v1/session/restore").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/error").permitAll()
                        // Minimal anonymous release metadata (releaseSha/version/builtAt only)
                        // used by the Admin Ops/Release peer deployment checks.
                        .requestMatchers(HttpMethod.GET, "/api/v1/meta/runtime").permitAll()
                        // Public RFC 8058 one-click email unsubscribe endpoint;
                        // authorization is a signed HMAC-SHA256 token verified in-controller.
                        .requestMatchers(HttpMethod.GET, "/api/v1/mail/unsubscribe").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/mail/unsubscribe").permitAll()
                        // The Social bootstrap is anonymous by design: the page
                        // must learn whether the surface is enabled before it
                        // offers login. It projects flags and published copy
                        // only, never credentials or drafts.
                        .requestMatchers(HttpMethod.GET, "/api/social/v1/config").permitAll()
                        // Release webhook authenticated in-controller with fail-closed
                        // HMAC-SHA256 + timestamp replay verification (503 when unconfigured).
                        .requestMatchers(HttpMethod.POST, "/api/v1/internal/app-update/publish").permitAll()
                        // WS handshake stays unauthenticated at HTTP level: the
                        // JWT travels in the STOMP CONNECT header and is checked
                        // by StompAuthChannelInterceptor, never by this filter
                        // chain (plan §11.1/§13 — no token-in-URL).
                        .requestMatchers("/ws", "/ws/**").permitAll()
                        // The admin console requires a staff ROLE_* authority;
                        // the JwtAuthFilter carries it from the users.role
                        // column so a demotion applies on the next request.
                        // Matrix: all four staff roles may read (GET); only
                        // ADMIN/MODERATOR may write, except the explicit
                        // self-service MFA/step-up routes (all staff) and the
                        // two low-risk SUPPORT actions (alert note, revoke
                        // sessions of plain users — target role re-checked in
                        // AdminUserService). Finer ADMIN/MODERATOR/AUDITOR/
                        // SUPPORT splits and live actor checks are enforced in
                        // the admin services; anything else fails closed.
                        .requestMatchers(HttpMethod.GET, "/api/v1/admin/**")
                            .hasAnyRole("ADMIN", "MODERATOR", "AUDITOR", "SUPPORT")
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/admin/step-up",
                                "/api/v1/admin/step-up/**",
                                "/api/v1/admin/mfa/**")
                            .hasAnyRole("ADMIN", "MODERATOR", "AUDITOR", "SUPPORT")
                        // Staff self-service passkey revocation (password re-checked in the service).
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/admin/mfa/passkeys/*")
                            .hasAnyRole("ADMIN", "MODERATOR", "AUDITOR", "SUPPORT")
                        .requestMatchers(HttpMethod.POST,
                                "/api/v1/admin/alerts/*/notes",
                                "/api/v1/admin/users/*/revoke-sessions")
                            .hasAnyRole("ADMIN", "MODERATOR", "SUPPORT")
                        .requestMatchers("/api/v1/admin/**")
                            .hasAnyRole("ADMIN", "MODERATOR")
                        // Aggregate RAG counters and actuator endpoints are
                        // operator telemetry, not user data: only a staff
                        // role with an allow-listed phone/email may read them.
                        .requestMatchers("/api/v1/rag/stats").access(ragStatsAuthorizationManager)
                        .requestMatchers("/actuator/**").access(ragStatsAuthorizationManager)
                        .anyRequest().authenticated();
                })
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(securityErrorHandler)
                        .accessDeniedHandler(securityErrorHandler))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
                // Observe the translated HTTP status while the authenticated principal is still available.
                .addFilterBefore(monitorDenialFilter, ExceptionTranslationFilter.class)
                // After HeaderWriterFilter so the auth-only no-store policy can
                // override the global cache header for credential responses.
                .addFilterAfter(securityHeadersFilter, HeaderWriterFilter.class);
        return http.build();
    }

    /**
     * CORS is available only on the two public web account-deletion routes.
     * Their origin allow-list comes from {@code nexachat.security.cors-allowed-origins}
     * (env {@code NEXACHAT_CORS_ALLOWED_ORIGINS}, comma-separated). Other API
     * routes, including the public password-reset routes, do not enable browser CORS.
     *
     * <p>Credentials are never enabled and the wildcard origin is rejected at
     * startup: a browser could otherwise replay a logged-in session from any
     * site.
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        List<String> allowedOrigins = securityProperties.corsAllowedOrigins();
        if (allowedOrigins.contains("*")) {
            throw new IllegalStateException(
                    "nexachat.security.cors-allowed-origins must list exact origins; '*' is not allowed");
        }

        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(allowedOrigins);
        config.setAllowedMethods(List.of("GET", "POST", "PATCH", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        // Retry-After rides the 429 responses the rate limiter emits; without
        // exposing it here the admin console cannot read the backoff hint.
        config.setExposedHeaders(List.of("Authorization", "Retry-After"));
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/account-deletion/request", config);
        source.registerCorsConfiguration("/api/v1/account-deletion/confirm", config);

        // The admin web console lives on its own origin (dev :5173, deployed
        // domain configured per environment). Its allow-list is deliberately
        // separate from the public web origins, and it additionally needs the
        // session-issue routes so the login form can cross origins, plus the
        // logout route so the console can revoke its refresh token on sign-out.
        List<String> adminOrigins = adminProperties.allowedOrigins();
        if (adminOrigins.contains("*")) {
            throw new IllegalStateException(
                    "nexachat.admin.allowed-origins must list exact origins; '*' is not allowed");
        }
        if (!adminOrigins.isEmpty()) {
            CorsConfiguration adminConfig = new CorsConfiguration();
            adminConfig.setAllowedOrigins(adminOrigins);
            adminConfig.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
            adminConfig.setAllowedHeaders(List.of("*"));
            adminConfig.setExposedHeaders(List.of("Authorization", "Retry-After"));
            adminConfig.setAllowCredentials(false);
            adminConfig.setMaxAge(3600L);
            source.registerCorsConfiguration("/api/v1/admin/**", adminConfig);
            CorsConfiguration adminSession = new CorsConfiguration(adminConfig);
            adminSession.setAllowCredentials(true);
            adminSession.setAllowedMethods(List.of("POST", "OPTIONS"));
            source.registerCorsConfiguration("/api/v1/auth/login", adminSession);
            source.registerCorsConfiguration("/api/v1/auth/refresh", adminSession);
            source.registerCorsConfiguration("/api/v1/auth/logout", adminSession);
        }
        return source;
    }
}
