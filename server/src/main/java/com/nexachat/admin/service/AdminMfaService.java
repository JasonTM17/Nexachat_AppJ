package com.nexachat.admin.service;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.support.AdminMfaCrypto;
import com.nexachat.admin.support.TotpCodec;
/**
 * Staff TOTP enrollment and second-factor verification for admin step-up.
 *
 * <p>Secrets are generated server-side, encrypted at rest with
 * {@link AdminMfaCrypto} and only returned once in the setup response; codes
 * are never logged or written to audit rows. TOTP replay is prevented by
 * recording the highest consumed time step per enrollment. Recovery codes are
 * single-use SHA-256 hashes; every enrollment/confirmation/disable change is
 * audited.
 */
@Service
public class AdminMfaService {

    static final String ALGORITHM_LABEL = "SHA1";
    private static final char[] RECOVERY_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final int RECOVERY_CODE_COUNT = 10;
    private static final int RECOVERY_CODE_LENGTH = 8;
    private static final long MFA_BUDGET_CAPACITY = 20;
    private static final Duration MFA_BUDGET_PERIOD = Duration.ofMinutes(5);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final User.Role[] STAFF_ROLES = {
            User.Role.ADMIN, User.Role.MODERATOR, User.Role.AUDITOR, User.Role.SUPPORT
    };

    private final JdbcTemplate jdbcTemplate;
    private final AdminMfaCrypto crypto;
    private final AdminAuthorityService authority;
    private final AdminAuditService auditService;
    private final PasswordEncoder passwordEncoder;
    private final QuotaStore quotaStore;
    private final Clock clock;

    @Autowired
    public AdminMfaService(JdbcTemplate jdbcTemplate,
                           AdminMfaCrypto crypto,
                           AdminAuthorityService authority,
                           AdminAuditService auditService,
                           PasswordEncoder passwordEncoder,
                           QuotaStore quotaStore,
                           ObjectProvider<Clock> clockProvider) {
        this(jdbcTemplate, crypto, authority, auditService, passwordEncoder, quotaStore,
                clockProvider != null ? clockProvider.getIfAvailable(Clock::systemUTC) : Clock.systemUTC());
    }

    public AdminMfaService(JdbcTemplate jdbcTemplate,
                           AdminMfaCrypto crypto,
                           AdminAuthorityService authority,
                           AdminAuditService auditService,
                           PasswordEncoder passwordEncoder,
                           QuotaStore quotaStore,
                           Clock clock) {
        this.jdbcTemplate = jdbcTemplate;
        this.crypto = crypto;
        this.authority = authority;
        this.auditService = auditService;
        this.passwordEncoder = passwordEncoder;
        this.quotaStore = quotaStore;
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    public record MfaStatus(boolean enrolled, boolean confirmed, int recoveryCodesRemaining,
                            int passkeyCount) {
    }

    public record TotpSetup(String secret, String otpauthUri) {
    }

    public enum SecondFactorResult {
        NOT_ENROLLED,
        VERIFIED,
        INVALID
    }

    private record CredentialRow(String encryptedSecret, boolean confirmed, Long lastUsedStep) {
    }

    @Transactional
    public MfaStatus status(UUID actorId) {
        authority.lockActiveStaff(actorId, STAFF_ROLES);
        List<Boolean> confirmation = jdbcTemplate.query(
                "SELECT totp_confirmed_at FROM admin_mfa_credentials WHERE user_id = ?",
                (rs, rowNum) -> rs.getTimestamp(1) != null, actorId);
        boolean enrolled = !confirmation.isEmpty();
        boolean confirmed = enrolled && Boolean.TRUE.equals(confirmation.getFirst());
        Long remaining = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_mfa_recovery_codes
                WHERE user_id = ? AND used_at IS NULL
                """, Long.class, actorId);
        Long passkeys = jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_webauthn_credentials
                WHERE user_id = ? AND revoked_at IS NULL
                """, Long.class, actorId);
        return new MfaStatus(enrolled, confirmed, remaining == null ? 0 : remaining.intValue(),
                passkeys == null ? 0 : passkeys.intValue());
    }

