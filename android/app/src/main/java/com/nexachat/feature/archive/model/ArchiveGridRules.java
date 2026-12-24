package com.nexachat.feature.archive.model;

/** Width-aware column count for the shared-media grid. */
public final class ArchiveGridRules {

    /** Target tile width in dp; spans are clamped so phones stay 2-up and tablets stay dense. */
    private static final float TARGET_TILE_WIDTH_DP = 160f;
    private static final int MIN_SPANS = 2;
    private static final int MAX_SPANS = 5;

    private ArchiveGridRules() {
    }

    /** Column count for an available width in dp; non-positive widths fall back to 2. */
    public static int spanCount(int widthDp) {
        if (widthDp <= 0) {
            return MIN_SPANS;
        }
        int spans = (int) Math.floor(widthDp / TARGET_TILE_WIDTH_DP);
        return Math.max(MIN_SPANS, Math.min(MAX_SPANS, spans));
    }

    /** Column count for an available width in pixels; non-positive density falls back to 1. */
    public static int spanCountForWidthPx(int widthPx, float density) {
        float safeDensity = density > 0f ? density : 1f;
        return spanCount(Math.round(widthPx / safeDensity));
    }
}
