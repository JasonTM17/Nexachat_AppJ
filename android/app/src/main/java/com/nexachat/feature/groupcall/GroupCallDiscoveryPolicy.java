package com.nexachat.feature.groupcall;

import androidx.annotation.Nullable;

/** Pure visibility and polling rules for the in-chat active group-call banner. */
public final class GroupCallDiscoveryPolicy {
    /** Lightweight active-call refresh cadence while the group screen is resumed. */
    public static final long POLL_INTERVAL_MS = 3000L;

    private GroupCallDiscoveryPolicy() {
    }

    /** Poll only while a group conversation screen is resumed and has an id to query. */
    public static boolean shouldPoll(boolean resumed, boolean group, boolean hasConversation) {
        return resumed && group && hasConversation;
    }

    /** The banner is exclusively for group chats with a live room and at least one seat occupied. */
    public static boolean shouldShowBanner(boolean group, @Nullable GroupCallActiveDto status) {
        return group && status != null && status.isActive();
    }

    /**
     * Live-region copy is only reassigned when the rendered text changes, so a
     * 3s poll with the same participant count does not re-announce to TalkBack.
     */
    public static boolean shouldUpdateBannerText(@Nullable String previous, @Nullable String next) {
        return next != null && !next.equals(previous);
    }

    public static long pollIntervalMs() {
        return POLL_INTERVAL_MS;
    }
}
