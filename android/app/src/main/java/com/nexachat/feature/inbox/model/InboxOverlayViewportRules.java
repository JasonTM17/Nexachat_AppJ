package com.nexachat.feature.inbox.model;

import androidx.annotation.NonNull;
/** Pure layout and viewport rules for Inbox social rails and overlay state placement. */
public final class InboxOverlayViewportRules {

    private InboxOverlayViewportRules() {
    }

    /**
     * Notes and Active Now rails are shown only in the unfiltered {@link InboxFilter#ALL}
     * view so filtered empty tabs keep the header compact and surface empty states immediately.
     */
    public static boolean showSocialRails(@NonNull InboxFilter filter, boolean labelFiltering) {
        return !labelFiltering && filter == InboxFilter.ALL;
    }

    /**
     * Computes bottom padding for overlays inside a {@code CoordinatorLayout} scrolling sibling whose
     * bottom extends past the screen by {@code visibleHeaderHeightPx} while the app bar is expanded.
     */
    public static int computeOverlayPaddingBottom(
            int viewportHeightPx,
            int visibleHeaderHeightPx,
            int effectiveFabClearancePx,
            int minScrollableHeightPx) {
        int raw = Math.max(0, visibleHeaderHeightPx) + Math.max(0, effectiveFabClearancePx);
        int maxPad = Math.max(0, viewportHeightPx - Math.max(0, minScrollableHeightPx));
        return Math.min(raw, maxPad);
    }

    /**
     * Returns true when usable vertical space below the expanded header and above the FAB is tight
     * enough that hiding the decorative illustration keeps title, message, and CTA visible at once.
     */
    public static boolean shouldUseCompactEmptyState(
            int viewportHeightPx,
            int visibleHeaderHeightPx,
            int effectiveFabClearancePx,
            int compactThresholdPx) {
        if (viewportHeightPx <= 0) {
            return false;
        }
        int usable = Math.max(
                0,
                viewportHeightPx
                        - Math.max(0, visibleHeaderHeightPx)
                        - Math.max(0, effectiveFabClearancePx));
        return usable < compactThresholdPx;
    }

    /**
     * Returns how many pixels the expanded header must collapse so at least
     * {@code minVisibleEmptyHeightPx} remains visible below it.
     */
    public static int requiredHeaderCollapseDelta(
            int viewportHeightPx,
            int visibleHeaderHeightPx,
            int minVisibleEmptyHeightPx) {
        if (viewportHeightPx <= 0) {
            return 0;
        }
        int header = Math.max(0, visibleHeaderHeightPx);
        int delta = Math.max(0, minVisibleEmptyHeightPx - (viewportHeightPx - header));
        return Math.min(header, delta);
    }
}
