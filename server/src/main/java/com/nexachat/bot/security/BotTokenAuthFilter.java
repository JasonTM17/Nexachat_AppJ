package com.nexachat.bot.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.bot.service.BotTokenService;
import com.nexachat.bot.dto.BotOwnerDtos;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Isolated {@code X-NexaChat-Bot-Token}-only admission for
 * {@code /api/v1/bot-api}. Authorization headers, query credentials and
 * duplicate headers are rejected; token validity is checked against the fresh
 * database digest/generation/owner state on every request (no cache). The
 * filter is used only by the {@code @Order(1)} bot security chain — servlet
 * auto-registration is disabled in {@code SecurityConfig}.
 */
@Component
public class BotTokenAuthFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-NexaChat-Bot-Token";
    public static final String BOT_API_PREFIX = "/api/v1/bot-api";
    public static final String SET_MY_COMMANDS_PATH = BOT_API_PREFIX + "/setMyCommands";

    private static final Set<String> QUERY_CREDENTIAL_KEYS =
            Set.of("token", "access_token", "bot_token", "api_token", "secret_token");

    private final BotTokenService tokenService;
    private final ObjectMapper objectMapper;

    public BotTokenAuthFilter(BotTokenService tokenService, ObjectMapper objectMapper) {
        this.tokenService = tokenService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        String path = path(request);
        return !(path.equals(BOT_API_PREFIX) || path.startsWith(BOT_API_PREFIX + "/"));
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {
        if (request.getHeader(HttpHeaders.AUTHORIZATION) != null
                || hasQueryCredential(request.getQueryString())) {
            writeError(response, objectMapper, HttpServletResponse.SC_UNAUTHORIZED,
                    "BOT_TOKEN_INVALID", "Bot token is not valid");
            return;
        }
        List<String> values = Collections.list(request.getHeaders(HEADER));
        if (values.size() != 1) {
            writeError(response, objectMapper, HttpServletResponse.SC_UNAUTHORIZED,
                    "BOT_TOKEN_INVALID", "Bot token is not valid");
            return;
        }
        String rawToken = values.getFirst();
        if (rawToken == null || rawToken.isBlank() || rawToken.length() > 256
                || !rawToken.equals(rawToken.trim())) {
            writeError(response, objectMapper, HttpServletResponse.SC_UNAUTHORIZED,
                    "BOT_TOKEN_INVALID", "Bot token is not valid");
            return;
        }
        BotTokenService.CredentialCheck check = tokenService.checkCurrentCredential(rawToken);
        if (check.valid()) {
            BotPrincipal principal = new BotPrincipal(check.botId(), check.credentialGeneration());
            var authentication = new UsernamePasswordAuthenticationToken(principal, null, List.of());
            SecurityContextHolder.getContext().setAuthentication(authentication);

            int maxBodyBytes = path(request).equals(SET_MY_COMMANDS_PATH)
                    ? BotOwnerDtos.MAX_COMMAND_BODY_BYTES
                    : BotOwnerDtos.MAX_GENERAL_BODY_BYTES;
            if (request.getContentLengthLong() > maxBodyBytes) {
                writeError(response, objectMapper, HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE,
                        "PAYLOAD_TOO_LARGE", "Request body exceeds the maximum allowed size");
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }
        if (check.unavailable()) {
            writeError(response, objectMapper, HttpServletResponse.SC_FORBIDDEN,
                    "BOT_UNAVAILABLE", "Bot is unavailable");
            return;
        }
        writeError(response, objectMapper, HttpServletResponse.SC_UNAUTHORIZED,
                "BOT_TOKEN_INVALID", "Bot token is not valid");
    }

    public static void writeError(HttpServletResponse response, ObjectMapper objectMapper,
                                  int status, String code, String description) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error_code", status);
        body.put("code", code);
        body.put("description", description);
        objectMapper.writeValue(response.getWriter(), body);
    }

    private static boolean hasQueryCredential(String queryString) {
        if (queryString == null || queryString.isBlank()) {
            return false;
        }
        for (String pair : queryString.split("&")) {
            int equals = pair.indexOf('=');
            String key = (equals < 0 ? pair : pair.substring(0, equals)).toLowerCase(Locale.ROOT);
            if (QUERY_CREDENTIAL_KEYS.contains(key)) {
                return true;
            }
        }
        return false;
    }

    private static String path(HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path == null) {
            return "";
        }
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        return path;
    }
}
