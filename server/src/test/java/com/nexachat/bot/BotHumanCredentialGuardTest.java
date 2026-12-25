package com.nexachat.bot;

import com.nexachat.attachment.service.AvatarReferenceCoordinator;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.auth.service.AccessTokenRevocationService;
import com.nexachat.auth.support.AuthResponseFactory;
import com.nexachat.auth.service.AuthService;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.auth.exception.RefreshReplayCipher;
import com.nexachat.auth.config.RefreshReplayConfiguration;
import com.nexachat.auth.exception.RefreshTokenException;
import com.nexachat.auth.repository.RefreshTokenRepository;
import com.nexachat.auth.service.SignInFailureBudget;
import com.nexachat.auth.service.TokenService;
import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.ChangePasswordRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.auth.google.model.GoogleIdTokenClaims;
import com.nexachat.auth.google.service.GoogleIdTokenVerifier;
import com.nexachat.auth.google.service.GoogleNonceService;
import com.nexachat.auth.google.config.GoogleSignInProperties;
import com.nexachat.auth.google.service.GoogleSignInService;
import com.nexachat.auth.google.entity.UserIdentity;
import com.nexachat.auth.google.repository.UserIdentityRepository;
import com.nexachat.auth.google.dto.GoogleLinkRequest;
import com.nexachat.auth.google.dto.GoogleSignInRequest;
import com.nexachat.auth.google.dto.GoogleUnlinkRequest;
import com.nexachat.call.repository.CallRecordRepository;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.contact.repository.ContactRepository;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.service.GroupService;
import com.nexachat.mail.service.MailSender;
import com.nexachat.notification.service.DeviceTokenService;
import com.nexachat.notification.entity.UserDeviceToken;
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import com.nexachat.notification.dto.DeviceTokenRequest;
import com.nexachat.recovery.service.EmailOtpService;
import com.nexachat.recovery.model.OtpMail;
import com.nexachat.recovery.support.OtpMailDispatcher;
import com.nexachat.recovery.model.OtpPurpose;
import com.nexachat.user.service.AccountDeletionCoordination;
import com.nexachat.user.service.AccountDeletionService;
import com.nexachat.user.service.EmailRecoveryService;
import com.nexachat.user.service.PhoneService;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.admin.support.AdminRoleBootstrap;
import com.nexachat.recovery.service.SignupEmailOtpService;
import com.nexachat.ws.support.StompRevocationFence;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit-level bounded guard evidence for the HUMAN credential, recovery, device
 * and account-mutation writers. BOT targets are rejected before any credential
 * or persistence effect while HUMAN targets keep their existing path.
 */
class BotHumanCredentialGuardTest {

    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private static User botUser(UUID id) {
        User user = mock(User.class);
        when(user.getId()).thenReturn(id);
        when(user.isBot()).thenReturn(true);
        when(user.getDeletedAt()).thenReturn(null);
        return user;
    }

    private static User humanUser(UUID id) {
        User user = mock(User.class);
        when(user.getId()).thenReturn(id);
        when(user.isBot()).thenReturn(false);
        when(user.getDeletedAt()).thenReturn(null);
        return user;
    }

    private static ApiException apiFailure(Runnable action) {
        ApiException failure = catchThrowableOfType(ApiException.class, action::run);
        assertThat(failure).isNotNull();
        return failure;
    }

    // ------------------------------------------------------------ EmailOtpService

