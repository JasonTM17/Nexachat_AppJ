package com.nexachat.auth.support;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
public class BcryptBoundedPasswordEncoderTest {

    private static String bcryptShaped(int cost) {
        return String.format("$2a$%02d$", cost) + "a".repeat(53);
    }

    @Test
    public void rawBcryptEncodeThrowsAndMatchesSkips72ByteLimitOnCheckPath() {
        BCryptPasswordEncoder raw = new BCryptPasswordEncoder(4);
        String exact72 = "a".repeat(72);
        String hash72 = raw.encode(exact72);

        assertThatThrownBy(() -> raw.encode("a".repeat(73)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("72 bytes");

        // checkpw uses hashpwforcheck(..., skipValidation=true), so matches neither throws
        // nor fails closed — a 73-byte secret can match the 72-byte hash (prefix truncation).
        String over73 = exact72 + "x";
        assertThat(over73.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(72);
        assertThat(raw.matches(over73, hash72)).isTrue();

        BcryptBoundedPasswordEncoder bounded = new BcryptBoundedPasswordEncoder(raw);
        assertThat(bounded.matches(over73, hash72)).isFalse();
    }

    @Test
    public void wrapperMatchesAcceptsExactly72BytesAndRejectsLongerInput() {
        BCryptPasswordEncoder inner = new BCryptPasswordEncoder(4);
        BcryptBoundedPasswordEncoder encoder = new BcryptBoundedPasswordEncoder(inner);

        String exact72 = "a".repeat(72);
        assertThat(exact72.getBytes(StandardCharsets.UTF_8).length).isEqualTo(72);
        String hash72 = encoder.encode(exact72);
        assertThat(encoder.matches(exact72, hash72)).isTrue();

        String over73 = "a".repeat(73);
        assertThat(encoder.matches(over73, hash72)).isFalse();
    }

    @Test
    public void wrapperMatchesUsesUtf8ByteCountForMultiByteSecrets() {
        BCryptPasswordEncoder inner = new BCryptPasswordEncoder(4);
        BcryptBoundedPasswordEncoder encoder = new BcryptBoundedPasswordEncoder(inner);

        String thirtySixChars = "é".repeat(36);
        assertThat(thirtySixChars.getBytes(StandardCharsets.UTF_8).length).isEqualTo(72);
        String hash = encoder.encode(thirtySixChars);
        assertThat(encoder.matches(thirtySixChars, hash)).isTrue();

        String thirtySevenChars = "é".repeat(37);
        assertThat(thirtySevenChars.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(72);
        assertThat(encoder.matches(thirtySevenChars, hash)).isFalse();
    }

    @Test
    public void wrapperMatchesNullOrNulReturnsFalseWithoutThrowing() {
        BCryptPasswordEncoder inner = new BCryptPasswordEncoder(4);
        BcryptBoundedPasswordEncoder encoder = new BcryptBoundedPasswordEncoder(inner);
        String hash = encoder.encode("ok");

        assertThat(encoder.matches(null, hash)).isFalse();
        assertThat(encoder.matches("secret\u0000tail", hash)).isFalse();
    }

    @Test
    public void wrapperEncodeStillRejectsOverLongSecrets() {
        BcryptBoundedPasswordEncoder encoder =
                new BcryptBoundedPasswordEncoder(new BCryptPasswordEncoder(4));
        assertThatThrownBy(() -> encoder.encode("a".repeat(73)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("72 bytes");
    }

    @Test
    public void wrapperUpgradeEncodingDelegatesToWrappedEncoderInsteadOfInheritingDefaultFalse() {
        PasswordEncoder delegate = mock(PasswordEncoder.class);
        when(delegate.upgradeEncoding("encoded-hash")).thenReturn(true);
        BcryptBoundedPasswordEncoder encoder = new BcryptBoundedPasswordEncoder(delegate);

        assertThat(encoder.upgradeEncoding("encoded-hash")).isTrue();
        verify(delegate).upgradeEncoding("encoded-hash");
    }

    @Test
    public void wrapperUpgradeEncodingAtCostTenFlagsWeakerHashesButNotLegacyCostTwelve() {
        BcryptBoundedPasswordEncoder encoder =
                new BcryptBoundedPasswordEncoder(new BCryptPasswordEncoder(10));

        assertThat(encoder.upgradeEncoding(bcryptShaped(10))).isFalse();
        assertThat(encoder.upgradeEncoding(bcryptShaped(8))).isTrue();
        // Spring's upgradeEncoding only flags hashes weaker than the configured
        // strength, so legacy cost-12 hashes are detected separately by bcryptCost.
        assertThat(encoder.upgradeEncoding(bcryptShaped(12))).isFalse();
    }

    @Test
    public void wrapperCostTenHashesStillEnforceThe72ByteBound() {
        BcryptBoundedPasswordEncoder encoder =
                new BcryptBoundedPasswordEncoder(new BCryptPasswordEncoder(10));
        String exact72 = "a".repeat(72);
        String hash = encoder.encode(exact72);

        assertThat(hash).startsWith("$2a$10$").hasSize(60);
        assertThat(encoder.matches(exact72, hash)).isTrue();
        assertThat(encoder.matches(exact72 + "x", hash)).isFalse();
        assertThat(encoder.matches("secret123\u0000tail", hash)).isFalse();
    }

    @Test
    public void bcryptCostReadsTheEmbeddedWorkFactorAndRejectsNonBcryptValues() {
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost(bcryptShaped(10))).isEqualTo(10);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost(bcryptShaped(12))).isEqualTo(12);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost("$2b$11$" + "a".repeat(53))).isEqualTo(11);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost("$2y$09$" + "a".repeat(53))).isEqualTo(9);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost(new BCryptPasswordEncoder(4).encode("secret123")))
                .isEqualTo(4);

        assertThat(BcryptBoundedPasswordEncoder.bcryptCost(null)).isEqualTo(-1);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost("")).isEqualTo(-1);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost("stored-hash")).isEqualTo(-1);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost("$2a$12$short")).isEqualTo(-1);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost("$2a$1x$" + "a".repeat(53))).isEqualTo(-1);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost("$2a$12$" + "a".repeat(52) + "!")).isEqualTo(-1);
        assertThat(BcryptBoundedPasswordEncoder.bcryptCost("$1a$12$" + "a".repeat(53))).isEqualTo(-1);
    }
}
