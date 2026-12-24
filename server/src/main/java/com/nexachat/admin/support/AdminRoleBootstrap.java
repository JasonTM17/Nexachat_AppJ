package com.nexachat.admin.support;

import com.nexachat.auth.support.AccessTokenValidityCache;
import com.nexachat.common.util.PhoneNormalizer;
import com.nexachat.config.properties.SecurityProperties;
import com.nexachat.recovery.service.EmailOtpService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
/**
 * Bootstraps staff accounts from {@code nexachat.security.admin-phones} and
 * {@code nexachat.security.admin-emails} (a verified email, for accounts without a phone).
 *
 * <p>The phone allow-list is the operator escape hatch that predates the
 * role column: any existing account whose phone is configured here is promoted
 * to {@code ADMIN} by the startup sweep. Promotion is idempotent — it
 * only writes when the role differs — and it is one-directional by design:
 * removing a phone from the list never demotes an account (demotion is an
 * audited admin action). Runtime promotion at session issue is limited to
 * verified emails: phone numbers are never OTP-verified, so matching a
 * configured phone at sign-in would let an unverified self-registered account
 * claim {@code ROLE_ADMIN} by registering that number.
 */
@Component
public class AdminRoleBootstrap {

    private static final Logger log = LoggerFactory.getLogger(AdminRoleBootstrap.class);

    private final UserRepository userRepository;
    private final NamedParameterJdbcTemplate jdbc;
    private final AccessTokenValidityCache validityCache;
    private final Set<String> adminPhones;
    private final Set<String> adminEmails;

    public AdminRoleBootstrap(UserRepository userRepository,
                              org.springframework.jdbc.core.JdbcTemplate jdbcTemplate,
                              SecurityProperties properties,
                              AccessTokenValidityCache validityCache) {
        this.userRepository = userRepository;
        this.jdbc = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.validityCache = validityCache;
        this.adminPhones = properties.adminPhones().stream()
                .map(phone -> {
                    try {
                        return PhoneNormalizer.toE164(phone);
                    } catch (IllegalArgumentException e) {
                        throw new IllegalStateException(
                                "nexachat.security.admin-phones must contain valid E.164 numbers", e);
                    }
                })
                .collect(Collectors.toUnmodifiableSet());
        this.adminEmails = properties.adminEmails().stream()
                .map(email -> {
                    try {
                        return EmailOtpService.normalizeEmail(email);
                    } catch (RuntimeException e) {
                        throw new IllegalStateException(
                                "nexachat.security.admin-emails must contain valid email addresses", e);
                    }
                })
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * One-shot sweep at startup: promotes every live account whose phone is
     * configured. Runs after Flyway so {@code users.role} exists.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void promoteConfiguredAdminsOnStartup() {
        if (adminPhones.isEmpty() && adminEmails.isEmpty()) {
            return;
        }
        int promoted = jdbc.update("""
                UPDATE users SET role = 'ADMIN'
                WHERE (phone IN (:phones) OR (email IN (:emails) AND email_verified_at IS NOT NULL))
                  AND role <> 'ADMIN' AND deleted_at IS NULL
                """, new MapSqlParameterSource()
                .addValue("phones", adminPhones.isEmpty() ? Set.of("") : adminPhones)
                .addValue("emails", adminEmails.isEmpty() ? Set.of("") : adminEmails));
        if (promoted > 0) {
            log.info("Bootstrapped {} configured admin account(s) to ADMIN role", promoted);
        }
    }

    /**
     * Promotes this account inside the caller's transaction when it carries a
     * VERIFIED email that is configured in {@code nexachat.security.admin-emails}.
     *
     * <p>Phone numbers are deliberately NOT matched here: a phone account is
     * never OTP-verified, so a runtime phone match would let anyone who
     * self-registers a configured {@code NEXACHAT_ADMIN_PHONES} number claim
     * {@code ROLE_ADMIN} (and phone sign-in would promote them right after).
     * Configured phones are covered by the startup sweep
     * ({@link #promoteConfiguredAdminsOnStartup}) for pre-existing,
     * operator-seeded accounts; verified email registration and Google OIDC
     * sign-in (both carry {@code hasVerifiedEmail()}) still promote at once.
     */
    @Transactional
    public void promoteIfConfigured(User user) {
        boolean configured = user.hasVerifiedEmail() && adminEmails.contains(user.getEmail());
        if (!configured || user.getRole() == User.Role.ADMIN) {
            return;
        }
        user.changeRole(User.Role.ADMIN);
        userRepository.save(user);
        // The new role must reach the JWT hot path at once — but only after the
        // promoting transaction has committed: evicting earlier would let a
        // rolled-back promotion clear a cached validity entry (B-L3).
        evictValidityAfterCommit(user.getId());
        log.info("Promoted a configured admin email to ADMIN role at session issue");
    }

    /**
     * True when {@code phone} is one of the operator phone numbers configured
     * for {@code ROLE_ADMIN} bootstrap. Unverified self-registration and phone
     * linking must refuse such a number: a phone carries no ownership proof, so
     * allowing a new account to claim it would let the next startup sweep
     * promote that caller to ADMIN.
     */
    public boolean isConfiguredAdminPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return false;
        }
        try {
            return adminPhones.contains(PhoneNormalizer.toE164(phone));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private void evictValidityAfterCommit(UUID userId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    validityCache.evict(userId);
                }
            });
        } else {
            validityCache.evict(userId);
        }
    }
}
