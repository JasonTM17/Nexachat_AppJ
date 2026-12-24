package com.nexachat.admin.support;

import com.nexachat.auth.config.JwtProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
/**
 * Authenticated encryption for stored admin TOTP secrets.
 *
 * <p>The AES-256-GCM key is derived with HKDF-SHA256 from the existing server
 * JWT secret using the independent context string {@code nexachat/admin/mfa/totp/v1},
 * so no new operator secret is required and a JWT signing key cannot be used
 * directly for ciphertext decryption. Ciphertext layout is
 * {@code v1:<base64url(1-byte version || 12-byte IV || ciphertext+tag)>}.
 */
@Component
public class AdminMfaCrypto {

    private static final String CONTEXT = "nexachat/admin/mfa/totp/v1";
    private static final String RECOVERY_CONTEXT = "nexachat/admin/mfa/recovery/v1";
    private static final String HKDF_SALT = "nexachat-admin-mfa-salt";
    private static final String AAD = "nexachat-admin-mfa-totp-v1";
    private static final byte FORMAT_VERSION = 1;
    private static final String PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SecretKeySpec key;
    private final SecretKeySpec recoveryKey;

    @Autowired
    public AdminMfaCrypto(JwtProperties properties) {
        if (properties == null || properties.secret() == null || properties.secret().isBlank()) {
            throw new IllegalStateException("nexachat.jwt.secret is required to encrypt admin MFA secrets");
        }
        byte[] secret = properties.secret().getBytes(StandardCharsets.UTF_8);
        byte[] derived = hkdfSha256(secret, HKDF_SALT, CONTEXT, 32);
        this.key = new SecretKeySpec(derived, "AES");
        this.recoveryKey = new SecretKeySpec(
                hkdfSha256(secret, HKDF_SALT, RECOVERY_CONTEXT, 32), "HmacSHA256");
    }

    /** Keyed hash for single-use recovery codes (never stored in plaintext). */
    public String recoveryCodeHash(String normalizedCode) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(recoveryKey);
            byte[] digest = mac.doFinal(normalizedCode.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    public String encrypt(String plaintext) {
        if (plaintext == null) {
            throw new IllegalArgumentException("plaintext must not be null");
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(AAD.getBytes(StandardCharsets.UTF_8));
            byte[] ciphertext = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[1 + IV_BYTES + ciphertext.length];
            payload[0] = FORMAT_VERSION;
            System.arraycopy(iv, 0, payload, 1, IV_BYTES);
            System.arraycopy(ciphertext, 0, payload, 1 + IV_BYTES, ciphertext.length);
            return PREFIX + ENCODER.encodeToString(payload);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Could not encrypt admin MFA secret", e);
        }
    }

    public String decrypt(String encoded) {
        if (encoded == null || !encoded.startsWith(PREFIX)) {
            throw new IllegalStateException("Unsupported admin MFA secret encoding");
        }
        try {
            byte[] payload = DECODER.decode(encoded.substring(PREFIX.length()));
            if (payload.length < 1 + IV_BYTES + 16 || payload[0] != FORMAT_VERSION) {
                throw new IllegalStateException("Malformed admin MFA secret encoding");
            }
            byte[] iv = Arrays.copyOfRange(payload, 1, 1 + IV_BYTES);
            byte[] ciphertext = Arrays.copyOfRange(payload, 1 + IV_BYTES, payload.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(AAD.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Could not decrypt admin MFA secret", e);
        }
    }

    /** Minimal single-block HKDF-SHA256 (32-byte output) using HMAC-SHA256. */
    private static byte[] hkdfSha256(byte[] ikm, String salt, String info, int length) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(salt.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] prk = mac.doFinal(ikm);
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            mac.update(info.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0x01);
            byte[] okm = mac.doFinal();
            return Arrays.copyOf(okm, length);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HKDF-SHA256 unavailable", e);
        }
    }
}
