package com.nexachat.call.service;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallState;
import org.junit.Test;
/**
 * The missed-call alert fires only for the terminal state of an incoming call
 * nobody answered; every other end path - the caller's own unanswered ring,
 * a decline, a completed call - must stay silent.
 */
public final class CallNotificationsMissedTest {

    private static CallSession session(
            CallSession.Direction direction, CallState state, CallEndReason reason) {
        return new CallSession(
                "call-1", "conv-1", "peer-1", "Binh", direction, state, reason,
                System.currentTimeMillis(), null, false, false,
                CallMediaType.AUDIO, false);
    }

    @Test
    public void terminalMissedIncomingCallIsAMissedCall() {
        assertTrue(CallNotifications.isMissedIncoming(
                session(CallSession.Direction.INCOMING, CallState.ENDED, CallEndReason.MISSED)));
    }

    @Test
    public void unansweredOutgoingRingIsNotAMissedCall() {
        assertFalse(CallNotifications.isMissedIncoming(
                session(CallSession.Direction.OUTGOING, CallState.ENDED, CallEndReason.MISSED)));
    }

    @Test
    public void declinedOrCompletedIncomingCallsAreNotMissedCalls() {
        assertFalse(CallNotifications.isMissedIncoming(
                session(CallSession.Direction.INCOMING, CallState.ENDED, CallEndReason.REJECTED)));
        assertFalse(CallNotifications.isMissedIncoming(
                session(CallSession.Direction.INCOMING, CallState.ENDED, CallEndReason.COMPLETED)));
    }

    @Test
    public void liveIncomingRingIsNotYetAMissedCall() {
        assertFalse(CallNotifications.isMissedIncoming(
                session(CallSession.Direction.INCOMING, CallState.INCOMING_RINGING, null)));
    }

    @Test
    public void bothRingingStatesCountAsIncomingRingingForNotifications() {
        assertTrue(CallNotifications.isIncomingRinging(
                session(CallSession.Direction.INCOMING, CallState.PENDING_INCOMING, null)));
        assertTrue(CallNotifications.isIncomingRinging(
                session(CallSession.Direction.INCOMING, CallState.INCOMING_RINGING, null)));
        assertFalse(CallNotifications.isIncomingRinging(
                session(CallSession.Direction.OUTGOING, CallState.OUTGOING_RINGING, null)));
        assertFalse(CallNotifications.isIncomingRinging(
                session(CallSession.Direction.INCOMING, CallState.ACTIVE, null)));
        assertFalse(CallNotifications.isIncomingRinging(null));
    }

    @Test
    public void nullSessionIsNotAMissedCall() {
        assertFalse(CallNotifications.isMissedIncoming(null));
    }

    @Test
    public void showMissedRejectsSessionsWithoutPeerRouting() {
        CallSession routed = session(
                CallSession.Direction.INCOMING, CallState.ENDED, CallEndReason.MISSED);
        // Null context and missing peer routing fall through the guard before
        // any Android notification API is touched.
        assertFalse(CallNotifications.showMissed(null, routed));
        CallSession unroutable = new CallSession(
                "call-1", null, null, "Binh", CallSession.Direction.INCOMING,
                CallState.ENDED, CallEndReason.MISSED,
                System.currentTimeMillis(), null, false, false,
                CallMediaType.AUDIO, false);
        assertFalse(CallNotifications.showMissed(null, unroutable));
    }

    @Test
    public void distinctConversationsProduceDeterministicBoundedMissedIds() {
        int a = CallNotifications.missedNotificationId("conv-alpha");
        int b = CallNotifications.missedNotificationId("conv-beta");
        assertTrue(a >= CallNotifications.MISSED_NOTIFICATION_ID);
        assertTrue(b >= CallNotifications.MISSED_NOTIFICATION_ID);
        assertTrue("distinct conversations should produce distinct ids unless rare hash collision",
                a != b);
        assertTrue(a == CallNotifications.missedNotificationId("conv-alpha"));
        assertTrue(CallNotifications.MISSED_NOTIFICATION_ID == CallNotifications.missedNotificationId(null));
        CallNotifications.clearMissed(null, "conv-alpha");
    }
}
