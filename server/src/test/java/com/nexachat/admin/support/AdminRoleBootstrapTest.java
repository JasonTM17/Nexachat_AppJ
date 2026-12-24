package com.nexachat.admin.support;

import com.nexachat.auth.support.AccessTokenValidityCache;
import com.nexachat.config.properties.SecurityProperties;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
/**
 * Login-time admin promotion: the JWT filter reads roles through
 * {@link AccessTokenValidityCache}, so a promotion must drop the stale entry
 * after the promoting transaction commits (B-L3) — never before. Runtime
 * promotion is limited to verified emails; configured phones are only covered
 * by the startup sweep, because a phone is never OTP-verified and an unverified
 * self-registration must not be able to claim ROLE_ADMIN (B-H2).
 */
public class AdminRoleBootstrapTest {

    private static final String ADMIN_PHONE = "+84977123456";

    private final UserRepository userRepository = mock(UserRepository.class);
    private final AccessTokenValidityCache validityCache = mock(AccessTokenValidityCache.class);

    @AfterEach
    public void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    public void aConfiguredPhoneAloneNeverPromotesAtSessionIssue() {
        // B-H2: phone numbers carry no OTP proof, so promoteIfConfigured must
        // not match them anymore (the startup sweep still covers operators).
        User user = user(ADMIN_PHONE);

        bootstrap(ADMIN_PHONE).promoteIfConfigured(user);

        assertThat(user.getRole()).isEqualTo(User.Role.USER);
        verify(userRepository, never()).save(any());
        verify(validityCache, never()).evict(any());
    }

    @Test
    public void configuredAdminPhoneIsRecognizedSoSelfRegistrationCanBeRefused() {
        AdminRoleBootstrap bootstrap = bootstrap(ADMIN_PHONE);

        assertThat(bootstrap.isConfiguredAdminPhone(ADMIN_PHONE)).isTrue();
        assertThat(bootstrap.isConfiguredAdminPhone("+84977000001")).isFalse();
        assertThat(bootstrap.isConfiguredAdminPhone("not-a-phone")).isFalse();
        assertThat(bootstrap.isConfiguredAdminPhone(null)).isFalse();
    }

    @Test
    public void unconfiguredAndAlreadyAdminAccountsLeaveTheCacheAlone() {
        User other = user("+84977000001");
        User admin = User.createEmailAccount("Owner", "owner@example.com", "x".repeat(60),
                java.time.Instant.parse("2026-11-17T00:00:00Z"));
        ReflectionTestUtils.setField(admin, "id", UUID.randomUUID());
        admin.changeRole(User.Role.ADMIN);
        AdminRoleBootstrap bootstrap = bootstrapWithEmails("owner@example.com");

        bootstrap.promoteIfConfigured(other);
        bootstrap.promoteIfConfigured(admin);

        verify(validityCache, never()).evict(any());
    }

    @Test
    public void aConfiguredVerifiedEmailPromotesAnAccountWithoutAPhone() {
        User user = User.createEmailAccount("Owner", "owner@example.com", "x".repeat(60),
                java.time.Instant.parse("2026-11-17T00:00:00Z"));
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());

        bootstrapWithEmails("Owner@Example.com").promoteIfConfigured(user);

        assertThat(user.getRole()).isEqualTo(User.Role.ADMIN);
        verify(userRepository).save(user);
        verify(validityCache).evict(user.getId());
    }

    @Test
    public void anUnverifiedEmailNeverPromotes() {
        User user = User.createEmailAccount("Owner", "owner@example.com", "x".repeat(60), null);
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());

        bootstrapWithEmails("owner@example.com").promoteIfConfigured(user);

        assertThat(user.getRole()).isNotEqualTo(User.Role.ADMIN);
        verify(validityCache, never()).evict(any());
    }

    @Test
    public void promotionInsideATransactionEvictsTheCachedValidityOnlyAfterCommit() {
        // B-L3: evicting before commit would clear a cached validity entry for a
        // promotion that might still roll back.
        User user = User.createEmailAccount("Owner", "owner@example.com", "x".repeat(60),
                java.time.Instant.parse("2026-11-17T00:00:00Z"));
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        TransactionSynchronizationManager.initSynchronization();

        bootstrapWithEmails("owner@example.com").promoteIfConfigured(user);

        assertThat(user.getRole()).isEqualTo(User.Role.ADMIN);
        verify(userRepository).save(user);
        // Not yet: the transaction has not committed.
        verify(validityCache, never()).evict(any());

        for (TransactionSynchronization synchronization
                : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }

        verify(validityCache).evict(user.getId());
    }

    private AdminRoleBootstrap bootstrapWithEmails(String... emails) {
        return new AdminRoleBootstrap(userRepository, new JdbcTemplate(),
                new SecurityProperties(List.of(), List.of(), List.of(), null, List.of(emails)),
                validityCache);
    }

    private AdminRoleBootstrap bootstrap(String... phones) {
        return new AdminRoleBootstrap(userRepository, new JdbcTemplate(),
                new SecurityProperties(List.of(), List.of(phones), List.of(), null),
                validityCache);
    }

    private static User user(String phone) {
        User user = User.create(phone, "x".repeat(60), "Candidate");
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        return user;
    }
}
