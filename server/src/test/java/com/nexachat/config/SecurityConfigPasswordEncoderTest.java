package com.nexachat.config;

import com.nexachat.auth.support.BcryptBoundedPasswordEncoder;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Password encoder contract of {@link SecurityConfig}: owner-approved bcrypt
 * cost 10, still guarded by the bounded encoder, with upgrade detection left to
 * the wrapped {@code BCryptPasswordEncoder}.
 */
class SecurityConfigPasswordEncoderTest {

    private static PasswordEncoder passwordEncoder() {
        return new SecurityConfig(null, null, null, null, null, null, null, null, null).passwordEncoder();
    }

    @Test
    void configuredCostIsOwnerApprovedTenAndHashesCarryTheCostTenPrefix() {
        PasswordEncoder encoder = passwordEncoder();

        assertThat(SecurityConfig.PASSWORD_ENCODER_COST).isEqualTo(10);
        assertThat(encoder).isInstanceOf(BcryptBoundedPasswordEncoder.class);
        String hash = encoder.encode("secret123");
        assertThat(hash).startsWith("$2a$10$").hasSize(60);
        assertThat(encoder.matches("secret123", hash)).isTrue();
        assertThat(encoder.matches("wrong-password", hash)).isFalse();
    }

    @Test
    void encodedPasswordStillEnforcesThe72ByteBcryptBound() {
        PasswordEncoder encoder = passwordEncoder();

        assertThat(encoder.matches("a".repeat(73), encoder.encode("a".repeat(72)))).isFalse();
        assertThat(encoder.matches("secret123\u0000tail", encoder.encode("secret123"))).isFalse();
    }

    @Test
    void upgradeEncodingDelegatesStrengthComparisonsToBcrypt() {
        PasswordEncoder encoder = passwordEncoder();
        String legacyCost12 = "$2a$12$" + "a".repeat(53);
        String weakerCost8 = "$2a$08$" + "a".repeat(53);
        String currentCost10 = encoder.encode("secret123");

        assertThat(encoder.upgradeEncoding(currentCost10)).isFalse();
        assertThat(encoder.upgradeEncoding(weakerCost8)).isTrue();
        // BCryptPasswordEncoder(10) does not flag cost 12 as upgradable; login
        // rehashing detects that legacy stronger cost explicitly.
        assertThat(encoder.upgradeEncoding(legacyCost12)).isFalse();
    }
}
