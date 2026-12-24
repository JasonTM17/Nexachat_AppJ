package com.nexachat.admin.support;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
/**
 * RFC 6238 TOTP (HMAC-SHA1, 6 digits, 30-second period) with RFC 4648 base32
 * secrets, matching standard authenticator apps.
 */
public final class TotpCodec {

    public static final int DIGITS = 6;
    public static final int PERIOD_SECONDS = 30;
    public static final int DEFAULT_WINDOW = 1;
    private static final String BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final SecureRandom RANDOM = new SecureRandom();

    private TotpCodec() {
    }

    /** 160-bit secret encoded as unpadded base32 (32 characters). */
    public static String generateSecret() {
        byte[] secret = new byte[20];
        RANDOM.nextBytes(secret);
        return base32Encode(secret);
    }

    public static long currentStep(long epochSeconds) {
        return Math.floorDiv(epochSeconds, PERIOD_SECONDS);
    }

    /** Code for an explicit time step; public for verification tests. */
    public static String codeAt(String secret, long step) {
        byte[] key = base32Decode(secret);
        byte[] counter = ByteBuffer.allocate(8).putLong(step).array();
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(counter);
            int offset = hash[hash.length - 1] & 0x0f;
            int binary = ((hash[offset] & 0x7f) << 24)
                    | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8)
                    | (hash[offset + 3] & 0xff);
            int otp = binary % 1_000_000;
            return String.format(Locale.ROOT, "%06d", otp);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA1 unavailable", e);
        }
    }

    /**
     * Returns the matched time step within +/- {@code window} around {@code step},
     * or {@code -1} when the code is malformed or does not match.
     */
    public static long verify(String secret, String code, long step, int window) {
        if (code == null || !code.matches("[0-9]{6}") || secret == null || secret.isBlank()) {
            return -1L;
        }
        int safeWindow = Math.max(0, window);
        long matched = matchesAt(secret, code, step);
        if (matched >= 0) {
            return matched;
        }
        for (int offset = 1; offset <= safeWindow; offset++) {
            long past = matchesAt(secret, code, step - offset);
            if (past >= 0) {
                return past;
            }
            long future = matchesAt(secret, code, step + offset);
            if (future >= 0) {
                return future;
            }
        }
        return -1L;
    }

    /** Fixed-time compare for one candidate step. */
    private static long matchesAt(String secret, String code, long step) {
        if (step < 0) {
            return -1L;
        }
        String candidate = codeAt(secret, step);
        return MessageDigest.isEqual(
                candidate.getBytes(StandardCharsets.US_ASCII),
                code.getBytes(StandardCharsets.US_ASCII)) ? step : -1L;
    }

    public static String otpauthUri(String secret, String issuer, String accountName) {
        String encodedIssuer = urlEncode(issuer);
        String label = encodedIssuer + ":" + urlEncode(accountName == null || accountName.isBlank()
                ? "staff" : accountName);
        return "otpauth://totp/" + label
                + "?secret=" + secret
                + "&issuer=" + encodedIssuer
                + "&algorithm=SHA1&digits=" + DIGITS + "&period=" + PERIOD_SECONDS;
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    static String base32Encode(byte[] data) {
        StringBuilder out = new StringBuilder();
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                out.append(BASE32_ALPHABET.charAt((buffer >> (bitsLeft - 5)) & 0x1f));
                bitsLeft -= 5;
            }
        }
        if (bitsLeft > 0) {
            out.append(BASE32_ALPHABET.charAt((buffer << (5 - bitsLeft)) & 0x1f));
        }
        return out.toString();
    }

    static byte[] base32Decode(String encoded) {
        String clean = encoded == null ? "" : encoded.replace("=", "")
                .replace(" ", "").replace("-", "").toUpperCase(Locale.ROOT);
        if (clean.isEmpty()) {
            throw new IllegalArgumentException("Empty base32 secret");
        }
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int buffer = 0;
        int bitsLeft = 0;
        for (int i = 0; i < clean.length(); i++) {
            int value = BASE32_ALPHABET.indexOf(clean.charAt(i));
            if (value < 0) {
                throw new IllegalArgumentException("Invalid base32 character");
            }
            buffer = (buffer << 5) | value;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                out.write((buffer >> (bitsLeft - 8)) & 0xff);
                bitsLeft -= 8;
            }
        }
        return out.toByteArray();
    }
}
