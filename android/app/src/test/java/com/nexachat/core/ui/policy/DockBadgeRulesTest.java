package com.nexachat.core.ui.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
public final class DockBadgeRulesTest {

    @Test
    public void contentDescriptionCombinesTabTitleAndUnreadCount() {
        assertEquals("Chats, 3 unread messages",
                DockBadgeRules.contentDescription("Chats", "3 unread messages"));
        assertEquals("Tin nhắn, 5 tin nhắn chưa đọc",
                DockBadgeRules.contentDescription("Tin nhắn", "5 tin nhắn chưa đọc"));
    }

    @Test
    public void zeroUnreadRestoresThePlainTabTitleAndClearsState() {
        assertEquals("Chats", DockBadgeRules.contentDescription("Chats", null));
        assertEquals("Chats", DockBadgeRules.contentDescription("Chats", "  "));
        assertNull(DockBadgeRules.stateDescription(0, null));
        assertNull(DockBadgeRules.stateDescription(-1, "x"));
        assertEquals("3 unread messages",
                DockBadgeRules.stateDescription(3, "3 unread messages"));
    }

    @Test
    public void hostUpdatesTheChatsItemContentAndStateDescriptionNotOnlyTheBadgeDrawable()
            throws IOException {
        String source = new String(Files.readAllBytes(
                Path.of("src/main/java/com/nexachat/core/ui/activity/NexaHostActivity.java")),
                StandardCharsets.UTF_8);
        int render = source.indexOf("private void renderUnreadBadge(int count)");
        int end = source.indexOf("/**\n     * Switches to a top-level tab", render);
        assertTrue(render >= 0 && end > render);
        String body = source.substring(render, end);
        assertTrue(body.contains("updateUnreadBadgeAccessibility(0)"));
        assertTrue(body.contains("updateUnreadBadgeAccessibility(count)"));
        int label = source.indexOf("private String unreadBadgeLabel(int count)");
        int labelEnd = source.indexOf("private void updateUnreadBadgeAccessibility(int count)", label);
        assertTrue(label >= 0 && labelEnd > label);
        String labelBody = source.substring(label, labelEnd);
        assertTrue("pluralized unread label comes from the shared plural resource",
                labelBody.contains("getQuantityString(R.plurals.inbox_unread_messages, count, count)"));
        int helper = source.indexOf("private void updateUnreadBadgeAccessibility(int count)");
        int helperEnd = source.indexOf("/**\n     * Switches to a top-level tab", helper);
        assertTrue(helper >= 0 && helperEnd > helper);
        String update = source.substring(helper, helperEnd);
        assertTrue(update.contains("bottomNav.findViewById(R.id.inboxFragment)"));
        assertTrue(update.contains("unreadBadgeLabel(count)"));
        assertTrue(update.contains("DockBadgeRules.contentDescription(title, unreadLabel)"));
        assertTrue(update.contains("chatsItem.setContentDescription(description)"));
        assertTrue(update.contains("ViewCompat.setStateDescription(chatsItem, state)"));
    }
}
