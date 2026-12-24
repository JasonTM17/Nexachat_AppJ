package com.nexachat.admin.support;

/**
 * Whitespace-collapsed, bounded public-text snippet shared by admin alert and
 * user-activity views. Never returns more than {@code max} UTF-16 chars and
 * never cuts a surrogate pair in half.
 */
public final class ActivityText {

    public static final int MAX_SNIPPET = 140;

    private ActivityText() {
    }

    public static String snippet(String raw) {
        return snippet(raw, MAX_SNIPPET);
    }

    public static String snippet(String raw, int max) {
        if (raw == null || max < 1) {
            return null;
        }
        StringBuilder collapsed = new StringBuilder(Math.min(raw.length(), max + 16));
        boolean pendingSpace = false;
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                pendingSpace = collapsed.length() > 0;
                continue;
            }
            if (pendingSpace) {
                collapsed.append(' ');
                pendingSpace = false;
            }
            collapsed.appendCodePoint(cp);
        }
        if (collapsed.isEmpty()) {
            return null;
        }
        if (collapsed.length() <= max) {
            return collapsed.toString();
        }
        int end = max;
        if (Character.isHighSurrogate(collapsed.charAt(end - 1))) {
            end--;
        }
        return collapsed.substring(0, end);
    }
}
