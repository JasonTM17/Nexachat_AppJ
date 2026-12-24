package com.nexachat.core.ui.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
/**
 * Accessible labels for the dock's unread badge.
 *
 * <p>Material's {@code NavigationBarItemView} only draws the {@code BadgeDrawable} over the icon;
 * it does not fold the badge text or its content description into the tab's accessibility node.
 * The host must update the tab item's own content description/state description instead.
 */
public final class DockBadgeRules {

    private DockBadgeRules() {
    }

    /** Tab content description: the tab title plus the localized unread count when non-zero. */
    @NonNull
    public static String contentDescription(
            @NonNull String tabTitle, @Nullable String unreadLabel) {
        if (unreadLabel == null || unreadLabel.isBlank()) {
            return tabTitle;
        }
        return tabTitle + ", " + unreadLabel;
    }

    /** State description used to announce the unread count on the dock item. */
    @Nullable
    public static String stateDescription(int count, @Nullable String unreadLabel) {
        return count > 0 ? unreadLabel : null;
    }
}
