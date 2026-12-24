package com.nexachat.feature.chat.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
/**
 * Versioned encoding of the translation glossary editor rows so rotating the device
 * keeps typed terms and replacements instead of dropping the raw dialog's state.
 */
public final class GlossaryEditorDraft {

    public static final class Row {
        @NonNull public final String term;
        @NonNull public final String replacement;

        public Row(@Nullable String term, @Nullable String replacement) {
            this.term = term == null ? "" : term;
            this.replacement = replacement == null ? "" : replacement;
        }
    }

    private static final String FORMAT_VERSION = "1";
    private static final String SEPARATOR = "|";

    @NonNull public final List<Row> rows;

    public GlossaryEditorDraft(@Nullable List<Row> rows) {
        List<Row> copy = new ArrayList<>();
        if (rows != null) {
            for (Row row : rows) {
                if (row != null) {
                    copy.add(row);
                }
            }
        }
        this.rows = Collections.unmodifiableList(copy);
    }

    @NonNull
    public String encode() {
        StringBuilder out = new StringBuilder(FORMAT_VERSION);
        for (Row row : rows) {
            out.append(SEPARATOR).append(encodeField(row.term))
                    .append(SEPARATOR).append(encodeField(row.replacement));
        }
        return out.toString();
    }

    @Nullable
    public static GlossaryEditorDraft decode(@Nullable String encoded) {
        if (encoded == null) {
            return null;
        }
        String[] fields = encoded.split("\\|", -1);
        if (fields.length == 0 || !FORMAT_VERSION.equals(fields[0])
                || (fields.length - 1) % 2 != 0) {
            return null;
        }
        List<Row> rows = new ArrayList<>((fields.length - 1) / 2);
        try {
            for (int i = 1; i < fields.length; i += 2) {
                rows.add(new Row(decodeField(fields[i]), decodeField(fields[i + 1])));
            }
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        return new GlossaryEditorDraft(rows);
    }

    @NonNull
    private static String encodeField(@NonNull String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @NonNull
    private static String decodeField(@NonNull String field) {
        return new String(Base64.getUrlDecoder().decode(field), StandardCharsets.UTF_8);
    }
}
