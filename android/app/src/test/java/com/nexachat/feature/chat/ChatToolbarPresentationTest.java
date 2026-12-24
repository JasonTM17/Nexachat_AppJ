package com.nexachat.feature.chat;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.feature.chat.model.ChatToolbarPolicy;
public final class ChatToolbarPresentationTest {
    @Test
    public void askAndVideoCallStayOnToolbarForDirectAndGroupChats() {
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 360, 1f, true));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 360, 1f, false));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 320, 1f, true));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 360, 2f, true));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(true, 360, 1f, true));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 400, 1f, true));
    }

    @Test
    public void askAndVideoCallStayVisibleAcrossPhoneWidthsAndFontScales() {
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 411, 2f));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 400, 2f));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 479, 2f));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 480, 2f));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 411, 1f));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 411, 1.49f));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(true, 411, 1f));

        assertFalse(ChatToolbarPolicy.videoCallInOverflow(320, 2f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(399, 2f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(400, 2f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(411, 2f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(320, 1f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(343, 1f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(400, 1f));
        assertTrue(ChatToolbarPolicy.videoCallToolbarAvailable(411, 2f));
        assertTrue(ChatToolbarPolicy.videoCallToolbarAvailable(343, 1f));
        assertTrue(ChatToolbarPolicy.videoCallToolbarAvailable(320, 2f));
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
    public void titleViewportAccountsForAllAlwaysVisibleToolbarActions() {
        // With overflow, call, video call, and Ask all kept visible (4 x 48dp),
        // the viewport shrinks deterministically by width while staying non-negative.
        assertEquals(52, ChatToolbarPolicy.titleViewportDp(320, false, false, 2f));
        assertEquals(92, ChatToolbarPolicy.titleViewportDp(360, false, false, 2f));
        assertEquals(131, ChatToolbarPolicy.titleViewportDp(399, false, false, 2f));
        assertEquals(132, ChatToolbarPolicy.titleViewportDp(400, false, false, 2f));
        assertEquals(143, ChatToolbarPolicy.titleViewportDp(411, false, false, 2f));
        // Group chats carry the exact same action rail as direct chats.
        assertEquals(52, ChatToolbarPolicy.titleViewportDp(320, true, false, 2f));
        // E2EE hides Ask, returning one 48dp slot to the title.
        assertEquals(100, ChatToolbarPolicy.titleViewportDp(320, false, true, 2f));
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
    public void askShortcutStaysOnToolbarOnNarrowWidthsWhenNotEncrypted() {
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 320));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 359));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 399));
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
