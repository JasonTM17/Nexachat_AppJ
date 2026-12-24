package com.nexachat.feature.feed.model;

import androidx.annotation.NonNull;
/** Preview punctuation rules for the two-line Shorts caption disclosure. */
public final class ShortVideoCaptionRules {

    public static final String ELLIPSIS_SUFFIX = "\u2026\u00a0";
    public static final String SPACE_SUFFIX = "\u00a0";

    private ShortVideoCaptionRules() {
    }

    /**
     * Suffix after the truncated preview prefix. Prefixes already ending in
     * sentence or ellipsis punctuation get just the spacer so the inline
     * "Show more" action never renders a doubled "...." or "..".
     */
    @NonNull
    public static String previewSuffix(@NonNull String prefix) {
        if (prefix.isEmpty()) {
            return ELLIPSIS_SUFFIX;
        }
        char last = prefix.charAt(prefix.length() - 1);
        if (last == '.' || last == '\u2026' || last == '!' || last == '?') {
            return SPACE_SUFFIX;
        }
        return ELLIPSIS_SUFFIX;
    }
}