    @Transactional
    public TotpSetup setupTotp(UUID actorId, String ip) {
        User.Role role = authority.lockActiveStaff(actorId, STAFF_ROLES);
        List<CredentialRow> existing = lockCredential(actorId);
        if (!existing.isEmpty() && existing.getFirst().confirmed()) {
            auditFailure(actorId, role, "MFA_TOTP_SETUP", "already-enabled", ip);
            throw ApiException.of(ApiErrorCode.MFA_ALREADY_ENABLED,
                    "TOTP is already enabled; disable it before enrolling again");
        }
        String secret = TotpCodec.generateSecret();
        String encrypted = crypto.encrypt(secret);
        OffsetDateTime now = utc(clock.instant());
        if (existing.isEmpty()) {
            jdbcTemplate.update("""
                    INSERT INTO admin_mfa_credentials
                        (user_id, totp_secret, totp_confirmed_at, last_used_step, created_at, updated_at)
                    VALUES (?, ?, NULL, NULL, ?, ?)
                    """, actorId, encrypted, now, now);
        } else {
            jdbcTemplate.update("""
                    UPDATE admin_mfa_credentials
                    SET totp_secret = ?, totp_confirmed_at = NULL, last_used_step = NULL, updated_at = ?
                    WHERE user_id = ?
                    """, encrypted, now, actorId);
        }
        String accountName = accountName(actorId);
        auditService.record(actorId, role, "MFA_TOTP_SETUP", "staff", actorId.toString(),
                null, Map.of("confirmed", false), ip);
        return new TotpSetup(secret, TotpCodec.otpauthUri(secret, "NexaChat Admin", accountName));
    }

    @Transactional
    public List<String> confirmTotp(UUID actorId, String code, String ip) {
        User.Role role = authority.lockActiveStaff(actorId, STAFF_ROLES);
        consumeBudget(actorId, role, "MFA_TOTP_CONFIRM", ip);
        List<CredentialRow> rows = lockCredential(actorId);
        if (rows.isEmpty()) {
            auditFailure(actorId, role, "MFA_TOTP_CONFIRM", "not-enrolled", ip);
            throw ApiException.of(ApiErrorCode.MFA_NOT_ENROLLED, "Start TOTP setup first");
        }
        CredentialRow row = rows.getFirst();
        if (row.confirmed()) {
            auditFailure(actorId, role, "MFA_TOTP_CONFIRM", "already-enabled", ip);
            throw ApiException.of(ApiErrorCode.MFA_ALREADY_ENABLED, "TOTP is already enabled");
        }
        String secret = crypto.decrypt(row.encryptedSecret());
        long matchedStep = TotpCodec.verify(secret, code == null ? null : code.trim(),
                TotpCodec.currentStep(clock.instant().getEpochSecond()), TotpCodec.DEFAULT_WINDOW);
        if (matchedStep < 0 || (row.lastUsedStep() != null && matchedStep <= row.lastUsedStep())) {
            auditFailure(actorId, role, "MFA_TOTP_CONFIRM", "invalid-code", ip);
            throw ApiException.of(ApiErrorCode.MFA_CODE_INVALID, "Invalid authentication code");
        }
        Instant now = clock.instant();
        OffsetDateTime stamp = utc(now);
        jdbcTemplate.update("""
                UPDATE admin_mfa_credentials
                SET totp_confirmed_at = ?, last_used_step = ?, updated_at = ?
                WHERE user_id = ?
                """, stamp, matchedStep, stamp, actorId);
        jdbcTemplate.update("DELETE FROM admin_mfa_recovery_codes WHERE user_id = ?", actorId);
        List<String> recoveryCodes = generateRecoveryCodes();
        for (String recoveryCode : recoveryCodes) {
            jdbcTemplate.update("""
                    INSERT INTO admin_mfa_recovery_codes (user_id, code_hash, created_at)
                    VALUES (?, ?, ?)
                    """, actorId, crypto.recoveryCodeHash(normalizeRecoveryCode(recoveryCode)), stamp);
        }
        auditService.record(actorId, role, "MFA_TOTP_CONFIRM", "staff", actorId.toString(),
                null, Map.of("recoveryCodes", recoveryCodes.size()), ip);
        return List.copyOf(recoveryCodes);
    }

