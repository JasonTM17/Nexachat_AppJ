package com.nexachat.bot.delivery;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Focused crypto evidence for plan 03-09 Task 1: stable 32-byte base64
 * deployment key, fresh 12-byte nonces, 128-bit GCM tag, AAD binding of bot id
 * plus key version, fail-closed corruption/wrong-key/missing-key behavior, no
 * random/JWT/plaintext fallback, secret alphabet bounds and redacted output.
 */
class WebhookSecretCipherTest {

    private static final String SECRET = "secret_ABC-123_xyz";

    private static String base64Key(int seed) {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (seed + i);
        }
        return Base64.getEncoder().encodeToString(key);
    }

    private static BotDeliveryProperties properties(String key) {
        BotDeliveryProperties properties = new BotDeliveryProperties();
        properties.getEncryption().setKey(key);
        properties.validate();
        return properties;
    }

    private static WebhookSecretCipher cipher(String key) {
        return new WebhookSecretCipher(properties(key));
    }

    @Test
    void encryptsWithStableKeyFreshNonceAndFullTagAndDecryptsRoundTrip() {
        WebhookSecretCipher cipher = cipher(base64Key(1));
        UUID botId = UUID.randomUUID();

        assertThat(cipher.isKeyAvailable()).isTrue();
        assertThat(cipher.keyVersion()).isEqualTo(1);

        WebhookSecretCipher.EncryptedSecret first = cipher.encrypt(botId, SECRET);
        WebhookSecretCipher.EncryptedSecret second = cipher.encrypt(botId, SECRET);

        assertThat(first.nonce()).hasSize(12);
        assertThat(second.nonce()).hasSize(12);
        assertThat(first.nonce()).isNotEqualTo(second.nonce());
        // AES-GCM output is plaintext bytes plus a 128-bit (16-byte) tag.
        assertThat(first.ciphertext()).hasSize(SECRET.getBytes(StandardCharsets.UTF_8).length + 16);
        assertThat(first.ciphertext()).isNotEqualTo(SECRET.getBytes(StandardCharsets.UTF_8));
        assertThat(new String(first.ciphertext(), StandardCharsets.UTF_8)).doesNotContain(SECRET);
        assertThat(first.keyVersion()).isEqualTo(1);
        assertThat(first.toString()).doesNotContain(SECRET)
                .contains("<redacted>");

        assertThat(cipher.decrypt(botId, 1, first.ciphertext(), first.nonce()))
                .contains(SECRET);
        assertThat(cipher.decrypt(botId, 1, second.ciphertext(), second.nonce()))
                .contains(SECRET);

        // A fresh instance over the same stable deployment key (e.g. restart/replica)
        // decrypts prior ciphertext identically.
        WebhookSecretCipher replica = cipher(base64Key(1));
        assertThat(replica.decrypt(botId, 1, first.ciphertext(), first.nonce()))
                .contains(SECRET);
    }

    @Test
    void aadBindsBotIdAndKeyVersionAndWrongKeyFailsClosed() {
        WebhookSecretCipher cipher = cipher(base64Key(1));
        UUID botId = UUID.randomUUID();
        WebhookSecretCipher.EncryptedSecret encrypted = cipher.encrypt(botId, SECRET);

        assertThat(cipher.decrypt(UUID.randomUUID(), encrypted.keyVersion(),
                encrypted.ciphertext(), encrypted.nonce())).isEmpty();
        assertThat(cipher.decrypt(botId, encrypted.keyVersion() + 1,
                encrypted.ciphertext(), encrypted.nonce())).isEmpty();
        assertThat(cipher.decrypt(botId, 0,
                encrypted.ciphertext(), encrypted.nonce())).isEmpty();

        WebhookSecretCipher wrongKey = cipher(base64Key(99));
        assertThat(wrongKey.isKeyAvailable()).isTrue();
        assertThat(wrongKey.decrypt(botId, encrypted.keyVersion(),
                encrypted.ciphertext(), encrypted.nonce())).isEmpty();
    }

    @Test
    void corruptedCiphertextTagOrNonceNeverDecrypts() {
        WebhookSecretCipher cipher = cipher(base64Key(1));
        UUID botId = UUID.randomUUID();
        WebhookSecretCipher.EncryptedSecret encrypted = cipher.encrypt(botId, SECRET);

        byte[] tamperedCiphertext = encrypted.ciphertext();
        tamperedCiphertext[tamperedCiphertext.length - 1] ^= 0x01;
        assertThat(cipher.decrypt(botId, encrypted.keyVersion(), tamperedCiphertext,
                encrypted.nonce())).isEmpty();

        byte[] tamperedBody = encrypted.ciphertext();
        tamperedBody[0] ^= 0x01;
        assertThat(cipher.decrypt(botId, encrypted.keyVersion(), tamperedBody,
                encrypted.nonce())).isEmpty();

        byte[] wrongNonce = encrypted.nonce();
        wrongNonce[0] ^= 0x01;
        assertThat(cipher.decrypt(botId, encrypted.keyVersion(), encrypted.ciphertext(),
                wrongNonce)).isEmpty();

        assertThat(cipher.decrypt(botId, encrypted.keyVersion(), encrypted.ciphertext(),
                new byte[11])).isEmpty();
        assertThat(cipher.decrypt(botId, encrypted.keyVersion(), encrypted.ciphertext(),
                new byte[13])).isEmpty();
        assertThat(cipher.decrypt(botId, encrypted.keyVersion(), encrypted.ciphertext(),
                null)).isEmpty();
        assertThat(cipher.decrypt(botId, encrypted.keyVersion(), new byte[0],
                encrypted.nonce())).isEmpty();
        assertThat(cipher.decrypt(botId, encrypted.keyVersion(), null,
                encrypted.nonce())).isEmpty();
    }

    @Test
    void missingKeyHasNoRandomJwtOrPlaintextFallback() {
        WebhookSecretCipher cipher = cipher("");
        UUID botId = UUID.randomUUID();

        assertThat(cipher.isKeyAvailable()).isFalse();
        assertThatThrownBy(() -> cipher.encrypt(botId, SECRET))
                .isInstanceOf(WebhookSecretCipher.KeyUnavailableException.class);
        assertThat(cipher.decrypt(botId, 1, new byte[32], new byte[12])).isEmpty();

        // Blank configured properties stay allowed at startup (poll/reply-only
        // deployments) and never synthesize a key from another secret source.
        assertThat(properties("").getEncryption().isConfigured()).isFalse();
        assertThat(properties("").toString()).contains("key=<empty>");
    }

    @Test
    void malformedSuppliedKeyFailsStartupValidationAndMaskedInToString() {
        BotDeliveryProperties malformed = new BotDeliveryProperties();
        malformed.getEncryption().setKey("not-valid-base64!!");
        assertThatThrownBy(malformed::validate).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WebhookSecretCipher(malformed))
                .isInstanceOf(IllegalArgumentException.class);

        BotDeliveryProperties shortKey = new BotDeliveryProperties();
        shortKey.getEncryption().setKey(Base64.getEncoder().encodeToString(new byte[31]));
        assertThatThrownBy(shortKey::validate).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new WebhookSecretCipher(shortKey))
                .isInstanceOf(IllegalArgumentException.class);

        BotDeliveryProperties configured = properties(base64Key(7));
        assertThat(configured.toString()).doesNotContain(base64Key(7))
                .contains("key=<redacted>");

        WebhookSecretCipher cipher = new WebhookSecretCipher(configured);
        UUID botId = UUID.randomUUID();
        Optional<String> decrypted = cipher.decrypt(botId, 1, new byte[32], new byte[12]);
        assertThat(decrypted).isEmpty();
    }

    @Test
    void secretAlphabetExactBoundsAndInvalidSecretsRejected() {
        assertThat(WebhookSecretCipher.isValidSecret("a")).isTrue();
        assertThat(WebhookSecretCipher.isValidSecret("A".repeat(256))).isTrue();
        assertThat(WebhookSecretCipher.isValidSecret("Az09_-")).isTrue();
        for (String invalid : Arrays.asList(null, "", "a".repeat(257), "bad secret",
                "bad!", "secret.value", "secret/token", "sécrét", "secret\u0000")) {
            assertThat(WebhookSecretCipher.isValidSecret(invalid)).as(String.valueOf(invalid)).isFalse();
        }

        WebhookSecretCipher cipher = cipher(base64Key(1));
        UUID botId = UUID.randomUUID();
        assertThatThrownBy(() -> cipher.encrypt(botId, ""))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.encrypt(botId, "bad secret"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.encrypt(null, SECRET))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
