package com.nexachat.core.ui.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import androidx.navigation.NavOptions;
import com.nexachat.R;
import org.junit.Test;
public final class BottomNavPolicyTest {

    @Test
    public void topLevelDestinationsIncludeFivePrimaryTabsAndHideDetailRoutes() {
        assertTrue(BottomNavPolicy.isTopLevelDestination(R.id.inboxFragment));
        assertTrue(BottomNavPolicy.isTopLevelDestination(R.id.publicFeedFragment));
        assertTrue(BottomNavPolicy.isTopLevelDestination(R.id.shortVideoFragment));
        assertTrue(BottomNavPolicy.isTopLevelDestination(R.id.contactsFragment));
        assertTrue(BottomNavPolicy.isTopLevelDestination(R.id.profileFragment));

        assertFalse(BottomNavPolicy.isTopLevelDestination(R.id.splashFragment));
        assertFalse(BottomNavPolicy.isTopLevelDestination(R.id.loginFragment));
        assertFalse(BottomNavPolicy.isTopLevelDestination(R.id.chatFragment));
        assertFalse(BottomNavPolicy.isTopLevelDestination(R.id.postComposeFragment));
        assertFalse(BottomNavPolicy.isTopLevelDestination(R.id.postDetailFragment));
        assertFalse(BottomNavPolicy.isTopLevelDestination(R.id.cameraCaptureFragment));
        assertFalse(BottomNavPolicy.isTopLevelDestination(R.id.mediaViewerFragment));
    }

    @Test
    public void toolbarUpNavigationHidesOnRootTabsUnlessDeepLinked() {
        assertFalse(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.publicFeedFragment, false));
        assertFalse(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.contactsFragment, false));
        assertFalse(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.profileFragment, false));
        assertFalse(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.shortVideoFragment, false));

        assertTrue(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.shortVideoFragment, true));
        assertTrue(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.chatFragment, false));
        assertTrue(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.cameraCaptureFragment, false));
    }

    @Test
    public void tabSwitchNavOptionsPreserveBackStackStateAnchoredAtInbox() {
        NavOptions options = BottomNavPolicy.buildTabSwitchNavOptions();
        assertTrue(options.shouldLaunchSingleTop());
        assertTrue(options.shouldRestoreState());
        assertTrue(options.shouldPopUpToSaveState());
        assertEquals(R.id.inboxFragment, options.getPopUpToId());
        assertFalse(options.isPopUpToInclusive());
    }

    @Test
    public void immersiveShortsHidesTheDockUntilTheViewerLeaves() {
        assertFalse(BottomNavPolicy.shouldShowBottomNav(R.id.shortVideoFragment, true));
        assertTrue(BottomNavPolicy.shouldShowBottomNav(R.id.shortVideoFragment, false));
        assertTrue(BottomNavPolicy.shouldShowBottomNav(R.id.inboxFragment, true));
        assertTrue(BottomNavPolicy.shouldShowBottomNav(R.id.publicFeedFragment, true));
        assertTrue(BottomNavPolicy.shouldShowBottomNav(R.id.contactsFragment, true));
        assertTrue(BottomNavPolicy.shouldShowBottomNav(R.id.profileFragment, true));
        assertFalse(BottomNavPolicy.shouldShowBottomNav(R.id.postDetailFragment, false));
        assertFalse(BottomNavPolicy.shouldShowBottomNav(R.id.chatFragment, false));
    }

    @Test
    public void hiddenDockAlwaysLeavesVisibleToolbarUpNavigationOnTopLevelTabs() {
        // Default: top-level tabs without a deep link keep the bare title bar when the dock is there.
        assertFalse(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.shortVideoFragment, false, false));
        // Shorts landscape hides the dock, so the toolbar owns the visible way out.
        assertTrue(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.shortVideoFragment, false, true));
        assertTrue(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.shortVideoFragment, true, true));
        assertTrue(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.inboxFragment, false, true));
        // Deep links and detail routes keep their existing behavior.
        assertTrue(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.shortVideoFragment, true, false));
        assertTrue(BottomNavPolicy.shouldShowToolbarUpNavigation(R.id.chatFragment, false, false));
    }
}
