package com.nexachat.feature.chat;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ChatToolbarPresentationTest {
    @Test
    public void compactAiActionStaysOffNarrowToolbarWhenCallActionsAreShown() {
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 360, 1f, true));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 360, 1f, false));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 320, 1f, true));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 360, 2f, true));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(true, 360, 1f, true));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 400, 1f, true));
    }

    @Test
    public void largeTypeMovesSecondaryActionsOffTheToolbar() {
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 411, 2f));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 400, 2f));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 479, 2f));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 480, 2f));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 411, 1f));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 411, 1.49f));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(true, 411, 1f));

        assertTrue(ChatToolbarPolicy.videoCallInOverflow(320, 2f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(360, 1f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(375, 1f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(383, 1f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(384, 1f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(393, 1f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(399, 1f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(400, 2f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(399, 2f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(393, 2f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(411, 2f));
        assertTrue(ChatToolbarPolicy.videoCallToolbarAvailable(411, 2f));
        assertTrue(ChatToolbarPolicy.videoCallToolbarAvailable(393, 1f));
        assertFalse(ChatToolbarPolicy.videoCallToolbarAvailable(343, 1f));
        assertFalse(ChatToolbarPolicy.videoCallToolbarAvailable(320, 2f));
    }

    @Test
    public void largeTypeAllowsTwoWrappedLinesForTitleAndPresence() {
        assertEquals(1, ChatToolbarPolicy.toolbarTextMaxLines(1f));
        assertEquals(1, ChatToolbarPolicy.toolbarTextMaxLines(1.49f));
        assertEquals(2, ChatToolbarPolicy.toolbarTextMaxLines(1.5f));
        assertEquals(2, ChatToolbarPolicy.toolbarTextMaxLines(2f));
    }

    @Test
    public void headerDescriptionCombinesTitleAndSubtitleWithoutEmptySeparators() {
        assertEquals("Lan, Online", ChatToolbarPolicy.headerDescription("Lan", "Online"));
        assertEquals("Lan", ChatToolbarPolicy.headerDescription("Lan", " "));
        assertEquals("Online", ChatToolbarPolicy.headerDescription(null, "Online"));
        assertEquals("", ChatToolbarPolicy.headerDescription("", ""));
    }

    @Test
    public void largeTypeReservesEnoughTitleWidthForOfflinePresenceAt320To411Dp() {
        // "Ngoại tuyến" in BodySmall at 200% measured ~145-150dp in the audit; the
        // wrapped title area must keep at least that much room (and two lines are
        // allowed) at 320dp while call and overflow stay on the bar.
        assertTrue(ChatToolbarPolicy.titleViewportDp(320, false, false, 2f) >= 145);
        assertTrue(ChatToolbarPolicy.titleViewportDp(360, false, false, 2f) >= 185);
        assertTrue(ChatToolbarPolicy.titleViewportDp(399, false, false, 2f) >= 225);
        assertTrue(ChatToolbarPolicy.titleViewportDp(400, false, false, 2f) >= 175);
        assertTrue(ChatToolbarPolicy.titleViewportDp(411, false, false, 2f) >= 185);
        // Group chats also carry voice call while keeping wrapped presence readable at 200%.
        assertTrue(ChatToolbarPolicy.titleViewportDp(320, true, false, 2f) >= 145);
        assertTrue(ChatToolbarPolicy.titleViewportDp(320, false, false, 1f) > 0);
    }


    @Test
    public void directChatKeepsCallAndHidesGroupInfo() {
        assertTrue(ChatToolbarPolicy.callAvailable(false));
        assertFalse(ChatToolbarPolicy.infoAvailable(false));
        assertTrue(ChatToolbarPolicy.searchAvailable());
        assertTrue(ChatToolbarPolicy.summaryAvailable());
        assertTrue(ChatToolbarPolicy.askAvailable(false));
        assertFalse(ChatToolbarPolicy.askAvailable(true));
    }

    @Test
    public void groupChatKeepsInfoAndGroupCalls() {
        assertTrue(ChatToolbarPolicy.callAvailable(true));
        assertTrue(ChatToolbarPolicy.infoAvailable(true));
    }

    @Test
    public void headerAvatarStaysOnNarrowWidthAndYieldsOnlyAtLargeType() {
        assertFalse(ChatToolbarPolicy.hideHeaderAvatar(1.0f));
        assertFalse(ChatToolbarPolicy.hideHeaderAvatar(1.49f));
        assertTrue(ChatToolbarPolicy.hideHeaderAvatar(1.5f));
    }

    @Test
    public void toolbarClickActionIsLabeledForGroupInfoAndPeerProfile() {
        assertEquals(com.nexachat.R.string.cd_group_info,
                ChatToolbarPolicy.titleClickLabelRes(true));
        assertEquals(com.nexachat.R.string.cd_view_profile,
                ChatToolbarPolicy.titleClickLabelRes(false));
    }

    @Test
    public void compactWidthBreakpointStaysAtFourHundredDp() {
        assertTrue(ChatToolbarPolicy.compactToolbarActions(320));
        assertTrue(ChatToolbarPolicy.compactToolbarActions(359));
        assertTrue(ChatToolbarPolicy.compactToolbarActions(360));
        assertTrue(ChatToolbarPolicy.compactToolbarActions(399));
        assertFalse(ChatToolbarPolicy.compactToolbarActions(400));
        assertFalse(ChatToolbarPolicy.compactToolbarActions(411));
    }

    @Test
    public void narrowWidthMovesDuplicateAskShortcutOutOfTheToolbar() {
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 320));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 359));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 399));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 400));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 411));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(true, 411));
    }

    @Test
    public void resolvedWidthPrefersTheNarrowerMeasurement() {
        assertEquals(320, ChatToolbarPolicy.resolvedWidthDp(411, 320));
        assertEquals(320, ChatToolbarPolicy.resolvedWidthDp(320, 411));
        assertEquals(320, ChatToolbarPolicy.resolvedWidthDp(0, 320));
        assertEquals(360, ChatToolbarPolicy.resolvedWidthDp(360, 0));
    }

    @Test
    public void titleMarginStartKeepsTitleClearOfHeaderAvatar() {
        int withAvatar = ChatToolbarPolicy.titleMarginStartDp(false);
        assertTrue(withAvatar > 0);
        assertEquals(48, withAvatar);
        assertEquals(16, ChatToolbarPolicy.titleMarginStartDp(true));
        // Navigation back button ends at ~58dp from the toolbar start (48dp touch target + icon inset).
        int toolbarNavButtonEndDp = 58;
        int titleStartDp = toolbarNavButtonEndDp + withAvatar;
        assertTrue(titleStartDp > ChatToolbarPolicy.avatarOccupiedWidthEndDp());
        assertTrue(titleStartDp < 120);
    }
}
