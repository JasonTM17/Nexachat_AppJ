package com.nexachat.social.support;

import com.nexachat.auth.config.JwtProperties;
import org.springframework.stereotype.Component;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;
/** Authenticates a browser cookie's refresh credential and its sign-out proof as one value. */
@Component
public final class ProtectedSocialCookie {
    private static final String VERSION = "v1";
    private static final String HMAC = "HmacSHA256";
    private static final int PROOF_LENGTH = 43;
    private static final int TOKEN_LENGTH = 64;
    private static final int COOKIE_LENGTH = VERSION.length() + 3 + TOKEN_LENGTH + 2 * PROOF_LENGTH;
    private static final Pattern PROOF = Pattern.compile("[A-Za-z0-9_-]{" + PROOF_LENGTH + "}");
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{" + TOKEN_LENGTH + "}");
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec cookieKey;

    @org.springframework.beans.factory.annotation.Autowired
    public ProtectedSocialCookie(JwtProperties properties) {
        this(properties, "nexachat/social/protected-cookie/v1");
    }

    /** Independent key prevents a Social session from being used as an Admin cookie. */
    public static ProtectedSocialCookie forAdmin(JwtProperties properties) {
        return new ProtectedSocialCookie(properties, "nexachat/admin/protected-cookie/v1");
    }

    private ProtectedSocialCookie(JwtProperties properties, String context) {
        SecretKeySpec rootKey = new SecretKeySpec(properties.secret().getBytes(StandardCharsets.UTF_8), HMAC);
        cookieKey = new SecretKeySpec(mac(rootKey, context), HMAC);
    }

    public String newProof() {
        byte[] proof = new byte[32];
        RANDOM.nextBytes(proof);
        return ENCODER.encodeToString(proof);
    }

    public String encode(String refreshToken, String proof) {
        if (refreshToken == null || !TOKEN.matcher(refreshToken).matches() || !isProof(proof)) {
            throw new IllegalArgumentException("Invalid protected cookie material");
        }
        String payload = VERSION + "." + refreshToken + "." + proof;
        return payload + "." + ENCODER.encodeToString(mac(cookieKey, payload));
    }

    public Value decode(String cookie) {
        if (cookie == null || cookie.length() != COOKIE_LENGTH) {
            return null;
        }
        String[] parts = cookie.split("\\.", -1);
        if (parts.length != 4 || !VERSION.equals(parts[0])
                || !TOKEN.matcher(parts[1]).matches() || !isProof(parts[2]) || !isProof(parts[3])) {
            return null;
        }
        String payload = cookie.substring(0, cookie.lastIndexOf('.'));
        String expected = ENCODER.encodeToString(mac(cookieKey, payload));
        return matches(expected, parts[3]) ? new Value(parts[1], parts[2]) : null;
    }

    public static boolean matches(String expected, String presented) {
        return isProof(expected) && isProof(presented) && MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII), presented.getBytes(StandardCharsets.US_ASCII));
    }

    public static boolean isProof(String value) {
        return value != null && PROOF.matcher(value).matches();
    }

    private static byte[] mac(SecretKeySpec key, String value) {
        try {
            Mac mac = Mac.getInstance(HMAC);
            mac.init(key);
            return mac.doFinal(value.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Could not authenticate the browser cookie", exception);
        }
    }

    public record Value(String refreshToken, String proof) { }
}
