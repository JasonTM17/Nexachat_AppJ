package com.nexachat.auth.google.service;


import com.nexachat.auth.google.event.GoogleAccountCreatedEvent;
import com.nexachat.auth.google.model.GoogleIdTokenClaims;
import com.nexachat.auth.google.config.GoogleSignInProperties;
import com.nexachat.auth.google.model.GoogleSignInResult;
import com.nexachat.auth.google.entity.UserIdentity;
import com.nexachat.auth.google.repository.UserIdentityRepository;
import com.nexachat.admin.support.AdminRoleBootstrap;
import com.nexachat.auth.support.AuthResponseFactory;
import com.nexachat.auth.model.LoginIssued;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.auth.service.TokenService;
import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.google.dto.GoogleLinkRequest;
import com.nexachat.auth.google.dto.GoogleSignInRequest;
import com.nexachat.auth.google.dto.GoogleUnlinkRequest;
import com.nexachat.auth.google.dto.LinkedIdentitiesResponse;
import com.nexachat.auth.google.dto.LinkedIdentityResponse;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.ConstraintNames;
import com.nexachat.recovery.service.EmailOtpService;
import com.nexachat.user.entity.User;
import com.nexachat.user.event.UserAccountCreatedEvent;
import com.nexachat.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Link, unlink and sign-in flows for Google identities.
 *
 * <p>Sign-in only succeeds for a Google {@code sub} that is already linked to a
 * NexaChat account. Email is never used to match an existing account
 * (account-takeover risk). Optional sign-up creates a row from the immutable
 * {@code sub} when {@code signupEnabled} is on. Errors are generic where a
 * third party could probe account existence.
 */
@Service
public class GoogleSignInService {

    private static final Logger log = LoggerFactory.getLogger(GoogleSignInService.class);

    /** Password re-authentication on link/unlink is bounded per account. */
    private static final long LINK_RATE_CAPACITY = 10;
    private static final Duration LINK_RATE_PERIOD = Duration.ofMinutes(5);

    private final GoogleSignInProperties properties;
    private final GoogleIdTokenVerifier verifier;
    private final GoogleNonceService nonceService;
    private final UserIdentityRepository identityRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokenService;
    private final AuthResponseFactory responseFactory;
    private final RateLimitService rateLimitService;
    private final ObjectProvider<PlatformTransactionManager> transactionManagerProvider;
    private final ApplicationEventPublisher eventPublisher;

    private final AdminRoleBootstrap adminRoleBootstrap;

    public GoogleSignInService(GoogleSignInProperties properties,
                               GoogleIdTokenVerifier verifier,
                               GoogleNonceService nonceService,
                               UserIdentityRepository identityRepository,
                               UserRepository userRepository,
                               PasswordEncoder passwordEncoder,
                               TokenService tokenService,
                               AuthResponseFactory responseFactory,
                               RateLimitService rateLimitService,
                               ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                               ApplicationEventPublisher eventPublisher,
                               AdminRoleBootstrap adminRoleBootstrap) {
        this.adminRoleBootstrap = adminRoleBootstrap;
        this.properties = properties;
        this.verifier = verifier;
        this.nonceService = nonceService;
        this.identityRepository = identityRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.tokenService = tokenService;
        this.responseFactory = responseFactory;
        this.rateLimitService = rateLimitService;
        this.transactionManagerProvider = transactionManagerProvider;
        this.eventPublisher = eventPublisher;
    }

    /** Every endpoint of a disabled feature answers 404 — existence is not disclosed. */
    public void requireEnabled() {
        if (!properties.enabled()) {
            throw ApiException.of(ApiErrorCode.NOT_FOUND, "Not found");
        }
    }

