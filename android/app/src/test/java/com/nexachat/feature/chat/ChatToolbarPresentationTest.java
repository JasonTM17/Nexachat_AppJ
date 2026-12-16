package com.nexachat.feature.chat;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ChatToolbarPresentationTest {
    @Test
    public void compactAiActionStaysOffNarrowToolbarWhenCallActionsAreShown() {
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 360, 1f, true));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 360, 1f, false));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 320, 1f, true));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 360, 2f, true));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(true, 360, 1f, true));
        assertTrue(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 400, 1f, true));
    }

    @Test
    public void largeTypeMovesSecondaryActionsOffTheToolbar() {
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 411, 2f));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 400, 2f));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 479, 2f));
        assertTrue(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 480, 2f));
        assertTrue(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 411, 1f));
        assertTrue(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 411, 1.49f));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(true, 411, 1f));

        assertTrue(ChatFragment.ChatToolbarPolicy.videoCallInOverflow(320, 2f));
        assertTrue(ChatFragment.ChatToolbarPolicy.videoCallInOverflow(399, 2f));
        assertFalse(ChatFragment.ChatToolbarPolicy.videoCallInOverflow(400, 2f));
        assertFalse(ChatFragment.ChatToolbarPolicy.videoCallInOverflow(411, 2f));
        assertFalse(ChatFragment.ChatToolbarPolicy.videoCallInOverflow(320, 1f));
        assertTrue(ChatFragment.ChatToolbarPolicy.videoCallToolbarAvailable(411, 2f));
        assertFalse(ChatFragment.ChatToolbarPolicy.videoCallToolbarAvailable(320, 2f));
    }

    @Test
    public void largeTypeAllowsTwoWrappedLinesForTitleAndPresence() {
        assertEquals(1, ChatFragment.ChatToolbarPolicy.toolbarTextMaxLines(1f));
        assertEquals(1, ChatFragment.ChatToolbarPolicy.toolbarTextMaxLines(1.49f));
        assertEquals(2, ChatFragment.ChatToolbarPolicy.toolbarTextMaxLines(1.5f));
        assertEquals(2, ChatFragment.ChatToolbarPolicy.toolbarTextMaxLines(2f));
    }

    @Test
    public void largeTypeReservesEnoughTitleWidthForOfflinePresenceAt320To411Dp() {
        // "Ngoại tuyến" in BodySmall at 200% measured ~145-150dp in the audit; the
        // wrapped title area must keep at least that much room (and two lines are
        // allowed) at 320dp while call and overflow stay on the bar.
        assertTrue(ChatFragment.ChatToolbarPolicy.titleViewportDp(320, false, false, 2f) >= 145);
        assertTrue(ChatFragment.ChatToolbarPolicy.titleViewportDp(360, false, false, 2f) >= 185);
        assertTrue(ChatFragment.ChatToolbarPolicy.titleViewportDp(399, false, false, 2f) >= 225);
        assertTrue(ChatFragment.ChatToolbarPolicy.titleViewportDp(400, false, false, 2f) >= 175);
        assertTrue(ChatFragment.ChatToolbarPolicy.titleViewportDp(411, false, false, 2f) >= 185);
        // Group chats also carry voice call while keeping wrapped presence readable at 200%.
        assertTrue(ChatFragment.ChatToolbarPolicy.titleViewportDp(320, true, false, 2f) >= 145);
        assertTrue(ChatFragment.ChatToolbarPolicy.titleViewportDp(320, false, false, 1f) > 0);
    }


    @Test
    public void directChatKeepsCallAndHidesGroupInfo() {
        assertTrue(ChatFragment.ChatToolbarPolicy.callAvailable(false));
        assertFalse(ChatFragment.ChatToolbarPolicy.infoAvailable(false));
        assertTrue(ChatFragment.ChatToolbarPolicy.searchAvailable());
        assertTrue(ChatFragment.ChatToolbarPolicy.summaryAvailable());
        assertTrue(ChatFragment.ChatToolbarPolicy.askAvailable(false));
        assertFalse(ChatFragment.ChatToolbarPolicy.askAvailable(true));
    }

    @Test
    public void groupChatKeepsInfoAndGroupCalls() {
        assertTrue(ChatFragment.ChatToolbarPolicy.callAvailable(true));
        assertTrue(ChatFragment.ChatToolbarPolicy.infoAvailable(true));
    }

    @Test
    public void headerAvatarStaysOnNarrowWidthAndYieldsOnlyAtLargeType() {
        assertFalse(ChatFragment.ChatToolbarPolicy.hideHeaderAvatar(1.0f));
        assertFalse(ChatFragment.ChatToolbarPolicy.hideHeaderAvatar(1.49f));
        assertTrue(ChatFragment.ChatToolbarPolicy.hideHeaderAvatar(1.5f));
    }

    @Test
    public void compactWidthBreakpointStaysAtFourHundredDp() {
        assertTrue(ChatFragment.ChatToolbarPolicy.compactToolbarActions(320));
        assertTrue(ChatFragment.ChatToolbarPolicy.compactToolbarActions(359));
        assertTrue(ChatFragment.ChatToolbarPolicy.compactToolbarActions(360));
        assertTrue(ChatFragment.ChatToolbarPolicy.compactToolbarActions(399));
        assertFalse(ChatFragment.ChatToolbarPolicy.compactToolbarActions(400));
        assertFalse(ChatFragment.ChatToolbarPolicy.compactToolbarActions(411));
    }

    @Test
    public void narrowWidthMovesDuplicateAskShortcutOutOfTheToolbar() {
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 320));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 359));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 399));
        assertTrue(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 400));
        assertTrue(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(false, 411));
        assertFalse(ChatFragment.ChatToolbarPolicy.askToolbarAvailable(true, 411));
    }

    @Test
    public void resolvedWidthPrefersTheNarrowerMeasurement() {
        assertEquals(320, ChatFragment.ChatToolbarPolicy.resolvedWidthDp(411, 320));
        assertEquals(320, ChatFragment.ChatToolbarPolicy.resolvedWidthDp(320, 411));
        assertEquals(320, ChatFragment.ChatToolbarPolicy.resolvedWidthDp(0, 320));
        assertEquals(360, ChatFragment.ChatToolbarPolicy.resolvedWidthDp(360, 0));
    }

    @Test
    public void titleMarginStartKeepsTitleClearOfHeaderAvatar() {
        int withAvatar = ChatFragment.ChatToolbarPolicy.titleMarginStartDp(false);
        assertTrue(withAvatar > 0);
        assertEquals(48, withAvatar);
        assertEquals(16, ChatFragment.ChatToolbarPolicy.titleMarginStartDp(true));
        // Navigation back button ends at ~58dp from the toolbar start (48dp touch target + icon inset).
        int toolbarNavButtonEndDp = 58;
        int titleStartDp = toolbarNavButtonEndDp + withAvatar;
        assertTrue(titleStartDp > ChatFragment.ChatToolbarPolicy.avatarOccupiedWidthEndDp());
        assertTrue(titleStartDp < 120);
    }
}
