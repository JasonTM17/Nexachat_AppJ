package com.nexachat.feature.chat.adapter;

import androidx.annotation.Nullable;
import com.nexachat.data.support.ChatMessage;
/** Meta row visibility for system and ordinary chat rows. */
public final class MessageBubbleMetaRules {

    public enum MetaRowPolicy {
        HIDDEN,
        TIMESTAMP_WITHOUT_RECEIPTS,
        FULL
    }

    private MessageBubbleMetaRules() {
    }

    public static MetaRowPolicy policyFor(@Nullable ChatMessage message) {
        if (message == null) {
            return MetaRowPolicy.FULL;
        }
        if (MessageViewTypeMapper.isSystemMessage(message)) {
            return MetaRowPolicy.TIMESTAMP_WITHOUT_RECEIPTS;
        }
        return MetaRowPolicy.FULL;
    }

    /**
     * Returns true when a row sits directly on the chat canvas without a bubble background,
     * either because it is a known borderless sticker or a media-only photo/video frame.
     */
    public static boolean isBorderlessRow(boolean stickerMessage, boolean mediaOnly) {
        return stickerMessage || mediaOnly;
    }

    /**
     * Borderless rows drawn directly over a chat wallpaper need the dark translucent pill so
     * timestamps and delivery receipts stay legible across arbitrary backgrounds.
     */
    public static boolean useMediaMetaPill(boolean borderlessRow, boolean wallpaperActive) {
        return borderlessRow && wallpaperActive;
    }

    /** Formats a positive video attachment duration as {@code m:ss}, returning null when absent. */
    @Nullable
    public static String formatVideoDuration(@Nullable Long durationMs) {
        if (durationMs == null || durationMs <= 0L) {
            return null;
        }
        return VoiceBubbleBinder.formatDuration(Math.max(1_000L, durationMs));
    }
}