    public GoogleSignInResult signIn(GoogleSignInRequest request, String deviceLabel) {
        requireEnabled();
        GoogleIdTokenClaims claims = verifier.verify(request.idToken(), request.nonce());
        consumeNonce(request.nonce(), GoogleNonceService.PURPOSE_SIGNIN, null, null);

        // Keep remote JWKS access and the independently committed nonce update
        // outside this transaction. Otherwise concurrent requests can each hold
        // one pool connection while waiting for a REQUIRES_NEW connection.
        UserIdentity linked = identityRepository
                .findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, claims.subject())
                .orElse(null);
        if (linked != null) {
            return transactionTemplate().execute(status -> signInExisting(linked, deviceLabel));
        }
        if (!properties.signupEnabled()) {
            throw notLinked();
        }
        try {
            return isolatedCreateTransaction().execute(status -> createAccountFromGoogle(claims, deviceLabel));
        } catch (DataIntegrityViolationException exception) {
            // Only the constraint name is logged; the violation message can
            // embed the contested email address.
            log.info("Google sign-up hit unique constraint {}", ConstraintNames.of(exception));
            return transactionTemplate().execute(status ->
                    signInExisting(identityRepository
                                    .findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, claims.subject())
                                    .orElseThrow(() -> rethrowAfterDuplicateEmail(claims, exception)),
                            deviceLabel));
        }
    }

    private GoogleSignInResult signInExisting(UserIdentity identity, String deviceLabel) {
        UUID userId = identity.getUserId();
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(GoogleSignInService::notLinked);
        // Unlink takes the same user lock and can commit after the initial lookup.
        if (user.getDeletedAt() != null || identityRepository
                .findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, identity.getSubject())
                .map(UserIdentity::getUserId)
                .filter(userId::equals)
                .isEmpty()) {
            throw notLinked();
        }
        if (user.isBot()) {
            throw notLinked();
        }
        if (user.isSuspended()) {
            throw ApiException.of(ApiErrorCode.ACCOUNT_SUSPENDED, "Account is suspended");
        }
        adminRoleBootstrap.promoteIfConfigured(user);
        String refreshToken = tokenService.issue(user, deviceLabel);
        eventPublisher.publishEvent(new LoginIssued(user.getId(), LoginIssued.Method.GOOGLE, false));
        return new GoogleSignInResult(responseFactory.create(user, refreshToken), false);
    }

    private GoogleSignInResult createAccountFromGoogle(GoogleIdTokenClaims claims, String deviceLabel) {
        requireVerifiedEmailForCreation(claims);
        String normalizedEmail = claims.email().trim().toLowerCase(Locale.ROOT);
        if (userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull(normalizedEmail)) {
            throw ApiException.of(ApiErrorCode.GOOGLE_EMAIL_IN_USE,
                    "That email is already registered to another account");
        }
        Instant verifiedAt = Instant.now();
        User user = User.createGoogleOnly(
                displayNameFromGoogleClaims(claims), normalizedEmail, verifiedAt);
        user = userRepository.saveAndFlush(user);
        identityRepository.saveAndFlush(
                UserIdentity.link(user, UserIdentity.PROVIDER_GOOGLE, claims.subject(),
                        normalizedEmail));
        eventPublisher.publishEvent(new UserAccountCreatedEvent(user.getId()));
        eventPublisher.publishEvent(new GoogleAccountCreatedEvent(
                user.getId(),
                normalizedEmail,
                user.getDisplayName(),
                verifiedAt,
                LocaleContextHolder.getLocale()));
        adminRoleBootstrap.promoteIfConfigured(user);
        log.info("Registered new account from Google sign-in");
        String refreshToken = tokenService.issue(user, deviceLabel);
        eventPublisher.publishEvent(new LoginIssued(user.getId(), LoginIssued.Method.GOOGLE, true));
        return new GoogleSignInResult(responseFactory.create(user, refreshToken, true), true);
    }

    private RuntimeException rethrowAfterDuplicateEmail(
            GoogleIdTokenClaims claims, DataIntegrityViolationException cause) {
        String normalizedEmail = claims.email().trim().toLowerCase(Locale.ROOT);
        if (userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull(normalizedEmail)) {
            return ApiException.of(ApiErrorCode.GOOGLE_EMAIL_IN_USE,
                    "That email is already registered to another account");
        }
        return cause;
    }

    private static void requireVerifiedEmailForCreation(GoogleIdTokenClaims claims) {
        if (claims.email() == null || claims.email().isBlank() || !claims.emailVerified()) {
            throw ApiException.of(ApiErrorCode.GOOGLE_SIGN_IN_FAILED,
                    "Google sign-in could not be completed");
        }
    }

    private static String displayNameFromGoogleClaims(GoogleIdTokenClaims claims) {
        if (claims.name() != null && !claims.name().isBlank()) {
            return com.nexachat.common.util.TextTruncation.truncateUtf16Safe(claims.name().trim(), 60);
        }
        String email = claims.email();
        if (email != null && email.contains("@")) {
            String local = email.substring(0, email.indexOf('@')).trim();
            if (!local.isEmpty()) {
                return com.nexachat.common.util.TextTruncation.truncateUtf16Safe(local, 60);
            }
        }
        return "User";
    }

    public void link(UUID userId, String accessTokenId, GoogleLinkRequest request) {
        requireEnabled();
        enforceAccountRateLimit(userId, "google-link");
        User initialUser = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (initialUser.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (!hasPassword(initialUser) || !passwordEncoder.matches(request.password(), initialUser.getPasswordHash())) {
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        String verifiedHash = initialUser.getPasswordHash();

        GoogleIdTokenClaims claims = verifier.verify(request.idToken(), request.nonce());
        consumeNonce(request.nonce(), GoogleNonceService.PURPOSE_LINK, userId, accessTokenId);

        // The password check above preserves the request contract: a wrong
        // password does not burn a valid nonce. Recheck after locking without
        // repeating CPU-heavy BCrypt work under the FOR UPDATE row lock.
        transactionTemplate().executeWithoutResult(status -> linkInTransaction(userId, verifiedHash, claims));
    }

    private void linkInTransaction(UUID userId, String verifiedHash, GoogleIdTokenClaims claims) {
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (!hasPassword(user) || verifiedHash == null || !verifiedHash.equals(user.getPasswordHash())) {
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }

        UserIdentity existing = identityRepository
                .findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, claims.subject())
                .orElse(null);
        if (existing != null) {
            if (existing.getUserId().equals(userId)) {
                return; // idempotent: the same account is already linked
            }
            throw alreadyLinked();
        }
        if (identityRepository.findByUser_IdAndProvider(userId, UserIdentity.PROVIDER_GOOGLE).isPresent()) {
            throw alreadyLinked();
        }
        try {
            identityRepository.saveAndFlush(
                    UserIdentity.link(user, UserIdentity.PROVIDER_GOOGLE, claims.subject(),
                            claims.email()));
        } catch (DataIntegrityViolationException exception) {
            // A concurrent link won the unique constraint; keep the generic answer.
            // Only the constraint name is logged; the violation message can
            // embed column values.
            log.info("Google identity link hit unique constraint {}", ConstraintNames.of(exception));
            throw alreadyLinked();
        }
    }

    public void unlink(UUID userId, GoogleUnlinkRequest request) {
        requireEnabled();
        enforceAccountRateLimit(userId, "google-unlink");
        User snapshot = userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (snapshot.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        String verifiedHash = snapshot.getPasswordHash();
        if (verifiedHash == null || verifiedHash.isBlank()) {
            throw ApiException.of(ApiErrorCode.LAST_SIGN_IN_METHOD,
                    "The last sign-in method cannot be removed");
        }
        if (request.password() == null || !passwordEncoder.matches(request.password(), verifiedHash)) {
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        transactionTemplate().executeWithoutResult(status -> unlinkInTransaction(userId, verifiedHash));
    }

    private void unlinkInTransaction(UUID userId, String verifiedHash) {
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (user.getPasswordHash() == null || user.getPasswordHash().isBlank()) {
            throw ApiException.of(ApiErrorCode.LAST_SIGN_IN_METHOD,
                    "The last sign-in method cannot be removed");
        }
        if (!verifiedHash.equals(user.getPasswordHash())) {
            throw ApiException.of(ApiErrorCode.WRONG_PASSWORD, "Current password is incorrect");
        }
        UserIdentity identity = identityRepository
                .findByUser_IdAndProvider(userId, UserIdentity.PROVIDER_GOOGLE)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.NOT_FOUND, "No linked Google account"));
        identityRepository.delete(identity);
        identityRepository.flush();
    }

    @Transactional(readOnly = true)
    public LinkedIdentitiesResponse list(UUID userId) {
        requireEnabled();
        List<LinkedIdentityResponse> identities = identityRepository
                .findAllByUser_IdOrderByLinkedAtAsc(userId)
                .stream()
                .map(identity -> new LinkedIdentityResponse(
                        identity.getProvider(), identity.getEmailAtLink(), identity.getLinkedAt()))
                .toList();
        return new LinkedIdentitiesResponse(identities);
    }

    /** Issues a nonce for the authenticated link flow, bounded per account. */
    @Transactional
    public GoogleNonceService.IssuedNonce issueLinkNonce(UUID userId, String accessTokenId) {
        requireEnabled();
        User user = userRepository.findByIdForUpdate(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
        if (user.getDeletedAt() != null) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        if (user.isBot()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        enforceAccountRateLimit(userId, "google-link-nonce");
        return nonceService.issue(GoogleNonceService.PURPOSE_LINK, userId, accessTokenId);
    }

    @Transactional
    public GoogleNonceService.IssuedNonce issueRecoveryNonce(UUID userId, String accessTokenId, String email) {
        return issueLinkNonce(userId, recoveryBinding(accessTokenId, EmailOtpService.normalizeEmail(email)));
    }

    // The existing authenticated nonce store binds a challenge to a user and a token id.
    // Domain-separate recovery from linking and bind the intended destination as well.
    private static String recoveryBinding(String accessTokenId, String email) {
        if (accessTokenId == null || accessTokenId.isBlank()) {
            throw ApiException.of(ApiErrorCode.UNAUTHORIZED, "Authentication required");
        }
        return "recovery:" + GoogleNonceService.sha256Hex(
                GoogleNonceService.sha256Hex(accessTokenId) + ":" + email);
    }

    public RecoveryProof verifyEmailChange(UUID userId, String accessTokenId, String email,
                                           String idToken, String nonce) {
        requireEnabled();
        enforceAccountRateLimit(userId, "google-recovery");
        String normalized = EmailOtpService.normalizeEmail(email);
        String binding = recoveryBinding(accessTokenId, normalized);
        GoogleIdTokenClaims claims;
        try {
            claims = verifier.verify(idToken, nonce);
            consumeNonce(nonce, GoogleNonceService.PURPOSE_LINK, userId, binding);
        } catch (ApiException error) {
            // A rejected credential must not trigger the clients' session-refresh retry.
            if (error.getCode() == ApiErrorCode.GOOGLE_SIGN_IN_FAILED) {
                throw ApiException.of(ApiErrorCode.REAUTH_REQUIRED);
            }
            throw error;
        }
        RecoveryProof proof = new RecoveryProof(userId, normalized, claims.subject());
        proof.requireCurrent(userRepository.findById(userId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found")), normalized);
        return proof;
    }

    /** Only minted after verification. No token or nonce is retained for the deferred mail task. */
    public final class RecoveryProof {
        private final UUID owner;
        private final String destination;
        private final String subject;

        private RecoveryProof(UUID owner, String destination, String subject) {
            this.owner = owner;
            this.destination = destination;
            this.subject = subject;
        }

        /** Checked again under the user row lock before issuing an OTP. */
        public void requireCurrent(User user, String email) {
            if (!owner.equals(user.getId()) || !destination.equals(email) || user.hasPassword()
                    || user.getDeletedAt() != null || identityRepository
                    .findByUser_IdAndProvider(owner, UserIdentity.PROVIDER_GOOGLE)
                    .filter(identity -> subject.equals(identity.getSubject())).isEmpty()) {
                throw ApiException.of(ApiErrorCode.REAUTH_REQUIRED);
            }
        }
    }

    private void consumeNonce(String nonce, String purpose, UUID userId, String accessTokenId) {
        if (!nonceService.consume(nonce, purpose, userId, accessTokenId)) {
            throw ApiException.of(ApiErrorCode.GOOGLE_SIGN_IN_FAILED,
                    "Google sign-in could not be completed");
        }
    }

    private TransactionTemplate transactionTemplate() {
        return new TransactionTemplate(transactionManagerProvider.getObject());
    }

    private TransactionTemplate isolatedCreateTransaction() {
        TransactionTemplate isolated = new TransactionTemplate(transactionManagerProvider.getObject());
        isolated.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return isolated;
    }

    private void enforceAccountRateLimit(UUID userId, String action) {
        RateLimitService.Consumption consumption = rateLimitService.tryConsume(
                action + "|user|" + userId, LINK_RATE_CAPACITY, LINK_RATE_PERIOD);
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Rate limit exceeded, try again later",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private static ApiException notLinked() {
        return ApiException.of(ApiErrorCode.GOOGLE_ACCOUNT_NOT_LINKED,
                "This Google account is not linked to a NexaChat account");
    }

    private static ApiException alreadyLinked() {
        return ApiException.of(ApiErrorCode.GOOGLE_ACCOUNT_ALREADY_LINKED,
                "This Google account cannot be linked");
    }

    private static boolean hasPassword(User user) {
        String hash = user.getPasswordHash();
        return hash != null && !hash.isBlank();
    }
}
