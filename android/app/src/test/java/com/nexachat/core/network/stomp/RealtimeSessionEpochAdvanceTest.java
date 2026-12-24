package com.nexachat.core.network.stomp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.core.network.client.AppForegroundState;
import com.nexachat.core.network.client.NetworkMonitor;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import io.reactivex.rxjava3.subjects.MaybeSubject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import io.reactivex.rxjava3.subscribers.TestSubscriber;
import org.junit.Test;
/** Session epoch advances without admission closing must not strand attemptActive. */
public final class RealtimeSessionEpochAdvanceTest {

    @Test
    public void newAdmissionWaitsForTokenObserverToFinishClosingTheOldSocket() throws Exception {
        BehaviorProcessor<Boolean> present = BehaviorProcessor.createDefault(false);
        BehaviorProcessor<TokenRefresher.SessionSignal> signals = BehaviorProcessor.createDefault(
                new TokenRefresher.SessionSignal.AdmissionChanged(2L, false));
        TokenStore store = mock(TokenStore.class);
        when(store.getHasValidRefresh()).thenReturn(present);
        when(store.readTokens()).thenReturn(Maybe.just(new Tokens("account-b", Long.MAX_VALUE, "refresh-b")));
        AtomicBoolean admitted = new AtomicBoolean();
        TokenRefresher refresher = mock(TokenRefresher.class);
        when(refresher.sessionSignals()).thenReturn(signals);
        when(refresher.sessionEpoch()).thenReturn(2L);
        when(refresher.isSessionCurrent(2L)).thenAnswer(ignored -> admitted.get());
        when(refresher.runIfSessionCurrent(anyLong(), any())).thenAnswer(invocation -> {
            if (!admitted.get() || (long) invocation.getArgument(0) != 2L) return false;
            invocation.<Runnable>getArgument(1).run();
            return true;
        });

        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        AtomicBoolean live = new AtomicBoolean();
        when(stomp.connect(any(), any())).thenAnswer(invocation -> {
            assertEquals("account-b", invocation.getArgument(0));
            live.set(true);
            return Flowable.just(StompClient.State.Open.INSTANCE).concatWith(Flowable.never());
        });
        NetworkMonitor monitor = mock(NetworkMonitor.class);
        when(monitor.getIsOnline()).thenReturn(Flowable.just(false));
        RealtimeSession session = new RealtimeSession(stomp, store, refresher,
                new Moshi.Builder().build(), new ReconnectPolicy(() -> 0.0), monitor,
                () -> Flowable.just(true), new TestScheduler());

        CountDownLatch closing = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(ignored -> {
            closing.countDown();
            assertTrue(resume.await(5, TimeUnit.SECONDS));
            live.set(false);
            return null;
        }).when(stomp).close();
        Thread tokenObserver = new Thread(() -> present.onNext(true));
        tokenObserver.start();
        try {
            assertTrue(closing.await(5, TimeUnit.SECONDS));
            admitted.set(true);
            signals.onNext(new TokenRefresher.SessionSignal.AdmissionChanged(2L, true));
        } finally {
            resume.countDown();
            tokenObserver.join(5000);
        }
        assertFalse(tokenObserver.isAlive());
        session.ensureConnected();
        assertTrue("stale cleanup must not close the newly admitted socket", live.get());
        assertTrue(session.isCurrentlyOpen());
        verify(stomp).connect(any(), any());
        session.dispose();
    }

