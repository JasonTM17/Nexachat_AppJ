package com.nexachat.notification.service;


import com.nexachat.notification.entity.UserDeviceToken;
import java.util.List;
import java.util.UUID;

public interface FcmPushService {

    default void sendNewMessageNotification(UUID recipientId, UUID conversationId, UUID messageId,
                                            long seq, String senderName) {
        sendNewMessageNotification(recipientId, conversationId, messageId, seq, senderName, false);
    }

    void sendNewMessageNotification(UUID recipientId, UUID conversationId, UUID messageId,
                                    long seq, String senderName, boolean mentioned);

    /**
     * Sends account-bound new-message pointers to an explicit token list.
     * Each recipient receives a separate payload, even when several accounts
     * share a physical device token.
     */
    default void sendNewMessageNotification(List<UserDeviceToken> tokens, UUID conversationId,
                                            UUID messageId, long seq, String senderName) {
        sendNewMessageNotification(tokens, conversationId, messageId, seq, senderName, false);
    }

    void sendNewMessageNotification(List<UserDeviceToken> tokens, UUID conversationId,
                                    UUID messageId, long seq, String senderName,
                                    boolean mentioned);

    /**
     * Sends one account-bound new-message pointer to the given tokens of one
     * recipient. The caller has already chosen which tokens that account owns.
     */
    void sendNewMessageNotification(UUID recipientId, List<UserDeviceToken> tokens,
                                    UUID conversationId, UUID messageId, long seq,
                                    String senderName, boolean mentioned);

    void sendCallInviteNotification(UUID recipientId, UUID callId, UUID conversationId,
                                    UUID callerId, String callerName, String callType, long timestamp);

    /**
     * High-priority terminal/cancel pointer for a direct call. Dismisses a
     * ringing notification on other devices and lets a closed app surface a
     * missed-call alert for {@code MISSED} even when STOMP was not connected.
     * Default no-op preserves existing test doubles.
     */
    default void sendCallEndedNotification(UUID recipientId, UUID callId, UUID conversationId,
                                           UUID callerId, String callerName, String reason,
                                           String callType, long timestampMs) {
    }

    /**
     * Pointer-only social activity push. {@code FRIEND_REQUEST} and
     * {@code FRIEND_ACCEPTED} are always dispatched at high priority; other
     * kinds are opt-in via {@code socialNotifications} and use normal priority.
     * Default no-op preserves existing test doubles.
     */
    default void sendSocialActivityNotification(
            UUID recipientId,
            List<UserDeviceToken> tokens,
            UUID notificationId,
            String kind,
            UUID targetId,
            String actorName) {
    }

    /**
     * Same as {@link #sendSocialActivityNotification(UUID, List, UUID, String, UUID, String)}
     * with optional {@code actorId} so clients can match the target row even when
     * the notification id is unavailable or rotated.
     */
    default void sendSocialActivityNotification(
            UUID recipientId,
            List<UserDeviceToken> tokens,
            UUID notificationId,
            String kind,
            UUID targetId,
            UUID actorId,
            String actorName) {
        sendSocialActivityNotification(recipientId, tokens, notificationId, kind, targetId, actorName);
    }

    /**
     * High-priority pointer push when a group call starts (0 -&gt; 1 live seat).
     * Carries bounded metadata only so the client payload stays under 512 bytes.
     */
    default void sendGroupCallStartedNotification(
            UUID recipientId,
            List<UserDeviceToken> tokens,
            UUID conversationId,
            String groupName,
            UUID starterId,
            String starterName,
            boolean video,
            int participants,
            long timestampMs) {
    }

    /**
     * High-priority pointer push when the last live seat leaves or expires so
     * clients can dismiss stale incoming group-call notifications.
     */
    default void sendGroupCallEndedNotification(
            UUID recipientId,
            List<UserDeviceToken> tokens,
            UUID conversationId,
            long timestampMs) {
    }
}
