package com.nexachat.scheduled.service;

import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.observability.metrics.ObservabilityMetrics;
import com.nexachat.user.entity.User;
import com.nexachat.user.model.UserAuthValidity;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.scheduled.entity.ScheduledMessage;
import com.nexachat.scheduled.model.DispatchOutcome;
import com.nexachat.scheduled.model.ScheduledMessageDispatch;
import com.nexachat.scheduled.repository.ScheduledMessageRepository;
/**
 * Lock-order contract of {@link ScheduledMessageDispatchService#sendAndMark}:
 * the canonical {@code users -> conversations -> scheduled_messages} order is
 * established before the send runs, so it can never deadlock against
 * {@code ScheduledMessageService.update/cancel} or the account-deletion path.
 */
public class ScheduledMessageDispatchServiceTest {

    private final ScheduledMessageRepository scheduledMessageRepository =
            mock(ScheduledMessageRepository.class);
    private final ConversationRepository conversationRepository = mock(ConversationRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final MessageService messageService = mock(MessageService.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final ObservabilityMetrics metrics = mock(ObservabilityMetrics.class);

    private final ScheduledMessageDispatchService service = new ScheduledMessageDispatchService(
            scheduledMessageRepository, conversationRepository, userRepository,
            messageService, eventPublisher, metrics);

    private final UUID conversationId = UUID.randomUUID();
    private final UUID senderId = UUID.randomUUID();
    private final UUID scheduledId = UUID.randomUUID();
    private final UUID claimToken = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        when(userRepository.lockForKeyShareSorted(anyList())).thenReturn(List.of(senderId));
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(mock(Conversation.class)));
        when(userRepository.findAuthValidityById(senderId))
                .thenReturn(Optional.of(mock(UserAuthValidity.class)));
    }

    private ScheduledMessageDispatch dispatch() {
        return new ScheduledMessageDispatch(
                scheduledId, conversationId, senderId, UUID.randomUUID(),
                "body", Instant.now().plusSeconds(3600), 0, claimToken);
    }

    private ScheduledMessage claimedRow() {
        Conversation conversation = mock(Conversation.class);
        when(conversation.getId()).thenReturn(conversationId);
        User sender = mock(User.class);
        when(sender.getId()).thenReturn(senderId);
        ScheduledMessage row = ScheduledMessage.create(
                conversation, sender, UUID.randomUUID(), "body",
                Instant.now().plusSeconds(3600));
        ReflectionTestUtils.setField(row, "id", scheduledId);
        ReflectionTestUtils.setField(row, "claimToken", claimToken);
        return row;
    }

    @Test
    public void sendAndMarkLocksUserThenConversationThenTheScheduledRowBeforeSending() {
        ScheduledMessageDispatch dispatch = dispatch();
        ScheduledMessage row = claimedRow();
        when(scheduledMessageRepository.findByIdForUpdate(scheduledId))
                .thenReturn(Optional.of(row));
        MessageResponse sent = mock(MessageResponse.class);
        when(sent.id()).thenReturn(UUID.randomUUID());
        when(messageService.send(eq(senderId), eq(conversationId), any()))
                .thenReturn(new MessageService.SendResult(sent, true));

        DispatchOutcome outcome = service.sendAndMark(dispatch);

        assertThat(outcome).isEqualTo(DispatchOutcome.SENT);
        InOrder order = inOrder(userRepository, conversationRepository, scheduledMessageRepository);
        order.verify(userRepository).lockForKeyShareSorted(List.of(senderId));
        order.verify(conversationRepository).findByIdForUpdate(conversationId);
        order.verify(scheduledMessageRepository).findByIdForUpdate(scheduledId);
    }

    @Test
    public void claimLostWhenTheRowIsGoneStillHoldsTheUserAndConversationLocksFirst() {
        ScheduledMessageDispatch dispatch = dispatch();
        when(scheduledMessageRepository.findByIdForUpdate(scheduledId))
                .thenReturn(Optional.empty());

        DispatchOutcome outcome = service.sendAndMark(dispatch);

        assertThat(outcome).isEqualTo(DispatchOutcome.CLAIM_LOST);
        InOrder order = inOrder(userRepository, conversationRepository, scheduledMessageRepository);
        order.verify(userRepository).lockForKeyShareSorted(List.of(senderId));
        order.verify(conversationRepository).findByIdForUpdate(conversationId);
        order.verify(scheduledMessageRepository).findByIdForUpdate(scheduledId);
        verify(messageService, org.mockito.Mockito.never()).send(any(), any(), any());
    }
}
