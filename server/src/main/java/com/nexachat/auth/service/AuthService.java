package com.nexachat.auth.service;


import com.nexachat.auth.support.AuthResponseFactory;
import com.nexachat.auth.support.BcryptBoundedPasswordEncoder;
import com.nexachat.auth.model.LoginIssued;
import com.nexachat.auth.support.PasswordPolicy;
import com.nexachat.auth.config.RefreshReplayConfiguration;
import com.nexachat.auth.exception.RefreshTokenException;
import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.EmailRegisterRequest;
import com.nexachat.auth.dto.ChangePasswordRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.admin.support.AdminRoleBootstrap;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.ConstraintNames;
import com.nexachat.config.SecurityConfig;
import com.nexachat.recovery.service.EmailOtpService;
import com.nexachat.recovery.service.SignupEmailOtpService;
import com.nexachat.user.service.PhoneService;
import com.nexachat.user.entity.User;
import com.nexachat.user.event.UserAccountCreatedEvent;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Orchestrates the auth use cases (register/login/refresh/logout/password).
 *
 * <p>Anti-enumeration guarantees (§13): login returns the SAME
 * {@code INVALID_CREDENTIALS} whether the phone is unknown or the password is
 * wrong — an unparseable phone at login also maps to {@code INVALID_CREDENTIALS}
 * (unlike register, where bad input honestly returns {@code VALIDATION_FAILED}).
 * Unknown accounts and unparseable phones both pay one bcrypt compare against a
 * dummy hash to reduce timing-based account-enumeration signals.
 *
 * <p>Sign-in attempts are bounded on three layers: per source address
 * ({@link RateLimitInterceptor}), per claimed credential
 * ({@link #enforceCredentialRateLimit}), and one shared per-account budget
 * ({@link SignInFailureBudget}) that both identifier paths of one account
 * drain together and a successful sign-in resets. Its {@code 429 SIGN_IN_LOCKED}
 * response only appears after that account's budget is exhausted, so below the
 * threshold every failure stays uniform {@code INVALID_CREDENTIALS}.
 *
 * <p>Transaction note: {@link #refresh} is deliberately NOT {@code @Transactional}
 * at this level — when {@link TokenService#rotate} reports reuse/expiry, the
 * family and access-token revocation must commit in its own transaction before the 401 is thrown;
 * rolling it back together with the rotation would silently defeat reuse
 * detection.
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository userRepository;
    private final EntityManager entityManager;
    private final PhoneService phoneService;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final AccessTokenRevocationService accessTokenRevocationService;
    private final RateLimitService rateLimitService;
    private final SignInFailureBudget signInFailureBudget;
    private final AuthResponseFactory responseFactory;
    private final RefreshReplayConfiguration.BoundaryHook boundaryHook;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;
    private final StompRevocationFence revocationFence;
    private final ObjectProvider<com.nexachat.e2ee.service.E2eeDeviceService> e2eeDeviceService;
    private final AdminRoleBootstrap adminRoleBootstrap;
    private final SignupEmailOtpService signupEmailOtp;
    private final Clock clock;

    /** Well-formed bcrypt used to equalize login timing for unknown accounts and malformed phones. */
    private final String dummyHash;

    /** Per-phone credential budget, on top of the interceptor's per-IP limit. */
    private static final long PHONE_RATE_CAPACITY = 20;
    private static final Duration PHONE_RATE_PERIOD = Duration.ofMinutes(5);

    public AuthService(UserRepository userRepository,
                       EntityManager entityManager,
                       PhoneService phoneService,
                       PasswordEncoder passwordEncoder,
                       TokenService tokenService,
                       AccessTokenRevocationService accessTokenRevocationService,
                       RateLimitService rateLimitService,
                       SignInFailureBudget signInFailureBudget,
                       AuthResponseFactory responseFactory,
                       RefreshReplayConfiguration.BoundaryHook boundaryHook,
                       ApplicationEventPublisher eventPublisher,
                       ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                       StompRevocationFence revocationFence,
                       ObjectProvider<com.nexachat.e2ee.service.E2eeDeviceService> e2eeDeviceService,
                       AdminRoleBootstrap adminRoleBootstrap,
                       SignupEmailOtpService signupEmailOtp,
                       Clock clock) {
        this.userRepository = userRepository;
        this.entityManager = entityManager;
        this.phoneService = phoneService;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.accessTokenRevocationService = accessTokenRevocationService;
        this.rateLimitService = rateLimitService;
        this.signInFailureBudget = signInFailureBudget;
        this.responseFactory = responseFactory;
        this.boundaryHook = boundaryHook;
        this.eventPublisher = eventPublisher;
        this.transactionManagerProvider = transactionManagerProvider;
        this.revocationFence = revocationFence;
        this.e2eeDeviceService = e2eeDeviceService;
        this.adminRoleBootstrap = adminRoleBootstrap;
        this.signupEmailOtp = signupEmailOtp;
        this.clock = clock;
        // Computed once at startup (~one bcrypt round), guaranteed to be a valid hash.
        this.dummyHash = passwordEncoder.encode("nexachat-timing-equalization");
    }

    public AuthResponse register(RegisterRequest request, String deviceLabel) {
        final String phone = normalizeForRegister(request.phone());
        PasswordPolicy.requireRegisterable(request.password());
        enforcePhoneRateLimit("register", phone);
        // A configured operator phone is never OTP-verified. Refuse to let an
        // unverified self-registration claim it, otherwise the next startup sweep
        // would promote that account to ROLE_ADMIN.
        if (adminRoleBootstrap != null && adminRoleBootstrap.isConfiguredAdminPhone(phone)) {
            throw ApiException.of(ApiErrorCode.PHONE_EXISTS, "Phone number is already registered");
        }
        // Hash outside the database transaction so CPU-heavy BCrypt work never pins a connection.
        final String passwordHash = passwordEncoder.encode(request.password());
        final String displayName = request.displayName().trim();

        return executeInTx(() -> {
            if (userRepository.existsByPhoneAndDeletedAtIsNull(phone)) {
                throw ApiException.of(ApiErrorCode.PHONE_EXISTS, "Phone number is already registered");
            }
            User user = User.create(phone, passwordHash, displayName);
            try {
                // saveAndFlush, not save: the INSERT must hit the UNIQUE constraint
                // NOW — save() alone defers the flush to commit-time, after this
                // method returns, and the violation would escape the catch.
                user = userRepository.saveAndFlush(user);
            } catch (DataIntegrityViolationException e) {
                // Two concurrent registers can both pass the existence check — the
                // UNIQUE constraint is the final arbiter, mapped back to the same contract.
                // Only the constraint name is logged; the violation message can embed
                // the offending column values.
                log.info("Register hit unique constraint {}", ConstraintNames.of(e));
                throw ApiException.of(ApiErrorCode.PHONE_EXISTS, "Phone number is already registered");
            }
            eventPublisher.publishEvent(new UserAccountCreatedEvent(user.getId()));
            log.info("Registered new account");
            // An unverified phone registration must never claim ROLE_ADMIN from
            // the configured admin phone list (B-H2): no promotion here.
            return issueSession(user, deviceLabel, LoginIssued.Method.PHONE, true);
        });
    }

    /**
     * Creates an account from an email address whose ownership was just proven
     * with a mailed code. The address becomes the verified sign-in identifier;
     * no phone number is needed.
     */
    public AuthResponse registerWithEmail(EmailRegisterRequest request, String deviceLabel) {
        final String email = EmailOtpService.normalizeEmail(request.email());
        PasswordPolicy.requireRegisterable(request.password());
        enforceCredentialRateLimit("register-email", "email|" + email);

        if (userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull(email)) {
            signupEmailOtp.dummyCompare(request.code());
            throw ApiException.of(ApiErrorCode.INVALID_OR_EXPIRED_CODE, "Code is invalid or expired");
        }
        final String passwordHash = passwordEncoder.encode(request.password());
        final String displayName = request.displayName().trim();
        final Instant now = clock.instant();

        AuthResponse created = executeInTx(() -> {
            if (!signupEmailOtp.consume(email, request.code())) {
                return null;
            }
            User user = User.createEmailAccount(displayName, email, passwordHash, now);
            try {
                user = userRepository.saveAndFlush(user);
            } catch (DataIntegrityViolationException e) {
                log.info("Email register hit unique constraint {}", ConstraintNames.of(e));
                throw ApiException.of(ApiErrorCode.EMAIL_ALREADY_IN_USE, "Email is already registered");
            }
            eventPublisher.publishEvent(new UserAccountCreatedEvent(user.getId()));
            log.info("Registered new account with email");
            return issueSession(user, deviceLabel, LoginIssued.Method.EMAIL, true);
        });
        if (created == null) {
            throw ApiException.of(ApiErrorCode.INVALID_OR_EXPIRED_CODE, "Code is invalid or expired");
        }
        return created;
    }

    private <T> T executeInTx(java.util.function.Supplier<T> work) {
        return executeInTx(work, false);
    }

    private <T> T executeInTx(java.util.function.Supplier<T> work, boolean readOnly) {
        PlatformTransactionManager txManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getObject();
        if (txManager == null) {
            return work.get();
        }
        TransactionTemplate template = new TransactionTemplate(txManager);
        template.setReadOnly(readOnly);
        return template.execute(status -> work.get());
    }

    private record LoginCandidate(UUID userId, String passwordHash, String accountBudgetKey,
                                  boolean suspended) {
    }

    public AuthResponse login(LoginRequest request, String deviceLabel) {
        if (!PasswordPolicy.fitsBcrypt(request.password())) {
            passwordEncoder.matches("nexachat-timing-equalization", dummyHash);
            throw invalidCredentials();
        }
        final String identifier = request.loginIdentifier();
        final String claimedEmail;
        final String claimedPhone;
        if (identifier.indexOf('@') >= 0) {
            try {
                claimedEmail = EmailOtpService.normalizeEmail(identifier);
            } catch (ApiException e) {
                passwordEncoder.matches(request.password(), dummyHash);
                throw invalidCredentials();
            }
            claimedPhone = null;
            enforceCredentialRateLimit("login", "email|" + claimedEmail);
        } else {
            claimedEmail = null;
            try {
                claimedPhone = phoneService.toE164(identifier);
            } catch (IllegalArgumentException e) {
                passwordEncoder.matches(request.password(), dummyHash);
                throw invalidCredentials();
            }
            enforcePhoneRateLimit("login", claimedPhone);
        }

        // Phase 1: short read-only lookup to capture candidate id, hash, and budget key.
        LoginCandidate candidate = executeInTx(() -> {
            User foundUser = claimedEmail != null
                    ? userRepository.findActiveByVerifiedEmail(claimedEmail).orElse(null)
                    : userRepository.findByPhoneAndDeletedAtIsNull(claimedPhone).orElse(null);
            if (foundUser == null || foundUser.isBot()) {
                return null;
            }
            return new LoginCandidate(
                    foundUser.getId(), foundUser.getPasswordHash(), accountBudgetKey(foundUser),
                    foundUser.isSuspended());
        }, true);

        if (candidate == null) {
            // Pay one bcrypt compare anyway so unknown vs known users take the same time.
            passwordEncoder.matches(request.password(), dummyHash);
            throw invalidCredentials();
        }

        // One shared failure budget per ACCOUNT, charged before BCrypt so locked
        // accounts pay no hash cost and DB connections are not held during BCrypt.
        if (candidate.accountBudgetKey() != null) {
            signInFailureBudget.chargeAttempt(candidate.accountBudgetKey());
        }

        String hash = candidate.passwordHash();
        boolean hasPassword = hash != null && !hash.isBlank();
        // Always pay exactly one bcrypt compare outside any DB transaction.
        boolean passwordMatches = passwordEncoder.matches(request.password(), hasPassword ? hash : dummyHash);
        if (!hasPassword || !passwordMatches) {
            throw invalidCredentials();
        }

        // Re-encode a successfully verified legacy/weaker hash at the configured
        // work factor. BCrypt stays outside any DB transaction or row lock. A
        // suspended candidate skips the encode entirely; phase 2 re-checks the
        // suspension under the row lock before any upgraded hash is persisted.
        final String upgradedHash = candidate.suspended()
                ? null
                : upgradedHashForLogin(request.password(), hash);

        // Phase 2: lock row, refresh, re-verify identifier ownership & hash unchanged, issue session.
        AuthResponse response = executeInTx(() -> {
            User user = userRepository.findByIdForUpdate(candidate.userId()).orElse(null);
            if (user == null) {
                throw invalidCredentials();
            }
            if (entityManager != null) {
                entityManager.refresh(user, LockModeType.PESSIMISTIC_WRITE);
            }
            if (user.isBot()) {
                throw invalidCredentials();
            }
            boolean stillOwned = user.getDeletedAt() == null
                    && (claimedEmail == null
                            || (claimedEmail.equals(user.getEmail()) && user.getEmailVerifiedAt() != null))
                    && (claimedPhone == null || claimedPhone.equals(user.getPhone()));
            if (!stillOwned || !Objects.equals(hash, user.getPasswordHash())) {
                throw invalidCredentials();
            }
            if (user.isSuspended()) {
                throw ApiException.of(ApiErrorCode.ACCOUNT_SUSPENDED, "Account is suspended");
            }
            if (candidate.accountBudgetKey() != null) {
                signInFailureBudget.onSuccessfulSignIn(candidate.accountBudgetKey());
            }
            return issueSession(user, deviceLabel,
                    claimedEmail == null ? LoginIssued.Method.PHONE : LoginIssued.Method.EMAIL, false);
        });

        // Phase 3 (best effort): persist the upgraded hash only if the row still
        // carries the verified hash and the account is still active. A failure or
        // a lost race leaves the old hash valid and never blocks this sign-in.
        if (upgradedHash != null) {
            persistUpgradedPasswordHash(candidate.userId(), hash, upgradedHash);
        }
        return response;
    }

    /**
     * Returns the raw password encoded at the configured work factor when the
     * stored hash should be upgraded, or {@code null} when it is already current.
     * Spring's {@code upgradeEncoding} only flags hashes weaker than the configured
     * cost, so legacy hashes stronger than it (cost 12 after the owner-approved
     * move to cost 10) are detected from their embedded cost too. Any failure is
     * swallowed (only the exception type is logged, never secrets or hashes) so
     * rehashing can never block a valid sign-in.
     */
    private String upgradedHashForLogin(String rawPassword, String currentHash) {
        try {
            boolean needsUpgrade = passwordEncoder.upgradeEncoding(currentHash)
                    || BcryptBoundedPasswordEncoder.bcryptCost(currentHash) > SecurityConfig.PASSWORD_ENCODER_COST;
            if (!needsUpgrade) {
                return null;
            }
            return passwordEncoder.encode(rawPassword);
        } catch (RuntimeException e) {
            log.warn("Password hash upgrade skipped before sign-in: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    /** Runs the conditional hash upgrade in its own short transaction; failures never block login. */
    private void persistUpgradedPasswordHash(UUID userId, String expectedHash, String upgradedHash) {
        try {
            executeInTx(() -> userRepository.upgradePasswordHashIfUnchanged(userId, expectedHash, upgradedHash));
        } catch (RuntimeException e) {
            log.warn("Password hash upgrade was not persisted: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Refresh rotation entry point. Not transactional here on purpose — see
     * class javadoc: the family revocation for a reused/expired token must
     * commit BEFORE the 401 is raised.
     */
    public AuthResponse refresh(RefreshRequest request, String deviceLabel) {
        return refresh(request, deviceLabel, null);
    }

    public AuthResponse refresh(RefreshRequest request, String deviceLabel, UUID requestKey) {
        TokenService.RotationResult rotation;
        try {
            rotation = tokenService.rotate(request.refreshToken(), requestKey, deviceLabel);
        } catch (RefreshTokenException e) {
            if (e.userId() != null) {
                // Separate transaction → refresh-family and access-token
                // revocation commit although this method then throws the 401.
                RefreshReplayConfiguration.Operation reason = e.errorCode() == ApiErrorCode.TOKEN_REUSED
                        ? RefreshReplayConfiguration.Operation.REUSE_REVOKE
                        : RefreshReplayConfiguration.Operation.EXPIRY_REVOKE;
                accessTokenRevocationService.revokeRefreshFamilyAndAccessTokens(e.userId(), reason);
                log.warn("Refresh-token {} detected; revoked all sessions",
                        e.errorCode() == ApiErrorCode.TOKEN_REUSED ? "reuse" : "expiry");
            }
            throw ApiException.of(e.errorCode(), e.getMessage());
        }
        // This seam is deliberately after TokenService's proxy has committed.
        boundaryHook.reached(RefreshReplayConfiguration.Boundary.AFTER_REFRESH_TRANSACTION_COMMIT,
                RefreshReplayConfiguration.Operation.ROTATE, rotation.userId(), rotation.predecessorId());

        var ownerState = new TransactionTemplate(
                transactionManagerProvider.getObject()).execute(status ->
                userRepository.findByIdForUpdate(rotation.userId())
                        .map(user -> user.getDeletedAt() != null || user.isBot()
                                ? OwnerState.DELETED
                                : user.isSuspended() ? OwnerState.SUSPENDED : OwnerState.ACTIVE)
                        .orElse(OwnerState.DELETED));
        if (ownerState != null && ownerState != OwnerState.ACTIVE) {
            tokenService.revokeIfOwned(rotation.response().refreshToken(), rotation.userId());
            throw ownerState == OwnerState.SUSPENDED
                    ? ApiException.of(ApiErrorCode.ACCOUNT_SUSPENDED, "Account is suspended")
                    : ApiException.of(ApiErrorCode.TOKEN_INVALID, "Refresh token is not valid");
        }
        return rotation.response();
    }

    private enum OwnerState {
        ACTIVE, SUSPENDED, DELETED
    }

    /**
     * Logout revokes the presented refresh lineage and advances access-token revocation.
     */
    @Transactional
    public void logout(UUID userId, String rawRefreshToken) {
        revocationFence.holdWriteUntilTransactionCompletion(userId);
        tokenService.revokeIfOwned(rawRefreshToken, userId);
        accessTokenRevocationService.revoke(userId);
    }

    /** Ends a browser session only after the shared cookie's lineage has been confirmed. */
    @Transactional
    public boolean logoutSocialSession(UUID userId, String rawRefreshToken) {
        revocationFence.holdWriteUntilTransactionCompletion(userId);
        if (!tokenService.revokeIfOwned(rawRefreshToken, userId)) {
            return false;
        }
        accessTokenRevocationService.revoke(userId);
        return true;
    }

    /** The Social controller verifies the browser proof before calling this revocation-only path. */
    @Transactional
    public boolean logoutProtectedSocialSession(UUID authenticatedUserId, String rawRefreshToken) {
        UUID owner = tokenService.findRefreshOwner(rawRefreshToken).orElse(null);
        if (owner == null || (authenticatedUserId != null && !owner.equals(authenticatedUserId))) {
            return false;
        }
        revocationFence.holdWriteUntilTransactionCompletion(owner);
        if (!tokenService.revokeLiveProtectedLineage(rawRefreshToken, owner)) {
            return false;
        }
        accessTokenRevocationService.revoke(owner);
        return true;
    }

    @Transactional
    public void logoutAll(UUID userId) {
        revocationFence.holdWriteUntilTransactionCompletion(userId);
        tokenService.revokeAllForUser(userId);
        accessTokenRevocationService.revoke(userId);
        // Every installation is signed out, so every device key is dead weight.
        var e2eeDevices = e2eeDeviceService.getIfAvailable();
        if (e2eeDevices != null) {
            e2eeDevices.revokeAllForUser(userId);
        }
    }

    public void changePassword(UUID userId, ChangePasswordRequest request) {
        // Phase 1: short read-only lookup for current hash outside any write lock or revocation fence.
        String existingHash = executeInTx(() -> {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
            if (user.getDeletedAt() != null || user.isBot()) {
                throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
            }
            String hash = user.getPasswordHash();
            if (hash == null || hash.isBlank()) {
                throw ApiException.of(ApiErrorCode.NO_PASSWORD_SET, "This account does not have a password");
            }
            return hash;
        }, true);

        // Phase 2: BCrypt verify + new hash OUTSIDE DB transactions and revocationFence.
        if (!passwordEncoder.matches(request.oldPassword(), existingHash)) {
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        PasswordPolicy.requireRegisterable(request.newPassword());
        UUID keepE2eeDevice = parseE2eeDeviceId(request.e2eeDeviceId());
        String newHash = passwordEncoder.encode(request.newPassword());

        // Phase 3: acquire revocationFence + row lock in a short transaction, verify hash unchanged, commit.
        executeInTx(() -> {
            revocationFence.holdWriteUntilTransactionCompletion(userId);
            User user = userRepository.findByIdForUpdate(userId)
                    .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
            if (user.getDeletedAt() != null || user.isBot()) {
                throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
            }
            if (!existingHash.equals(user.getPasswordHash())) {
                throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
            }
            user.changePasswordHash(newHash);
            userRepository.save(user);

            // A password change must kill every access token issued so far; the
            // client of the current session rotates with its kept refresh token.
            accessTokenRevocationService.revoke(userId);

            // "Revoke all other refresh tokens": keep the supplied session token alive
            // if the client passed one, otherwise revoke every session (FR-A6).
            if (request.refreshToken() != null && !request.refreshToken().isBlank()) {
                tokenService.revokeAllForUserExcept(userId, request.refreshToken());
            } else {
                tokenService.revokeAllForUser(userId);
            }
            // Ending other sessions also ends their E2EE receiver keys. Keep
            // only the caller's installation when it identified itself;
            // otherwise (older clients/Web) revoke every device key, because
            // no surviving session can prove which one is current.
            var e2eeDevices = e2eeDeviceService.getIfAvailable();
            if (e2eeDevices != null) {
                if (keepE2eeDevice != null) {
                    e2eeDevices.revokeAllForUserExcept(userId, keepE2eeDevice);
                } else {
                    e2eeDevices.revokeAllForUser(userId);
                }
            }
            log.info("Password changed");
            return null;
        });
    }

    /** Encodes a registerable password outside database transactions and row locks. */
    public String encodePassword(String rawPassword) {
        PasswordPolicy.requireRegisterable(rawPassword);
        return passwordEncoder.encode(rawPassword);
    }

    public void resetPassword(UUID userId, String newPassword) {
        String encodedHash = encodePassword(newPassword);
        executeInTx(() -> {
            resetPasswordWithEncodedHash(userId, encodedHash);
            return null;
        });
    }

    @Transactional
    public void resetPasswordWithEncodedHash(UUID userId, String encodedPasswordHash) {
        revocationFence.holdWriteUntilTransactionCompletion(userId);
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (user.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        user.changePasswordHash(encodedPasswordHash);
        userRepository.save(user);
        tokenService.revokeAllForUser(userId);
        accessTokenRevocationService.revoke(userId);
        var e2eeDevices = e2eeDeviceService.getIfAvailable();
        if (e2eeDevices != null) {
            e2eeDevices.revokeAllForUser(userId);
        }
        log.info("Password reset");
    }

    /**
     * Parses the optional E2EE device id supplied with a password change. A
     * malformed value is a client validation error, never a reason to fall
     * back to a wider or narrower revocation set.
     */
    private static UUID parseE2eeDeviceId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "e2eeDeviceId must be a UUID");
        }
    }

    private AuthResponse issueSession(User user, String deviceLabel, LoginIssued.Method method,
                                      boolean registration) {
        // Unverified phone registration carries no OTP proof and must never grant ROLE_ADMIN (B-H2).
        if (!(registration && method == LoginIssued.Method.PHONE)) {
            adminRoleBootstrap.promoteIfConfigured(user);
        }
        String refreshToken = tokenService.issue(user, deviceLabel);
        eventPublisher.publishEvent(new LoginIssued(user.getId(), method, registration));
        return responseFactory.create(user, refreshToken);
    }

    private String normalizeForRegister(String rawPhone) {
        try {
            return phoneService.toE164(rawPhone);
        } catch (IllegalArgumentException e) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Phone number is not valid");
        }
    }

    private static ApiException invalidCredentials() {
        return ApiException.of(ApiErrorCode.INVALID_CREDENTIALS, "Invalid email, phone number or password");
    }

    /**
     * Bounds credential guessing per account, not only per source address: an
     * attacker rotating IPs still exhausts one phone's budget. Runs after the
     * phone is normalized so the key is canonical E.164.
     */
    private void enforcePhoneRateLimit(String action, String phone) {
        enforceCredentialRateLimit(action, "phone|" + phone);
    }

    /**
     * Budget key for the ACCOUNT behind a locked row: its canonical E.164
     * phone when present, else its verified email (lowercased defensively;
     * addresses are normalized before they are stored). Accounts reached by
     * login always carry at least one of the two; a defensive null means no
     * charge happens rather than all rows sharing one key.
     */
    private static String accountBudgetKey(User user) {
        String phone = user.getPhone();
        if (phone != null && !phone.isBlank()) {
            return "phone|" + phone;
        }
        String email = user.getEmail();
        if (email != null && !email.isBlank()) {
            return "email|" + email.toLowerCase(Locale.ROOT);
        }
        return null;
    }

    private void enforceCredentialRateLimit(String action, String subject) {
        RateLimitService.Consumption consumption = rateLimitService.tryConsume(
                action + "|" + subject, PHONE_RATE_CAPACITY, PHONE_RATE_PERIOD);
        if (!consumption.allowed()) {
            throw ApiException.of(
                    ApiErrorCode.RATE_LIMITED,
                    "Rate limit exceeded, try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }
}
