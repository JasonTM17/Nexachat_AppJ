package com.nexachat.core.ui.policy;

import com.nexachat.R;
/**
 * Back-stack policy for host-level opens of reusable destinations (Activity
 * Center alerts/pushes and Shorts clip targets). Re-opening the destination
 * that is already on the stack must replace that entry rather than stacking a
 * duplicate copy, so Back returns to the previous tab/screen.
 */
public final class NotificationNavigationPolicy {

    private NotificationNavigationPolicy() {
    }

    /** Destinations that must be launched single-top with an inclusive pop-up. */
    public static boolean singleTop(int destinationId) {
        return destinationId == R.id.activityFragment
                || destinationId == R.id.shortVideoFragment;
    }

    /** Destination to pop up to before navigating, or 0 when no pop-up applies. */
    public static int popUpToInclusive(int destinationId) {
        return singleTop(destinationId) ? destinationId : 0;
    }
}
