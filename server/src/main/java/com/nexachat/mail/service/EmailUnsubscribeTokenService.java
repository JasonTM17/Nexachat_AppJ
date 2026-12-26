package com.nexachat.mail.service;

import com.nexachat.mail.config.MailProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

/**
 * Signs and verifies stateless HMAC-SHA256 tokens for RFC 8058 one-click email
 * unsubscribe links. Falls back to a domain-separated derivation of
 * {@code nexachat.jwt.secret} when {@code NEXACHAT_MAIL_UNSUBSCRIBE_SECRET} is
 * unset so zero new required secrets are needed in production.
 */
@Service
public class EmailUnsubscribeTokenService {

    static final String VERSION = "v1";
    static final long MAX_TOKEN_AGE_SECONDS = Duration.ofDays(365).toSeconds();
    private static final String DEFAULT_PUBLIC_API_BASE = "https://api.nexachat.io.vn";
    private static final String KEY_DOMAIN = "nexachat:mail:unsubscribe:v1:";
    private static final Base64.Encoder B64_ENC = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder B64_DEC = Base64.getUrlDecoder();

    private final byte[] hmacKey;
    private final String publicApiBaseUrl;
    private final Clock clock;

    @Autowired
    public EmailUnsubscribeTokenService(
            MailProperties mailProperties,
            @Value("${nexachat.jwt.secret:}") String jwtSecret,
            Clock clock) {
        this(
                resolveSecret(mailProperties == null ? null : mailProperties.unsubscribeSecret(), jwtSecret),
                mailProperties == null ? null : mailProperties.publicApiBaseUrl(),
                clock);
    }

    public EmailUnsubscribeTokenService(String secret, String publicApiBaseUrl, Clock clock) {
        this.hmacKey = deriveKey(secret);
        this.publicApiBaseUrl = normalizeBaseUrl(publicApiBaseUrl);
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    public String createToken(UUID userId) {
        if (userId == null) {
            throw new IllegalArgumentException("userId must not be null");
        }
        long issuedAt = clock.instant().getEpochSecond();
        String uidPart = B64_ENC.encodeToString(uuidToBytes(userId));
        String tsPart = B64_ENC.encodeToString(longToBytes(issuedAt));
        String payload = VERSION + "." + uidPart + "." + tsPart;
        String sigPart = B64_ENC.encodeToString(sign(payload));
        return payload + "." + sigPart;
    }

    public Optional<UUID> verifyAndExtractUserId(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String[] parts = token.trim().split("\\.");
        if (parts.length != 4 || !VERSION.equals(parts[0])) {
            return Optional.empty();
        }
        String payload = parts[0] + "." + parts[1] + "." + parts[2];
        byte[] providedSig;
        byte[] uidBytes;
        byte[] tsBytes;
        try {
            uidBytes = B64_DEC.decode(parts[1]);
            tsBytes = B64_DEC.decode(parts[2]);
            providedSig = B64_DEC.decode(parts[3]);
        } catch (IllegalArgumentException ignored) {
            return Optional.empty();
        }
        if (uidBytes.length != 16 || tsBytes.length != 8 || providedSig.length != 32) {
            return Optional.empty();
        }
        byte[] expectedSig = sign(payload);
        if (!MessageDigest.isEqual(expectedSig, providedSig)) {
            return Optional.empty();
        }
        long issuedAt = ByteBuffer.wrap(tsBytes).getLong();
        long now = clock.instant().getEpochSecond();
        if (issuedAt > now + 300L || now - issuedAt > MAX_TOKEN_AGE_SECONDS) {
            return Optional.empty();
        }
        ByteBuffer buf = ByteBuffer.wrap(uidBytes);
        return Optional.of(new UUID(buf.getLong(), buf.getLong()));
    }

    public String buildUnsubscribeUrl(UUID userId) {
        String token = createToken(userId);
        return publicApiBaseUrl + "/api/v1/mail/unsubscribe?token="
                + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    private byte[] sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(hmacKey, "HmacSHA256"));
            return mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
        }
    }

    private static byte[] deriveKey(String secret) {
        String source = (secret == null || secret.isBlank()) ? "nexachat-ephemeral-fallback" : secret.trim();
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return sha.digest((KEY_DOMAIN + source).getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String resolveSecret(String unsubscribeSecret, String jwtSecret) {
        if (unsubscribeSecret != null && !unsubscribeSecret.isBlank()) {
            return unsubscribeSecret;
        }
        return jwtSecret;
    }

    private static String normalizeBaseUrl(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PUBLIC_API_BASE;
        }
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://localhost")) {
            return DEFAULT_PUBLIC_API_BASE;
        }
        return trimmed;
    }

    private static byte[] uuidToBytes(UUID id) {
        ByteBuffer buf = ByteBuffer.allocate(16);
        buf.putLong(id.getMostSignificantBits());
        buf.putLong(id.getLeastSignificantBits());
        return buf.array();
    }

    private static byte[] longToBytes(long value) {
        return ByteBuffer.allocate(8).putLong(value).array();
    }
}
