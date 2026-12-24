package com.nexachat.core.ui.support;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Objects;
/**
 * One-shot, process-local handoff for launch extras that must navigate to a
 * conversation or clip.
 *
 * <p>{@code MainActivity} is exported for the launcher and QR/App Links, so an
 * external app can send arbitrary extras. Only an in-app caller that first
 * minted a random nonce here can have those extras accepted. The nonce is
 * consumed on first delivery; external or replayed intents are ignored.
 */
public final class InternalLaunchHandoff {

    public static final String EXTRA_NONCE = "com.nexachat.extra.INTERNAL_NONCE";
    private static final int NONCE_BYTES = 24;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Object LOCK = new Object();

    public record NotificationTarget(String conversationId, long epoch, boolean reminder, boolean group) {}

    public record ActivityTarget(
            String notificationId,
            String kind,
            String targetId,
            String actorId,
            String actorName,
            long sessionEpoch) {}

    private static NotificationTarget pendingNotification;
    private static ActivityTarget pendingActivityTarget;
    private static byte[] pendingNonce;
    private static String pendingConversationId;
    private static String pendingClipPostId;

    private InternalLaunchHandoff() {
    }

    /** Stores the pending target and returns the nonce to attach to the intent. */
    public static String prepare(String conversationId, String clipPostId) {
        byte[] nonce = new byte[NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        synchronized (LOCK) {
            pendingNotification = null;
            pendingActivityTarget = null;
            pendingNonce = nonce;
            pendingConversationId = normalize(conversationId);
            pendingClipPostId = normalize(clipPostId);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(nonce);
    }

    /** The exported host receives only a nonce. All destination data stays in this process. */
    public static String prepareNotification(NotificationTarget target) {
        synchronized (LOCK) {
            String nonce = prepare(null, null);
            pendingNotification = target;
            return nonce;
        }
    }

    public static NotificationTarget takeNotification(String nonce) {
        synchronized (LOCK) {
            if (pendingNotification == null || !consume(nonce, null, null)) return null;
            NotificationTarget target = pendingNotification;
            pendingNotification = null;
            return target;
        }
    }

    /** Stores a pending Activity Center target; the exported host receives only the nonce. */
    public static String prepareActivity(ActivityTarget target) {
        synchronized (LOCK) {
            String nonce = prepare(null, null);
            pendingActivityTarget = target;
            return nonce;
        }
    }

    public static ActivityTarget takeActivity(String nonce) {
        synchronized (LOCK) {
            if (pendingActivityTarget == null) return null;
            ActivityTarget target = pendingActivityTarget;
            if (!consume(nonce, null, null)) return null;
            pendingActivityTarget = null;
            return target;
        }
    }

    /**
     * Accepts the target only when the nonce and both target fields match the
     * last in-app preparation. A mismatch leaves a legitimate pending handoff
     * untouched so an unrelated external intent cannot cancel it.
     */
    public static boolean consume(String nonce, String conversationId, String clipPostId) {
        byte[] presented;
        try {
            presented = Base64.getUrlDecoder().decode(nonce == null ? "" : nonce);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        synchronized (LOCK) {
            if (pendingNonce == null || !MessageDigest.isEqual(pendingNonce, presented)) {
                return false;
            }
            boolean fieldsMatch = Objects.equals(pendingConversationId, normalize(conversationId))
                    && Objects.equals(pendingClipPostId, normalize(clipPostId));
            pendingNonce = null;
            pendingConversationId = null;
            pendingClipPostId = null;
            pendingActivityTarget = null;
            return fieldsMatch;
        }
    }

    private static String normalize(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
