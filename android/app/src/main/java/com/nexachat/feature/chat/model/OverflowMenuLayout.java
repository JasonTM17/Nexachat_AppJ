package com.nexachat.feature.chat.model;

import androidx.annotation.NonNull;
/**
 * Pure geometry for the scrollable chat overflow menu dialog. When the item list overflows
 * the dialog's viewport, AlertDialog clips the last visible row mid-height; snapping the
 * list height to the bottom of the last fully visible row removes that half-cut row while
 * keeping the remaining items reachable by scrolling.
 */
public final class OverflowMenuLayout {

    private OverflowMenuLayout() {}

    /**
     * Returns the height (in px) the list should use to end on a whole row, or
     * {@code viewportHeight} when nothing is clipped or no full row fits.
     *
     * @param viewportHeight current ListView height
     * @param childBottoms bottom edge of each laid-out child, in list coordinates, top to bottom
     */
    public static int snapHeightToWholeRows(int viewportHeight, @NonNull int[] childBottoms) {
        if (viewportHeight <= 0 || childBottoms.length == 0) {
            return viewportHeight;
        }
        int lastFullBottom = -1;
        boolean clipped = false;
        for (int bottom : childBottoms) {
            if (bottom <= 0) {
                continue;
            }
            if (bottom <= viewportHeight) {
                lastFullBottom = bottom;
            } else {
                clipped = true;
                break;
            }
        }
        if (!clipped || lastFullBottom <= 0) {
            return viewportHeight;
        }
        return lastFullBottom;
    }
}
