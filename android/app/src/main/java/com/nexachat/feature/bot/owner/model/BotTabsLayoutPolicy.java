package com.nexachat.feature.bot.owner.model;

/**
 * Chooses fixed or scrollable tabs for the bot management screen. Three equal
 * fixed tabs share the window width, so long labels (Commands/Delivery,
 * Các lệnh/Nhận lệnh) ellipsize once large type needs more room per tab than a
 * narrow window can give. Normal type on phones keeps the fixed, fill-width look.
 */
public final class BotTabsLayoutPolicy {
    /** Width one fixed tab needs at 1.0x for its label to stay whole. */
    public static final int FIXED_TAB_WIDTH_DP = 100;
    /** Profile, Commands and Delivery. */
    public static final int TAB_COUNT = 3;

    private BotTabsLayoutPolicy() {
    }

    /**
     * @param widthDp   current window width in dp, or {@code <= 0} when not measured yet
     * @param fontScale user font scale (1.0 is default)
     * @return true when tabs should scroll horizontally instead of sharing the width
     */
    public static boolean scrollable(int widthDp, float fontScale) {
        float scale = Math.max(1f, fontScale);
        int requiredWidthDp = Math.round(TAB_COUNT * FIXED_TAB_WIDTH_DP * scale);
        if (widthDp <= 0) {
            // Without a measured window, only clearly large type asks for scrolling.
            return scale >= 1.5f;
        }
        return widthDp < requiredWidthDp;
    }
}
