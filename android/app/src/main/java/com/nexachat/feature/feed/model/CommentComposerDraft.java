package com.nexachat.feature.feed.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
/**
 * Decides what the comment composer holds after a send or edit succeeds.
 *
 * <p>The composer stays editable while a request is in flight. Success may only
 * clear the submitted text or restore the pre-edit draft when the field still
 * contains exactly what was submitted; anything typed since then is a newer draft.
 */
public final class CommentComposerDraft {

    private CommentComposerDraft() { }

    public static boolean holdsSubmittedText(@Nullable String currentText, @Nullable String submittedText) {
        return submittedText != null && submittedText.equals(currentText);
    }

    @NonNull
    public static String afterSuccess(
            boolean edited,
            @Nullable String submittedText,
            @Nullable String currentText,
            @Nullable String draftBeforeEdit) {
        String current = currentText == null ? "" : currentText;
        if (!holdsSubmittedText(current, submittedText)) {
            return current;
        }
        return edited && draftBeforeEdit != null ? draftBeforeEdit : "";
    }
}