    @Test
    public void establishedSessionWithOpenSocketRetiresOldAccountAndConnectsNewBearer()
            throws InterruptedException {
        TestScheduler scheduler = new TestScheduler();
        BehaviorProcessor<Boolean> tokensPresent = BehaviorProcessor.createDefault(true);
        AtomicReference<Tokens> storedTokens = new AtomicReference<>(
                new Tokens("account-a", Long.MAX_VALUE, "refresh-a"));
        TokenStore store = mock(TokenStore.class);
        when(store.getHasValidRefresh()).thenReturn(tokensPresent);
        when(store.readTokens()).thenAnswer(ignored -> Maybe.fromCallable(storedTokens::get));

        TokenRefresher refresher = new TokenRefresher(store, mock(SessionEvents.class), () -> null);
        refresher.onSessionEstablished(1L);

        List<String> connectedBearers = new ArrayList<>();
        CountDownLatch accountAConnected = new CountDownLatch(1);
        CountDownLatch accountBConnected = new CountDownLatch(1);
        CountDownLatch accountAAttemptCaptured = new CountDownLatch(2);
        CountDownLatch accountBAttemptCaptured = new CountDownLatch(2);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        Map<Long, WebSocket> sockets = new ConcurrentHashMap<>();
        StompClient stomp = new StompClient(new OkHttpClient(), store);
        stomp.setConnectBearerObserverForTests(bearer -> {
            connectedBearers.add(bearer);
            if ("account-a".equals(bearer)) accountAConnected.countDown();
            if ("account-b".equals(bearer)) accountBConnected.countDown();
        });
        stomp.setTestListenerCapture((listener, attemptId) -> {
            listeners.put(attemptId, listener);
            if (attemptId == 1L) accountAAttemptCaptured.countDown();
            if (attemptId == 2L) accountBAttemptCaptured.countDown();
        });
        stomp.setTestWebSocketFactoryForTests((listener, attemptId) -> {
            WebSocket socket = mock(WebSocket.class);
            sockets.put(attemptId, socket);
            if (attemptId == 1L) accountAAttemptCaptured.countDown();
            if (attemptId == 2L) accountBAttemptCaptured.countDown();
            return socket;
        });

        NetworkMonitor monitor = mock(NetworkMonitor.class);
        when(monitor.getIsOnline()).thenReturn(Flowable.just(false));
        AppForegroundState foreground = () -> Flowable.just(false);
        RealtimeSession session = new RealtimeSession(stomp, store, refresher, new Moshi.Builder().build(),
                new ReconnectPolicy(() -> 0.0), monitor, foreground, scheduler);
        scheduler.triggerActions();

        assertTrue("account A should connect", accountAConnected.await(5, TimeUnit.SECONDS));
        assertTrue("account A socket and listener should be captured",
                accountAAttemptCaptured.await(5, TimeUnit.SECONDS));
        assertEquals(List.of("account-a"), connectedBearers);
        WebSocket socketA = sockets.get(1L);
        WebSocketListener listenerA = listeners.get(1L);
        listenerA.onOpen(socketA, mock(Response.class));
        listenerA.onMessage(socketA, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));
        assertTrue(session.isCurrentlyOpen());
        TestSubscriber<ChatEvent> events = session.getEvents().test();

        storedTokens.set(new Tokens("account-b", Long.MAX_VALUE, "refresh-b"));
        refresher.onSessionEstablished(2L);
        scheduler.triggerActions();