    @Transactional
    public void disableTotp(UUID actorId, String password, String totpCode, String recoveryCode, String ip) {
        User.Role role = authority.lockActiveStaff(actorId, STAFF_ROLES);
        consumeBudget(actorId, role, "MFA_TOTP_DISABLE", ip);
        List<String> hashes = jdbcTemplate.query(
                "SELECT password_hash FROM users WHERE id = ?",
                (rs, rowNum) -> rs.getString(1), actorId);
        String hash = hashes.isEmpty() ? null : hashes.getFirst();
        if (hash == null || hash.isBlank()) {
            auditFailure(actorId, role, "MFA_TOTP_DISABLE", "password-missing", ip);
            throw ApiException.of(ApiErrorCode.PASSWORD_REQUIRED, "This account does not have a password");
        }
        if (password == null || password.isBlank() || !passwordEncoder.matches(password, hash)) {
            auditFailure(actorId, role, "MFA_TOTP_DISABLE", "invalid-password", ip);
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        List<CredentialRow> rows = lockCredential(actorId);
        if (rows.isEmpty() || !rows.getFirst().confirmed()) {
            auditFailure(actorId, role, "MFA_TOTP_DISABLE", "not-enrolled", ip);
            throw ApiException.of(ApiErrorCode.MFA_NOT_ENROLLED, "TOTP is not enabled");
        }
        if (!consumeAgainstRow(actorId, rows.getFirst(), totpCode, recoveryCode)) {
            auditFailure(actorId, role, "MFA_TOTP_DISABLE", "invalid-code", ip);
            throw ApiException.of(ApiErrorCode.MFA_CODE_INVALID, "Invalid authentication code");
        }
        jdbcTemplate.update("DELETE FROM admin_mfa_credentials WHERE user_id = ?", actorId);
        jdbcTemplate.update("DELETE FROM admin_mfa_recovery_codes WHERE user_id = ?", actorId);
        // Outstanding step-up grants were issued under the old MFA posture.
        jdbcTemplate.update("DELETE FROM admin_step_up_tokens WHERE actor_id = ?", actorId);
        auditService.record(actorId, role, "MFA_TOTP_DISABLE", "staff", actorId.toString(),
                null, Map.of(), ip);
    }

    /** True when the staff member has a confirmed TOTP enrollment. */
    @Transactional
    public boolean isConfirmed(UUID actorId) {
        List<Integer> rows = jdbcTemplate.query(
                "SELECT 1 FROM admin_mfa_credentials WHERE user_id = ? AND totp_confirmed_at IS NOT NULL",
                (rs, rowNum) -> 1, actorId);
        return !rows.isEmpty();
    }

    /**
     * Verifies a current TOTP code or single-use recovery code against the
     * locked credential row, consuming the matched time step/code. Joins the
     * caller's transaction so a failed step-up never burns a factor.
     */
    @Transactional
    public SecondFactorResult consumeSecondFactor(UUID actorId, String totpCode, String recoveryCode) {
        List<CredentialRow> rows = lockCredential(actorId);
        if (rows.isEmpty() || !rows.getFirst().confirmed()) {
            return SecondFactorResult.NOT_ENROLLED;
        }
        return consumeAgainstRow(actorId, rows.getFirst(), totpCode, recoveryCode)
                ? SecondFactorResult.VERIFIED : SecondFactorResult.INVALID;
    }

    private boolean consumeAgainstRow(UUID actorId, CredentialRow row, String totpCode, String recoveryCode) {
        Instant now = clock.instant();
        if (totpCode != null && !totpCode.isBlank()) {
            String secret = crypto.decrypt(row.encryptedSecret());
            long matchedStep = TotpCodec.verify(secret, totpCode.trim(),
                    TotpCodec.currentStep(now.getEpochSecond()), TotpCodec.DEFAULT_WINDOW);
            if (matchedStep >= 0 && (row.lastUsedStep() == null || matchedStep > row.lastUsedStep())) {
                int updated = jdbcTemplate.update("""
                        UPDATE admin_mfa_credentials
                        SET last_used_step = ?, updated_at = ?
                        WHERE user_id = ?
                        """, matchedStep, utc(now), actorId);
                if (updated == 1) {
                    return true;
                }
            }
        }
        if (recoveryCode != null && !recoveryCode.isBlank()) {
            String normalized = normalizeRecoveryCode(recoveryCode);
            if (normalized != null) {
                int updated = jdbcTemplate.update("""
                        UPDATE admin_mfa_recovery_codes SET used_at = ?
                        WHERE user_id = ? AND code_hash = ? AND used_at IS NULL
                        """, utc(now), actorId, crypto.recoveryCodeHash(normalized));
                if (updated == 1) {
                    return true;
                }
            }
        }
        return false;
    }

    private List<CredentialRow> lockCredential(UUID actorId) {
        return jdbcTemplate.query("""
                SELECT totp_secret, totp_confirmed_at, last_used_step
                FROM admin_mfa_credentials
                WHERE user_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new CredentialRow(
                rs.getString("totp_secret"),
                rs.getTimestamp("totp_confirmed_at") != null,
                rs.getObject("last_used_step") == null ? null : rs.getLong("last_used_step")),
                actorId);
    }

    private void consumeBudget(UUID actorId, User.Role role, String action, String ip) {
        RateLimitService.Consumption consumption = quotaStore.tryConsume(
                "admin:mfa:" + actorId, MFA_BUDGET_CAPACITY, MFA_BUDGET_PERIOD);
        if (!consumption.allowed()) {
            auditFailure(actorId, role, action, "rate-limited", ip);
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many MFA attempts — try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private void auditFailure(UUID actorId, User.Role role, String action, String outcome, String ip) {
        auditService.recordAttempt(actorId, role, action, "staff", actorId.toString(),
                null, Map.of("outcome", outcome), ip);
    }

    private String accountName(UUID actorId) {
        List<String> names = jdbcTemplate.query("""
                SELECT COALESCE(email, phone, CAST(id AS text)) FROM users WHERE id = ?
                """, (rs, rowNum) -> rs.getString(1), actorId);
        return names.isEmpty() || names.getFirst() == null ? actorId.toString() : names.getFirst();
    }

    private static List<String> generateRecoveryCodes() {
        List<String> codes = new ArrayList<>(RECOVERY_CODE_COUNT);
        for (int i = 0; i < RECOVERY_CODE_COUNT; i++) {
            StringBuilder raw = new StringBuilder(RECOVERY_CODE_LENGTH);
            for (int j = 0; j < RECOVERY_CODE_LENGTH; j++) {
                raw.append(RECOVERY_ALPHABET[RANDOM.nextInt(RECOVERY_ALPHABET.length)]);
            }
            codes.add(raw.substring(0, 4) + "-" + raw.substring(4));
        }
        return codes;
    }

    static String normalizeRecoveryCode(String code) {
        if (code == null) {
            return null;
        }
        String normalized = code.toUpperCase(java.util.Locale.ROOT)
                .replaceAll("[^A-Z0-9]", "");
        return normalized.length() == RECOVERY_CODE_LENGTH ? normalized : null;
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
