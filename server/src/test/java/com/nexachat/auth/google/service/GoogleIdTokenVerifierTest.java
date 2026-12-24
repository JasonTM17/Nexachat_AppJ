package com.nexachat.auth.google.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nimbusds.jose.jwk.RSAKey;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.nexachat.auth.google.GoogleTestKeys;
import com.nexachat.auth.google.model.GoogleIdTokenClaims;
import com.nexachat.auth.google.support.GoogleIdTokenValidators;
/**
 * Claim verification for Google ID tokens, exercised with locally signed
 * tokens and the production validator chain. The JWKS fetch path is covered by
 * {@link GoogleSignInIT}.
 */
public class GoogleIdTokenVerifierTest {

    private static final String NONCE = "nonce-value-1";

    private final JwtDecoder decoder = decoder(GoogleTestKeys.keyA());
    private final GoogleIdTokenVerifier verifier = new GoogleIdTokenVerifier(decoder);

    @Test
    public void acceptsAValidTokenAndExtractsIdentityClaims() {
        GoogleIdTokenClaims claims = verifier.verify(GoogleTestKeys.token(NONCE), NONCE);

        assertThat(claims.subject()).isEqualTo(GoogleTestKeys.SUBJECT);
        assertThat(claims.email()).isEqualTo(GoogleTestKeys.EMAIL);
        assertThat(claims.emailVerified()).isTrue();
    }

