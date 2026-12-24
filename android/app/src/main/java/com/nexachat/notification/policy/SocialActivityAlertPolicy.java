package com.nexachat.notification.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
/** Pure routing rules shared by STOMP in-app alerts and FCM social notifications. */
public final class SocialActivityAlertPolicy {

    public static final String CHANNEL_SOCIAL_ACTIVITY = "social_activity";
    public static final String CHANNEL_FRIEND_REQUESTS = "friend_requests";
    public static final String KIND_FRIEND_REQUEST = "FRIEND_REQUEST";
    public static final String KIND_FRIEND_ACCEPTED = "FRIEND_ACCEPTED";

    private SocialActivityAlertPolicy() { }

    /** Friend-request events always surface as a heads-up / in-app alert. */
    public static boolean isFriendRequestKind(@Nullable String kind) {
        return KIND_FRIEND_REQUEST.equals(kind) || KIND_FRIEND_ACCEPTED.equals(kind);
    }

    /** Friend alerts use their own high-importance channel; other kinds keep social_activity. */
    @NonNull
    public static String channelIdFor(@Nullable String kind) {
        return isFriendRequestKind(kind)
                ? CHANNEL_FRIEND_REQUESTS
                : CHANNEL_SOCIAL_ACTIVITY;
    }

    /** Only non-friend social activity stays quiet while the app is visible. */
    public static boolean suppressWhileVisible(@Nullable String kind) {
        return !isFriendRequestKind(kind);
    }

    /**
     * Whether a system notification should be attempted for the given kind and
     * app visibility. The cross-channel ledger claim is checked separately by
     * the caller so an already-presented in-app alert still suppresses posting.
     */
    public static boolean shouldPostSystemNotification(
            @Nullable String kind,
            boolean appVisible,
            boolean notificationsEnabled,
            boolean permissionGranted) {
        if (!notificationsEnabled || !permissionGranted) {
            return false;
        }
        return !(suppressWhileVisible(kind) && appVisible);
    }
}
