package com.nexachat.feature.chat.service;

import android.content.Context;
import androidx.annotation.Nullable;
import com.nexachat.call.CallLauncher;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.feature.groupcall.ui.GroupCallActivity;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
/** Resolves a click against the latest state. Group calls never fall back to a member's direct call. */
public final class ChatCallRouter {
    private ChatCallRouter() {}

    public static void launch(Context context, String conversationId, @Nullable ChatViewModel.UiState state,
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
                state.getPeerName() == null ? "" : state.getPeerName(), null, media,
                state.isE2eeEnabled());
    }
}
