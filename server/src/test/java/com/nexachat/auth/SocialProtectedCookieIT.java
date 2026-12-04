package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.user.UserRepository;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties = "nexachat.social.protected-cookie-issuance=true")
class SocialProtectedCookieIT extends SecurityITBase {

    private static final String SESSION_PATH = "/api/social/v1/session";
    private static final String CLIENT_HEADER = "X-NexaChat-Social-Client";
    private static final String MODE_HEADER = "X-NexaChat-Social-Session";
    private static final String PROTECTED_MODE = "protected";
    private static final String PROTECTED_COOKIE = "__Secure-nexachat_social_rt_v2";
    private static final String LEGACY_COOKIE = "nexachat_social_rt";

    private boolean webWasEnabled;

    @Autowired
    private UserRepository userRepository;

    @DynamicPropertySource
    static void replayKey(DynamicPropertyRegistry registry) {
        registry.add("nexachat.auth.refresh-replay.key", () -> Base64.getEncoder().encodeToString(new byte[32]));
    }

    @BeforeEach
    void enableSocialWeb() {
        webWasEnabled = Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT web_enabled FROM social_settings WHERE id = 1", Boolean.class));
        setSocialWebEnabled(true);
    }

    @AfterEach
    void restoreSocialWeb() {
        setSocialWebEnabled(webWasEnabled);
    }

