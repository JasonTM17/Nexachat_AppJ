package com.nexachat.call.support;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.lang.Nullable;
import com.nexachat.call.config.CallIceConfig;
/**
 * Builds the authenticated TURN {@link CallIceConfig.IceServer} from operator
 * configuration, following the coturn "TURN REST API" ephemeral credential
 * scheme when only a shared secret is configured:
 *
 * <ul>
 *   <li>static mode: {@code turn-username} + {@code turn-credential} pass
 *       through verbatim (managed relay accounts);</li>
 *   <li>ephemeral mode: {@code turn-shared-secret} produces
 *       {@code username = "<expiryEpochSeconds>:nexachat"} and
 *       {@code credential = base64(HMAC-SHA1(secret, username))} scoped to
 *       {@code ttlSeconds} against the caller's {@link Clock}, so no
 *       long-lived password sits in environment vars and long-lived JVMs
 *       never emit expired credentials.</li>
 * </ul>
 *
 * Returns {@code null} when no TURN URL is configured, leaving plain STUN
 * exactly as before.
 */
public final class TurnCredentials {

    /** Coturn REST identity segment; the username before the colon. */
    private static final String IDENTITY = "nexachat";
    /** Default ephemeral credential lifetime matching {@code CallIceConfig.ttlSeconds()} (1 hour). */
    public static final long DEFAULT_TTL_SECONDS = 3600L;

    private TurnCredentials() {
    }

    @Nullable
    public static CallIceConfig.IceServer turnServer(
            @Nullable String turnUrls,
            @Nullable String turnUsername,
            @Nullable String turnCredential,
            @Nullable String turnSharedSecret) {
        return turnServer(turnUrls, turnUsername, turnCredential, turnSharedSecret,
                DEFAULT_TTL_SECONDS, Clock.systemUTC());
    }

    @Nullable
    public static CallIceConfig.IceServer turnServer(
            @Nullable String turnUrls,
            @Nullable String turnUsername,
            @Nullable String turnCredential,
            @Nullable String turnSharedSecret,
            long ttlSeconds,
            @Nullable Clock clock) {
        List<String> urls = splitUrls(turnUrls);
        if (urls.isEmpty()) {
            return null;
        }
        String username = trimToNull(turnUsername);
        String credential = trimToNull(turnCredential);
        String secret = trimToNull(turnSharedSecret);
        if (secret != null && (username == null || credential == null)) {
            // Ephemeral coturn credentials: username carries the expiry window.
            String identity = username != null ? username : IDENTITY;
            long effectiveTtl = Math.max(1L, ttlSeconds);
            Instant now = clock != null ? clock.instant() : Instant.now();
            username = (now.getEpochSecond() + effectiveTtl) + ":" + identity;
            credential = ephemeralCredential(secret, username);
        }
        if (username == null || credential == null) {
            // TURN without authentication is legal for open relays.
            return new CallIceConfig.IceServer(urls);
        }
        return new CallIceConfig.IceServer(urls, username, credential);
    }

    /** {@code base64(HMAC-SHA1(secret, username))} per the coturn REST scheme. */
    public static String ephemeralCredential(String secret, String username) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            byte[] digest = mac.doFinal(username.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(digest);
        } catch (NoSuchAlgorithmException | InvalidKeyException exception) {
            throw new IllegalStateException("HMAC-SHA1 unavailable for TURN credentials", exception);
        }
    }

    private static List<String> splitUrls(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        return Arrays.stream(raw.split(","))
                .map(String::trim)
                .filter(url -> !url.isEmpty())
                .toList();
    }

    @Nullable
    private static String trimToNull(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }
}
