package com.nexachat.feature.groupcall.model;

import androidx.annotation.Nullable;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
/** Pure visibility and polling rules for the in-chat active group-call banner. */
public final class GroupCallDiscoveryPolicy {
    /** Lightweight active-call refresh cadence while STOMP is disconnected/absent. */
    public static final long POLL_INTERVAL_MS = 3000L;
    /** Reconciliation cadence while STOMP is connected; GROUP_CALL_UPDATED drives live changes. */
    public static final long RECONCILE_INTERVAL_MS = 30000L;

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
     * background poll with the same participant count does not re-announce to TalkBack.
     */
    public static boolean shouldUpdateBannerText(@Nullable String previous, @Nullable String next) {
        return next != null && !next.equals(previous);
    }

    public static long pollIntervalMs() {
        return POLL_INTERVAL_MS;
    }

    /** Connected STOMP reconciles every 30 s; disconnected/absent keeps the 3 s fallback. */
    public static long pollIntervalMs(boolean realtimeConnected) {
        return realtimeConnected ? RECONCILE_INTERVAL_MS : POLL_INTERVAL_MS;
    }
}
