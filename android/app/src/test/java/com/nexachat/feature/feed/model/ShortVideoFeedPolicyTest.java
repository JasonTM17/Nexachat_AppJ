package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import android.view.View;
import com.nexachat.R;
import com.nexachat.feature.feed.model.ShortVideoFeedPolicy.FeedMode;
import org.junit.Test;
/** Pure decisions for the Shorts For You / Following feed tabs and request epoch. */
public final class ShortVideoFeedPolicyTest {

    @Test
    public void defaultsToForYouAndMapsWireRoundTrip() {
        assertEquals(FeedMode.FOR_YOU,
                ShortVideoFeedPolicy.resolveLaunchMode(true, false, null, null));
        assertEquals(FeedMode.FOR_YOU,
                ShortVideoFeedPolicy.resolveLaunchMode(false, false, null, null));
        assertFalse(FeedMode.FOR_YOU.followingOnly());
        assertTrue(FeedMode.FOLLOWING.followingOnly());
        assertEquals("FOR_YOU", FeedMode.FOR_YOU.wire());
        assertEquals("FOLLOWING", FeedMode.FOLLOWING.wire());
        assertEquals(FeedMode.FOLLOWING, FeedMode.fromWire("following"));
        assertEquals(FeedMode.FOR_YOU, FeedMode.fromWire(" FOR_YOU "));
        assertNull(FeedMode.fromWire(null));
        assertNull(FeedMode.fromWire("unknown"));
    }

    @Test
    public void freshDeepLinkAlwaysOpensForYou() {
        assertEquals(FeedMode.FOR_YOU, ShortVideoFeedPolicy.resolveLaunchMode(
                true, true, "FOLLOWING", FeedMode.FOLLOWING));
        String clip = "940c06e9-3d31-42c9-90d6-a2565912d3e9";
        assertTrue(ShortVideoFeedPolicy.resolvesDeepLink(clip, FeedMode.FOR_YOU));
        assertFalse("deep-link arguments never resolve inside Following",
                ShortVideoFeedPolicy.resolvesDeepLink(clip, FeedMode.FOLLOWING));
        assertFalse(ShortVideoFeedPolicy.resolvesDeepLink(" ", FeedMode.FOR_YOU));
        assertFalse(ShortVideoFeedPolicy.resolvesDeepLink(null, FeedMode.FOR_YOU));
    }

    @Test
    public void onlyAnUnrestoredUnresolvedLaunchCountsAsFresh() {
        assertTrue(ShortVideoFeedPolicy.isFreshLaunch(false, false));
        assertFalse("saved view state (rotation/process death) is a restore",
                ShortVideoFeedPolicy.isFreshLaunch(true, false));
        assertFalse("retained history means the launch was already resolved",
                ShortVideoFeedPolicy.isFreshLaunch(false, true));
        assertFalse(ShortVideoFeedPolicy.isFreshLaunch(true, true));
    }

    @Test
    public void launchModeMatrixKeepsFollowingAcrossBackStackRecreationAndRestore() {
        // Fresh cold-start deep link still opens For You.
        boolean freshDeepLink = ShortVideoFeedPolicy.isFreshLaunch(false, false);
        assertTrue(freshDeepLink);
        assertEquals(FeedMode.FOR_YOU, ShortVideoFeedPolicy.resolveLaunchMode(
                freshDeepLink, true, null, null));
        assertEquals(FeedMode.FOR_YOU, ShortVideoFeedPolicy.resolveLaunchMode(
                freshDeepLink, true, "FOLLOWING", FeedMode.FOLLOWING));

        // Back-stack view re-creation: savedInstanceState == null, ViewModel retained
        // (launch resolved), and the fragment arguments still carry clipPostId.
        boolean backStackRecreate = ShortVideoFeedPolicy.isFreshLaunch(false, true);
        assertFalse(backStackRecreate);
        assertEquals("Following survives returning from Original/PostDetail/Share",
                FeedMode.FOLLOWING, ShortVideoFeedPolicy.resolveLaunchMode(
                        backStackRecreate, true, null, FeedMode.FOLLOWING));
        assertTrue(ShortVideoFeedPolicy.followingOnly(FeedMode.FOLLOWING));

        // Rotation restore: saved state + retained ViewModel, deep-link arg ignored.
        boolean rotation = ShortVideoFeedPolicy.isFreshLaunch(true, true);
        assertFalse(rotation);
        assertEquals(FeedMode.FOLLOWING, ShortVideoFeedPolicy.resolveLaunchMode(
                rotation, true, "FOLLOWING", FeedMode.FOLLOWING));

        // Process-death restore: saved state present, fresh ViewModel (unresolved marker).
        boolean processRestore = ShortVideoFeedPolicy.isFreshLaunch(true, false);
        assertFalse(processRestore);
        assertEquals(FeedMode.FOLLOWING, ShortVideoFeedPolicy.resolveLaunchMode(
                processRestore, true, "FOLLOWING", null));
    }

