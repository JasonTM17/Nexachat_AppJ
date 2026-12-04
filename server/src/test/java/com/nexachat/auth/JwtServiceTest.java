package com.nexachat.auth;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.user.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class JwtServiceTest {

    private static final String SECRET = "unit-test-secret-key-at-least-64-chars-long-0123456789";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));

    private final JwtService jwtService = new JwtService(
            new JwtProperties(SECRET, 900, 14), Clock.systemUTC());

    private static User userWithId(UUID id) {
        User user = User.create("+84912345678", "hash", "Minh");
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    @Test
    void generateAndParse_roundTripsUserId_withExpectedClaims() {
        UUID userId = UUID.randomUUID();
        String token = jwtService.generateAccessToken(userWithId(userId));

        JwtPrincipal principal = jwtService.parseAccessToken(token);
        assertThat(principal.userId()).isEqualTo(userId);
        assertThat(principal.accessTokenVersion()).isZero();

        Claims claims = Jwts.parser().verifyWith(KEY).build()
                .parseSignedClaims(token).getPayload();
        assertThat(claims.getSubject()).isEqualTo(userId.toString());
        assertThat(claims.getIssuer()).isEqualTo(JwtService.ISSUER);
        assertThat(claims.getAudience()).containsExactly(JwtService.AUDIENCE);
        assertThat(claims.get(JwtService.CLAIM_TYPE, String.class)).isEqualTo(JwtService.TYPE_ACCESS);
        assertThat(claims.getExpiration().getTime() - claims.getIssuedAt().getTime())
                .isEqualTo(900_000); // exp = iat + 900s
        JwtService.AccessTokenClaims verified = jwtService.parseAccessTokenClaims(token);
        assertThat(verified.issuedAt()).isEqualTo(claims.getIssuedAt().toInstant());
        assertThat(verified.expiresAt()).isEqualTo(claims.getExpiration().toInstant());
    }

    @Test
    void everyIssuedAccessTokenHasAUniqueTokenId() {
        User user = userWithId(UUID.randomUUID());

        String first = jwtService.generateAccessToken(user);
        String second = jwtService.generateAccessToken(user);
        Claims firstClaims = Jwts.parser().verifyWith(KEY).build()
                .parseSignedClaims(first).getPayload();
        Claims secondClaims = Jwts.parser().verifyWith(KEY).build()
                .parseSignedClaims(second).getPayload();

        assertThat(firstClaims.getId()).isNotBlank();
        assertThat(secondClaims.getId()).isNotEqualTo(firstClaims.getId());
    }

    @Test
    void parse_expiredToken_throwsExpiredJwtException() {
        String expired = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .claim(JwtService.CLAIM_TYPE, JwtService.TYPE_ACCESS)
                .issuedAt(new Date(System.currentTimeMillis() - 20_000))
                .expiration(new Date(System.currentTimeMillis() - 10_000))
                .signWith(KEY)
                .compact();

        assertThat(catchThrowableOfType(ExpiredJwtException.class, () -> jwtService.parseAccessToken(expired)))
                .isNotNull();
    }

    @Test
    void expiredLogoutProofIsRestrictedToTheGraceWindowAndNeverAuthenticates() {
        Instant now = Instant.parse("2026-12-04T03:00:00Z");
        User user = userWithId(UUID.randomUUID());
        JwtProperties properties = new JwtProperties(SECRET, 900, 14);
        JwtService verifier = new JwtService(properties, Clock.fixed(now, ZoneOffset.UTC));
        String recent = new JwtService(properties, Clock.fixed(now.minusSeconds(905), ZoneOffset.UTC))
                .generateAccessToken(user);
        String stale = new JwtService(properties, Clock.fixed(now.minusSeconds(1201), ZoneOffset.UTC))
                .generateAccessToken(user);
        String active = verifier.generateAccessToken(user);

        assertThat(verifier.verifyExpiredSocialLogoutProof(recent).userId()).isEqualTo(user.getId());
        assertThat(catchThrowableOfType(ExpiredJwtException.class, () -> verifier.parseAccessTokenClaims(recent)))
                .isNotNull();
        for (String ineligible : List.of(stale, active)) {
            assertThat(catchThrowableOfType(JwtException.class, () -> verifier.verifyExpiredSocialLogoutProof(ineligible)))
                    .isNotNull();
        }
    }

    @Test
    void expiredLogoutProofStillRequiresTrustedClaimsAndAValidSignature() {
        Instant now = Instant.parse("2026-12-04T03:00:00Z");
        JwtService verifier = new JwtService(new JwtProperties(SECRET, 900, 14), Clock.fixed(now, ZoneOffset.UTC));
        var builder = Jwts.builder()
                .issuer(JwtService.ISSUER).audience().single(JwtService.AUDIENCE)
                .subject(UUID.randomUUID().toString()).claim(JwtService.CLAIM_TYPE, JwtService.TYPE_ACCESS)
                .claim("accessTokenVersion", 0L)
                .issuedAt(Date.from(now.minusSeconds(905))).expiration(Date.from(now.minusSeconds(5)));
        String futureNotBefore = builder.notBefore(Date.from(now.plusSeconds(20))).signWith(KEY).compact();
        String wrongIssuer = builder.notBefore(null).issuer("fixture-other-issuer").signWith(KEY).compact();
        String missingVersion = builder.issuer(JwtService.ISSUER).claim("accessTokenVersion", null).signWith(KEY).compact();
        String missingIssuedAt = builder.claim("accessTokenVersion", 0L).issuedAt(null).signWith(KEY).compact();
        SecretKey otherKey = Keys.hmacShaKeyFor("isolated-test-key-not-used-to-sign-access-tokens".getBytes(StandardCharsets.UTF_8));
        String wrongSignature = builder.issuedAt(Date.from(now.minusSeconds(905))).signWith(otherKey).compact();

        for (String ineligible : List.of(futureNotBefore, wrongIssuer, missingVersion, missingIssuedAt, wrongSignature)) {
            assertThat(catchThrowableOfType(JwtException.class, () -> verifier.verifyExpiredSocialLogoutProof(ineligible)))
                    .isNotNull();
        }
    }

    @Test
    void parse_tokenWithoutAccessTypeClaim_isRejected() {
        // A token signed by our key but not marked as an access token must not authenticate.
        String foreign = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .claim(JwtService.CLAIM_TYPE, "something-else")
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(KEY)
                .compact();

        assertThat(catchThrowableOfType(JwtException.class, () -> jwtService.parseAccessToken(foreign)))
                .isNotNull();
    }

    @Test
    void parse_accessTokenWithoutExpiration_isRejected() {
        String missingExpiration = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .claim(JwtService.CLAIM_TYPE, JwtService.TYPE_ACCESS)
                .issuedAt(Date.from(Instant.now()))
                .signWith(KEY)
                .compact();

        assertThat(catchThrowableOfType(JwtException.class,
                () -> jwtService.parseAccessTokenClaims(missingExpiration)))
                .isNotNull();
    }

    @Test
    void parse_tamperedSignature_throwsJwtException() {
        SecretKey otherKey = Keys.hmacShaKeyFor("different-secret-key-at-least-64-chars-long-abcdef".getBytes(StandardCharsets.UTF_8));
        String forged = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .claim(JwtService.CLAIM_TYPE, JwtService.TYPE_ACCESS)
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(otherKey)
                .compact();

        assertThat(catchThrowableOfType(JwtException.class, () -> jwtService.parseAccessToken(forged)))
                .isNotNull();
    }

    @Test
    void parse_tokenWithoutAudience_isRejected() {
        String unbound = Jwts.builder()
                .subject(UUID.randomUUID().toString())
                .issuer(JwtService.ISSUER)
                .claim(JwtService.CLAIM_TYPE, JwtService.TYPE_ACCESS)
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(KEY)
                .compact();

        assertThat(catchThrowableOfType(JwtException.class, () -> jwtService.parseAccessToken(unbound)))
                .isNotNull();
    }

    @Test
    void parse_noneAlgorithm_isRejected() {
        String header = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String body = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("{\"sub\":\"" + UUID.randomUUID()
                        + "\",\"iss\":\"nexachat\",\"aud\":\"nexachat-api\",\"type\":\"access\"}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));

        assertThat(catchThrowableOfType(JwtException.class,
                () -> jwtService.parseAccessToken(header + "." + body + ".")))
                .isNotNull();
    }

    @Test
    void constructor_secretBelow256Bits_failsFast() {
        assertThat(catchThrowableOfType(IllegalStateException.class,
                () -> new JwtService(new JwtProperties("short", 900, 14), Clock.systemUTC())))
                .isNotNull();
    }

    @Test
    void generateAccessToken_atTheCutoffSecond_mintsOneSecondPastTheCutoff() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        User user = userWithId(UUID.randomUUID());
        user.invalidateAccessTokens(now);
        JwtService pinned = new JwtService(new JwtProperties(SECRET, 900, 14),
                Clock.fixed(now, ZoneOffset.UTC));

        JwtService.AccessTokenClaims claims =
                pinned.parseAccessTokenClaims(pinned.generateAccessToken(user));

        // A naive now-second mint would equal the cutoff and be rejected
        // inclusively; the mint must move past it instead.
        assertThat(claims.issuedAt()).isEqualTo(now.plusSeconds(1));
        assertThat(claims.expiresAt()).isEqualTo(now.plusSeconds(1).plusSeconds(900));
    }

    @Test
    void generateAccessToken_afterTheCutoffSecond_mintsAtTheClockSecond() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        User user = userWithId(UUID.randomUUID());
        user.invalidateAccessTokens(now.minusSeconds(10));
        JwtService pinned = new JwtService(new JwtProperties(SECRET, 900, 14),
                Clock.fixed(now, ZoneOffset.UTC));

        JwtService.AccessTokenClaims claims =
                pinned.parseAccessTokenClaims(pinned.generateAccessToken(user));

        // The bump only applies at or below the cutoff; otherwise iat is the
        // ordinary clock second.
        assertThat(claims.issuedAt()).isEqualTo(now);
    }
}
