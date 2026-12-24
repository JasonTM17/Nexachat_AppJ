package com.nexachat.call.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallEvent;
import com.nexachat.call.model.CallState;
import com.nexachat.call.repository.CallRepository;
public final class CallManagerRoamingTest {
    private ManualScheduler scheduler;
    private FakeSignaling signaling;
    private FakeMediaEngine media;
    private FakePeerNameResolver peerNames;
    private long nowMs;
    private CallManager manager;

    @Before
    public void setUp() {
        scheduler = new ManualScheduler(() -> nowMs, millis -> nowMs += millis);
        signaling = new FakeSignaling();
        media = new FakeMediaEngine();
        peerNames = new FakePeerNameResolver();
        nowMs = 1_000L;
        Executor direct = Runnable::run;
        manager = new CallManager(
                signaling,
                () -> CallRepository.Result.success(new IceConfig(Collections.emptyList(), 60)),
                scheduler,
                direct,
                () -> nowMs,
                () -> "call-roam-1",
                50L,
                false,
                peerNames);
        manager.startSignaling();
        manager.attachMediaEngine(media);
        scheduler.runCurrent();
    }

    @After
    public void tearDown() {
        manager.close();
        scheduler.runCurrent();
    }

    private void establishActiveCall() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        signaling.emit(new CallEvent(CallEvent.Type.CALL_ACCEPTED, "CALL_ACCEPTED", "call-roam-1",
                "conversation-1", null, null, null, null, null, null));
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, manager.currentSessionForTest().getState());
    }

    @Test
    public void signalingDisconnectDuringActiveTransitionsToReconnectingNetwork() {
        establishActiveCall();

        signaling.disconnect();
        scheduler.runCurrent();

        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());
        assertTrue(CallManager.isCallInProgress(manager.currentSessionForTest().getState()));
    }

    @Test
    public void iceSendFailureBeforeDisconnectCallbackWaitsForReconnect() {
        establishActiveCall();
        signaling.connected = false;
        CallSignal.IceCandidate candidate = new CallSignal.IceCandidate("audio", 0, "candidate:network-change");
        media.listener.onLocalIce(candidate);
        scheduler.runCurrent();
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());

        signaling.disconnect();
        scheduler.runCurrent();
        signaling.sent.clear();
        signaling.connect();
        scheduler.runCurrent();

        assertEquals(CallState.ACTIVE, manager.currentSessionForTest().getState());
        assertEquals(1, signaling.sent.size());
        assertEquals(candidate, signaling.sent.get(0).getCandidate());
    }

    @Test
    public void reconnectWithinGraceTimerRestoresActiveAndRestartsIce() {
        establishActiveCall();

        signaling.disconnect();
        scheduler.runCurrent();
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());

        // Emit a local ICE candidate while disconnected — should be buffered
        media.listener.onLocalIce(new CallSignal.IceCandidate("audio", 0, "candidate:buffered"));
        scheduler.runCurrent();

        // Advance 5 seconds (within 15s grace timer)
        scheduler.advanceBy(5_000L);
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());

        // Reconnect signaling
        signaling.connect();
        scheduler.runCurrent();

        assertEquals(CallState.ACTIVE, manager.currentSessionForTest().getState());
        assertEquals(1, media.restartIceCount);

        // Verify buffered candidate was flushed
        boolean foundBuffered = false;
        for (CallSignal sig : signaling.sent) {
            if (sig.getType() == CallSignal.Type.ICE
                    && sig.getCandidate() != null
                    && "candidate:buffered".equals(sig.getCandidate().getCandidate())) {
                foundBuffered = true;
                break;
            }
        }
        assertTrue("Buffered ICE candidate should be sent upon reconnect", foundBuffered);
    }

    @Test
    public void establishedAnswererSurvivesDelayedSignalingReconnectWithoutStartingAnOffer() {
        // Callee role: accept an incoming call to ACTIVE, then roam. Only the
        // original offerer may restart ICE — if both peers fire offers after a
        // correlated reconnect, the glare teardown kills a healthy call.
        signaling.emit(new CallEvent(CallEvent.Type.CALL_INVITE, "CALL_INVITE", "call-roam-1",
                "conversation-1", "peer-1", null, null, null, null, null));
        scheduler.runCurrent();
        manager.accept("call-roam-1");
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, manager.currentSessionForTest().getState());

        signaling.disconnect();
        scheduler.runCurrent();
        // The Samsung/AVD trace reopened the answerer's socket 19.1s after losing signaling.
        scheduler.advanceBy(20_000L);
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());
        signaling.connect();
        scheduler.runCurrent();

        assertEquals(CallState.ACTIVE, manager.currentSessionForTest().getState());
        assertEquals("call-roam-1", manager.currentSessionForTest().getCallId());
        assertEquals(0, media.restartIceCount);
    }

    @Test
    public void signalingDropDuringConnectingResumesInitialNegotiation() {
        // ICE is still being set up in CONNECTING and the engine has its own
        // 35s connect timeout — a brief STOMP blip must not kill the call.
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        signaling.emit(new CallEvent(CallEvent.Type.CALL_ACCEPTED, "CALL_ACCEPTED", "call-roam-1",
                "conversation-1", null, null, null, null, null, null));
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, manager.currentSessionForTest().getState());

        signaling.disconnect();
        scheduler.runCurrent();
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());

        scheduler.advanceBy(5_000L);
        signaling.connect();
        scheduler.runCurrent();

        // Resume into CONNECTING (not ACTIVE — media never connected), no ICE
        // restart: the initial negotiation is still in flight.
        assertEquals(CallState.CONNECTING, manager.currentSessionForTest().getState());
        assertEquals(0, media.restartIceCount);

        // And the media path can still complete afterwards.
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, manager.currentSessionForTest().getState());
    }

    @Test
    public void iceConfigStrandedByReconnectBlipIsRedrivenOnResume() {
        // The ICE-config REST load runs independently of the signaling transport.
        // If it completes during a reconnect blip, finishMediaStart discards the
        // result — unless media start is re-driven on resume, the call hangs in
        // CONNECTING forever with no engine and no timeout.
        java.util.concurrent.Executor io = task -> ioQueue.add(task);
        ioQueue.clear();
        manager.close();
        scheduler.runCurrent();
        manager = new CallManager(
                signaling,
                () -> CallRepository.Result.success(new IceConfig(Collections.emptyList(), 60)),
                scheduler,
                io,
                () -> nowMs,
                () -> "call-roam-1",
                50L,
                false,
                peerNames);
        manager.startSignaling();
        manager.attachMediaEngine(media);

        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        signaling.emit(new CallEvent(CallEvent.Type.CALL_ACCEPTED, "CALL_ACCEPTED", "call-roam-1",
                "conversation-1", null, null, null, null, null, null));
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, manager.currentSessionForTest().getState());
        assertEquals("config load must be in flight", 1, ioQueue.size());

        // Signaling drops while the REST load is still in flight.
        signaling.disconnect();
        scheduler.runCurrent();
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());

        // The load completes during the blip — its result is discarded.
        drainIo();
        scheduler.runCurrent();
        assertEquals(0, media.startCount);

        // Transport returns: media start must be re-driven, not stranded.
        signaling.connect();
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, manager.currentSessionForTest().getState());
        assertEquals("media start must be re-driven on resume", 1, ioQueue.size());

        drainIo();
        scheduler.runCurrent();
        assertEquals(1, media.startCount);
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, manager.currentSessionForTest().getState());
    }

    @Test
    public void mediaConnectedDuringBlipResumesStraightToActive() {
        // Media runs P2P and can finish ICE setup while signaling is down. The
        // connected callback must be remembered, or the resume lands in CONNECTING
        // with nothing left to fire it — the call hangs despite live media.
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        signaling.emit(new CallEvent(CallEvent.Type.CALL_ACCEPTED, "CALL_ACCEPTED", "call-roam-1",
                "conversation-1", null, null, null, null, null, null));
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, manager.currentSessionForTest().getState());
        assertEquals(1, media.startCount);

        signaling.disconnect();
        scheduler.runCurrent();
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());

        // ICE connects during the blip — too early to celebrate, but remember it.
        media.listener.onConnected();
        scheduler.runCurrent();

        scheduler.advanceBy(5_000L);
        signaling.connect();
        scheduler.runCurrent();

        assertEquals(CallState.ACTIVE, manager.currentSessionForTest().getState());
        assertEquals("fresh ICE must not be restarted", 0, media.restartIceCount);
    }

    private final java.util.List<Runnable> ioQueue = new ArrayList<>();

    private void drainIo() {
        while (!ioQueue.isEmpty()) {
            java.util.List<Runnable> batch = new ArrayList<>(ioQueue);
            ioQueue.clear();
            for (Runnable task : batch) task.run();
        }
    }

    @Test
    public void connectingSignalingGraceRemainsFifteenSeconds() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        signaling.emit(new CallEvent(CallEvent.Type.CALL_ACCEPTED, "CALL_ACCEPTED", "call-roam-1",
                "conversation-1", null, null, null, null, null, null));
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, manager.currentSessionForTest().getState());
        signaling.disconnect();
        scheduler.runCurrent();
        scheduler.advanceBy(14_999L);
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());
        scheduler.advanceBy(1L);
        assertEquals(CallState.ENDED, manager.currentSessionForTest().getState());
        assertEquals(CallEndReason.FAILED, manager.currentSessionForTest().getEndReason());
    }

    @Test
    public void activeSignalingGraceExpiresOnceAfterThirtySeconds() {
        establishActiveCall();

        signaling.disconnect();
        scheduler.runCurrent();
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());

        scheduler.advanceBy(20_000L);
        signaling.disconnect();
        scheduler.runCurrent();
        scheduler.advanceBy(9_999L);
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());
        scheduler.advanceBy(1L);

        assertEquals(CallState.ENDED, manager.currentSessionForTest().getState());
        assertEquals(CallEndReason.FAILED, manager.currentSessionForTest().getEndReason());
    }

    @Test
    public void remoteMediaDuringReconnectingIsBufferedAndDeliveredOnReconnect() {
        establishActiveCall();

        signaling.disconnect();
        scheduler.runCurrent();
        assertEquals(CallState.RECONNECTING_NETWORK, manager.currentSessionForTest().getState());

        signaling.emit(new CallEvent(CallEvent.Type.CALL_ICE, "CALL_ICE", "call-roam-1",
                "conversation-1", null, null,
                new CallSignal(CallSignal.Type.ICE, "call-roam-1", null,
                        new CallSignal.IceCandidate("audio", 0, "candidate:remote")),
                null, null, null));
        scheduler.runCurrent();
        assertTrue("roaming must buffer remote media, not drop it", media.remoteIce.isEmpty());

        signaling.connect();
        scheduler.runCurrent();

        assertEquals(CallState.ACTIVE, manager.currentSessionForTest().getState());
        assertEquals(1, media.remoteIce.size());
        assertEquals("candidate:remote", media.remoteIce.get(0).getCandidate());
    }

    @Test
    public void hydrateIncomingCallTransitionsToIncomingRingingOnInvite() {
        manager.hydrateIncomingCall("call-push-1", "conv-push-1", "peer-push-1", "Push Peer", nowMs);
        scheduler.runCurrent();

        assertEquals(CallState.PENDING_INCOMING, manager.currentSessionForTest().getState());
        assertEquals("call-push-1", manager.currentSessionForTest().getCallId());

        // STOMP INVITE arrives
        signaling.emit(new CallEvent(CallEvent.Type.CALL_INVITE, "CALL_INVITE", "call-push-1",
                "conv-push-1", "peer-push-1", null, null, null, null, null));
        scheduler.runCurrent();

        assertEquals(CallState.INCOMING_RINGING, manager.currentSessionForTest().getState());
    }

    @Test
    public void hydrateIncomingCallGraceTimerExpiresMissesCall() {
        manager.hydrateIncomingCall("call-push-2", "conv-push-2", "peer-push-2", "Push Peer", nowMs);
        scheduler.runCurrent();

        assertEquals(CallState.PENDING_INCOMING, manager.currentSessionForTest().getState());

        // Advance 16 seconds without STOMP INVITE
        scheduler.advanceBy(16_000L);

        assertEquals(CallState.ENDED, manager.currentSessionForTest().getState());
        assertEquals(CallEndReason.MISSED, manager.currentSessionForTest().getEndReason());
    }

    private interface Clock {
        long now();
    }

    private interface TimeAdvancer {
        void advanceBy(long millis);
    }

    private static final class ManualScheduler implements CallManager.Scheduler {
        private final List<Runnable> immediate = new ArrayList<>();
        private final List<Scheduled> scheduled = new ArrayList<>();
        private final Clock clock;
        private final TimeAdvancer timeAdvancer;

        public ManualScheduler(Clock clock, TimeAdvancer timeAdvancer) {
            this.clock = clock;
            this.timeAdvancer = timeAdvancer;
        }

        @Override
        public void execute(Runnable task) {
            immediate.add(task);
        }

        @Override
        public CallManager.Cancellable schedule(Runnable task, long delayMs) {
            Scheduled entry = new Scheduled(task, clock.now() + delayMs);
            scheduled.add(entry);
            return () -> entry.cancelled = true;
        }

        public void runCurrent() {
            while (!immediate.isEmpty()) {
                List<Runnable> batch = new ArrayList<>(immediate);
                immediate.clear();
                for (Runnable task : batch) task.run();
            }
        }

        public void advanceBy(long millis) {
            timeAdvancer.advanceBy(millis);
            for (Scheduled entry : scheduled) {
                if (!entry.cancelled && entry.dueAt <= clock.now()) {
                    entry.cancelled = true;
                    immediate.add(entry.task);
                }
            }
            runCurrent();
        }

        private static final class Scheduled {
            public final Runnable task;
            public final long dueAt;
            public boolean cancelled;

            public Scheduled(Runnable task, long dueAt) {
                this.task = task;
                this.dueAt = dueAt;
            }
        }
    }

    private static final class FakeSignaling implements CallSignalingClient {
        public CallSignalingClient.Listener listener;
        public final List<CallSignal> sent = new ArrayList<>();
        public boolean connected = true;

        @Override
        public void start(Listener listener) {
            this.listener = listener;
        }

        @Override
        public void stop() { }

        @Override
        public boolean send(String conversationId, CallSignal signal) {
            sent.add(signal);
            return connected;
        }

        @Override
        public boolean isConnected() {
            return connected;
        }

        public void emit(CallEvent event) {
            listener.onEvent(event);
        }

        public void disconnect() {
            connected = false;
            listener.onDisconnected();
        }

        public void connect() {
            connected = true;
            listener.onConnected();
        }
    }

    private static final class FakePeerNameResolver implements CallPeerNameResolver {
        @Override
        public String unknownCallerDisplayName() {
            return "Unknown caller";
        }

        @Override
        public void resolve(String conversationId, String peerUserId, Callback callback) {
            callback.onResolved("Peer");
        }
    }

    private static final class FakeMediaEngine implements CallMediaEngine {
        public int restartIceCount;
        public int startCount;
        public final List<CallSignal.IceCandidate> remoteIce = new ArrayList<>();
        public Listener listener;

        @Override
        public void start(boolean isCaller, IceConfig config, Listener listener) {
            this.listener = listener;
            startCount++;
        }

        @Override
        public void restartIce() {
            restartIceCount++;
        }

        @Override
        public void onRemoteSdp(CallSignal.Sdp sdp) { }

        @Override
        public void onRemoteIce(CallSignal.IceCandidate candidate) {
            remoteIce.add(candidate);
        }

        @Override
        public void setMuted(boolean muted) { }

        @Override
        public void setSpeaker(boolean speakerOn) { }

        @Override
        public void stop() { }
    }
}
