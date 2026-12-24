package com.nexachat.conversation;

import com.nexachat.conversation.dto.InboxConversationRow;
import com.nexachat.conversation.dto.InboxEntry;
import com.nexachat.conversation.dto.InboxLastMessageRow;
import com.nexachat.message.entity.Message;
import com.nexachat.presence.service.PresenceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.InboxHydrationRepository;
import com.nexachat.conversation.service.InboxService;
@ExtendWith(MockitoExtension.class)
public class InboxEncryptedProjectionTest {

    @Mock private ConversationMemberRepository members;
    @Mock private InboxHydrationRepository hydration;
    @Mock private PresenceService presence;

    private final UUID user = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-11-09T10:00:00Z");

    @Test
    public void mixedPreviewUsesOnlyEncryptedFlagFromTheBatchedPreviewQuery() {
        var service = new InboxService(members, hydration, presence,
                Clock.fixed(now, ZoneOffset.UTC));
        UUID encryptedChat = UUID.randomUUID();
        UUID plainChat = UUID.randomUUID();
        UUID encryptedId = UUID.randomUUID();
        UUID plainId = UUID.randomUUID();
        List<UUID> lastMessageIds = List.of(encryptedId, plainId);
        when(members.findInboxConversations(user, false)).thenReturn(List.of(
                row(encryptedChat, encryptedId), row(plainChat, plainId)));
        when(hydration.findLastMessages(lastMessageIds)).thenReturn(List.of(
                message(encryptedChat, encryptedId, "opaque fixture content", true),
                message(plainChat, plainId, "plain preview", false)));

        List<InboxEntry> entries = service.listInbox(user, false);
        assertThat(entries).extracting(InboxEntry::lastMessageEncrypted).containsExactly(true, false);
        assertThat(entries.getFirst().lastMessage().contentSnippet()).isNull();
        assertThat(entries.getLast().lastMessage().contentSnippet()).isEqualTo("plain preview");

        // One IN query carries the preview fields and encryption flag; the
        // old separate encrypted-id lookup is gone.
        verify(hydration).findLastMessages(lastMessageIds);
    }

    @Test
    public void noLastMessageSkipsThePreviewQuery() {
        var service = new InboxService(members, hydration, presence,
                Clock.fixed(now, ZoneOffset.UTC));
        when(members.findInboxConversations(user, false)).thenReturn(List.of(
                new InboxConversationRow(UUID.randomUUID(), Conversation.Type.DIRECT, null, null,
                        null, null, now.minusSeconds(60), 0L, false, null, false, false, null)));

        InboxEntry entry = service.listInbox(user, false).getFirst();

        assertThat(entry.lastMessage()).isNull();
        assertThat(entry.lastMessageEncrypted()).isFalse();
        verify(hydration, never()).findLastMessages(anyCollection());
    }

    private InboxConversationRow row(UUID conversationId, UUID messageId) {
        return new InboxConversationRow(conversationId, Conversation.Type.DIRECT, null, null,
                messageId, 1L, now.minusSeconds(60), 0L, false, null, false, false, null);
    }

    private InboxLastMessageRow message(UUID conversationId, UUID id, String content,
                                        boolean encrypted) {
        return new InboxLastMessageRow(id, conversationId, 1L, peer, Message.Type.TEXT,
                content, now.minusSeconds(1), null, null, encrypted);
    }
}
