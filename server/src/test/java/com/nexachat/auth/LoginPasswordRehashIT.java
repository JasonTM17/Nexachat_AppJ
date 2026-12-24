package com.nexachat.auth;

import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * BCrypt cost 10 + rehash-on-login contract against real PostgreSQL:
 * legacy cost-12 hashes keep verifying and are upgraded once on the next
 * successful login, failed or suspended sign-ins never rewrite the hash, new
 * credentials are written at cost 10, and the conditional upgrade never
 * overwrites a concurrent password change, deletion, or suspension.
 */
public class LoginPasswordRehashIT extends SecurityITBase {

    private static final String PASSWORD = "secret123";

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private static String legacyCost12Hash(String rawPassword) {
        return new BCryptPasswordEncoder(12).encode(rawPassword);
    }

    private String storedHash(UUID userId) {
        return jdbcTemplate.queryForObject(
                "SELECT password_hash FROM users WHERE id = ?", String.class, userId);
    }

    private int upgradeIfUnchanged(UUID userId, String expectedHash, String upgradedHash) {
        Integer rows = new TransactionTemplate(transactionManager).execute(status ->
                userRepository.upgradePasswordHashIfUnchanged(userId, expectedHash, upgradedHash));
        return rows == null ? 0 : rows;
    }

    @Test
    public void login_withLegacyCost12Hash_rehashesToCost10OnceAndKeepsWorking() throws Exception {
        String phone = ItPhoneRanges.nextPhone(LoginPasswordRehashIT.class);
        Registered user = register(phone, PASSWORD);
        String legacyHash = legacyCost12Hash(PASSWORD);
        jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id = ?", legacyHash, user.userId());
        assertThat(storedHash(user.userId())).isEqualTo(legacyHash).startsWith("$2a$12$");

        postJson("/api/v1/auth/login", Map.of("phone", phone, "password", PASSWORD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isString())
                .andExpect(jsonPath("$.refreshToken").isString())
                .andExpect(jsonPath("$.user.id").value(user.userId().toString()));

        String upgraded = storedHash(user.userId());
        assertThat(upgraded).startsWith("$2a$10$").hasSize(60);
        assertThat(upgraded).isNotEqualTo(legacyHash);
        assertThat(passwordEncoder.matches(PASSWORD, upgraded)).isTrue();

        // A second successful login already sees cost 10 and leaves the stored hash untouched.
        postJson("/api/v1/auth/login", Map.of("phone", phone, "password", PASSWORD))
                .andExpect(status().isOk());
        assertThat(storedHash(user.userId())).isEqualTo(upgraded);
    }

    @Test
    public void login_withLegacyCost12HashAndWrongPassword_failsWithoutRehashing() throws Exception {
        String phone = ItPhoneRanges.nextPhone(LoginPasswordRehashIT.class);
        Registered user = register(phone, PASSWORD);
        String legacyHash = legacyCost12Hash(PASSWORD);
        jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id = ?", legacyHash, user.userId());

        postJson("/api/v1/auth/login", Map.of("phone", phone, "password", "wrongpass9"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));

        assertThat(storedHash(user.userId())).isEqualTo(legacyHash).startsWith("$2a$12$");
    }

    @Test
    public void login_withLegacyCost12HashOnSuspendedAccount_doesNotRehash() throws Exception {
        String phone = ItPhoneRanges.nextPhone(LoginPasswordRehashIT.class);
        Registered user = register(phone, PASSWORD);
        String legacyHash = legacyCost12Hash(PASSWORD);
        jdbcTemplate.update(
                "UPDATE users SET password_hash = ?, suspended_at = now(), suspended_reason = 'it' WHERE id = ?",
                legacyHash, user.userId());

        postJson("/api/v1/auth/login", Map.of("phone", phone, "password", PASSWORD))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_SUSPENDED"));

        assertThat(storedHash(user.userId())).isEqualTo(legacyHash).startsWith("$2a$12$");
    }

    @Test
    public void registerAndChangePassword_writeCost10Hashes() throws Exception {
        String phone = ItPhoneRanges.nextPhone(LoginPasswordRehashIT.class);
        Registered user = register(phone, PASSWORD);
        String registeredHash = storedHash(user.userId());
        assertThat(registeredHash).startsWith("$2a$10$").hasSize(60);
        assertThat(passwordEncoder.matches(PASSWORD, registeredHash)).isTrue();

        String token = accessTokenIssuedBeforeRevocation(user.userId());
        patchWithAuth("/api/v1/auth/password", Map.of(
                        "oldPassword", PASSWORD,
                        "newPassword", "newsecret456"),
                token)
                .andExpect(status().isNoContent());

        String changedHash = storedHash(user.userId());
        assertThat(changedHash).startsWith("$2a$10$").hasSize(60);
        assertThat(changedHash).isNotEqualTo(registeredHash);
        assertThat(passwordEncoder.matches("newsecret456", changedHash)).isTrue();
        assertThat(passwordEncoder.matches(PASSWORD, changedHash)).isFalse();
    }

    @Test
    public void conditionalUpgrade_neverOverwritesConcurrentPasswordChangeOrInactiveAccount() throws Exception {
        String phone = ItPhoneRanges.nextPhone(LoginPasswordRehashIT.class);
        Registered user = register(phone, PASSWORD);
        String legacyHash = legacyCost12Hash(PASSWORD);
        jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id = ?", legacyHash, user.userId());
        String upgradedA = passwordEncoder.encode(PASSWORD);
        String concurrentNewHash = passwordEncoder.encode("newsecret456");

        // Another request changes the password after the login verified legacyHash.
        jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id = ?",
                concurrentNewHash, user.userId());
        assertThat(upgradeIfUnchanged(user.userId(), legacyHash, upgradedA)).isZero();
        assertThat(storedHash(user.userId())).isEqualTo(concurrentNewHash);

        // Suspended account is refused.
        jdbcTemplate.update("UPDATE users SET password_hash = ?, suspended_at = now() WHERE id = ?",
                legacyHash, user.userId());
        assertThat(upgradeIfUnchanged(user.userId(), legacyHash, upgradedA)).isZero();
        assertThat(storedHash(user.userId())).isEqualTo(legacyHash);

        // Deleted account is refused.
        jdbcTemplate.update("UPDATE users SET suspended_at = NULL, deleted_at = now() WHERE id = ?",
                user.userId());
        assertThat(upgradeIfUnchanged(user.userId(), legacyHash, upgradedA)).isZero();
        assertThat(storedHash(user.userId())).isEqualTo(legacyHash);

        // Active row still holding the verified hash is the only case that updates.
        jdbcTemplate.update("UPDATE users SET deleted_at = NULL WHERE id = ?", user.userId());
        assertThat(upgradeIfUnchanged(user.userId(), legacyHash, upgradedA)).isEqualTo(1);
        assertThat(storedHash(user.userId())).isEqualTo(upgradedA).startsWith("$2a$10$");
        assertThat(passwordEncoder.matches(PASSWORD, storedHash(user.userId()))).isTrue();
    }
}
