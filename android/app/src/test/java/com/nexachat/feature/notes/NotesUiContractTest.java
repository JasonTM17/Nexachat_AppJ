package com.nexachat.feature.notes;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

public class NotesUiContractTest {
    @Test
    public void expirationUsesServerDeltaAndMonotonicRequestTime() {
        assertEquals(3500, NoteExpiry.deadline("2026-11-29T12:00:00Z", "2026-11-29T12:00:03Z", 500));
        assertEquals(0, NoteExpiry.deadline("2026-11-29T12:00:03Z", "2026-11-29T12:00:03Z", 500));
        assertEquals(0, NoteExpiry.deadline("2026-11-29T12:00:00Z", "2026-11-30T12:00:03Z", 500));
        assertEquals(0, NoteExpiry.deadline("missing", "2026-11-29T12:00:03Z", 500));
    }

    @Test
    public void retryKeepsTheKeyForTheSameDraft() {
        NotesRail.ReplyDraft draft = new NotesRail.ReplyDraft();
        String original = draft.keyFor("Hello");
        assertEquals(original, draft.keyFor("Hello"));
        assertNotEquals(original, draft.keyFor("Hello again"));
    }
}