        assertTrue("account B should replace account A", accountBConnected.await(5, TimeUnit.SECONDS));
        assertTrue("account B socket and listener should be captured",
                accountBAttemptCaptured.await(5, TimeUnit.SECONDS));
        assertEquals("account establishment without a false admission edge must replace the bearer",
                List.of("account-a", "account-b"), connectedBearers);
        WebSocket socketB = sockets.get(2L);
        WebSocketListener listenerB = listeners.get(2L);
        listenerB.onOpen(socketB, mock(Response.class));
        listenerB.onMessage(socketB, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));
        assertTrue("new account must have an open realtime attempt", session.isCurrentlyOpen());

        String oldAccountEvent = "{\"eventType\":\"USER_TYPING\",\"conversationId\":\"conversation-a\","
                + "\"payload\":{\"userId\":\"user-a\",\"displayName\":\"A\"}}";
        listenerA.onMessage(socketA, StompCodec.encode(new StompFrame(
                StompCommand.MESSAGE, Map.of("destination", "/user/queue/inbox"), oldAccountEvent)));
        listenerA.onClosed(socketA, 1000, "stale account socket");

        events.assertNoValues();
        assertTrue("a late close from account A must not clear account B's open state",
                session.isCurrentlyOpen());
        assertTrue("a late close from account A must not clear the active socket", stomp.isOpen());
        verify(socketA).close(anyInt(), anyString());
        session.dispose();
    }

    @Test
    public void epochAdvanceWithoutAdmissionTransitionStartsNewAttempt() {
        TestScheduler scheduler = new TestScheduler();
        BehaviorProcessor<Boolean> tokens = BehaviorProcessor.createDefault(true);
        BehaviorProcessor<Boolean> admission = BehaviorProcessor.createDefault(true);
        AtomicLong epoch = new AtomicLong(1L);
        TokenRefresher refresher = mock(TokenRefresher.class);
        when(refresher.sessionAdmission()).thenReturn(admission);
        when(refresher.sessionEpochChanges()).thenReturn(Flowable.never());
        TestSessionSignals.stub(refresher);
        when(refresher.sessionEpoch()).thenAnswer(ignored -> epoch.get());
        when(refresher.isSessionCurrent(anyLong())).thenAnswer(invocation -> {
            long expected = invocation.getArgument(0);
            return admission.getValue() && expected == epoch.get();
        });
        when(refresher.runIfSessionCurrent(anyLong(), any())).thenAnswer(invocation -> {
            long expected = invocation.getArgument(0);
            if (!admission.getValue() || expected != epoch.get()) {
                return false;
            }
            invocation.<Runnable>getArgument(1).run();
            return true;
        });

        AtomicInteger connects = new AtomicInteger();
        AtomicBoolean live = new AtomicBoolean();
        AtomicReference<RealtimeSession> current = new AtomicReference<>();
        StompClient stomp = mock(StompClient.class);
        when(stomp.getFrames()).thenReturn(Flowable.empty());
        doAnswer(ignored -> {
            live.set(false);
            return null;
        }).when(stomp).close();
        when(stomp.connect(any(), any())).thenAnswer(ignored -> {
            if (connects.incrementAndGet() == 1) {
                // A foreground wake arrives while the old attempt is being retired.
                return Flowable.never().doOnCancel(() -> current.get().ensureConnected());
            }
            live.set(true);
            return Flowable.just(StompClient.State.Open.INSTANCE).concatWith(Flowable.never());
        });

        TokenStore store = mock(TokenStore.class);
        when(store.getHasValidRefresh()).thenReturn(tokens);
        when(store.readTokens()).thenReturn(
                Maybe.just(new Tokens("access", Long.MAX_VALUE, "refresh")));

        NetworkMonitor monitor = mock(NetworkMonitor.class);
        when(monitor.getIsOnline()).thenReturn(Flowable.just(false));
        AppForegroundState foreground = () -> Flowable.just(false);
        RealtimeSession session = new RealtimeSession(stomp, store, refresher, new Moshi.Builder().build(),
                new ReconnectPolicy(() -> 0.0), monitor, foreground, scheduler);
        scheduler.triggerActions();
        assertEquals(1, connects.get());

        current.set(session);
        epoch.set(2L);
        session.ensureConnected();
        scheduler.triggerActions();
        assertEquals("epoch advance must clear the stranded attempt gate", 2, connects.get());
        assertTrue("retiring the old attempt must not close its replacement", live.get());
        assertTrue(session.isCurrentlyOpen());
        session.dispose();
    }

    @Test
    public void connectingStateObserverDoesNotBlockSessionEpochAdvance() throws Exception {
        TestScheduler scheduler = new TestScheduler();
        BehaviorProcessor<Boolean> tokensPresent = BehaviorProcessor.createDefault(true);
        AtomicReference<Tokens> storedTokens = new AtomicReference<>(
                new Tokens("account-a", Long.MAX_VALUE, "refresh-a"));
        AtomicInteger tokenReads = new AtomicInteger();
        MaybeSubject<Tokens> firstRead = MaybeSubject.create();
        TokenStore store = mock(TokenStore.class);
        when(store.getHasValidRefresh()).thenReturn(tokensPresent);
        when(store.readTokens()).thenAnswer(ignored -> tokenReads.getAndIncrement() == 0
                ? firstRead
                : Maybe.fromCallable(storedTokens::get));

        TokenRefresher refresher = new TokenRefresher(store, mock(SessionEvents.class), () -> null);
        refresher.onSessionEstablished(1L);

        StompClient stomp = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocket> sockets = new ConcurrentHashMap<>();
        stomp.setTestWebSocketFactoryForTests((listener, attemptId) -> {
            WebSocket socket = mock(WebSocket.class);
            sockets.put(attemptId, socket);
            return socket;
        });
        NetworkMonitor monitor = mock(NetworkMonitor.class);
        when(monitor.getIsOnline()).thenReturn(Flowable.just(false));
        RealtimeSession session = new RealtimeSession(stomp, store, refresher,
                new Moshi.Builder().build(), new ReconnectPolicy(() -> 0.0), monitor,
                () -> Flowable.just(false), scheduler,
                io.reactivex.rxjava3.schedulers.Schedulers.io());

        CountDownLatch connectingStateEntered = new CountDownLatch(1);
        CountDownLatch releaseConnectingState = new CountDownLatch(1);
        AtomicBoolean blockFirstConnectingState = new AtomicBoolean(true);
        AtomicReference<Throwable> observerFailure = new AtomicReference<>();
        Disposable stateObserver = session.getState().subscribe(connectionState -> {
            if (connectionState instanceof StompClient.State.Connecting
                    && blockFirstConnectingState.compareAndSet(true, false)) {
                connectingStateEntered.countDown();
                try {
                    if (!releaseConnectingState.await(5L, TimeUnit.SECONDS)) {
                        observerFailure.set(new AssertionError("test did not release state observer"));
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    observerFailure.set(interrupted);
                }
            }
        });

        AtomicReference<Throwable> tokenReadFailure = new AtomicReference<>();
        Thread tokenRead = new Thread(() -> {
            try {
                firstRead.onSuccess(new Tokens("account-a", Long.MAX_VALUE, "refresh-a"));
            } catch (Throwable failure) {
                tokenReadFailure.set(failure);
            }
        });
        tokenRead.start();
        boolean connectingStateObserved = connectingStateEntered.await(5L, TimeUnit.SECONDS);
        if (!connectingStateObserved) {
            releaseConnectingState.countDown();
            tokenRead.join(TimeUnit.SECONDS.toMillis(5L));
        }

        CountDownLatch epochAdvanceStarted = new CountDownLatch(1);
        CountDownLatch epochAdvanceFinished = new CountDownLatch(1);
        storedTokens.set(new Tokens("account-b", Long.MAX_VALUE, "refresh-b"));
        Thread epochAdvance = new Thread(() -> {
            epochAdvanceStarted.countDown();
            refresher.onSessionEstablished(2L);
            epochAdvanceFinished.countDown();
        });
        epochAdvance.start();
        boolean advanceStarted = epochAdvanceStarted.await(5L, TimeUnit.SECONDS);
        // The state observer is still parked here. Finishing within the timeout proves the epoch
        // advance did not wait for it, without depending on thread scheduling states.
        boolean epochAdvanceFinishedWhileObserverBlocked = advanceStarted
                && epochAdvanceFinished.await(5L, TimeUnit.SECONDS);
        boolean oldEpochCurrentDuringPublication = refresher.isSessionCurrent(1L);

        releaseConnectingState.countDown();
        tokenRead.join(TimeUnit.SECONDS.toMillis(5L));
        epochAdvance.join(TimeUnit.SECONDS.toMillis(5L));
        assertFalse("token read publication should finish", tokenRead.isAlive());
        assertFalse("epoch advance should finish", epochAdvance.isAlive());
        assertTrue("Connecting state should reach the observer", connectingStateObserved);
        assertTrue("session epoch advancement must not wait for a state observer",
                epochAdvanceFinishedWhileObserverBlocked);
        assertFalse("epoch should advance before the blocked observer is released",
                oldEpochCurrentDuringPublication);
        assertNull(observerFailure.get());
        assertNull(tokenReadFailure.get());
        assertEquals(0L, epochAdvanceFinished.getCount());
        assertFalse(refresher.isSessionCurrent(1L));

        stateObserver.dispose();
        session.dispose();
    }
}
