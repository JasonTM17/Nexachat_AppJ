package com.nexachat.call.ui;

import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallState;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
public final class CallE2eeBadgePolicyTest {
    @Test
    public void badgeIsHiddenWithoutActiveE2ee() {
        assertEquals(CallE2eeBadgePolicy.Placement.NONE,
                CallE2eeBadgePolicy.placement(null, false));
        assertEquals(CallE2eeBadgePolicy.Placement.NONE,
                CallE2eeBadgePolicy.placement(session(CallState.ACTIVE, CallSession.E2eeStatus.NONE), false));
        assertEquals(CallE2eeBadgePolicy.Placement.NONE,
                CallE2eeBadgePolicy.placement(
                        session(CallState.OUTGOING_RINGING, CallSession.E2eeStatus.NEGOTIATING), false));
        assertEquals(CallE2eeBadgePolicy.Placement.NONE,
                CallE2eeBadgePolicy.placement(
                        session(CallState.CONNECTING, CallSession.E2eeStatus.NEGOTIATING), false));
    }

    @Test
    public void badgeIsHiddenWhenCallIsNotLive() {
        CallSession ended = session(CallState.ENDED, CallSession.E2eeStatus.ACTIVE);
        CallSession idle = CallSession.idle().withE2ee(CallSession.E2eeStatus.ACTIVE, "ABCD-1234");
        assertEquals(CallE2eeBadgePolicy.Placement.NONE,
                CallE2eeBadgePolicy.placement(ended, false));
        assertEquals(CallE2eeBadgePolicy.Placement.NONE,
                CallE2eeBadgePolicy.placement(idle, true));
    }

    @Test
    public void activeE2eeUsesCenterSlotForVoiceAndHeaderSlotForVideoHeader() {
        assertEquals(CallE2eeBadgePolicy.Placement.CENTER, CallE2eeBadgePolicy.placement(
                session(CallState.ACTIVE, CallSession.E2eeStatus.ACTIVE), false));
        assertEquals(CallE2eeBadgePolicy.Placement.HEADER, CallE2eeBadgePolicy.placement(
                session(CallState.ACTIVE, CallSession.E2eeStatus.ACTIVE), true));
        assertEquals(CallE2eeBadgePolicy.Placement.CENTER, CallE2eeBadgePolicy.placement(
                session(CallState.CONNECTING, CallSession.E2eeStatus.ACTIVE), false));
        assertEquals(CallE2eeBadgePolicy.Placement.HEADER, CallE2eeBadgePolicy.placement(
                session(CallState.RECONNECTING_NETWORK, CallSession.E2eeStatus.ACTIVE), true));
        assertEquals(CallE2eeBadgePolicy.Placement.CENTER, CallE2eeBadgePolicy.placement(
                session(CallState.RECONNECTING_NETWORK, CallSession.E2eeStatus.ACTIVE), false));
    }

    private static CallSession session(CallState state, CallSession.E2eeStatus e2eeStatus) {
        return new CallSession("call-1", "conversation-1", "peer-1", "Peer",
                CallSession.Direction.OUTGOING, state, CallEndReason.FAILED, 1L, null,
                false, false, CallMediaType.AUDIO, false, e2eeStatus, "ABCD-1234");
    }
}
