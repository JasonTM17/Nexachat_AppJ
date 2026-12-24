package com.nexachat.core.network;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.core.network.dto.AuthResponse;
import com.nexachat.core.network.dto.RefreshRequest;
import com.nexachat.core.storage.RecallWindowConfig;
import com.nexachat.core.storage.SessionSnapshot;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.observers.TestObserver;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.inject.Provider;
import okhttp3.ResponseBody;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.core.network.api.AuthApi;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefreshOutcome;
import com.nexachat.core.network.client.TokenRefresher;
/** A terminal response from an old session cannot close or misclassify a newer session. */
public final class TokenRefresherStaleTerminalResponseTest {

    @Test
    public void lateDefinitiveRejectionCannotCloseNewSessionAdmission() throws Exception {
        Harness harness = new Harness(401, "TOKEN_INVALID");
        TestObserver<TokenRefreshOutcome> result = harness.refresher.refresh().test();

        harness.awaitErrorBodyRead();
        harness.establishSessionB();
        harness.releaseErrorBody();

        result.awaitDone(5, TimeUnit.SECONDS).assertNoErrors();
        assertCurrentSessionB(harness);
        verify(harness.store, never()).clear();
        harness.events.getEvents().test().assertNoValues();
    }

    @Test
    public void staleRecoveryUnavailableResponseDoesNotBecomeSessionExpiredForNewSession()
            throws Exception {
        Harness harness = new Harness(409, "REFRESH_RECOVERY_UNAVAILABLE");
        TestObserver<TokenRefreshOutcome> result = harness.refresher.refresh().test();

        harness.awaitErrorBodyRead();
        harness.establishSessionB();
        harness.releaseErrorBody();

        result.awaitDone(5, TimeUnit.SECONDS).assertNoErrors();
        assertCurrentSessionB(harness);
        assertTrue(result.values().get(0) instanceof TokenRefreshOutcome.NoRefreshToken);
        verify(harness.store, never()).markSessionReauthRequired(anyLong());
        harness.events.getEvents().test().assertNoValues();
    }

    @Test
    public void recoveryCheckAndCloseAreAtomicWithAccountSwitch() throws Exception {
        Harness harness = new Harness(409, "REFRESH_RECOVERY_UNAVAILABLE");
        harness.releaseErrorBody();
        harness.refresher.terminalRecoveryTestHookAfterAdmissionCheck = harness::establishSessionB;

        TestObserver<TokenRefreshOutcome> result = harness.refresher.refresh().test();

        result.awaitDone(5, TimeUnit.SECONDS).assertNoErrors();
        assertCurrentSessionB(harness);
        assertTrue(result.values().get(0) instanceof TokenRefreshOutcome.NoRefreshToken);
        verify(harness.store, never()).markSessionReauthRequired(anyLong());
        harness.events.getEvents().test().assertNoValues();
    }

    @Test
    public void lateSuccessfulRefreshCannotRestoreTokensAfterLogout() throws Exception {
        Harness harness = new Harness(200, null);
        TestObserver<TokenRefreshOutcome> result = harness.refresher.refresh().test();

        harness.awaitRefreshResponse();
        harness.refresher.logOut().test().awaitDone(5, TimeUnit.SECONDS).assertComplete();
        assertTrue("logout must clear the token store", harness.tokens.get() == null);
        harness.releaseRefreshResponse();

        result.awaitDone(5, TimeUnit.SECONDS).assertNoErrors();
        assertTrue("stale success must not restore credentials", harness.tokens.get() == null);
        assertTrue(result.values().get(0) instanceof TokenRefreshOutcome.NoRefreshToken);
        verify(harness.store, never()).commitRefreshRotation(
                anyLong(), anyString(), anyString(), anyLong(), anyString(), any());
    }

    private static void assertCurrentSessionB(Harness harness) {
        assertTrue("session B admission must remain open at epoch "
                        + harness.refresher.sessionEpoch(),
                harness.refresher.isSessionCurrent(2L));
        assertEquals("access-b", harness.tokens.get().getAccessToken());
        assertEquals("refresh-b", harness.tokens.get().getRefreshToken());
    }

