package com.nexachat.message;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.ChatAckRequest;
import com.nexachat.message.dto.DeliveryReceiptPayload;
import com.nexachat.message.dto.DeliveryRequest;
import com.nexachat.message.dto.ReadRequest;
import com.nexachat.ws.model.EventEnvelope;
import com.nexachat.ws.model.StompUserPrincipal;
import com.nexachat.ws.model.WsEventType;
import com.nexachat.ws.controller.WsMessageController;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.message.controller.MessageController;
import com.nexachat.message.event.MessageDeliveredEvent;
import com.nexachat.message.listener.MessageBroadcastListener;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.service.MessageService;
@ExtendWith(MockitoExtension.class)
public class MessageDeliveryReceiptTest {

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private MessageRepository messageRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;
    @Mock
    private SimpMessagingTemplate messaging;

    private MessageService messageService;
    private MessageController messageController;
    private WsMessageController wsController;
    private MessageBroadcastListener broadcastListener;

    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final JwtPrincipal jwtPrincipal = new JwtPrincipal(userId);
    private final StompUserPrincipal stompPrincipal = new StompUserPrincipal(userId);

    @BeforeEach
    public void setUp() {
        messageService = new MessageService(
                messageRepository,
                mock(MessageAttachmentRepository.class),
                mock(MessageReactionRepository.class),
                mock(ReactionEventRepository.class),
                conversationRepository,
                memberRepository,
                mock(PinnedMessageRepository.class),
                mock(com.nexachat.attachment.service.StorageService.class),
                eventPublisher,
                new SyncProperties()
        );
        messageController = new MessageController(messageService);
        wsController = new WsMessageController(messageService, messaging);
        broadcastListener = new MessageBroadcastListener(messaging, memberRepository,
                messageRepository,
                mock(com.nexachat.user.repository.UserRepository.class));
    }

    @Test
    public void markDeliveredAdvancesWatermarkAndPublishesEvent() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        when(messageRepository.findMaxSeqByConversationId(eq(conversationId), any())).thenReturn(100L);
        when(memberRepository.findDeliveredWatermark(conversationId, userId)).thenReturn(42L);

        messageService.markDelivered(conversationId, userId, 42L);

        verify(messageRepository).findMaxSeqByConversationId(conversationId, userId);
        verify(memberRepository).advanceDeliveredWatermark(conversationId, userId, 42L);
        ArgumentCaptor<MessageDeliveredEvent> captor = ArgumentCaptor.forClass(MessageDeliveredEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());

        MessageDeliveredEvent published = captor.getValue();
        assertThat(published.conversationId()).isEqualTo(conversationId);
        assertThat(published.userId()).isEqualTo(userId);
        assertThat(published.upToSeq()).isEqualTo(42L);
    }

    @Test
    public void markDeliveredRejectsNegativeSeq() {
        assertThatThrownBy(() -> messageService.markDelivered(conversationId, userId, -1L))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void markDeliveredRejectsSeqExceedingMaxSeq() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        when(messageRepository.findMaxSeqByConversationId(eq(conversationId), any())).thenReturn(50L);

        assertThatThrownBy(() -> messageService.markDelivered(conversationId, userId, 99L))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void markDeliveredRejectsNonMember() {
        when(conversationRepository.existsById(conversationId)).thenReturn(true);
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(false);

        assertThatThrownBy(() -> messageService.markDelivered(conversationId, userId, 10L))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo(ApiErrorCode.NOT_MEMBER);
    }

    @Test
    public void broadcastListenerEmitsDeliveredEventOnTopic() {
        MessageDeliveredEvent event = new MessageDeliveredEvent(conversationId, userId, 42L);
        broadcastListener.onMessageDelivered(event);

        ArgumentCaptor<EventEnvelope> captor = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(messaging).convertAndSend(eq("/topic/conversations." + conversationId), captor.capture());

        EventEnvelope envelope = captor.getValue();
        assertThat(envelope.eventType()).isEqualTo(WsEventType.MESSAGE_DELIVERED);
        assertThat(envelope.conversationId()).isEqualTo(conversationId);
        assertThat(envelope.payload()).isInstanceOf(DeliveryReceiptPayload.class);
        DeliveryReceiptPayload payload = (DeliveryReceiptPayload) envelope.payload();
        assertThat(payload.userId()).isEqualTo(userId);
        assertThat(payload.upToSeq()).isEqualTo(42L);
    }

    @Test
    public void restEndpointMarkDeliveredReturnsNoContent() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        when(messageRepository.findMaxSeqByConversationId(eq(conversationId), any())).thenReturn(50L);

        ResponseEntity<Void> response = messageController.markDelivered(
                jwtPrincipal, conversationId, new DeliveryRequest(25L));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(memberRepository).advanceDeliveredWatermark(conversationId, userId, 25L);
    }

    @Test
    public void wsControllerHandlesScopedDeliveredMapping() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        when(messageRepository.findMaxSeqByConversationId(eq(conversationId), any())).thenReturn(50L);

        wsController.delivered(conversationId, new DeliveryRequest(30L), stompPrincipal);

        verify(memberRepository).advanceDeliveredWatermark(conversationId, userId, 30L);
    }

    @Test
    public void wsControllerHandlesGlobalChatDeliveryAck() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        when(messageRepository.findMaxSeqByConversationId(eq(conversationId), any())).thenReturn(50L);

        wsController.chatDeliveryAck(new DeliveryRequest(conversationId, 35L), stompPrincipal);

        verify(memberRepository).advanceDeliveredWatermark(conversationId, userId, 35L);
    }

    @Test
    public void wsControllerHandlesGlobalChatReadAck() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        when(messageRepository.findMaxSeqByConversationId(eq(conversationId), any())).thenReturn(50L);

        wsController.chatReadAck(new ChatAckRequest(conversationId, 40L), stompPrincipal);

        verify(memberRepository).advanceReadWatermark(conversationId, userId, 40L);
    }

    @Test
    public void markReadAdvancesDeliveredWatermarkToo() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        when(messageRepository.findMaxSeqByConversationId(eq(conversationId), any())).thenReturn(100L);

        messageService.markRead(userId, conversationId, new ReadRequest(80L));

        verify(memberRepository).advanceReadWatermark(conversationId, userId, 80L);
        verify(memberRepository).advanceDeliveredWatermark(conversationId, userId, 80L);
    }
}
