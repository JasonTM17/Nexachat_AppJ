package com.nexachat.core.ui.policy;

import androidx.annotation.Nullable;
import com.nexachat.core.ui.support.ReactionExtraCatalog;
import com.nexachat.core.ui.support.ReactionSet;
/**
 * Pure state and sizing rules for {@link ReactionPicker}: which emojis the picker offers, when a
 * viewer-owned nonstandard reaction still gets an undo-only tile, and how the expanded "more"
 * grid is measured. Free of Android view code so JVM tests can pin the policy.
 */
public final class ReactionPickerRules {

    /** Visible glyph on the trailing tile that opens the expanded picker. */
    public static final String MORE_GLYPH = "⋯";

    /** Widest expanded grid: six 48dp cells plus padding stay within a 360dp phone tray. */
    public static final int MAX_MORE_COLUMNS = 6;

    private ReactionPickerRules() { }

    /** True when the picker offers {@code emoji}: one of the six primary or an extra-catalog emoji. */
    public static boolean isOffered(@Nullable String emoji) {
        return emoji != null
                && (ReactionSet.indexOf(emoji) >= 0 || ReactionExtraCatalog.contains(emoji));
    }

    /** True when a viewer-owned reaction is outside every offered palette and only needs an undo tile. */
    public static boolean isRemovalOnly(@Nullable String emoji, boolean mine) {
        return mine && emoji != null && !isOffered(emoji);
    }

    /** Base tray tiles: primary six, optional undo-only tile, and the trailing more tile. */
    public static int baseTileCount(boolean hasRemovalOnly) {
        return ReactionSet.size() + (hasRemovalOnly ? 1 : 0) + 1;
    }

    /** Base tray width: every tile plus padding, clamped to the visible frame's usable width. */
    public static int basePanelWidthPx(int targetPx, int paddingPx, int tileCount, int maxWidthPx) {
        int natural = targetPx * Math.max(0, tileCount) + 2 * paddingPx;
        return Math.min(natural, Math.max(0, maxWidthPx));
    }

    /** Column count for the expanded grid inside {@code availableWidthPx}, 1..{@link #MAX_MORE_COLUMNS}. */
    public static int moreColumnCount(int availableWidthPx, int targetPx) {
        if (targetPx <= 0 || availableWidthPx < targetPx) {
            return 1;
        }
        return Math.min(MAX_MORE_COLUMNS, availableWidthPx / targetPx);
    }

    /** Expanded panel width so the grid fills whole 48dp columns with even padding. */
    public static int morePanelWidthPx(int columns, int targetPx, int paddingPx) {
        return Math.max(1, columns) * targetPx + 2 * paddingPx;
    }

    /** Rows needed to show {@code itemCount} emojis in {@code columns} columns. */
    public static int moreRowCount(int itemCount, int columns) {
        if (itemCount <= 0) {
            return 0;
        }
        int cols = Math.max(1, columns);
        return (itemCount + cols - 1) / cols;
    }

    /**
     * Height of the expanded grid's scroll viewport: the natural row height plus bottom padding,
     * capped so the heading and every row stay inside the visible frame, but never shorter than
     * one full row so a tile is always reachable.
     */
    public static int moreListHeightPx(int rowCount, int targetPx, int paddingPx, int maxListHeightPx) {
        int floor = targetPx + paddingPx;
        int natural = Math.max(0, rowCount) * targetPx + paddingPx;
        int cap = Math.max(floor, maxListHeightPx);
        return Math.max(floor, Math.min(natural, cap));
    }
}
