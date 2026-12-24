package com.nexachat.common.util;

/**
 * Character-boundary-safe string helpers so truncating for database column
 * ceilings or preview snippets never leaves a dangling UTF-16 high surrogate
 * that fails strict UTF-8 encoders or displays a replacement character.
 */
public final class TextTruncation {

    private TextTruncation() {
    }

    /** Returns {@code value} truncated to at most {@code maxUnits} UTF-16 chars without splitting a surrogate pair. */
    public static String truncateUtf16Safe(String value, int maxUnits) {
        if (value == null || maxUnits <= 0) {
            return maxUnits <= 0 && value != null ? "" : value;
        }
        if (value.length() <= maxUnits) {
            return value;
        }
        int end = maxUnits;
        if (Character.isHighSurrogate(value.charAt(end - 1))
                && Character.isLowSurrogate(value.charAt(end))) {
            end--;
        }
        return value.substring(0, end);
    }
}
