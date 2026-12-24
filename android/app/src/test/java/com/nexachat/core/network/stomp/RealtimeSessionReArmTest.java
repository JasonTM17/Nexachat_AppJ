package com.nexachat.core.network.stomp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.core.network.client.AppForegroundState;
import com.nexachat.core.network.client.NetworkMonitor;
import com.nexachat.core.network.client.TokenRefreshOutcome;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
/** Deterministic Java tests for reconnect backoff, re-arm, logout, and refresh preflight. */
public final class RealtimeSessionReArmTest {

    @Test
    public void backoffStaysWithinCapAndRetryBudget() {
        ReconnectPolicy policy = new ReconnectPolicy();
        assertTrue(policy.delayMillis(Integer.MAX_VALUE) <= ReconnectPolicy.MAX_DELAY_MS);
        assertTrue(policy.delayMillis(Integer.MAX_VALUE) >= ReconnectPolicy.MAX_DELAY_MS * 0.8);
        assertTrue(policy.shouldRetry(ReconnectPolicy.MAX_ATTEMPTS - 1));
        assertFalse(policy.shouldRetry(ReconnectPolicy.MAX_ATTEMPTS));
    }

    @Test
    public void networkRegainRearmsParkedLoop() {
        TestScheduler scheduler = new TestScheduler();
        BehaviorProcessor<Boolean> online = BehaviorProcessor.createDefault(false);
        AtomicInteger connects = new AtomicInteger();
        StompClient stomp = failedClient(connects);
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), stomp, online,
                BehaviorProcessor.createDefault(false), mock(TokenRefresher.class), scheduler);
        scheduler.advanceTimeBy(2, TimeUnit.MINUTES);
        assertEquals(ReconnectPolicy.MAX_ATTEMPTS, connects.get());
        online.onNext(true);
        scheduler.triggerActions();
        assertTrue(connects.get() > ReconnectPolicy.MAX_ATTEMPTS);
    }

    @Test
    public void networkLossCancelsAnOpenSocketBeforeTheHeartbeatCanExpire() {
        TestScheduler scheduler = new TestScheduler();
        BehaviorProcessor<Boolean> online = BehaviorProcessor.createDefault(false);
        PublishProcessor<StompClient.State> staleSocket = PublishProcessor.create();
        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        when(stomp.connect(anyString(), any())).thenReturn(staleSocket,
                Flowable.<StompClient.State>just(StompClient.State.Open.INSTANCE).concatWith(Flowable.never()));
        doAnswer(ignored -> {
            staleSocket.onNext(new StompClient.State.Failed(StompClient.REASON_OFFLINE));
            staleSocket.onComplete();
            return null;
        }).when(stomp).cancelOnNetworkLoss();
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), stomp, online,
                BehaviorProcessor.createDefault(false), mock(TokenRefresher.class), scheduler);
        staleSocket.onNext(StompClient.State.Open.INSTANCE);

        online.onNext(false);
        online.onNext(true);
        online.onNext(true);
        verify(stomp, never()).cancelOnNetworkLoss();
        assertTrue(session.isCurrentlyOpen());

        online.onNext(false);
        online.onNext(false);
        verify(stomp).cancelOnNetworkLoss();
        assertFalse(session.isCurrentlyOpen());

        online.onNext(true);
        assertTrue(session.isCurrentlyOpen());
        scheduler.advanceTimeBy(30L, TimeUnit.SECONDS);
        verify(stomp, times(2)).connect(anyString(), any());
        session.dispose();
    }

    @Test
    public void explicitEnsureConnectedRearmsParkedLoop() {
        TestScheduler scheduler = new TestScheduler();
        AtomicInteger connects = new AtomicInteger();
        StompClient stomp = failedClient(connects);
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), stomp,
                BehaviorProcessor.createDefault(false), BehaviorProcessor.createDefault(false),
                mock(TokenRefresher.class), scheduler);
        scheduler.advanceTimeBy(2, TimeUnit.MINUTES);
        assertEquals(ReconnectPolicy.MAX_ATTEMPTS, connects.get());
        session.ensureConnected();
        scheduler.triggerActions();
        assertTrue(connects.get() > ReconnectPolicy.MAX_ATTEMPTS);
    }

    @Test
    public void foregroundTimerRetriesOnlyWhileForegrounded() {
        TestScheduler scheduler = new TestScheduler();
        BehaviorProcessor<Boolean> foreground = BehaviorProcessor.createDefault(false);
        AtomicInteger connects = new AtomicInteger();
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), failedClient(connects),
                BehaviorProcessor.createDefault(false), foreground, mock(TokenRefresher.class), scheduler);
        scheduler.advanceTimeBy(2, TimeUnit.MINUTES);
        assertEquals(ReconnectPolicy.MAX_ATTEMPTS, connects.get());
        foreground.onNext(true);
        scheduler.triggerActions();
        scheduler.advanceTimeBy(RealtimeSession.PARKED_RETRY_BASE_MS - 100L, TimeUnit.MILLISECONDS);
        assertEquals(ReconnectPolicy.MAX_ATTEMPTS, connects.get());
        scheduler.advanceTimeBy(200L, TimeUnit.MILLISECONDS);
        assertEquals(ReconnectPolicy.MAX_ATTEMPTS + 1, connects.get());
        foreground.onNext(false);
        scheduler.advanceTimeBy(25, TimeUnit.SECONDS);
        int stopped = connects.get();
        assertEquals(ReconnectPolicy.MAX_ATTEMPTS * 2, stopped);
        scheduler.advanceTimeBy(5 * RealtimeSession.PARKED_RETRY_MAX_MS, TimeUnit.MILLISECONDS);
        assertEquals(stopped, connects.get());
    }

    @Test
    public void parkedLoopStaysParkedInBackgroundWhileNetworkStaysOnline() {
        TestScheduler scheduler = new TestScheduler();
        AtomicInteger connects = new AtomicInteger();
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), failedClient(connects),
                BehaviorProcessor.createDefault(true), BehaviorProcessor.createDefault(false),
                mock(TokenRefresher.class), scheduler);

        scheduler.advanceTimeBy(10, TimeUnit.MINUTES);

        assertEquals("a backgrounded app with a reachable network but an unreachable server"
                + " must stop after the retry budget instead of hammering the server",
                ReconnectPolicy.MAX_ATTEMPTS, connects.get());
    }

    @Test
    public void parkedLoopWaitsForParkedDelayWhileNetworkStaysOnline() {
        TestScheduler scheduler = new TestScheduler();
        AtomicInteger connects = new AtomicInteger();
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), failedClient(connects),
                BehaviorProcessor.createDefault(true), BehaviorProcessor.createDefault(true),
                mock(TokenRefresher.class), scheduler);

        int guard = 0;
        while (connects.get() < ReconnectPolicy.MAX_ATTEMPTS && guard++ < 600) {
            scheduler.advanceTimeBy(100L, TimeUnit.MILLISECONDS);
        }
        assertEquals("the retry budget should be spent first",
                ReconnectPolicy.MAX_ATTEMPTS, connects.get());
        scheduler.advanceTimeBy(RealtimeSession.PARKED_RETRY_BASE_MS - 300L, TimeUnit.MILLISECONDS);
        assertEquals("the parked delay must hold while the network is merely online",
                ReconnectPolicy.MAX_ATTEMPTS, connects.get());
        scheduler.advanceTimeBy(400L, TimeUnit.MILLISECONDS);
        assertEquals(ReconnectPolicy.MAX_ATTEMPTS + 1, connects.get());
    }

    @Test
    public void parkedRetryTimerUsesJitteredDelayFromPolicy() {
        TestScheduler scheduler = new TestScheduler();
        BehaviorProcessor<Boolean> foreground = BehaviorProcessor.createDefault(false);
        AtomicInteger connects = new AtomicInteger();
        ReconnectPolicy policyWithTenPercentJitter = new ReconnectPolicy(() -> 0.10);
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), failedClient(connects),
                BehaviorProcessor.createDefault(false), foreground, mock(TokenRefresher.class),
                policyWithTenPercentJitter, scheduler);
        scheduler.advanceTimeBy(2, TimeUnit.MINUTES);
        assertEquals(ReconnectPolicy.MAX_ATTEMPTS, connects.get());
        foreground.onNext(true);
        scheduler.triggerActions();

        // 5000ms + 10% jitter = 5500ms delay.
        scheduler.advanceTimeBy(5_400L, TimeUnit.MILLISECONDS);
        assertEquals("must not trigger before jittered delay", ReconnectPolicy.MAX_ATTEMPTS, connects.get());
        scheduler.advanceTimeBy(200L, TimeUnit.MILLISECONDS);
        assertEquals("must trigger after jittered delay", ReconnectPolicy.MAX_ATTEMPTS + 1, connects.get());
    }

    @Test
    public void expiredAccessRefreshesBeforeConnecting() {
        TestScheduler scheduler = new TestScheduler();
        TokenRefresher refresher = mock(TokenRefresher.class);
        when(refresher.refreshOutcomeIfNeeded("expired-access"))
                .thenReturn(Single.just(new TokenRefreshOutcome.FreshToken("fresh-access")));
        AtomicInteger connects = new AtomicInteger();
        RealtimeSession session = session(loggedInStore(0L), failedClient(connects),
                BehaviorProcessor.createDefault(false), BehaviorProcessor.createDefault(false), refresher, scheduler);
        scheduler.triggerActions();
        verify(refresher, times(1)).refreshOutcomeIfNeeded("expired-access");
        assertEquals(1, connects.get());
    }

    @Test
    public void logoutCancelsLoopAndClosesSocket() {
        TestScheduler scheduler = new TestScheduler();
        BehaviorProcessor<Boolean> loggedIn = BehaviorProcessor.createDefault(true);
        BehaviorProcessor<Boolean> admission = BehaviorProcessor.createDefault(true);
        TokenStore store = loggedInStore(Long.MAX_VALUE, loggedIn);
        TokenRefresher refresher = mock(TokenRefresher.class);
        when(refresher.sessionAdmission()).thenReturn(admission);
        when(refresher.sessionEpochChanges()).thenReturn(Flowable.never());
        TestSessionSignals.stub(refresher);
        when(refresher.sessionEpoch()).thenReturn(1L);
        when(refresher.isSessionCurrent(anyLong())).thenAnswer(
                invocation -> admission.getValue() && invocation.getArgument(0, Long.class) == 1L);
        stubSessionActionGate(refresher, admission);
        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        when(stomp.connect(anyString(), any())).thenReturn(Flowable.concat(
                Flowable.just(StompClient.State.Open.INSTANCE), Flowable.never()));
        RealtimeSession session = session(store, stomp, BehaviorProcessor.createDefault(false),
                BehaviorProcessor.createDefault(false), refresher, scheduler);
        scheduler.triggerActions();
        assertTrue(session.isCurrentlyOpen());
        // Logout closes admission while refresh bytes may still be present, then clears tokens.
        admission.onNext(false);
        scheduler.triggerActions();
        loggedIn.onNext(false);
        scheduler.triggerActions();
        assertFalse(session.isCurrentlyOpen());
        // One close at the admission boundary; one when tokens are cleared.
        verify(stomp, times(2)).close();
    }

    @Test
    public void loggedOutForegroundAndRegainDoNotConnect() {
        TestScheduler scheduler = new TestScheduler();
        BehaviorProcessor<Boolean> online = BehaviorProcessor.createDefault(false);
        BehaviorProcessor<Boolean> foreground = BehaviorProcessor.createDefault(false);
        AtomicInteger connects = new AtomicInteger();
        RealtimeSession session = session(loggedInStore(null, BehaviorProcessor.createDefault(false)), failedClient(connects), online,
                foreground, mock(TokenRefresher.class), scheduler);
        online.onNext(true);
        foreground.onNext(true);
        session.onAppForeground();
        scheduler.advanceTimeBy(5, TimeUnit.MINUTES);
        assertEquals(0, connects.get());
    }

    @Test
    public void definitiveRefreshRejectionStopsTheSessionWithoutAnotherLogout() {
        TestScheduler scheduler = new TestScheduler();
        TokenRefresher refresher = mock(TokenRefresher.class);
        when(refresher.refreshOutcomeIfNeeded("access"))
                .thenReturn(Single.just(TokenRefreshOutcome.Rejected.INSTANCE));
        AtomicInteger connects = new AtomicInteger();
        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        when(stomp.connect(anyString(), any())).thenAnswer(ignored -> {
            connects.incrementAndGet();
            return Flowable.just(new StompClient.State.Failed("HTTP_401", true));
        });
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), stomp,
                BehaviorProcessor.createDefault(false), BehaviorProcessor.createDefault(false),
                refresher, scheduler);

        scheduler.triggerActions();
        scheduler.advanceTimeBy(5, TimeUnit.MINUTES);

        verify(refresher, times(1)).refreshOutcomeIfNeeded("access");
        verify(refresher, never()).logOut();
        assertEquals("a rejected refresh must stop the reconnect loop", 1, connects.get());
    }

    @Test
    public void authFailureRefreshNetworkErrorKeepsSessionAndUsesBackoff() {
        TestScheduler scheduler = new TestScheduler();
        TokenRefresher refresher = mock(TokenRefresher.class);
        when(refresher.refreshOutcomeIfNeeded("access"))
                .thenReturn(Single.just(TokenRefreshOutcome.TransientFailure.INSTANCE));
        AtomicInteger connects = new AtomicInteger();
        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        when(stomp.connect(anyString(), any())).thenAnswer(ignored -> {
            connects.incrementAndGet();
            return Flowable.just(new StompClient.State.Failed("HTTP_401", true));
        });
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), stomp,
                BehaviorProcessor.createDefault(false), BehaviorProcessor.createDefault(false),
                refresher, scheduler);

        scheduler.triggerActions();
        scheduler.advanceTimeBy(2, TimeUnit.MINUTES);

        verify(refresher, times(ReconnectPolicy.MAX_ATTEMPTS)).refreshOutcomeIfNeeded("access");
        verify(refresher, never()).logOut();
        assertEquals("transient auth recovery must follow the bounded backoff budget",
                ReconnectPolicy.MAX_ATTEMPTS, connects.get());
    }

    @Test
    public void connectTimeoutUsesBackoffWithoutRefreshingOrLoggingOut() {
        TestScheduler scheduler = new TestScheduler();
        TokenRefresher refresher = mock(TokenRefresher.class);
        when(refresher.refreshIfNeeded("access")).thenReturn(Single.just(Optional.empty()));
        when(refresher.logOut()).thenReturn(Completable.complete());
        AtomicInteger connects = new AtomicInteger();
        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        when(stomp.connect(anyString(), any())).thenAnswer(ignored -> {
            connects.incrementAndGet();
            return Flowable.just(new StompClient.State.Failed(StompClient.REASON_CONNECT_TIMEOUT));
        });
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), stomp,
                BehaviorProcessor.createDefault(false), BehaviorProcessor.createDefault(false),
                refresher, scheduler);

        scheduler.triggerActions();
        scheduler.advanceTimeBy(5, TimeUnit.MINUTES);

        verify(refresher, never()).refreshIfNeeded(any());
        verify(refresher, never()).logOut();
        assertEquals("connection failures must use the bounded reconnect budget",
                ReconnectPolicy.MAX_ATTEMPTS, connects.get());
    }

    @Test
    public void wakeRetryShowsStartupStateForAtMostNinetySeconds() {
        TestScheduler scheduler = new TestScheduler();
        AtomicInteger connects = new AtomicInteger();
        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        when(stomp.connect(anyString(), any())).thenAnswer(ignored -> {
            connects.incrementAndGet();
            return Flowable.just(new StompClient.State.Failed("HTTP_503", false, true));
        });
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), stomp,
                BehaviorProcessor.createDefault(false), BehaviorProcessor.createDefault(false),
                mock(TokenRefresher.class), scheduler);
        var starting = session.getIsServerStarting().test();

        assertTrue("a gateway failure should show the localized startup state",
                starting.values().get(starting.values().size() - 1));
        scheduler.advanceTimeBy(89L, TimeUnit.SECONDS);
        assertTrue("the startup state should remain visible inside the wake window",
                starting.values().get(starting.values().size() - 1));
        scheduler.advanceTimeBy(1L, TimeUnit.SECONDS);
        assertFalse("the startup state must expire at the bounded deadline",
                starting.values().get(starting.values().size() - 1));
        assertTrue("the reconnect loop should continue during the wake window", connects.get() > 1);
    }

    @Test
    public void preConnectedHandshakeTimeoutRecoversOncePerCycleWithoutWakeBanner() {
        TestScheduler scheduler = new TestScheduler();
        TokenRefresher refresher = mock(TokenRefresher.class);
        when(refresher.refreshOutcomeIfNeeded("access"))
                .thenReturn(Single.just(TokenRefreshOutcome.TransientFailure.INSTANCE));
        AtomicInteger connects = new AtomicInteger();
        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        when(stomp.connect(anyString(), any())).thenAnswer(ignored -> {
            connects.incrementAndGet();
            return Flowable.just(new StompClient.State.Failed(
                    StompClient.REASON_CONNECT_TIMEOUT, false, false, true));
        });
        RealtimeSession session = session(loggedInStore(Long.MAX_VALUE), stomp,
                BehaviorProcessor.createDefault(false), BehaviorProcessor.createDefault(false),
                refresher, scheduler);
        var starting = session.getIsServerStarting().test();

        scheduler.triggerActions();
        scheduler.advanceTimeBy(5, TimeUnit.MINUTES);

        assertFalse("pre-CONNECTED timeout after WebSocket upgrade must not show startup banner",
                starting.values().get(starting.values().size() - 1));
        verify(refresher, times(1)).refreshOutcomeIfNeeded("access");
        assertEquals(ReconnectPolicy.MAX_ATTEMPTS, connects.get());
    }

    private static RealtimeSession session(
            TokenStore store,
            StompClient stomp,
            Flowable<Boolean> online,
            Flowable<Boolean> foreground,
            TokenRefresher refresher,
            TestScheduler scheduler) {
        return session(store, stomp, online, foreground, refresher,
                new ReconnectPolicy(() -> 0.0), scheduler);
    }

    private static RealtimeSession session(
            TokenStore store,
            StompClient stomp,
            Flowable<Boolean> online,
            Flowable<Boolean> foreground,
            TokenRefresher refresher,
            ReconnectPolicy reconnectPolicy,
            TestScheduler scheduler) {
        NetworkMonitor monitor = mock(NetworkMonitor.class);
        when(monitor.getIsOnline()).thenReturn(online);
        AppForegroundState foregroundState = () -> foreground;
        stubEpochAdmission(refresher);
        return new RealtimeSession(stomp, store, refresher, new Moshi.Builder().build(),
                reconnectPolicy, monitor, foregroundState, scheduler);
    }

    private static void stubEpochAdmission(TokenRefresher refresher) {
        BehaviorProcessor<Boolean> admitted = BehaviorProcessor.createDefault(true);
        when(refresher.sessionAdmission()).thenReturn(admitted);
        when(refresher.sessionEpochChanges()).thenReturn(Flowable.never());
        TestSessionSignals.stub(refresher);
        when(refresher.sessionEpoch()).thenReturn(1L);
        when(refresher.isSessionCurrent(anyLong())).thenAnswer(
                invocation -> admitted.getValue() && invocation.getArgument(0, Long.class) == 1L);
        stubSessionActionGate(refresher, admitted);
    }

    private static void stubSessionActionGate(
            TokenRefresher refresher, BehaviorProcessor<Boolean> admitted) {
        when(refresher.runIfSessionCurrent(anyLong(), any())).thenAnswer(invocation -> {
            if (!admitted.getValue()
                    || invocation.getArgument(0, Long.class) != 1L) {
                return false;
            }
            invocation.<Runnable>getArgument(1).run();
            return true;
        });
    }

    private static StompClient failedClient(AtomicInteger count) {
        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        when(stomp.connect(anyString(), any())).thenAnswer(ignored -> {
            count.incrementAndGet();
            return Flowable.just(new StompClient.State.Failed("offline"));
        });
        return stomp;
    }

    private static TokenStore loggedInStore(long expiresAt) {
        return loggedInStore(expiresAt, BehaviorProcessor.createDefault(true));
    }

    private static TokenStore loggedInStore(Long expiresAt, BehaviorProcessor<Boolean> loggedIn) {
        TokenStore store = mock(TokenStore.class);
        when(store.getHasValidRefresh()).thenReturn(loggedIn);
        when(store.readTokens()).thenAnswer(ignored -> loggedIn.getValue()
                ? Maybe.just(new Tokens(expiresAt != null && expiresAt == 0L
                        ? "expired-access" : "access", expiresAt == null ? 0L : expiresAt, "refresh"))
                : Maybe.empty());
        when(store.clear()).thenAnswer(ignored -> Completable.fromAction(() -> loggedIn.onNext(false)));
        return store;
    }
}
