package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.feature.chat.model.ChatMenuPolicy.Action;
import com.nexachat.feature.chat.model.ChatMenuPolicy.LocalInbox;
import java.util.List;
import org.junit.Test;
public final class ChatMenuPolicyTest {

    private static final long NOW = 1_700_000_000_000L;

    @Test
    public void hydratedArchivedGroupRowWinsOverDefaultChatState() {
        // First open of an archived group: the inbox row is hydrated while the
        // chat UiState still carries its defaults.
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(
                conversation("GROUP", false, false, true, false, null),
                false, false, false, NOW);

        assertTrue(flags.group);
        assertTrue(flags.archived);
        assertFalse(flags.pinned);
        assertFalse(flags.e2ee);
        assertFalse(flags.muted);
    }

    @Test
    public void staleChatStateCannotOverrideAHydratedRow() {
        // After a toggle the chat state can lag the row, so a hydrated row wins
        // even when the state flags disagree upward.
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                true, true, true, NOW);

        assertFalse(flags.group);
        assertFalse(flags.pinned);
        assertFalse(flags.e2ee);
    }

    @Test
    public void missingRowFallsBackToChatState() {
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(
                null, true, true, true, NOW);

        assertTrue(flags.group);
        assertTrue(flags.pinned);
        assertTrue(flags.e2ee);
        // Mute and archive exist only on the row; without it they read false.
        assertFalse(flags.muted);
        assertFalse(flags.archived);
    }

    @Test
    public void missingRowAndMissingStateResolvesAllFalse() {
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(
                null, false, false, false, NOW);

        assertFalse(flags.group);
        assertFalse(flags.pinned);
        assertFalse(flags.e2ee);
        assertFalse(flags.muted);
        assertFalse(flags.archived);
    }

    @Test
    public void groupFlagFollowsTheRowType() {
        assertTrue(ChatMenuPolicy.resolve(
                conversation("GROUP", false, false, false, false, null),
                false, false, false, NOW).group);
        assertFalse(ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                false, false, false, NOW).group);
    }

    @Test
    public void e2eeFlagFollowsTheRowThenTheState() {
        assertTrue(ChatMenuPolicy.resolve(
                conversation("DIRECT", false, true, false, false, null),
                false, false, false, NOW).e2ee);
        // A hydrated row reporting clear wins over a stale state flag.
        assertFalse(ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                false, false, true, NOW).e2ee);
        // Without the row the state flag still applies.
        assertTrue(ChatMenuPolicy.resolve(
                null, false, false, true, NOW).e2ee);
    }

    @Test
    public void e2eePredicateLetsTheRowWinOverTheState() {
        assertTrue(ChatMenuPolicy.e2ee(
                conversation("DIRECT", false, true, false, false, null), false));
        assertFalse(ChatMenuPolicy.e2ee(
                conversation("DIRECT", false, false, false, false, null), true));
        assertTrue(ChatMenuPolicy.e2ee(null, true));
        assertFalse(ChatMenuPolicy.e2ee(null, false));
    }

    @Test
    public void pinFlagFollowsTheRowThenTheState() {
        assertTrue(ChatMenuPolicy.resolve(
                conversation("DIRECT", true, false, false, false, null),
                false, false, false, NOW).pinned);
        assertFalse(ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                false, true, false, NOW).pinned);
        assertTrue(ChatMenuPolicy.resolve(
                null, false, true, false, NOW).pinned);
    }

    @Test
    public void mutedRowReadsItsExpiryAgainstTheClock() {
        assertTrue(ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, true, NOW + 1_000L),
                false, false, false, NOW).muted);
        assertFalse(ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, true, NOW - 1_000L),
                false, false, false, NOW).muted);
    }

    @Test
    public void pinLabelAndActionReadTheSameResolvedFlag() {
        // The label the menu shows and the mutation the tap sends are both
        // derived from flags.pinned, so they can never disagree.
        ChatMenuPolicy.Flags pinned = ChatMenuPolicy.resolve(
                conversation("DIRECT", true, false, false, false, null),
                false, false, false, NOW);
        assertEquals(R.string.action_unpin_conversation,
                ChatMenuPolicy.pinLabelRes(pinned));
        assertFalse(pinned.pinTarget());

        ChatMenuPolicy.Flags unpinned = ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                false, true, false, NOW);
        assertEquals(R.string.action_pin_conversation,
                ChatMenuPolicy.pinLabelRes(unpinned));
        assertTrue(unpinned.pinTarget());
    }

    @Test
    public void askMovesToOverflowOnPhonesSoTheTitleStaysReadable() {
        // UX-01: Ask is demoted to the overflow menu whenever keeping its 48dp toolbar
        // slot would truncate the conversation title (phones, compact and large type).
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 320));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 399));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 400));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(false, 411));
        assertFalse(ChatToolbarPolicy.askToolbarAvailable(true, 480));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 480));
        assertTrue(ChatToolbarPolicy.askToolbarAvailable(false, 640));
        assertTrue("the overflow still carries Ask for non-encrypted chats",
                ChatMenuPolicy.items(
                        ChatMenuPolicy.resolve(null, false, false, false, NOW),
                        new ChatMenuPolicy.Controls(false, true, null, false),
                        true, true, LocalInbox.VISIBLE)
                        .contains(new ChatMenuPolicy.Item(R.string.chat_ask_ai, Action.ASK)));
    }

    @Test
    public void encryptedPeerKeepsSearchAndReportingButNoServerSideAiOrScheduledSend() {
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(null, false, false, true, NOW);
        List<ChatMenuPolicy.Item> items = ChatMenuPolicy.items(flags,
                new ChatMenuPolicy.Controls(false, true, "peer", true),
                true, true, LocalInbox.HIDDEN);

        assertEquals(new ChatMenuPolicy.Item(R.string.cd_video_call, Action.VIDEO_CALL), items.get(0));
        assertTrue(items.contains(new ChatMenuPolicy.Item(R.string.unblock_user, Action.UNBLOCK_PEER)));
        assertTrue(items.contains(new ChatMenuPolicy.Item(R.string.chat_restore_local, Action.RESTORE_LOCAL)));
        assertTrue(items.contains(new ChatMenuPolicy.Item(R.string.action_report, Action.REPORT)));
        assertTrue(items.contains(new ChatMenuPolicy.Item(R.string.cd_search_in_chat, Action.SEARCH)));
        assertFalse(has(items, Action.ASK, Action.SUMMARY, Action.SCHEDULED,
                Action.BLOCK_PEER, Action.REMOVE_LOCAL, Action.GROUP_AVATAR));
    }

    @Test
    public void hydratedGroupRequiresLiveAdminRightsForAvatarAndTimer() {
        ChatMenuPolicy.Flags group = ChatMenuPolicy.resolve(
                conversation("GROUP", true, false, false, true, null), false, false, true, NOW);
        List<ChatMenuPolicy.Item> member = ChatMenuPolicy.items(group,
                new ChatMenuPolicy.Controls(true, false, "stale-peer", false),
                false, false, LocalInbox.UNAVAILABLE);
        assertTrue(member.contains(new ChatMenuPolicy.Item(R.string.unmute, Action.MUTE)));
        assertTrue(member.contains(new ChatMenuPolicy.Item(R.string.action_unpin_conversation, Action.PIN)));
        assertTrue(member.contains(new ChatMenuPolicy.Item(R.string.chat_ask_ai, Action.ASK)));
        assertTrue(member.contains(new ChatMenuPolicy.Item(R.string.summary_overflow_action, Action.SUMMARY)));
        assertTrue(member.contains(new ChatMenuPolicy.Item(R.string.scheduled_menu_title, Action.SCHEDULED)));
        assertFalse(has(member, Action.GROUP_AVATAR, Action.DISAPPEARING, Action.REPORT,
                Action.COLOR, Action.VIDEO_CALL, Action.REMOVE_LOCAL, Action.RESTORE_LOCAL));

        List<ChatMenuPolicy.Item> admin = ChatMenuPolicy.items(group,
                new ChatMenuPolicy.Controls(true, true, null, false), false, true, LocalInbox.VISIBLE);
        assertTrue(admin.contains(new ChatMenuPolicy.Item(R.string.group_change_avatar, Action.GROUP_AVATAR)));
        assertTrue(admin.contains(new ChatMenuPolicy.Item(R.string.disappearing_menu_title, Action.DISAPPEARING)));
        assertTrue(admin.contains(new ChatMenuPolicy.Item(R.string.chat_remove_local, Action.REMOVE_LOCAL)));
        assertFalse(has(admin, Action.RESTORE_LOCAL));

        List<ChatMenuPolicy.Item> pending = ChatMenuPolicy.items(group,
                new ChatMenuPolicy.Controls(false, true, null, false), false, true, LocalInbox.VISIBLE);
        assertFalse(has(pending, Action.GROUP_AVATAR));
    }

    @Test
    public void encryptionMenuItemFollowsRuntimePolicyForDirectChatsOnly() {
        ChatMenuPolicy.Flags direct = ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null), false, false, false, NOW);
        ChatMenuPolicy.Flags group = ChatMenuPolicy.resolve(
                conversation("GROUP", false, false, false, false, null), true, false, false, NOW);
        ChatMenuPolicy.Controls controls = new ChatMenuPolicy.Controls(false, false, "peer", false);

        assertTrue(has(ChatMenuPolicy.items(direct, controls, false, true, LocalInbox.VISIBLE, true),
                Action.ENCRYPTION));
        assertFalse(has(ChatMenuPolicy.items(direct, controls, false, true, LocalInbox.VISIBLE, false),
                Action.ENCRYPTION));
        assertFalse(has(ChatMenuPolicy.items(group, controls, false, true, LocalInbox.VISIBLE, true),
                Action.ENCRYPTION));
    }

    @Test
    public void draftScheduleEntryAppearsForNonE2eeAndUsesScheduleEditorTitle() {
        ChatMenuPolicy.Flags plain = ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                false, false, false, NOW);
        List<ChatMenuPolicy.Item> plainItems = ChatMenuPolicy.items(plain,
                new ChatMenuPolicy.Controls(false, false, "peer", false),
                false, true, ChatMenuPolicy.LocalInbox.VISIBLE);
        assertTrue(plainItems.contains(new ChatMenuPolicy.Item(
                R.string.scheduled_editor_title, Action.SCHEDULE_DRAFT)));
        assertTrue(plainItems.contains(new ChatMenuPolicy.Item(
                R.string.scheduled_menu_title, Action.SCHEDULED)));
        int draftIdx = -1;
        int scheduledIdx = -1;
        int muteIdx = -1;
        for (int i = 0; i < plainItems.size(); i++) {
            Action action = plainItems.get(i).action();
            if (action == Action.SCHEDULE_DRAFT) draftIdx = i;
            if (action == Action.SCHEDULED) scheduledIdx = i;
            if (action == Action.MUTE) muteIdx = i;
        }
        assertTrue("schedule draft must sit next to scheduled list", draftIdx >= 0 && scheduledIdx == draftIdx + 1);
        assertTrue("schedule entries must sit above the fold before Mute", muteIdx > scheduledIdx);

        ChatMenuPolicy.Flags e2ee = ChatMenuPolicy.resolve(null, false, false, true, NOW);
        assertFalse(has(ChatMenuPolicy.items(e2ee,
                        new ChatMenuPolicy.Controls(false, false, "peer", false),
                        false, true, ChatMenuPolicy.LocalInbox.VISIBLE),
                ChatMenuPolicy.Action.SCHEDULE_DRAFT));
    }

    @Test
    public void scheduleDraftHiddenWhileEditingButScheduledListRemains() {
        ChatMenuPolicy.Flags plain = ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                false, false, false, NOW);
        ChatMenuPolicy.Controls controls = new ChatMenuPolicy.Controls(false, true, "peer", false);
        List<ChatMenuPolicy.Item> editing = ChatMenuPolicy.items(plain, controls,
                true, true, ChatMenuPolicy.LocalInbox.VISIBLE, true, false, true);
        assertFalse(has(editing, ChatMenuPolicy.Action.SCHEDULE_DRAFT));
        assertTrue(has(editing, ChatMenuPolicy.Action.SCHEDULED));
        List<ChatMenuPolicy.Item> notEditing = ChatMenuPolicy.items(plain, controls,
                true, true, ChatMenuPolicy.LocalInbox.VISIBLE, true, false, false);
        assertTrue(has(notEditing, ChatMenuPolicy.Action.SCHEDULE_DRAFT));
        assertEquals(notEditing.size(), editing.size() + 1);
    }

    @Test
    public void bubbleModeHidesNavGraphDestinationsAndKeepsLocalActions() {
        ChatMenuPolicy.Flags direct = ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                false, false, false, NOW);
        ChatMenuPolicy.Controls controls = new ChatMenuPolicy.Controls(false, true, "peer", false);
        List<ChatMenuPolicy.Item> bubble = ChatMenuPolicy.items(direct, controls,
                true, true, ChatMenuPolicy.LocalInbox.VISIBLE, true, true);
        assertFalse(has(bubble, ChatMenuPolicy.Action.INFO, ChatMenuPolicy.Action.ENCRYPTION,
                ChatMenuPolicy.Action.SHARED_MEDIA, ChatMenuPolicy.Action.STARRED,
                ChatMenuPolicy.Action.GROUP_BOARD));
        assertTrue(has(bubble, ChatMenuPolicy.Action.VIDEO_CALL, ChatMenuPolicy.Action.WALLPAPER,
                ChatMenuPolicy.Action.MUTE, ChatMenuPolicy.Action.SEARCH,
                ChatMenuPolicy.Action.SCHEDULE_DRAFT, ChatMenuPolicy.Action.REPORT));

        ChatMenuPolicy.Flags group = ChatMenuPolicy.resolve(
                conversation("GROUP", false, false, false, false, null),
                true, false, false, NOW);
        assertFalse(has(ChatMenuPolicy.items(group,
                        new ChatMenuPolicy.Controls(true, true, null, false),
                        false, true, ChatMenuPolicy.LocalInbox.UNAVAILABLE, true, true),
                ChatMenuPolicy.Action.GROUP_BOARD, ChatMenuPolicy.Action.INFO,
                ChatMenuPolicy.Action.SHARED_MEDIA, ChatMenuPolicy.Action.STARRED));
    }

    private static boolean has(List<ChatMenuPolicy.Item> items, Action... actions) {
        return items.stream().anyMatch(item -> List.of(actions).contains(item.action()));
    }

    private static ConversationSummary conversation(
            String type,
            boolean pinned,
            boolean e2ee,
            boolean archived,
            boolean muted,
            Long mutedUntilEpochMs) {
        return new ConversationSummary(
                "c-1", type, "GROUP".equals(type) ? "Group" : null, "last", "Peer",
                1_700_000_000_000L, 42L, 0, 0L, "Peer", null, null, 0L, 0L,
                null, "peer-1", false, null,
                muted, mutedUntilEpochMs, archived, false, pinned,
                pinned ? NOW : null, List.of(), e2ee, false, null);
    }
}
