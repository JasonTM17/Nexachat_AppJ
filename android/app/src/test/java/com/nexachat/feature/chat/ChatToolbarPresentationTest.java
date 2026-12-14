package com.nexachat.feature.chat;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class ChatToolbarPresentationTest {
    @Test public void largeTypeOnlyCompactsPassivePresenceOnNarrowScreens() {
        int offline = com.nexachat.R.string.presence_offline;
        assertTrue(ChatFragment.ChatToolbarPolicy.compactPresence(320, 2f, offline));
        assertFalse(ChatFragment.ChatToolbarPolicy.compactPresence(412, 2f, offline));
        assertFalse(ChatFragment.ChatToolbarPolicy.compactPresence(320, 1f, offline));
        assertFalse(ChatFragment.ChatToolbarPolicy.compactPresence(320, 2f, com.nexachat.R.string.chat_offline));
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
    public void groupChatKeepsInfoAndHidesDirectCall() {
        assertFalse(ChatFragment.ChatToolbarPolicy.callAvailable(true));
        assertTrue(ChatFragment.ChatToolbarPolicy.infoAvailable(true));
    }

    @Test
    public void headerAvatarStaysOnNarrowWidthAndYieldsOnlyAtLargeType() {
        assertFalse(ChatFragment.ChatToolbarPolicy.hideHeaderAvatar(1.0f));
        assertFalse(ChatFragment.ChatToolbarPolicy.hideHeaderAvatar(1.49f));
        assertTrue(ChatFragment.ChatToolbarPolicy.hideHeaderAvatar(1.5f));
    }

    @Test
    public void compactWidthMovesVideoOutOfTheToolbar() {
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
