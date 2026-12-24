package com.nexachat.feature.notes.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
/**
 * Versioned encoding of an in-progress Notes reply composer. Stored under its own
 * SavedStateRegistry key so restoring a reply never reopens the main note editor.
 */
public final class NoteReplyDraft {

    public static final String STATE_KEY = "nexachat_notes_reply_draft_v1";
    private static final String FORMAT_VERSION = "1";
    private static final String NULL_MARKER = "~";
    private static final int FIELD_COUNT = 4;

    @NonNull public final String noteId;
    @NonNull public final String text;
    @Nullable public final String draftKey;

    public NoteReplyDraft(@NonNull String noteId, @Nullable String text, @Nullable String draftKey) {
        this.noteId = noteId;
        this.text = text == null ? "" : text;
        this.draftKey = draftKey;
    }

    @NonNull
    public String encode() {
        return String.join("|",
                FORMAT_VERSION,
                encodeNullable(noteId),
                encodeNullable(text),
                encodeNullable(draftKey));
    }

    @Nullable
    public static NoteReplyDraft decode(@Nullable String encoded) {
        if (encoded == null) {
            return null;
        }
        String[] fields = encoded.split("\\|", -1);
        if (fields.length != FIELD_COUNT || !FORMAT_VERSION.equals(fields[0])) {
            return null;
        }
        try {
            String noteId = decodeNullable(fields[1]);
            String text = decodeNullable(fields[2]);
            String draftKey = decodeNullable(fields[3]);
            if (noteId == null || noteId.isBlank()) {
                return null;
            }
            return new NoteReplyDraft(noteId, text, draftKey);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    @NonNull
    private static String encodeNullable(@Nullable String value) {
        if (value == null) {
            return NULL_MARKER;
        }
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Nullable
    private static String decodeNullable(@NonNull String field) {
        if (NULL_MARKER.equals(field)) {
            return null;
        }
        return new String(Base64.getUrlDecoder().decode(field), StandardCharsets.UTF_8);
    }
}
