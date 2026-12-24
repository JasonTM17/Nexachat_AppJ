package com.nexachat.admin.support;

import com.nexachat.auth.config.JwtProperties;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
class AdminMfaCryptoTest {

    private static final JwtProperties JWT =
            new JwtProperties("test-secret-at-least-32-bytes-long-value", 900, 14);

    @Test
    void encryptsWithRandomIvAndDecryptsRoundTripWithoutExposingPlaintext() {
        AdminMfaCrypto crypto = new AdminMfaCrypto(JWT);
        String secret = TotpCodec.generateSecret();

        String first = crypto.encrypt(secret);
        String second = crypto.encrypt(secret);

        assertThat(first).startsWith("v1:").doesNotContain(secret);
        assertThat(second).isNotEqualTo(first);
        assertThat(crypto.decrypt(first)).isEqualTo(secret);
        assertThat(crypto.decrypt(second)).isEqualTo(secret);
    }

    @Test
    void ciphertextIsBoundToKeyAndRejectsTampering() {
        AdminMfaCrypto crypto = new AdminMfaCrypto(JWT);
        AdminMfaCrypto otherKey = new AdminMfaCrypto(
                new JwtProperties("another-secret-at-least-32-bytes-long", 900, 14));
        String encrypted = crypto.encrypt("JBSWY3DPEHPK3PXP");

        assertThatThrownBy(() -> otherKey.decrypt(encrypted))
                .isInstanceOf(IllegalStateException.class);
        char tampered = encrypted.charAt(encrypted.length() - 2) == 'A' ? 'B' : 'A';
        String broken = encrypted.substring(0, encrypted.length() - 2) + tampered
                + encrypted.charAt(encrypted.length() - 1);
        assertThatThrownBy(() -> crypto.decrypt(broken))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> crypto.decrypt("v2:whatever"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void recoveryCodeHashIsKeyedStableAndNotPlaintext() {
        AdminMfaCrypto crypto = new AdminMfaCrypto(JWT);
        AdminMfaCrypto otherKey = new AdminMfaCrypto(
                new JwtProperties("another-secret-at-least-32-bytes-long", 900, 14));
        String hash = crypto.recoveryCodeHash("ABCD2345");
        assertThat(hash).hasSize(64).doesNotContain("ABCD2345");
        assertThat(crypto.recoveryCodeHash("ABCD2345")).isEqualTo(hash);
        assertThat(otherKey.recoveryCodeHash("ABCD2345")).isNotEqualTo(hash);
    }
}
