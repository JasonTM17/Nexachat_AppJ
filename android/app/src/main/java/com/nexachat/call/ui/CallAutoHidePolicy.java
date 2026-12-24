package com.nexachat.call.ui;

import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallState;
/** Only an established call with visible remote video benefits from an immersive stage. */
public final class CallAutoHidePolicy {
    private CallAutoHidePolicy() { }

    public static boolean shouldAutoHide(
            CallMediaType mediaType, CallState state, boolean remoteVideoShowing) {
        return mediaType == CallMediaType.VIDEO && state == CallState.ACTIVE && remoteVideoShowing;
    }
}
