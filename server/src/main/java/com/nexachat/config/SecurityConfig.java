package com.nexachat.config;

import com.nexachat.admin.AdminProperties;
import com.nexachat.auth.AuthSecurityErrorHandler;
import com.nexachat.auth.BcryptBoundedPasswordEncoder;
import com.nexachat.auth.JwtAuthFilter;
import com.nexachat.auth.JwtProperties;
import com.nexachat.bot.security.BotTokenAuthFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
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
 *   <li>bcrypt cost 12 (FR/NFR-3: ≥10, spec requires 12).</li>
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

    public SecurityConfig(JwtAuthFilter jwtAuthFilter,
                          AuthSecurityErrorHandler securityErrorHandler,
                          SecurityHeadersFilter securityHeadersFilter,
                          RagStatsAuthorizationManager ragStatsAuthorizationManager,
                          SecurityProperties securityProperties,
                          AdminProperties adminProperties,
                          BotTokenAuthFilter botTokenAuthFilter,
                          ObjectMapper objectMapper) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.securityErrorHandler = securityErrorHandler;
        this.securityHeadersFilter = securityHeadersFilter;
        this.ragStatsAuthorizationManager = ragStatsAuthorizationManager;
        this.securityProperties = securityProperties;
        this.adminProperties = adminProperties;
        this.botTokenAuthFilter = botTokenAuthFilter;
        this.objectMapper = objectMapper;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BcryptBoundedPasswordEncoder(new BCryptPasswordEncoder(12));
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
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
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
                                "/api/v1/auth/google/nonce").permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/error").permitAll()
                        // WS handshake stays unauthenticated at HTTP level: the
                        // JWT travels in the STOMP CONNECT header and is checked
                        // by StompAuthChannelInterceptor, never by this filter
                        // chain (plan §11.1/§13 — no token-in-URL).
                        .requestMatchers("/ws", "/ws/**").permitAll()
                        // The admin console requires a staff ROLE_* authority;
                        // the JwtAuthFilter carries it from the users.role
                        // column so a demotion applies on the next request.
                        // Finer ADMIN-vs-MODERATOR splits are enforced inside
                        // the admin services; anything reaching here without a
                        // staff role fails closed.
                        .requestMatchers("/api/v1/admin/**").hasAnyRole("ADMIN", "MODERATOR")
                        // Aggregate RAG counters are operator telemetry, not
                        // user data: only the configured admin phones may read.
                        .requestMatchers("/api/v1/rag/stats").access(ragStatsAuthorizationManager)
                        .requestMatchers("/actuator/**").access(ragStatsAuthorizationManager)
                        .anyRequest().authenticated())
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(securityErrorHandler)
                        .accessDeniedHandler(securityErrorHandler))
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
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
        config.setExposedHeaders(List.of("Authorization"));
        config.setAllowCredentials(false);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/account-deletion/request", config);
        source.registerCorsConfiguration("/api/v1/account-deletion/confirm", config);

        // The admin web console lives on its own origin (dev :5173, deployed
        // domain configured per environment). Its allow-list is deliberately
        // separate from the public web origins, and it additionally needs the
        // session-issue routes so the login form can cross origins.
        List<String> adminOrigins = adminProperties.allowedOrigins();
        if (adminOrigins.contains("*")) {
            throw new IllegalStateException(
                    "nexachat.admin.allowed-origins must list exact origins; '*' is not allowed");
        }
        if (!adminOrigins.isEmpty()) {
            CorsConfiguration adminConfig = new CorsConfiguration();
            adminConfig.setAllowedOrigins(adminOrigins);
            adminConfig.setAllowedMethods(List.of("GET", "POST", "PATCH", "DELETE", "OPTIONS"));
            adminConfig.setAllowedHeaders(List.of("*"));
            adminConfig.setExposedHeaders(List.of("Authorization"));
            adminConfig.setAllowCredentials(false);
            adminConfig.setMaxAge(3600L);
            source.registerCorsConfiguration("/api/v1/admin/**", adminConfig);
            source.registerCorsConfiguration("/api/v1/auth/login", adminConfig);
            source.registerCorsConfiguration("/api/v1/auth/refresh", adminConfig);
        }
        return source;
    }
}