    @Test
    public void openedViaDeepLinkIsOnlyTrueForFreshLaunchView() {
        String clip = "940c06e9-3d31-42c9-90d6-a2565912d3e9";
        assertTrue(ShortVideoFeedPolicy.openedViaDeepLink(true, clip));
        assertFalse("rotation/process-death recreated views drop deep-link chrome",
                ShortVideoFeedPolicy.openedViaDeepLink(false, clip));
        assertFalse("back-stack view re-creation drops deep-link chrome",
                ShortVideoFeedPolicy.openedViaDeepLink(false, clip));
        assertFalse(ShortVideoFeedPolicy.openedViaDeepLink(true, null));
        assertFalse(ShortVideoFeedPolicy.openedViaDeepLink(true, " "));
    }

    @Test
    public void restoredModeSurvivesRotationAndProcessDeathButDeepLinkDoesNotOverrideIt() {
        assertEquals(FeedMode.FOLLOWING, ShortVideoFeedPolicy.resolveLaunchMode(
                false, true, "FOLLOWING", FeedMode.FOR_YOU));
        assertEquals(FeedMode.FOLLOWING, ShortVideoFeedPolicy.resolveLaunchMode(
                false, false, null, FeedMode.FOLLOWING));
        assertEquals(FeedMode.FOR_YOU, ShortVideoFeedPolicy.resolveLaunchMode(
                false, false, "garbage", FeedMode.FOR_YOU));
        assertEquals(FeedMode.FOR_YOU, ShortVideoFeedPolicy.resolveLaunchMode(
                false, false, "FOR_YOU", FeedMode.FOLLOWING));
    }

    @Test
    public void tabOrderIsFollowingThenForYouWithForYouDefault() {
        assertEquals(0, ShortVideoFeedPolicy.tabIndex(FeedMode.FOLLOWING));
        assertEquals(1, ShortVideoFeedPolicy.tabIndex(FeedMode.FOR_YOU));
        assertEquals(FeedMode.FOLLOWING,
                ShortVideoFeedPolicy.modeForTab(ShortVideoFeedPolicy.TAB_FOLLOWING));
        assertEquals(FeedMode.FOR_YOU,
                ShortVideoFeedPolicy.modeForTab(ShortVideoFeedPolicy.TAB_FOR_YOU));
        FeedMode launch = ShortVideoFeedPolicy.resolveLaunchMode(true, false, null, null);
        assertEquals(ShortVideoFeedPolicy.TAB_FOR_YOU, ShortVideoFeedPolicy.tabIndex(launch));
    }

    @Test
    public void followingOnlyMatchesMode() {
        assertFalse(ShortVideoFeedPolicy.followingOnly(FeedMode.FOR_YOU));
        assertTrue(ShortVideoFeedPolicy.followingOnly(FeedMode.FOLLOWING));
    }

    @Test
    public void emptyStatesAreModeSpecificAndFollowingOffersActionOnlyWhenExhaustedEmpty() {
        assertEquals(R.string.short_video_empty,
                ShortVideoFeedPolicy.emptyMessage(FeedMode.FOR_YOU));
        assertEquals(R.string.short_video_empty_following,
                ShortVideoFeedPolicy.emptyMessage(FeedMode.FOLLOWING));
        assertFalse(ShortVideoFeedPolicy.showsFollowingEmptyAction(FeedMode.FOR_YOU, true, false));
        assertTrue(ShortVideoFeedPolicy.showsFollowingEmptyAction(FeedMode.FOLLOWING, true, false));
        assertFalse(ShortVideoFeedPolicy.showsFollowingEmptyAction(FeedMode.FOLLOWING, false, false));
        assertFalse(ShortVideoFeedPolicy.showsFollowingEmptyAction(FeedMode.FOLLOWING, true, true));
    }

    @Test
    public void dpadMovesBetweenTabsWithoutWrappingPastTheEnds() {
        assertEquals(ShortVideoFeedPolicy.TAB_FOLLOWING, ShortVideoFeedPolicy.moveTab(1, -1));
        assertEquals(ShortVideoFeedPolicy.TAB_FOR_YOU, ShortVideoFeedPolicy.moveTab(0, 1));
        assertEquals(-1, ShortVideoFeedPolicy.moveTab(0, -1));
        assertEquals(-1, ShortVideoFeedPolicy.moveTab(1, 1));
        assertEquals(-1, ShortVideoFeedPolicy.moveTab(0, 0));
    }

    @Test
    public void tabSelectionSetsViewSelectedForAccessibilityAndStateDrawables() {
        View following = mock(View.class);
        View forYou = mock(View.class);
        ShortVideoFeedPolicy.applyTabSelection(following, forYou, FeedMode.FOR_YOU);
        verify(forYou).setSelected(true);
        verify(following).setSelected(false);
    }

    @Test
    public void followingSelectionMarksFollowingTabSelected() {
        View following = mock(View.class);
        View forYou = mock(View.class);
        ShortVideoFeedPolicy.applyTabSelection(following, forYou, FeedMode.FOLLOWING);
        verify(following).setSelected(true);
        verify(forYou).setSelected(false);
    }

    @Test
    public void epochInvalidatesEarlierRequestsAndKeepsNewerTokensValid() {
        ShortVideoFeedPolicy.Epoch epoch = new ShortVideoFeedPolicy.Epoch();
        int first = epoch.current();
        assertTrue(epoch.isCurrent(first));
        int next = epoch.next();
        assertFalse(epoch.isCurrent(first));
        assertTrue(epoch.isCurrent(next));
        assertTrue(ShortVideoFeedPolicy.MAX_EMPTY_PAGES >= 1);
    }
}
