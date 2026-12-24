package com.nexachat.auth.service;

import com.nexachat.auth.dto.AuthResponse;
import com.nexachat.auth.dto.ChangePasswordRequest;
import com.nexachat.auth.dto.LoginRequest;
import com.nexachat.auth.dto.RefreshRequest;
import com.nexachat.auth.dto.RegisterRequest;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.message.config.MessageRecallProperties;
import com.nexachat.user.service.PhoneService;
import com.nexachat.user.entity.User;
import com.nexachat.user.event.UserAccountCreatedEvent;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.support.StompRevocationFence;
import com.nexachat.e2ee.service.E2eeDeviceService;
import com.nexachat.user.dto.UserResponse;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.beans.factory.ObjectProvider;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.auth.config.RefreshReplayConfiguration;
import com.nexachat.auth.exception.RefreshTokenException;
import com.nexachat.auth.support.AuthResponseFactory;
@ExtendWith(MockitoExtension.class)
public class AuthServiceTest {

    @Mock
    private UserRepository userRepository;
    @Mock
    private EntityManager entityManager;
    @Mock
    private PhoneService phoneService;
    @Mock
    private PasswordEncoder passwordEncoder;
    @Mock
    private JwtService jwtService;
    @Mock
    private TokenService tokenService;
    @Mock
    private RateLimitService rateLimitService;
    @Mock
    private SignInFailureBudget signInFailureBudget;
    @Mock
    private AccessTokenRevocationService accessTokenRevocationService;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private PlatformTransactionManager transactionManager;
    @Mock
    private ObjectProvider<PlatformTransactionManager> transactionManagerProvider;
    @Mock
    private StompRevocationFence revocationFence;
    @Mock
    private ObjectProvider<E2eeDeviceService> e2eeDeviceService;
    @Mock
    private com.nexachat.admin.support.AdminRoleBootstrap adminRoleBootstrap;
    @Mock
    private com.nexachat.recovery.service.SignupEmailOtpService signupEmailOtp;

    private AuthService authService;

    @BeforeEach
    public void setUp() {
        // lenient: these stubs cover the happy paths of several tests and the
        // constructor-time dummy-hash encode.
        lenient().when(passwordEncoder.encode(anyString()))
                .thenAnswer(inv -> "hashed:" + inv.getArgument(0));
        lenient().when(jwtService.generateAccessToken(any())).thenReturn("access-jwt");
        lenient().when(jwtService.accessTokenExpiresIn()).thenReturn(900L);
        lenient().when(tokenService.issue(any(), any())).thenReturn("refresh-opaque");
        lenient().when(userRepository.saveAndFlush(any())).thenAnswer(inv -> {
            User user = inv.getArgument(0);
            if (user == null) {
                return null;
            }
            if (user.getId() == null) {
                ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
            }
            return user;
        });
        lenient().when(rateLimitService.tryConsume(anyString(), anyLong(), any()))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        lenient().when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        lenient().when(transactionManagerProvider.getObject()).thenReturn(transactionManager);
        authService = new AuthService(userRepository, entityManager, phoneService, passwordEncoder,
                tokenService, accessTokenRevocationService, rateLimitService, signInFailureBudget,
                new AuthResponseFactory(jwtService, new MessageRecallProperties()),
                (boundary, operation, userId, tokenId) -> { }, eventPublisher, transactionManagerProvider,
                revocationFence, e2eeDeviceService, adminRoleBootstrap,
                signupEmailOtp, java.time.Clock.fixed(java.time.Instant.parse("2026-11-17T00:00:00Z"), java.time.ZoneOffset.UTC));
    }

    private static User userWithId(String phone, String passwordHash, String displayName) {
        User user = User.create(phone, passwordHash, displayName);
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        return user;
    }

    // ------------------------------------------------------------- register by email

