package com.nexachat.recovery.service;


import com.nexachat.recovery.model.EmailOtpRecord;
import com.nexachat.recovery.repository.EmailOtpRepository;
import com.nexachat.recovery.support.OtpCodeHasher;
import com.nexachat.recovery.model.OtpMail;
import com.nexachat.recovery.model.OtpPurpose;
import com.nexachat.auth.google.service.GoogleSignInService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.ConstraintNames;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class EmailOtpService {

    private static final Logger log = LoggerFactory.getLogger(EmailOtpService.class);

    public static final Duration CODE_TTL = Duration.ofMinutes(10);
    public static final Duration SEND_COOLDOWN = Duration.ofSeconds(60);
    private static final String VERIFIED_EMAIL_INDEX = "users_verified_email_active_key";

    private final UserRepository userRepository;
    private final EmailOtpRepository otpRepository;
    private final OtpCodeHasher codeHasher;
    private final OtpAttemptRecorder attemptRecorder;
    private final Clock clock;
    private final PasswordEncoder passwordEncoder;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;

    public EmailOtpService(UserRepository userRepository,
                           EmailOtpRepository otpRepository,
                           OtpCodeHasher codeHasher,
                           OtpAttemptRecorder attemptRecorder,
                           Clock clock) {
        this(userRepository, otpRepository, codeHasher, attemptRecorder, clock, null, null);
    }

    public EmailOtpService(UserRepository userRepository,
                           EmailOtpRepository otpRepository,
                           OtpCodeHasher codeHasher,
                           OtpAttemptRecorder attemptRecorder,
                           Clock clock,
                           PasswordEncoder passwordEncoder) {
        this(userRepository, otpRepository, codeHasher, attemptRecorder, clock, passwordEncoder, null);
    }

    @Autowired
    public EmailOtpService(UserRepository userRepository,
                           EmailOtpRepository otpRepository,
                           OtpCodeHasher codeHasher,
                           OtpAttemptRecorder attemptRecorder,
                           Clock clock,
                           PasswordEncoder passwordEncoder,
                           ObjectProvider<PlatformTransactionManager> transactionManagerProvider) {
        this.userRepository = userRepository;
        this.otpRepository = otpRepository;
        this.codeHasher = codeHasher;
        this.attemptRecorder = attemptRecorder;
        this.clock = clock;
        this.passwordEncoder = passwordEncoder;
        this.transactionManagerProvider = transactionManagerProvider;
    }

    /**
     * Step-up re-authentication for a recovery-email change. Returns the verified
     * password hash so {@link #beginEmailVerification(UUID, String, String)} can
     * confirm under the user lock that the credential did not change between the
     * synchronous check and the deferred OTP issuance.
     *
     * <p>An account with a password hash must present its current password; a
     * missing or wrong password is {@code WRONG_PASSWORD}. Accounts without a
     * password hash fail closed with {@code REAUTH_REQUIRED}: a stolen access
     * token alone must never be enough to move the recovery address.</p>
     */
    public String requireEmailChangePassword(UUID userId, String password) {
        User snapshot = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (snapshot.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        String hash = snapshot.getPasswordHash();
        if (hash == null || hash.isBlank()) {
            throw ApiException.of(ApiErrorCode.REAUTH_REQUIRED,
                    "Changing the recovery email requires re-authentication; this account has no password");
        }
        if (passwordEncoder == null) {
            throw new IllegalStateException("PasswordEncoder is required to verify password");
        }
        if (password == null || password.isBlank() || !passwordEncoder.matches(password, hash)) {
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        return hash;
    }

    @Transactional
    public OtpMail beginEmailVerification(UUID userId, String rawEmail, String verifiedPasswordHash) {
        User user = lockActiveUser(userId);
        String currentHash = user.getPasswordHash();
        if (currentHash == null || currentHash.isBlank()) {
            throw ApiException.of(ApiErrorCode.REAUTH_REQUIRED,
                    "Changing the recovery email requires re-authentication; this account has no password");
        }
        if (verifiedPasswordHash == null || !currentHash.equals(verifiedPasswordHash)) {
            // The password changed after the synchronous re-authentication: the old
            // password must not authorize an OTP for the new address.
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        return issueEmailVerification(user, normalizeEmail(rawEmail));
    }

    @Transactional
    public OtpMail beginGoogleEmailVerification(UUID userId, String email, GoogleSignInService.RecoveryProof proof) {
        User user = lockActiveUser(userId);
        proof.requireCurrent(user, email);
        return issueEmailVerification(user, email);
    }

    private OtpMail issueEmailVerification(User user, String email) {
        UUID userId = user.getId();
        if (userRepository.existsVerifiedEmailForOtherUser(email, userId)) {
            throw ApiException.of(ApiErrorCode.EMAIL_ALREADY_IN_USE, "Recovery email is already in use");
        }
        Instant now = clock.instant();
        requireCooldownElapsed(userId, OtpPurpose.VERIFY_EMAIL, now);
        return issueLocked(user, OtpPurpose.VERIFY_EMAIL, email, now);
    }

    public void requireEmailVerificationCooldown(UUID userId) {
        requireCooldownElapsed(userId, OtpPurpose.VERIFY_EMAIL, clock.instant());
    }

    @Transactional(readOnly = true)
    public Optional<String> activeVerificationEmail(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.getDeletedAt() != null || user.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        return otpRepository.findActiveForUser(userId, OtpPurpose.VERIFY_EMAIL)
                .map(EmailOtpRecord::email);
    }

    @Transactional
    public Optional<OtpMail> issueForPublicRequest(UUID userId, OtpPurpose purpose) {
        User user = userRepository.findByIdForUpdate(userId).orElse(null);
        if (user == null || user.getDeletedAt() != null || user.isBot() || !user.hasVerifiedEmail()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Instant latest = otpRepository.latestCreatedAt(userId, purpose);
        if (latest != null && latest.plus(SEND_COOLDOWN).isAfter(now)) {
            return Optional.empty();
        }
        return Optional.of(issueLocked(user, purpose, user.getEmail(), now));
    }

    /**
     * The verified email of an active account that has no password.
     * A password hash is {@code PASSWORD_REQUIRED}. No verified email reuses
     * {@code INVALID_OR_EXPIRED_CODE} because {@code EMAIL_NOT_VERIFIED} is not
     * an existing code and the OTP confirm path already uses this one when the
     * address cannot receive a code.
     */
    @Transactional(readOnly = true)
    public String passwordlessVerifiedEmail(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (user.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (user.hasPassword()) {
            throw passwordRequired();
        }
        if (!user.hasVerifiedEmail()) {
            throw unverifiedEmail();
        }
        return user.getEmail();
    }

    public void requireSendCooldown(UUID userId, OtpPurpose purpose) {
        requireCooldownElapsed(userId, purpose, clock.instant());
    }

    @Transactional
    public OtpMail issueAuthenticatedDeletionCode(UUID userId) {
        User user = lockActiveUser(userId);
        if (user.hasPassword()) {
            throw passwordRequired();
        }
        if (!user.hasVerifiedEmail()) {
            throw unverifiedEmail();
        }
        Instant now = clock.instant();
        requireCooldownElapsed(userId, OtpPurpose.DELETE_ACCOUNT, now);
        return issueLocked(user, OtpPurpose.DELETE_ACCOUNT, user.getEmail(), now);
    }

    @Transactional
    public String verifyEmail(UUID userId, String code) {
        User user = lockActiveUser(userId);
        EmailOtpRecord candidate = otpRepository.findActiveForUser(userId, OtpPurpose.VERIFY_EMAIL).orElse(null);
        if (candidate == null) {
            codeHasher.dummyCompare(OtpPurpose.VERIFY_EMAIL, code);
            throw invalidCode();
        }
        String email = candidate.email();
        otpRepository.lockVerifiedEmail(email);
        boolean emailAlreadyVerified = userRepository.existsVerifiedEmailForOtherUser(email, userId);
        boolean codeValid = consumeCandidate(user, candidate, code);
        if (emailAlreadyVerified || !codeValid) {
            throw invalidCode();
        }
        user.changeEmail(email);
        user.verifyEmail(clock.instant());
        try {
            userRepository.saveAndFlush(user);
        } catch (DataIntegrityViolationException exception) {
            if (isVerifiedEmailConflict(exception)) {
                // Only the constraint name is logged; the violation message can
                // embed the contested email address.
                log.info("Verified-email conflict on constraint {}", ConstraintNames.of(exception));
                throw invalidCode();
            }
            throw exception;
        }
        return email;
    }

    public void removeEmail(UUID userId, String currentPassword) {
        // Phase 1: BCrypt verification outside transaction and FOR UPDATE row lock.
        User snapshot = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (snapshot.getDeletedAt() != null || snapshot.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (snapshot.getPhone() == null) {
            throw ApiException.of(ApiErrorCode.LAST_SIGN_IN_METHOD,
                    "Add a phone number before removing the email");
        }
        String verifiedHash = snapshot.getPasswordHash();
        if (verifiedHash != null && !verifiedHash.isBlank()) {
            if (passwordEncoder == null) {
                throw new IllegalStateException("PasswordEncoder is required to verify password");
            }
            if (currentPassword == null || !passwordEncoder.matches(currentPassword, verifiedHash)) {
                throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
            }
        }
        // Phase 2: lock row, confirm password hash did not change concurrently, and remove email.
        executeInTx(() -> {
            User user = lockActiveUser(userId);
            if (user.getPhone() == null) {
                // A password hash is not an identifier: password login still needs a
                // phone or verified email, so an email-only account would lock itself out.
                throw ApiException.of(ApiErrorCode.LAST_SIGN_IN_METHOD,
                        "Add a phone number before removing the email");
            }
            String hash = user.getPasswordHash();
            if (hash != null && !hash.isBlank()) {
                if (verifiedHash == null || !verifiedHash.equals(hash)) {
                    throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
                }
            }
            user.removeEmail();
            userRepository.save(user);
            otpRepository.invalidateActive(userId, OtpPurpose.VERIFY_EMAIL, clock.instant());
            return null;
        });
    }

    private <T> T executeInTx(java.util.function.Supplier<T> work) {
        PlatformTransactionManager txManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getIfAvailable();
        if (txManager == null) {
            return work.get();
        }
        return new TransactionTemplate(txManager).execute(status -> work.get());
    }

    /** Cheap rejection only. The caller must recheck and consume under the user lock. */
    public boolean matchesResetCode(User user, String code) {
        return checkRecoveryCode(user, OtpPurpose.RESET_PASSWORD, code, false);
    }

    @Transactional
    public boolean consume(User user, OtpPurpose purpose, String code) {
        if (user == null || user.isBot()) {
            codeHasher.dummyCompare(purpose, code);
            return false;
        }
        return checkRecoveryCode(user, purpose, code, true);
    }

    private boolean checkRecoveryCode(User user, OtpPurpose purpose, String code, boolean consume) {
        String email = switch (purpose) {
            case VERIFY_EMAIL, REGISTER_EMAIL -> null;
            case DELETE_ACCOUNT, RESET_PASSWORD -> user.hasVerifiedEmail() ? user.getEmail() : null;
        };
        if (email == null) {
            codeHasher.dummyCompare(purpose, code);
            return false;
        }
        EmailOtpRecord candidate = otpRepository.findActive(user.getId(), purpose, email).orElse(null);
        if (candidate == null) {
            codeHasher.dummyCompare(purpose, code);
            return false;
        }
        return checkCandidate(user, candidate, code, consume);
    }

    private boolean consumeCandidate(User user, EmailOtpRecord candidate, String code) {
        return checkCandidate(user, candidate, code, true);
    }

    private boolean checkCandidate(User user, EmailOtpRecord candidate, String code, boolean consume) {
        Instant now = clock.instant();
        if (!candidate.expiresAt().isAfter(now) || candidate.attempts() >= 5) {
            codeHasher.dummyCompare(candidate.purpose(), code);
            return false;
        }
        if (!codeHasher.matches(candidate.codeHash(), user.getId(), candidate.purpose(), code)) {
            attemptRecorder.recordWrongAttempt(candidate.id(), now);
            return false;
        }
        return !consume || otpRepository.consume(candidate.id(), now);
    }

    @Transactional
    public void cancel(UUID otpId) {
        otpRepository.cancel(otpId, clock.instant());
    }

    public void performDummyWork(OtpPurpose purpose) {
        String randomCode = codeHasher.newCode();
        codeHasher.hash(UUID.nameUUIDFromBytes("nexachat-otp-dummy-user".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                purpose, randomCode);
    }

    public void dummyCompare(OtpPurpose purpose, String submittedCode) {
        codeHasher.dummyCompare(purpose, submittedCode);
    }

    /**
     * Rejects a BOT target before an authenticated recovery flow performs any
     * OTP, mail or rate-limit effect. Unknown/deleted HUMAN ids keep each
     * caller's existing behavior.
     */
    public void requireHumanAccount(UUID userId) {
        if (userRepository.findAccountKindById(userId)
                .filter(User.AccountKind.BOT::equals)
                .isPresent()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
    }

    public static String normalizeEmail(String rawEmail) {
        if (rawEmail == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Email address is not valid");
        }
        String normalized = rawEmail.strip().toLowerCase(Locale.ROOT);
        if (normalized.isBlank() || normalized.length() > 254
                || normalized.indexOf('\r') >= 0 || normalized.indexOf('\n') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Email address is not valid");
        }
        try {
            jakarta.mail.internet.InternetAddress[] addresses =
                    jakarta.mail.internet.InternetAddress.parse(normalized, true);
            if (addresses.length != 1 || !normalized.equals(addresses[0].getAddress())) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Email address is not valid");
            }
            addresses[0].validate();
            return normalized;
        } catch (jakarta.mail.internet.AddressException exception) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Email address is not valid");
        }
    }

    private OtpMail issueLocked(User user, OtpPurpose purpose, String email, Instant now) {
        otpRepository.invalidateActive(user.getId(), purpose, now);
        String code = codeHasher.newCode();
        UUID id = UUID.randomUUID();
        otpRepository.insert(id, user.getId(), purpose, email,
                codeHasher.hash(user.getId(), purpose, code), now.plus(CODE_TTL), now);
        return new OtpMail(id, email, purpose, code);
    }

    private void requireCooldownElapsed(UUID userId, OtpPurpose purpose, Instant now) {
        Instant latest = otpRepository.latestCreatedAt(userId, purpose);
        if (latest != null && latest.plus(SEND_COOLDOWN).isAfter(now)) {
            long retryAfter = Math.max(1L, Duration.between(now, latest.plus(SEND_COOLDOWN)).toSeconds());
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Rate limit exceeded, try again later",
                    java.util.Map.of("retryAfterSeconds", retryAfter));
        }
    }

    private User lockActiveUser(UUID userId) {
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (user.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        return user;
    }

    private static boolean isVerifiedEmailConflict(DataIntegrityViolationException exception) {
        return VERIFIED_EMAIL_INDEX.equals(ConstraintNames.of(exception));
    }

    private static ApiException invalidCode() {
        return ApiException.of(ApiErrorCode.INVALID_OR_EXPIRED_CODE, "Code is invalid or expired");
    }

    private static ApiException passwordRequired() {
        return ApiException.of(ApiErrorCode.PASSWORD_REQUIRED,
                "This account must be deleted with its password");
    }

    private static ApiException unverifiedEmail() {
        return ApiException.of(ApiErrorCode.INVALID_OR_EXPIRED_CODE, "A verified email is required");
    }
}
