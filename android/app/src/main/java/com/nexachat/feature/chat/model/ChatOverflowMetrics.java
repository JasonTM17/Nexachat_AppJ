package com.nexachat.feature.chat.model;

/**
 * Pure sizing rules for the chat options sheet: the fixed chrome (handle, header and quick
 * actions) stays put while the grouped list scrolls inside whatever height remains under the
 * sheet's screen budget. Keeps the sheet usable at 200% font on small screens.
 */
public final class ChatOverflowMetrics {
    /** The sheet never grows past this share of the screen. */
    public static final float SHEET_MAX_SCREEN_FRACTION = 0.8f;
    /** At extreme font scales the list keeps at least this share of the screen. */
    public static final float SCROLL_MIN_SCREEN_FRACTION = 0.2f;

    private ChatOverflowMetrics() {
    }

    /** Height of the fixed chrome around the scroll area (handle, header, quick row, insets). */
    public static int chromeHeightPx(int rootHeightPx, int scrollHeightPx) {
        return Math.max(0, rootHeightPx - scrollHeightPx);
    }

    /**
     * Caps the scroll area to the screen budget minus chrome, while never shrinking below the
     * minimum share of the screen and never growing past the content it holds.
     */
    public static int scrollHeightPx(int screenHeightPx, int chromeHeightPx, int contentHeightPx) {
        if (contentHeightPx <= 0) {
            return 0;
        }
        if (screenHeightPx <= 0) {
            return contentHeightPx;
        }
        int sheetBudget = Math.round(screenHeightPx * SHEET_MAX_SCREEN_FRACTION);
        int available = sheetBudget - Math.max(0, chromeHeightPx);
        int minimum = Math.round(screenHeightPx * SCROLL_MIN_SCREEN_FRACTION);
        return Math.min(contentHeightPx, Math.max(available, minimum));
    }
}
