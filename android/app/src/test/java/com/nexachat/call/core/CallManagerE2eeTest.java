package com.nexachat.call.core;

import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallEvent;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallState;
import com.nexachat.call.repository.CallRepository;
import io.reactivex.rxjava3.observers.TestObserver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
public final class CallManagerE2eeTest {
    private static final String CONVERSATION = "conversation-1";
    private static final String PEER = "peer-1";
    private static final String CALL_ID = "call-1";

    private ManualScheduler scheduler;
    private FakeSignaling signaling;
    private FakeMediaEngine media;
    private long nowMs;
    private CallManager manager;

    @Before
    public void setUp() {
        scheduler = new ManualScheduler(() -> nowMs, millis -> nowMs += millis);
        signaling = new FakeSignaling();
        media = new FakeMediaEngine();
        nowMs = 1_000L;
        Executor direct = Runnable::run;
        manager = new CallManager(
                signaling,
                () -> CallRepository.Result.success(new IceConfig(Collections.emptyList(), 60)),
                scheduler,
                direct,
                () -> nowMs,
                () -> CALL_ID,
                50L,
                false,
                new CallPeerNameResolver() {
                    @Override
                    public String unknownCallerDisplayName() {
                        return "Unknown caller";
                    }

                    @Override
                    public void resolve(String conversationId, String peerUserId, Callback callback) {
                        callback.onResolved(null);
                    }
                });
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
    public void callerOffersAndroidV1AndDerivesKeysFromAccept() throws Exception {
        manager.startOutgoing(CONVERSATION, PEER, "Peer");
        scheduler.runCurrent();
        assertEquals(CallState.OUTGOING_RINGING, session().getState());
        assertEquals(CallSession.E2eeStatus.NEGOTIATING, session().getE2eeStatus());
        assertNull(session().getE2eeCode());

        CallSignal invite = signaling.lastSignal();
        assertEquals(CallSignal.Type.INVITE, invite.getType());
        CallSignal.E2ee offer = invite.getE2ee();
        assertNotNull(offer);
        assertTrue(CallE2ee.isValidInviteOffer(offer));
        assertTrue(CallE2ee.supportsAndroidMode(offer));
        assertEquals(Integer.valueOf(1), offer.getV());
        assertEquals(List.of("android-v1"), offer.getModes());
        assertFalse(offer.isRequired());
        assertEquals(87, offer.getPub().length());

        CallE2ee.Accepter accepter = CallE2ee.prepareAccepter(CONVERSATION, CALL_ID, offer);
        // Server relayed ACCEPT payload.e2ee: {v, mode, pub} only.
        CallSignal.E2ee relayedAnswer = CallSignal.E2ee.accept(
                1, accepter.getAnswer().getMode(), accepter.getAnswer().getPub());
        signaling.emit(acceptedEvent(CALL_ID, relayedAnswer));
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertEquals(accepter.getMaterial().getCode(), session().getE2eeCode());
        assertEquals(1, media.startCount);
        assertTrue(media.lastCaller);
        assertNotNull(media.lastE2ee);
        // Caller sends with keyAtoB (callee receive key) and receives with keyBtoA (callee send key).
        assertArrayEquals(accepter.getMaterial().getReceiveKey(), media.lastE2ee.getSendKey());
        assertArrayEquals(accepter.getMaterial().getSendKey(), media.lastE2ee.getReceiveKey());
        assertEquals(accepter.getMaterial().getCode(), media.lastE2ee.getCode());

        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertEquals(accepter.getMaterial().getCode(), session().getE2eeCode());

        // Signaling reconnect keeps the negotiated E2EE material and session state.
        signaling.disconnect();
        scheduler.runCurrent();
        assertEquals(CallState.RECONNECTING_NETWORK, session().getState());
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertEquals(accepter.getMaterial().getCode(), session().getE2eeCode());
        signaling.connect();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertEquals(accepter.getMaterial().getCode(), session().getE2eeCode());
        assertEquals(1, media.iceRestartCount);

        // Local control changes preserve E2EE state.
        manager.setMuted(true);
        manager.setSpeaker(true);
        scheduler.runCurrent();
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertEquals(accepter.getMaterial().getCode(), session().getE2eeCode());

        CallE2ee.Material engineMaterial = media.lastE2ee;
        manager.hangUp();
        scheduler.runCurrent();
        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.COMPLETED, session().getEndReason());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
        assertNull(session().getE2eeCode());
        assertEquals(CallSignal.Type.END, signaling.lastSignal().getType());
        assertArrayEquals(new byte[32], engineMaterial.getSendKey());
        assertArrayEquals(new byte[32], engineMaterial.getReceiveKey());
    }

