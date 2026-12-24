package com.nexachat.feature.notes.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class NoteEditorDraftTest {

    @Test
    public void roundTripsTextAudiencePhotoAndFlags() {
        NoteEditorDraft restored = NoteEditorDraft.decode(new NoteEditorDraft(
                "Draft text\nwith newline", "EVERYONE", "content://media/picked/1", true, true)
                .encode());

        assertNotNull(restored);
        assertEquals("Draft text\nwith newline", restored.text);
        assertEquals("EVERYONE", restored.audience);
        assertEquals("content://media/picked/1", restored.photoUri);
        assertTrue(restored.removePhoto);
        assertTrue(restored.reopen);
    }

    @Test
    public void emptyTextIsDistinctFromAnAbsentDraftText() {
        NoteEditorDraft empty = NoteEditorDraft.decode(
                new NoteEditorDraft("", "FRIENDS", null, false, true).encode());
        NoteEditorDraft absent = NoteEditorDraft.decode(
                new NoteEditorDraft(null, "FRIENDS", null, false, true).encode());

        assertNotNull(empty);
        assertEquals("", empty.text);
        assertNotNull(absent);
        assertNull(absent.text);
    }

    @Test
    public void emptyButOpenEditorStillReopensAfterRestoration() {
        NoteEditorDraft restored = NoteEditorDraft.decode(
                new NoteEditorDraft("", "FRIENDS", null, false, true).encode());

        assertNotNull(restored);
        assertEquals("", restored.text);
        assertEquals("FRIENDS", restored.audience);
        assertNull(restored.photoUri);
        assertTrue(restored.reopen);
    }

    @Test
    public void nullOrMalformedStateProducesNoDraft() {
        assertNull(NoteEditorDraft.decode(null));
        assertNull(NoteEditorDraft.decode(""));
        assertNull(NoteEditorDraft.decode("garbage"));
        assertNull(NoteEditorDraft.decode("2|~~|~~|~~|0|1|extra"));
        assertNull(NoteEditorDraft.decode("1|~~|~~|~~|0|maybe"));
        assertNull(NoteEditorDraft.decode("1|***|~~|~~|0|1"));
    }

    @Test
    public void unicodeTextSurvivesTheCodec() {
        NoteEditorDraft restored = NoteEditorDraft.decode(
                new NoteEditorDraft("Ghi chú tiếng Việt — ảnh", "EVERYONE", null, false, true)
                        .encode());

        assertNotNull(restored);
        assertEquals("Ghi chú tiếng Việt — ảnh", restored.text);
    }
}
