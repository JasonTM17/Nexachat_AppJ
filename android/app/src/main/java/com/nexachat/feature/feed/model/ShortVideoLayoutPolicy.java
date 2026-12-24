package com.nexachat.feature.feed.model;

/** Shared layout decision for the Shorts screen and its activity. */
public final class ShortVideoLayoutPolicy {
    private static final int MIN_OVERLAY_HEIGHT_DP = 440;
    private static final int COMPACT_RAIL_BELOW_HEIGHT_DP = 600;
    private static final int LANDSCAPE_INLINE_HEADER_MIN_WIDTH_DP = 560;
    private static final float LANDSCAPE_INLINE_HEADER_BASE_WIDTH_DP = 560f;
    private static final float LARGE_FONT_SCALE = 1.5f;

    private ShortVideoLayoutPolicy() { }

    /** A tall portrait layout can use the overlay at any width. */
    public static boolean useOverlay(int widthDp, int heightDp, float fontScale, boolean landscape) {
        return !landscape && fontScale < LARGE_FONT_SCALE && heightDp >= MIN_OVERLAY_HEIGHT_DP;
    }

    /**
     * Shorts owns the whole window (and hides the 5-tab dock) for the tall portrait overlay and
     * for the landscape player. Landscape keeps the non-overlay split/scrollable layouts (large
     * fonts still use the accessible stacked layout) but hides the dock so the video stage and
     * its controls are not squeezed into the short strip left above the dock.
     */
    public static boolean hidesDock(int widthDp, int heightDp, float fontScale, boolean landscape) {
        return useOverlay(widthDp, heightDp, fontScale, landscape) || landscape;
    }

    /**
     * Landscape with enough width and normal font size keeps the toolbar and the For You /
     * Following tabs on one row, giving the split video/side body the height it needs. Narrow
     * landscape windows and large fonts fall back to the stacked toolbar + tab row. The width
     * requirement grows with the font scale so the centered tabs never run into the back
     * button / title on the left.
     */
    public static boolean inlineLandscapeHeader(
            int widthDp, int heightDp, float fontScale, boolean landscape) {
        if (!landscape || fontScale >= LARGE_FONT_SCALE) {
            return false;
        }
        int requiredWidth = Math.max(LANDSCAPE_INLINE_HEADER_MIN_WIDTH_DP,
                (int) Math.ceil(LANDSCAPE_INLINE_HEADER_BASE_WIDTH_DP * fontScale));
        return widthDp >= requiredWidth;
    }

    /**
     * Short overlay windows drop the Share/Original captions and tighten the rail so every
     * control still fits below the top bar without overlapping the clip header.
     */
    public static boolean useCompactRail(int heightDp) {
        return heightDp < COMPACT_RAIL_BELOW_HEIGHT_DP;
    }

    /** Where the For You / Following tabs live relative to the Shorts header toolbar. */
    public enum HeaderTabsPlacement {
        /** One overlay row: back on the left, tabs centered, mute on the right. */
        INLINE_OVERLAY,
        /** Non-immersive fallback: a scrollable tab row directly below the toolbar. */
        STACKED_BELOW_TOOLBAR
    }

    /**
     * Compact windows, landscape and large fonts leave the overlay and stack the feed tabs
     * below the toolbar so they never overlap the toolbar title/navigation or clip details.
     */
    public static HeaderTabsPlacement headerTabsPlacement(
            int widthDp, int heightDp, float fontScale, boolean landscape) {
        return useOverlay(widthDp, heightDp, fontScale, landscape)
                ? HeaderTabsPlacement.INLINE_OVERLAY
                : HeaderTabsPlacement.STACKED_BELOW_TOOLBAR;
    }
}