    @Test
    public void callerFallsBackToTransportSecureWhenAcceptOmitsE2ee() {
        manager.startOutgoing(CONVERSATION, PEER, "Peer");
        scheduler.runCurrent();
        assertNotNull(signaling.lastSignal().getE2ee());

        signaling.emit(acceptedEvent(CALL_ID, null));
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
        assertNull(session().getE2eeCode());
        assertEquals(1, media.startCount);
        assertNull(media.lastE2ee);

        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
        assertNull(session().getE2eeCode());
    }

    @Test
    public void callerFailsClosedWhenAcceptUsesUnsupportedMode() throws Exception {
        manager.startOutgoing(CONVERSATION, PEER, "Peer");
        scheduler.runCurrent();
        String calleePub = CallE2ee.prepareCallerInvite(CONVERSATION, CALL_ID).getOffer().getPub();

        signaling.emit(acceptedEvent(CALL_ID,
                CallSignal.E2ee.accept(1, "web-v1", calleePub)));
        scheduler.runCurrent();

        assertFailedClosedBeforeMedia();
    }

    @Test
    public void callerFailsClosedWhenAcceptPublicKeyIsMalformed() {
        manager.startOutgoing(CONVERSATION, PEER, "Peer");
        scheduler.runCurrent();

        signaling.emit(acceptedEvent(CALL_ID,
                CallSignal.E2ee.accept(1, "android-v1", "not-a-valid-key")));
        scheduler.runCurrent();

        assertFailedClosedBeforeMedia();
    }

    @Test
    public void callerFailsClosedWhenAcceptVersionMismatches() throws Exception {
        manager.startOutgoing(CONVERSATION, PEER, "Peer");
        scheduler.runCurrent();
        String calleePub = CallE2ee.prepareCallerInvite(CONVERSATION, CALL_ID).getOffer().getPub();

        signaling.emit(acceptedEvent(CALL_ID,
                CallSignal.E2ee.accept(2, "android-v1", calleePub)));
        scheduler.runCurrent();

        assertFailedClosedBeforeMedia();
    }

    private void assertFailedClosedBeforeMedia() {
        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
        assertNull(session().getE2eeCode());
        assertEquals(0, media.startCount);
        assertNull(media.lastE2ee);
        // The caller was CONNECTING at failure time, so it ends the call with END.
        CallSignal terminal = signaling.lastSignal();
        assertEquals(CallSignal.Type.END, terminal.getType());
        assertEquals(CALL_ID, terminal.getCallId());
        assertNull(terminal.getE2ee());
    }

    @Test
    public void calleeRingsNegotiatingAndAnswersRequiredOfferWithE2ee() throws Exception {
        CallE2ee.CallerInvite callerInvite = CallE2ee.prepareCallerInvite(CONVERSATION, "call-in");
        CallSignal.E2ee offer = callerInvite.getOffer();
        // Server-normalized required offer (E2EE conversation).
        CallSignal.E2ee relayedOffer = CallSignal.E2ee.invite(
                1, offer.getModes(), offer.getPub(), true);
        signaling.emit(inviteEvent("call-in", CONVERSATION, PEER, CallMediaType.AUDIO, relayedOffer));
        scheduler.runCurrent();

        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallSession.E2eeStatus.NEGOTIATING, session().getE2eeStatus());
        assertNull(session().getE2eeCode());

        manager.accept("call-in");
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        CallSignal acceptSignal = lastDelivered(CallSignal.Type.ACCEPT);
        assertNotNull(acceptSignal);
        assertNull(acceptSignal.getMediaType());
        assertNull(acceptSignal.getSdp());
        CallSignal.E2ee answer = acceptSignal.getE2ee();
        assertNotNull(answer);
        assertTrue(CallE2ee.isValidAccept(answer));
        assertEquals("android-v1", answer.getMode());
        assertEquals(87, answer.getPub().length());

        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertNotNull(media.lastE2ee);
        assertNotNull(session().getE2eeCode());
        assertEquals(media.lastE2ee.getCode(), session().getE2eeCode());
        assertEquals(1, media.startCount);
        assertFalse(media.lastCaller);

