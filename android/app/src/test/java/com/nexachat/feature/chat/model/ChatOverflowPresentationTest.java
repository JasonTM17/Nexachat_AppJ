package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.feature.chat.model.ChatMenuPolicy.Action;
import com.nexachat.feature.chat.model.ChatMenuPolicy.Controls;
import com.nexachat.feature.chat.model.ChatMenuPolicy.Item;
import com.nexachat.feature.chat.model.ChatMenuPolicy.LocalInbox;
import com.nexachat.feature.chat.model.ChatMenuPresentation.Entry;
import com.nexachat.feature.chat.model.ChatMenuPresentation.Group;
import com.nexachat.feature.chat.model.ChatMenuPresentation.Plan;
import com.nexachat.feature.chat.model.ChatMenuPresentation.Quick;
import com.nexachat.feature.chat.model.ChatMenuPresentation.Section;
import com.nexachat.feature.chat.model.ChatMenuPresentation.Spec;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
/** Presentation contracts for the chat options bottom sheet (mapping, quick row, grouping). */
public final class ChatOverflowPresentationTest {

    private static final long NOW = 1_700_000_000_000L;
    private static final List<Action> QUICK_PRIORITY = List.of(
            Action.SEARCH, Action.MUTE, Action.VIDEO_CALL, Action.ASK,
            Action.PIN, Action.SCHEDULED, Action.SETTINGS);

    @Test
    public void everyActionHasPresentationMetadata() {
        ChatMenuPolicy.Flags direct = ChatMenuPolicy.resolve(null, false, false, false, NOW);
        ChatMenuPolicy.Flags group = ChatMenuPolicy.resolve(null, true, false, false, NOW);
        for (Action action : Action.values()) {
            Spec directSpec = ChatMenuPresentation.specFor(action, direct);
            assertNotNull(action + " must map to a section", directSpec.section());
            assertTrue(action + " must map to an icon", directSpec.icon() != 0);
            assertTrue(action + " must carry supporting copy", directSpec.supporting() != 0);

            Spec groupSpec = ChatMenuPresentation.specFor(action, group);
            assertEquals(action + " keeps its section in group chats",
                    directSpec.section(), groupSpec.section());
            assertTrue(action + " keeps an icon in group chats", groupSpec.icon() != 0);
        }
        for (Action quick : QUICK_PRIORITY) {
            assertTrue(quick + " needs a quick label",
                    ChatMenuPresentation.quickLabelRes(quick, direct) != 0);
            assertTrue(quick + " needs a quick icon",
                    ChatMenuPresentation.quickIcon(quick, direct) != 0);
        }
    }

    @Test
    public void directChatQuickActionsFollowPriorityAndLeaveTheList() {
        List<Item> items = directItems(conversation("DIRECT", false, false, false, false, null),
                false, LocalInbox.VISIBLE);
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                false, false, false, NOW);

