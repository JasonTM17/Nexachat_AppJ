package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class CommentComposerDraftTest {

    @Test public void successfulSendClearsOnlyTheSubmittedText() {
        assertEquals("", CommentComposerDraft.afterSuccess(
                false, "first comment", "first comment", null));
        assertEquals("second comment", CommentComposerDraft.afterSuccess(
                false, "first comment", "second comment", null));
        assertEquals("first comment edited", CommentComposerDraft.afterSuccess(
                false, "first comment", "first comment edited", null));
    }

    @Test public void successfulEditRestoresThePreEditDraftOnlyWhileUnchanged() {
        assertEquals("draft before editing", CommentComposerDraft.afterSuccess(
                true, "corrected comment", "corrected comment", "draft before editing"));
        assertEquals("follow-up draft", CommentComposerDraft.afterSuccess(
                true, "corrected comment", "follow-up draft", "draft before editing"));
    }

    @Test public void missingSubmissionCaptureNeverClearsANewerDraft() {
        assertFalse(CommentComposerDraft.holdsSubmittedText("still typing", null));
        assertEquals("still typing", CommentComposerDraft.afterSuccess(
                false, null, "still typing", null));
        assertEquals("still typing", CommentComposerDraft.afterSuccess(
                true, null, "still typing", "old draft"));
        assertTrue(CommentComposerDraft.holdsSubmittedText("same", "same"));
    }

    @Test public void editWithNoStoredDraftClearsOnlyTheSubmittedEditText() {
        assertEquals("", CommentComposerDraft.afterSuccess(true, "edit", "edit", null));
        assertEquals("new draft", CommentComposerDraft.afterSuccess(true, "edit", "new draft", null));
    }
}