        CallE2ee.Material callerMaterial =
                CallE2ee.completeCaller(callerInvite, CONVERSATION, "call-in", answer);
        assertArrayEquals(callerMaterial.getSendKey(), media.lastE2ee.getReceiveKey());
        assertArrayEquals(callerMaterial.getReceiveKey(), media.lastE2ee.getSendKey());
        assertEquals(callerMaterial.getCode(), media.lastE2ee.getCode());
        assertEquals(callerMaterial.getCode(), session().getE2eeCode());

        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertEquals(callerMaterial.getCode(), session().getE2eeCode());
    }

    @Test
    public void calleeVoiceOnlyAnswerToVideoOfferStillCarriesE2ee() throws Exception {
        CallE2ee.CallerInvite callerInvite = CallE2ee.prepareCallerInvite(CONVERSATION, "call-video");
        signaling.emit(inviteEvent("call-video", CONVERSATION, PEER, CallMediaType.VIDEO,
                callerInvite.getOffer()));
        scheduler.runCurrent();
        assertEquals(CallMediaType.VIDEO, session().getMediaType());
        assertEquals(CallSession.E2eeStatus.NEGOTIATING, session().getE2eeStatus());

        manager.acceptAsVoice("call-video");
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallMediaType.AUDIO, session().getMediaType());
        assertFalse(session().isCameraOn());
        assertEquals(CallMediaType.AUDIO, media.lastMediaType);
        CallSignal acceptSignal = lastDelivered(CallSignal.Type.ACCEPT);
        assertNotNull(acceptSignal);
        CallSignal.E2ee answer = acceptSignal.getE2ee();
        assertNotNull(answer);
        assertTrue(CallE2ee.isValidAccept(answer));
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertNotNull(media.lastE2ee);
        CallE2ee.Material callerMaterial =
                CallE2ee.completeCaller(callerInvite, CONVERSATION, "call-video", answer);
        assertArrayEquals(callerMaterial.getSendKey(), media.lastE2ee.getReceiveKey());
        assertArrayEquals(callerMaterial.getReceiveKey(), media.lastE2ee.getSendKey());
        assertEquals(callerMaterial.getCode(), session().getE2eeCode());
    }

    @Test
    public void calleeFallsBackWhenInviteHasNoE2ee() {
        signaling.emit(inviteEvent("call-plain", CONVERSATION, PEER, CallMediaType.AUDIO, null));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());

        manager.accept("call-plain");
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        CallSignal acceptSignal = lastDelivered(CallSignal.Type.ACCEPT);
        assertNotNull(acceptSignal);
        assertNull(acceptSignal.getE2ee());
        assertNull(media.lastE2ee);
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
        assertNull(session().getE2eeCode());
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
    }

    @Test
    public void calleeFallsBackWhenOptionalOfferIsIncompatible() throws Exception {
        String webPub = CallE2ee.prepareCallerInvite(CONVERSATION, "call-web").getOffer().getPub();
        CallSignal.E2ee webOnly = CallSignal.E2ee.invite(1, List.of("web-v1"), webPub, false);
        signaling.emit(inviteEvent("call-web", CONVERSATION, PEER, CallMediaType.AUDIO, webOnly));
        scheduler.runCurrent();

        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
        assertNull(session().getE2eeCode());

        manager.accept("call-web");
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        CallSignal acceptSignal = lastDelivered(CallSignal.Type.ACCEPT);
        assertNotNull(acceptSignal);
        assertNull(acceptSignal.getE2ee());
        assertNull(media.lastE2ee);
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
    }

    @Test
    public void calleeIgnoresInviteRequiringUnsupportedE2ee() throws Exception {
        String webPub = CallE2ee.prepareCallerInvite(CONVERSATION, "call-web-required").getOffer().getPub();
        CallSignal.E2ee requiredWebOnly =
                CallSignal.E2ee.invite(1, List.of("web-v1"), webPub, true);

        signaling.emit(inviteEvent("call-web-required", CONVERSATION, PEER,
                CallMediaType.AUDIO, requiredWebOnly));
        scheduler.runCurrent();

        assertEquals("No session or ring for a required incompatible offer",
                CallState.IDLE, session().getState());
        assertNull(session().getCallId());
        assertTrue("Must not decline for the account's other devices", signaling.sent.isEmpty());
        assertEquals(0, media.startCount);
        assertEquals(0, media.stopCount);

        // A replay of the same call id stays ignored on this device.
        signaling.emit(inviteEvent("call-web-required", CONVERSATION, PEER,
                CallMediaType.AUDIO, requiredWebOnly));
        scheduler.runCurrent();
        assertEquals(CallState.IDLE, session().getState());
        assertTrue(signaling.sent.isEmpty());

        // Other calls still ring normally.
        signaling.emit(inviteEvent("call-next", CONVERSATION, PEER, CallMediaType.AUDIO, null));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals("call-next", session().getCallId());
    }

    @Test
    public void pushPendingCallIsDroppedSilentlyWhenInviteRequiresUnsupportedE2ee() throws Exception {
        TestObserver<CallSession> admission = manager.admitIncomingPush(
                "call-push-required", CONVERSATION, PEER, "Peer", nowMs, "user-me", 1L,
                nowMs + 20_000L, () -> true).test();
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        String webPub = CallE2ee.prepareCallerInvite(CONVERSATION, "call-push-required").getOffer().getPub();
        CallSignal.E2ee requiredWebOnly =
                CallSignal.E2ee.invite(1, List.of("web-v1"), webPub, true);
        signaling.emit(inviteEvent("call-push-required", CONVERSATION, PEER,
                CallMediaType.AUDIO, requiredWebOnly));
        scheduler.runCurrent();

        assertEquals(CallState.IDLE, session().getState());
        assertNull(session().getCallId());
        assertTrue(signaling.sent.isEmpty());
        assertEquals(0, media.startCount);

        // The push admission replay must not re-ring for this device.
        TestObserver<CallSession> replay = manager.admitIncomingPush(
                "call-push-required", CONVERSATION, PEER, "Peer", nowMs, "user-me", 1L,
                nowMs + 20_000L, () -> true).test();
        scheduler.runCurrent();
        replay.assertComplete();
        assertEquals(CallState.IDLE, session().getState());
        assertTrue(signaling.sent.isEmpty());
    }

    @Test
    public void parkedPushAcceptCarriesE2eeAnswerWhenSignalingReconnects() throws Exception {
        CallE2ee.CallerInvite callerInvite = CallE2ee.prepareCallerInvite(CONVERSATION, "call-push");
        signaling.disconnect();
        scheduler.runCurrent();

        TestObserver<CallSession> admission = manager.admitIncomingPush(
                "call-push", CONVERSATION, PEER, "Peer", nowMs, "user-me", 1L,
                nowMs + 20_000L, () -> true).test();
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        // STOMP INVITE merges into the push-pending call and carries the E2EE offer.
        signaling.emit(inviteEvent("call-push", CONVERSATION, PEER, CallMediaType.AUDIO,
                callerInvite.getOffer()));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallSession.E2eeStatus.NEGOTIATING, session().getE2eeStatus());

        manager.accept("call-push");
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertEquals(0, deliveredCount(CallSignal.Type.ACCEPT));
        assertEquals(1, media.startCount);
        assertNotNull(media.lastE2ee);
        assertEquals(media.lastE2ee.getCode(), session().getE2eeCode());

        signaling.connect();
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(1, deliveredCount(CallSignal.Type.ACCEPT));
        CallSignal acceptSignal = lastDelivered(CallSignal.Type.ACCEPT);
        assertNotNull(acceptSignal);
        CallSignal.E2ee answer = acceptSignal.getE2ee();
        assertNotNull("Parked ACCEPT must keep its e2ee answer", answer);
        assertTrue(CallE2ee.isValidAccept(answer));
        assertEquals("android-v1", answer.getMode());
        assertNull(acceptSignal.getMediaType());

        CallE2ee.Material callerMaterial =
                CallE2ee.completeCaller(callerInvite, CONVERSATION, "call-push", answer);
        assertArrayEquals(callerMaterial.getSendKey(), media.lastE2ee.getReceiveKey());
        assertArrayEquals(callerMaterial.getReceiveKey(), media.lastE2ee.getSendKey());
        assertEquals(callerMaterial.getCode(), media.lastE2ee.getCode());
        assertEquals(callerMaterial.getCode(), session().getE2eeCode());
    }

    @Test
    public void callerInE2eeConversationOffersRequiredAndFailsClosedOnOfferlessAccept() {
        manager.startOutgoing(CONVERSATION, PEER, "Peer", CallMediaType.AUDIO, true);
        scheduler.runCurrent();
        CallSignal invite = signaling.lastSignal();
        assertEquals(CallSignal.Type.INVITE, invite.getType());
        assertNotNull(invite.getE2ee());
        assertTrue("E2EE conversation invite must be required", invite.getE2ee().isRequired());

        signaling.emit(acceptedEvent(CALL_ID, null));
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
        assertEquals(0, media.startCount);
        assertEquals(CallSignal.Type.END, signaling.lastSignal().getType());
    }

    @Test
    public void incomingInviteInE2eeConversationWithoutOfferIsIgnored() {
        signaling.emit(inviteEvent(CALL_ID, CONVERSATION, PEER, CallMediaType.AUDIO, null, true));
        scheduler.runCurrent();

        assertEquals(CallState.IDLE, session().getState());
        assertTrue(signaling.sent.isEmpty());
        assertEquals(0, media.startCount);
    }

    @Test
    public void incomingInviteInE2eeConversationRequiresE2eeAnswerEvenIfOfferFlagWasDropped() throws Exception {
        CallE2ee.CallerInvite callerInvite = CallE2ee.prepareCallerInvite(CONVERSATION, CALL_ID);
        // Simulate a misbehaving/older relay that lost required=true but kept the
        // conversation flag: the client still must answer with E2EE.
        signaling.emit(inviteEvent(CALL_ID, CONVERSATION, PEER, CallMediaType.AUDIO,
                callerInvite.getOffer(), true));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallSession.E2eeStatus.NEGOTIATING, session().getE2eeStatus());

        manager.accept(CALL_ID);
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        CallSignal acceptSignal = lastDelivered(CallSignal.Type.ACCEPT);
        assertNotNull(acceptSignal);
        assertNotNull(acceptSignal.getE2ee());
        assertTrue(CallE2ee.isValidAccept(acceptSignal.getE2ee()));
        assertNotNull(media.lastE2ee);
        assertEquals(media.lastE2ee.getCode(), session().getE2eeCode());
        callerInvite.destroy();
    }

    @Test
    public void pushPendingAcceptBeforeInviteWaitsForOfferAndAnswersWithE2ee() throws Exception {
        signaling.disconnect();
        scheduler.runCurrent();
        TestObserver<CallSession> admission = manager.admitIncomingPush(
                "call-push-e2ee", CONVERSATION, PEER, "Peer", nowMs, "user-me", 1L,
                nowMs + 20_000L, () -> true).test();
        scheduler.runCurrent();
        admission.assertValueCount(1);
        assertEquals(CallState.PENDING_INCOMING, session().getState());

        manager.accept("call-push-e2ee");
        scheduler.runCurrent();

        // No INVITE yet: the answer is deferred instead of sending a bare ACCEPT.
        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(0, deliveredCount(CallSignal.Type.ACCEPT));
        assertEquals(0, media.startCount);
        assertTrue(signaling.sent.isEmpty());

        CallE2ee.CallerInvite callerInvite =
                CallE2ee.prepareCallerInvite(CONVERSATION, "call-push-e2ee");
        signaling.connect();
        scheduler.runCurrent();
        assertEquals(0, deliveredCount(CallSignal.Type.ACCEPT));

        signaling.emit(inviteEvent("call-push-e2ee", CONVERSATION, PEER, CallMediaType.AUDIO,
                callerInvite.getOffer()));
        scheduler.runCurrent();

        assertEquals(CallState.CONNECTING, session().getState());
        assertEquals(CallSession.E2eeStatus.ACTIVE, session().getE2eeStatus());
        assertEquals(1, deliveredCount(CallSignal.Type.ACCEPT));
        assertEquals(1, media.startCount);
        CallSignal acceptSignal = lastDelivered(CallSignal.Type.ACCEPT);
        assertNotNull(acceptSignal);
        assertNotNull("delayed ACCEPT must carry the E2EE answer", acceptSignal.getE2ee());
        assertTrue(CallE2ee.isValidAccept(acceptSignal.getE2ee()));
        assertNotNull(media.lastE2ee);
        CallE2ee.Material callerMaterial = CallE2ee.completeCaller(
                callerInvite, CONVERSATION, "call-push-e2ee", acceptSignal.getE2ee());
        assertEquals(callerMaterial.getCode(), media.lastE2ee.getCode());
        assertArrayEquals(callerMaterial.getSendKey(), media.lastE2ee.getReceiveKey());
        assertArrayEquals(callerMaterial.getReceiveKey(), media.lastE2ee.getSendKey());
    }

    @Test
    public void pushPendingAcceptBeforeInviteFailsWhenInviteRequiresUnsupportedE2ee() throws Exception {
        signaling.disconnect();
        scheduler.runCurrent();
        TestObserver<CallSession> admission = manager.admitIncomingPush(
                "call-push-web-only", CONVERSATION, PEER, "Peer", nowMs, "user-me", 1L,
                nowMs + 20_000L, () -> true).test();
        scheduler.runCurrent();
        admission.assertValueCount(1);

        manager.accept("call-push-web-only");
        scheduler.runCurrent();
        assertEquals(CallState.CONNECTING, session().getState());

        String webPub = CallE2ee.prepareCallerInvite(CONVERSATION, "call-push-web-only").getOffer().getPub();
        CallSignal.E2ee requiredWebOnly = CallSignal.E2ee.invite(1, List.of("web-v1"), webPub, true);
        signaling.emit(inviteEvent("call-push-web-only", CONVERSATION, PEER, CallMediaType.AUDIO,
                requiredWebOnly));
        scheduler.runCurrent();

        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallEndReason.FAILED, session().getEndReason());
        assertEquals(0, deliveredCount(CallSignal.Type.ACCEPT));
        assertEquals(0, media.startCount);
        // The socket is still offline, so REJECT is parked in the sent queue for
        // reconnect rather than delivered synchronously.
        assertTrue(signaling.sent.stream().anyMatch(
                signal -> signal.getType() == CallSignal.Type.REJECT));
    }

    @Test
    public void sessionBoundaryAndStalePushDiscardClearE2eeState() throws Exception {
        CallE2ee.CallerInvite callerInvite = CallE2ee.prepareCallerInvite(CONVERSATION, "call-live");
        signaling.emit(inviteEvent("call-live", CONVERSATION, PEER, CallMediaType.AUDIO,
                callerInvite.getOffer()));
        scheduler.runCurrent();
        manager.accept("call-live");
        scheduler.runCurrent();
        media.listener.onConnected();
        scheduler.runCurrent();
        assertEquals(CallState.ACTIVE, session().getState());
        CallE2ee.Material activeMaterial = media.lastE2ee;
        assertNotNull(activeMaterial);

        manager.onSessionBoundary();
        scheduler.runCurrent();
        assertEquals(CallState.ENDED, session().getState());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
        assertNull(session().getE2eeCode());
        assertArrayEquals(new byte[32], activeMaterial.getSendKey());
        assertArrayEquals(new byte[32], activeMaterial.getReceiveKey());

        // A push-admitted call whose offer was captured is discarded on epoch change.
        manager.onSessionBoundary();
        scheduler.runCurrent();
        AtomicBoolean current = new AtomicBoolean(true);
        TestObserver<CallSession> admission = manager.admitIncomingPush(
                "call-stale", CONVERSATION, PEER, "Peer", nowMs, "user-me", 1L,
                nowMs + 20_000L, current::get).test();
        scheduler.runCurrent();
        admission.assertValueCount(1);
        CallE2ee.CallerInvite staleOffer = CallE2ee.prepareCallerInvite(CONVERSATION, "call-stale");
        signaling.emit(inviteEvent("call-stale", CONVERSATION, PEER, CallMediaType.AUDIO,
                staleOffer.getOffer()));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallSession.E2eeStatus.NEGOTIATING, session().getE2eeStatus());

        int sentBeforeDiscard = signaling.sent.size();
        current.set(false);
        manager.onSessionStateChanged();
        scheduler.runCurrent();
        assertEquals(CallState.IDLE, session().getState());
        assertNull(session().getCallId());
        assertEquals("Stale push discard must not send a terminal signal",
                sentBeforeDiscard, signaling.sent.size());
    }

    @Test
    public void incomingCallWithOfferRingsAndFallbackWhenOfferAbsentFromOldClient() {
        // Legacy caller: INVITE without e2ee, no mediaType field.
        signaling.emit(new CallEvent(CallEvent.Type.CALL_INVITE, "CALL_INVITE", "call-legacy",
                CONVERSATION, PEER, null, null, null, null, null));
        scheduler.runCurrent();
        assertEquals(CallState.INCOMING_RINGING, session().getState());
        assertEquals(CallSession.E2eeStatus.NONE, session().getE2eeStatus());
        assertEquals(CallMediaType.AUDIO, session().getMediaType());
        manager.reject("call-legacy");
        scheduler.runCurrent();
        assertEquals(CallEndReason.REJECTED, session().getEndReason());
        assertTrue(signaling.delivered.stream()
                .noneMatch(signal -> signal.getType() == CallSignal.Type.ACCEPT));
    }

    private CallSession session() {
        return manager.currentSessionForTest();
    }

    private CallSignal lastDelivered(CallSignal.Type type) {
        for (int index = signaling.delivered.size() - 1; index >= 0; index--) {
            if (signaling.delivered.get(index).getType() == type) {
                return signaling.delivered.get(index);
            }
        }
        return null;
    }

    private int deliveredCount(CallSignal.Type type) {
        int count = 0;
        for (CallSignal signal : signaling.delivered) {
            if (signal.getType() == type) count++;
        }
        return count;
    }

    private static CallEvent acceptedEvent(String callId, CallSignal.E2ee e2ee) {
        return new CallEvent(CallEvent.Type.CALL_ACCEPTED, "CALL_ACCEPTED", callId,
                CONVERSATION, PEER, null,
                CallSignal.control(CallSignal.Type.ACCEPT, callId, e2ee),
                null, null, null);
    }

    private static CallEvent inviteEvent(String callId, String conversationId, String fromUserId,
                                         CallMediaType mediaType, CallSignal.E2ee e2ee) {
        return inviteEvent(callId, conversationId, fromUserId, mediaType, e2ee, false);
    }

    private static CallEvent inviteEvent(String callId, String conversationId, String fromUserId,
                                         CallMediaType mediaType, CallSignal.E2ee e2ee,
                                         boolean e2eeEnabled) {
        CallSignal signal = mediaType == null && e2ee == null
                ? null
                : CallSignal.control(CallSignal.Type.INVITE, callId, mediaType, e2ee);
        return new CallEvent(CallEvent.Type.CALL_INVITE, "CALL_INVITE", callId,
                conversationId, fromUserId, null, signal, null, null, null, e2eeEnabled);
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
        public final List<CallSignal> delivered = new ArrayList<>();
        public Listener listener;
        public int startCount;
        public int stopCount;
        public boolean connected = true;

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

    private static final class FakeMediaEngine implements CallMediaEngine {
        public int startCount;
        public int stopCount;
        public int iceRestartCount;
        public boolean lastCaller;
        public Listener listener;
        public CallMediaType lastMediaType;
        public CallE2ee.Material lastE2ee;
        public final List<CallSignal> remoteSignals = new ArrayList<>();

        @Override
        public void start(boolean isCaller, IceConfig config, Listener listener) {
            start(isCaller, CallMediaType.AUDIO, config, null, listener);
        }

        @Override
        public void start(boolean isCaller, CallMediaType mediaType, IceConfig config,
                          CallE2ee.Material e2ee, Listener listener) {
            startCount++;
            lastCaller = isCaller;
            lastMediaType = mediaType;
            lastE2ee = e2ee;
            this.listener = listener;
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
        public void restartIce() {
            iceRestartCount++;
        }

        @Override
        public void stop() {
            stopCount++;
        }
    }
}
