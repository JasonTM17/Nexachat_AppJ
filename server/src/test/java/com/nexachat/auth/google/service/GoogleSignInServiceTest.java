package com.nexachat.auth.google.service;

import com.nexachat.auth.support.AuthResponseFactory;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.auth.service.TokenService;
import com.nexachat.auth.google.dto.GoogleSignInRequest;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.message.config.MessageRecallProperties;
import com.nexachat.auth.service.JwtService;
import com.nexachat.user.entity.User;
import com.nexachat.user.event.UserAccountCreatedEvent;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.auth.google.GoogleTestKeys;
import com.nexachat.auth.google.config.GoogleSignInProperties;
import com.nexachat.auth.google.entity.UserIdentity;
import com.nexachat.auth.google.event.GoogleAccountCreatedEvent;
import com.nexachat.auth.google.model.GoogleIdTokenClaims;
import com.nexachat.auth.google.model.GoogleSignInResult;
import com.nexachat.auth.google.repository.UserIdentityRepository;
@ExtendWith(MockitoExtension.class)
public class GoogleSignInServiceTest {

    private static final String SUBJECT = "google-sub-new";
    private static final String EMAIL = "new.user@example.com";

    @Mock private GoogleIdTokenVerifier verifier;
    @Mock private GoogleNonceService nonceService;
    @Mock private UserIdentityRepository identityRepository;
    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private TokenService tokenService;
    @Mock private JwtService jwtService;
    @Mock private RateLimitService rateLimitService;
    @Mock private PlatformTransactionManager transactionManager;
    @Mock private ObjectProvider<PlatformTransactionManager> transactionManagerProvider;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private com.nexachat.admin.support.AdminRoleBootstrap adminRoleBootstrap;

    private GoogleSignInService service;

    @BeforeEach
    public void setUp() {
        GoogleSignInProperties properties = new GoogleSignInProperties(
                true, GoogleTestKeys.AUDIENCE, "http://test/certs", 300,
                java.util.List.of(GoogleTestKeys.ANDROID_CLIENT_ID), true, null);
        AuthResponseFactory responseFactory = new AuthResponseFactory(
                jwtService, new MessageRecallProperties());
        lenient().when(jwtService.generateAccessToken(any())).thenReturn("access");
        lenient().when(jwtService.accessTokenExpiresIn()).thenReturn(900L);
        lenient().when(tokenService.issue(any(), any())).thenReturn("refresh");
        lenient().when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        lenient().when(transactionManagerProvider.getObject()).thenReturn(transactionManager);
        lenient().when(nonceService.consume(any(), any(), any(), any())).thenReturn(true);
        service = new GoogleSignInService(properties, verifier, nonceService, identityRepository,
                userRepository, passwordEncoder, tokenService, responseFactory, rateLimitService,
                transactionManagerProvider, eventPublisher, adminRoleBootstrap);
    }

