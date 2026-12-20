package com.nexachat.feature.feed;

/** Shared layout decision for the Shorts screen and its activity. */
public final class ShortVideoLayoutPolicy {
    private static final int MIN_OVERLAY_HEIGHT_DP = 440;
    private static final int COMPACT_RAIL_BELOW_HEIGHT_DP = 600;
    private static final float LARGE_FONT_SCALE = 1.5f;

    private ShortVideoLayoutPolicy() { }

    /** A tall portrait layout can use the overlay at any width. */
    public static boolean useOverlay(int widthDp, int heightDp, float fontScale, boolean landscape) {
        return !landscape && fontScale < LARGE_FONT_SCALE && heightDp >= MIN_OVERLAY_HEIGHT_DP;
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