    @Test
    public void acceptsTheSchemeLessIssuerAndAnUnverifiedEmail() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.issuer = "accounts.google.com";
            claims.emailVerified = false;
        });

        GoogleIdTokenClaims result = verifier.verify(token, NONCE);

        assertThat(result.subject()).isEqualTo(GoogleTestKeys.SUBJECT);
        assertThat(result.emailVerified()).isFalse();
    }

    @Test
    public void acceptsOnlyTheConfiguredCustomIssuer() {
        String customIssuer = "https://identity.example.test";
        GoogleIdTokenVerifier customVerifier = new GoogleIdTokenVerifier(decoder(
                GoogleTestKeys.keyA(), List.of(GoogleTestKeys.ANDROID_CLIENT_ID), List.of(customIssuer)));
        String customToken = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.issuer = customIssuer;
        });

        assertThat(customVerifier.verify(customToken, NONCE).subject()).isEqualTo(GoogleTestKeys.SUBJECT);

        String googleToken = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.issuer = "https://accounts.google.com";
        });
        assertThatThrownBy(() -> customVerifier.verify(googleToken, NONCE))
                .isInstanceOf(ApiException.class)
                .satisfies(exception -> assertThat(((ApiException) exception).getCode())
                        .isEqualTo(ApiErrorCode.GOOGLE_SIGN_IN_FAILED));
    }

    @Test
    public void rejectsATokenForAnotherAudience() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.audience = "some-other-app.apps.googleusercontent.com";
        });

        assertFailed(token, NONCE);
    }

    @Test
    public void rejectsAnUntrustedAuthorizedPartyEvenWhenTheAudienceMatches() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.mutate = builder -> builder.claim("azp", "untrusted-client.apps.googleusercontent.com");
        });

        assertFailed(token, NONCE);
    }

    @Test
    public void rejectsAnAdditionalUntrustedAudience() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.mutate = builder -> builder.audience(List.of(
                    GoogleTestKeys.AUDIENCE, "untrusted-client.apps.googleusercontent.com"));
        });

        assertFailed(token, NONCE);
    }

    @Test
    public void acceptsATrustedAndroidAuthorizedParty() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.mutate = builder -> builder.claim("azp", GoogleTestKeys.ANDROID_CLIENT_ID);
        });

        assertThat(verifier.verify(token, NONCE).subject()).isEqualTo(GoogleTestKeys.SUBJECT);
    }

    @Test
    public void rejectsAnIssuedAtBeyondTheClockSkew() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.issuedAt = Instant.now().plusSeconds(120);
            claims.expiresAt = Instant.now().plusSeconds(300);
        });

        assertFailed(token, NONCE);
    }

    @Test
    public void rejectsATokenFromAnotherIssuer() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.issuer = "https://evil.example.com";
        });

        assertFailed(token, NONCE);
    }

    @Test
    public void rejectsAnExpiredTokenOutsideTheClockSkew() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.issuedAt = Instant.now().minusSeconds(600);
            claims.expiresAt = Instant.now().minusSeconds(120);
        });

        assertFailed(token, NONCE);
    }

    @Test
    public void requiresAnExpirationClaim() {
        Jwt claims = Jwt.withTokenValue("local validation fixture")
                .header("alg", "RS256")
                .issuer("https://accounts.google.com")
                .audience(List.of(GoogleTestKeys.AUDIENCE))
                .subject(GoogleTestKeys.SUBJECT)
                .issuedAt(Instant.now().minusSeconds(5))
                .build();

        var result = GoogleIdTokenValidators.forAudience(GoogleTestKeys.AUDIENCE).validate(claims);

        assertThat(result.hasErrors()).isTrue();
    }

    @Test
    public void rejectsATokenSignedByAnUnknownKey() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.key = GoogleTestKeys.keyB();
        });

        assertFailed(token, NONCE);
    }

    @Test
    public void rejectsAnUnsignedTokenWithAlgNone() {
        String header = base64Url("{\"alg\":\"none\",\"typ\":\"JWT\"}");
        String payload = base64Url("{\"iss\":\"https://accounts.google.com\","
                + "\"aud\":\"" + GoogleTestKeys.AUDIENCE + "\","
                + "\"sub\":\"" + GoogleTestKeys.SUBJECT + "\","
                + "\"iat\":" + Instant.now().getEpochSecond() + ","
                + "\"exp\":" + Instant.now().plusSeconds(300).getEpochSecond() + ","
                + "\"nonce\":\"" + NONCE + "\"}");

        assertFailed(header + "." + payload + ".", NONCE);
    }

    @Test
    public void rejectsAMismatchedNonce() {
        assertFailed(GoogleTestKeys.token("another-nonce"), NONCE);
        assertFailed(GoogleTestKeys.token("another-nonce"), null);
    }

    @Test
    public void rejectsATokenWithoutSubject() {
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.subject = null;
        });

        assertFailed(token, NONCE);
    }

    @Test
    public void rejectsOversizedAndMalformedTokens() {
        assertFailed("x".repeat(9000), NONCE);
        assertFailed("not-a-jwt", NONCE);
        assertFailed(null, NONCE);
    }

    @Test
    public void truncatesLongDisplayNamesWithoutSplittingUtf16SurrogatePairs() {
        String rawName = "a".repeat(59) + "\uD83D\uDE00";
        String token = GoogleTestKeys.token(claims -> {
            claims.nonce = NONCE;
            claims.mutate = builder -> builder.claim("name", rawName);
        });

        GoogleIdTokenClaims verified = verifier.verify(token, NONCE);

        assertThat(verified.name()).isEqualTo("a".repeat(59));
        assertThat(Character.isHighSurrogate(verified.name().charAt(verified.name().length() - 1))).isFalse();
    }

    private void assertFailed(String token, String nonce) {
        assertThatThrownBy(() -> verifier.verify(token, nonce))
                .isInstanceOf(ApiException.class)
                .satisfies(exception -> assertThat(((ApiException) exception).getCode())
                        .isEqualTo(ApiErrorCode.GOOGLE_SIGN_IN_FAILED));
    }

    private static String base64Url(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static JwtDecoder decoder(RSAKey key) {
        return decoder(key, List.of(GoogleTestKeys.ANDROID_CLIENT_ID), null);
    }

    private static JwtDecoder decoder(RSAKey key, List<String> androidClientIds,
                                      List<String> issuers) {
        try {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(
                            (java.security.interfaces.RSAPublicKey) key.toRSAPublicKey())
                    .build();
            decoder.setJwtValidator(issuers == null
                    ? GoogleIdTokenValidators.forAudience(GoogleTestKeys.AUDIENCE, androidClientIds)
                    : GoogleIdTokenValidators.forAudience(GoogleTestKeys.AUDIENCE, androidClientIds, issuers));
            return decoder;
        } catch (com.nimbusds.jose.JOSEException exception) {
            throw new IllegalStateException("Could not expose the test public key", exception);
        }
    }
}
