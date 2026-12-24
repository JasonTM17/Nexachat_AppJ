package com.nexachat.core.ui.policy;

import androidx.annotation.NonNull;
import androidx.navigation.NavOptions;
import com.nexachat.R;
import java.util.Set;
/**
 * Pure routing policy for NexaChat's unified 5-tab social + chat navigation shell.
 * Keeps BottomNavigationView visibility, multi-backstack switching options, and
 * top-level toolbar navigation chrome rules testable on the JVM.
 */
public final class BottomNavPolicy {

    private static final Set<Integer> TOP_LEVEL_DESTINATIONS = Set.of(
            R.id.inboxFragment,
            R.id.publicFeedFragment,
            R.id.shortVideoFragment,
            R.id.contactsFragment,
            R.id.profileFragment);

    private BottomNavPolicy() {
    }

    /** True only when the bottom navigation bar should be displayed on screen. */
    public static boolean isTopLevelDestination(int destinationId) {
        return TOP_LEVEL_DESTINATIONS.contains(destinationId);
    }

    /**
     * Top-level tabs omit back arrows unless launched directly via a specific deep link
     * (for example opening a shared reel permalink from chat or external URL).
     */
    public static boolean shouldShowToolbarUpNavigation(int destinationId, boolean hasDeepLinkArg) {
        return shouldShowToolbarUpNavigation(destinationId, hasDeepLinkArg, false);
    }

    /**
     * When the host dock is hidden the visible toolbar must own the way out, even on a
     * top-level destination (for example Shorts in landscape, where the dock is hidden and
     * the overlay back button is not shown). Deep-linked launches keep the back arrow too.
     */
    public static boolean shouldShowToolbarUpNavigation(
            int destinationId, boolean hasDeepLinkArg, boolean bottomNavHidden) {
        return bottomNavHidden || !isTopLevelDestination(destinationId) || hasDeepLinkArg;
    }

    /**
     * The five-tab dock stays visible on top-level tabs except while Shorts owns the full
     * screen (the tall portrait overlay or the landscape player). Shorts supplies its own
     * back control and the dock returns as soon as the viewer leaves the destination.
     */
    public static boolean shouldShowBottomNav(int destinationId, boolean shortVideoImmersive) {
        return isTopLevelDestination(destinationId)
                && !(destinationId == R.id.shortVideoFragment && shortVideoImmersive);
    }

    /**
     * Multi-backstack switching anchored at {@code inboxFragment} (rather than {@code splashFragment}),
     * preserving scroll and view state for each tab cleanly.
     */
    @NonNull
    public static NavOptions buildTabSwitchNavOptions() {
        return new NavOptions.Builder()
                .setLaunchSingleTop(true)
                .setRestoreState(true)
                .setPopUpTo(R.id.inboxFragment, false, true)
                .build();
    }
}
