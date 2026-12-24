package com.nexachat.data;

import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.core.common.Result;
import com.nexachat.core.crypto.E2eeSession;
import com.nexachat.core.media.MediaCacheCleaner;
import com.nexachat.core.network.api.AuthApi;
import com.nexachat.core.network.client.ServerWakeGate;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.api.UserApi;
import com.nexachat.core.network.dto.LogoutRequest;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.feature.auth.model.LoginNotice;
import com.nexachat.notification.service.DeviceTokenRegistrationManager;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;
import org.mockito.InOrder;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.data.repository.AuthRepository;
import com.nexachat.data.support.AccountDataCleaner;
/**
 * Logout must revoke the bearer/refresh token on the server BEFORE the local
 * refresher is closed and the token store cleared: shutting the refresher down
 * first can drop the very channel the revocation call still needs.
 */
public final class AuthRepositoryLogoutOrderingTest {

    @Test
    public void logoutRevokesOnTheServerBeforeClosingTheRefresherAndClearingTokens() throws Exception {
        AuthApi api = mock(AuthApi.class);
        Call<Void> logoutCall = mock(Call.class);
        when(api.logout(any(LogoutRequest.class))).thenReturn(logoutCall);
        when(logoutCall.execute()).thenReturn(Response.success(204, null));
        TokenStore store = mock(TokenStore.class);
        when(store.readTokens()).thenReturn(Maybe.just(new Tokens("access", 1L, "refresh")));
        when(store.clear()).thenReturn(Completable.complete());
        TokenRefresher refresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager devices = mock(DeviceTokenRegistrationManager.class);
        when(devices.onLogout()).thenReturn(Completable.complete());
        AccountDataCleaner cleaner = mock(AccountDataCleaner.class);
        when(cleaner.clearForLogout(any(), eq(false)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        SessionEvents events = new SessionEvents();
        io.reactivex.rxjava3.subscribers.TestSubscriber<SessionEvents.Event> observed =
                events.getEvents().test();
        AuthRepository repository = new AuthRepository(
                api, store, events, refresher, devices, cleaner);

        assertTrue(repository.logout().blockingGet() instanceof Result.Success<?>);

        InOrder order = inOrder(devices, logoutCall, refresher, store);
        order.verify(devices).onLogout();
        order.verify(logoutCall).execute();
        order.verify(refresher).onLogout();
        order.verify(store).clear();
        observed.assertValueAt(0, event -> event instanceof SessionEvents.Event.LoggedOut);
        observed.cancel();
    }

    @Test
    public void logoutAllRevokesEveryTokenOnTheServerBeforeLocalTeardown() throws Exception {
        AuthApi api = mock(AuthApi.class);
        Call<Void> logoutAllCall = mock(Call.class);
        when(api.logoutAll()).thenReturn(logoutAllCall);
        when(logoutAllCall.execute()).thenReturn(Response.success(204, null));
        TokenStore store = mock(TokenStore.class);
        when(store.readTokens()).thenReturn(Maybe.just(new Tokens("access", 1L, "refresh")));
        when(store.clear()).thenReturn(Completable.complete());
        TokenRefresher refresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager devices = mock(DeviceTokenRegistrationManager.class);
        when(devices.onLogout()).thenReturn(Completable.complete());
        AccountDataCleaner cleaner = mock(AccountDataCleaner.class);
        when(cleaner.clearForLogout(any(), eq(true)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        SessionEvents events = new SessionEvents();
        AuthRepository repository = new AuthRepository(
                api, mock(UserApi.class), store, events, refresher, devices, cleaner,
                mock(MediaCacheCleaner.class), new Moshi.Builder().build(),
                new LoginNotice(), mock(ServerWakeGate.class));

        assertTrue(repository.logoutAll().blockingGet() instanceof Result.Success<?>);

        InOrder order = inOrder(devices, logoutAllCall, refresher, store);
        order.verify(devices).onLogout();
        order.verify(logoutAllCall).execute();
        order.verify(refresher).onLogout();
        order.verify(store).clear();
    }

    @Test
    public void logoutStillClearsLocallyWhenTheServerRevocationFails() throws Exception {
        AuthApi api = mock(AuthApi.class);
        Call<Void> logoutCall = mock(Call.class);
        when(api.logout(any(LogoutRequest.class))).thenReturn(logoutCall);
        when(logoutCall.execute()).thenThrow(new java.io.IOException("offline"));
        TokenStore store = mock(TokenStore.class);
        when(store.readTokens()).thenReturn(Maybe.just(new Tokens("access", 1L, "refresh")));
        when(store.clear()).thenReturn(Completable.complete());
        TokenRefresher refresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager devices = mock(DeviceTokenRegistrationManager.class);
        when(devices.onLogout()).thenReturn(Completable.complete());
        AccountDataCleaner cleaner = mock(AccountDataCleaner.class);
        when(cleaner.clearForLogout(any(), eq(false)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        SessionEvents events = new SessionEvents();
        AuthRepository repository = new AuthRepository(
                api, store, events, refresher, devices, cleaner);

        assertTrue(repository.logout().blockingGet() instanceof Result.Success<?>);

        verify(refresher).onLogout();
        verify(store).clear();
    }

    /**
     * The server's logout call advances its access-token cutoff, so it must run
     * AFTER the E2EE device DELETE; otherwise the DELETE authenticates with an
     * already-revoked bearer token (401, ignored) and leaves this installation
     * active in peers' device rosters.
     */
    @Test
    public void logoutRevokesTheE2eeDeviceBeforeInvalidatingTheAccessToken() throws Exception {
        AuthApi api = mock(AuthApi.class);
        Call<Void> logoutCall = mock(Call.class);
        when(api.logout(any(LogoutRequest.class))).thenReturn(logoutCall);
        when(logoutCall.execute()).thenReturn(Response.success(204, null));
        TokenStore store = mock(TokenStore.class);
        when(store.readTokens()).thenReturn(Maybe.just(
                new Tokens(jwt("user-1"), 1L, "refresh")));
        when(store.clear()).thenReturn(Completable.complete());
        TokenRefresher refresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager devices = mock(DeviceTokenRegistrationManager.class);
        when(devices.onLogout()).thenReturn(Completable.complete());
        AccountDataCleaner cleaner = mock(AccountDataCleaner.class);
        when(cleaner.clearForLogout(any(), eq(false)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        E2eeSession e2ee = mock(E2eeSession.class);
        when(e2ee.revokeCurrentDevice("user-1")).thenReturn(Completable.complete());
        AuthRepository repository = new AuthRepository(
                api, mock(UserApi.class), store, new SessionEvents(), refresher, devices,
                cleaner, mock(MediaCacheCleaner.class), new Moshi.Builder().build(),
                new LoginNotice(), mock(ServerWakeGate.class), e2ee);

        assertTrue(repository.logout().blockingGet() instanceof Result.Success<?>);

        InOrder order = inOrder(devices, e2ee, logoutCall, refresher, store);
        order.verify(devices).onLogout();
        order.verify(e2ee).revokeCurrentDevice("user-1");
        order.verify(logoutCall).execute();
        order.verify(refresher).onLogout();
        order.verify(store).clear();
    }

    @Test
    public void e2eeDeviceRevokeFailureStillLogsOutTheServerSession() throws Exception {
        AuthApi api = mock(AuthApi.class);
        Call<Void> logoutCall = mock(Call.class);
        when(api.logout(any(LogoutRequest.class))).thenReturn(logoutCall);
        when(logoutCall.execute()).thenReturn(Response.success(204, null));
        TokenStore store = mock(TokenStore.class);
        when(store.readTokens()).thenReturn(Maybe.just(
                new Tokens(jwt("user-1"), 1L, "refresh")));
        when(store.clear()).thenReturn(Completable.complete());
        TokenRefresher refresher = mock(TokenRefresher.class);
        DeviceTokenRegistrationManager devices = mock(DeviceTokenRegistrationManager.class);
        when(devices.onLogout()).thenReturn(Completable.complete());
        AccountDataCleaner cleaner = mock(AccountDataCleaner.class);
        when(cleaner.clearForLogout(any(), eq(false)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        E2eeSession e2ee = mock(E2eeSession.class);
        when(e2ee.revokeCurrentDevice("user-1"))
                .thenReturn(Completable.error(new IllegalStateException("offline")));
        AuthRepository repository = new AuthRepository(
                api, mock(UserApi.class), store, new SessionEvents(), refresher, devices,
                cleaner, mock(MediaCacheCleaner.class), new Moshi.Builder().build(),
                new LoginNotice(), mock(ServerWakeGate.class), e2ee);

        assertTrue(repository.logout().blockingGet() instanceof Result.Success<?>);

        verify(e2ee).revokeCurrentDevice("user-1");
        verify(logoutCall).execute();
        verify(store).clear();
    }

    private static String jwt(String userId) {
        return "e30." + Base64.getUrlEncoder().withoutPadding().encodeToString(
                ("{\"sub\":\"" + userId + "\"}").getBytes(StandardCharsets.UTF_8))
                + ".fixture";
    }
}
