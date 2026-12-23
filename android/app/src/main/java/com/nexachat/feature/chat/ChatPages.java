package com.nexachat.feature.chat;

import androidx.annotation.Nullable;
import com.nexachat.data.ChatMessage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** Cursor and overlap rules for conversation history and paged search results. */
final class ChatPages {
    private ChatPages() {}

    static List<ChatMessage> mergeSearchResults(
            List<ChatMessage> current, List<ChatMessage> page) {
        LinkedHashMap<String, ChatMessage> unique = new LinkedHashMap<>();
        for (ChatMessage message : current) {
            unique.putIfAbsent(message.getId(), message);
        }
        for (ChatMessage message : page) {
            unique.putIfAbsent(message.getId(), message);
        }
        return new ArrayList<>(unique.values());
    }

    @Nullable
    static Long minimumSequence(List<ChatMessage> messages) {
        Long minimum = null;
        for (ChatMessage message : messages) {
            Long sequence = message.getSeq();
            if (sequence != null && (minimum == null || sequence < minimum)) {
                minimum = sequence;
            }
        }
        return minimum;
    }
}
