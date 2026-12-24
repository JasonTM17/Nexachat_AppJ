package com.nexachat.message;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.conversation.dto.MemberFlagsRow;
import com.nexachat.message.dto.SyncRequest;
import com.nexachat.message.dto.SyncResponse;
import com.nexachat.testutil.MutableTimeMeter;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Pageable;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.message.controller.SyncController;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.service.MessageService;
/** B3-T4: SyncController per-user rate limit and duplicate watermark deduplication. */
public class SyncControllerRateLimitTest {

    @Test
    public void enforcesThirtyPerMinuteRateLimitAndDeduplicatesWatermarks() {
        MessageRepository messageRepo = mock(MessageRepository.class);
        ConversationMemberRepository memberRepo = mock(ConversationMemberRepository.class);
        SyncProperties props = new SyncProperties();
        props.setMaxWatermarks(50);
        props.setDeduplicateWatermarks(true);

        MessageService messageService = new MessageService(
                messageRepo,
                mock(MessageAttachmentRepository.class),
                mock(MessageReactionRepository.class),
                mock(ReactionEventRepository.class),
                mock(ConversationRepository.class),
                memberRepo,
                mock(PinnedMessageRepository.class),
                mock(StorageService.class),
                mock(ApplicationEventPublisher.class),
                props);

        MutableTimeMeter meter = new MutableTimeMeter();
        SyncController controller = new SyncController(messageService, new RateLimitService(meter));
        UUID userId = UUID.randomUUID();
        UUID convA = UUID.randomUUID();
        JwtPrincipal principal = new JwtPrincipal(userId);

        when(memberRepo.findMemberFlags(eq(userId), any())).thenReturn(
                List.of(new MemberFlagsRow(convA, false, null, false, false, null)));
        when(messageRepo.findSyncRowsAfter(eq(userId), eq(convA), eq(5L), any(Pageable.class)))
                .thenReturn(List.of());
        when(messageRepo.findMaxSeqByConversationId(eq(convA), any())).thenReturn(10L);

        // Two duplicate entries for convA deduplicate to one query using the highest lastSeq (9L).
        SyncRequest dupReq = new SyncRequest(
                List.of(
                        new SyncRequest.ConversationWatermark(convA, 9L),
                        new SyncRequest.ConversationWatermark(convA, 5L)),
                50, null);
        SyncResponse first = controller.syncDelta(principal, dupReq).getBody();
        assertThat(first).isNotNull();
        assertThat(first.deltas()).hasSize(1);
        verify(messageRepo).findSyncRowsAfter(eq(userId), eq(convA), eq(9L), any(Pageable.class));

        // Exhaust remaining 29/min budget.
        for (int i = 1; i < SyncController.SYNC_PER_MINUTE; i++) {
            controller.syncDelta(principal, dupReq);
        }
        assertThatThrownBy(() -> controller.syncDelta(principal, dupReq))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.RATE_LIMITED);
    }
    @Test
    public void rejectsMoreThanFiftyDistinctConversationsInsteadOfClamping() {
        SyncProperties props = new SyncProperties();
        props.setMaxWatermarks(50);
        props.setDeduplicateWatermarks(true);
        MessageService messageService = new MessageService(
                mock(MessageRepository.class),
                mock(MessageAttachmentRepository.class),
                mock(MessageReactionRepository.class),
                mock(ReactionEventRepository.class),
                mock(ConversationRepository.class),
                mock(ConversationMemberRepository.class),
                mock(PinnedMessageRepository.class),
                mock(StorageService.class),
                mock(ApplicationEventPublisher.class),
                props);
        SyncController controller = new SyncController(messageService, new RateLimitService());
        List<SyncRequest.ConversationWatermark> watermarks = new java.util.ArrayList<>();
        for (int i = 0; i < 51; i++) {
            watermarks.add(new SyncRequest.ConversationWatermark(UUID.randomUUID(), 0L));
        }
        assertThatThrownBy(() -> controller.syncDelta(new JwtPrincipal(UUID.randomUUID()),
                new SyncRequest(watermarks, 50, null)))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

}
