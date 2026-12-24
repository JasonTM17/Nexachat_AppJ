package com.nexachat.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.repository.UserRepository;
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
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.auth.service.JwtService;
import com.nexachat.auth.support.AdminBrowserSession;
@TestPropertySource(properties = "nexachat.social.protected-cookie-issuance=true")
public class SocialProtectedCookieIT extends SecurityITBase {

    private static final String PHONE_PREFIX = ItPhoneRanges.prefixFor(SocialProtectedCookieIT.class);
    private static final String SESSION_PATH = "/api/social/v1/session";
    private static final String CLIENT_HEADER = "X-NexaChat-Social-Client";
    private static final String MODE_HEADER = "X-NexaChat-Social-Session";
    private static final String PROOF_HEADER = "X-NexaChat-Social-Logout-Proof";
    private static final String PROTECTED_MODE = "protected";
    private static final String PROTECTED_COOKIE = "__Secure-nexachat_social_rt_v2";
    private static final String LEGACY_COOKIE = "nexachat_social_rt";
    private static final Pattern PROOF_FORMAT = Pattern.compile("[A-Za-z0-9_-]{43}");

    private boolean webWasEnabled;

    @Autowired
    private UserRepository userRepository;

    @DynamicPropertySource
    public static void replayKey(DynamicPropertyRegistry registry) {
        registry.add("nexachat.auth.refresh-replay.key", () -> Base64.getEncoder().encodeToString(new byte[32]));
    }

    @BeforeEach
    public void enableSocialWeb() {
        webWasEnabled = Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT web_enabled FROM social_settings WHERE id = 1", Boolean.class));
        setSocialWebEnabled(true);
    }

    @AfterEach
    public void restoreSocialWeb() {
        setSocialWebEnabled(webWasEnabled);
    }

    @Test
    public void freshOptInIssuesSecureCookieAndOmitsRefreshCredential() throws Exception {
        String phone = PHONE_PREFIX + "52801";
        Registered nativeSession = register(phone);

        MvcResult result = mockMvc.perform(browserPost("/login", new Cookie(LEGACY_COOKIE, nativeSession.refreshToken()))
                        .header(MODE_HEADER, PROTECTED_MODE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(phone)))
                .andExpect(status().isOk()).andReturn();

        assertProtectedPayload(result, nativeSession.userId());
        assertThat(result.getResponse().getHeaders(HttpHeaders.SET_COOKIE).size()).isEqualTo(2);
        assertProtectedCookie(result);
        protectedProof(result);
        assertExpiredCookie(result, LEGACY_COOKIE);
    }

    @Test
    public void protectedRotationAndReplayNeverReturnRefreshCredentialInJson() throws Exception {
        BrowserSession session = signInProtected(PHONE_PREFIX + "52802");
        long beforeRotation = refreshRowCount(session.userId());
        String key = UUID.randomUUID().toString();

        MvcResult rotated = mockMvc.perform(protectedPost("/refresh", session)
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk()).andReturn();
        MvcResult recovered = mockMvc.perform(protectedPost("/refresh", session)
                        .header("Idempotency-Key", key))
                .andExpect(status().isOk()).andReturn();

        JsonNode first = assertProtectedPayload(rotated, session.userId());
        JsonNode replay = assertProtectedPayload(recovered, session.userId());
        assertProtectedCookie(rotated);
        assertProtectedCookie(recovered);
        assertSameProof(rotated, session);
        assertSameProof(recovered, session);
        assertThat(first.equals(replay)).as("replay returns the original session payload").isTrue();
        String successor = sessionCookie(rotated, PROTECTED_COOKIE).getValue();
        assertThat(successor.equals(session.cookie().getValue())).as("refresh rotates the cookie").isFalse();
        assertThat(successor.equals(sessionCookie(recovered, PROTECTED_COOKIE).getValue()))
                .as("replay returns the original successor cookie").isTrue();
        assertThat(refreshRowCount(session.userId())).isEqualTo(beforeRotation + 1);
    }

    @Test
    public void restorePrefersProtectedCookieWithoutIssuanceHeader() throws Exception {
        BrowserSession session = signInProtected(PHONE_PREFIX + "52803");
        Registered other = register(PHONE_PREFIX + "52804");

        MvcResult restored = mockMvc.perform(browserPost("/restore",
                        new Cookie(LEGACY_COOKIE, other.refreshToken()), session.cookie()))
                .andExpect(status().isOk()).andReturn();

        assertProtectedPayload(restored, session.userId());
        assertProtectedCookie(restored);
        assertSameProof(restored, session);
    }

