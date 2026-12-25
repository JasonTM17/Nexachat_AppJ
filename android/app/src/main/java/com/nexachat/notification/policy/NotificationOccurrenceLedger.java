package com.nexachat.notification.policy;

import java.util.function.BooleanSupplier;
/** Durable, occurrence-keyed gate for notification side effects. */
public interface NotificationOccurrenceLedger {
    /** Returns true when this occurrence has already been delivered or is delivered now. */
    boolean deliverOnce(String occurrenceKey, BooleanSupplier publish);

    /** True when this exact occurrence was already published within retention. */
    default boolean isDelivered(String occurrenceKey) {
        return false;
    }

    /**
     * True when a newer or equal message sequence for this recipient and
     * conversation was already delivered; a delayed older pointer can be
     * skipped before any sync or hydration work.
     */
    default boolean isMessageDelivered(
            String recipientId, String conversationId, long sequence) {
        return false;
    }

    /**
     * Message occurrence delivery ordered by server sequence per recipient and
     * conversation. A delayed retry for an older sequence must not overwrite or
     * re-alert a notification already published for a newer message in the same chat.
     */
    default boolean deliverMessageOnce(
            String recipientId, String conversationId, long sequence,
            String occurrenceKey, BooleanSupplier publish) {
        return deliverOnce(occurrenceKey, publish);
    }
}
