package com.nexachat.feature.chat.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import com.nexachat.call.CallLauncher;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.feature.groupcall.ui.GroupCallActivity;
import java.util.List;
import org.junit.Test;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
public final class ChatCallRouterTest {
    private final Context context = mock(Context.class);
    private final ChatViewModel.UiState state = mock(ChatViewModel.UiState.class);

    @Test public void groupShortcutsStartRoomEvenWithNoMessageHistory() {
        when(state.isGroup()).thenReturn(true);
        try (var room = mockStatic(GroupCallActivity.class);
             var peer = mockStatic(CallLauncher.class)) {
            ChatCallRouter.launch(context, "room", state, CallMediaType.AUDIO);
            ChatCallRouter.launch(context, "room", state, CallMediaType.VIDEO);
            room.verify(() -> GroupCallActivity.start(context, "room", false));
            room.verify(() -> GroupCallActivity.start(context, "room", true));
            verify(state, never()).getMessages();
            peer.verifyNoInteractions();
        }
    }

    @Test public void directVideoCallResolvesIncomingPeerWhenSummaryIsMissing() {
        ChatMessage mine = mock(ChatMessage.class);
        ChatMessage incoming = mock(ChatMessage.class);
        when(mine.getMine()).thenReturn(true);
        when(incoming.getSenderId()).thenReturn("other");
        when(state.getMessages()).thenReturn(List.of(mine, incoming));
        when(state.getPeerName()).thenReturn("Lan");
        try (var room = mockStatic(GroupCallActivity.class);
             var peer = mockStatic(CallLauncher.class)) {
            ChatCallRouter.launch(context, "direct", state, CallMediaType.VIDEO);
            peer.verify(() -> CallLauncher.start(context, "direct", "other", "Lan",
                    null, CallMediaType.VIDEO, false));
            room.verifyNoInteractions();
        }
    }

    @Test public void directCallInE2eeConversationRequestsRequiredE2ee() {
        when(state.getOtherUserId()).thenReturn("other");
        when(state.getPeerName()).thenReturn("Lan");
        when(state.isE2eeEnabled()).thenReturn(true);
        try (var room = mockStatic(GroupCallActivity.class);
             var peer = mockStatic(CallLauncher.class)) {
            ChatCallRouter.launch(context, "direct", state, CallMediaType.VIDEO);
            peer.verify(() -> CallLauncher.start(context, "direct", "other", "Lan",
                    null, CallMediaType.VIDEO, true));
            room.verifyNoInteractions();
        }
    }
}
