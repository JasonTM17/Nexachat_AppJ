package com.nexachat.data;

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.inOrder;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.api.AuthApi;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.client.TokenRefreshOutcome;
import com.nexachat.core.network.dto.AuthResponse;
import com.nexachat.core.network.dto.LogoutRequest;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.RecallWindowConfig;
import com.nexachat.core.storage.Tokens;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.dao.OutboxDao;
import com.squareup.moshi.Moshi;
import com.nexachat.notification.service.DeviceTokenRegistrationManager;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import java.util.concurrent.TimeUnit;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.data.repository.AuthRepository;
import com.nexachat.data.support.AccountDataCleaner;
import com.nexachat.data.support.SessionOperationTracker;
public final class AuthRepositoryDeviceTokenTest {

    @Test
    public void loginStoresSessionBeforeSchedulingDeviceTokenSync() throws Exception {
        AuthApi authApi = mock(AuthApi.class);
        TokenStore tokenStore = mock(TokenStore.class);
        SessionEvents sessionEvents = mock(SessionEvents.class);
        TokenRefresher tokenRefresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);

        AuthResponse response = new AuthResponse(
                new UserDto("user-1", "+84901234567", "Son"),
                "access-token-fixture", 3600L, "refresh-token-fixture");
        Call<AuthResponse> call = mock(Call.class);
        when(authApi.login(any())).thenReturn(call);
        when(call.execute()).thenReturn(Response.success(response));
        when(tokenStore.establishNewSession(
                        anyString(), anyLong(), anyString(), any(RecallWindowConfig.class)))
                .thenReturn(Single.just(1L));
        when(tokenManager.onSessionAvailable()).thenReturn(Completable.complete());

        AuthRepository repository = new AuthRepository(
                authApi, tokenStore, sessionEvents, tokenRefresher, tokenManager);

