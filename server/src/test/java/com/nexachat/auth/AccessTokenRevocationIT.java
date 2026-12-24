package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.ResultActions;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.JwtService;
import com.nexachat.auth.support.AccessTokenValidityCache;
/**
 * Access-token revocation: logout, logout-all and password change must stop a
 * previously issued access token from being replayed, while refresh-token
 * rotation keeps working exactly as before.
 */
@Import(AccessTokenRevocationIT.RevocationClockConfiguration.class)
public class AccessTokenRevocationIT extends SecurityITBase {

    @Autowired
    private JwtService jwtService;
    @Autowired
    private CutoffClock cutoffClock;
    @Autowired
    private AccessTokenValidityCache validityCache;

    @BeforeEach
    public void useSystemClockUnlessATestPinsTheCutoff() {
        cutoffClock.useSystemTime();
    }

    @Test
    public void logoutInvalidatesTheAccessTokenItWasUsedWith() throws Exception {
        Registered user = register(ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551201"));
        String issuedBeforeLogout = accessTokenIssuedBeforeRevocation(user.userId());

        getWithAuth("/api/v1/users/me", issuedBeforeLogout)
                .andExpect(status().isOk());

        pinCutoffAtOrAfterTokens(issuedBeforeLogout);
        postJson("/api/v1/auth/logout", Map.of("refreshToken", user.refreshToken()),
                issuedBeforeLogout)
                .andExpect(status().isNoContent());

        getWithAuth("/api/v1/users/me", issuedBeforeLogout)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }

    @Test
    public void logoutAllInvalidatesEveryAccessTokenOfTheUser() throws Exception {
        Registered user = register(ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551202"));
        Registered secondSession = login(ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551202"));
        String firstToken = accessTokenIssuedBeforeRevocation(user.userId());
        String secondToken = accessTokenIssuedBeforeRevocation(secondSession.userId());

        pinCutoffAtOrAfterTokens(firstToken, secondToken);
        postJson("/api/v1/auth/logout-all", Map.of(), firstToken)
                .andExpect(status().isNoContent());

        getWithAuth("/api/v1/users/me", firstToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
        getWithAuth("/api/v1/users/me", secondToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }

    @Test
    public void passwordChangeInvalidatesExistingAccessTokensButKeepsRotationAlive() throws Exception {
        Registered user = register(ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551203"));
        String issuedBeforeChange = accessTokenIssuedBeforeRevocation(user.userId());

        pinCutoffAtOrAfterTokens(issuedBeforeChange);
        patchWithAuth("/api/v1/auth/password", Map.of(
                        "oldPassword", "secret123",
                        "newPassword", "newsecret456",
                        "refreshToken", user.refreshToken()),
                issuedBeforeChange)
                .andExpect(status().isNoContent());

        getWithAuth("/api/v1/users/me", issuedBeforeChange)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));

        // Rotation of the surviving session token still works and its fresh
        // access token is accepted: revocation is a cutoff, not a lockout.
        ResultActions refreshed = postJson("/api/v1/auth/refresh",
                Map.of("refreshToken", user.refreshToken()));
        refreshed.andExpect(status().isOk());
        String rotatedAccessToken = objectMapper.readTree(
                        refreshed.andReturn().getResponse().getContentAsString())
                .get("accessToken").asText();
        setCutoffOneSecondBefore(user.userId(), rotatedAccessToken);

        getWithAuth("/api/v1/users/me", rotatedAccessToken)
                .andExpect(status().isOk());
    }

    @Test
    public void logoutOfOneSessionDoesNotRevokeAnotherSessionsRefreshToken() throws Exception {
        Registered first = register(ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551204"));
        Registered second = login(ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551204"));
        String firstToken = accessTokenIssuedBeforeRevocation(first.userId());
        String secondToken = accessTokenIssuedBeforeRevocation(second.userId());

        pinCutoffAtOrAfterTokens(firstToken, secondToken);
        postJson("/api/v1/auth/logout", Map.of("refreshToken", first.refreshToken()),
                firstToken)
                .andExpect(status().isNoContent());

        // The logged-out session's access token is dead, and so is the other
        // session's until it rotates.
        getWithAuth("/api/v1/users/me", firstToken)
                .andExpect(status().isUnauthorized());
        getWithAuth("/api/v1/users/me", secondToken)
                .andExpect(status().isUnauthorized());

        // ... but the second session's refresh token is untouched: rotation
        // still works and the fresh access token is accepted.
        ResultActions refreshed = postJson("/api/v1/auth/refresh",
                Map.of("refreshToken", second.refreshToken()));
        refreshed.andExpect(status().isOk());
        String rotatedAccessToken = objectMapper.readTree(
                        refreshed.andReturn().getResponse().getContentAsString())
                .get("accessToken").asText();
        setCutoffOneSecondBefore(second.userId(), rotatedAccessToken);
        getWithAuth("/api/v1/users/me", rotatedAccessToken)
                .andExpect(status().isOk());

        // Replaying the logged-out token reports TOKEN_REUSED without treating an explicit logout as token theft.
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", first.refreshToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_REUSED"));
    }

    @Test
    public void refreshTokenReuseInvalidatesPreviouslyIssuedAccessTokens() throws Exception {
        Registered user = register(ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551205"));
        ResultActions rotated = postJson("/api/v1/auth/refresh",
                Map.of("refreshToken", user.refreshToken()));
        rotated.andExpect(status().isOk());

        // Stamp equivalent access tokens before the reuse cutoff so the
        // assertion does not depend on crossing a wall-clock second.
        String originalSessionToken = accessTokenIssuedBeforeRevocation(user.userId(), 10);
        String rotatedSessionToken = accessTokenIssuedBeforeRevocation(user.userId(), 5);

        pinCutoffAtOrAfterTokens(originalSessionToken, rotatedSessionToken);
        postJson("/api/v1/auth/refresh", Map.of("refreshToken", user.refreshToken()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_REUSED"));

        getWithAuth("/api/v1/users/me", originalSessionToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
        getWithAuth("/api/v1/users/me", rotatedSessionToken)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }

    @Test
    public void logoutAllRejectsAccessTokenIssuedAtTheCutoffSecond() throws Exception {
        Registered user = register(ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551206"));
        Instant issuedAt = jwtService.parseAccessTokenClaims(user.accessToken()).issuedAt();
        cutoffClock.set(issuedAt);

        postJson("/api/v1/auth/logout-all", Map.of(), user.accessToken())
                .andExpect(status().isNoContent());
        cutoffClock.useSystemTime();

        getWithAuth("/api/v1/users/me", user.accessToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }

    @Test
    public void repeatedRevocationInOneClockSecondInvalidatesImmediateLogin() throws Exception {
        String phone = ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551208");
        cutoffClock.set(Instant.now().truncatedTo(ChronoUnit.SECONDS));
        Registered first = register(phone);
        postJson("/api/v1/auth/logout-all", Map.of(), first.accessToken())
                .andExpect(status().isNoContent());

        Registered next = login(phone);
        getWithAuth("/api/v1/users/me", next.accessToken()).andExpect(status().isOk());
        postJson("/api/v1/auth/logout-all", Map.of(), next.accessToken())
                .andExpect(status().isNoContent());
        getWithAuth("/api/v1/users/me", next.accessToken())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));

        getWithAuth("/api/v1/users/me", login(phone).accessToken()).andExpect(status().isOk());
    }

    /**
     * Regression for the fresh-token-born-dead race: on a fast stack,
     * logout-all and the immediate re-login land in the same wall-clock
     * second, so the re-login's naive {@code iat} equals the cutoff and the
     * new token is rejected for its whole TTL. The mint must move past the
     * cutoff instead, while pre-revocation tokens (the test above) still
     * die. The cutoff is stamped two seconds in the future so a naive
     * {@code iat = now} mint lands inside the rejection window on every
     * run — not only when the stack happens to hit the same second.
     */
    @Test
    public void loginRightAfterLogoutAllInTheSameSecondMintsAWorkingAccessToken() throws Exception {
        String phone = ItPhoneRanges.phoneFor(AccessTokenRevocationIT.class, "+84905551207");
        Registered user = register(phone);
        postJson("/api/v1/auth/logout-all", Map.of(), user.accessToken())
                .andExpect(status().isNoContent());

        Instant cutoff = Instant.now().plusSeconds(2).truncatedTo(ChronoUnit.SECONDS);
        jdbcTemplate.update("UPDATE users SET tokens_valid_after = ? WHERE id = ?",
                Timestamp.from(cutoff), user.userId());
        validityCache.evict(user.userId());

        Registered relogin = login(phone);
        Instant mintedAt = jwtService.parseAccessTokenClaims(relogin.accessToken()).issuedAt();
        assertTrue(mintedAt.isAfter(cutoff),
                "re-login token must be minted past the cutoff, got iat=" + mintedAt);
        getWithAuth("/api/v1/users/me", relogin.accessToken())
                .andExpect(status().isOk());
    }

    private void setCutoffOneSecondBefore(UUID userId, String accessToken) {
        Instant issuedAt = jwtService.parseAccessTokenClaims(accessToken).issuedAt();
        jdbcTemplate.update("UPDATE users SET tokens_valid_after = ? WHERE id = ?",
                Timestamp.from(issuedAt.minusSeconds(1)), userId);
        validityCache.evict(userId);
    }

    private void pinCutoffAtOrAfterTokens(String... accessTokens) {
        Instant cutoff = java.util.Arrays.stream(accessTokens)
                .map(jwtService::parseAccessTokenClaims)
                .map(JwtService.AccessTokenClaims::issuedAt)
                .max(Instant::compareTo)
                .orElseThrow();
        cutoffClock.set(cutoff);
    }

    @TestConfiguration(proxyBeanMethods = false)
    public static class RevocationClockConfiguration {
        @Bean
        @Primary
        public CutoffClock cutoffClock() {
            return new CutoffClock();
        }

        @Bean
        @Primary
        public JwtService testJwtService(JwtProperties properties, CutoffClock clock) {
            return new JwtService(properties, clock);
        }
    }

    public static final class CutoffClock extends Clock {
        private final AtomicReference<Instant> fixed = new AtomicReference<>();

        public void set(Instant value) {
            fixed.set(value);
        }

        public void useSystemTime() {
            fixed.set(null);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            Instant pinned = fixed.get();
            return pinned == null ? Instant.now() : pinned;
        }
    }

}