        Plan plan = ChatMenuPresentation.plan(items, flags);
        assertEquals(4, plan.quick().size());
        assertEquals(List.of(Action.SEARCH, Action.MUTE, Action.VIDEO_CALL, Action.ASK),
                quickActions(plan));
        for (Quick quick : plan.quick()) {
            assertEquals(items.get(quick.itemIndex()).action(), quick.action());
            assertFalse(quick.action() + " must not repeat in the grouped list",
                    listedActions(plan).contains(quick.action()));
        }
        assertTrue("SEARCH is a quick action, not a row", !listedActions(plan).contains(Action.SEARCH));
        assertTrue("MUTE is a quick action, not a row", !listedActions(plan).contains(Action.MUTE));
        assertTrue("VIDEO_CALL is a quick action, not a row",
                !listedActions(plan).contains(Action.VIDEO_CALL));
        assertTrue("ASK is a quick action, not a row", !listedActions(plan).contains(Action.ASK));
        assertTrue("PIN yields its quick slot to video call and stays in the grouped list",
                listedActions(plan).contains(Action.PIN));
    }

    @Test
    public void videoCallInOverflowJoinsQuickRowWhileAskAiStaysVisible() {
        ConversationSummary direct = conversation("DIRECT", false, false, false, false, null);
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(direct, false, false, false, NOW);
        List<Item> items = ChatMenuPolicy.items(flags,
                new Controls(false, true, "peer", false),
                true, true, LocalInbox.VISIBLE);
        assertEquals("precondition: video call is in the overflow policy list",
                R.string.cd_video_call, items.get(0).label());
        assertEquals(Action.VIDEO_CALL, items.get(0).action());

        Plan plan = ChatMenuPresentation.plan(items, flags);
        assertEquals(List.of(Action.SEARCH, Action.MUTE, Action.VIDEO_CALL, Action.ASK),
                quickActions(plan));
        Quick video = plan.quick().get(2);
        assertEquals(R.string.chat_menu_quick_video_call, video.labelRes());
        assertEquals(R.drawable.ic_videocam, video.icon());
        assertEquals(items.get(video.itemIndex()).action(), Action.VIDEO_CALL);
        assertEquals(4, plan.quick().size());

        // When video call fits on the toolbar the overflow has no VIDEO_CALL item, so
        // Pin moves back into the quick row beside Search / Mute / Ask AI.
        List<Item> withoutVideo = ChatMenuPolicy.items(flags,
                new Controls(false, true, "peer", false),
                false, true, LocalInbox.VISIBLE);
        Plan toolbarVideo = ChatMenuPresentation.plan(withoutVideo, flags);
        assertEquals(List.of(Action.SEARCH, Action.MUTE, Action.ASK, Action.PIN),
                quickActions(toolbarVideo));
    }

    @Test
    public void quickActionsFallBackToScheduledAndSettingsInPriorityOrder() {
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(null, false, false, false, NOW);
        List<Item> items = List.of(
                item(R.string.conversation_settings_title, Action.SETTINGS),
                item(R.string.scheduled_menu_title, Action.SCHEDULED),
                item(R.string.mute_menu_title, Action.MUTE),
                item(R.string.scheduled_editor_title, Action.SCHEDULE_DRAFT),
                item(R.string.conversation_archive, Action.ARCHIVE),
                item(R.string.action_pin_conversation, Action.PIN));

        Plan plan = ChatMenuPresentation.plan(items, flags);
        assertEquals(List.of(Action.MUTE, Action.PIN, Action.SCHEDULED, Action.SETTINGS),
                quickActions(plan));
        assertEquals(List.of(Action.SCHEDULE_DRAFT, Action.ARCHIVE), listedActions(plan));

        // All six quick candidates present (no video call): only the first four become quick actions.
        List<Item> crowded = List.of(
                item(R.string.conversation_settings_title, Action.SETTINGS),
                item(R.string.scheduled_menu_title, Action.SCHEDULED),
                item(R.string.chat_ask_ai, Action.ASK),
                item(R.string.action_pin_conversation, Action.PIN),
                item(R.string.mute_menu_title, Action.MUTE),
                item(R.string.cd_search_in_chat, Action.SEARCH));
        Plan crowdedPlan = ChatMenuPresentation.plan(crowded, flags);
        assertEquals(List.of(Action.SEARCH, Action.MUTE, Action.ASK, Action.PIN),
                quickActions(crowdedPlan));
        assertEquals(List.of(Action.SCHEDULED, Action.SETTINGS), listedActions(crowdedPlan));
        assertEquals("four is the quick-row cap", 4, crowdedPlan.quick().size());
    }

    @Test
    public void fewerThanFourPresentActionsStillCenterCleanly() {
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(null, false, false, false, NOW);
        List<Item> one = List.of(item(R.string.action_pin_conversation, Action.PIN));
        Plan plan = ChatMenuPresentation.plan(one, flags);
        assertEquals(List.of(Action.PIN), quickActions(plan));
        assertTrue("nothing remains for the list", plan.groups().isEmpty());

        Plan empty = ChatMenuPresentation.plan(List.of(), flags);
        assertTrue(empty.quick().isEmpty());
        assertTrue(empty.groups().isEmpty());
    }

    @Test
    public void encryptedChatQuickActionsSkipAskAndScheduled() {
        ConversationSummary encrypted = conversation("DIRECT", false, true, false, false, null);
        List<Item> items = directItems(encrypted, false, LocalInbox.HIDDEN);
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(encrypted, false, false, true, NOW);
        Plan plan = ChatMenuPresentation.plan(items, flags);

        assertEquals(List.of(Action.SEARCH, Action.MUTE, Action.VIDEO_CALL, Action.PIN),
                quickActions(plan));
        assertTrue("E2EE peers still keep video call one tap away",
                quickActions(plan).contains(Action.VIDEO_CALL));
        assertFalse(listedActions(plan).contains(Action.ASK));
        assertFalse(listedActions(plan).contains(Action.SUMMARY));
        assertFalse(listedActions(plan).contains(Action.SCHEDULED));
        assertFalse(listedActions(plan).contains(Action.SCHEDULE_DRAFT));
        assertTrue("E2EE peers can still be blocked",
                listedActions(plan).contains(Action.BLOCK_PEER));
    }

    @Test
    public void everyPolicyItemAppearsExactlyOnceAcrossRepresentativeChats() {
        ConversationSummary direct = conversation("DIRECT", false, false, false, false, null);
        ConversationSummary directBusy = conversation("DIRECT", true, false, true, true, NOW + 60_000L);
        ConversationSummary encrypted = conversation("DIRECT", false, true, false, false, null);
        ConversationSummary group = conversation("GROUP", false, false, false, false, null);

        assertPlanCoversPolicy("direct", direct, new Controls(false, true, "peer", false),
                true, true, LocalInbox.VISIBLE, true, false, false);
        assertPlanCoversPolicy("direct muted/pinned/archived/blocked", directBusy,
                new Controls(false, true, "peer", true), true, true, LocalInbox.HIDDEN,
                true, false, false);
        assertPlanCoversPolicy("e2ee direct", encrypted, new Controls(false, true, "peer", true),
                true, true, LocalInbox.HIDDEN, true, false, false);
        assertPlanCoversPolicy("group admin", group, new Controls(true, true, null, false),
                false, true, LocalInbox.VISIBLE, true, false, false);
        assertPlanCoversPolicy("group member", group, new Controls(true, false, null, false),
                false, false, LocalInbox.UNAVAILABLE, true, false, false);
        assertPlanCoversPolicy("group pending", group, new Controls(false, true, null, false),
                false, false, LocalInbox.UNAVAILABLE, true, false, false);
        assertPlanCoversPolicy("bubble direct", direct, new Controls(false, true, "peer", false),
                true, true, LocalInbox.VISIBLE, true, true, false);
        assertPlanCoversPolicy("editing direct", direct, new Controls(false, true, "peer", false),
                true, true, LocalInbox.VISIBLE, true, false, true);
        assertPlanCoversPolicy("no account direct", direct, new Controls(false, true, "peer", false),
                true, false, LocalInbox.UNAVAILABLE, true, false, false);
    }

    @Test
    public void scheduleEntriesLeadTheConversationSectionWithClockIcons() {
        ConversationSummary direct = conversation("DIRECT", false, false, false, false, null);
        List<Item> items = directItems(direct, false, LocalInbox.VISIBLE);
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(direct, false, false, false, NOW);
        Plan plan = ChatMenuPresentation.plan(items, flags);

        Group first = plan.groups().get(0);
        assertEquals(Section.CONVERSATION, first.section());
        assertEquals(R.string.chat_menu_section_conversation, first.titleRes());
        assertTrue("schedule entries must head the first section", first.entries().size() >= 2);
        Entry draft = first.entries().get(0);
        Entry scheduled = first.entries().get(1);
        assertEquals(Action.SCHEDULE_DRAFT, draft.item().action());
        assertEquals(Action.SCHEDULED, scheduled.item().action());
        assertEquals(R.string.scheduled_editor_title, draft.item().label());
        assertEquals(R.string.scheduled_menu_title, scheduled.item().label());
        assertEquals(R.drawable.ic_schedule_send, draft.spec().icon());
        assertEquals(R.drawable.ic_ask_time, scheduled.spec().icon());
        assertEquals(R.string.chat_menu_desc_schedule_draft, draft.spec().supporting());
        assertEquals(R.string.chat_menu_desc_scheduled, scheduled.spec().supporting());
        assertTrue(draft.spec().prominent());
        assertTrue(scheduled.spec().prominent());
        assertFalse(draft.spec().destructive());
        assertFalse(scheduled.spec().destructive());
    }

    @Test
    public void mutePinAndArchivePresentationFollowResolvedState() {
        ChatMenuPolicy.Flags quiet = ChatMenuPolicy.resolve(
                conversation("DIRECT", false, false, false, false, null),
                false, false, false, NOW);
        assertEquals(R.drawable.ic_notifications_off,
                ChatMenuPresentation.specFor(Action.MUTE, quiet).icon());
        assertEquals(R.string.chat_menu_desc_mute,
                ChatMenuPresentation.specFor(Action.MUTE, quiet).supporting());
        assertEquals(R.string.chat_menu_quick_mute,
                ChatMenuPresentation.quickLabelRes(Action.MUTE, quiet));
        assertEquals(R.drawable.ic_notifications_off,
                ChatMenuPresentation.quickIcon(Action.MUTE, quiet));
        assertEquals(R.string.chat_menu_desc_pin,
                ChatMenuPresentation.specFor(Action.PIN, quiet).supporting());
        assertEquals(R.string.chat_menu_quick_pin,
                ChatMenuPresentation.quickLabelRes(Action.PIN, quiet));
        assertEquals(R.string.chat_menu_desc_archive,
                ChatMenuPresentation.specFor(Action.ARCHIVE, quiet).supporting());

        ChatMenuPolicy.Flags busy = ChatMenuPolicy.resolve(
                conversation("DIRECT", true, false, true, true, NOW + 60_000L),
                false, false, false, NOW);
        assertEquals(R.drawable.ic_notifications,
                ChatMenuPresentation.specFor(Action.MUTE, busy).icon());
        assertEquals(R.string.chat_menu_desc_unmute,
                ChatMenuPresentation.specFor(Action.MUTE, busy).supporting());
        assertEquals(R.string.chat_menu_quick_unmute,
                ChatMenuPresentation.quickLabelRes(Action.MUTE, busy));
        assertEquals(R.drawable.ic_notifications,
                ChatMenuPresentation.quickIcon(Action.MUTE, busy));
        assertEquals(R.string.chat_menu_desc_unpin,
                ChatMenuPresentation.specFor(Action.PIN, busy).supporting());
        assertEquals(R.string.chat_menu_quick_unpin,
                ChatMenuPresentation.quickLabelRes(Action.PIN, busy));
        assertEquals(R.drawable.ic_push_pin,
                ChatMenuPresentation.quickIcon(Action.PIN, busy));
        assertEquals(R.string.chat_menu_desc_unarchive,
                ChatMenuPresentation.specFor(Action.ARCHIVE, busy).supporting());
    }

    @Test
    public void privacySectionIsLastAndErrorTinted() {
        ConversationSummary direct = conversation("DIRECT", false, false, false, false, null);
        List<Item> items = directItems(direct, false, LocalInbox.VISIBLE);
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(direct, false, false, false, NOW);
        Plan plan = ChatMenuPresentation.plan(items, flags);

        Group privacy = plan.groups().get(plan.groups().size() - 1);
        assertEquals(Section.PRIVACY_SAFETY, privacy.section());
        assertEquals(R.string.chat_menu_section_privacy, privacy.titleRes());
        assertTrue(privacy.destructiveHeader());
        assertEquals(List.of(Action.BLOCK_PEER, Action.REPORT), entryActions(privacy));
        for (Entry entry : privacy.entries()) {
            assertTrue(entry.item().action() + " must be destructive in the privacy section",
                    entry.spec().destructive());
        }

        Entry removeLocal = findEntry(plan, Action.REMOVE_LOCAL);
        assertNotNull(removeLocal);
        assertEquals(Section.MANAGE, removeLocal.spec().section());
        assertTrue("removing from the local inbox uses error tint", removeLocal.spec().destructive());
        assertEquals(R.drawable.ic_delete, removeLocal.spec().icon());

        Entry restoreLocal = findEntry(
                ChatMenuPresentation.plan(
                        directItems(conversation("DIRECT", false, true, false, false, null), false,
                                LocalInbox.HIDDEN),
                        ChatMenuPolicy.resolve(null, false, false, true, NOW)),
                Action.RESTORE_LOCAL);
        assertNotNull(restoreLocal);
        assertEquals(Section.MANAGE, restoreLocal.spec().section());
        assertFalse(restoreLocal.spec().destructive());
        assertFalse("privacy is the only error-tinted section header",
                plan.groups().stream().anyMatch(group ->
                        group.section() != Section.PRIVACY_SAFETY && group.destructiveHeader()));
    }

    @Test
    public void bubbleModeKeepsEveryRemainingActionAndDropsOnlyNavDestinations() {
        ConversationSummary direct = conversation("DIRECT", false, false, false, false, null);
        List<Item> items = directItems(direct, true, LocalInbox.VISIBLE);
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(direct, false, false, false, NOW);
        Plan plan = ChatMenuPresentation.plan(items, flags);

        List<Action> listed = listedActions(plan);
        for (Action hidden : List.of(Action.INFO, Action.ENCRYPTION, Action.SHARED_MEDIA,
                Action.STARRED, Action.GROUP_BOARD)) {
            assertFalse(hidden + " has no nav destination in bubble mode",
                    listed.contains(hidden) || quickActions(plan).contains(hidden));
        }
        for (Action kept : List.of(Action.SCHEDULE_DRAFT, Action.SCHEDULED, Action.WALLPAPER,
                Action.ASSIGN_LABEL, Action.ARCHIVE, Action.REMOVE_LOCAL, Action.REPORT)) {
            assertTrue(kept + " must stay reachable in bubble mode", listed.contains(kept));
        }
    }

    @Test
    public void rowDescriptionReadsTitleSupportingAndBadgeNaturally() {
        assertEquals("Pin conversation, Keep this chat at the top of your inbox",
                ChatMenuPresentation.rowDescription(
                        "Pin conversation", "Keep this chat at the top of your inbox", ""));
        assertEquals("Tin nhắn đã lên lịch, Xem và quản lý tin nhắn hẹn giờ, 2",
                ChatMenuPresentation.rowDescription(
                        "Tin nhắn đã lên lịch", "Xem và quản lý tin nhắn hẹn giờ", "2"));
        assertEquals("Report", ChatMenuPresentation.rowDescription(" Report ", null, "  "));
        assertEquals("", ChatMenuPresentation.rowDescription(null, "", null));
    }

    private static void assertPlanCoversPolicy(
            String label,
            ConversationSummary conversation,
            Controls controls,
            boolean videoInOverflow,
            boolean hasAccount,
            LocalInbox localInbox,
            boolean e2eeAllowed,
            boolean bubbleMode,
            boolean editing) {
        boolean e2ee = conversation.isE2eeEnabled();
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(
                conversation, conversation.isGroup(), conversation.isPinned(), e2ee, NOW);
        List<Item> items = ChatMenuPolicy.items(flags, controls, videoInOverflow, hasAccount,
                localInbox, e2eeAllowed, bubbleMode, editing);
        Plan plan = ChatMenuPresentation.plan(items, flags);

        assertTrue(label + ": quick row is capped at four",
                plan.quick().size() <= ChatMenuPresentation.MAX_QUICK_ACTIONS);
        int lastPriority = -1;
        Set<Action> seen = EnumSet.noneOf(Action.class);
        for (Quick quick : plan.quick()) {
            int priority = QUICK_PRIORITY.indexOf(quick.action());
            assertTrue(label + ": " + quick.action() + " is not a quick candidate", priority >= 0);
            assertTrue(label + ": quick actions follow priority order", priority > lastPriority);
            lastPriority = priority;
            assertTrue(label + ": " + quick.action() + " appears twice", seen.add(quick.action()));
            assertEquals(label + ": quick index points at its policy item",
                    quick.action(), items.get(quick.itemIndex()).action());
            assertTrue(label + ": quick label is resolved", quick.labelRes() != 0);
            assertTrue(label + ": quick icon is resolved", quick.icon() != 0);
        }

        int lastSection = -1;
        int listedCount = 0;
        for (Group group : plan.groups()) {
            assertTrue(label + ": sections keep display order",
                    group.section().ordinal() > lastSection);
            lastSection = group.section().ordinal();
            assertEquals(label + ": section title comes from the section",
                    group.section().titleRes, group.titleRes());
            assertEquals(label + ": only privacy is destructive",
                    group.section() == Section.PRIVACY_SAFETY, group.destructiveHeader());
            assertFalse(label + ": no empty sections", group.entries().isEmpty());
            for (Entry entry : group.entries()) {
                listedCount++;
                Action action = entry.item().action();
                assertTrue(label + ": " + action + " appears twice", seen.add(action));
                assertEquals(label + ": entry index points at its policy item",
                        items.get(entry.itemIndex()), entry.item());
                assertEquals(label + ": entries stay inside their mapped section",
                        ChatMenuPresentation.specFor(action, flags).section(), group.section());
            }
        }
        assertTrue(label + ": every quick action came from the policy list",
                plan.quick().stream().allMatch(quick ->
                        quick.action() == items.get(quick.itemIndex()).action()));
        assertEquals(label + ": every policy item is shown exactly once",
                items.size(), seen.size());
        assertEquals(label + ": listed + quick covers the policy result",
                items.size(), listedCount + plan.quick().size());

        if (e2ee) {
            for (Action hidden : List.of(Action.ASK, Action.SUMMARY, Action.SCHEDULED,
                    Action.SCHEDULE_DRAFT)) {
                assertFalse(label + ": E2EE must not offer " + hidden, seen.contains(hidden));
            }
        }
        if (bubbleMode) {
            for (Action hidden : List.of(Action.INFO, Action.ENCRYPTION, Action.SHARED_MEDIA,
                    Action.STARRED, Action.GROUP_BOARD)) {
                assertFalse(label + ": bubble mode must not offer " + hidden, seen.contains(hidden));
            }
        }
        if (controls.group() && !controls.canPin()) {
            assertFalse(label + ": non-admin members get no group avatar",
                    seen.contains(Action.GROUP_AVATAR));
        }
    }

    private static Item item(int label, Action action) {
        return new Item(label, action);
    }

    private static List<Item> directItems(
            ConversationSummary conversation, boolean bubbleMode, LocalInbox localInbox) {
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(
                conversation, conversation.isGroup(), conversation.isPinned(),
                conversation.isE2eeEnabled(), NOW);
        return ChatMenuPolicy.items(flags,
                new Controls(conversation.isGroup(), true, "peer", false),
                true, true, localInbox, true, bubbleMode, false);
    }

    private static List<Action> quickActions(Plan plan) {
        List<Action> actions = new ArrayList<>();
        for (Quick quick : plan.quick()) {
            actions.add(quick.action());
        }
        return actions;
    }

    private static List<Action> listedActions(Plan plan) {
        List<Action> actions = new ArrayList<>();
        for (Group group : plan.groups()) {
            for (Entry entry : group.entries()) {
                actions.add(entry.item().action());
            }
        }
        return actions;
    }

    private static List<Action> entryActions(Group group) {
        List<Action> actions = new ArrayList<>();
        for (Entry entry : group.entries()) {
            actions.add(entry.item().action());
        }
        return actions;
    }

    private static Entry findEntry(Plan plan, Action action) {
        for (Group group : plan.groups()) {
            for (Entry entry : group.entries()) {
                if (entry.item().action() == action) {
                    return entry;
                }
            }
        }
        return null;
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
