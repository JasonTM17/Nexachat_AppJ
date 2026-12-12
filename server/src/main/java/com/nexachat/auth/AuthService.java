package com.nexachat.auth;

import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.EmailRegisterRequest;
import com.nexachat.auth.dto.ChangePasswordRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.admin.AdminRoleBootstrap;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.ConstraintNames;
import com.nexachat.recovery.EmailOtpService;
import com.nexachat.recovery.SignupEmailOtpService;
import com.nexachat.user.PhoneService;
import com.nexachat.user.User;
import com.nexachat.user.UserAccountCreatedEvent;
import com.nexachat.user.UserRepository;
import com.nexachat.ws.StompRevocationFence;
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
    private final ObjectProvider<com.nexachat.e2ee.E2eeDeviceService> e2eeDeviceService;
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
                       ObjectProvider<com.nexachat.e2ee.E2eeDeviceService> e2eeDeviceService,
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
            return issueSession(user, deviceLabel, false);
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
            return issueSession(user, deviceLabel);
        });
        if (created == null) {
            throw ApiException.of(ApiErrorCode.INVALID_OR_EXPIRED_CODE, "Code is invalid or expired");
        }
        return created;
    }

    private <T> T executeInTx(java.util.function.Supplier<T> work) {
        PlatformTransactionManager txManager = transactionManagerProvider == null
                ? null : transactionManagerProvider.getObject();
        if (txManager == null) {
            return work.get();
        }
        return new TransactionTemplate(txManager).execute(status -> work.get());
    }

    @Transactional
    public AuthResponse login(LoginRequest request, String deviceLabel) {
        if (!PasswordPolicy.fitsBcrypt(request.password())) {
            passwordEncoder.matches("nexachat-timing-equalization", dummyHash);
            throw invalidCredentials();
        }
        final String identifier = request.loginIdentifier();
        User foundUser;
        String claimedEmail = null;
        String claimedPhone = null;
        if (identifier.indexOf('@') >= 0) {
            String email;
            try {
                email = EmailOtpService.normalizeEmail(identifier);
            } catch (ApiException e) {
                passwordEncoder.matches(request.password(), dummyHash);
                throw invalidCredentials();
            }
            enforceCredentialRateLimit("login", "email|" + email);
            claimedEmail = email;
            // Only a verified email identifies an account, so an unverified claim cannot squat a login.
            foundUser = userRepository.findActiveByVerifiedEmail(email).orElse(null);
        } else {
            String phone;
            try {
                phone = phoneService.toE164(identifier);
            } catch (IllegalArgumentException e) {
                passwordEncoder.matches(request.password(), dummyHash);
                throw invalidCredentials();
            }
            enforcePhoneRateLimit("login", phone);
            claimedPhone = phone;
            foundUser = userRepository.findByPhoneAndDeletedAtIsNull(phone).orElse(null);
        }
        if (foundUser == null) {
            // Pay one bcrypt compare anyway so unknown vs known users take the same time.
            passwordEncoder.matches(request.password(), dummyHash);
            throw invalidCredentials();
        }
        User user = userRepository.findByIdForUpdate(foundUser.getId()).orElse(null);
        if (user == null) {
            passwordEncoder.matches(request.password(), dummyHash);
            throw invalidCredentials();
        }
        // The unlocked read above may already have placed a pre-lock snapshot in this persistence context.
        entityManager.refresh(user, LockModeType.PESSIMISTIC_WRITE);
        // One shared failure budget per ACCOUNT (the locked row's canonical phone,
        // or its verified email when no phone exists), charged after the row is
        // locked and before the bcrypt compare: email- and phone-path attempts
        // against the same account drain one bucket even when the source address
        // rotates, and a locked account pays no hash cost. A null key (row lost
        // both identifiers) skips the charge — such a row cannot sign in anyway.
        String accountBudgetKey = accountBudgetKey(user);
        if (accountBudgetKey != null) {
            signInFailureBudget.chargeAttempt(accountBudgetKey);
        }
        // The identifier that located this account must still belong to it once the row is locked: an email
        // removed or replaced (or an account deleted) between the lookup and the lock must not authorize a login.
        boolean stillOwned = user.getDeletedAt() == null
                && (claimedEmail == null
                        || (claimedEmail.equals(user.getEmail()) && user.getEmailVerifiedAt() != null))
                && (claimedPhone == null || claimedPhone.equals(user.getPhone()));
        String hash = user.getPasswordHash();
        boolean hasPassword = hash != null && !hash.isBlank();
        // Always pay exactly one bcrypt compare, so a passwordless account is not faster than a wrong password.
        boolean passwordMatches = passwordEncoder.matches(request.password(), hasPassword ? hash : dummyHash);
        if (!stillOwned || !hasPassword || !passwordMatches) {
            throw invalidCredentials();
        }
        if (user.isSuspended()) {
            throw ApiException.of(ApiErrorCode.ACCOUNT_SUSPENDED, "Account is suspended");
        }
        // A sign-in that reached this point succeeded, so the account's budget
        // starts the next window clean.
        if (accountBudgetKey != null) {
            signInFailureBudget.onSuccessfulSignIn(accountBudgetKey);
        }
        return issueSession(user, deviceLabel);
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
                        .map(user -> user.getDeletedAt() != null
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

    @Transactional
    public void changePassword(UUID userId, ChangePasswordRequest request) {
        revocationFence.holdWriteUntilTransactionCompletion(userId);
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }

        String existingHash = user.getPasswordHash();
        if (existingHash == null || existingHash.isBlank()) {
            throw ApiException.of(ApiErrorCode.NO_PASSWORD_SET, "This account does not have a password");
        }
        if (!passwordEncoder.matches(request.oldPassword(), existingHash)) {
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        PasswordPolicy.requireRegisterable(request.newPassword());
        user.changePasswordHash(passwordEncoder.encode(request.newPassword()));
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
        log.info("Password changed");
    }

    @Transactional
    public void resetPassword(UUID userId, String newPassword) {
        PasswordPolicy.requireRegisterable(newPassword);
        revocationFence.holdWriteUntilTransactionCompletion(userId);
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        user.changePasswordHash(passwordEncoder.encode(newPassword));
        userRepository.save(user);
        tokenService.revokeAllForUser(userId);
        accessTokenRevocationService.revoke(userId);
        log.info("Password reset");
    }

    private AuthResponse issueSession(User user, String deviceLabel) {
        return issueSession(user, deviceLabel, true);
    }

    private AuthResponse issueSession(User user, String deviceLabel, boolean promoteAdmin) {
        // Configured admin identities promote here (idempotent, inside the caller's
        // transaction) so admin-web works without a restart. Unverified phone
        // registration passes promoteAdmin=false: a phone number carries no OTP
        // proof, so it must never grant ROLE_ADMIN (B-H2).
        if (promoteAdmin) {
            adminRoleBootstrap.promoteIfConfigured(user);
        }
        String refreshToken = tokenService.issue(user, deviceLabel);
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
