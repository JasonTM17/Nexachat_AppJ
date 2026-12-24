package com.nexachat.feature.inbox.model;

/** Pure layout rules for the inbox filter chip row. */
public final class InboxFilterChipLayoutRules {

    /** Large-text tier shared with the Active Now rail's caption breakpoints. */
    private static final float WRAP_FONT_SCALE = 1.3f;

    /** Below this width the four filters cannot share one row without clipping Archived. */
    private static final int WRAP_WIDTH_DP = 360;

    /**
     * Short viewports cannot afford stacked filter rows: Notes, Active Now, and the
     * wrapped chips can fill the collapsing header completely and leave the
     * conversation list with zero height, where it can never be scrolled open.
     */
    private static final int WRAP_MIN_HEIGHT_DP = 700;

    private InboxFilterChipLayoutRules() {}

    /**
     * At large font scales the horizontal carousel is unreliable: clipped chips are
     * hard to discover and diagonal drags collapse the app bar instead of scrolling.
     * Wrapping the chips onto stacked rows keeps every filter reachable.
     */
    public static boolean chipsWrapOntoMultipleRows(float fontScale) {
        return chipsWrapOntoMultipleRows(fontScale, Integer.MAX_VALUE);
    }

    /**
     * Same wrap rule, plus a narrow-width trigger so Archived stays on-screen
     * on compact phones instead of sitting past the fade edge.
     */
    public static boolean chipsWrapOntoMultipleRows(float fontScale, int widthDp) {
        return chipsWrapOntoMultipleRows(fontScale, widthDp, Integer.MAX_VALUE);
    }

    /**
     * Short screens keep the single-line carousel at normal font scales: stacked
     * rows would push the conversation list out of the collapsing header entirely.
     * Large text still wraps because clipped chips would be hard to discover.
     */
    public static boolean chipsWrapOntoMultipleRows(float fontScale, int widthDp, int heightDp) {
        if (heightDp < WRAP_MIN_HEIGHT_DP && fontScale < WRAP_FONT_SCALE) {
            return false;
        }
        return fontScale >= WRAP_FONT_SCALE || widthDp < WRAP_WIDTH_DP;
    }
}
