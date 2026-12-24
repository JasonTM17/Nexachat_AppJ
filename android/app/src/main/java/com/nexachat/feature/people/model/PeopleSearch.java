package com.nexachat.feature.people.model;

import androidx.annotation.Nullable;
import java.text.Normalizer;
import java.util.Locale;
/** Diacritic- and case-folded substring matching shared with the web friends dialog. */
public final class PeopleSearch {

    private PeopleSearch() { }

    /**
     * Mirrors the web {@code fold}: trim, lowercase, strip combining marks,
     * and map Vietnamese {@code đ} to {@code d}.
     */
    public static String fold(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(
                raw.trim().toLowerCase(Locale.ROOT), Normalizer.Form.NFD);
        StringBuilder out = new StringBuilder(decomposed.length());
        for (int index = 0; index < decomposed.length(); index++) {
            char current = decomposed.charAt(index);
            int type = Character.getType(current);
            if (type == Character.NON_SPACING_MARK
                    || type == Character.ENCLOSING_MARK
                    || type == Character.COMBINING_SPACING_MARK) {
                continue;
            }
            out.append(current == 'đ' ? 'd' : current);
        }
        return out.toString();
    }

    public static boolean matches(@Nullable String displayName, @Nullable String rawQuery) {
        String query = fold(rawQuery);
        if (query.isEmpty()) {
            return true;
        }
        return fold(displayName).contains(query);
    }
}
