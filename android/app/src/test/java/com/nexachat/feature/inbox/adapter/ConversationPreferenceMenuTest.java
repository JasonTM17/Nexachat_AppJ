package com.nexachat.feature.inbox.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import android.content.Context;
import com.nexachat.R;
import com.nexachat.data.model.ConversationSummary;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
/**
 * Contract for the audit P1-9 conversation menu: mute durations must sit under an
 * explicit "Mute notifications" heading, while the existing action set and order
 * stay unchanged.
 */
public final class ConversationPreferenceMenuTest {

    @Test
    public void unmutedMenuShowsMuteHeadingBeforePresetsAndKeepsActionOrder() {
        Context context = menuContext();
        ConversationSummary conversation = conversation(false, false, false, 0);

        List<ConversationPreferenceMenu.MenuRow> rows =
                ConversationPreferenceMenu.buildInboxMenuRows(context, conversation, true);

        assertEquals(List.of(
                "Pin conversation",
                "Mark as unread",
                "Mute notifications",
                "For 1 hour",
                "For 4 hours",
                "Until 8:00 AM",
                "Until turned back on",
                "Archive",
                "Keep my messages out of AI",
                "Assign labels"), labels(rows));
        assertTrue("mute heading must be a non-clickable section header", rows.get(2).isHeader());
        assertNull(rows.get(2).getAction());
        for (int index : new int[]{0, 1, 3, 4, 5, 6, 7, 8, 9}) {
            assertNotNull("row " + index + " must stay an action", rows.get(index).getAction());
        }
        // The four duration actions remain distinct one-tap choices.
        long distinctMuteActions = rows.subList(3, 7).stream()
                .map(ConversationPreferenceMenu.MenuRow::getAction)
                .distinct()
                .count();
        assertEquals(4, distinctMuteActions);
    }

    @Test
    public void mutedMenuKeepsOneTapUnmuteWithoutPresetHeading() {
        Context context = menuContext();
        ConversationSummary muted = conversation(false, false, true, 0);

        List<ConversationPreferenceMenu.MenuRow> rows =
                ConversationPreferenceMenu.buildInboxMenuRows(context, muted, false);

        assertEquals(List.of(
                "Pin conversation",
                "Mark as unread",
                "Unmute notifications",
                "Archive",
                "Keep my messages out of AI"), labels(rows));
        assertTrue("no preset heading is needed when the only mute row is Unmute",
                rows.stream().noneMatch(ConversationPreferenceMenu.MenuRow::isHeader));
        assertTrue(rows.stream().noneMatch(row -> "For 1 hour".equals(row.getLabel().toString())));
    }

    @Test
    public void pinnedArchivedUnreadAndAiStatesKeepTheirLabelsAndPositions() {
        Context context = menuContext();
        when(context.getString(R.string.action_unpin_conversation)).thenReturn("Unpin conversation");
        when(context.getString(R.string.action_mark_read)).thenReturn("Mark as read");
        when(context.getString(R.string.conversation_unarchive)).thenReturn("Unarchive");
        ConversationSummary conversation = conversation(true, true, false, 3);

        List<ConversationPreferenceMenu.MenuRow> rows =
                ConversationPreferenceMenu.buildInboxMenuRows(context, conversation, false);

        assertEquals(List.of(
                "Unpin conversation",
                "Mark as read",
                "Mute notifications",
                "For 1 hour",
                "For 4 hours",
                "Until 8:00 AM",
                "Until turned back on",
                "Unarchive",
                "Keep my messages out of AI"), labels(rows));
    }

    @Test
    public void muteHeadingIsRenderedAsADisabledHeadingRow() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/inbox/adapter/ConversationPreferenceMenu.java");
        assertTrue("long-press menu must bind through the sectioned adapter",
                source.contains(".setAdapter(new MenuAdapter(context, rows)"));
        assertTrue("header rows must be disabled list items",
                source.contains("public boolean areAllItemsEnabled()")
                        && source.contains("public boolean isEnabled(int position)"));
        assertTrue("heading must be announced as an accessibility heading",
                source.contains("ViewCompat.setAccessibilityHeading(view, true)"));
        assertTrue("header row must use the header layout",
                source.contains("R.layout.item_conversation_menu_header"));
        assertTrue("action row must keep a 48dp touch target",
                source.contains("R.layout.item_conversation_menu_item"));

