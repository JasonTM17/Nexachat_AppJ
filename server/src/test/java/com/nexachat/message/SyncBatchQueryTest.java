package com.nexachat.message;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.conversation.dto.MemberFlagsRow;
import com.nexachat.message.dto.ConversationMaxSeq;
import com.nexachat.message.dto.ConversationSyncFence;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.SyncRequest;
import com.nexachat.message.dto.SyncResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Pageable;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.message.entity.Message;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.service.MessageService;
/**
 * Verifies F-08 batching on multi-conversation V1 and V2 syncs:
 * fence/max-seq and hydration queries run once across the request rather than N+1 per watermark.
 */
@ExtendWith(MockitoExtension.class)
public class SyncBatchQueryTest {

    @Mock private ConversationRepository conversationRepository;
    @Mock private ConversationMemberRepository memberRepository;
    @Mock private MessageRepository messageRepository;
    @Mock private MessageAttachmentRepository attachmentRepository;
    @Mock private MessageReactionRepository reactionRepository;
    @Mock private ReactionEventRepository reactionEventRepository;

    private MessageService messageService;
    private final UUID userId = UUID.randomUUID();
    private final UUID convA = UUID.randomUUID();
    private final UUID convB = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        messageService = new MessageService(
                messageRepository,
                attachmentRepository,
                reactionRepository,
                reactionEventRepository,
                conversationRepository,
                memberRepository,
                mock(PinnedMessageRepository.class),
                mock(StorageService.class),
                mock(ApplicationEventPublisher.class),
                new SyncProperties()
        );
        when(memberRepository.findMemberFlags(eq(userId), any())).thenReturn(List.of(
                new MemberFlagsRow(convA, false, null, false, false, null),
                new MemberFlagsRow(convB, false, null, false, false, null)
        ));
    }

    @Test
    public void v2SyncBatchesFencesAndHydrationAcrossMultipleConversations() {
        MessageRow rowA = new MessageRow(UUID.randomUUID(), convA, 1L, userId, "Alice",
                Message.Type.TEXT, "msg A", UUID.randomUUID(), null, Instant.now(), null, null, false, 1L, 1L, null);
        MessageRow rowB = new MessageRow(UUID.randomUUID(), convB, 2L, userId, "Bob",
                Message.Type.TEXT, "msg B", UUID.randomUUID(), null, Instant.now(), null, null, false, 2L, 1L, null);

        when(messageRepository.findSyncFences(eq(userId), any())).thenReturn(List.of(
                new ConversationSyncFence(convA, 5L, 1L, 1L),
                new ConversationSyncFence(convB, 6L, 1L, 2L)
        ));
        when(messageRepository.findSyncChangesBetween(eq(userId), eq(convA), anyLong(), anyLong(), any(Pageable.class)))
                .thenReturn(List.of(rowA));
        when(messageRepository.findSyncChangesBetween(eq(userId), eq(convB), anyLong(), anyLong(), any(Pageable.class)))
                .thenReturn(List.of(rowB));

        SyncRequest request = new SyncRequest(
                List.of(
                        new SyncRequest.ConversationWatermark(convA, 0L, null, 0L, 1L),
                        new SyncRequest.ConversationWatermark(convB, 0L, null, 0L, 1L)
                ),
                50,
                null,
                2
        );

        SyncResponse response = messageService.syncDelta(userId, request);

        assertThat(response.deltas()).hasSize(2);
        assertThat(response.deltas().get(0).changes()).extracting(m -> m.content()).containsExactly("msg A");
        assertThat(response.deltas().get(1).changes()).extracting(m -> m.content()).containsExactly("msg B");

        verify(messageRepository, times(1)).findSyncFences(eq(userId), any());
        verify(messageRepository, never()).findSyncFence(any(), any());
        verify(attachmentRepository, times(1)).findByMessage_IdIn(any());
        verify(messageRepository, times(1)).findE2eeByIdIn(any());
    }

    @Test
    public void v1SyncBatchesMaxSeqAndHydrationAcrossMultipleConversations() {
        MessageRow rowA = new MessageRow(UUID.randomUUID(), convA, 10L, userId, "Alice",
                Message.Type.TEXT, "v1 A", UUID.randomUUID(), null, Instant.now(), null, null);
        MessageRow rowB = new MessageRow(UUID.randomUUID(), convB, 20L, userId, "Bob",
                Message.Type.TEXT, "v1 B", UUID.randomUUID(), null, Instant.now(), null, null);

        when(messageRepository.findMaxSeqByConversationIds(any(), eq(userId))).thenReturn(List.of(
                new ConversationMaxSeq(convA, 10L),
                new ConversationMaxSeq(convB, 20L)
        ));
        when(messageRepository.findSyncRowsAfter(eq(userId), eq(convA), eq(9L), any(Pageable.class)))
                .thenReturn(List.of(rowA));
        when(messageRepository.findSyncRowsAfter(eq(userId), eq(convB), eq(19L), any(Pageable.class)))
                .thenReturn(List.of(rowB));

        SyncRequest request = new SyncRequest(
                List.of(
                        new SyncRequest.ConversationWatermark(convA, 9L),
                        new SyncRequest.ConversationWatermark(convB, 19L)
                ),
                50,
                null
        );

        SyncResponse response = messageService.syncDelta(userId, request);

        assertThat(response.deltas()).hasSize(2);
        assertThat(response.deltas().get(0).maxSeq()).isEqualTo(10L);
        assertThat(response.deltas().get(0).newMessages()).extracting(m -> m.content()).containsExactly("v1 A");
        assertThat(response.deltas().get(1).maxSeq()).isEqualTo(20L);
        assertThat(response.deltas().get(1).newMessages()).extracting(m -> m.content()).containsExactly("v1 B");

        verify(messageRepository, times(1)).findMaxSeqByConversationIds(any(), eq(userId));
        verify(messageRepository, never()).findMaxSeqByConversationId(any(), any());
        verify(attachmentRepository, times(1)).findByMessage_IdIn(any());
    }

    @Test
    public void v1SyncWithSinceBatchesLocksAndSkipsUnchangedConversations() {
        Instant since = Instant.now().minusSeconds(300);
        MessageRow editedA = new MessageRow(UUID.randomUUID(), convA, 5L, userId, "Alice",
                Message.Type.TEXT, "edited A", UUID.randomUUID(), null,
                Instant.now().minusSeconds(600), Instant.now().minusSeconds(60), null);
        com.nexachat.message.dto.MessageSearchProjection editedProj =
                mock(com.nexachat.message.dto.MessageSearchProjection.class);
        when(editedProj.getId()).thenReturn(editedA.id());
        when(editedProj.getConversationId()).thenReturn(convA);
        when(editedProj.getSeq()).thenReturn(editedA.seq());
        when(editedProj.getSenderId()).thenReturn(userId);
        when(editedProj.getSenderDisplayName()).thenReturn("Alice");
        when(editedProj.getType()).thenReturn("TEXT");
        when(editedProj.getContent()).thenReturn("edited A");
        when(editedProj.getClientMessageId()).thenReturn(editedA.clientMessageId());
        when(editedProj.getCreatedAt()).thenReturn(editedA.createdAt());
        when(editedProj.getEditedAt()).thenReturn(editedA.editedAt());
        when(editedProj.getMentionAll()).thenReturn(false);

        when(messageRepository.findMaxSeqByConversationIds(any(), eq(userId))).thenReturn(List.of(
                new ConversationMaxSeq(convA, 10L),
                new ConversationMaxSeq(convB, 20L)
        ));
        when(messageRepository.findConversationIdsWithMutationsSince(eq(userId), any(), eq(since)))
                .thenReturn(List.<Object[]>of(new Object[]{convA, "E"}));
        when(reactionEventRepository.findConversationIdsWithEventsSince(eq(userId), any(), eq(since)))
                .thenReturn(java.util.Set.of());
        when(messageRepository.findSyncEditedRowsPage(userId, convA, 10L, since, 50))
                .thenReturn(List.of(editedProj));

        SyncRequest request = new SyncRequest(
                List.of(
                        new SyncRequest.ConversationWatermark(convA, 10L),
                        new SyncRequest.ConversationWatermark(convB, 20L)
                ),
                50,
                since
        );

        SyncResponse response = messageService.syncDelta(userId, request);

        assertThat(response.deltas()).hasSize(2);
        assertThat(response.deltas().get(0).editedMessages()).extracting(m -> m.content()).containsExactly("edited A");
        assertThat(response.deltas().get(1).editedMessages()).isEmpty();
        verify(reactionEventRepository, times(1)).lockConversationEventsBatch(any());
        verify(reactionEventRepository, never()).lockConversationEvents(any());
        verify(messageRepository, never()).findSyncRowsAfter(any(), any(), anyLong(), any());
        verify(messageRepository, times(1)).findSyncEditedRowsPage(userId, convA, 10L, since, 50);
        verify(messageRepository, never()).findSyncEditedRowsPage(eq(userId), eq(convB), anyLong(), any(), any(Integer.class));
        verify(messageRepository, never()).findSyncDeletedChangesPage(any(), any(), anyLong(), any(), any(Integer.class));
        verify(reactionEventRepository, never()).findSyncEventIdsSince(any(), any(), any(), any(), any(Integer.class));
    }
}
