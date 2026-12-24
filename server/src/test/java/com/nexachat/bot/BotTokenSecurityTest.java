package com.nexachat.bot;


import com.nexachat.bot.service.BotTokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.bot.security.BotPrincipal;
import com.nexachat.bot.security.BotTokenAuthFilter;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.filter.SecurityHeadersFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Bot API credential isolation evidence: header-only admission, generic
 * invalid-token responses, isolated non-human principal, no-store headers on
 * both bot-sensitive prefixes, and current credential generation propagation.
 */
class BotTokenSecurityTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final BotTokenService tokenService = mock(BotTokenService.class);
    private final BotTokenAuthFilter filter = new BotTokenAuthFilter(tokenService, objectMapper);

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private static MockHttpServletRequest botRequest(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent("{}".getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private static FilterChain counting(AtomicInteger calls) {
        return (ServletRequest request, ServletResponse response) -> calls.incrementAndGet();
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return objectMapper.readTree(response.getContentAsByteArray());
    }

    // ------------------------------------------------------ filter admission

    @Test
    void validHeaderAdmitsIsolatedBotPrincipalWithCurrentGeneration() throws Exception {
        UUID botId = UUID.randomUUID();
        when(tokenService.checkCurrentCredential("valid-token"))
                .thenReturn(BotTokenService.CredentialCheck.admitted(botId, 7));
        MockHttpServletRequest request = botRequest("/api/v1/bot-api/getMe");
        request.addHeader(BotTokenAuthFilter.HEADER, "valid-token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();

        filter.doFilter(request, response, counting(calls));

        assertThat(calls).hasValue(1);
        verify(tokenService).checkCurrentCredential("valid-token");
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        assertThat(authentication.getPrincipal()).isEqualTo(new BotPrincipal(botId, 7));
        assertThat(authentication.getPrincipal()).isNotInstanceOf(JwtPrincipal.class);
        assertThat(authentication.getAuthorities()).isEmpty();
    }

    @Test
    void missingAndInvalidTokensShareGeneric401AndNeverReachController() throws Exception {
        when(tokenService.checkCurrentCredential("invalid-token"))
                .thenReturn(BotTokenService.CredentialCheck.invalid());

        MockHttpServletRequest missing = botRequest("/api/v1/bot-api/getMe");
        MockHttpServletResponse missingResponse = new MockHttpServletResponse();
        AtomicInteger missingCalls = new AtomicInteger();
        filter.doFilter(missing, missingResponse, counting(missingCalls));
        assertThat(missingCalls).hasValue(0);
        assertThat(missingResponse.getStatus()).isEqualTo(401);
        assertThat(missingResponse.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
        JsonNode missingBody = body(missingResponse);
        assertThat(missingBody.get("ok").asBoolean()).isFalse();
        assertThat(missingBody.get("error_code").asInt()).isEqualTo(401);
        assertThat(missingBody.get("code").asText()).isEqualTo("BOT_TOKEN_INVALID");
        verifyNoInteractions(tokenService);

        MockHttpServletRequest invalid = botRequest("/api/v1/bot-api/getMe");
        invalid.addHeader(BotTokenAuthFilter.HEADER, "invalid-token");
        MockHttpServletResponse invalidResponse = new MockHttpServletResponse();
        AtomicInteger invalidCalls = new AtomicInteger();
        filter.doFilter(invalid, invalidResponse, counting(invalidCalls));
        assertThat(invalidCalls).hasValue(0);
        assertThat(invalidResponse.getStatus()).isEqualTo(401);
        assertThat(body(invalidResponse)).isEqualTo(missingBody);
        assertThat(missingResponse.getContentAsString()).doesNotContain("invalid-token");
    }

    @Test
    void authorizationQueryDuplicateAndOversizedHeadersAreRejectedBeforeLookup() throws Exception {
        UUID botId = UUID.randomUUID();
        when(tokenService.checkCurrentCredential("valid-token"))
                .thenReturn(BotTokenService.CredentialCheck.admitted(botId, 1));

        MockHttpServletRequest authorization = botRequest("/api/v1/bot-api/getMe");
        authorization.addHeader(HttpHeaders.AUTHORIZATION, "Bearer human.jwt.token");
        authorization.addHeader(BotTokenAuthFilter.HEADER, "valid-token");
        MockHttpServletResponse authorizationResponse = new MockHttpServletResponse();
        AtomicInteger authorizationCalls = new AtomicInteger();
        filter.doFilter(authorization, authorizationResponse, counting(authorizationCalls));
        assertThat(authorizationCalls).hasValue(0);
        assertThat(authorizationResponse.getStatus()).isEqualTo(401);

        MockHttpServletRequest query = new MockHttpServletRequest("POST", "/api/v1/bot-api/getMe");
        query.setQueryString("token=valid-token");
        query.addHeader(BotTokenAuthFilter.HEADER, "valid-token");
        MockHttpServletResponse queryResponse = new MockHttpServletResponse();
        AtomicInteger queryCalls = new AtomicInteger();
        filter.doFilter(query, queryResponse, counting(queryCalls));
        assertThat(queryCalls).hasValue(0);
        assertThat(queryResponse.getStatus()).isEqualTo(401);

        MockHttpServletRequest duplicate = botRequest("/api/v1/bot-api/getMe");
        duplicate.addHeader(BotTokenAuthFilter.HEADER, "valid-token");
        duplicate.addHeader(BotTokenAuthFilter.HEADER, "other-token");
        MockHttpServletResponse duplicateResponse = new MockHttpServletResponse();
        AtomicInteger duplicateCalls = new AtomicInteger();
        filter.doFilter(duplicate, duplicateResponse, counting(duplicateCalls));
        assertThat(duplicateCalls).hasValue(0);
        assertThat(duplicateResponse.getStatus()).isEqualTo(401);

        MockHttpServletRequest oversized = botRequest("/api/v1/bot-api/getMe");
        oversized.addHeader(BotTokenAuthFilter.HEADER, "a".repeat(257));
        MockHttpServletResponse oversizedResponse = new MockHttpServletResponse();
        AtomicInteger oversizedCalls = new AtomicInteger();
        filter.doFilter(oversized, oversizedResponse, counting(oversizedCalls));
        assertThat(oversizedCalls).hasValue(0);
        assertThat(oversizedResponse.getStatus()).isEqualTo(401);

        verify(tokenService, never()).checkCurrentCredential("valid-token");
        verify(tokenService, never()).checkCurrentCredential("other-token");
    }

    @Test
    void unavailableBotReturns403WithoutReachingController() throws Exception {
        when(tokenService.checkCurrentCredential("disabled-token"))
                .thenReturn(BotTokenService.CredentialCheck.unavailableBot());
        MockHttpServletRequest request = botRequest("/api/v1/bot-api/getMe");
        request.addHeader(BotTokenAuthFilter.HEADER, "disabled-token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicInteger calls = new AtomicInteger();

        filter.doFilter(request, response, counting(calls));

        assertThat(calls).hasValue(0);
        assertThat(response.getStatus()).isEqualTo(403);
        JsonNode body = body(response);
        assertThat(body.get("ok").asBoolean()).isFalse();
        assertThat(body.get("error_code").asInt()).isEqualTo(403);
        assertThat(body.get("code").asText()).isEqualTo("BOT_UNAVAILABLE");
    }

    @Test
    void filterSkipsHumanRoutesAndEnforcesBotBodyBudgetsBeforeParsing() throws Exception {
        UUID botId = UUID.randomUUID();
        when(tokenService.checkCurrentCredential("valid-token"))
                .thenReturn(BotTokenService.CredentialCheck.admitted(botId, 1));

        MockHttpServletRequest humanRequest = new MockHttpServletRequest("GET", "/api/v1/users/me");
        MockHttpServletResponse humanResponse = new MockHttpServletResponse();
        AtomicInteger humanCalls = new AtomicInteger();
        filter.doFilter(humanRequest, humanResponse, counting(humanCalls));
        assertThat(humanCalls).hasValue(1);
        verifyNoInteractions(tokenService);

        MockHttpServletRequest largeGetMe = botRequest("/api/v1/bot-api/getMe");
        largeGetMe.setContent(new byte[BotOwnerDtos.MAX_GENERAL_BODY_BYTES + 1]);
        largeGetMe.addHeader(BotTokenAuthFilter.HEADER, "valid-token");
        MockHttpServletResponse largeGetMeResponse = new MockHttpServletResponse();
        AtomicInteger largeGetMeCalls = new AtomicInteger();
        filter.doFilter(largeGetMe, largeGetMeResponse, counting(largeGetMeCalls));
        assertThat(largeGetMeCalls).hasValue(0);
        assertThat(largeGetMeResponse.getStatus()).isEqualTo(413);
        assertThat(body(largeGetMeResponse).get("code").asText()).isEqualTo("PAYLOAD_TOO_LARGE");

        MockHttpServletRequest commandRequest = botRequest("/api/v1/bot-api/setMyCommands");
        commandRequest.setContent(new byte[BotOwnerDtos.MAX_GENERAL_BODY_BYTES + 1]);
        commandRequest.addHeader(BotTokenAuthFilter.HEADER, "valid-token");
        MockHttpServletResponse commandResponse = new MockHttpServletResponse();
        AtomicInteger commandCalls = new AtomicInteger();
        filter.doFilter(commandRequest, commandResponse, counting(commandCalls));
        assertThat(commandCalls).hasValue(1);

        MockHttpServletRequest overCommand = botRequest("/api/v1/bot-api/setMyCommands");
        overCommand.setContent(new byte[BotOwnerDtos.MAX_COMMAND_BODY_BYTES + 1]);
        overCommand.addHeader(BotTokenAuthFilter.HEADER, "valid-token");
        MockHttpServletResponse overCommandResponse = new MockHttpServletResponse();
        AtomicInteger overCommandCalls = new AtomicInteger();
        filter.doFilter(overCommand, overCommandResponse, counting(overCommandCalls));
        assertThat(overCommandCalls).hasValue(0);
        assertThat(overCommandResponse.getStatus()).isEqualTo(413);
    }

    // ------------------------------------------------- current digest evidence

    @Test
    void oldCredentialDigestDoesNotMatchAfterRotation() {
        BotTokenService real = new BotTokenService(mock(JdbcTemplate.class));
        UUID botId = UUID.randomUUID();
        BotTokenService.IssuedToken oldToken = real.generate(botId);
        BotTokenService.IssuedToken rotated = real.generate(botId);
        assertThat(real.matches(rotated.digest(), rotated.rawToken())).isTrue();
        assertThat(real.matches(rotated.digest(), oldToken.rawToken())).isFalse();
        assertThat(real.matches(oldToken.digest(), rotated.rawToken())).isFalse();
        assertThat(oldToken.digest()).hasSize(32);
        assertThat(oldToken.rawToken()).startsWith("nxb_" + botId + ".");
    }

    // ------------------------------------------------------- no-store headers

    @Test
    void securityHeadersPinNoStoreOnBothBotPrefixesSuccessAndError() throws Exception {
        SecurityHeadersFilter headers = new SecurityHeadersFilter();
        for (String path : new String[]{
                "/api/v1/bots/me",
                "/api/v1/bots/me/",
                "/api/v1/bots/me/" + UUID.randomUUID() + "/token/rotate",
                "/api/v1/bot-api",
                "/api/v1/bot-api/getMe",
                "/api/v1/auth/login"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
            MockHttpServletResponse response = new MockHttpServletResponse();
            headers.doFilter(request, response, (req, res) -> {
                ((MockHttpServletResponse) res).setStatus(400);
                res.getWriter().write("{\"error\":{\"code\":\"VALIDATION_FAILED\"}}");
            });
            assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).as(path).isEqualTo("no-store");
            assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY");
            assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
        }

        for (String path : new String[]{"/api/v1/bots", "/api/v1/users/me",
                "/api/v1/conversations/x/bots", "/api/v1/bots/meow"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
            MockHttpServletResponse response = new MockHttpServletResponse();
            headers.doFilter(request, response, (req, res) -> ((MockHttpServletResponse) res).setStatus(200));
            assertThat(response.getHeader(HttpHeaders.CACHE_CONTROL)).as(path).isNull();
        }

        MockHttpServletRequest contextPath = new MockHttpServletRequest("POST", "/app/api/v1/bot-api/getMe");
        contextPath.setContextPath("/app");
        MockHttpServletResponse contextResponse = new MockHttpServletResponse();
        headers.doFilter(contextPath, contextResponse, (req, res) -> { });
        assertThat(contextResponse.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
    }
}
