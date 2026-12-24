package com.nexachat.message;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.MessageRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.message.entity.Message;
import com.nexachat.message.event.MessageCreatedEvent;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.service.MessageService;
/**
 * Unit coverage for {@link MessageService#postSystemMessage} — the
 * server-generated SYSTEM line used by group membership events.
 */
@ExtendWith(MockitoExtension.class)
public class SystemMessageTest {

    @Mock
    private MessageRepository messageRepository;
    @Mock
    private MessageAttachmentRepository attachmentRepository;
    @Mock
    private MessageReactionRepository reactionRepository;
    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private PinnedMessageRepository pinnedMessageRepository;
    @Mock
    private StorageService storageService;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private MessageService messageService;

    private final UUID actorId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        messageService = new MessageService(
                messageRepository, attachmentRepository, reactionRepository,
                mock(ReactionEventRepository.class), conversationRepository, memberRepository,
                pinnedMessageRepository, storageService, eventPublisher, new SyncProperties());
        lenient().when(attachmentRepository.findByMessage_IdIn(any())).thenReturn(List.of());
        lenient().when(reactionRepository.findRowsByMessageIdIn(any())).thenReturn(List.of());
        lenient().when(messageRepository.findAdmittedReplyRefsByIdIn(any(), any())).thenReturn(List.of());
        lenient().when(conversationRepository.findByIdForUpdate(any()))
                .thenReturn(Optional.of(mock(Conversation.class)));
        lenient().when(conversationRepository.incrementAndGetChangeVersion(any())).thenReturn(1L);
    }

    @Test
    public void postSystemMessage_happy_writesSystemRowAndBroadcasts() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, actorId))
                .thenReturn(true);
        when(messageRepository.insertIgnoringDuplicateKey(any(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(1);
        MessageRow stored = new MessageRow(
                UUID.randomUUID(), conversationId, 77L, actorId, "Admin",
                Message.Type.SYSTEM, "Admin added Bob", UUID.randomUUID(),
                null, Instant.now(), null, null, false, 1L, 1L);
        when(messageRepository.findRowBySenderAndClientMessageId(eq(actorId), any()))
                .thenReturn(Optional.of(stored));

        var response = messageService.postSystemMessage(
                actorId, conversationId, "Admin added Bob");

        assertThat(response.type()).isEqualTo("SYSTEM");
        assertThat(response.seq()).isEqualTo(77L);
        assertThat(response.changeVersion()).isEqualTo(1L);
        assertThat(response.generation()).isEqualTo(1L);

        ArgumentCaptor<String> type = ArgumentCaptor.forClass(String.class);
        verify(messageRepository).insertIgnoringDuplicateKey(
                eq(conversationId), eq(actorId), any(UUID.class),
                type.capture(), eq("Admin added Bob"), isNull(), eq(false));
        assertThat(type.getValue()).isEqualTo("SYSTEM");

        verify(conversationRepository).advanceLastMessage(conversationId, stored.id(), 77L);
        verify(conversationRepository).incrementAndGetChangeVersion(conversationId);
        verify(memberRepository).advanceReadWatermark(conversationId, actorId, 77L);

        ArgumentCaptor<MessageCreatedEvent> event = ArgumentCaptor.forClass(MessageCreatedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().conversationId()).isEqualTo(conversationId);
        assertThat(event.getValue().message().type()).isEqualTo("SYSTEM");
        assertThat(event.getValue().subjectUserId()).isNull();
        assertThat(event.getValue().replay()).isFalse();
        // GH#313: SYSTEM lines are published inside the caller's locked
        // transaction, so they also carry the fan-out snapshot (a SYSTEM row
        // is never peer-suppressed).
        assertThat(event.getValue().admittedUserIds()).isNotNull();
        assertThat(event.getValue().peerSuppressedSenderId()).isNull();
    }

    @Test
    public void postSystemMessage_withSubject_carriesSubjectInEvent() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, actorId))
                .thenReturn(true);
        when(messageRepository.insertIgnoringDuplicateKey(any(), any(), any(), any(), any(), any(), anyBoolean()))
                .thenReturn(1);
        UUID subjectId = UUID.randomUUID();
        MessageRow stored = new MessageRow(
                UUID.randomUUID(), conversationId, 78L, actorId, "Admin",
                Message.Type.SYSTEM, "Admin removed Bob", UUID.randomUUID(),
                null, Instant.now(), null, null);
        when(messageRepository.findRowBySenderAndClientMessageId(eq(actorId), any()))
                .thenReturn(Optional.of(stored));

        // Freeze the deliberate fan-out divergence: the SYSTEM removal row is
        // posted BEFORE the member row is deleted, so the in-transaction
        // snapshot still contains the member being removed - their inbox
        // queue keeps receiving the removal line (an old post-commit re-read
        // could never send it because the row was already gone).
        var stillAdmitted = List.of(actorId, subjectId, UUID.randomUUID());
        when(memberRepository.findAdmittedUserIds(eq(conversationId), any()))
                .thenReturn(stillAdmitted);

        messageService.postSystemMessage(actorId, conversationId, "Admin removed Bob", subjectId);

        ArgumentCaptor<MessageCreatedEvent> event = ArgumentCaptor.forClass(MessageCreatedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().subjectUserId()).isEqualTo(subjectId);
        assertThat(event.getValue().replay()).isFalse();
        assertThat(event.getValue().admittedUserIds()).isNotNull();
        assertThat(event.getValue().admittedUserIds()).contains(subjectId);
    }

    @Test
    public void postSystemMessage_blankContent_throwsValidation() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> messageService.postSystemMessage(actorId, conversationId, "  "));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(messageRepository, never()).insertIgnoringDuplicateKey(
                any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    public void postSystemMessage_actorNotMember_throwsNotMember() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, actorId))
                .thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> messageService.postSystemMessage(actorId, conversationId, "x"));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        verify(conversationRepository, never()).incrementAndGetChangeVersion(any());
        verify(messageRepository, never()).insertIgnoringDuplicateKey(
                any(), any(), any(), any(), any(), any(), anyBoolean());
    }
}
