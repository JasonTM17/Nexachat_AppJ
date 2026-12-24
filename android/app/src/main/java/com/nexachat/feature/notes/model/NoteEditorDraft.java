package com.nexachat.feature.notes.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
/**
 * Versioned string encoding of an in-progress Note editor draft. Kept separate
 * from {@link NotesRail} so the save/restore rules can be unit-tested without
 * Android UI or Bundle infrastructure.
 */
public final class NoteEditorDraft {

    /** SavedStateRegistry/Bundle key shared with NotesRail. */
    public static final String STATE_KEY = "nexachat_notes_editor_draft_v1";
    private static final String FORMAT_VERSION = "1";
    private static final String NULL_MARKER = "~";
    private static final int FIELD_COUNT = 6;

    @Nullable public final String text;
    @Nullable public final String audience;
    @Nullable public final String photoUri;
    public final boolean removePhoto;
    public final boolean reopen;

    public NoteEditorDraft(
            @Nullable String text,
            @Nullable String audience,
            @Nullable String photoUri,
            boolean removePhoto,
            boolean reopen) {
        this.text = text;
        this.audience = audience;
        this.photoUri = photoUri;
        this.removePhoto = removePhoto;
        this.reopen = reopen;
    }

    @NonNull
    public String encode() {
        return String.join("|",
                FORMAT_VERSION,
                encodeNullable(text),
                encodeNullable(audience),
                encodeNullable(photoUri),
                removePhoto ? "1" : "0",
                reopen ? "1" : "0");
    }

    @Nullable
    public static NoteEditorDraft decode(@Nullable String encoded) {
        if (encoded == null) {
            return null;
        }
        String[] fields = encoded.split("\\|", -1);
        if (fields.length != FIELD_COUNT || !FORMAT_VERSION.equals(fields[0])) {
            return null;
        }
        if (!isFlag(fields[4]) || !isFlag(fields[5])) {
            return null;
        }
        try {
            String text = decodeNullable(fields[1]);
            String audience = decodeNullable(fields[2]);
            String photoUri = decodeNullable(fields[3]);
            boolean removePhoto = "1".equals(fields[4]);
            boolean reopen = "1".equals(fields[5]);
            if (!reopen && text == null && audience == null && photoUri == null && !removePhoto) {
                return null;
            }
            return new NoteEditorDraft(text, audience, photoUri, removePhoto, reopen);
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

    private static boolean isFlag(@NonNull String value) {
        return "0".equals(value) || "1".equals(value);
    }
}