        Document header = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(locate("src/main/res/layout/item_conversation_menu_header.xml"));
        assertEquals("TextView", header.getDocumentElement().getTagName());
        Document item = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(locate("src/main/res/layout/item_conversation_menu_item.xml"));
        Element itemRoot = item.getDocumentElement();
        assertEquals("TextView", itemRoot.getTagName());
        assertEquals("@dimen/min_touch_target", itemRoot.getAttribute("android:minHeight"));
    }

    @Test
    public void muteHeadingAndPresetLabelsArePresentInBothLocales() throws Exception {
        String english = read("src/main/res/values/strings.xml");
        String vietnamese = read("src/main/res/values-vi/strings.xml");
        assertTrue(english.contains("<string name=\"mute_menu_title\">Mute notifications</string>"));
        assertTrue(vietnamese.contains("<string name=\"mute_menu_title\">Tắt thông báo</string>"));
        for (String key : List.of(
                "mute_for_one_hour", "mute_for_four_hours",
                "mute_until_eight_am", "mute_until_turned_on")) {
            assertTrue(english.contains("name=\"" + key + "\""));
            assertTrue(vietnamese.contains("name=\"" + key + "\""));
        }
    }

    private static List<String> labels(List<ConversationPreferenceMenu.MenuRow> rows) {
        List<String> labels = new ArrayList<>();
        for (ConversationPreferenceMenu.MenuRow row : rows) {
            labels.add(row.getLabel().toString());
        }
        return labels;
    }

    @Test
    public void compactMenuRetainsMuteOptionsAndScopesBlockingToDirectPeers() {
        Context context = menuContext();
        when(context.getString(R.string.action_report)).thenReturn("Report");
        when(context.getString(R.string.inbox_block_options)).thenReturn("Block or unblock");
        when(context.getString(R.string.chat_remove_local)).thenReturn("Remove locally");
        var direct = ConversationPreferenceMenu.compactRows(context, conversation(false, false, false, 0), false);
        assertTrue(labels(direct).containsAll(List.of("Mute notifications", "Report", "Block or unblock", "Remove locally")));
        assertTrue(direct.stream().noneMatch(ConversationPreferenceMenu.MenuRow::isHeader));
        assertTrue(!labels(direct).contains("For 1 hour"));
        ConversationSummary group = mock(ConversationSummary.class);
        when(group.isGroup()).thenReturn(true);
        when(group.getOtherUserId()).thenReturn("peer");
        var groupRows = ConversationPreferenceMenu.compactRows(context, group, false);
        assertTrue(labels(groupRows).containsAll(List.of("Report", "Remove locally")));
        assertTrue(!labels(groupRows).contains("Block or unblock"));
    }

    private static Context menuContext() {
        Context context = mock(Context.class);
        when(context.getString(R.string.action_pin_conversation)).thenReturn("Pin conversation");
        when(context.getString(R.string.action_mark_unread)).thenReturn("Mark as unread");
        when(context.getString(R.string.mute_menu_title)).thenReturn("Mute notifications");
        when(context.getString(R.string.mute_for_one_hour)).thenReturn("For 1 hour");
        when(context.getString(R.string.mute_for_four_hours)).thenReturn("For 4 hours");
        when(context.getString(R.string.mute_until_eight_am)).thenReturn("Until 8:00 AM");
        when(context.getString(R.string.mute_until_turned_on)).thenReturn("Until turned back on");
        when(context.getString(R.string.unmute)).thenReturn("Unmute notifications");
        when(context.getString(R.string.conversation_archive)).thenReturn("Archive");
        when(context.getString(R.string.conversation_ai_opt_out_title))
                .thenReturn("Keep my messages out of AI");
        when(context.getString(R.string.label_assign_menu)).thenReturn("Assign labels");
        return context;
    }

    private static ConversationSummary conversation(
            boolean pinned, boolean archived, boolean muted, int unread) {
        long now = System.currentTimeMillis();
        return new ConversationSummary(
                "conversation", "DIRECT", null, "hello", null, now, 1L, unread, 0L,
                "Peer", null, null, 0L, 0L, null, "peer-1", false, null,
                muted, muted ? now + 3_600_000L : null, archived, false, pinned, null,
                List.of(), false, false, "TEXT");
    }

    private static String read(String relative) throws Exception {
        return new String(Files.readAllBytes(locate(relative).toPath()),
                StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static File locate(String relative) {
        File[] candidates = {
                new File(relative),
                new File("app/" + relative),
                new File("android/app/" + relative),
                new File("../app/" + relative)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return candidate;
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
