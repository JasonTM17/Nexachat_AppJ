package com.nexachat.core.network.stomp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.MaybeSubject;
import io.reactivex.rxjava3.subscribers.TestSubscriber;
import io.reactivex.rxjava3.subscribers.TestSubscriber;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
/** CONNECT bearer selection and attempt-generation suppression. */
public final class StompClientBearerAttemptTest {

    @Before
    public void trampolineIo() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
    }

    @After
    public void resetPlugins() {
        RxJavaPlugins.reset();
    }

    @Test
    public void explicitBearerIsObservedWithoutReadingStore() {
        TokenStore store = mock(TokenStore.class);
        when(store.readTokens()).thenReturn(Maybe.error(new AssertionError("store read")));
        StompClient client = new StompClient(new OkHttpClient(), store);
        AtomicReference<String> observed = new AtomicReference<>();
        client.setConnectBearerObserverForTests(observed::set);
        client.connect("attempt-bearer")
                .test()
                .assertValueCount(1)
                .assertValueAt(0, StompClient.State.Connecting.INSTANCE);
        assertEquals("attempt-bearer", observed.get());
    }

    @Test
    public void gatewayHandshakeFailureIsMarkedAsServerWakeRetryable() {
        TokenStore store = mock(TokenStore.class);
        StompClient client = new StompClient(new OkHttpClient(), store);
        AtomicReference<WebSocketListener> listenerRef = new AtomicReference<>();
        WebSocket socket = mock(WebSocket.class);
        client.setTestListenerCapture((listener, attemptId) -> listenerRef.set(listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> socket);
        TestSubscriber<StompClient.State> attempt = client.connect("access").test();
        Response response = mock(Response.class);
        when(response.code()).thenReturn(503);

        listenerRef.get().onFailure(socket, new IOException("gateway"), response);

        attempt.assertValueCount(2);
        assertTrue(attempt.values().get(1) instanceof StompClient.State.Failed failed
                && failed.isWakeRetryable() && !failed.isAuth());
        attempt.assertComplete();
    }

    @Test
    public void websocketSocketTimeoutIsMarkedAsServerWakeRetryable() {
        TokenStore store = mock(TokenStore.class);
        StompClient client = new StompClient(new OkHttpClient(), store);
        AtomicReference<WebSocketListener> listenerRef = new AtomicReference<>();
        WebSocket socket = mock(WebSocket.class);
        client.setTestListenerCapture((listener, attemptId) -> listenerRef.set(listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> socket);
        TestSubscriber<StompClient.State> attempt = client.connect("access").test();

        listenerRef.get().onFailure(socket, new SocketTimeoutException("read timed out"), null);

        attempt.assertValueCount(2);
        assertTrue(attempt.values().get(1) instanceof StompClient.State.Failed failed
                && failed.isWakeRetryable());
        attempt.assertComplete();
    }

    @Test
    public void networkLossRejectsSendsBeforeTheSocketFailureCallback() {
        TokenStore store = mock(TokenStore.class);
        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        WebSocket lostSocket = mock(WebSocket.class);
        WebSocket replacementSocket = mock(WebSocket.class);
        when(lostSocket.send(anyString())).thenReturn(true);
        when(replacementSocket.send(anyString())).thenReturn(true);
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) ->
                attemptId == 1L ? lostSocket : replacementSocket);

        String connected = StompCodec.encode(new StompFrame(StompCommand.CONNECTED));
        TestSubscriber<StompClient.State> first = client.connect("first").test();
        WebSocketListener lostListener = listeners.get(1L);
        lostListener.onOpen(lostSocket, mock(Response.class));
        lostListener.onMessage(lostSocket, connected);
        assertTrue(client.isOpen());
        clearInvocations(lostSocket);

        try {
            client.cancelOnNetworkLoss();
            verify(lostSocket).cancel();
            assertFalse(client.send("/app/calls/test/signal", "{}"));
            verify(lostSocket, never()).send(anyString());

            lostListener.onMessage(lostSocket, connected);
            first.assertValueCount(2);
            assertFalse(client.isOpen());

            TestSubscriber<StompClient.State> replacement = client.connect("second").test();
            try {
                WebSocketListener replacementListener = listeners.get(2L);
                replacementListener.onOpen(replacementSocket, mock(Response.class));
                replacementListener.onMessage(replacementSocket, connected);
                lostListener.onFailure(lostSocket, new IOException("late cancellation"), null);
                replacement.assertValueCount(2);
                assertTrue(client.isOpen());
                assertTrue(client.send("/app/calls/test/signal", "{}"));
            } finally {
                replacement.cancel();
            }
        } finally {
            first.cancel();
        }
    }

    @Test
    public void networkLossWaitsForAConcurrentEnqueue() throws Exception {
        StompClient client = new StompClient(new OkHttpClient(), mock(TokenStore.class));
        AtomicReference<WebSocketListener> listener = new AtomicReference<>();
        WebSocket socket = mock(WebSocket.class);
        CountDownLatch enqueueStarted = new CountDownLatch(1);
        CountDownLatch releaseEnqueue = new CountDownLatch(1);
        when(socket.send(anyString())).thenAnswer(invocation -> {
            enqueueStarted.countDown();
            if (!releaseEnqueue.await(5L, TimeUnit.SECONDS)) {
                throw new AssertionError("the test did not release the enqueue");
            }
            return true;
        });
        client.setTestListenerCapture((callback, attemptId) -> listener.set(callback));
        client.setTestWebSocketFactoryForTests((callback, attemptId) -> socket);
        TestSubscriber<StompClient.State> attempt = client.connect("access").test();
        listener.get().onMessage(socket, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));

        FutureTask<Boolean> send = new FutureTask<>(() -> client.send("/app/calls/test/signal", "{}"));
        FutureTask<Void> cancel = new FutureTask<>(client::cancelOnNetworkLoss, null);
        Thread sender = new Thread(send);
        Thread networkLoss = new Thread(cancel);

        try {
            sender.start();
            assertTrue(enqueueStarted.await(5L, TimeUnit.SECONDS));
            networkLoss.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4L);
            while (!cancel.isDone() && networkLoss.getState() != Thread.State.BLOCKED
                    && System.nanoTime() < deadline) {
                Thread.sleep(1L);
            }
            assertEquals("cancel must wait for the already-started send", Thread.State.BLOCKED, networkLoss.getState());
            verify(socket, never()).cancel();
            releaseEnqueue.countDown();
            assertTrue(send.get(5L, TimeUnit.SECONDS));
            cancel.get(5L, TimeUnit.SECONDS);
            verify(socket).cancel();
            assertFalse(client.send("/app/calls/test/signal", "{}"));
        } finally {
            releaseEnqueue.countDown();
            sender.join(TimeUnit.SECONDS.toMillis(5L));
            networkLoss.join(TimeUnit.SECONDS.toMillis(5L));
            attempt.cancel();
        }
    }

    @Test
    public void supersededAttemptDoesNotPublishInboundFrames() {
        TokenStore store = mock(TokenStore.class);
        when(store.readTokens()).thenReturn(Maybe.just(new Tokens("first", Long.MAX_VALUE, "r")));
        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        client.connect("first").test().assertValueAt(0, StompClient.State.Connecting.INSTANCE);
        WebSocketListener stale = listeners.get(1L);
        client.connect("second").test().assertValueAt(0, StompClient.State.Connecting.INSTANCE);

        TestSubscriber<StompFrame> inbound = client.getFrames().test();
        String staleMessage = StompCodec.encode(new StompFrame(StompCommand.MESSAGE));
        WebSocket socket = mock(WebSocket.class);
        stale.onMessage(socket, staleMessage);
        inbound.assertNoValues();

        String staleError = StompCodec.encode(
                new StompFrame(StompCommand.ERROR, Map.of(), "stale"));
        stale.onMessage(socket, staleError);
        inbound.assertNoValues();
    }

    @Test
    public void supersededAttemptCloseDoesNotPublishTerminalState() {
        TokenStore store = mock(TokenStore.class);
        when(store.readTokens()).thenReturn(Maybe.just(new Tokens("first", Long.MAX_VALUE, "r")));
        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        io.reactivex.rxjava3.subscribers.TestSubscriber<StompClient.State> firstAttempt =
                client.connect("first").test();
        WebSocketListener stale = listeners.get(1L);
        client.connect("second").test().assertNoErrors();

        WebSocket socket = mock(WebSocket.class);
        stale.onClosed(socket, 1000, "stale");
        firstAttempt.assertValueAt(0, StompClient.State.Connecting.INSTANCE);
        firstAttempt.assertNoErrors();
        assertFalse(client.isOpen());
    }

    @Test
    public void disposedAttemptIgnoresLateListenerCallbacksWithoutReplacementAttempt() {
        TokenStore store = mock(TokenStore.class);
        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        Map<Long, WebSocket> sockets = new ConcurrentHashMap<>();
        List<String> sentFrames = new ArrayList<>();
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> {
            WebSocket socket = mock(WebSocket.class);
            when(socket.send(anyString())).thenAnswer(invocation -> {
                sentFrames.add(invocation.getArgument(0));
                return true;
            });
            sockets.put(attemptId, socket);
            return socket;
        });
        TestSubscriber<StompClient.State> attempt = client.connect("account-a").test();
        WebSocketListener listener = listeners.get(1L);
        WebSocket socket = sockets.get(1L);
        attempt.cancel();
        sentFrames.clear();
        clearInvocations(socket);

        TestSubscriber<StompFrame> inbound = client.getFrames().test();
        listener.onOpen(socket, mock(Response.class));
        listener.onMessage(socket, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));
        boolean openedAfterDispose = client.isOpen();
        listener.onMessage(socket, StompCodec.encode(new StompFrame(
                StompCommand.MESSAGE, Map.of("destination", "/user/queue/inbox"), "{}")));
        listener.onMessage(socket, StompCodec.encode(
                new StompFrame(StompCommand.ERROR, Map.of(), "late error")));
        listener.onClosing(socket, 1000, "late closing");
        listener.onClosed(socket, 1000, "late closed");
        listener.onFailure(socket, new IOException("late failure"), null);

        inbound.assertNoValues();
        assertFalse("late CONNECTED must not change open state", openedAfterDispose);
        assertFalse(client.isOpen());
        attempt.assertValueCount(1);
        assertTrue("no frame, including CONNECT, may be sent after disposal", sentFrames.isEmpty());
        verify(socket, never()).send(anyString());
        verify(socket, never()).close(anyInt(), anyString());
    }

    @Test
    public void changedSessionEpochRejectsListenerBeforeAttemptDisposal() {
        TokenStore store = mock(TokenStore.class);
        TokenRefresher refresher = new TokenRefresher(
                store, mock(SessionEvents.class), () -> null);
        refresher.onSessionEstablished(1L);

        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        Map<Long, WebSocket> sockets = new ConcurrentHashMap<>();
        List<String> sentFrames = new ArrayList<>();
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> {
            WebSocket socket = mock(WebSocket.class);
            when(socket.send(anyString())).thenAnswer(invocation -> {
                sentFrames.add(invocation.getArgument(0));
                return true;
            });
            sockets.put(attemptId, socket);
            return socket;
        });

        TestSubscriber<StompClient.State> attempt = client.connect(
                "account-a", action -> refresher.runIfSessionCurrent(1L, action)).test();
        TestSubscriber<StompFrame> inbound = client.getFrames().test();
        refresher.onSessionEstablished(2L);

        WebSocket socket = sockets.get(1L);
        WebSocketListener listener = listeners.get(1L);
        listener.onOpen(socket, mock(Response.class));
        listener.onMessage(socket, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));
        listener.onMessage(socket, StompCodec.encode(new StompFrame(
                StompCommand.MESSAGE, Map.of("destination", "/user/queue/inbox"), "late")));

        inbound.assertNoValues();
        assertFalse("a prior epoch's CONNECTED callback must not open the socket", client.isOpen());
        assertTrue("a prior epoch's onOpen callback must not send CONNECT", sentFrames.isEmpty());
        attempt.assertValueCount(1);
        attempt.cancel();
    }

    @Test
    public void sessionEpochAdvanceWaitsForInFlightSocketCallback() throws Exception {
        TokenStore store = mock(TokenStore.class);
        TokenRefresher refresher = new TokenRefresher(
                store, mock(SessionEvents.class), () -> null);
        refresher.onSessionEstablished(1L);

        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        Map<Long, WebSocket> sockets = new ConcurrentHashMap<>();
        List<String> sentFrames = new ArrayList<>();
        CountDownLatch connectSendStarted = new CountDownLatch(1);
        CountDownLatch releaseConnectSend = new CountDownLatch(1);
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> {
            WebSocket socket = mock(WebSocket.class);
            when(socket.send(anyString())).thenAnswer(invocation -> {
                sentFrames.add(invocation.getArgument(0));
                connectSendStarted.countDown();
                if (!releaseConnectSend.await(5L, TimeUnit.SECONDS)) {
                    throw new AssertionError("test did not release the CONNECT send");
                }
                return true;
            });
            sockets.put(attemptId, socket);
            return socket;
        });

        TestSubscriber<StompClient.State> attempt = client.connect(
                "account-a", action -> refresher.runIfSessionCurrent(1L, action)).test();
        TestSubscriber<StompFrame> inbound = client.getFrames().test();
        WebSocket socket = sockets.get(1L);
        WebSocketListener listener = listeners.get(1L);
        AtomicReference<Throwable> callbackFailure = new AtomicReference<>();
        Thread callback = new Thread(() -> {
            try {
                listener.onOpen(socket, mock(Response.class));
            } catch (Throwable failure) {
                callbackFailure.set(failure);
            }
        });
        callback.start();
        assertTrue(connectSendStarted.await(5L, TimeUnit.SECONDS));

        CountDownLatch epochAdvanceStarted = new CountDownLatch(1);
        CountDownLatch epochAdvanceFinished = new CountDownLatch(1);
        Thread epochAdvance = new Thread(() -> {
            epochAdvanceStarted.countDown();
            refresher.onSessionEstablished(2L);
            epochAdvanceFinished.countDown();
        });
        epochAdvance.start();
        assertTrue(epochAdvanceStarted.await(5L, TimeUnit.SECONDS));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5L);
        while (epochAdvance.isAlive() && epochAdvance.getState() != Thread.State.BLOCKED
                && System.nanoTime() < deadline) {
            Thread.yield();
        }
        boolean epochAdvanceBlocked = epochAdvance.getState() == Thread.State.BLOCKED;
        boolean oldEpochCurrentDuringCallback = refresher.isSessionCurrent(1L);

        releaseConnectSend.countDown();
        callback.join(TimeUnit.SECONDS.toMillis(5L));
        epochAdvance.join(TimeUnit.SECONDS.toMillis(5L));
        assertFalse("socket callback should finish", callback.isAlive());
        assertFalse("epoch advance should finish", epochAdvance.isAlive());
        assertTrue("epoch advancement must wait for the guarded callback", epochAdvanceBlocked);
        assertTrue(oldEpochCurrentDuringCallback);
        assertNull(callbackFailure.get());
        assertEquals(0L, epochAdvanceFinished.getCount());
        assertFalse(refresher.isSessionCurrent(1L));

        listener.onOpen(socket, mock(Response.class));
        listener.onMessage(socket, StompCodec.encode(new StompFrame(
                StompCommand.MESSAGE, Map.of("destination", "/user/queue/inbox"), "late")));
        assertEquals("the only send happened before the epoch changed", 1, sentFrames.size());
        inbound.assertNoValues();
        assertFalse(client.isOpen());
        attempt.cancel();
    }

    @Test
    public void lateDisposedSetupCleanupCannotClearReplacementSocket() throws Exception {
        TokenStore store = mock(TokenStore.class);
        TokenRefresher refresher = new TokenRefresher(
                store, mock(SessionEvents.class), () -> null);
        refresher.onSessionEstablished(1L);

        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        Map<Long, WebSocket> sockets = new ConcurrentHashMap<>();
        Map<Long, List<String>> sentFrames = new ConcurrentHashMap<>();
        CountDownLatch firstFactoryEntered = new CountDownLatch(1);
        CountDownLatch releaseFirstFactory = new CountDownLatch(1);
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> {
            WebSocket socket = mock(WebSocket.class);
            List<String> attemptFrames = new CopyOnWriteArrayList<>();
            sentFrames.put(attemptId, attemptFrames);
            when(socket.send(anyString())).thenAnswer(invocation -> {
                attemptFrames.add(invocation.getArgument(0));
                return true;
            });
            sockets.put(attemptId, socket);
            if (attemptId == 1L) {
                firstFactoryEntered.countDown();
                try {
                    if (!releaseFirstFactory.await(5L, TimeUnit.SECONDS)) {
                        throw new AssertionError("test did not release the first socket factory");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("first socket factory was interrupted", interrupted);
                }
            }
            return socket;
        });

        TestSubscriber<StompClient.State> firstAttempt = new TestSubscriber<>();
        AtomicReference<Throwable> setupFailure = new AtomicReference<>();
        Thread firstSetup = new Thread(() -> {
            try {
                client.connect("account-a",
                        action -> refresher.runIfSessionCurrent(1L, action)).subscribe(firstAttempt);
            } catch (Throwable failure) {
                setupFailure.set(failure);
            }
        });
        firstSetup.start();
        boolean firstFactoryStarted = firstFactoryEntered.await(5L, TimeUnit.SECONDS);
        if (!firstFactoryStarted) {
            releaseFirstFactory.countDown();
            firstSetup.join(TimeUnit.SECONDS.toMillis(5L));
        }
        assertTrue(firstFactoryStarted);

        firstAttempt.cancel();
        refresher.onSessionEstablished(2L);
        TestSubscriber<StompClient.State> secondAttempt = client.connect(
                "account-b", action -> refresher.runIfSessionCurrent(2L, action)).test();
        WebSocket socketB = sockets.get(2L);
        WebSocketListener listenerB = listeners.get(2L);
        assertNotNull(socketB);
        assertNotNull(listenerB);
        listenerB.onOpen(socketB, mock(Response.class));
        listenerB.onMessage(socketB, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));
        assertTrue("replacement socket must open", client.isOpen());
        assertTrue(client.send("before-cleanup", "{}"));

        releaseFirstFactory.countDown();
        firstSetup.join(TimeUnit.SECONDS.toMillis(5L));
        assertFalse("retired setup should finish", firstSetup.isAlive());
        assertNull(setupFailure.get());
        assertTrue("late account A cleanup must not clear account B open state", client.isOpen());
        int secondSocketFramesBefore = sentFrames.get(2L).size();
        assertTrue("late account A cleanup must not clear account B socket",
                client.send("after-cleanup", "{}"));
        assertEquals(secondSocketFramesBefore + 1, sentFrames.get(2L).size());
        assertTrue("retired account A must never CONNECT", sentFrames.get(1L).isEmpty());
        verify(sockets.get(1L)).cancel();

        secondAttempt.cancel();
    }

    @Test
    public void outboundFramesAreRejectedUntilStompSessionOpens() {
        TokenStore store = mock(TokenStore.class);
        StompClient client = new StompClient(new OkHttpClient(), store);
        AtomicReference<WebSocketListener> listenerRef = new AtomicReference<>();
        List<String> sentFrames = new ArrayList<>();
        WebSocket socket = mock(WebSocket.class);
        when(socket.send(anyString())).thenAnswer(invocation -> {
            sentFrames.add(invocation.getArgument(0));
            return true;
        });
        client.setTestListenerCapture((listener, attemptId) -> listenerRef.set(listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> socket);
        client.connect("access").test().assertNoErrors();
        listenerRef.get().onOpen(socket, mock(Response.class));
        sentFrames.clear();

        assertFalse(client.send("/app/x", "{}"));
        assertFalse(client.isOpen());
        assertTrue("a SEND must never reach the wire before CONNECTED", sentFrames.isEmpty());

        listenerRef.get().onMessage(socket, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));

        assertTrue(client.isOpen());
        assertTrue(client.send("/app/x", "{}"));
        assertEquals(1, sentFrames.size());
    }

    @Test
    public void sendIsRejectedAcrossAttemptHandoff() {
        TokenStore store = mock(TokenStore.class);
        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        Map<Long, WebSocket> sockets = new ConcurrentHashMap<>();
        Map<Long, List<String>> sentFrames = new ConcurrentHashMap<>();
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> {
            WebSocket socket = mock(WebSocket.class);
            List<String> frames = new CopyOnWriteArrayList<>();
            sentFrames.put(attemptId, frames);
            when(socket.send(anyString())).thenAnswer(invocation -> {
                frames.add(invocation.getArgument(0));
                return true;
            });
            sockets.put(attemptId, socket);
            return socket;
        });
        client.connect("account-a").test().assertNoErrors();
        WebSocket socketA = sockets.get(1L);
        WebSocketListener listenerA = listeners.get(1L);
        listenerA.onOpen(socketA, mock(Response.class));
        listenerA.onMessage(socketA, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));
        assertTrue(client.isOpen());
        assertTrue(client.send("/app/x", "{}"));
        int socketAFramesBefore = sentFrames.get(1L).size();

        client.connect("account-b").test().assertNoErrors();

        assertFalse("the superseded socket must not report open", client.isOpen());
        assertFalse("a SEND must never land on the superseded socket",
                client.send("/app/x", "{}"));
        assertEquals(socketAFramesBefore, sentFrames.get(1L).size());

        WebSocket socketB = sockets.get(2L);
        WebSocketListener listenerB = listeners.get(2L);
        assertNotNull(socketB);
        assertNotNull(listenerB);
        listenerB.onOpen(socketB, mock(Response.class));
        listenerB.onMessage(socketB, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));
        assertTrue(client.isOpen());
        assertTrue(client.send("/app/x", "{}"));
        assertEquals(2, sentFrames.get(2L).size());
    }

    @Test
    public void supersededSocketIsRetiredBeforeTheTokenReadCompletes() {
        TokenStore store = mock(TokenStore.class);
        MaybeSubject<Tokens> tokenRead = MaybeSubject.create();
        when(store.readTokens()).thenReturn(tokenRead);
        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        Map<Long, WebSocket> sockets = new ConcurrentHashMap<>();
        Map<Long, List<String>> sentFrames = new ConcurrentHashMap<>();
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> {
            WebSocket socket = mock(WebSocket.class);
            List<String> frames = new CopyOnWriteArrayList<>();
            sentFrames.put(attemptId, frames);
            when(socket.send(anyString())).thenAnswer(invocation -> {
                frames.add(invocation.getArgument(0));
                return true;
            });
            sockets.put(attemptId, socket);
            return socket;
        });
        client.connect("account-a").test().assertNoErrors();
        WebSocketListener listenerA = listeners.get(1L);
        WebSocket socketA = sockets.get(1L);
        listenerA.onOpen(socketA, mock(Response.class));
        listenerA.onMessage(socketA, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));
        assertTrue(client.isOpen());
        int socketAFramesBefore = sentFrames.get(1L).size();

        client.connect().test().assertValueAt(0, StompClient.State.Connecting.INSTANCE);

        assertFalse("the retired socket must report closed while the token read is pending",
                client.isOpen());
        assertFalse("a SEND must not reach the retired socket while the token read is pending",
                client.send("/app/x", "{}"));
        assertEquals(socketAFramesBefore, sentFrames.get(1L).size());

        tokenRead.onSuccess(new Tokens("account-b", Long.MAX_VALUE, "r"));

        WebSocket socketB = sockets.get(2L);
        WebSocketListener listenerB = listeners.get(2L);
        assertNotNull(socketB);
        assertNotNull(listenerB);
        listenerB.onOpen(socketB, mock(Response.class));
        listenerB.onMessage(socketB, StompCodec.encode(new StompFrame(StompCommand.CONNECTED)));
        assertTrue(client.isOpen());
        assertTrue(client.send("/app/x", "{}"));
        assertEquals(2, sentFrames.get(2L).size());
    }

    @Test
    public void nullBearerFallsBackToTokenStore() {
        TokenStore store = mock(TokenStore.class);
        when(store.readTokens()).thenReturn(Maybe.just(new Tokens("from-store", Long.MAX_VALUE, "r")));
        StompClient client = new StompClient(new OkHttpClient(), store);
        AtomicReference<String> observed = new AtomicReference<>();
        client.setConnectBearerObserverForTests(observed::set);
        client.connect().test().awaitCount(1);
        assertEquals("from-store", observed.get());
    }

    @Test
    public void preConnectedAuthErrorFrameAndPolicyCloseAreClassifiedAsAuthFailures() {
        TokenStore store = mock(TokenStore.class);
        StompClient client = new StompClient(new OkHttpClient(), store);
        Map<Long, WebSocketListener> listeners = new ConcurrentHashMap<>();
        WebSocket socket = mock(WebSocket.class);
        client.setTestListenerCapture((listener, attemptId) -> listeners.put(attemptId, listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> socket);

        TestSubscriber<StompClient.State> attempt1 = client.connect("expired").test();
        WebSocketListener l1 = listeners.get(1L);
        l1.onOpen(socket, mock(Response.class));
        l1.onMessage(socket, StompCodec.encode(new StompFrame(
                StompCommand.ERROR, Map.of("message", "Unauthorized JWT"), "Expired token")));
        attempt1.assertValueCount(2);
        assertTrue(attempt1.values().get(1) instanceof StompClient.State.Failed f1
                && f1.isAuth() && !f1.isWakeRetryable());

        TestSubscriber<StompClient.State> attempt2 = client.connect("expired-2").test();
        WebSocketListener l2 = listeners.get(2L);
        l2.onOpen(socket, mock(Response.class));
        l2.onClosed(socket, 1008, "policy violation");
        attempt2.assertValueCount(2);
        assertTrue(attempt2.values().get(1) instanceof StompClient.State.Failed f2
                && f2.isAuth() && !f2.isWakeRetryable());
    }

    @Test
    public void preConnectedTimeoutAfterWebSocketUpgradeMarksConnectHandshakingTimeoutWithoutWake() {
        TokenStore store = mock(TokenStore.class);
        StompClient client = new StompClient(new OkHttpClient(), store);
        io.reactivex.rxjava3.schedulers.TestScheduler watchdog =
                new io.reactivex.rxjava3.schedulers.TestScheduler();
        client.setWatchdogSchedulerForTests(watchdog);
        AtomicReference<WebSocketListener> listenerRef = new AtomicReference<>();
        WebSocket socket = mock(WebSocket.class);
        client.setTestListenerCapture((listener, attemptId) -> listenerRef.set(listener));
        client.setTestWebSocketFactoryForTests((listener, attemptId) -> socket);

        TestSubscriber<StompClient.State> attempt = client.connect("access").test();
        listenerRef.get().onOpen(socket, mock(Response.class));
        watchdog.advanceTimeBy(StompClient.CONNECT_ACK_TIMEOUT_MS, TimeUnit.MILLISECONDS);

        attempt.assertValueCount(2);
        assertTrue(attempt.values().get(1) instanceof StompClient.State.Failed failed
                && StompClient.REASON_CONNECT_TIMEOUT.equals(failed.getReason())
                && !failed.isWakeRetryable()
                && failed.isConnectHandshakingTimeout());
    }
}
