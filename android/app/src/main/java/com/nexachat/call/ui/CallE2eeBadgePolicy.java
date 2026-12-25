package com.nexachat.call.ui;

import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallState;
/** Decides which E2EE badge slot (if any) is visible for the current call snapshot. */
public final class CallE2eeBadgePolicy {
    public enum Placement {
        NONE,
        CENTER,
        HEADER
    }

    private CallE2eeBadgePolicy() { }

    /**
     * The badge is shown only while media E2EE is ACTIVE on a live call. Voice and
     * connecting calls use the center slot; an answered video call whose live header
     * is visible uses the header slot so it sits inside the scrim and stays clear of
     * the floating local preview.
     */
    public static Placement placement(CallSession session, boolean videoHeaderInUse) {
        if (session == null || session.getE2eeStatus() != CallSession.E2eeStatus.ACTIVE) {
            return Placement.NONE;
        }
        if (!isLive(session.getState())) return Placement.NONE;
        return videoHeaderInUse ? Placement.HEADER : Placement.CENTER;
    }

    public static boolean isLive(CallState state) {
        return state == CallState.ACTIVE
                || state == CallState.OUTGOING_RINGING
                || state == CallState.CONNECTING
                || state == CallState.RECONNECTING_NETWORK;
    }
}
