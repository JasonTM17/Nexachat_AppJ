package com.nexachat.feature.chat;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.feature.chat.model.ChatToolbarPolicy;
public final class ChatToolbarPresentationTest {
    @Test
    public void secondaryToolbarActionsNeverSqueezeTheTitleOnPhones() {
        // UX-01: at 411dp/1.0x four 48dp actions left ~111dp for the title.
        // Phone widths where overflow + call + video would break the readable
        // title budget move video and Ask into the overflow menu instead.
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 360, 1f, true));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 360, 1f, false));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 320, 1f, true));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 360, 2f, true));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 411, 1f));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 411, 1.3f));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(true, 360, 1f, true));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 400, 1f, true));
        assertFalse("Ask stays reachable in overflow, not on the bar, below the wide breakpoint",
                ChatToolbarPolicy.askToolbarAvailable(false, 480, 2f));
        assertTrue("wide tablets have room for Ask beside the title",
                ChatToolbarPolicy.askToolbarAvailable(false, 640, 1f));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 480, 1f));
        assertTrue(ChatToolbarPolicy.askAvailable(false));
        assertFalse(ChatToolbarPolicy.askAvailable(true));
    }

    @Test
    public void videoCallMovesToOverflowWhenTheTitleNeedsItsSlot() {
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(320, 1f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(343, 1f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(360, 1f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(400, 1f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(411, 1f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(480, 2f));
        // 1.3x on a 411dp phone: avatar hidden, title keeps 239dp.
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(411, 1.3f));
        assertTrue(ChatToolbarPolicy.videoCallInOverflow(411, 1.5f));
        // Wider windows keep video on the bar once the title budget still holds.
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(420, 1f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(480, 1f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(480, 1.3f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(480, 1.5f));
        assertFalse(ChatToolbarPolicy.videoCallInOverflow(0, 1f));
        assertTrue(ChatToolbarPolicy.videoCallToolbarAvailable(480, 1f));
        assertFalse(ChatToolbarPolicy.videoCallToolbarAvailable(411, 1f));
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
    public void titleViewportKeepsReadableWidthAt411dp360dpAndLargeType() {
        // 411dp default: overflow + call on the bar, video + Ask in overflow -> 207dp.
        assertEquals(207, ChatToolbarPolicy.titleViewportDp(411, false, false, 1f));
        assertEquals(207, ChatToolbarPolicy.titleViewportDp(411, true, false, 1f));
        // 360dp default: 156dp, up from 60dp with four actions.
        assertEquals(156, ChatToolbarPolicy.titleViewportDp(360, false, false, 1f));
        // 320dp default: 116dp, up from 20dp.
        assertEquals(116, ChatToolbarPolicy.titleViewportDp(320, false, false, 1f));
        // 1.3x / 1.5x hide the avatar and demote both secondary actions.
        assertEquals(239, ChatToolbarPolicy.titleViewportDp(411, false, false, 1.3f));
        assertEquals(239, ChatToolbarPolicy.titleViewportDp(411, false, false, 1.5f));
        assertEquals(188, ChatToolbarPolicy.titleViewportDp(360, false, false, 1.3f));
        assertEquals(148, ChatToolbarPolicy.titleViewportDp(320, false, false, 2f));
        // Wide windows add video back first, then Ask, while staying above the budget.
        assertEquals(228, ChatToolbarPolicy.titleViewportDp(480, false, true, 1f));
        assertEquals(180, ChatToolbarPolicy.titleViewportDp(480, false, false, 1f));
        assertEquals(340, ChatToolbarPolicy.titleViewportDp(640, false, false, 1f));
        assertEquals(372, ChatToolbarPolicy.titleViewportDp(640, false, false, 2f));
        assertTrue(ChatToolbarPolicy.titleViewportDp(411, false, false, 1f)
                >= ChatToolbarPolicy.requiredTitleDp(1f));
        assertTrue(ChatToolbarPolicy.titleViewportDp(411, false, false, 1.3f)
                >= ChatToolbarPolicy.requiredTitleDp(1.3f));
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
    public void headerAvatarYieldsAtLargeTypeScale13() {
        assertFalse(ChatToolbarPolicy.hideHeaderAvatar(1.0f));
        assertFalse(ChatToolbarPolicy.hideHeaderAvatar(1.29f));
        assertTrue(ChatToolbarPolicy.hideHeaderAvatar(1.3f));
        assertTrue(ChatToolbarPolicy.hideHeaderAvatar(1.49f));
        assertTrue(ChatToolbarPolicy.hideHeaderAvatar(1.5f));
        assertTrue(ChatToolbarPolicy.hideHeaderAvatar(2.0f));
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
    public void askShortcutStaysInOverflowOnNarrowAndLargeTypeWidths() {
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 320));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 359));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 399));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 400));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 411));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(true, 411));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(true, 640));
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
