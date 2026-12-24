package com.nexachat.data.support;

import androidx.annotation.NonNull;
import java.util.concurrent.ConcurrentHashMap;
import javax.inject.Inject;
import javax.inject.Singleton;
/** Monotonic caller read watermarks learned from inbox REST payloads. */
@Singleton
public final class InboxReadWatermarkCache {

    private final ConcurrentHashMap<String, Long> byConversation = new ConcurrentHashMap<>();

    @Inject
    public InboxReadWatermarkCache() {
    }

    public void adopt(@NonNull String conversationId, long lastReadSeq) {
        if (lastReadSeq <= 0L) {
            return;
        }
        byConversation.merge(conversationId, lastReadSeq, Math::max);
    }

    /**
     * Caller-only unread bookmark. Unlike {@link #adopt}, this may move the
     * cached watermark backward so opening the chat after mark-as-unread still
     * treats the latest message as unread.
     */
    public void rewind(@NonNull String conversationId, long lastReadSeq) {
        byConversation.put(conversationId, Math.max(0L, lastReadSeq));
    }

    public long peek(@NonNull String conversationId) {
        Long seq = byConversation.get(conversationId);
        return seq == null ? 0L : seq;
    }

    public void clear() {
        byConversation.clear();
    }
}
