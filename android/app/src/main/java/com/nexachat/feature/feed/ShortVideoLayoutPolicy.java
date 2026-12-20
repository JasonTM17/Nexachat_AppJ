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
}