    @Test
    public void invalidProtectedCookieDoesNotUseAnAvailableLegacySession() throws Exception {
        Registered legacy = register(PHONE_PREFIX + "52805");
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
    public void protectedCookieRejectsBodyCredentialAndRequiresBrowserMarker() throws Exception {
        BrowserSession session = signInProtected(PHONE_PREFIX + "52806");
        Registered legacy = register(PHONE_PREFIX + "52807");

        mockMvc.perform(protectedPost("/refresh", session)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", legacy.refreshToken()))))
                .andExpect(status().isForbidden())
                .andExpect(noSetCookie());
        mockMvc.perform(post(SESSION_PATH + "/refresh").secure(true).cookie(session.cookie())
                        .header(PROOF_HEADER, session.proof()))
                .andExpect(status().isForbidden())
                .andExpect(noSetCookie());
        mockMvc.perform(browserPost("/refresh", session.cookie()))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());

        BrowserSession otherBrowser = loginProtected(PHONE_PREFIX + "52806", session.userId());
        mockMvc.perform(browserPost("/refresh", session.cookie()).header(PROOF_HEADER, otherBrowser.proof()))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());

        MvcResult refreshed = mockMvc.perform(protectedPost("/refresh", session))
                .andExpect(status().isOk()).andReturn();
        assertProtectedPayload(refreshed, session.userId());
        assertSameProof(refreshed, session);
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", legacy.refreshToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.refreshToken").isString());
    }

    @Test
    public void protectedCookieRequiresSecureTransportAndRejectsDuplicates() throws Exception {
        BrowserSession session = signInProtected(PHONE_PREFIX + "52811");
        Cookie conflicting = new Cookie(PROTECTED_COOKIE, "conflicting-fixture-credential");

        mockMvc.perform(protectedPost("/refresh", session).secure(false))
                .andExpect(status().isForbidden())
                .andExpect(noSetCookie());
        mockMvc.perform(browserPost("/restore").with(request -> {
                    request.setCookies(session.cookie(), conflicting);
                    return request;
                }))
                .andExpect(status().isForbidden())
                .andExpect(noSetCookie());

        MvcResult restored = mockMvc.perform(browserPost("/restore", session.cookie()))
                .andExpect(status().isOk()).andReturn();
        assertProtectedPayload(restored, session.userId());
        assertSameProof(restored, session);
    }

    @Test
    public void legacySignInAndRefreshKeepJsonContractDespiteOptInOnRefresh() throws Exception {
        String phone = PHONE_PREFIX + "52808";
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
        assertThat(signedIn.getResponse().containsHeader(PROOF_HEADER)).isFalse();
        assertThat(refreshed.getResponse().containsHeader(PROOF_HEADER)).isFalse();
    }

    @Test
    public void logoutRequiresOwnershipBeforeClearingProtectedAndLegacyCookies() throws Exception {
        BrowserSession session = signInProtected(PHONE_PREFIX + "52809");
        Registered other = register(PHONE_PREFIX + "52810");
        Cookie otherLegacy = new Cookie(LEGACY_COOKIE, other.refreshToken());

        String expiredBearer = expiredBearer(other.userId(), 5);
        mockMvc.perform(browserPost("/logout", otherLegacy, session.cookie())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expiredBearer))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());
        mockMvc.perform(browserPost("/logout", otherLegacy, session.cookie())
                        .header(PROOF_HEADER, session.proof())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + other.accessToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());

        MvcResult loggedOut = mockMvc.perform(browserPost("/logout", otherLegacy, session.cookie())
                        .header(PROOF_HEADER, session.proof())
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
    public void longExpiredBearerCanRevokeOnlyTheProvenLineageWhileOtherRoutesRejectIt() throws Exception {
        String phone = PHONE_PREFIX + "52812";
        BrowserSession owner = signInProtected(phone);
        BrowserSession other = signInProtected(PHONE_PREFIX + "52813");
        String expired = expiredBearer(owner.userId(), 24 * 60 * 60);
        Cookie rotated = sessionCookie(mockMvc.perform(protectedPost("/refresh", owner))
                .andExpect(status().isOk()).andReturn(), PROTECTED_COOKIE);
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_EXPIRED"));
        mockMvc.perform(browserPost("/logout", rotated)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());
        mockMvc.perform(browserPost("/logout", rotated)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired)
                        .header(PROOF_HEADER, other.proof()))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());

        MvcResult logout = mockMvc.perform(protectedPost("/logout", owner)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNoContent()).andReturn();
        assertThat(logout.getResponse().getContentAsByteArray().length).isZero();
        assertExpiredCookie(logout, PROTECTED_COOKIE);
        assertExpiredCookie(logout, LEGACY_COOKIE);
        mockMvc.perform(browserPost("/restore", rotated)).andExpect(status().isNoContent());
        mockMvc.perform(browserPost("/restore", other.cookie()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.user.id").value(other.userId().toString()));

        BrowserSession replacement = loginProtected(phone, owner.userId());
        assertThat(replacement.proof().equals(owner.proof())).as("credential sign-in starts a new proof").isFalse();
        mockMvc.perform(browserPost("/logout", replacement.cookie())
                        .header(PROOF_HEADER, owner.proof())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + replacement.accessToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());
        MvcResult restored = mockMvc.perform(browserPost("/restore", replacement.cookie()))
                .andExpect(status().isOk()).andReturn();
        assertProtectedPayload(restored, replacement.userId());
        assertSameProof(restored, replacement);
    }

    @Test
    public void protectedLogoutWithoutBearerPreservesAlternateBrowserAndDoesNotRevokeTwice() throws Exception {
        String phone = PHONE_PREFIX + "52815";
        BrowserSession owner = signInProtected(phone);
        BrowserSession alternate = loginProtected(phone, owner.userId());
        assertThat(alternate.proof().equals(owner.proof())).as("independent sign-ins have distinct proofs").isFalse();

        mockMvc.perform(browserPost("/logout", owner.cookie()))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());
        mockMvc.perform(browserPost("/logout").header(PROOF_HEADER, owner.proof()))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());
        mockMvc.perform(browserPost("/logout", alternate.cookie()).header(PROOF_HEADER, owner.proof()))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());

        MvcResult logout = mockMvc.perform(protectedPost("/logout", owner))
                .andExpect(status().isNoContent()).andReturn();
        assertExpiredCookie(logout, PROTECTED_COOKIE);
        assertExpiredCookie(logout, LEGACY_COOKIE);

        long versionAfterLogout = accessTokenVersion(owner.userId());
        MvcResult restored = mockMvc.perform(browserPost("/restore", alternate.cookie()))
                .andExpect(status().isOk()).andReturn();
        JsonNode alternatePayload = assertProtectedPayload(restored, owner.userId());
        assertSameProof(restored, alternate);
        mockMvc.perform(protectedPost("/logout", owner))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());
        assertThat(accessTokenVersion(owner.userId())).isEqualTo(versionAfterLogout);
        mockMvc.perform(get("/api/v1/users/me").header(HttpHeaders.AUTHORIZATION,
                        "Bearer " + alternatePayload.path("accessToken").asText()))
                .andExpect(status().isOk());
    }

    @Test
    public void matchingProofDoesNotRevokeWithoutTheProtectedBrowserContract() throws Exception {
        BrowserSession owner = signInProtected(PHONE_PREFIX + "52814");
        String expired = expiredBearer(owner.userId(), 24 * 60 * 60);

        mockMvc.perform(post(SESSION_PATH + "/logout").secure(true).cookie(owner.cookie())
                        .header(PROOF_HEADER, owner.proof())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());
        mockMvc.perform(protectedPost("/logout", owner).secure(false)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(noSetCookie());
        mockMvc.perform(protectedPost("/logout", owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"refreshToken\":\"fixture-body\"}"))
                .andExpect(status().isForbidden())
                .andExpect(noSetCookie());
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
                sessionCookie(result, PROTECTED_COOKIE), protectedProof(result));
    }

    private JsonNode assertProtectedPayload(MvcResult result, UUID userId) throws Exception {
        JsonNode payload = objectMapper.readTree(result.getResponse().getContentAsString());
        assertThat(payload.has("refreshToken")).as("protected JSON omits the refresh credential").isFalse();
        assertThat(payload.path("user").path("id").asText()).isEqualTo(userId.toString());
        assertThat(payload.path("accessToken").isTextual() && !payload.path("accessToken").asText().isBlank())
                .as("protected JSON contains an access token").isTrue();
        return payload;
    }

    private static String protectedProof(MvcResult result) {
        List<String> headers = result.getResponse().getHeaders(PROOF_HEADER);
        assertThat(headers.size()).as("one protected browser proof header").isEqualTo(1);
        String proof = headers.getFirst();
        assertThat(PROOF_FORMAT.matcher(proof).matches()).as("protected browser proof format").isTrue();
        return proof;
    }

    private static void assertSameProof(MvcResult result, BrowserSession session) {
        assertThat(protectedProof(result).equals(session.proof())).as("the protected browser proof is stable").isTrue();
    }

    private static ResultMatcher noSetCookie() {
        return result -> assertThat(result.getResponse().containsHeader(HttpHeaders.SET_COOKIE))
                .as("a rejected request cannot alter browser cookies").isFalse();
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

    private static MockHttpServletRequestBuilder protectedPost(String endpoint, BrowserSession session) {
        return browserPost(endpoint, session.cookie()).header(PROOF_HEADER, session.proof());
    }

    private static MockHttpServletRequestBuilder browserPost(String endpoint, Cookie... cookies) {
        MockHttpServletRequestBuilder request = post(SESSION_PATH + endpoint).secure(true)
                .header(CLIENT_HEADER, "web");
        if (cookies.length > 0) {
            request.cookie(cookies);
        }
        return request;
    }

    @Test
    public void adminSessionRequiresBothCookieAndMatchingTabProof() throws Exception {
        String phone = PHONE_PREFIX + "52891";
        Registered owner = register(phone);
        String path = "/api/v1/auth/";
        MvcResult login = mockMvc.perform(post(path + "login").secure(true)
                        .header("X-NexaChat-Admin-Session", "protected")
                        .contentType(MediaType.APPLICATION_JSON).content(credentials(phone)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refreshToken").doesNotExist()).andReturn();
        String proof = objectMapper.readTree(login.getResponse().getContentAsString()).path("sessionProof").asText();
        String cookieName = AdminBrowserSession.cookieName(proof);
        assertThat(cookieHeader(login, cookieName)).contains("HttpOnly", "Secure", "Path=/api/v1/auth", "SameSite=Strict");
        Cookie cookie = sessionCookie(login, cookieName);
        assertThat(proof).matches(PROOF_FORMAT);
        String body = objectMapper.writeValueAsString(Map.of("refreshToken", "cookie." + proof));
        mockMvc.perform(post(path + "refresh").secure(true).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized()).andExpect(noSetCookie());
        mockMvc.perform(post(path + "refresh").secure(true).cookie(cookie).contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", "cookie." + "A".repeat(43)))))
                .andExpect(status().isUnauthorized()).andExpect(noSetCookie());
        MvcResult rotated = mockMvc.perform(post(path + "refresh").secure(true).cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.refreshToken").doesNotExist())
                .andExpect(jsonPath("$.sessionProof").value(proof)).andReturn();
        Registered other = register(PHONE_PREFIX + "52892");
        MvcResult next = mockMvc.perform(post(path + "login").secure(true).cookie(cookie)
                        .header("X-NexaChat-Admin-Session", "protected")
                        .contentType(MediaType.APPLICATION_JSON).content(credentials(PHONE_PREFIX + "52892")))
                .andExpect(status().isOk()).andReturn();
        String nextProof = objectMapper.readTree(next.getResponse().getContentAsString()).path("sessionProof").asText();
        String nextName = AdminBrowserSession.cookieName(nextProof);
        assertThat(nextName).isNotEqualTo(cookieName);
        assertThat(cookieHeader(next, cookieName)).contains("Max-Age=0");
        assertThat(rotated.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .noneMatch(header -> header.startsWith(nextName + "="));
        long ownerVersion = accessTokenVersion(owner.userId());
        long otherVersion = accessTokenVersion(other.userId());
        mockMvc.perform(post(path + "logout").secure(true).cookie(sessionCookie(rotated, cookieName))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + other.accessToken())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(noSetCookie());
        assertThat(accessTokenVersion(owner.userId())).isEqualTo(ownerVersion);
        assertThat(accessTokenVersion(other.userId())).isEqualTo(otherVersion);
        String bearer = objectMapper.readTree(rotated.getResponse().getContentAsString()).path("accessToken").asText();
        MvcResult late = mockMvc.perform(post(path + "logout").secure(true).cookie(sessionCookie(rotated, cookieName))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNoContent()).andReturn();
        assertThat(cookieHeader(late, cookieName)).contains("Max-Age=0");
        assertThat(late.getResponse().getHeaders(HttpHeaders.SET_COOKIE))
                .noneMatch(header -> header.startsWith(nextName + "="));
        mockMvc.perform(post(path + "refresh").secure(true).cookie(sessionCookie(next, nextName))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("refreshToken", "cookie." + nextProof))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sessionProof").value(nextProof));
    }

    private String credentials(String phone) throws Exception {
        return objectMapper.writeValueAsString(Map.of("identifier", phone, "password", "secret123"));
    }

    private long refreshRowCount(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", Long.class, userId);
    }

    private long accessTokenVersion(UUID userId) {
        return jdbcTemplate.queryForObject("SELECT access_token_version FROM users WHERE id = ?", Long.class, userId);
    }

    private void setSocialWebEnabled(boolean enabled) {
        jdbcTemplate.update("UPDATE social_settings SET web_enabled = ? WHERE id = 1", enabled);
    }

    private record BrowserSession(UUID userId, String accessToken, Cookie cookie, String proof) {
    }
}
