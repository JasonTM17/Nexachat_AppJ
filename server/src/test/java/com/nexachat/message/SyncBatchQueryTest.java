package com.nexachat.message;

import com.nexachat.attachment.StorageService;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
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

/**
 * Verifies F-08 batching on multi-conversation V1 and V2 syncs:
 * fence/max-seq and hydration queries run once across the request rather than N+1 per watermark.
 */
@ExtendWith(MockitoExtension.class)
class SyncBatchQueryTest {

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
    void setUp() {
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
    void v2SyncBatchesFencesAndHydrationAcrossMultipleConversations() {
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
    void v1SyncBatchesMaxSeqAndHydrationAcrossMultipleConversations() {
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
}
