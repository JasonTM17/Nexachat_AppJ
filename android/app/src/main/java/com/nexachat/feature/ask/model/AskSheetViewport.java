package com.nexachat.feature.ask.model;

/**
 * Pure height and inset rules that keep the Ask sheet and its composer parked above the
 * keyboard on every window size.
 *
 * <p>The sheet frame ({@code design_bottom_sheet}) and the fragment root are sized from the
 * real window height and the insets delivered to the dialog window, so the same formula
 * works in both window regimes:
 * <ul>
 *   <li>Edge-to-edge windows (Android 15+, targetSdk 35+) are not resized by the IME. The
 *       window keeps its full height, the IME arrives as a bottom inset, and the sheet grows
 *       to the full area below the top inset with the composer padded above the keyboard.</li>
 *   <li>Resized windows (pre-15 {@code adjustResize}) lose the keyboard height from the
 *       window itself. The IME inset is then zero (or already excluded), so the sheet simply
 *       fits the smaller window without double padding.</li>
 * </ul>
 */
public final class AskSheetViewport {
    /** Share of the usable window the sheet covers when the keyboard is closed. */
    public static final float EXPANDED_HEIGHT_FRACTION = 0.9f;
    /** Below this visible content height (dp) non-essential sheet chrome collapses. */
    public static final int COMPACT_CONTENT_HEIGHT_DP = 260;

    private AskSheetViewport() {
    }

    /** Bottom padding (px): the larger of the nav bar and the keyboard, never their sum. */
    public static int bottomInset(int navBarBottom, int imeBottom) {
        return Math.max(0, Math.max(navBarBottom, imeBottom));
    }

    /** Visible height (px) left for the sheet's content between the top and bottom insets. */
    public static int visibleContentHeight(int windowHeight, int topInset, int bottomInset) {
        if (windowHeight <= 0) {
            return 0;
        }
        return Math.max(0, windowHeight - Math.max(0, topInset) - Math.max(0, bottomInset));
    }

    /**
     * Height (px) for {@code design_bottom_sheet}.
     *
     * <p>Keyboard hidden: {@code 0.9 * (window - top inset - nav bar)} of content plus the
     * nav bar strip, so the sheet background reaches the screen edge while the top keeps its
     * ~10% reveal. Keyboard open on an edge-to-edge window: the same content target plus the
     * larger IME inset, capped at {@code window - top inset}, so the sheet fills the space
     * above the keyboard and the composer stays directly above it. A window the system
     * already resized for the keyboard simply fits the smaller window without double padding.
     */
    public static int sheetHeight(int windowHeight, int topInset, int navBarBottom, int imeBottom) {
        if (windowHeight <= 0) {
            return 0;
        }
        int top = Math.max(0, topInset);
        int nav = Math.max(0, navBarBottom);
        int maxHeight = Math.max(0, windowHeight - top);
        if (maxHeight == 0) {
            return 0;
        }
        int usable = Math.max(0, windowHeight - top - nav);
        int content = Math.round(usable * EXPANDED_HEIGHT_FRACTION);
        long desired = (long) content + bottomInset(nav, imeBottom);
        return (int) Math.min(maxHeight, desired);
    }

    /**
     * True when the space left between the top inset and the keyboard/nav bar is too short
     * for the drag handle; the header, scrolling thread and composer keep the usable height.
     */
    public static boolean compactChrome(int windowHeight, int topInset, int navBarBottom,
                                 int imeBottom, float density) {
        if (windowHeight <= 0 || density <= 0f) {
            return false;
        }
        int visible = visibleContentHeight(
                windowHeight, topInset, bottomInset(navBarBottom, imeBottom));
        return visible < Math.round(COMPACT_CONTENT_HEIGHT_DP * density);
    }
}
