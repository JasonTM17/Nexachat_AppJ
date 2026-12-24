package com.nexachat.feature.chat.model;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
public class ChatMentionPickerTest {
    @Test
    public void insertionPreservesSuffixAndUtf16CursorAfterEmoji() {
        String text = "🙂 @a hello";
        MentionDraft.Query query = MentionDraft.findActiveQuery(text, 5);
        assertNotNull(query);
        var inserted = ChatMentionPicker.insert(text, MentionDraft.empty(text), query,
                MentionPickerRules.Suggestion.all());
        assertEquals("🙂 @all  hello", inserted.text());
        assertEquals(inserted.text(), inserted.draft().getContent());
        assertTrue(inserted.draft().isMentionAll());
        assertEquals(3, inserted.draft().getMentionAllOffset());
        assertEquals(8, inserted.cursor());
    }

    @Test
    public void spanKeySkipsTrailingPlainTextEditsButTracksMentionAndColorChanges() {
        MentionDraft base = MentionDraft.restore("Hi @Lan there",
                java.util.List.of(new com.nexachat.core.network.dto.MessageMention(
                        "u-lan", 3, 4)), -1, 0);
        String key = ChatMentionPicker.spanKey(base, 1, 2);

        MentionDraft trailing = base.afterEdit(13, 0, 2, "Hi @Lan there!!");
        assertEquals("typing after mentions keeps the same highlight spans",
                key, ChatMentionPicker.spanKey(trailing, 1, 2));

        MentionDraft shifted = base.afterEdit(0, 0, 2, "xxHi @Lan there");
        assertNotEquals("text inserted before a mention shifts its span range",
                key, ChatMentionPicker.spanKey(shifted, 1, 2));

        assertNotEquals("theme color changes must reapply spans",
                key, ChatMentionPicker.spanKey(base, 1, 3));
    }
}