        Result<AuthResponse> result = repository.login("+84901234567", "password123")
                .blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        verify(tokenStore).establishNewSession(
                anyString(), anyLong(), anyString(), any(RecallWindowConfig.class));
        verify(tokenRefresher).onSessionEstablished(1L);
        verify(tokenManager).onSessionAvailable();
    }

    @Test
    public void logoutRevokesRefreshTokenThenClearsLocalSession() throws Exception {
        AuthApi authApi = mock(AuthApi.class);
        TokenStore tokenStore = mock(TokenStore.class);
        SessionEvents sessionEvents = mock(SessionEvents.class);
        TokenRefresher tokenRefresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);

        Call<Void> call = mock(Call.class);
        when(tokenStore.readTokens()).thenReturn(Maybe.just(
                new Tokens("access-fixture", 1L, "refresh-fixture")));
        when(authApi.logout(any())).thenReturn(call);
        when(call.execute()).thenReturn(Response.success(null));
        when(tokenManager.onLogout()).thenReturn(Completable.complete());
        when(tokenStore.clear()).thenReturn(Completable.complete());

        AuthRepository repository = new AuthRepository(
                authApi, tokenStore, sessionEvents, tokenRefresher, tokenManager);
        Result<com.nexachat.core.common.Unit> result = repository.logout().blockingGet();

        Assert.assertTrue(result instanceof Result.Success<?>);
        ArgumentCaptor<LogoutRequest> request = ArgumentCaptor.forClass(LogoutRequest.class);
        verify(authApi).logout(request.capture());
        Assert.assertEquals("refresh-fixture", request.getValue().getRefreshToken());
        // RxDataStore starts the update when clear() is invoked, before subscription.
        InOrder order = inOrder(call, tokenStore, sessionEvents);
        order.verify(call).execute();
        order.verify(tokenStore).clear();
        order.verify(sessionEvents).emitLoggedOut();
    }

    @Test
    public void logoutWaitsForFullRoomCleanupBeforePublishingLoggedOut() throws Exception {
        AuthApi authApi = mock(AuthApi.class);
        TokenStore tokenStore = mock(TokenStore.class);
        SessionEvents sessionEvents = mock(SessionEvents.class);
        TokenRefresher tokenRefresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
        com.nexachat.core.database.AppDatabase database =
                mock(com.nexachat.core.database.AppDatabase.class);
        AccountDataCleaner cleaner = new AccountDataCleaner(
                database, new SessionOperationTracker(), Completable::complete);

        Call<Void> call = mock(Call.class);
        when(tokenStore.readTokens()).thenReturn(Maybe.just(
                new Tokens("access-fixture", 1L, "refresh-fixture")));
        when(authApi.logout(any())).thenReturn(call);
        when(call.execute()).thenReturn(Response.success(null));
        when(tokenManager.onLogout()).thenReturn(Completable.complete());
        when(tokenStore.clear()).thenReturn(Completable.complete());

        AuthRepository repository = new AuthRepository(
                authApi, tokenStore, sessionEvents, tokenRefresher, tokenManager, cleaner);
        repository.logout().ignoreElement().blockingAwait();

        InOrder order = inOrder(database, sessionEvents);
        order.verify(database).clearAccountDataPreservingOutbox();
        order.verify(sessionEvents).emitLoggedOut();
    }

    @Test
    public void startupRestoreBindsLegacyQueueBeforeRefreshCanRejectStoredSession() {
        AuthApi authApi = mock(AuthApi.class);
        TokenStore tokenStore = mock(TokenStore.class);
        SessionEvents sessionEvents = mock(SessionEvents.class);
        TokenRefresher tokenRefresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
        AppDatabase database = mock(AppDatabase.class);
        OutboxDao outboxDao = mock(OutboxDao.class);
        when(database.outboxDao()).thenReturn(outboxDao);
        when(outboxDao.assignLegacyOwner("user-a")).thenReturn(Completable.complete());
        when(tokenStore.readTokens()).thenReturn(Maybe.just(
                new Tokens(jwtFor("user-a"), 1L, "refresh-a")));
        when(tokenRefresher.refresh()).thenReturn(
                io.reactivex.rxjava3.core.Single.just(TokenRefreshOutcome.Rejected.INSTANCE));
        AccountDataCleaner cleaner = new AccountDataCleaner(
                database, new SessionOperationTracker(), Completable::complete);
        AuthRepository repository = new AuthRepository(authApi, tokenStore, sessionEvents,
                tokenRefresher, tokenManager, cleaner, new Moshi.Builder().build());

        Result<Boolean> result = repository.refresh().blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        InOrder order = inOrder(outboxDao, tokenRefresher);
        order.verify(outboxDao).assignLegacyOwner("user-a");
        order.verify(tokenRefresher).refresh();
        verify(tokenManager, never()).onSessionAvailable();
    }

    @Test
    public void startupWithoutStoredSessionSealsLegacyRowsBeforeRefresh() {
        AuthApi authApi = mock(AuthApi.class);
        TokenStore tokenStore = mock(TokenStore.class);
        SessionEvents sessionEvents = mock(SessionEvents.class);
        TokenRefresher tokenRefresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
        AppDatabase database = mock(AppDatabase.class);
        OutboxDao outboxDao = mock(OutboxDao.class);
        when(database.outboxDao()).thenReturn(outboxDao);
        when(outboxDao.sealUnassignedLegacyOwners()).thenReturn(Completable.complete());
        when(tokenStore.readTokens()).thenReturn(Maybe.empty());
        when(tokenRefresher.refresh()).thenReturn(io.reactivex.rxjava3.core.Single.just(
                TokenRefreshOutcome.NoRefreshToken.INSTANCE));
        AccountDataCleaner cleaner = new AccountDataCleaner(
                database, new SessionOperationTracker(), Completable::complete);
        AuthRepository repository = new AuthRepository(authApi, tokenStore, sessionEvents,
                tokenRefresher, tokenManager, cleaner, new Moshi.Builder().build());

        repository.refresh().ignoreElement().blockingAwait();

        InOrder order = inOrder(outboxDao, tokenRefresher);
        order.verify(outboxDao).sealUnassignedLegacyOwners();
        order.verify(tokenRefresher).refresh();
        verify(outboxDao, never()).assignLegacyOwner(anyString());
    }

    @Test
    public void explicitNewLoginDoesNotClaimOwnerlessUpgradeRows() throws Exception {
        AuthApi authApi = mock(AuthApi.class);
        TokenStore tokenStore = mock(TokenStore.class);
        SessionEvents sessionEvents = mock(SessionEvents.class);
        TokenRefresher tokenRefresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
        AppDatabase database = mock(AppDatabase.class);
        OutboxDao outboxDao = mock(OutboxDao.class);
        when(database.outboxDao()).thenReturn(outboxDao);
        when(outboxDao.sealUnassignedLegacyOwners()).thenReturn(Completable.complete());
        when(tokenStore.readTokens()).thenReturn(Maybe.empty());
        AuthResponse response = new AuthResponse(
                new UserDto("user-b", "+84901234567", "Bea"),
                "access-b", 3600L, "refresh-b");
        Call<AuthResponse> call = mock(Call.class);
        when(authApi.login(any())).thenReturn(call);
        when(call.execute()).thenReturn(Response.success(response));
        when(tokenStore.establishNewSession(
                        anyString(), anyLong(), anyString(), any(RecallWindowConfig.class)))
                .thenReturn(Single.just(2L));
        when(tokenManager.onSessionAvailable()).thenReturn(Completable.complete());
        AccountDataCleaner cleaner = new AccountDataCleaner(
                database, new SessionOperationTracker(), Completable::complete);
        AuthRepository repository = new AuthRepository(authApi, tokenStore, sessionEvents,
                tokenRefresher, tokenManager, cleaner, new Moshi.Builder().build());

        Result<AuthResponse> result = repository.login("+84901234567", "password123").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        verify(database).clearAccountDataPreservingOutbox();
        verify(outboxDao, org.mockito.Mockito.times(2)).sealUnassignedLegacyOwners();
        verify(tokenStore).establishNewSession(anyString(), anyLong(), anyString(),
                any(RecallWindowConfig.class));
        verify(tokenRefresher).onSessionEstablished(2L);
        verify(outboxDao, never()).assignLegacyOwner(anyString());
    }

    @Test
    public void explicitNewLoginBindsLegacyRowsToStoredOwnerBeforeReplacingSession() throws Exception {
        AuthApi authApi = mock(AuthApi.class);
        TokenStore tokenStore = mock(TokenStore.class);
        SessionEvents sessionEvents = mock(SessionEvents.class);
        TokenRefresher tokenRefresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
        AppDatabase database = mock(AppDatabase.class);
        OutboxDao outboxDao = mock(OutboxDao.class);
        when(database.outboxDao()).thenReturn(outboxDao);
        when(outboxDao.assignLegacyOwner("user-a")).thenReturn(Completable.complete());
        when(outboxDao.sealUnassignedLegacyOwners()).thenReturn(Completable.complete());
        when(tokenStore.readTokens()).thenReturn(Maybe.just(
                new Tokens(jwtFor("user-a"), 1L, "refresh-a")));
        AuthResponse response = new AuthResponse(
                new UserDto("user-b", "+84907654321", "Bo"),
                "access-b", 3600L, "refresh-b");
        Call<AuthResponse> call = mock(Call.class);
        when(authApi.login(any())).thenReturn(call);
        when(call.execute()).thenReturn(Response.success(response));
        when(tokenStore.establishNewSession(
                        anyString(), anyLong(), anyString(), any(RecallWindowConfig.class)))
                .thenReturn(Single.just(3L));
        when(tokenManager.onSessionAvailable()).thenReturn(Completable.complete());
        AccountDataCleaner cleaner = new AccountDataCleaner(
                database, new SessionOperationTracker(), Completable::complete);
        AuthRepository repository = new AuthRepository(authApi, tokenStore, sessionEvents,
                tokenRefresher, tokenManager, cleaner, new Moshi.Builder().build());

        Result<AuthResponse> result = repository.login("+84907654321", "placeholder-password")
                .blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        InOrder order = inOrder(outboxDao);
        order.verify(outboxDao).assignLegacyOwner("user-a");
        order.verify(outboxDao).sealUnassignedLegacyOwners();
        verify(tokenStore).establishNewSession(anyString(), anyLong(), anyString(),
                any(RecallWindowConfig.class));
        verify(tokenRefresher).onSessionEstablished(3L);
        verify(outboxDao, never()).assignLegacyOwner("user-b");
    }

    @Test
    public void transientLegacyOwnerAssignmentFailureDoesNotSealRowsAndCanRetry() {
        AuthApi authApi = mock(AuthApi.class);
        TokenStore tokenStore = mock(TokenStore.class);
        SessionEvents sessionEvents = mock(SessionEvents.class);
        TokenRefresher tokenRefresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
        AppDatabase database = mock(AppDatabase.class);
        OutboxDao outboxDao = mock(OutboxDao.class);
        when(database.outboxDao()).thenReturn(outboxDao);
        when(outboxDao.sealUnassignedLegacyOwners()).thenReturn(Completable.complete());
        when(outboxDao.assignLegacyOwner("user-a")).thenReturn(
                Completable.error(new IllegalStateException("temporary storage failure")),
                Completable.complete());
        when(tokenStore.readTokens()).thenReturn(Maybe.just(
                new Tokens(jwtFor("user-a"), 1L, "refresh-a")));
        when(tokenRefresher.refresh()).thenReturn(io.reactivex.rxjava3.core.Single.just(
                new TokenRefreshOutcome.FreshToken("fresh-access")));
        when(tokenManager.onSessionAvailable()).thenReturn(Completable.complete());
        AccountDataCleaner cleaner = new AccountDataCleaner(
                database, new SessionOperationTracker(), Completable::complete);
        AuthRepository repository = new AuthRepository(authApi, tokenStore, sessionEvents,
                tokenRefresher, tokenManager, cleaner, new Moshi.Builder().build());

        repository.refresh().test().awaitDone(5, TimeUnit.SECONDS)
                .assertError(IllegalStateException.class);
        verify(outboxDao, never()).sealUnassignedLegacyOwners();
        verify(tokenRefresher, never()).refresh();

        Result<Boolean> retry = repository.refresh().blockingGet();

        assertTrue(retry instanceof Result.Success<?>);
        verify(outboxDao, org.mockito.Mockito.times(2)).assignLegacyOwner("user-a");
        verify(outboxDao, never()).sealUnassignedLegacyOwners();
        verify(tokenRefresher).refresh();
    }

    /** A2/A3: refresh returns before a slow or stuck E2EE device registration finishes. */
    @Test
    public void freshRefreshCompletesWithoutWaitingForE2eeDeviceRegistration() {
        io.reactivex.rxjava3.plugins.RxJavaPlugins.setIoSchedulerHandler(
                ignored -> io.reactivex.rxjava3.schedulers.Schedulers.trampoline());
        try {
            AuthApi authApi = mock(AuthApi.class);
            TokenStore tokenStore = mock(TokenStore.class);
            SessionEvents sessionEvents = mock(SessionEvents.class);
            TokenRefresher tokenRefresher = mock(TokenRefresher.class);
            DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
            com.nexachat.core.crypto.E2eeSession e2ee =
                    mock(com.nexachat.core.crypto.E2eeSession.class);
            when(tokenStore.readTokens()).thenReturn(Maybe.empty());
            when(tokenRefresher.refresh()).thenReturn(
                    Single.just(new TokenRefreshOutcome.FreshToken("fresh-access")));
            when(tokenManager.onSessionAvailable()).thenReturn(Completable.complete());
            io.reactivex.rxjava3.subjects.CompletableSubject e2eeRegistration =
                    io.reactivex.rxjava3.subjects.CompletableSubject.create();
            when(e2ee.onSessionAvailable()).thenReturn(e2eeRegistration);
            AuthRepository repository = repositoryWithE2ee(
                    authApi, tokenStore, sessionEvents, tokenRefresher, tokenManager,
                    new Moshi.Builder().build(), e2ee);

            Result<Boolean> result = repository.refresh().blockingGet();

            assertTrue(result instanceof Result.Success<?>);
            Assert.assertEquals(Boolean.TRUE, ((Result.Success<?>) result).getValue());
            verify(tokenManager, org.mockito.Mockito.times(1)).onSessionAvailable();
            verify(e2ee, org.mockito.Mockito.times(1)).onSessionAvailable();
            assertTrue("registration must be kicked off in the background",
                    e2eeRegistration.hasObservers());
            e2eeRegistration.onComplete();
            Assert.assertFalse("side effect finished and was disposed", e2eeRegistration.hasObservers());
        } finally {
            io.reactivex.rxjava3.plugins.RxJavaPlugins.reset();
        }
    }

    @Test
    public void transientRefreshFailureStillKicksRegistrationsWithoutBlocking() {
        io.reactivex.rxjava3.plugins.RxJavaPlugins.setIoSchedulerHandler(
                ignored -> io.reactivex.rxjava3.schedulers.Schedulers.trampoline());
        try {
            AuthApi authApi = mock(AuthApi.class);
            TokenStore tokenStore = mock(TokenStore.class);
            SessionEvents sessionEvents = mock(SessionEvents.class);
            TokenRefresher tokenRefresher = mock(TokenRefresher.class);
            DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
            com.nexachat.core.crypto.E2eeSession e2ee =
                    mock(com.nexachat.core.crypto.E2eeSession.class);
            when(tokenStore.readTokens()).thenReturn(Maybe.empty());
            when(tokenRefresher.refresh()).thenReturn(
                    Single.just(TokenRefreshOutcome.TransientFailure.INSTANCE));
            when(tokenManager.onSessionAvailable()).thenReturn(Completable.complete());
            io.reactivex.rxjava3.subjects.CompletableSubject e2eeRegistration =
                    io.reactivex.rxjava3.subjects.CompletableSubject.create();
            when(e2ee.onSessionAvailable()).thenReturn(e2eeRegistration);
            AuthRepository repository = repositoryWithE2ee(
                    authApi, tokenStore, sessionEvents, tokenRefresher, tokenManager,
                    new Moshi.Builder().build(), e2ee);

            Result<Boolean> result = repository.refresh().blockingGet();

            assertTrue(result instanceof Result.Failure<?>);
            verify(tokenManager).onSessionAvailable();
            verify(e2ee).onSessionAvailable();
            assertTrue("transient refresh keeps the stored session and registers in the background",
                    e2eeRegistration.hasObservers());
        } finally {
            io.reactivex.rxjava3.plugins.RxJavaPlugins.reset();
        }
    }

    @Test
    public void rejectedRefreshSchedulesNoDeviceTokenOrE2eeRegistration() {
        io.reactivex.rxjava3.plugins.RxJavaPlugins.setIoSchedulerHandler(
                ignored -> io.reactivex.rxjava3.schedulers.Schedulers.trampoline());
        try {
            AuthApi authApi = mock(AuthApi.class);
            TokenStore tokenStore = mock(TokenStore.class);
            SessionEvents sessionEvents = mock(SessionEvents.class);
            TokenRefresher tokenRefresher = mock(TokenRefresher.class);
            DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
            com.nexachat.core.crypto.E2eeSession e2ee =
                    mock(com.nexachat.core.crypto.E2eeSession.class);
            when(tokenStore.readTokens()).thenReturn(Maybe.empty());
            when(tokenRefresher.refresh()).thenReturn(
                    Single.just(TokenRefreshOutcome.Rejected.INSTANCE));
            AuthRepository repository = repositoryWithE2ee(
                    authApi, tokenStore, sessionEvents, tokenRefresher, tokenManager,
                    new Moshi.Builder().build(), e2ee);

            Result<Boolean> result = repository.refresh().blockingGet();

            assertTrue(result instanceof Result.Failure<?>);
            verify(tokenManager, never()).onSessionAvailable();
            verify(e2ee, never()).onSessionAvailable();
        } finally {
            io.reactivex.rxjava3.plugins.RxJavaPlugins.reset();
        }
    }

    @Test
    public void registrationFailuresAndThrowsDoNotFailSessionRestore() {
        io.reactivex.rxjava3.plugins.RxJavaPlugins.setIoSchedulerHandler(
                ignored -> io.reactivex.rxjava3.schedulers.Schedulers.trampoline());
        java.util.concurrent.atomic.AtomicInteger uncaught = new java.util.concurrent.atomic.AtomicInteger();
        io.reactivex.rxjava3.plugins.RxJavaPlugins.setErrorHandler(error -> uncaught.incrementAndGet());
        try {
            AuthApi authApi = mock(AuthApi.class);
            TokenStore tokenStore = mock(TokenStore.class);
            SessionEvents sessionEvents = mock(SessionEvents.class);
            TokenRefresher tokenRefresher = mock(TokenRefresher.class);
            DeviceTokenRegistrationManager tokenManager = mock(DeviceTokenRegistrationManager.class);
            com.nexachat.core.crypto.E2eeSession e2ee =
                    mock(com.nexachat.core.crypto.E2eeSession.class);
            when(tokenStore.readTokens()).thenReturn(Maybe.empty());
            when(tokenRefresher.refresh()).thenReturn(
                    Single.just(new TokenRefreshOutcome.FreshToken("fresh-access")));
            when(tokenManager.onSessionAvailable())
                    .thenReturn(Completable.error(new IllegalStateException("workmanager down")));
            when(e2ee.onSessionAvailable())
                    .thenReturn(Completable.error(new IllegalStateException("register 503")));
            AuthRepository repository = repositoryWithE2ee(
                    authApi, tokenStore, sessionEvents, tokenRefresher, tokenManager,
                    new Moshi.Builder().build(), e2ee);

            Result<Boolean> result = repository.refresh().blockingGet();

            assertTrue(result instanceof Result.Success<?>);
            verify(e2ee).onSessionAvailable();
            Assert.assertEquals("swallowed side-effect errors must not reach RxJavaPlugins",
                    0, uncaught.get());

            when(tokenManager.onSessionAvailable()).thenReturn(Completable.complete());
            when(e2ee.onSessionAvailable())
                    .thenThrow(new IllegalStateException("e2ee wiring unavailable"));
            Result<Boolean> second = repository.refresh().blockingGet();
            assertTrue("a throwing registration must not block splash restore",
                    second instanceof Result.Success<?>);
        } finally {
            io.reactivex.rxjava3.plugins.RxJavaPlugins.setErrorHandler(null);
            io.reactivex.rxjava3.plugins.RxJavaPlugins.reset();
        }
    }

    private static AuthRepository repositoryWithE2ee(
            AuthApi authApi,
            TokenStore tokenStore,
            SessionEvents sessionEvents,
            TokenRefresher tokenRefresher,
            DeviceTokenRegistrationManager tokenManager,
            Moshi moshi,
            com.nexachat.core.crypto.E2eeSession e2ee) {
        AccountDataCleaner cleaner = mock(AccountDataCleaner.class);
        when(cleaner.sealUnassignedLegacyOutboxOwners()).thenReturn(Completable.complete());
        return new AuthRepository(
                authApi,
                mock(com.nexachat.core.network.api.UserApi.class),
                tokenStore,
                sessionEvents,
                tokenRefresher,
                tokenManager,
                cleaner,
                mock(com.nexachat.core.media.MediaCacheCleaner.class),
                moshi,
                new com.nexachat.feature.auth.model.LoginNotice(),
                mock(com.nexachat.core.network.client.ServerWakeGate.class),
                e2ee);
    }

    private static String jwtFor(String userId) {
        String payload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"" + userId + "\"}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return "header." + payload + ".signature";
    }
}
