package com.nexachat.call.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.observers.TestObserver;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallEvent;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallState;
import com.nexachat.call.repository.CallRepository;
public final class CallManagerTest {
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
                () -> "call-1",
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

    @Test
    public void constructorDefersSignalingUntilExplicitStartAndStartIsIdempotent() {
        FakeSignaling freshSignaling = new FakeSignaling();
        CallManager lazy = new CallManager(
                freshSignaling,
                () -> CallRepository.Result.success(new IceConfig(Collections.emptyList(), 60)),
                scheduler,
                Runnable::run,
                () -> nowMs,
                () -> "call-lazy",
                50L,
                false,
                peerNames);
        try {
            assertEquals("constructor must not start signaling", 0, freshSignaling.startCount);
            assertNull(freshSignaling.listener);

            lazy.startSignaling();
            assertEquals("start stays serialized on the call scheduler",
                    0, freshSignaling.startCount);
            scheduler.runCurrent();
            assertEquals(1, freshSignaling.startCount);

            lazy.startSignaling();
            lazy.startSignaling();
            scheduler.runCurrent();
            assertEquals("repeated foreground/start calls must not restart signaling",
                    1, freshSignaling.startCount);
        } finally {
            lazy.close();
            scheduler.runCurrent();
        }
    }

    @Test
    public void callUseStartsSignalingWithoutPriorForegroundStart() {
        FakeSignaling freshSignaling = new FakeSignaling();
        CallManager lazy = new CallManager(
                freshSignaling,
                () -> CallRepository.Result.success(new IceConfig(Collections.emptyList(), 60)),
                scheduler,
                Runnable::run,
                () -> nowMs,
                () -> "call-lazy-use",
                50L,
                false,
                peerNames);
        try {
            lazy.startOutgoing("conversation-1", "peer-1", "Peer");
            scheduler.runCurrent();

            assertEquals(1, freshSignaling.startCount);
            assertEquals(CallState.OUTGOING_RINGING, lazy.currentSessionForTest().getState());
            assertEquals(CallSignal.Type.INVITE, freshSignaling.lastSignal().getType());
        } finally {
            lazy.close();
            scheduler.runCurrent();
        }
    }

