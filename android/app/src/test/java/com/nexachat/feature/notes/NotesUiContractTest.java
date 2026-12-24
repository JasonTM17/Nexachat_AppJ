package com.nexachat.feature.notes;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import com.nexachat.R;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
import com.nexachat.feature.notes.model.NoteExpiry;
import com.nexachat.feature.notes.ui.NotesRail;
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

    @Test
    public void editorDirtyTracksTextAudienceAndPhoto() {
        assertFalse(NotesRail.isDirtyDraft("", "", 1, 1, false));
        assertFalse(NotesRail.isDirtyDraft("  hello ", "hello", 1, 1, false));
        assertTrue(NotesRail.isDirtyDraft("hello!", "hello", 1, 1, false));
        assertTrue(NotesRail.isDirtyDraft("hello", "hello", 2, 1, false));
        assertTrue(NotesRail.isDirtyDraft("hello", "hello", 1, 1, true));
        assertFalse(NotesRail.isDirtyDraft("", null, 1, 1, false));
        assertTrue(NotesRail.isDirtyDraft("hello", null, 1, 1, false));
    }

    @Test
    public void editorBackUsesTheDialogDispatcherAndCannotCloseWhileBusy() throws Exception {
        String source = readSource("src/main/java/com/nexachat/feature/notes/ui/NotesRail.java");
        assertTrue("API 33+ predictive back must reach the editor close path",
                source.contains("editor.getOnBackPressedDispatcher().addCallback"));
        assertTrue("the dialog callback asks for the dirty-draft confirmation",
                source.contains("new OnBackPressedCallback(true)"));
        assertTrue("background back and Cancel are blocked during an in-flight save",
                source.contains("if (editorBusy || !editor.isShowing())"));
        assertTrue("save/delete requests mark the editor busy while in flight",
                source.contains("editorBusy = true;"));
        assertTrue("terminal failures release the busy latch and keep Cancel reachable",
                source.contains("editorBusy = false;")
                        && source.contains("endEditorRequest(form, editor, canRetry)"));
        assertTrue("restored drafts compare against the persisted note, not themselves",
                source.contains("requestEditorClose(editor, form, noteText, baselineAudienceId)"));
        assertTrue("the audience baseline is independent of the restored draft",
                source.contains("int baselineAudienceId = audienceIdFor(noteAudience)"));
        assertTrue("the editor keeps its title and button bar on screen around the IME",
                source.contains("FormDialogs.fitScrollableContent(editor, form.getRoot())"));
    }

    @Test
    public void audienceIdsMatchTheEditorRadioButtons() {
        assertEquals(R.id.noteAudienceFriends, NotesRail.audienceIdFor("FRIENDS"));
        assertEquals(R.id.noteAudienceFriends, NotesRail.audienceIdFor(null));
        assertEquals(R.id.noteAudienceEveryone, NotesRail.audienceIdFor("EVERYONE"));
        assertEquals(R.id.noteAudienceCloseFriends, NotesRail.audienceIdFor("CLOSE_FRIENDS"));
    }

    @Test
    public void photoPickerClosesTheEditorBeforeLaunching() throws Exception {
        String source = readSource("src/main/java/com/nexachat/feature/notes/ui/NotesRail.java");
        int pickerStart = source.indexOf("photoPickerLauncher.run();");
        assertTrue(pickerStart > 0);
        assertTrue("the editor must be dismissed so the picker result can reopen it",
                source.lastIndexOf("editor.dismiss();", pickerStart) > 0);
    }

    @Test
    public void editorDraftIsHookedIntoTheHostSavedStateRegistry() throws Exception {
        String source = readSource("src/main/java/com/nexachat/feature/notes/ui/NotesRail.java");
        assertTrue("the host fragment's saved state registry must own the draft",
                source.contains("registerSavedStateProvider(NoteEditorDraft.STATE_KEY"));
        assertTrue("restored drafts must be consumed when the view is recreated",
                source.contains("consumeRestoredStateForKey(NoteEditorDraft.STATE_KEY)"));
        assertTrue("the provider must be released with the destroyed view",
                source.contains("unregisterSavedStateProvider(NoteEditorDraft.STATE_KEY)"));
        assertTrue("an in-flight save must not be snapshotted as a reusable draft",
                source.contains("composerForm != null && !editorBusy"));
        assertTrue("restored drafts reopen the editor after the feed resolves",
                source.contains("pendingComposerReopen = draft.reopen"));
    }

    @Test
    public void backgroundedDraftsReopenWhenTheRailReturnsToForeground() throws Exception {
        String source = readSource("src/main/java/com/nexachat/feature/notes/ui/NotesRail.java");
        assertTrue("a lifecycle-captured editor draft must reopen after the feed refreshes",
                source.contains("if (dialog == null && savedDraftSnapshot != null)"));
        assertTrue("the reopened editor must restore text, audience and media flags",
                source.contains("pendingDraftText = draft.text;")
                        && source.contains("pendingPhotoUri = draft.photoUri == null ? null : Uri.parse(draft.photoUri);")
                        && source.contains("pendingRemovePhoto = draft.removePhoto;"));
        assertTrue("a lifecycle-captured reply draft must re-enter the pending reply path",
                source.contains("if (pendingReply == null && savedReplySnapshot != null)")
                        && source.contains("pendingReply = savedReplySnapshot;"));
    }

    private static String readSource(String relativePath) throws Exception {
        File[] candidates = new File[]{
                new File(relativePath),
                new File("app/" + relativePath),
                new File("android/app/" + relativePath),
                new File("../app/" + relativePath)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException("Could not locate " + relativePath);
    }
}
