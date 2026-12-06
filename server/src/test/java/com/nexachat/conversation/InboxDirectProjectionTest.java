package com.nexachat.conversation;

import com.nexachat.conversation.dto.InboxConversationRow;
import com.nexachat.conversation.dto.InboxEntry;
import com.nexachat.message.MessageRepository;
import com.nexachat.presence.PresenceService;
import com.nexachat.streak.StreakService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InboxDirectProjectionTest {

    @Mock private ConversationMemberRepository members;
    @Mock private MessageRepository messages;
    @Mock private PresenceService presence;
    @Mock private StreakService streaks;
    private InboxService inbox;
    private final UUID viewer = UUID.randomUUID();
    private final UUID group = UUID.randomUUID();
    private final UUID direct = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        inbox = new InboxService(members, messages, presence,
                Clock.fixed(Instant.parse("2026-12-06T00:00:00Z"), ZoneOffset.UTC));
        inbox.setStreakService(streaks);
    }

    private static InboxConversationRow row(UUID id, Conversation.Type type) {
        return new InboxConversationRow(id, type, null, null, null, 0L,
                Instant.EPOCH, 0L, false, null, false, false, null);
    }

    private void page(List<InboxConversationRow> rows) {
        List<UUID> ids = rows.stream().map(InboxConversationRow::id).toList();
        when(members.findInboxConversations(viewer, false)).thenReturn(rows);
        when(members.findInboxMemberViews(ids)).thenReturn(List.of());
        when(members.countUnreadByConversation(viewer, ids)).thenReturn(List.of());
    }

    @Test
    void groupOnlyOmitsBothDirectProjectionReaders() {
        page(List.of(row(group, Conversation.Type.GROUP)));
        InboxEntry entry = inbox.listInbox(viewer, null).getFirst();
        assertThat(entry.peerPresence()).isNull();
        assertThat(entry.streakCount()).isZero();
        assertThat(entry.streakAtRisk()).isFalse();
        verifyNoInteractions(presence, streaks);
    }

    @Test
    void mixedPageSendsOnlyDirectIdsAndPreservesOutput() {
        page(List.of(row(group, Conversation.Type.GROUP), row(direct, Conversation.Type.DIRECT)));
        InboxEntry.PeerPresence online = new InboxEntry.PeerPresence(true, null);
        when(presence.peerPresence(eq(viewer), anyCollection())).thenReturn(Map.of(direct, online));
        when(streaks.inboxStreaks(anyCollection()))
                .thenReturn(Map.of(direct, new StreakService.InboxStreak(4, true)));

        List<InboxEntry> entries = inbox.listInbox(viewer, null);
        assertThat(entries).extracting(InboxEntry::id).containsExactly(group, direct);
        assertThat(entries.get(0).peerPresence()).isNull();
        assertThat(entries.get(0).streakCount()).isZero();
        assertThat(entries.get(0).streakAtRisk()).isFalse();
        assertThat(entries.get(1).peerPresence()).isEqualTo(online);
        assertThat(entries.get(1).streakCount()).isEqualTo(4);
        assertThat(entries.get(1).streakAtRisk()).isTrue();
        verify(presence).peerPresence(viewer, List.of(direct));
        verify(streaks).inboxStreaks(List.of(direct));
    }
}
