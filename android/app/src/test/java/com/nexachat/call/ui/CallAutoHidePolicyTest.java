package com.nexachat.call.ui;

import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallState;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
public final class CallAutoHidePolicyTest {

    @Test
    public void onlyEstablishedVideoWithAVisibleRemoteFrameAutoHides() {
        assertTrue(CallAutoHidePolicy.shouldAutoHide(CallMediaType.VIDEO, CallState.ACTIVE, true));
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.VIDEO, CallState.ACTIVE, false));
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.VIDEO, CallState.CONNECTING, true));
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.VIDEO, CallState.RECONNECTING_NETWORK, true));
    }

    @Test
    public void voiceCallsNeverAutoHide() {
        // There is no video behind the controls in a voice call — hiding them
        // would leave a blank screen for no benefit, unlike the big apps.
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.AUDIO, CallState.ACTIVE, false));
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.AUDIO, CallState.ACTIVE, true));
    }

    @Test
    public void ringingAndTerminalStatesNeverAutoHide() {
        // The user is still expected to act in these phases.
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.VIDEO, CallState.OUTGOING_RINGING, true));
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.VIDEO, CallState.INCOMING_RINGING, true));
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.VIDEO, CallState.ENDED, true));
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.VIDEO, CallState.IDLE, true));
    }

    @Test
    public void nullArgumentsNeverAutoHide() {
        assertFalse(CallAutoHidePolicy.shouldAutoHide(null, CallState.ACTIVE, true));
        assertFalse(CallAutoHidePolicy.shouldAutoHide(CallMediaType.VIDEO, null, true));
    }
}
