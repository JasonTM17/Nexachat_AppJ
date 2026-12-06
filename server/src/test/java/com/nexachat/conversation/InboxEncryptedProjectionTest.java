package com.nexachat.conversation;

import com.nexachat.conversation.dto.InboxConversationRow;
import com.nexachat.conversation.dto.InboxEntry;
import com.nexachat.message.Message;
import com.nexachat.message.MessageRepository;
import com.nexachat.message.dto.MessageE2eeRow;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.presence.PresenceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InboxEncryptedProjectionTest {

    @Mock private ConversationMemberRepository members;
    @Mock private MessageRepository messages;
    @Mock private PresenceService presence;

    private final UUID user = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-11-09T10:00:00Z");

    @Test
    void mixedPreviewUsesOnlyEncryptedIds() {
        var service = new InboxService(members, messages, presence, Clock.fixed(now, ZoneOffset.UTC));
        UUID encryptedChat = UUID.randomUUID();
        UUID plainChat = UUID.randomUUID();
        UUID encryptedId = UUID.randomUUID();
        UUID plainId = UUID.randomUUID();
        List<UUID> lastMessageIds = List.of(encryptedId, plainId);
        when(members.findInboxConversations(user, false)).thenReturn(List.of(
                row(encryptedChat, encryptedId), row(plainChat, plainId)));
        when(messages.findRowsByIdIn(lastMessageIds)).thenReturn(List.of(
                message(encryptedChat, encryptedId, "opaque fixture content"),
                message(plainChat, plainId, "plain preview")));
        // Both implementations receive equivalent fixture data. Only the
        // selected projection differs, so the baseline fails on the extra read.
        lenient().when(messages.findE2eeByIdIn(lastMessageIds)).thenReturn(List.of(
                new MessageE2eeRow(encryptedId, "E2EE_V1", "[]")));
        lenient().when(messages.findEncryptedIdsByIdIn(lastMessageIds)).thenReturn(Set.of(encryptedId));

        List<InboxEntry> entries = service.listInbox(user, false);
        assertThat(entries).extracting(InboxEntry::lastMessageEncrypted).containsExactly(true, false);
        assertThat(entries.getFirst().lastMessage().contentSnippet()).isNull();
        assertThat(entries.getLast().lastMessage().contentSnippet()).isEqualTo("plain preview");

        verify(messages, never()).findE2eeByIdIn(anyCollection());
        verify(messages).findEncryptedIdsByIdIn(lastMessageIds);
    }

    @Test
    void noLastMessageSkipsBothEncryptionQueries() {
        var service = new InboxService(members, messages, presence, Clock.fixed(now, ZoneOffset.UTC));
        when(members.findInboxConversations(user, false)).thenReturn(List.of(
                new InboxConversationRow(UUID.randomUUID(), Conversation.Type.DIRECT, null, null,
                        null, null, now.minusSeconds(60), 0L, false, null, false, false, null)));

        InboxEntry entry = service.listInbox(user, false).getFirst();

        assertThat(entry.lastMessage()).isNull();
        assertThat(entry.lastMessageEncrypted()).isFalse();
        verifyNoInteractions(messages);
    }

    private InboxConversationRow row(UUID conversationId, UUID messageId) {
        return new InboxConversationRow(conversationId, Conversation.Type.DIRECT, null, null,
                messageId, 1L, now.minusSeconds(60), 0L, false, null, false, false, null);
    }

    private MessageRow message(UUID conversationId, UUID id, String content) {
        return new MessageRow(id, conversationId, 1L, peer, "Peer", Message.Type.TEXT,
                content, UUID.randomUUID(), null, now.minusSeconds(1), null, null);
    }
}
