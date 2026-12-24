package com.nexachat.feature.feed.model;

/**
 * Pure layout and back-precedence policy for the in-place Shorts comments sheet.
 * Regular portrait windows get a TikTok-style two-thirds sheet; landscape, compact
 * and large-text windows expand it so the list and composer stay usable.
 */
public final class ShortVideoCommentsPolicy {
    public static final float PORTRAIT_HEIGHT_FRACTION = 0.68f;
    public static final float EXPANDED_HEIGHT_FRACTION = 0.90f;
    private static final int ROOMY_HEIGHT_DP = 440;
    private static final float LARGE_FONT_SCALE = 1.5f;

    public enum BackAction { CLOSE_SHEET, LEAVE_SHORTS }

    private ShortVideoCommentsPolicy() { }

    public static float heightFraction(boolean landscape, int heightDp, float fontScale) {
        boolean roomy = !landscape && heightDp >= ROOMY_HEIGHT_DP && fontScale < LARGE_FONT_SCALE;
        return roomy ? PORTRAIT_HEIGHT_FRACTION : EXPANDED_HEIGHT_FRACTION;
    }

    public static int sheetHeightPx(int screenHeightPx, boolean landscape, int heightDp, float fontScale) {
        if (screenHeightPx <= 0) return 0;
        return Math.round(screenHeightPx * heightFraction(landscape, heightDp, fontScale));
    }

    /**
     * Keeps the visible sheet content at its target height while growing the sheet upward
     * for the navigation bar or keyboard inset, never taller than the window itself.
     */
    public static int heightForBottomInset(int windowHeightPx, int targetHeightPx, int bottomInsetPx) {
        if (windowHeightPx <= 0 || targetHeightPx <= 0) return Math.max(0, targetHeightPx);
        long expanded = (long) targetHeightPx + Math.max(0, bottomInsetPx);
        return (int) Math.min(windowHeightPx, expanded);
    }

    /** Back closes an open comments sheet first; only a closed sheet lets Shorts leave. */
    public static BackAction backAction(boolean commentsOpen) {
        return commentsOpen ? BackAction.CLOSE_SHEET : BackAction.LEAVE_SHORTS;
    }
}