    private static final class Harness {
        public final AtomicReference<Tokens> tokens = new AtomicReference<>(
                new Tokens("access-a", 9_000L, "refresh-a"));
        public final TokenStore store = mock(TokenStore.class);
        public final SessionEvents events = new SessionEvents();
        public final AuthApi api = mock(AuthApi.class);
        public final CountDownLatch errorBodyEntered = new CountDownLatch(1);
        public final CountDownLatch releaseErrorBody = new CountDownLatch(1);
        public final CountDownLatch refreshResponseEntered = new CountDownLatch(1);
        public final CountDownLatch releaseRefreshResponse = new CountDownLatch(1);
        public final TokenRefresher refresher;

        public Harness(int status, String code) throws Exception {
            when(store.readTokens()).thenAnswer(ignored -> Maybe.defer(() -> Maybe.just(tokens.get())));
            when(store.readSessionSnapshot()).thenReturn(Single.just(
                    new SessionSnapshot(1L, SessionSnapshot.Lifecycle.ACTIVE)));
            when(store.bootstrapLegacySessionIfNeeded()).thenReturn(Single.just(1L));
            when(store.readPendingRefresh()).thenReturn(Maybe.empty());
            when(store.reservePendingRefresh(anyLong(), anyString(), anyString()))
                    .thenReturn(Single.just(true));
            when(store.reserveSessionClosing(anyLong())).thenReturn(Single.just(2L));
            when(store.markSessionClosed(anyLong())).thenReturn(Completable.complete());
            when(store.markSessionReauthRequired(anyLong())).thenReturn(Completable.complete());
            when(store.clear()).thenAnswer(ignored -> Completable.fromAction(() -> tokens.set(null)));
            when(store.getHasValidRefresh()).thenReturn(Flowable.just(true));

            Call<AuthResponse> call = mock(Call.class);
            when(api.refresh(anyString(), any(RefreshRequest.class))).thenReturn(call);
            if (status == 200) {
                AuthResponse success = mock(AuthResponse.class);
                when(success.getAccessToken()).thenReturn("access-a-refreshed");
                when(success.getAccessTokenExpiresIn()).thenReturn(3_600L);
                when(success.getRefreshToken()).thenReturn("refresh-a-refreshed");
                when(call.execute()).thenAnswer(ignored -> {
                    refreshResponseEntered.countDown();
                    if (!releaseRefreshResponse.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("test did not release the refresh response");
                    }
                    return Response.success(success);
                });
            } else {
                ResponseBody errorBody = mock(ResponseBody.class);
                Response<AuthResponse> errorResponse = Response.error(status, errorBody);
                when(call.execute()).thenReturn(errorResponse);
                when(errorBody.string()).thenAnswer(ignored -> {
                    errorBodyEntered.countDown();
                    if (!releaseErrorBody.await(5, TimeUnit.SECONDS)) {
                        throw new IOException("test did not release the refresh error body");
                    }
                    return "{\"error\":{\"code\":\"" + code + "\"}}";
                });
            }
            refresher = new TokenRefresher(store, events, (Provider<AuthApi>) () -> api);
        }

        public void awaitErrorBodyRead() throws InterruptedException {
            assertTrue("refresh should reach response classification",
                    errorBodyEntered.await(5, TimeUnit.SECONDS));
        }

        public void releaseErrorBody() {
            releaseErrorBody.countDown();
        }

        public void awaitRefreshResponse() throws InterruptedException {
            assertTrue("refresh should reach response delivery",
                    refreshResponseEntered.await(5, TimeUnit.SECONDS));
        }

        public void releaseRefreshResponse() {
            releaseRefreshResponse.countDown();
        }

        public void establishSessionB() {
            tokens.set(new Tokens("access-b", 9_000L, "refresh-b"));
            refresher.onSessionEstablished(2L);
        }
    }
}
