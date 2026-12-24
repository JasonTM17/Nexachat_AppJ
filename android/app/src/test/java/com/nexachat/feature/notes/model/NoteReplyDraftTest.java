package com.nexachat.feature.notes.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
import com.nexachat.feature.notes.ui.NotesRail;
public final class NoteReplyDraftTest {

    @Test
    public void roundTripsNoteIdTextAndDraftKey() {
        NoteReplyDraft restored = NoteReplyDraft.decode(
                new NoteReplyDraft("note-42", "Cảm ơn bạn!\nSee you", "draft-key-1").encode());
        assertNotNull(restored);
        assertEquals("note-42", restored.noteId);
        assertEquals("Cảm ơn bạn!\nSee you", restored.text);
        assertEquals("draft-key-1", restored.draftKey);
    }

    @Test
    public void preservesEmptyReplyTextAndNullKey() {
        NoteReplyDraft restored = NoteReplyDraft.decode(new NoteReplyDraft("n1", "", null).encode());
        assertNotNull(restored);
        assertEquals("", restored.text);
        assertNull(restored.draftKey);
    }

    @Test
    public void rejectsMalformedOrBlankNoteIdState() {
        assertNull(NoteReplyDraft.decode(null));
        assertNull(NoteReplyDraft.decode(""));
        assertNull(NoteReplyDraft.decode("2|bg|YQ|YQ"));
        assertNull(NoteReplyDraft.decode("1|bg|YQ"));
        assertNull(NoteReplyDraft.decode("1|~|YQ|YQ"));
        assertNull(NoteReplyDraft.decode("1|***|YQ|YQ"));
    }

    @Test
    public void restoredKeyIsReusedUntilTextChanges() {
        NotesRail.ReplyDraft draft = new NotesRail.ReplyDraft("Hello", "stable-key");
        assertEquals("stable-key", draft.keyFor("Hello"));
        assertTrue(!"stable-key".equals(draft.keyFor("Hello!")));
    }

    @Test
    public void notesRailPersistsReplyUnderItsOwnSavedStateKey() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/notes/ui/NotesRail.java");
        assertTrue(source.contains("registerSavedStateProvider(NoteReplyDraft.STATE_KEY, this::saveReplyDraftState)"));
        assertTrue(source.contains("unregisterSavedStateProvider(NoteReplyDraft.STATE_KEY)"));
        assertTrue(source.contains("consumeRestoredStateForKey(NoteReplyDraft.STATE_KEY)"));
        assertTrue("reply restore must not reopen the main editor",
                source.contains("reply(target, pending.text, pending.draftKey)"));
        assertTrue("reply composer restores its typed text", source.contains("form.noteInput.setText(restoredText)"));
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            File candidate = new File(prefix + relative);
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
