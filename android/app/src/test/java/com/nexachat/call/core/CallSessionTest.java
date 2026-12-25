package com.nexachat.call.core;

import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallState;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
public final class CallSessionTest {
    @Test
    public void defaultAndLegacyConstructorsStartWithoutE2ee() {
        CallSession eleven = new CallSession("call", "chat", "peer", "Peer",
                CallSession.Direction.OUTGOING, CallState.OUTGOING_RINGING, null, 1L, null, false, false);
        CallSession thirteen = new CallSession("call", "chat", "peer", "Peer",
                CallSession.Direction.OUTGOING, CallState.CONNECTING, null, 1L, null, false, true,
                CallMediaType.VIDEO, true);
        assertEquals(CallSession.E2eeStatus.NONE, eleven.getE2eeStatus());
        assertNull(eleven.getE2eeCode());
        assertEquals(CallSession.E2eeStatus.NONE, thirteen.getE2eeStatus());
        assertNull(thirteen.getE2eeCode());
        assertEquals(CallSession.E2eeStatus.NONE, CallSession.idle().getE2eeStatus());
        assertNull(CallSession.idle().getE2eeCode());
    }

    @Test
    public void withE2eeKeepsIdentityMediaAndAudioFields() {
        CallSession base = new CallSession("call", "chat", "peer", "Peer",
                CallSession.Direction.OUTGOING, CallState.CONNECTING, null, 1L, 2L, true, true,
                CallMediaType.VIDEO, true);
        CallSession active = base.withE2ee(CallSession.E2eeStatus.ACTIVE, "B611-B473");

        assertEquals(CallSession.E2eeStatus.ACTIVE, active.getE2eeStatus());
        assertEquals("B611-B473", active.getE2eeCode());
        assertEquals("call", active.getCallId());
        assertEquals("chat", active.getConversationId());
        assertEquals("Peer", active.getPeerDisplayName());
        assertEquals(CallSession.Direction.OUTGOING, active.getDirection());
        assertEquals(CallState.CONNECTING, active.getState());
        assertEquals(1L, active.getStartedAtMs());
        assertEquals(Long.valueOf(2L), active.getAnsweredAtMs());
        assertEquals(true, active.isMuted());
        assertEquals(true, active.isSpeakerOn());
        assertEquals(CallMediaType.VIDEO, active.getMediaType());
        assertEquals(true, active.isCameraOn());
    }

    @Test
    public void everyWithMethodPreservesActiveE2ee() {
        CallSession active = new CallSession("call", "chat", "peer", "Peer",
                CallSession.Direction.INCOMING, CallState.ACTIVE, null, 1L, 2L, false, false,
                CallMediaType.VIDEO, true, CallSession.E2eeStatus.ACTIVE, "ABCD-1234");

        CallSession[] derived = new CallSession[] {
                active.withState(CallState.RECONNECTING_NETWORK, null, 2L),
                active.withState(CallState.ENDED, CallEndReason.COMPLETED, 2L),
                active.withAudio(true, true),
                active.withPeerDisplayName("Renamed"),
                active.withMedia(CallMediaType.AUDIO, false)
        };
        for (CallSession session : derived) {
            assertEquals(CallSession.E2eeStatus.ACTIVE, session.getE2eeStatus());
            assertEquals("ABCD-1234", session.getE2eeCode());
        }
        assertEquals("Renamed", derived[3].getPeerDisplayName());
        assertEquals(true, derived[2].isMuted());
        assertEquals(true, derived[2].isSpeakerOn());
        assertEquals(CallMediaType.AUDIO, derived[4].getMediaType());
        assertEquals(false, derived[4].isCameraOn());
    }

    @Test
    public void nonActiveStatusNeverCarriesACode() {
        CallSession base = new CallSession("call", "chat", "peer", "Peer",
                CallSession.Direction.OUTGOING, CallState.OUTGOING_RINGING, null, 1L, null, false, false);
        CallSession negotiating = base.withE2ee(CallSession.E2eeStatus.NEGOTIATING, "ABCD-1234");
        CallSession none = base.withE2ee(CallSession.E2eeStatus.ACTIVE, "ABCD-1234")
                .withE2ee(CallSession.E2eeStatus.NONE, "ABCD-1234");
        CallSession active = base.withE2ee(CallSession.E2eeStatus.ACTIVE, "ABCD-1234");

        assertEquals(CallSession.E2eeStatus.NEGOTIATING, negotiating.getE2eeStatus());
        assertNull(negotiating.getE2eeCode());
        assertEquals(CallSession.E2eeStatus.NONE, none.getE2eeStatus());
        assertNull(none.getE2eeCode());
        assertEquals(CallSession.E2eeStatus.ACTIVE, active.getE2eeStatus());
        assertEquals("ABCD-1234", active.getE2eeCode());
        CallSession nullStatus = base.withE2ee(null, "ABCD-1234");
        assertEquals(CallSession.E2eeStatus.NONE, nullStatus.getE2eeStatus());
        assertNull(nullStatus.getE2eeCode());
    }
}