    @Test
    public void outgoingCallMovesThroughRingingConnectingActiveAndEnded() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        assertEquals(CallState.OUTGOING_RINGING, session().getState());
        assertEquals(CallSignal.Type.INVITE, signaling.lastSignal().getType());

        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(1, media.startCount);
        assertTrue(media.lastCaller);
        assertTrue(media.remoteSignals.isEmpty());

        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());
        assertEquals(Long.valueOf(nowMs), session().getAnsweredAtMs());

        manager.hangUp();
        scheduler.runCurrent();
        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.COMPLETED, session().getEndReason());
        assertEquals(CallSignal.Type.END, signaling.lastSignal().getType());
        assertEquals(1, media.stopCount);
    }

    @Test
    public void queuedHangupDoesNotAffectNewCallWithDifferentId() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        assertEquals("call-1", manager.currentSessionSnapshot().getCallId());

        signaling.emit(event(CallEvent.Type.CALL_CANCELLED, "call-1", null));
        signaling.emit(invite("new-call", "conversation-2", "peer-2"));
        // A notification action for the old call arrives before the queued events run.
        assertEquals("call-1", manager.currentSessionSnapshot().getCallId());
        manager.hangUp("call-1");
        scheduler.runCurrent();

        assertEquals("new-call", session().getCallId());
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallSignal.Type.INVITE, signaling.lastSignal().getType());
    }

    @Test
    public void matchingIdBoundHangupStillCancelsOutgoingCall() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        manager.hangUp("call-1");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.CANCELLED, session().getEndReason());
        assertEquals(CallSignal.Type.CANCEL, signaling.lastSignal().getType());
        assertEquals("call-1", signaling.lastSignal().getCallId());
    }

    @Test
    public void incomingCallAnsweredOnAnotherDeviceStopsRingingWithoutEcho() {
        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());

        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-in", null));
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.COMPLETED, session().getEndReason());
        assertTrue("server event must not echo a terminal signal", signaling.sent.isEmpty());
    }

    @Test
    public void pushOnlyIncomingCallAnsweredOnAnotherDeviceClearsPendingRing() {
        TestObserver<CallSession> admission = admitPush(
                "call-push-answered", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-push-answered", null));
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.COMPLETED, session().getEndReason());
        assertTrue("server event must not echo a terminal signal", signaling.sent.isEmpty());
    }

    @Test
    public void incomingCallCanBeAcceptedAndRemoteSdpAndIceAreDelivered() {
        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallSession.Direction.INCOMING, session().getDirection());

        manager.accept("call-in");
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallSignal.Type.ACCEPT, signaling.lastSignal().getType());
        assertEquals(1, media.startCount);
        assertFalse(media.lastCaller);

        signaling.emit(remoteSignal(CallSignal.Type.SDP, "call-in"));
        signaling.emit(remoteSignal(CallSignal.Type.ICE, "call-in"));
        scheduler.runCurrent();
        assertEquals(2, media.remoteSignals.size());
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());
    }

    @Test
    public void incomingCallerUsesResolvedLocalDisplayName() {
        peerNames.result = "Alice";

        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();

        assertEquals("Alice", session().getPeerDisplayName());
    }

    @Test
    public void missingIncomingCallerNameUsesLocalizedFallbackInsteadOfPeerId() {
        peerNames.unknownName = "Người gọi không xác định";

        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();

        assertEquals("Người gọi không xác định", session().getPeerDisplayName());
        assertFalse("peer-1".equals(session().getPeerDisplayName()));
    }

    @Test
    public void stalePushTimestampCannotCreateIncomingCallAfterItsRingDeadline() {
        manager.hydrateIncomingCall(
                "call-stale", "conversation-1", "peer-1", "Peer", nowMs - 100L);
        scheduler.runCurrent();

        assertEquals(CallState.IDLE, session().getState());
        assertEquals(0, media.startCount);
    }

    @Test
    public void pushDeadlineMinusOneIsAdmittedAndExpiresAtTheAbsoluteDeadline() {
        long deadline = nowMs + 1L;
        TestObserver<CallSession> admission = admitPush("call-boundary", deadline, () -> true);
        scheduler.runCurrent();

        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());
        scheduler.advanceBy(1L);

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.MISSED, session().getEndReason());
        assertEquals(0, media.startCount);
    }

    @Test
    public void pushAtOrAfterItsDeadlineIsRejected() {
        long deadline = nowMs;
        TestObserver<CallSession> atDeadline = admitPush("call-at-deadline", deadline, () -> true);
        scheduler.runCurrent();
        atDeadline.assertComplete();

        nowMs = deadline + 1L;
        TestObserver<CallSession> afterDeadline = admitPush(
                "call-after-deadline", deadline, () -> true);
        scheduler.runCurrent();
        afterDeadline.assertComplete();
        assertEquals(CallState.IDLE, session().getState());
    }

    @Test
    public void admittedPushCanRebuildItsSelfContainedNotificationPayload() {
        long deadline = nowMs + 20L;
        TestObserver<CallSession> admission = admitPush("call-notification", deadline, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        IncomingCallPushData payload = manager.currentIncomingPushData("call-notification");

        assertEquals("call-notification", payload.getCallId());
        assertEquals("conversation-1", payload.getConversationId());
        assertEquals("peer-1", payload.getCallerId());
        assertEquals("Peer", payload.getCallerName());
        assertEquals(nowMs, payload.getServerTs());
        assertEquals("user-me", payload.getRecipientId());
        assertEquals(1L, payload.getSessionEpoch());
        assertEquals(deadline, payload.getRingExpiresAtMs());
        assertTrue(payload.isValidAt(nowMs));
    }

    @Test
    public void duplicatePushDoesNotResetTheAbsoluteRingDeadline() {
        long deadline = nowMs + 20L;
        TestObserver<CallSession> first = admitPush("call-duplicate", deadline, () -> true);
        scheduler.runCurrent();
        first.assertValueCount(1);

        scheduler.advanceBy(10L);
        TestObserver<CallSession> duplicate = admitPush("call-duplicate", deadline, () -> true);
        scheduler.runCurrent();
        duplicate.assertComplete();
        assertEquals(CallState.PENDING_INCOMING, session().getState());
        scheduler.advanceBy(10L);

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.MISSED, session().getEndReason());
    }

    @Test
    public void pushIsRejectedWhileAnotherCallIsBusy() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());

        TestObserver<CallSession> admission = admitPush(
                "call-busy", nowMs + 20L, () -> true);
        scheduler.runCurrent();

        admission.assertComplete();
        assertEquals(CallState.ACTIVE, session().getState());
        assertEquals("call-1", session().getCallId());
        assertEquals(0, media.stopCount);
    }

    @Test
    public void cancelledCallIdCannotBeRecreatedByAQueuedPush() {
        signaling.emit(event(CallEvent.Type.CALL_CANCELLED, "call-cancelled", null));
        scheduler.runCurrent();

        TestObserver<CallSession> admission = admitPush(
                "call-cancelled", nowMs + 20L, () -> true);
        scheduler.runCurrent();

        admission.assertComplete();
        assertEquals(CallState.IDLE, session().getState());
    }

    @Test
    public void delayedStompInviteForCancelledCallIdIsIgnored() {
        signaling.emit(event(CallEvent.Type.CALL_CANCELLED, "call-cancelled-stomp", null));
        signaling.emit(invite("call-cancelled-stomp", "conversation-1", "peer-1"));
        scheduler.runCurrent();

        assertEquals(CallState.IDLE, session().getState());
    }

    @Test
    public void terminalIdCacheOverflowFailsClosedForIncomingInvites() {
        for (int index = 0; index <= 256; index++) {
            signaling.emit(event(CallEvent.Type.CALL_CANCELLED, "cancelled-" + index, null));
        }
        signaling.emit(invite("call-after-terminal-overflow", "conversation-1", "peer-1"));
        scheduler.runCurrent();

        assertEquals(CallState.IDLE, session().getState());
    }

    @Test
    public void sessionChangeDiscardsPushCallBeforeItCanActivateMedia() {
        AtomicBoolean sessionCurrent = new AtomicBoolean(true);
        TestObserver<CallSession> admission = admitPush(
                "call-old-account", nowMs + 20L, sessionCurrent::get);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        sessionCurrent.set(false);
        manager.onSessionStateChanged();
        scheduler.runCurrent();
        manager.accept("call-old-account");
        scheduler.runCurrent();

        assertEquals(CallState.IDLE, session().getState());
        assertEquals(0, media.startCount);
        assertTrue(signaling.sent.isEmpty());
    }

    @Test
    public void staleAcceptLeavesDifferentPendingPushCallAvailable() {
        TestObserver<CallSession> admission = admitPush(
                "current-call", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        manager.accept("previous-call");
        scheduler.runCurrent();

        assertEquals("current-call", session().getCallId());
        assertEquals(CallState.PENDING_INCOMING, session().getState());
        assertTrue(manager.isIncomingPushAdmissionCurrent("current-call"));
        assertTrue(signaling.sent.isEmpty());
        assertEquals(0, media.startCount);

        manager.accept("current-call");
        scheduler.runCurrent();
        // The push-woken answer waits for the STOMP INVITE (which carries any
        // E2EE offer) before sending ACCEPT.
        assertEquals(CallState.CONNECTING, session().getState());
        assertTrue(signaling.sent.isEmpty());

        signaling.emit(invite("current-call", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallSignal.Type.ACCEPT, signaling.lastSignal().getType());
        assertEquals("current-call", signaling.lastSignal().getCallId());
    }

    @Test
    public void staleVoiceAcceptLeavesDifferentIncomingPushCallAvailable() {
        TestObserver<CallSession> admission = admitPush(
                "current-call", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        signaling.emit(videoInvite("current-call", "conversation-1", "peer-1"));
        scheduler.runCurrent();

        manager.acceptAsVoice("previous-call");
        scheduler.runCurrent();

        assertEquals("current-call", session().getCallId());
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallMediaType.VIDEO, session().getMediaType());
        assertTrue(signaling.sent.isEmpty());
        assertEquals(0, media.startCount);

        manager.acceptAsVoice("current-call");
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallMediaType.AUDIO, session().getMediaType());
        assertEquals(CallSignal.Type.ACCEPT, signaling.lastSignal().getType());
    }

    @Test
    public void staleRejectDoesNotStopDifferentActivePushCall() {
        TestObserver<CallSession> admission = admitPush(
                "current-call", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        manager.accept("current-call");
        scheduler.runCurrent();
        signaling.emit(invite("current-call", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());

        manager.reject("previous-call");
        scheduler.runCurrent();

        assertEquals("current-call", session().getCallId());
        assertEquals(CallState.ACTIVE, session().getState());
        assertEquals(0, media.stopCount);
        assertEquals(0, countSignals(CallSignal.Type.REJECT));

        manager.hangUp();
        scheduler.runCurrent();
        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallSignal.Type.END, signaling.lastSignal().getType());
        assertEquals(1, media.stopCount);
    }

    @Test
    public void matchingAcceptCannotUseInvalidatedPushAdmission() {
        AtomicBoolean sessionCurrent = new AtomicBoolean(true);
        TestObserver<CallSession> admission = admitPush(
                "current-call", nowMs + 20_000L, sessionCurrent::get);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        sessionCurrent.set(false);
        manager.accept("current-call");
        scheduler.runCurrent();

        assertEquals(CallState.IDLE, session().getState());
        assertEquals(0, media.startCount);
        assertTrue(signaling.sent.isEmpty());
    }

    @Test
    public void acceptedPushCallCanHangUpAfterItsRingDeadline() {
        long deadline = nowMs + 25L;
        TestObserver<CallSession> admission = admitPush("call-push-active", deadline, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        signaling.emit(invite("call-push-active", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());

        manager.accept("call-push-active");
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, session().getState());
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());

        scheduler.advanceBy(deadline - nowMs);
        manager.hangUp();
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.COMPLETED, session().getEndReason());
        assertEquals(CallSignal.Type.END, signaling.lastSignal().getType());
        assertEquals(1, media.stopCount);
    }

    @Test
    public void lateIncomingCallerNameUpdatesThePublishedSession() {
        peerNames.defer = true;
        peerNames.unknownName = "Unknown caller";

        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        assertEquals("Unknown caller", session().getPeerDisplayName());

        peerNames.resolveLater("Alice");
        scheduler.runCurrent();

        assertEquals("Alice", session().getPeerDisplayName());
    }

    @Test
    public void incomingPeerIdIsNeverUsedAsDisplayName() {
        String peerUuid = "d503c285-5b8a-4f48-b4e4-2db3c931c0be";
        peerNames.result = peerUuid;

        signaling.emit(invite("call-in", "conversation-1", peerUuid));
        scheduler.runCurrent();

        assertEquals("Unknown caller", session().getPeerDisplayName());
        assertFalse(peerUuid.equals(session().getPeerDisplayName()));
    }

    @Test
    public void illegalTransitionsAndUnknownCallIdsAreIgnored() {
        manager.accept("missing");
        manager.reject("missing");
        manager.cancel();
        manager.hangUp();
        manager.setMuted(true);
        manager.setSpeaker(true);
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "missing", null));
        scheduler.runCurrent();
        assertEquals(CallState.IDLE, session().getState());
        assertTrue(signaling.sent.isEmpty());

        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        signaling.emit(event(CallEvent.Type.CALL_ENDED, "other-call", "COMPLETED"));
        scheduler.runCurrent();
        assertEquals(CallState.OUTGOING_RINGING, session().getState());
        assertNull(session().getEndReason());
    }

    @Test
    public void ringingTerminalEventsAreIgnoredAfterTheCallIsActive() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();

        signaling.emit(event(CallEvent.Type.CALL_TIMEOUT, "call-1", null));
        signaling.emit(event(CallEvent.Type.CALL_BUSY, "call-1", null));
        signaling.emit(event(CallEvent.Type.CALL_CANCELLED, "call-1", null));
        signaling.emit(event(CallEvent.Type.CALL_REJECTED, "call-1", null));
        scheduler.runCurrent();

        assertEquals(CallState.ACTIVE, session().getState());
        assertNull(session().getEndReason());
    }

    @Test
    public void rejectEndsIncomingCallAndSendsReject() {
        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        manager.reject("call-in");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.REJECTED, session().getEndReason());
        assertEquals(CallSignal.Type.REJECT, signaling.lastSignal().getType());
    }

    @Test
    public void busyEndsTheMatchingOutgoingCall() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_BUSY, "call-1", null));
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.BUSY, session().getEndReason());
    }

    @Test
    public void uncorrelatedCallErrorDoesNotEndTheCurrentCall() {
        startOutgoing();
        signaling.emit(error(null, null, "CALL_NOT_FOUND"));
        scheduler.runCurrent();

        assertEquals(CallState.OUTGOING_RINGING, session().getState());
        assertNull(session().getEndReason());
    }

    @Test
    public void matchingCallErrorEndsTheCurrentCall() {
        startOutgoing();
        signaling.emit(error("call-1", "conversation-1", "CALL_STATE_INVALID"));
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
    }

    @Test
    public void clientRingTimeoutUsesServerTimeoutPlusGrace() {
        startOutgoing();
        scheduler.advanceBy(49L);
        assertEquals(CallState.OUTGOING_RINGING, session().getState());
        scheduler.advanceBy(1L);

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.MISSED, session().getEndReason());
    }

    @Test
    public void remoteHangUpIsTerminalAndStopsMediaOnce() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();
        signaling.emit(event(CallEvent.Type.CALL_ENDED, "call-1", "COMPLETED"));
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.COMPLETED, session().getEndReason());
        assertEquals(1, media.stopCount);
    }

    @Test
    public void duplicateTerminalEventsDoNotChangeOutcomeOrStopTwice() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_BUSY, "call-1", null));
        scheduler.runCurrent();
        signaling.emit(event(CallEvent.Type.CALL_TIMEOUT, "call-1", null));
        signaling.emit(event(CallEvent.Type.CALL_ENDED, "call-1", "FAILED"));
        scheduler.runCurrent();

        assertEquals(CallEndReason.BUSY, session().getEndReason());
        assertEquals(0, media.stopCount);
    }

    @Test
    public void conflictingTerminalOrderingsKeepFirstApplicableOutcomeAndReleaseMediaOnce() {
        List<TerminalScenario> scenarios = Arrays.asList(
                new TerminalScenario("CANCEL,ACCEPT", CallState.ENDED,
                        CallEndReason.CANCELLED, 0),
                new TerminalScenario("TIMEOUT,ACCEPT", CallState.ENDED,
                        CallEndReason.MISSED, 0),
                new TerminalScenario("REMOTE,ACCEPT", CallState.ENDED,
                        CallEndReason.COMPLETED, 0),
                new TerminalScenario("SERVER,ACCEPT", CallState.ENDED,
                        CallEndReason.FAILED, 0),
                new TerminalScenario("ACCEPT,CANCEL", CallState.CONNECTING, null, 0),
                new TerminalScenario("ACCEPT,TIMEOUT", CallState.CONNECTING, null, 0),
                new TerminalScenario("ACCEPT,PERMISSION", CallState.ENDED,
                        CallEndReason.FAILED, 1),
                new TerminalScenario("ACCEPT,REMOTE", CallState.ENDED,
                        CallEndReason.COMPLETED, 1),
                new TerminalScenario("ACCEPT,SERVER", CallState.ENDED,
                        CallEndReason.FAILED, 1));

        for (TerminalScenario scenario : scenarios) {
            restartManager();
            startOutgoing();
            for (String action : scenario.actions.split(",")) {
                applyTerminalAction(action);
                scheduler.runCurrent();
            }

            assertEquals(scenario.actions, scenario.state, session().getState());
            assertEquals(scenario.actions, scenario.reason, session().getEndReason());
            assertEquals(scenario.actions, scenario.mediaStops, media.stopCount);

            signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
            scheduler.runCurrent();
            assertEquals(scenario.actions + " late ACCEPT", scenario.state, session().getState());
            if (scenario.state == CallState.ENDED && media.listener != null) {
                media.listener.onConnected();
                scheduler.runCurrent();
            }
            assertEquals(scenario.actions + " late media callback", scenario.state, session().getState());
            assertEquals(scenario.actions + " late ACCEPT", scenario.mediaStops, media.stopCount);
        }
    }

    @Test
    public void signalingDisconnectDuringActiveCallEndsItAsFailed() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();
        signaling.disconnect();
        scheduler.runCurrent();

        assertEquals(CallState.RECONNECTING_NETWORK, session().getState());
        scheduler.advanceBy(30_000L);

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(1, media.stopCount);
    }

    @Test
    public void serverInviteWinsAnOutgoingGlareRace() {
        startOutgoing();
        signaling.emit(invite("server-winner", "conversation-2", "peer-2"));
        scheduler.runCurrent();

        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals("server-winner", session().getCallId());
        assertEquals(CallSignal.Type.CANCEL, signaling.sent.get(1).getType());
        assertEquals(0, media.stopCount);
    }


    @Test
    public void outgoingVideoCallPublishesVideoSessionAndMarkedInvite() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer", CallMediaType.VIDEO);
        scheduler.runCurrent();

        assertEquals(CallState.OUTGOING_RINGING, session().getState());
        assertEquals(CallMediaType.VIDEO, session().getMediaType());
        assertTrue(session().isCameraOn());
        CallSignal invite = signaling.lastSignal();
        assertEquals(CallSignal.Type.INVITE, invite.getType());
        assertEquals(CallMediaType.VIDEO, invite.getMediaType());
    }

    @Test
    public void outgoingAudioInviteCarriesAudioMediaType() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();

        assertEquals(CallMediaType.AUDIO, session().getMediaType());
        assertEquals(CallMediaType.AUDIO, signaling.lastSignal().getMediaType());
    }

    @Test
    public void incomingVideoInviteMarksSessionAndAcceptKeepsVideo() {
        signaling.emit(videoInvite("call-video", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallMediaType.VIDEO, session().getMediaType());
        assertTrue(session().isCameraOn());

        manager.accept("call-video");
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallMediaType.VIDEO, session().getMediaType());
        assertEquals(CallMediaType.VIDEO, media.lastMediaType);
    }

    @Test
    public void acceptAsVoiceDowngradesAVideoOfferToAudio() {
        signaling.emit(videoInvite("call-video", "conversation-1", "peer-1"));
        scheduler.runCurrent();

        manager.acceptAsVoice("call-video");
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallMediaType.AUDIO, session().getMediaType());
        assertFalse(session().isCameraOn());
        assertEquals(CallMediaType.AUDIO, media.lastMediaType);
    }

    @Test
    public void inviteWithoutMediaTypeStaysAnAudioCall() {
        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();

        assertEquals(CallMediaType.AUDIO, session().getMediaType());
        assertFalse(session().isCameraOn());
    }

    @Test
    public void videoPushAdmissionRebuildsMediaAwarePayload() {
        long deadline = nowMs + 20L;
        Maybe<CallSession> admission = manager.admitIncomingPush(
                "call-video-push", "conversation-1", "peer-1", "Peer",
                nowMs, "user-me", 1L, deadline, CallMediaType.VIDEO, () -> true);
        TestObserver<CallSession> observer = admission.test();
        scheduler.runCurrent();
        observer.assertValueCount(1);

        assertEquals(CallMediaType.VIDEO, session().getMediaType());
        IncomingCallPushData payload = manager.currentIncomingPushData("call-video-push");
        assertEquals(CallMediaType.VIDEO, payload.getMediaType());
    }

    @Test
    public void signalingInviteCorrectsStalePushMediaType() {
        long deadline = nowMs + 20L;
        manager.admitIncomingPush(
                "call-media-fix", "conversation-1", "peer-1", "Peer",
                nowMs, "user-me", 1L, deadline, CallMediaType.AUDIO, () -> true).test().assertNoErrors();
        scheduler.runCurrent();
        assertEquals(CallMediaType.AUDIO, session().getMediaType());

        signaling.emit(videoInvite("call-media-fix", "conversation-1", "peer-1"));
        scheduler.runCurrent();

        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallMediaType.VIDEO, session().getMediaType());
        assertTrue(session().isCameraOn());
    }

    @Test
    public void cameraToggleOnlyAppliesToVideoCalls() {
        startOutgoing();
        scheduler.runCurrent();
        media.cameraEnabled = null; // attach already pushed the initial flag
        manager.setCameraEnabled(false);
        scheduler.runCurrent();
        assertFalse(session().isCameraOn());
        assertNull(media.cameraEnabled);

        restartManager();
        manager.startOutgoing("conversation-1", "peer-1", "Peer", CallMediaType.VIDEO);
        scheduler.runCurrent();
        manager.setCameraEnabled(false);
        scheduler.runCurrent();

        assertFalse(session().isCameraOn());
        assertEquals(Boolean.FALSE, media.cameraEnabled);
        manager.switchCamera();
        scheduler.runCurrent();
        assertEquals(1, media.switchCount);
    }

    @Test
    public void bindingAVideoUiListenerAsksTheEngineToReplayTracks() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer", CallMediaType.VIDEO);
        scheduler.runCurrent();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();

        manager.setCallVideoListener(new CallManager.CallVideoListener() {
            @Override public void onLocalVideoTrack(Object track, boolean frontFacing) { }
            @Override public void onRemoteVideoTrack(Object track) { }
        });
        scheduler.runCurrent();

        assertEquals(1, media.replayCount);
    }

    @Test
    public void bindingAnAudioUiListenerDoesNotReplayTracks() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();

        manager.setCallVideoListener(new CallManager.CallVideoListener() {
            @Override public void onLocalVideoTrack(Object track, boolean frontFacing) { }
            @Override public void onRemoteVideoTrack(Object track) { }
        });
        scheduler.runCurrent();

        assertEquals(0, media.replayCount);
    }

    @Test
    public void mediaFailureAfterAcceptSendsExactlyOneEndToTheServer() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, session().getState());

        media.listener.onFailed("ice disconnected");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.END));
        assertEquals(2, signaling.sent.size());

        signaling.emit(event(CallEvent.Type.CALL_ENDED, "call-1", "COMPLETED"));
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(1, countSignals(CallSignal.Type.END));
        assertEquals(2, signaling.sent.size());
    }

    @Test
    public void localSignalingFailureWhileOutgoingRingingSendsExactlyOneCancel() {
        startOutgoing();
        signaling.disconnect();
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.CANCEL));
        assertEquals(2, signaling.sent.size());
    }

    @Test
    public void signalingDisconnectDuringIncomingRingKeepsRingingUntilItsDeadline() {
        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());

        signaling.disconnect();
        scheduler.runCurrent();

        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertNull(session().getEndReason());
    }

    @Test
    public void signalingDisconnectDuringPushOnlyRingKeepsTheServerWindowOpen() {
        TestObserver<CallSession> admission = admitPush(
                "call-push-ring", nowMs + 20L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        signaling.disconnect();
        scheduler.runCurrent();

        assertEquals(CallState.PENDING_INCOMING, session().getState());
        assertNull(session().getEndReason());
    }

    @Test
    public void ringTimeoutWhileOutgoingRingingSendsExactlyOneCancel() {
        startOutgoing();
        scheduler.advanceBy(50L);

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.MISSED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.CANCEL));
        assertEquals(2, signaling.sent.size());
    }

    @Test
    public void serverInitiatedEndedSendsNoTerminalSignalBack() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_ENDED, "call-1", "COMPLETED"));
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.COMPLETED, session().getEndReason());
        assertEquals(1, signaling.sent.size());
        assertEquals(CallSignal.Type.INVITE, signaling.lastSignal().getType());
    }

    @Test
    public void acceptSendFailureWhileIncomingRingingSendsExactlyOneReject() {
        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        signaling.connected = false;
        manager.accept("call-in");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.REJECT));
    }

    @Test
    public void mediaFailureOnIncomingCallAfterAcceptSendsExactlyOneEnd() {
        signaling.emit(invite("call-in", "conversation-1", "peer-1"));
        scheduler.runCurrent();
        manager.accept("call-in");
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, session().getState());

        media.listener.onFailed("could not complete the call");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.END));
        assertEquals(2, signaling.sent.size());
    }

    @Test
    public void throwingTerminalSignalSendStillEndsTheCallLocally() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();
        signaling.throwOnSend = true;

        media.listener.onFailed("ice failed");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(1, media.stopCount);
    }

    @Test
    public void pushGraceTimerEndsPendingIncomingAsMissedWithExactlyOneReject() {
        long deadline = nowMs + 20L;
        TestObserver<CallSession> admission = admitPush("call-grace", deadline, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        scheduler.advanceBy(15_000L);

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.MISSED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.REJECT));
        assertEquals(0, countSignals(CallSignal.Type.CANCEL));
        assertEquals(1, signaling.sent.size());
    }

    @Test
    public void pushWithoutStompInviteRingsUntilTheServerDeadline() {
        long deadline = nowMs + 45_000L;
        TestObserver<CallSession> admission = admitPush("call-full-ring", deadline, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        scheduler.advanceBy(20_000L);
        assertEquals(CallState.PENDING_INCOMING, session().getState());
        assertEquals(0, countSignals(CallSignal.Type.REJECT));

        scheduler.advanceBy(25_000L);
        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.MISSED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.REJECT));
    }

    @Test
    public void pushCallEndedCancelledStopsPendingIncomingWithoutEchoingTerminal() {
        TestObserver<CallSession> admission = admitPush(
                "call-push-cancelled", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        manager.onPushCallEnded("call-push-cancelled", "CANCELLED");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.CANCELLED, session().getEndReason());
        assertEquals(0, signaling.sent.size());
    }

    @Test
    public void pushCallEndedMissedMarksPendingIncomingMissedWithoutEcho() {
        TestObserver<CallSession> admission = admitPush(
                "call-push-missed", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        manager.onPushCallEnded("call-push-missed", "MISSED");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.MISSED, session().getEndReason());
        assertEquals(0, signaling.sent.size());
    }

    @Test
    public void pushCallEndedAcceptedClearsOtherDeviceRingAsCompleted() {
        TestObserver<CallSession> admission = admitPush(
                "call-push-accepted", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        manager.onPushCallEnded("call-push-accepted", "ACCEPTED");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.COMPLETED, session().getEndReason());
        assertEquals(0, signaling.sent.size());
    }

    @Test
    public void pushWokenAcceptDefersUntilInviteThenParksAcceptUntilSignalingConnects() {
        signaling.disconnect();
        scheduler.runCurrent();
        TestObserver<CallSession> admission = admitPush(
                "call-push-accept", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        manager.accept("call-push-accept");
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(0, deliveredSignals(CallSignal.Type.ACCEPT));
        assertTrue(signaling.sent.isEmpty());

        // Reconnecting before the invite arrives still must not send an
        // offerless ACCEPT: the queued STOMP INVITE is authoritative.
        signaling.connect();
        scheduler.runCurrent();
        assertTrue(signaling.sent.isEmpty());

        signaling.emit(invite("call-push-accept", "conversation-1", "peer-1"));
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(1, deliveredSignals(CallSignal.Type.ACCEPT));
        assertEquals("call-push-accept", signaling.lastSignal().getCallId());
    }

    @Test
    public void pushWokenAcceptFailsAfterBoundedConnectWindow() {
        signaling.disconnect();
        scheduler.runCurrent();
        TestObserver<CallSession> admission = admitPush(
                "call-push-accept-timeout", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        manager.accept("call-push-accept-timeout");
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, session().getState());

        scheduler.advanceBy(10_000L);

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(0, deliveredSignals(CallSignal.Type.ACCEPT));
    }

    @Test
    public void terminalPushBeforeLateInviteSuppressesDeadCallReplay() {
        manager.onPushCallEnded("call-late", "CANCELLED");
        scheduler.runCurrent();

        TestObserver<CallSession> admission = admitPush(
                "call-late", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();

        admission.assertNoValues();
        assertEquals(CallState.IDLE, session().getState());
    }

    private long deliveredSignals(CallSignal.Type type) {
        return signaling.delivered.stream().filter(signal -> signal.getType() == type).count();
    }

    @Test
    public void pushCallEndedForAnotherCallDoesNotAffectCurrentRing() {
        TestObserver<CallSession> admission = admitPush(
                "call-current", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        manager.onPushCallEnded("call-older", "CANCELLED");
        scheduler.runCurrent();

        assertEquals(CallState.PENDING_INCOMING, session().getState());
        assertEquals("call-current", session().getCallId());
    }

    @Test
    public void hangUpWhilePendingIncomingSendsExactlyOneReject() {
        TestObserver<CallSession> admission = admitPush(
                "call-pending-hangup", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        manager.hangUp();
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.REJECTED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.REJECT));
        assertEquals(0, countSignals(CallSignal.Type.END));
        assertEquals(1, signaling.sent.size());
    }

    @Test
    public void hangUpWhileActiveSendsExactlyOneEnd() {
        startOutgoing();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());

        manager.hangUp();
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.COMPLETED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.END));
        assertEquals(2, signaling.sent.size());
    }

    @Test
    public void hangUpWhileOutgoingRingingSendsExactlyOneCancel() {
        startOutgoing();

        manager.hangUp();
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.CANCELLED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.CANCEL));
        assertEquals(2, signaling.sent.size());
    }

    @Test
    public void serverInviteDuringPendingIncomingRejectsTheIncomingCallInsteadOfCancelling() {
        TestObserver<CallSession> admission = admitPush(
                "call-glare", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        signaling.emit(invite("server-winner", "conversation-2", "peer-2"));
        scheduler.runCurrent();

        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals("server-winner", session().getCallId());
        assertEquals(1, countSignals(CallSignal.Type.REJECT));
        assertEquals(0, countSignals(CallSignal.Type.CANCEL));
        assertEquals(1, signaling.sent.size());
    }

    @Test
    public void failedInviteSendEndsTheCallWithoutAnyTerminalSignal() {
        signaling.connected = false;

        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(1, signaling.sent.size());
        assertEquals(CallSignal.Type.INVITE, signaling.lastSignal().getType());
        assertEquals(0, countSignals(CallSignal.Type.CANCEL));
        assertEquals(0, countSignals(CallSignal.Type.REJECT));
        assertEquals(0, countSignals(CallSignal.Type.END));
    }

    @Test
    public void declineWhileTransportIsDownIsDeliveredOnceSignalingReconnects() {
        signaling.connected = false;
        TestObserver<CallSession> admission = admitPush(
                "call-cold", nowMs + 20_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        manager.reject("call-cold");
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.REJECTED, session().getEndReason());
        assertEquals(1, countSignals(CallSignal.Type.REJECT));
        assertTrue(signaling.delivered.isEmpty());

        signaling.connect();
        scheduler.runCurrent();

        assertEquals(1, countDelivered(CallSignal.Type.REJECT));
        assertEquals("call-cold", signaling.delivered.get(0).getCallId());

        signaling.connect();
        scheduler.runCurrent();

        assertEquals(1, countDelivered(CallSignal.Type.REJECT));
    }

    @Test
    public void parkedTerminalSignalIsDroppedOnceItsDeliveryWindowCloses() {
        signaling.connected = false;
        TestObserver<CallSession> admission = admitPush(
                "call-expired", nowMs + 30_000L, () -> true);
        scheduler.runCurrent();
        admission.assertValueCount(1);

        manager.reject("call-expired");
        scheduler.runCurrent();
        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.REJECTED, session().getEndReason());

        nowMs += 10_001L;
        signaling.connect();
        scheduler.runCurrent();

        assertTrue(signaling.delivered.isEmpty());
    }

    @Test
    public void anUndeliveredTerminalSignalOnlyRaisesAnErrorForFailedCalls() {
        // COMPLETED/CANCELLED/REJECTED are user-chosen ends: a missing signal is
        // logged, never shown to the user as a network-error dialog.
        assertFalse(CallManager.shouldNotifyTerminalError(CallEndReason.COMPLETED));
        assertFalse(CallManager.shouldNotifyTerminalError(CallEndReason.CANCELLED));
        assertFalse(CallManager.shouldNotifyTerminalError(CallEndReason.REJECTED));
        assertFalse(CallManager.shouldNotifyTerminalError(CallEndReason.MISSED));
        assertFalse(CallManager.shouldNotifyTerminalError(CallEndReason.BUSY));
        assertTrue(CallManager.shouldNotifyTerminalError(CallEndReason.FAILED));
    }

    private long countSignals(CallSignal.Type type) {
        return signaling.sent.stream().filter(signal -> signal.getType() == type).count();
    }

    private long countDelivered(CallSignal.Type type) {
        return signaling.delivered.stream().filter(signal -> signal.getType() == type).count();
    }

    private void startOutgoing() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
    }

    private void restartManager() {
        manager.close();
        scheduler.runCurrent();
        setUp();
    }

    private void applyTerminalAction(String action) {
        switch (action) {
            case "ACCEPT":
                signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
                break;
            case "CANCEL":
                signaling.emit(event(CallEvent.Type.CALL_CANCELLED, "call-1", null));
                break;
            case "TIMEOUT":
                signaling.emit(event(CallEvent.Type.CALL_TIMEOUT, "call-1", null));
                break;
            case "REMOTE":
                signaling.emit(event(CallEvent.Type.CALL_ENDED, "call-1", "COMPLETED"));
                break;
            case "SERVER":
                signaling.emit(error("call-1", "conversation-1", "CALL_STATE_INVALID"));
                break;
            case "PERMISSION":
                media.listener.onFailed("permission denied");
                break;
            default:
                throw new AssertionError("Unknown action: " + action);
        }
    }

    private static final class TerminalScenario {
        public final String actions;
        public final CallState state;
        public final CallEndReason reason;
        public final int mediaStops;

        public TerminalScenario(String actions, CallState state, CallEndReason reason, int mediaStops) {
            this.actions = actions;
            this.state = state;
            this.reason = reason;
            this.mediaStops = mediaStops;
        }
    }

    private TestObserver<CallSession> admitPush(
            String callId, long ringExpiresAtMs, java.util.function.BooleanSupplier sessionCurrent) {
        long startedAt = Math.min(nowMs, ringExpiresAtMs - 1L);
        Maybe<CallSession> admission = manager.admitIncomingPush(
                callId,
                "conversation-1",
                "peer-1",
                "Peer",
                startedAt,
                "user-me",
                1L,
                ringExpiresAtMs,
                sessionCurrent);
        TestObserver<CallSession> observer = admission.test();
        return observer;
    }

    @Test
    public void sessionBoundaryAbortsActiveCallStopsMediaAndClearsToIdleOnSecondBoundary() {
        manager.startOutgoing("conversation-1", "peer-1", "Peer");
        scheduler.runCurrent();
        signaling.emit(event(CallEvent.Type.CALL_ACCEPTED, "call-1", null));
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());

        manager.onSessionBoundary();
        scheduler.runCurrent();
        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(1, media.stopCount);

        manager.onSessionBoundary();
        scheduler.runCurrent();
        assertEquals(CallState.IDLE, session().getState());
    }

    private CallSession session() {
        return manager.currentSessionForTest();
    }

    private static CallEvent event(CallEvent.Type type, String callId, String reason) {
        return new CallEvent(type, type.name(), callId, "conversation-1", null, null,
                null, reason, null, null);
    }

    private static CallEvent invite(String callId, String conversationId, String fromUserId) {
        return new CallEvent(CallEvent.Type.CALL_INVITE, "CALL_INVITE", callId,
                conversationId, fromUserId, null, null, null, null, null);
    }

    private static CallEvent videoInvite(String callId, String conversationId, String fromUserId) {
        return new CallEvent(CallEvent.Type.CALL_INVITE, "CALL_INVITE", callId,
                conversationId, fromUserId, null,
                CallSignal.control(CallSignal.Type.INVITE, callId, CallMediaType.VIDEO),
                null, null, null);
    }

    private static CallEvent error(String callId, String conversationId, String errorCode) {
        return new CallEvent(CallEvent.Type.CALL_ERROR, "CALL_ERROR", callId,
                conversationId, null, null, null, null, null, errorCode);
    }

    private static CallEvent remoteSignal(CallSignal.Type type, String callId) {
        CallSignal signal = type == CallSignal.Type.SDP
                ? new CallSignal(type, callId, new CallSignal.Sdp("offer", "remote-sdp"), null)
                : new CallSignal(type, callId, null,
                        new CallSignal.IceCandidate("audio", 0, "candidate:remote"));
        return new CallEvent(type == CallSignal.Type.SDP
                        ? CallEvent.Type.CALL_SDP : CallEvent.Type.CALL_ICE,
                type == CallSignal.Type.SDP ? "CALL_SDP" : "CALL_ICE",
                callId, "conversation-1", "peer-1", null, signal, null, null, null);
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
        public final List<CallSignal> sent = new ArrayList<>();
        /** Unlike {@link #sent}, only frames the transport actually accepted. */
        public final List<CallSignal> delivered = new ArrayList<>();
        public Listener listener;
        public int startCount;
        public int stopCount;
        public boolean connected = true;
        public boolean throwOnSend;

        @Override
        public void start(Listener listener) {
            this.listener = listener;
            startCount++;
        }

        @Override
        public void stop() {
            stopCount++;
        }

        @Override
        public boolean send(String conversationId, CallSignal signal) {
            if (throwOnSend) throw new RuntimeException("transport down");
            sent.add(signal);
            if (connected) delivered.add(signal);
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

        public CallSignal lastSignal() {
            return sent.get(sent.size() - 1);
        }
    }

    private static final class FakePeerNameResolver implements CallPeerNameResolver {
        public String unknownName = "Unknown caller";
        public String result;
        public boolean defer;
        public Callback pending;

        @Override
        public String unknownCallerDisplayName() {
            return unknownName;
        }

        @Override
        public void resolve(String conversationId, String peerUserId, Callback callback) {
            if (defer) {
                pending = callback;
            } else {
                callback.onResolved(result);
            }
        }

        public void resolveLater(String displayName) {
            pending.onResolved(displayName);
        }
    }

    private static final class FakeMediaEngine implements CallMediaEngine {
        public int startCount;
        public int stopCount;
        public int switchCount;
        public int replayCount;
        public boolean lastCaller;
        public Listener listener;
        public CallMediaType lastMediaType;
        public Boolean cameraEnabled;
        public final List<CallSignal> remoteSignals = new ArrayList<>();

        @Override
        public void start(boolean isCaller, IceConfig config, Listener listener) {
            startCount++;
            lastCaller = isCaller;
            this.listener = listener;
        }

        @Override
        public void start(boolean isCaller, CallMediaType mediaType,
                          IceConfig config, Listener listener) {
            lastMediaType = mediaType;
            start(isCaller, config, listener);
        }

        @Override
        public void setCameraEnabled(boolean enabled) {
            cameraEnabled = enabled;
        }

        @Override
        public void switchCamera() {
            switchCount++;
        }

        @Override
        public void replayVideoTracks() {
            replayCount++;
        }

        @Override
        public void onRemoteSdp(CallSignal.Sdp sdp) {
            remoteSignals.add(new CallSignal(CallSignal.Type.SDP, "call", sdp, null));
        }

        @Override
        public void onRemoteIce(CallSignal.IceCandidate candidate) {
            remoteSignals.add(new CallSignal(CallSignal.Type.ICE, "call", null, candidate));
        }

        @Override
        public void setMuted(boolean muted) { }

        @Override
        public void setSpeaker(boolean speakerOn) { }

        @Override
        public void stop() {
            stopCount++;
        }
    }
}
