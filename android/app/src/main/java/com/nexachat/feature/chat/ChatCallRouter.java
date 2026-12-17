package com.nexachat.feature.chat;

import android.content.Context;
import androidx.annotation.Nullable;
import com.nexachat.call.CallLauncher;
import com.nexachat.call.core.CallMediaType;
import com.nexachat.data.ChatMessage;
import com.nexachat.feature.groupcall.GroupCallActivity;

/** Resolves a click against the latest state. Group calls never fall back to a member's direct call. */
final class ChatCallRouter {
    private ChatCallRouter() {}

    static void launch(Context context, String conversationId, @Nullable ChatViewModel.UiState state,
            CallMediaType media) {
        if (state == null) return;
        if (state.isGroup()) {
            GroupCallActivity.start(context, conversationId, media == CallMediaType.VIDEO);
            return;
        }
        String peerId = state.getOtherUserId();
        if (peerId == null) {
            peerId = state.getMessages().stream()
                    .filter(m -> !m.getMine())
                    .map(ChatMessage::getSenderId)
                    .filter(id -> id != null && !id.isBlank())
                    .findFirst()
                    .orElse("");
        }
        CallLauncher.start(context, conversationId, peerId,
                state.getPeerName() == null ? "" : state.getPeerName(), null, media);
    }
}