    @Test
    void emailOtpServiceRejectsBotBeforeAnyOtpEffect() {
        UUID botId = UUID.randomUUID();
        User bot = botUser(botId);
        UserRepository users = mock(UserRepository.class);
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));
        when(users.findById(botId)).thenReturn(Optional.of(bot));
        when(users.findAccountKindById(botId)).thenReturn(Optional.of(User.AccountKind.BOT));
        // The repository/hasher collaborators are package-private; the BOT
        // guards run before any of them is touched, so nulls prove that bound.
        EmailOtpService service = new EmailOtpService(users, null, null, null, CLOCK);

        assertThat(apiFailure(() -> service.beginEmailVerification(botId, "bot@example.com", "hash")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.activeVerificationEmail(botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.verifyEmail(botId, "123456")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.removeEmail(botId, null)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.issueAuthenticatedDeletionCode(botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.passwordlessVerifiedEmail(botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.requireHumanAccount(botId)).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(service.issueForPublicRequest(botId, OtpPurpose.VERIFY_EMAIL)).isEmpty();
    }

    @Test
    void emailOtpServiceKeepsHumanRecoveryPath() {
        UUID humanId = UUID.randomUUID();
        User human = humanUser(humanId);
        when(human.hasPassword()).thenReturn(false);
        when(human.hasVerifiedEmail()).thenReturn(true);
        when(human.getEmail()).thenReturn("owner@example.com");
        UserRepository users = mock(UserRepository.class);
        when(users.findAccountKindById(humanId)).thenReturn(Optional.of(User.AccountKind.HUMAN));
        when(users.findById(humanId)).thenReturn(Optional.of(human));
        EmailOtpService service = new EmailOtpService(users, null, null, null, CLOCK);

        assertThatCode(() -> service.requireHumanAccount(humanId)).doesNotThrowAnyException();
        assertThatCode(() -> service.requireHumanAccount(UUID.randomUUID())).doesNotThrowAnyException();
        assertThat(service.passwordlessVerifiedEmail(humanId)).isEqualTo("owner@example.com");
        verify(users).findById(humanId);
    }

    // -------------------------------------------------------- EmailRecoveryService

    @Test
    void emailRecoveryServiceGuardsBotBeforeMailAndRateLimitEffects() {
        UUID botId = UUID.randomUUID();
        for (int operation = 0; operation < 4; operation++) {
            EmailOtpService otpService = mock(EmailOtpService.class);
            MailSender mailSender = mock(MailSender.class);
            OtpMailDispatcher dispatcher = mock(OtpMailDispatcher.class);
            RateLimitService rateLimits = mock(RateLimitService.class);
            doThrow(ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"))
                    .when(otpService).requireHumanAccount(botId);
            EmailRecoveryService service = new EmailRecoveryService(
                    otpService, mailSender, dispatcher, rateLimits);
            final int mode = operation;
            assertThat(apiFailure(() -> runRecovery(service, mode, botId)).getCode())
                    .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
            verify(otpService).requireHumanAccount(botId);
            verifyNoInteractions(mailSender, dispatcher, rateLimits);
            verify(otpService, never()).passwordlessVerifiedEmail(any());
            verify(otpService, never()).activeVerificationEmail(any());
            verify(otpService, never()).removeEmail(any(), any());
            verify(otpService, never()).requireEmailVerificationCooldown(any());
        }
    }

    @Test
    void emailRecoveryServiceKeepsHumanDeletionCodeFlowOrderedAfterGuard() {
        UUID humanId = UUID.randomUUID();
        EmailOtpService otpService = mock(EmailOtpService.class);
        MailSender mailSender = mock(MailSender.class);
        OtpMailDispatcher dispatcher = mock(OtpMailDispatcher.class);
        RateLimitService rateLimits = mock(RateLimitService.class);
        when(otpService.passwordlessVerifiedEmail(humanId)).thenReturn("owner@example.com");
        when(mailSender.isAvailable()).thenReturn(true);
        when(rateLimits.tryConsume(anyString(), anyLong(), any()))
                .thenAnswer(invocation -> new RateLimitService.Consumption(true, 0));
        when(otpService.issueAuthenticatedDeletionCode(humanId))
                .thenReturn(new OtpMail(UUID.randomUUID(), "owner@example.com",
                        OtpPurpose.DELETE_ACCOUNT, "123456"));
        EmailRecoveryService service = new EmailRecoveryService(
                otpService, mailSender, dispatcher, rateLimits);

        service.requestDeletionCode(humanId);

        var order = inOrder(otpService, mailSender);
        order.verify(otpService).requireHumanAccount(humanId);
        order.verify(otpService).passwordlessVerifiedEmail(humanId);
        order.verify(mailSender).isAvailable();
        verify(dispatcher).dispatchAuthenticatedDeletion(any(), any());
    }

    private static void runRecovery(EmailRecoveryService service, int mode, UUID userId) {
        if (mode == 0) {
            service.requestVerification(userId, "bot@example.com", "pw");
        } else if (mode == 1) {
            service.verify(userId, "123456");
        } else if (mode == 2) {
            service.remove(userId, "pw");
        } else {
            service.requestDeletionCode(userId);
        }
    }

    // ---------------------------------------------------------- DeviceTokenService

    @Test
    void deviceTokenServiceRejectsBotBeforeTokenPersistence() {
        UUID botId = UUID.randomUUID();
        User bot = botUser(botId);
        UserDeviceTokenRepository tokens = mock(UserDeviceTokenRepository.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findById(botId)).thenReturn(Optional.of(bot));
        DeviceTokenService service = new DeviceTokenService(tokens, users);

        assertThat(apiFailure(() -> service.registerToken(botId,
                new DeviceTokenRequest("bot-token", "ANDROID", "Bot device"))).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.unregisterToken(botId, "bot-token")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verifyNoInteractions(tokens);
    }

    @Test
    void deviceTokenServiceKeepsHumanRegistrationAndRemoval() {
        UUID humanId = UUID.randomUUID();
        User human = humanUser(humanId);
        UserDeviceTokenRepository tokens = mock(UserDeviceTokenRepository.class);
        UserRepository users = mock(UserRepository.class);
        when(users.findByIdForUpdate(humanId)).thenReturn(Optional.of(human));
        when(tokens.findByUserIdAndToken(humanId, "human-token")).thenReturn(Optional.empty());
        when(tokens.save(any(UserDeviceToken.class))).thenAnswer(invocation -> invocation.getArgument(0));
        DeviceTokenService service = new DeviceTokenService(tokens, users);

        assertThat(service.registerToken(humanId,
                new DeviceTokenRequest("human-token", "ANDROID", "Human device")).token())
                .isEqualTo("human-token");
        service.unregisterToken(humanId, " human-token ");
        verify(tokens).save(any(UserDeviceToken.class));
        verify(tokens).deleteByUserIdAndToken(humanId, "human-token");
    }

    // -------------------------------------------------------- AccountDeletionService

    @Test
    void accountDeletionServiceRejectsBotBeforeAnyMutation() {
        UUID botId = UUID.randomUUID();
        User bot = botUser(botId);
        when(bot.hasVerifiedEmail()).thenReturn(true);
        UserRepository users = mock(UserRepository.class);
        when(users.findById(botId)).thenReturn(Optional.of(bot));
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));
        AccountDeletionService service = deletionService(users);

        assertThat(apiFailure(() -> service.deleteAccount(botId, "secret123")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.deleteAccountByVerifiedRecovery(botId)).getCode())
                .isEqualTo(ApiErrorCode.INVALID_OR_EXPIRED_CODE);
        verify(users, never()).saveAndFlush(any());
    }

    @Test
    void accountDeletionServiceKeepsHumanWrongPasswordPath() {
        UUID humanId = UUID.randomUUID();
        User human = humanUser(humanId);
        when(human.hasPassword()).thenReturn(true);
        when(human.getPasswordHash()).thenReturn("hash");
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.matches("wrong-password", "hash")).thenReturn(false);
        UserRepository users = mock(UserRepository.class);
        when(users.findById(humanId)).thenReturn(Optional.of(human));
        when(users.findByIdForUpdate(humanId)).thenReturn(Optional.of(human));
        AccountDeletionService service = deletionService(users, encoder);

        assertThat(apiFailure(() -> service.deleteAccount(humanId, "wrong-password")).getCode())
                .isEqualTo(ApiErrorCode.WRONG_PASSWORD);
        verify(users, never()).saveAndFlush(any());
    }

    private static AccountDeletionService deletionService(UserRepository users) {
        return deletionService(users, mock(PasswordEncoder.class));
    }

    @SuppressWarnings("unchecked")
    private static AccountDeletionService deletionService(UserRepository users, PasswordEncoder encoder) {
        return new AccountDeletionService(
                users,
                encoder,
                mock(TokenService.class),
                mock(UserDeviceTokenRepository.class),
                mock(ConversationMemberRepository.class),
                mock(CallRecordRepository.class),
                mock(GroupService.class),
                mock(StorageService.class),
                mock(AvatarReferenceCoordinator.class),
                mock(ContactRepository.class),
                CLOCK,
                null,
                mock(ApplicationEventPublisher.class),
                mock(AccountDeletionCoordination.class),
                mock(StompRevocationFence.class),
                mock(EmailOtpService.class),
                mock(ObjectProvider.class));
    }

    // ------------------------------------------------------------ AuthService

    @Test
    void authServiceLoginRejectsBotWithoutIssuingSession() {
        UUID botId = UUID.randomUUID();
        User bot = botUser(botId);
        UserRepository users = mock(UserRepository.class);
        EntityManager entityManager = mock(EntityManager.class);
        PhoneService phones = mock(PhoneService.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(encoder.encode(anyString())).thenReturn("dummy-hash");
        TokenService tokens = mock(TokenService.class);
        RateLimitService rateLimits = mock(RateLimitService.class);
        when(rateLimits.tryConsume(anyString(), anyLong(), any()))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        when(phones.toE164("+84912345678")).thenReturn("+84912345678");
        when(users.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(bot));
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));
        AuthService service = authService(users, entityManager, phones, encoder, tokens,
                rateLimits, mock(PlatformTransactionManager.class));

        assertThat(apiFailure(() -> service.login(
                new LoginRequest("+84912345678", "secret123"), "it-device")).getCode())
                .isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        verify(entityManager, never()).refresh(any(), any(LockModeType.class));
        verify(tokens, never()).issue(any(), any());
        verify(encoder).matches("secret123", "dummy-hash");
    }

    @Test
    void authServiceRefreshRejectsBotOwnerAfterRotation() {
        UUID botId = UUID.randomUUID();
        User bot = botUser(botId);
        UserRepository users = mock(UserRepository.class);
        TokenService tokens = mock(TokenService.class);
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        when(tx.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        when(tokens.rotate("bot-refresh", null, "it-device"))
                .thenReturn(new TokenService.RotationResult(botId, UUID.randomUUID(),
                        new AuthResponse(null, "access", 900, "rotated-refresh", 86400, true, null)));
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));
        AuthService service = authService(users, mock(EntityManager.class), mock(PhoneService.class),
                mock(PasswordEncoder.class), tokens, mock(RateLimitService.class), tx);

        assertThat(apiFailure(() -> service.refresh(
                new RefreshRequest("bot-refresh"), "it-device")).getCode())
                .isEqualTo(ApiErrorCode.TOKEN_INVALID);
        verify(tokens).revokeIfOwned("rotated-refresh", botId);
    }

    @Test
    void authServicePasswordWritersRejectBotBeforeCredentialLookup() {
        UUID botId = UUID.randomUUID();
        User bot = botUser(botId);
        UserRepository users = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));
        AuthService service = authService(users, mock(EntityManager.class), mock(PhoneService.class),
                encoder, mock(TokenService.class), mock(RateLimitService.class),
                mock(PlatformTransactionManager.class));

        assertThat(apiFailure(() -> service.changePassword(botId,
                new ChangePasswordRequest("old-password", "new-password-1", null))).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.resetPassword(botId, "new-password-1")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verify(encoder, never()).matches(anyString(), anyString());
        verify(users, never()).save(any());
    }

    @SuppressWarnings("unchecked")
    private static AuthService authService(UserRepository users,
                                           EntityManager entityManager,
                                           PhoneService phones,
                                           PasswordEncoder encoder,
                                           TokenService tokens,
                                           RateLimitService rateLimits,
                                           PlatformTransactionManager tx) {
        ObjectProvider<PlatformTransactionManager> txProvider = mock(ObjectProvider.class);
        when(txProvider.getObject()).thenReturn(tx);
        return new AuthService(users, entityManager, phones, encoder, tokens,
                mock(AccessTokenRevocationService.class), rateLimits,
                mock(SignInFailureBudget.class), mock(AuthResponseFactory.class),
                (boundary, operation, userId, tokenId) -> { },
                mock(ApplicationEventPublisher.class), txProvider,
                mock(StompRevocationFence.class), mock(ObjectProvider.class),
                mock(AdminRoleBootstrap.class), mock(SignupEmailOtpService.class), CLOCK);
    }

    // ------------------------------------------------------------ TokenService

    @Test
    void tokenServiceRejectsBotOnIssueAndRotate() {
        UUID botId = UUID.randomUUID();
        User bot = botUser(botId);
        RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
        UserRepository users = mock(UserRepository.class);
        EntityManager entityManager = mock(EntityManager.class);
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));
        when(refreshTokens.findUserIdByTokenHash(anyString()))
                .thenReturn(Optional.of(botId));
        TokenService service = new TokenService(refreshTokens, users, entityManager,
                new JwtProperties("test-secret", 900, 14), mock(RefreshReplayCipher.class),
                mock(AuthResponseFactory.class),
                (boundary, operation, userId, tokenId) -> { });

        assertThat(apiFailure(() -> service.issue(bot, "it-device")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        RefreshTokenException rotation = catchThrowableOfType(RefreshTokenException.class,
                () -> service.rotate("raw-token", null, "it-device"));
        assertThat(rotation).isNotNull();
        assertThat(rotation.errorCode()).isEqualTo(ApiErrorCode.TOKEN_INVALID);
        assertThat(rotation.userId()).isNull();
        verify(entityManager).refresh(bot, LockModeType.PESSIMISTIC_WRITE);
        verify(refreshTokens, never()).save(any());
        verify(refreshTokens, never()).saveAndFlush(any());
        verify(refreshTokens, never()).findByTokenHashForUpdate(any());
    }

    // -------------------------------------------------------- GoogleSignInService

    @Test
    void googleSignInServiceRejectsBotLinkUnlinkNonceAndSignIn() {
        UUID botId = UUID.randomUUID();
        User bot = botUser(botId);
        GoogleIdTokenVerifier verifier = mock(GoogleIdTokenVerifier.class);
        GoogleNonceService nonces = mock(GoogleNonceService.class);
        UserIdentityRepository identities = mock(UserIdentityRepository.class);
        UserRepository users = mock(UserRepository.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        TokenService tokens = mock(TokenService.class);
        RateLimitService rateLimits = mock(RateLimitService.class);
        PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
        when(rateLimits.tryConsume(anyString(), anyLong(), any()))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        when(tx.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        when(users.findById(botId)).thenReturn(Optional.of(bot));
        when(users.findByIdForUpdate(botId)).thenReturn(Optional.of(bot));
        when(verifier.verify("id-token", "nonce"))
                .thenReturn(new GoogleIdTokenClaims("google-sub", "bot@example.com", true, "Bot"));
        when(nonces.consume(any(), any(), any(), any())).thenReturn(true);
        UserIdentity identity = mock(UserIdentity.class);
        when(identity.getUserId()).thenReturn(botId);
        when(identities.findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, "google-sub"))
                .thenReturn(Optional.of(identity));
        GoogleSignInService service = googleService(verifier, nonces, identities, users, encoder,
                tokens, rateLimits, tx);

        assertThat(apiFailure(() -> service.signIn(
                new GoogleSignInRequest("id-token", "nonce"), "it-device")).getCode())
                .isEqualTo(ApiErrorCode.GOOGLE_ACCOUNT_NOT_LINKED);
        assertThat(apiFailure(() -> service.link(botId, "access-id",
                new GoogleLinkRequest("id-token", "nonce", "password123"))).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.unlink(botId,
                new GoogleUnlinkRequest("password123"))).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(apiFailure(() -> service.issueLinkNonce(botId, "access-id")).getCode())
                .isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        verify(tokens, never()).issue(any(), any());
        verify(nonces, never()).issue(any(), any(), any());
        verify(identities, never()).saveAndFlush(any());
        verify(identities, never()).delete(any());
    }

    @SuppressWarnings("unchecked")
    private static GoogleSignInService googleService(GoogleIdTokenVerifier verifier,
                                                     GoogleNonceService nonces,
                                                     UserIdentityRepository identities,
                                                     UserRepository users,
                                                     PasswordEncoder encoder,
                                                     TokenService tokens,
                                                     RateLimitService rateLimits,
                                                     PlatformTransactionManager tx) {
        GoogleSignInProperties properties = new GoogleSignInProperties(
                true, "test-audience", "http://localhost/certs", 300,
                List.of("test-android"), false, null);
        ObjectProvider<PlatformTransactionManager> txProvider = mock(ObjectProvider.class);
        when(txProvider.getObject()).thenReturn(tx);
        return new GoogleSignInService(properties, verifier, nonces, identities, users, encoder,
                tokens, mock(AuthResponseFactory.class), rateLimits, txProvider,
                mock(ApplicationEventPublisher.class), mock(AdminRoleBootstrap.class));
    }
}
