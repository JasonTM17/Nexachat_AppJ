package com.nexachat.feature.chat;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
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
}
