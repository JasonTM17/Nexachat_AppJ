package com.nexachat.feature.chat.model;

/**
 * Pure visibility rules for the composer's dedicated schedule-send button.
 * The button is an accelerator only: the overflow row and the Send long-press
 * remain available when it is hidden (E2EE, narrow windows, edit/recording).
 */
public final class ScheduleButtonRules {

    /** Below this window width the action row keeps its space for the text field. */
    public static final int MIN_WINDOW_WIDTH_DP = 360;

    private ScheduleButtonRules() {}

    public static boolean shouldShow(
            boolean hasSendableDraft,
            boolean editing,
            boolean recording,
            boolean e2eeEnabled,
            int windowWidthDp) {
        return hasSendableDraft
                && !editing
                && !recording
                && !e2eeEnabled
                && windowWidthDp >= MIN_WINDOW_WIDTH_DP;
    }
}