    @Test
    public void signUpDisabled_returnsNotLinked() {
        GoogleSignInProperties off = new GoogleSignInProperties(
                true, GoogleTestKeys.AUDIENCE, "http://test/certs", 300,
                java.util.List.of(GoogleTestKeys.ANDROID_CLIENT_ID), false, null);
        service = new GoogleSignInService(off, verifier, nonceService, identityRepository,
                userRepository, passwordEncoder, tokenService,
                new AuthResponseFactory(jwtService, new MessageRecallProperties()),
                rateLimitService, transactionManagerProvider, eventPublisher, adminRoleBootstrap);
        when(verifier.verify("token", "nonce")).thenReturn(
                new GoogleIdTokenClaims(SUBJECT, EMAIL, true, "New User"));
        when(identityRepository.findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, SUBJECT))
                .thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.signIn(new GoogleSignInRequest("token", "nonce"), "device"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.GOOGLE_ACCOUNT_NOT_LINKED);
    }

    @Test
    public void createAccount_returns201Payload() {
        when(verifier.verify("token", "nonce")).thenReturn(
                new GoogleIdTokenClaims(SUBJECT, EMAIL, true, "New User"));
        when(identityRepository.findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, SUBJECT))
                .thenReturn(Optional.empty());
        when(userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull(EMAIL))
                .thenReturn(false);
        when(userRepository.saveAndFlush(any())).thenAnswer(inv -> {
            User user = inv.getArgument(0);
            org.springframework.test.util.ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
            return user;
        });

        GoogleSignInResult result = service.signIn(new GoogleSignInRequest("token", "nonce"), "device");

        assertThat(result.created()).isTrue();
        assertThat(result.response().newAccount()).isTrue();
        assertThat(result.response().user().phone()).isNull();
        verify(eventPublisher).publishEvent(any(UserAccountCreatedEvent.class));
        verify(eventPublisher).publishEvent(any(GoogleAccountCreatedEvent.class));
    }

    @Test
    public void createAccount_promotesConfiguredAdminBeforeIssuingSession() {
        when(verifier.verify("token", "nonce")).thenReturn(
                new GoogleIdTokenClaims(SUBJECT, EMAIL, true, "Owner"));
        when(identityRepository.findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, SUBJECT))
                .thenReturn(Optional.empty());
        when(userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull(EMAIL))
                .thenReturn(false);
        User[] created = new User[1];
        when(userRepository.saveAndFlush(any())).thenAnswer(inv -> {
            User user = inv.getArgument(0);
            org.springframework.test.util.ReflectionTestUtils.setField(user, "id", UUID.randomUUID());
            created[0] = user;
            return user;
        });
        org.mockito.Mockito.doAnswer(inv -> {
            User user = inv.getArgument(0);
            user.changeRole(User.Role.ADMIN);
            return null;
        }).when(adminRoleBootstrap).promoteIfConfigured(any());

        service.signIn(new GoogleSignInRequest("token", "nonce"), "device");

        assertThat(created[0].getRole()).isEqualTo(User.Role.ADMIN);
        var order = inOrder(adminRoleBootstrap, tokenService, jwtService);
        order.verify(adminRoleBootstrap).promoteIfConfigured(created[0]);
        order.verify(tokenService).issue(created[0], "device");
        order.verify(jwtService).generateAccessToken(created[0]);
    }

    @Test
    public void unverifiedEmail_returnsSignInFailed() {
        when(verifier.verify("token", "nonce")).thenReturn(
                new GoogleIdTokenClaims(SUBJECT, EMAIL, false, null));
        when(identityRepository.findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, SUBJECT))
                .thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.signIn(new GoogleSignInRequest("token", "nonce"), "device"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.GOOGLE_SIGN_IN_FAILED);
    }

    @Test
    public void emailConflict_returnsEmailInUse() {
        when(verifier.verify("token", "nonce")).thenReturn(
                new GoogleIdTokenClaims(SUBJECT, EMAIL, true, "New User"));
        when(identityRepository.findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, SUBJECT))
                .thenReturn(Optional.empty());
        when(userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull(EMAIL))
                .thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.signIn(new GoogleSignInRequest("token", "nonce"), "device"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.GOOGLE_EMAIL_IN_USE);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void doesNotStartASessionIfTheLockedAccountLostItsGoogleLink(boolean linkedToAnotherAccount) {
        UUID userId = UUID.randomUUID();
        User user = User.createGoogleOnly("First account", EMAIL, Instant.now());
        org.springframework.test.util.ReflectionTestUtils.setField(user, "id", userId);
        UserIdentity initiallyLinked = UserIdentity.link(user, UserIdentity.PROVIDER_GOOGLE, SUBJECT, EMAIL);

        Optional<UserIdentity> afterLock = Optional.empty();
        if (linkedToAnotherAccount) {
            User otherUser = User.createGoogleOnly("Second account", EMAIL, Instant.now());
            org.springframework.test.util.ReflectionTestUtils.setField(otherUser, "id", UUID.randomUUID());
            afterLock = Optional.of(UserIdentity.link(otherUser, UserIdentity.PROVIDER_GOOGLE, SUBJECT, EMAIL));
        }

        when(verifier.verify("token", "nonce")).thenReturn(
                new GoogleIdTokenClaims(SUBJECT, EMAIL, true, "New User"));
        when(identityRepository.findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, SUBJECT))
                .thenReturn(Optional.of(initiallyLinked)).thenReturn(afterLock);
        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.signIn(new GoogleSignInRequest("token", "nonce"), "device"));

        assertThat(ex).isNotNull();
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.GOOGLE_ACCOUNT_NOT_LINKED);
        var order = inOrder(identityRepository, userRepository);
        order.verify(identityRepository).findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, SUBJECT);
        order.verify(userRepository).findByIdForUpdate(userId);
        order.verify(identityRepository).findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, SUBJECT);
        verify(tokenService, never()).issue(any(), any());
    }

    @Test
    public void concurrentWinner_returnsExistingSession() {
        UUID userId = UUID.randomUUID();
        User user = User.createGoogleOnly("Peer", EMAIL, Instant.now());
        org.springframework.test.util.ReflectionTestUtils.setField(user, "id", userId);
        UserIdentity identity = UserIdentity.link(user, UserIdentity.PROVIDER_GOOGLE, SUBJECT, EMAIL);

        when(verifier.verify("token", "nonce")).thenReturn(
                new GoogleIdTokenClaims(SUBJECT, EMAIL, true, "New User"));
        when(identityRepository.findByProviderAndSubject(UserIdentity.PROVIDER_GOOGLE, SUBJECT))
                .thenReturn(Optional.empty(), Optional.of(identity));
        when(userRepository.existsByEmailAndEmailVerifiedAtIsNotNullAndDeletedAtIsNull(EMAIL))
                .thenReturn(false);
        when(userRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("dup"));
        when(userRepository.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
        lenient().when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());

        GoogleSignInResult result = service.signIn(new GoogleSignInRequest("token", "nonce"), "device");

        assertThat(result.created()).isFalse();
        assertThat(result.response().newAccount()).isNull();
        verify(eventPublisher, never()).publishEvent(any(GoogleAccountCreatedEvent.class));
    }
}