    @Test
    void freshOptInIssuesSecureCookieAndOmitsRefreshCredential() throws Exception {
        String phone = "+84905552801";
        Registered nativeSession = register(phone);

        MvcResult result = mockMvc.perform(browserPost("/login", new Cookie(LEGACY_COOKIE, nativeSession.refreshToken()))
                        .header(MODE_HEADER, PROTECTED_MODE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(phone)))
                .andExpect(status().isOk()).andReturn();

        assertProtectedPayload(result, nativeSession.userId());
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE).size()).isEqualTo(2);
        assertProtectedCookie(result);
        assertExpiredCookie(result, LEGACY_COOKIE);
    }

    @Test
    void protectedRotationAndReplayNeverReturnRefreshCredentialInJson() throws Exception {
        BrowserSession session = signInProtected("+84905552802");
        long beforeRotation = refreshRowCount(session.userId());
        String key = UUID.randomUUID().toString();

        MvcResult rotated = mockMvc.perform(browserPost("/refresh", session.cookie())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk()).andReturn();
        MvcResult recovered = mockMvc.perform(browserPost("/refresh", session.cookie())
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk()).andReturn();

        JsonNode first = assertProtectedPayload(rotated, session.userId());
        JsonNode replay = assertProtectedPayload(recovered, session.userId());
        assertProtectedCookie(rotated);
        assertProtectedCookie(recovered);
        assertThat(first.equals(replay)).as("replay returns the original session payload").isTrue();
        String successor = sessionCookie(rotated, PROTECTED_COOKIE).getValue();
        assertThat(successor.equals(session.cookie().getValue())).as("refresh rotates the cookie").isFalse();
        assertThat(successor.equals(sessionCookie(recovered, PROTECTED_COOKIE).getValue()))
                .as("replay returns the original successor cookie").isTrue();
        assertThat(refreshRowCount(session.userId())).isEqualTo(beforeRotation + 1);
    }

    @Test
    void restorePrefersProtectedCookieWithoutIssuanceHeader() throws Exception {
        BrowserSession session = signInProtected("+84905552803");
        Registered other = register("+84905552804");

        MvcResult restored = mockMvc.perform(browserPost("/restore",
                        new Cookie(LEGACY_COOKIE, other.refreshToken()), session.cookie()))
                .andExpect(status().isOk()).andReturn();

        assertProtectedPayload(restored, session.userId());
        assertProtectedCookie(restored);
    }

    @Test
    void invalidProtectedCookieDoesNotUseAnAvailableLegacySession() throws Exception {
        Registered legacy = register("+84905552805");
        Cookie legacyCookie = new Cookie(LEGACY_COOKIE, legacy.refreshToken());
        Cookie invalid = new Cookie(PROTECTED_COOKIE, "invalid-fixture-credential");

        MvcResult restored = mockMvc.perform(browserPost("/restore", legacyCookie, invalid))
                .andExpect(status().isNoContent()).andReturn();

        assertExpiredCookie(restored, PROTECTED_COOKIE);
        assertExpiredCookie(restored, LEGACY_COOKIE);
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", legacy.refreshToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").isString());
    }

    @Test
    void protectedCookieRejectsBodyCredentialAndRequiresBrowserMarker() throws Exception {
        BrowserSession session = signInProtected("+84905552806");
        Registered legacy = register("+84905552807");

        mockMvc.perform(browserPost("/refresh", session.cookie())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", legacy.refreshToken()))))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mockMvc.perform(post(SESSION_PATH + "/refresh").secure(true).cookie(session.cookie()))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

        MvcResult refreshed = mockMvc.perform(browserPost("/refresh", session.cookie()))
                .andExpect(status().isOk()).andReturn();
        assertProtectedPayload(refreshed, session.userId());
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", legacy.refreshToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").isString());
    }

    @Test
    void protectedCookieRequiresSecureTransportAndRejectsDuplicates() throws Exception {
        BrowserSession session = signInProtected("+84905552811");
        Cookie conflicting = new Cookie(PROTECTED_COOKIE, "conflicting-fixture-credential");

        mockMvc.perform(browserPost("/refresh", session.cookie()).secure(false))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mockMvc.perform(browserPost("/restore").with(request -> {
                    request.setCookies(session.cookie(), conflicting);
                    return request;
                }))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

        MvcResult restored = mockMvc.perform(browserPost("/restore", session.cookie()))
                .andExpect(status().isOk()).andReturn();
        assertProtectedPayload(restored, session.userId());
    }

    @Test
    void legacySignInAndRefreshKeepJsonContractDespiteOptInOnRefresh() throws Exception {
        String phone = "+84905552808";
        register(phone);

        MvcResult signedIn = mockMvc.perform(browserPost("/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(phone)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").isString()).andReturn();

        MvcResult refreshed = mockMvc.perform(browserPost("/refresh", sessionCookie(signedIn, LEGACY_COOKIE))
                        .header(MODE_HEADER, PROTECTED_MODE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").isString()).andReturn();

        assertThat(refreshed.getResponse().getHeaders(HttpHeaders.SET_COOKIE).size()).isEqualTo(1);
        sessionCookie(refreshed, LEGACY_COOKIE);
    }

    @Test
    void logoutRequiresOwnershipBeforeClearingProtectedAndLegacyCookies() throws Exception {
        BrowserSession session = signInProtected("+84905552809");
        Registered other = register("+84905552810");
        Cookie otherLegacy = new Cookie(LEGACY_COOKIE, other.refreshToken());

        String expiredBearer = expiredBearer(other.userId(), 5);
        mockMvc.perform(browserPost("/logout", otherLegacy, session.cookie())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredBearer))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mockMvc.perform(browserPost("/logout", otherLegacy, session.cookie())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + other.accessToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));

        MvcResult loggedOut = mockMvc.perform(browserPost("/logout", otherLegacy, session.cookie())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + session.accessToken()))
                .andExpect(status().isNoContent()).andReturn();

        assertExpiredCookie(loggedOut, PROTECTED_COOKIE);
        assertExpiredCookie(loggedOut, LEGACY_COOKIE);
        mockMvc.perform(browserPost("/restore", otherLegacy, session.cookie()))
                .andExpect(status().isNoContent());
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", other.refreshToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(other.userId().toString()));
    }

    @Test
    void recentlyExpiredOwnerCanRevokeProtectedCookieWhileOtherRoutesRejectIt() throws Exception {
        String phone = "+84905552812";
        BrowserSession owner = signInProtected(phone);
        BrowserSession other = signInProtected("+84905552813");
        String expired = expiredBearer(owner.userId(), 5);
        Cookie rotated = sessionCookie(mockMvc.perform(browserPost("/refresh", owner.cookie()))
                .andExpect(status().isOk()).andReturn(), PROTECTED_COOKIE);
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_EXPIRED"));

        MvcResult logout = mockMvc.perform(browserPost("/logout", rotated)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNoContent()).andReturn();
        assertThat(logout.getResponse().getContentAsByteArray()).isEmpty();
        assertExpiredCookie(logout, PROTECTED_COOKIE);
        assertExpiredCookie(logout, LEGACY_COOKIE);
        mockMvc.perform(browserPost("/restore", rotated)).andExpect(status().isNoContent());
        mockMvc.perform(browserPost("/restore", other.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.id").value(other.userId().toString()));

        BrowserSession replacement = loginProtected(phone, owner.userId());
        mockMvc.perform(browserPost("/logout", replacement.cookie())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mockMvc.perform(browserPost("/restore", replacement.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.id").value(owner.userId().toString()));
    }

    @Test
    void expiredProofDoesNotRevokeWithoutTheProtectedBrowserContract() throws Exception {
        BrowserSession owner = signInProtected("+84905552814");
        String recent = expiredBearer(owner.userId(), 5);
        String old = expiredBearer(owner.userId(), 301);

        mockMvc.perform(browserPost("/logout", owner.cookie())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + old))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mockMvc.perform(post(SESSION_PATH + "/logout").secure(true).cookie(owner.cookie())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + recent))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mockMvc.perform(browserPost("/logout", owner.cookie()).secure(false)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + recent))
                .andExpect(status().isUnauthorized()).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mockMvc.perform(browserPost("/logout", owner.cookie())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + recent)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"fixture-body\"}"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
        mockMvc.perform(browserPost("/restore", owner.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.id").value(owner.userId().toString()));
    }

    private String expiredBearer(UUID userId, long expiredSecondsAgo) {
        Instant issued = Instant.now().minusSeconds(jwtProperties.accessTtlSeconds() + expiredSecondsAgo);
        return new JwtService(jwtProperties, Clock.fixed(issued, ZoneOffset.UTC))
                .generateAccessToken(userRepository.findById(userId).orElseThrow());
    }

    private BrowserSession signInProtected(String phone) throws Exception {
        Registered account = register(phone);
        return loginProtected(phone, account.userId());
    }

    private BrowserSession loginProtected(String phone, UUID userId) throws Exception {
        MvcResult result = mockMvc.perform(browserPost("/login")
                        .header(MODE_HEADER, PROTECTED_MODE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(phone)))
                .andExpect(status().isOk()).andReturn();
        JsonNode payload = assertProtectedPayload(result, userId);
        assertProtectedCookie(result);
        return new BrowserSession(userId, payload.path("accessToken").asText(),
                sessionCookie(result, PROTECTED_COOKIE));
    }

    private JsonNode assertProtectedPayload(MvcResult result, UUID userId) throws Exception {
        JsonNode payload = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(payload.has("refreshToken")).as("protected JSON omits the refresh credential").isFalse();
        assertThat(payload.path("user").path("id").asText()).isEqualTo(userId.toString());
        assertThat(payload.path("accessToken").isTextual() && !payload.path("accessToken").asText().isBlank())
                .as("protected JSON contains an access token").isTrue();
        return payload;
    }

    private static void assertProtectedCookie(MvcResult result) {
        String[] parts = cookieHeader(result, PROTECTED_COOKIE).split(";", 2);
        assertThat(parts.length).isEqualTo(2);
        assertThat(parts[1]).contains("Path=" + SESSION_PATH, "Secure", "HttpOnly", "SameSite=Strict")
                .doesNotContain("Domain=");
        assertThat(sessionCookie(result, PROTECTED_COOKIE).getValue().isBlank())
                .as("a live protected cookie is issued").isFalse();
    }

    private static void assertExpiredCookie(MvcResult result, String name) {
        String[] parts = cookieHeader(result, name).split(";", 2);
        assertThat(parts.length).isEqualTo(2);
        assertThat(parts[1]).contains("Path=" + SESSION_PATH, "Max-Age=0");
        assertThat(sessionCookie(result, name).getValue().isEmpty()).isTrue();
    }

    private static Cookie sessionCookie(MvcResult result, String name) {
        String entry = cookieHeader(result, name).split(";", 2)[0];
        return new Cookie(name, entry.substring(name.length() + 1));
    }

    private static String cookieHeader(MvcResult result, String name) {
        List<String> matching = result.getResponse().getHeaders(HttpHeaders.SET_COOKIE).stream()
                .filter(value -> value.startsWith(name + "=")).toList();
        assertThat(matching.size()).as("one Set-Cookie header for %s", name).isEqualTo(1);
        return matching.getFirst();
    }

    private static MockHttpServletRequestBuilder browserPost(String endpoint, Cookie... cookies) {
        MockHttpServletRequestBuilder request = post(SESSION_PATH + endpoint).secure(true)
                .header(CLIENT_HEADER, "web");
        if (cookies.length > 0) {
            request.cookie(cookies);
        }
        return request;
    }

    private String credentials(String phone) throws Exception {
        return objectMapper.writeValueAsString(Map.of("identifier", phone, "password", "secret123"));
    }

    private long refreshRowCount(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Long.class, userId);
    }

    private void setSocialWebEnabled(boolean enabled) {
        jdbcTemplate.update("UPDATE social_settings SET web_enabled = ? WHERE id = 1", enabled);
    }

    private record BrowserSession(UUID userId, String accessToken, Cookie cookie) {
    }
}