    @Test
    public void registerWithEmail_validCode_createsVerifiedEmailAccount() {
        when(userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull("minh@example.com"))
                .thenReturn(false);
        when(signupEmailOtp.consume("minh@example.com", "123456")).thenReturn(true);

        AuthResponse response = authService.registerWithEmail(
                new com.nexachat.auth.dto.EmailRegisterRequest(
                        " Minh@Example.com ", "123456", "password123", " Minh "), "ua");

        assertThat(response.accessToken()).isNotBlank();
        org.mockito.ArgumentCaptor<User> saved = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(userRepository).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getEmail()).isEqualTo("minh@example.com");
        assertThat(saved.getValue().hasVerifiedEmail()).isTrue();
        assertThat(saved.getValue().getPhone()).isNull();
        assertThat(saved.getValue().getDisplayName()).isEqualTo("Minh");
    }

    @Test
    public void registerWithEmail_wrongCode_isRejectedWithoutCreatingAnAccount() {
        when(signupEmailOtp.consume("minh@example.com", "000000")).thenReturn(false);

        assertThatThrownBy(() -> authService.registerWithEmail(
                new com.nexachat.auth.dto.EmailRegisterRequest(
                        "minh@example.com", "000000", "password123", "Minh"), "ua"))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.INVALID_OR_EXPIRED_CODE);
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    public void registerWithEmail_emailAlreadyVerifiedElsewhere_looksLikeABadCode() {
        when(userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull("minh@example.com"))
                .thenReturn(true);

        assertThatThrownBy(() -> authService.registerWithEmail(
                new com.nexachat.auth.dto.EmailRegisterRequest(
                        "minh@example.com", "123456", "password123", "Minh"), "ua"))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.INVALID_OR_EXPIRED_CODE);
        verify(signupEmailOtp, never()).consume(anyString(), anyString());
    }

    @Test
    public void registerWithEmail_consumesOtpInsideRegistrationTransactionSoTransientFailureRollsBack() {
        when(userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull("minh@example.com"))
                .thenReturn(false);
        when(signupEmailOtp.consume("minh@example.com", "123456")).thenReturn(true);
        when(userRepository.saveAndFlush(any())).thenThrow(new org.springframework.dao.QueryTimeoutException("transient"));

        org.mockito.InOrder inOrder = org.mockito.Mockito.inOrder(transactionManager, signupEmailOtp, userRepository);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> authService.registerWithEmail(
                new com.nexachat.auth.dto.EmailRegisterRequest(
                        "minh@example.com", "123456", "password123", "Minh"), "ua"))
                .isInstanceOf(org.springframework.dao.QueryTimeoutException.class);
        inOrder.verify(transactionManager).getTransaction(any(TransactionDefinition.class));
        inOrder.verify(signupEmailOtp).consume("minh@example.com", "123456");
        inOrder.verify(userRepository).saveAndFlush(any());
        inOrder.verify(transactionManager).rollback(any());
    }

    // ------------------------------------------------------------- register

    @Test
    public void register_success_normalizesHashesAndIssuesTokens() {
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.existsByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(false);

        AuthResponse response = authService.register(
                new RegisterRequest("0912345678", "secret123", "  Minh Tran  "), "JUnit-Agent");

        assertThat(response.user().phone()).isEqualTo("+84912345678");
        assertThat(response.user().displayName()).isEqualTo("Minh Tran");
        assertThat(response.accessToken()).isEqualTo("access-jwt");
        assertThat(response.accessTokenExpiresIn()).isEqualTo(900);
        assertThat(response.refreshToken()).isEqualTo("refresh-opaque");
        assertThat(response.recallWindowSeconds()).isEqualTo(86_400);
        assertThat(response.groupAdminMayRecallAfterWindow()).isTrue();

        ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
        verify(userRepository).saveAndFlush(saved.capture());
        verify(eventPublisher).publishEvent(new UserAccountCreatedEvent(saved.getValue().getId()));
        assertThat(saved.getValue().getPhone()).isEqualTo("+84912345678");
        assertThat(saved.getValue().getPasswordHash()).isEqualTo("hashed:secret123");
        verify(tokenService).issue(saved.getValue(), "JUnit-Agent");
    }

    @Test
    public void register_duplicatePhone_throwsPhoneExists409() {
        when(phoneService.toE164(anyString())).thenReturn("+84912345678");
        when(userRepository.existsByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class, 
                () -> authService.register(new RegisterRequest("0912345678", "secret123", "Minh"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.PHONE_EXISTS);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        verify(userRepository, never()).saveAndFlush(any());
    }

    @Test
    public void register_uniqueConstraintRaceOnSave_mapsToPhoneExists() {
        when(phoneService.toE164(anyString())).thenReturn("+84912345678");
        when(userRepository.existsByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(false);
        when(userRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("users_phone_active_key"));

        ApiException ex = catchThrowableOfType(ApiException.class, 
                () -> authService.register(new RegisterRequest("0912345678", "secret123", "Minh"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.PHONE_EXISTS);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT.value());
    }

    @Test
    public void register_invalidPhone_throwsValidationFailed400() {
        when(phoneService.toE164(anyString())).thenThrow(new IllegalArgumentException("not a number"));

        ApiException ex = catchThrowableOfType(ApiException.class, 
                () -> authService.register(new RegisterRequest("abc", "secret123", "Minh"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
        verify(userRepository, never()).existsByPhoneAndDeletedAtIsNull(anyString());
    }

    @Test
    public void register_unverifiedPhoneRegistration_neverPromotesToAdmin() {
        // B-H2: a self-registered (unverified) phone — even one configured in
        // NEXACHAT_ADMIN_PHONES — must not trigger admin promotion at register.
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.existsByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(false);

        authService.register(new RegisterRequest("0912345678", "secret123", "Minh"), null);

        verify(adminRoleBootstrap, never()).promoteIfConfigured(any());
    }

    @Test
    public void registerWithEmail_verifiedEmailRegistration_mayPromoteAdmin() {
        when(userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull("minh@example.com"))
                .thenReturn(false);
        when(signupEmailOtp.consume("minh@example.com", "123456")).thenReturn(true);

        authService.registerWithEmail(
                new com.nexachat.auth.dto.EmailRegisterRequest(
                        "minh@example.com", "123456", "password123", "Minh"), "ua");

        verify(adminRoleBootstrap).promoteIfConfigured(any());
    }

    // ---------------------------------------------------------------- login

    @Test
    public void login_success_issuesTokens() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", "stored-hash")).thenReturn(true);

        AuthResponse response = authService.login(new LoginRequest("0912345678", "secret123"), "JUnit");

        assertThat(response.user().id()).isEqualTo(user.getId());
        assertThat(response.accessToken()).isEqualTo("access-jwt");
        assertThat(response.refreshToken()).isEqualTo("refresh-opaque");
    }

    @Test
    public void login_wrongPassword_throwsInvalidCredentials401() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(phoneService.toE164(anyString())).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("nope", "stored-hash")).thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class, 
                () -> authService.login(new LoginRequest("0912345678", "nope"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        verify(tokenService, never()).issue(any(), any());
    }

    @Test
    public void login_unknownUser_throwsIdenticalInvalidCredentials_andPaysBcryptCompare() {
        when(phoneService.toE164(anyString())).thenReturn("+84999999999");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84999999999")).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class, 
                () -> authService.login(new LoginRequest("0999999999", "whatever123"), null));

        // Same code/status/message as the wrong-password case → no account enumeration.
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        // Timing equalization: one bcrypt compare still runs against the dummy hash.
        verify(passwordEncoder).matches("whatever123", "hashed:nexachat-timing-equalization");
    }

    @Test
    public void login_unparseablePhone_throwsInvalidCredentialsNotValidation() {
        when(phoneService.toE164(anyString())).thenThrow(new IllegalArgumentException("bad phone"));

        ApiException ex = catchThrowableOfType(ApiException.class, 
                () -> authService.login(new LoginRequest("not-a-phone", "whatever123"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        verify(userRepository, never()).findByPhoneAndDeletedAtIsNull(anyString());
        verify(passwordEncoder).matches("whatever123", "hashed:nexachat-timing-equalization");
    }

    @Test
    public void login_verifiedEmail_issuesTokens() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        ownVerifiedEmail(user, "minh@example.com");
        when(userRepository.findActiveByVerifiedEmail("minh@example.com")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", "stored-hash")).thenReturn(true);

        AuthResponse response = authService.login(
                new LoginRequest(null, "  Minh@Example.COM ", "secret123"), "JUnit");

        assertThat(response.user().id()).isEqualTo(user.getId());
        verify(phoneService, never()).toE164(anyString());
    }

    @Test
    public void login_unknownEmail_isIndistinguishableFromWrongPassword() {
        when(userRepository.findActiveByVerifiedEmail("ghost@example.com")).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest(null, "ghost@example.com", "whatever123"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        verify(passwordEncoder).matches("whatever123", "hashed:nexachat-timing-equalization");
    }

    @Test
    public void login_malformedEmail_throwsInvalidCredentialsNotValidation() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest(null, "not an@email", "whatever123"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        verify(userRepository, never()).findActiveByVerifiedEmail(anyString());
        verify(passwordEncoder).matches("whatever123", "hashed:nexachat-timing-equalization");
    }

    @Test
    public void login_identifierWinsOverLegacyPhoneAndSpellingsShareOneRateBudget() {
        when(userRepository.findActiveByVerifiedEmail("minh@example.com")).thenReturn(Optional.empty());

        catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("0912345678", "MINH@example.com", "whatever123"), null));
        catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest(null, " minh@EXAMPLE.com ", "whatever123"), null));

        verify(rateLimitService, org.mockito.Mockito.times(2)).tryConsume(
                org.mockito.ArgumentMatchers.eq("login|email|minh@example.com"),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.any());
    }

    // ---------------------------------------- shared per-account sign-in budget

    @Test
    public void login_phonePath_chargesTheSharedAccountBudgetKeyedByTheAccountsPhone() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("nope", "stored-hash")).thenReturn(false);

        catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("0912345678", "nope"), null));

        verify(signInFailureBudget).chargeAttempt("phone|+84912345678");
    }

    @Test
    public void login_emailPathOnAnAccountWithAPhone_chargesTheSameSharedKey() {
        // The named gap: both identifier paths of ONE account must drain a
        // single budget, not one budget per claimed credential.
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        ownVerifiedEmail(user, "minh@example.com");
        when(userRepository.findActiveByVerifiedEmail("minh@example.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("nope", "stored-hash")).thenReturn(false);

        catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest(null, "minh@example.com", "nope"), null));

        verify(signInFailureBudget).chargeAttempt("phone|+84912345678");
    }

    @Test
    public void login_emailOnlyAccount_chargesTheEmailKeyedBudget() {
        User user = User.createEmailAccount("Minh", "minh@example.com", "stored-hash",
                java.time.Instant.parse("2026-11-17T00:00:00Z"));
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
        when(userRepository.findActiveByVerifiedEmail("minh@example.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("nope", "stored-hash")).thenReturn(false);

        catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest(null, "minh@example.com", "nope"), null));

        verify(signInFailureBudget).chargeAttempt("email|minh@example.com");
    }

    @Test
    public void login_success_chargesThenResetsTheSharedAccountBudget() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", "stored-hash")).thenReturn(true);

        authService.login(new LoginRequest("0912345678", "secret123"), "JUnit");

        verify(signInFailureBudget).chargeAttempt("phone|+84912345678");
        verify(signInFailureBudget).onSuccessfulSignIn("phone|+84912345678");
    }

    @Test
    public void login_wrongPassword_chargesTheBudgetButNeverResetsIt() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("nope", "stored-hash")).thenReturn(false);

        catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("0912345678", "nope"), null));

        verify(signInFailureBudget).chargeAttempt("phone|+84912345678");
        verify(signInFailureBudget, never()).onSuccessfulSignIn(anyString());
    }

    @Test
    public void login_suspendedAccount_chargesTheBudgetWithoutResettingIt() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        user.suspend(java.time.Instant.parse("2026-11-17T00:00:00Z"), "moderation", UUID.randomUUID());
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", "stored-hash")).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("0912345678", "secret123"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ACCOUNT_SUSPENDED);
        verify(signInFailureBudget).chargeAttempt("phone|+84912345678");
        // A suspended sign-in is refused, not successful, so the charge stands.
        verify(signInFailureBudget, never()).onSuccessfulSignIn(anyString());
    }

    @Test
    public void login_unknownAccountAndUnparseableIdentifiers_neverTouchTheAccountBudget() {
        when(phoneService.toE164(anyString())).thenReturn("+84999999999");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84999999999")).thenReturn(Optional.empty());

        catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("0999999999", "whatever123"), null));

        when(phoneService.toE164(anyString())).thenThrow(new IllegalArgumentException("bad phone"));
        catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("not-a-phone", "whatever123"), null));

        // No account row was resolved, so nothing was charged — unknown
        // identifiers keep the uniform 401 contract with no budget signal.
        verify(signInFailureBudget, never()).chargeAttempt(anyString());
        verify(signInFailureBudget, never()).onSuccessfulSignIn(anyString());
    }

    @Test
    public void login_emailRemovedBeforeTheRowLockIsAcquired_isRejectedWithoutASession() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        ownVerifiedEmail(user, "minh@example.com");
        when(userRepository.findActiveByVerifiedEmail("minh@example.com")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", "stored-hash")).thenReturn(true);
        org.mockito.Mockito.doAnswer(invocation -> {
            org.springframework.test.util.ReflectionTestUtils.setField(user, "email", null);
            org.springframework.test.util.ReflectionTestUtils.setField(user, "emailVerifiedAt", null);
            return null;
        }).when(entityManager).refresh(any(), any(jakarta.persistence.LockModeType.class));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest(null, "minh@example.com", "secret123"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        verify(tokenService, never()).issue(any(), any());
    }

    @Test
    public void login_emailReplacedBeforeTheRowLockIsAcquired_isRejectedWithoutASession() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        ownVerifiedEmail(user, "minh@example.com");
        when(userRepository.findActiveByVerifiedEmail("minh@example.com")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", "stored-hash")).thenReturn(true);
        org.mockito.Mockito.doAnswer(invocation -> {
            org.springframework.test.util.ReflectionTestUtils.setField(user, "email", "other@example.com");
            return null;
        }).when(entityManager).refresh(any(), any(jakarta.persistence.LockModeType.class));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest(null, "minh@example.com", "secret123"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        verify(tokenService, never()).issue(any(), any());
    }

    @Test
    public void login_passwordlessVerifiedEmail_paysOneDummyCompareAndIsRejected() {
        User user = userWithId("+84912345678", null, "Google Only");
        org.springframework.test.util.ReflectionTestUtils.setField(user, "passwordHash", null);
        ownVerifiedEmail(user, "minh@example.com");
        when(userRepository.findActiveByVerifiedEmail("minh@example.com")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(anyString(), anyString())).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest(null, "minh@example.com", "anypass9"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        verify(passwordEncoder, org.mockito.Mockito.times(1)).matches("anypass9", "hashed:nexachat-timing-equalization");
        verify(passwordEncoder, never()).upgradeEncoding(anyString());
        verify(passwordEncoder, never()).encode("anypass9");
        verify(userRepository, never()).upgradePasswordHashIfUnchanged(any(), anyString(), anyString());
        verify(tokenService, never()).issue(any(), any());
    }

    // ------------------------------------------------- login password rehash

    private static final String LEGACY_COST12_HASH = "$2a$12$" + "a".repeat(53);
    private static final String CURRENT_COST10_HASH = "$2a$10$" + "a".repeat(53);

    @Test
    public void login_legacyCost12Hash_rehashesAtCurrentCostAndPersistsConditionalUpdate() {
        User user = userWithId("+84912345678", LEGACY_COST12_HASH, "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", LEGACY_COST12_HASH)).thenReturn(true);
        when(passwordEncoder.upgradeEncoding(LEGACY_COST12_HASH)).thenReturn(false);
        when(userRepository.upgradePasswordHashIfUnchanged(user.getId(), LEGACY_COST12_HASH, "hashed:secret123"))
                .thenReturn(1);

        AuthResponse response = authService.login(new LoginRequest("0912345678", "secret123"), "JUnit");

        assertThat(response.user().id()).isEqualTo(user.getId());
        assertThat(response.accessToken()).isEqualTo("access-jwt");
        verify(passwordEncoder).upgradeEncoding(LEGACY_COST12_HASH);
        verify(passwordEncoder).encode("secret123");
        verify(userRepository).upgradePasswordHashIfUnchanged(
                user.getId(), LEGACY_COST12_HASH, "hashed:secret123");
        verify(tokenService).issue(user, "JUnit");
        // Persistence is the conditional UPDATE; the managed entity is never saved over newer state.
        verify(userRepository, never()).save(any());
        assertThat(user.getPasswordHash()).isEqualTo(LEGACY_COST12_HASH);
    }

    @Test
    public void login_currentCost10Hash_doesNotReencodeOrRewrite() {
        User user = userWithId("+84912345678", CURRENT_COST10_HASH, "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", CURRENT_COST10_HASH)).thenReturn(true);
        when(passwordEncoder.upgradeEncoding(CURRENT_COST10_HASH)).thenReturn(false);

        AuthResponse response = authService.login(new LoginRequest("0912345678", "secret123"), "JUnit");

        assertThat(response.user().id()).isEqualTo(user.getId());
        verify(passwordEncoder, never()).encode("secret123");
        verify(userRepository, never()).upgradePasswordHashIfUnchanged(any(), anyString(), anyString());
    }

    @Test
    public void login_weakerHashFlaggedByUpgradeEncoding_rehashes() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", "stored-hash")).thenReturn(true);
        when(passwordEncoder.upgradeEncoding("stored-hash")).thenReturn(true);

        authService.login(new LoginRequest("0912345678", "secret123"), "JUnit");

        verify(passwordEncoder).encode("secret123");
        verify(userRepository).upgradePasswordHashIfUnchanged(
                user.getId(), "stored-hash", "hashed:secret123");
    }

    @Test
    public void login_wrongPasswordOnLegacyCost12Hash_neverRehashes() {
        User user = userWithId("+84912345678", LEGACY_COST12_HASH, "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("nope", LEGACY_COST12_HASH)).thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("0912345678", "nope"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        verify(passwordEncoder, never()).upgradeEncoding(anyString());
        verify(passwordEncoder, never()).encode("nope");
        verify(userRepository, never()).upgradePasswordHashIfUnchanged(any(), anyString(), anyString());
        verify(tokenService, never()).issue(any(), any());
    }

    @Test
    public void login_unknownAccountAndDummyHash_neverAttemptsRehash() {
        when(phoneService.toE164(anyString())).thenReturn("+84999999999");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84999999999")).thenReturn(Optional.empty());

        catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("0999999999", "whatever123"), null));

        verify(passwordEncoder).matches("whatever123", "hashed:nexachat-timing-equalization");
        verify(passwordEncoder, never()).upgradeEncoding(anyString());
        verify(userRepository, never()).upgradePasswordHashIfUnchanged(any(), anyString(), anyString());
    }

    @Test
    public void login_suspendedAccountWithLegacyCost12Hash_neverRehashes() {
        User user = userWithId("+84912345678", LEGACY_COST12_HASH, "Minh");
        user.suspend(java.time.Instant.parse("2026-11-17T00:00:00Z"), "moderation", UUID.randomUUID());
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", LEGACY_COST12_HASH)).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("0912345678", "secret123"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ACCOUNT_SUSPENDED);
        verify(passwordEncoder, never()).upgradeEncoding(anyString());
        verify(passwordEncoder, never()).encode("secret123");
        verify(userRepository, never()).upgradePasswordHashIfUnchanged(any(), anyString(), anyString());
    }

    @Test
    public void login_suspendedAfterPasswordCheck_persistsNoUpgradedHash() {
        User user = userWithId("+84912345678", LEGACY_COST12_HASH, "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", LEGACY_COST12_HASH)).thenReturn(true);
        org.mockito.Mockito.doAnswer(invocation -> {
            user.suspend(java.time.Instant.parse("2026-11-17T00:00:00Z"), "moderation", UUID.randomUUID());
            return null;
        }).when(entityManager).refresh(any(), any(jakarta.persistence.LockModeType.class));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("0912345678", "secret123"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.ACCOUNT_SUSPENDED);
        verify(userRepository, never()).upgradePasswordHashIfUnchanged(any(), anyString(), anyString());
        verify(tokenService, never()).issue(any(), any());
    }

    @Test
    public void login_rehashEncodeFailure_doesNotBlockValidLogin() {
        User user = userWithId("+84912345678", LEGACY_COST12_HASH, "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", LEGACY_COST12_HASH)).thenReturn(true);
        when(passwordEncoder.encode("secret123")).thenThrow(new IllegalStateException("encoder unavailable"));

        AuthResponse response = authService.login(new LoginRequest("0912345678", "secret123"), "JUnit");

        assertThat(response.accessToken()).isEqualTo("access-jwt");
        verify(userRepository, never()).upgradePasswordHashIfUnchanged(any(), anyString(), anyString());
        verify(tokenService).issue(user, "JUnit");
    }

    @Test
    public void login_rehashPersistenceFailure_doesNotBlockValidLogin() {
        User user = userWithId("+84912345678", LEGACY_COST12_HASH, "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", LEGACY_COST12_HASH)).thenReturn(true);
        when(userRepository.upgradePasswordHashIfUnchanged(user.getId(), LEGACY_COST12_HASH, "hashed:secret123"))
                .thenThrow(new org.springframework.dao.QueryTimeoutException("transient"));

        AuthResponse response = authService.login(new LoginRequest("0912345678", "secret123"), "JUnit");

        assertThat(response.user().id()).isEqualTo(user.getId());
        assertThat(response.accessToken()).isEqualTo("access-jwt");
        assertThat(response.refreshToken()).isEqualTo("refresh-opaque");
        verify(tokenService).issue(user, "JUnit");
    }

    @Test
    public void login_rehashEncodeRunsOutsideDatabaseTransactions() {
        User user = userWithId("+84912345678", LEGACY_COST12_HASH, "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("secret123", LEGACY_COST12_HASH)).thenReturn(true);
        when(passwordEncoder.encode("secret123")).thenAnswer(inv -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive()).isFalse();
            return "hashed:secret123";
        });

        authService.login(new LoginRequest("0912345678", "secret123"), "JUnit");

        verify(userRepository).upgradePasswordHashIfUnchanged(
                user.getId(), LEGACY_COST12_HASH, "hashed:secret123");
    }

    private static void ownVerifiedEmail(User user, String email) {
        org.springframework.test.util.ReflectionTestUtils.setField(user, "email", email);
        org.springframework.test.util.ReflectionTestUtils.setField(user, "emailVerifiedAt", java.time.Instant.now());
    }

    // -------------------------------------------------------------- refresh

    @Test
    public void refresh_success_returnsRotatedTokenAndNewAccess() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        AuthResponse original = new AuthResponse(UserResponse.from(user), "access-jwt", 900,
                "rt-2", 86_400, true, null);
        UUID predecessorId = UUID.randomUUID();
        when(tokenService.rotate("rt-1", null, "JUnit"))
                .thenReturn(new TokenService.RotationResult(user.getId(), predecessorId, original));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));

        AuthResponse response = authService.refresh(new RefreshRequest("rt-1"), "JUnit");

        assertThat(response.refreshToken()).isEqualTo("rt-2");
        assertThat(response.accessToken()).isEqualTo("access-jwt");
        assertThat(response.user().id()).isEqualTo(user.getId());
    }

    @Test
    public void refresh_reusedToken_revokesWholeFamilyAndThrows401() {
        UUID userId = UUID.randomUUID();
        when(tokenService.rotate("stolen", null, null)).thenThrow(RefreshTokenException.reused(userId));

        ApiException ex = catchThrowableOfType(ApiException.class, 
                () -> authService.refresh(new RefreshRequest("stolen"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.TOKEN_REUSED);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        // Both refresh and access tokens must be revoked in the separate
        // transaction that commits before the 401 is returned.
        verify(accessTokenRevocationService).revokeRefreshFamilyAndAccessTokens(
                userId, RefreshReplayConfiguration.Operation.REUSE_REVOKE);
        verify(tokenService, never()).revokeAllForUser(userId);
    }

    @Test
    public void refresh_unknownToken_throwsInvalidWithoutFamilyRevoke() {
        when(tokenService.rotate("ghost", null, null)).thenThrow(RefreshTokenException.invalid(null));

        ApiException ex = catchThrowableOfType(ApiException.class, 
                () -> authService.refresh(new RefreshRequest("ghost"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.TOKEN_INVALID);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        verify(tokenService, never()).revokeAllForUser(any());
    }

    // ------------------------------------------------------- change password

    @Test
    public void changePassword_wrongOld_throwsWrongPasswordAndKeepsSessions() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("bad-old", "stored-hash")).thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class, 
                () -> authService.changePassword(user.getId(), new ChangePasswordRequest("bad-old", "newpass123", null)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.WRONG_PASSWORD);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
        assertThat(user.getPasswordHash()).isEqualTo("stored-hash");
        verify(tokenService, never()).revokeAllForUser(any());
        verify(revocationFence, never()).holdWriteUntilTransactionCompletion(any());
    }

    @Test
    public void changePassword_success_rehashesAndRevokesAllSessions() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("old-pass", "stored-hash")).thenReturn(true);

        authService.changePassword(user.getId(), new ChangePasswordRequest("old-pass", "newpass123", null));

        assertThat(user.getPasswordHash()).isEqualTo("hashed:newpass123");
        verify(userRepository).save(user);
        verify(tokenService).revokeAllForUser(user.getId());
        verify(accessTokenRevocationService).revoke(user.getId());
    }

    @Test
    public void changePassword_withKeepToken_revokesOnlyOtherSessions() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("old-pass", "stored-hash")).thenReturn(true);

        authService.changePassword(user.getId(), new ChangePasswordRequest("old-pass", "newpass123", "rt-current"));

        verify(tokenService).revokeAllForUserExcept(user.getId(), "rt-current");
        verify(tokenService, never()).revokeAllForUser(any());
        verify(accessTokenRevocationService).revoke(user.getId());
    }

    @Test
    public void changePassword_keepsCallerE2eeDeviceAndRevokesOtherDevices() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("old-pass", "stored-hash")).thenReturn(true);
        E2eeDeviceService devices = mock(E2eeDeviceService.class);
        when(e2eeDeviceService.getIfAvailable()).thenReturn(devices);
        UUID keepDevice = UUID.randomUUID();

        authService.changePassword(user.getId(), new ChangePasswordRequest(
                "old-pass", "newpass123", "rt-current", keepDevice.toString()));

        verify(devices).revokeAllForUserExcept(user.getId(), keepDevice);
        verify(devices, never()).revokeAllForUser(any());
    }

    @Test
    public void changePassword_withoutE2eeDeviceIdRevokesAllE2eeDevices() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches("old-pass", "stored-hash")).thenReturn(true);
        E2eeDeviceService devices = mock(E2eeDeviceService.class);
        when(e2eeDeviceService.getIfAvailable()).thenReturn(devices);

        authService.changePassword(user.getId(),
                new ChangePasswordRequest("old-pass", "newpass123", "rt-current"));

        verify(devices).revokeAllForUser(user.getId());
        verify(devices, never()).revokeAllForUserExcept(any(), any());
    }

    @Test
    public void resetPassword_revokesAllE2eeDevices() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        E2eeDeviceService devices = mock(E2eeDeviceService.class);
        when(e2eeDeviceService.getIfAvailable()).thenReturn(devices);

        authService.resetPasswordWithEncodedHash(user.getId(), "hashed:newpass123");

        verify(devices).revokeAllForUser(user.getId());
    }

    @Test
    public void changePassword_withoutStoredHash_returnsNoPasswordSet() {
        User user = userWithId("+84912345678", null, "Google Only");
        org.springframework.test.util.ReflectionTestUtils.setField(user, "passwordHash", null);
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.changePassword(user.getId(), new ChangePasswordRequest("old", "newpass123", null)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NO_PASSWORD_SET);
        verify(passwordEncoder, never()).matches(anyString(), anyString());
    }

    @Test
    public void login_withoutPasswordHash_returnsInvalidCredentials() {
        User user = userWithId("+84912345678", null, "Google Only");
        org.springframework.test.util.ReflectionTestUtils.setField(user, "passwordHash", null);
        when(phoneService.toE164("+84912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.login(new LoginRequest("+84912345678", "anypass9"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INVALID_CREDENTIALS);
        verify(passwordEncoder, org.mockito.Mockito.times(1)).matches("anypass9", "hashed:nexachat-timing-equalization");
        verify(userRepository, never()).findByIdForUpdate(any());
    }

    @Test
    public void changePassword_unknownUser_throwsUserNotFound404() {
        UUID ghost = UUID.randomUUID();
        when(userRepository.findById(ghost)).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> authService.changePassword(ghost, new ChangePasswordRequest("old", "newpass123", null)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.USER_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        verify(passwordEncoder, never()).matches(anyString(), anyString());
        verify(tokenService, never()).revokeAllForUser(any());
    }

    @Test
    public void loginAndChangePassword_runBcryptOutsideDatabaseTransactions() {
        User user = userWithId("+84912345678", "stored-hash", "Minh");
        when(phoneService.toE164("0912345678")).thenReturn("+84912345678");
        when(userRepository.findByPhoneAndDeletedAtIsNull("+84912345678")).thenReturn(Optional.of(user));
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        when(userRepository.findByIdForUpdate(user.getId())).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(anyString(), eq("stored-hash"))).thenAnswer(inv -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return "secret123".equals(inv.getArgument(0));
        });
        when(passwordEncoder.encode("newpass123")).thenAnswer(inv -> {
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return "hashed:newpass123";
        });

        authService.login(new LoginRequest("0912345678", "secret123"), "JUnit");
        authService.changePassword(user.getId(), new ChangePasswordRequest("secret123", "newpass123", null));
    }

    // --------------------------------------------------------------- logout

    @Test
    public void logout_delegatesToOwnershipCheckedRevoke() {
        UUID userId = UUID.randomUUID();

        // The ownership filter lives in TokenService.revokeIfOwned — a
        // foreign refresh token must NOT be revoked on someone else's
        // logout (its negative case is proven in TokenServiceTest).
        authService.logout(userId, "rt-claimed-by-caller");

        var ordered = inOrder(revocationFence, tokenService, accessTokenRevocationService);
        ordered.verify(revocationFence).holdWriteUntilTransactionCompletion(userId);
        ordered.verify(tokenService).revokeIfOwned("rt-claimed-by-caller", userId);
        ordered.verify(accessTokenRevocationService).revoke(userId);
    }

    @Test
    public void logoutAll_revokesWholeFamily() {
        UUID userId = UUID.randomUUID();

        authService.logoutAll(userId);

        var ordered = inOrder(revocationFence, tokenService, accessTokenRevocationService);
        ordered.verify(revocationFence).holdWriteUntilTransactionCompletion(userId);
        ordered.verify(tokenService).revokeAllForUser(userId);
        ordered.verify(accessTokenRevocationService).revoke(userId);
    }
}
