package com.nexachat.auth.google.support;

import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
/**
 * Validators applied to a Google ID token before any claim is trusted.
 *
 * <p>Beyond the stock signature and timestamp checks this enforces:
 * <ul>
 *   <li>the issuer is in the configured allow-list (Google's two accepted spellings by default);</li>
 *   <li>{@code aud} contains exactly this application's web client ID — a token
 *       minted for another client (even with ours added) is rejected;</li>
 *   <li>{@code azp}, when Google sets it, is one of our own clients (the web
 *       client or a configured Android client);</li>
 *   <li>{@code exp} is present;</li>
 *   <li>{@code iat} exists and is not in the future beyond the clock skew;</li>
 *   <li>{@code sub} is present.</li>
 * </ul>
 */
public final class GoogleIdTokenValidators {

    /** Default accepted ID-token issuer spellings, in configuration/documentation order. */
    public static final List<String> DEFAULT_ISSUERS =
            List.of("accounts.google.com", "https://accounts.google.com");

    /** Backwards-compatible set of the default accepted issuer spellings. */
    public static final Set<String> ISSUERS =
            Set.of("accounts.google.com", "https://accounts.google.com");

    /** Tolerated client/server clock skew, applied to {@code exp}, {@code nbf} and {@code iat}. */
    public static final Duration CLOCK_SKEW = Duration.ofSeconds(60);

    private GoogleIdTokenValidators() {
    }

    /** @param audience the OAuth web client ID the Android app requested the token for */
    public static OAuth2TokenValidator<Jwt> forAudience(String audience) {
        return forAudience(audience, List.of(), DEFAULT_ISSUERS);
    }

    /**
     * @param audience         the OAuth web client ID the Android app requested the token for
     * @param androidClientIds additional trusted {@code azp} values (Android OAuth clients)
     */
    public static OAuth2TokenValidator<Jwt> forAudience(String audience,
                                                        List<String> androidClientIds) {
        return forAudience(audience, androidClientIds, DEFAULT_ISSUERS);
    }

    /**
     * @param audience         the OAuth web client ID the Android app requested the token for
     * @param androidClientIds additional trusted {@code azp} values (Android OAuth clients)
     * @param issuers          exact accepted {@code iss} claim values
     */
    public static OAuth2TokenValidator<Jwt> forAudience(String audience,
                                                        List<String> androidClientIds,
                                                        List<String> issuers) {
        if (audience == null || audience.isBlank()) {
            throw new IllegalArgumentException("Google web client ID is required");
        }
        if (issuers == null || issuers.isEmpty()
                || issuers.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException("nexachat.google.signin.issuer must contain a non-blank issuer");
        }
        Set<String> trustedIssuers = new LinkedHashSet<>();
        issuers.stream().map(String::trim).forEach(trustedIssuers::add);
        Set<String> trustedAuthorizedParties = new LinkedHashSet<>();
        trustedAuthorizedParties.add(audience);
        if (androidClientIds != null) {
            androidClientIds.stream()
                    .filter(value -> value != null && !value.isBlank())
                    .forEach(trustedAuthorizedParties::add);
        }

        JwtTimestampValidator timestampValidator = new JwtTimestampValidator(CLOCK_SKEW);
        OAuth2TokenValidator<Jwt> timestamp = jwt -> jwt.getExpiresAt() == null
                ? failure("ID token has no expiration time")
                : timestampValidator.validate(jwt);
        OAuth2TokenValidator<Jwt> issuer = jwt -> {
            String value = jwt.getClaimAsString("iss");
            return value != null && trustedIssuers.contains(value)
                    ? OAuth2TokenValidatorResult.success()
                    : failure("ID token issuer is not Google");
        };
        OAuth2TokenValidator<Jwt> audienceValidator = jwt -> {
            List<String> values = jwt.getAudience();
            // Exactly one audience: a token that also names another client is not ours.
            return values != null && values.size() == 1 && values.contains(audience)
                    ? OAuth2TokenValidatorResult.success()
                    : failure("ID token audience is not this app");
        };
        OAuth2TokenValidator<Jwt> authorizedParty = jwt -> {
            String azp = jwt.getClaimAsString("azp");
            if (azp == null || azp.isBlank()) {
                return OAuth2TokenValidatorResult.success();
            }
            return trustedAuthorizedParties.contains(azp)
                    ? OAuth2TokenValidatorResult.success()
                    : failure("ID token authorized party is not trusted");
        };
        OAuth2TokenValidator<Jwt> issuedAt = jwt -> {
            Instant value = jwt.getIssuedAt();
            if (value == null) {
                return failure("ID token has no issue time");
            }
            return value.isAfter(Instant.now().plus(CLOCK_SKEW))
                    ? failure("ID token issue time is in the future")
                    : OAuth2TokenValidatorResult.success();
        };
        OAuth2TokenValidator<Jwt> subject = jwt -> {
            String value = jwt.getSubject();
            return value != null && !value.isBlank()
                    ? OAuth2TokenValidatorResult.success()
                    : failure("ID token has no subject");
        };
        return new DelegatingOAuth2TokenValidator<>(
                timestamp, issuer, audienceValidator, authorizedParty, issuedAt, subject);
    }

    private static OAuth2TokenValidatorResult failure(String description) {
        return OAuth2TokenValidatorResult.failure(
                new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, description, null));
    }
}
