package com.nexachat.bot.delivery;

import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * AES-256-GCM storage for a webhook receiver authentication secret.
 *
 * <p>The key is the stable 32-byte base64 deployment key
 * ({@code NEXACHAT_BOT_WEBHOOK_ENCRYPTION_KEY}); there is no random,
 * JWT-derived or plaintext fallback. Each encryption uses a fresh 12-byte
 * nonce, a 128-bit GCM tag and AAD binding the bot id and key version. A
 * missing key keeps polling/replies usable while encryption fails closed; a
 * malformed supplied key fails construction (and therefore startup), and a
 * wrong key makes every decrypt return empty. Neither the raw secret nor the
 * ciphertext ever appears in {@link #toString()} output.</p>
 */
@Component
public class WebhookSecretCipher {

    public static final int KEY_BYTES = 32;
    public static final int NONCE_BYTES = 12;
    public static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final BotDeliveryProperties properties;

    public WebhookSecretCipher(BotDeliveryProperties properties) {
        this.properties = Objects.requireNonNull(properties, "properties");
        // Validate any supplied key eagerly so a malformed deployment key fails startup.
        decodeConfiguredKey();
    }

    /** True when a valid 32-byte key is configured. A missing key keeps config fail-closed. */
    public boolean isKeyAvailable() {
        try {
            return requireKey().length == KEY_BYTES;
        } catch (KeyUnavailableException unavailable) {
            return false;
        }
    }

    /** Configured positive key version written beside ciphertext and bound into AAD. */
    public int keyVersion() {
        int version = properties.getEncryption().getKeyVersion();
        if (version < 1) {
            throw new IllegalStateException(
                    "nexachat.bot.delivery.encryption.key-version must be positive");
        }
        return version;
    }

    /** Encrypted secret material; {@code toString()} never exposes ciphertext or nonce bytes. */
    public record EncryptedSecret(byte[] ciphertext, byte[] nonce, int keyVersion) {
        public EncryptedSecret {
            ciphertext = ciphertext == null ? null : ciphertext.clone();
            nonce = nonce == null ? null : nonce.clone();
        }

        @Override
        public byte[] ciphertext() {
            return ciphertext == null ? null : ciphertext.clone();
        }

        @Override
        public byte[] nonce() {
            return nonce == null ? null : nonce.clone();
        }

        @Override
        public String toString() {
            return "EncryptedSecret[ciphertext=<redacted>, nonce=<redacted>, keyVersion="
                    + keyVersion + "]";
        }
    }

    /** Encrypts one validated webhook secret with the current deployment key version. */
    public EncryptedSecret encrypt(UUID botId, String secret) {
        if (botId == null) {
            throw new IllegalArgumentException("botId must not be null");
        }
        if (!isValidSecret(secret)) {
            throw new IllegalArgumentException("Webhook secret is invalid");
        }
        byte[] key = requireKey();
        int version = keyVersion();
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(botId, version));
            byte[] ciphertext = cipher.doFinal(secret.getBytes(StandardCharsets.UTF_8));
            return new EncryptedSecret(ciphertext, nonce, version);
        } catch (GeneralSecurityException failure) {
            throw new CipherFailureException();
        }
    }

    /**
     * Decrypts stored secret material. Any missing key, wrong key, wrong bot id,
     * wrong key version, malformed nonce or corrupted tag/ciphertext fails
     * closed by returning empty.
     */
    public Optional<String> decrypt(UUID botId, int keyVersion, byte[] ciphertext, byte[] nonce) {
        if (botId == null || ciphertext == null || ciphertext.length == 0
                || nonce == null || nonce.length != NONCE_BYTES || keyVersion < 1) {
            return Optional.empty();
        }
        final byte[] key;
        try {
            key = requireKey();
        } catch (KeyUnavailableException unavailable) {
            return Optional.empty();
        }
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(aad(botId, keyVersion));
            String secret = new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
            return isValidSecret(secret) ? Optional.of(secret) : Optional.empty();
        } catch (GeneralSecurityException | RuntimeException failure) {
            return Optional.empty();
        }
    }

    /** Secret alphabet: {@code [A-Za-z0-9_-]{1,256}}. */
    public static boolean isValidSecret(String secret) {
        return secret != null && secret.length() <= 256
                && PinnedWebhookTransport.SECRET_PATTERN.matcher(secret).matches();
    }

    private byte[] requireKey() {
        byte[] key;
        try {
            key = decodeConfiguredKey();
        } catch (IllegalArgumentException malformed) {
            throw new KeyUnavailableException();
        }
        if (key.length == 0) {
            throw new KeyUnavailableException();
        }
        return key;
    }

    private byte[] decodeConfiguredKey() {
        BotDeliveryProperties.Encryption encryption = properties.getEncryption();
        if (!encryption.isConfigured()) {
            return new byte[0];
        }
        byte[] decoded;
        try {
            decoded = Base64.getDecoder().decode(encryption.getKey().getBytes(StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException(
                    "nexachat.bot.delivery.encryption.key must be valid base64");
        }
        if (decoded.length != KEY_BYTES) {
            throw new IllegalArgumentException(
                    "nexachat.bot.delivery.encryption.key must decode to exactly 32 bytes");
        }
        return decoded;
    }

    private static byte[] aad(UUID botId, int keyVersion) {
        byte[] bot = botId.toString().getBytes(StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(bot.length + Integer.BYTES)
                .put(bot)
                .putInt(keyVersion)
                .array();
    }

    public static final class KeyUnavailableException extends RuntimeException {
        public KeyUnavailableException() {
            super("Webhook encryption key is not configured", null, false, false);
        }
    }

    public static final class CipherFailureException extends RuntimeException {
        public CipherFailureException() {
            super("Webhook secret encryption failed", null, false, false);
        }
    }
}
