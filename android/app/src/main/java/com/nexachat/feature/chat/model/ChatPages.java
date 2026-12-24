package com.nexachat.feature.chat.model;

import androidx.annotation.Nullable;
import com.nexachat.data.support.ChatMessage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
/** Cursor and overlap rules for conversation history and paged search results. */
public final class ChatPages {
    private ChatPages() {}

    public static List<ChatMessage> mergeSearchResults(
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
    public static Long minimumSequence(List<ChatMessage> messages) {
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
