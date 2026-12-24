package com.nexachat.message;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.MessageDeletedPayload;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.message.config.MessageRecallProperties;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.message.entity.Message;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.event.MessageDeletedEvent;
import com.nexachat.message.event.MessageUpdatedEvent;
import com.nexachat.message.event.PinUpdatedEvent;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.service.MessageService;
@ExtendWith(MockitoExtension.class)
public class MessageMutationServiceTest {

    @Mock private MessageRepository messageRepository;
    @Mock private MessageAttachmentRepository attachmentRepository;
    @Mock private MessageReactionRepository reactionRepository;
    @Mock private ConversationRepository conversationRepository;
    @Mock private ConversationMemberRepository memberRepository;
    @Mock private PinnedMessageRepository pinnedMessageRepository;
    @Mock private StorageService storageService;
    @Mock private ApplicationEventPublisher eventPublisher;

    private final UUID userId = UUID.randomUUID();
    private final UUID otherUserId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();
    private MessageService service;
    private User author;
    private Conversation conversation;
    private Message message;

    @BeforeEach
    public void setUp() {
        service = new MessageService(messageRepository, attachmentRepository, reactionRepository,
                mock(ReactionEventRepository.class), conversationRepository, memberRepository,
                pinnedMessageRepository, storageService, eventPublisher, new SyncProperties());
        author = user(userId, "Author");
        conversation = Conversation.direct(author, "a:b");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        message = message(conversation, author, Message.Type.TEXT, "before");
        ReflectionTestUtils.setField(message, "id", messageId);
        ReflectionTestUtils.setField(message, "seq", 17L);
        ReflectionTestUtils.setField(message, "clientMessageId", UUID.randomUUID());
        ReflectionTestUtils.setField(message, "createdAt", Instant.now().minusSeconds(60));
        lenient().when(memberRepository.existsByConversation_IdAndUser_Id(any(), any())).thenReturn(true);
        lenient().when(memberRepository.existsAdmittedAt(any(), any(), any())).thenReturn(true);
        lenient().when(messageRepository.findByIdForUpdate(messageId)).thenReturn(Optional.of(message));
        lenient().when(conversationRepository.findByIdForUpdate(any()))
                .thenReturn(Optional.of(conversation));
        lenient().when(conversationRepository.incrementAndGetChangeVersion(any())).thenReturn(1L);
        lenient().when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(conversation));
        lenient().when(messageRepository.findRowById(messageId)).thenAnswer(ignored -> Optional.of(row(message)));
        lenient().when(attachmentRepository.findByMessage_IdIn(any())).thenReturn(List.of());
        lenient().when(reactionRepository.findRowsByMessageIdIn(any())).thenReturn(List.of());
        lenient().when(messageRepository.findAdmittedReplyRefsByIdIn(any(), any())).thenReturn(List.of());
        lenient().when(memberRepository.findMembers(conversationId)).thenReturn(List.of());
    }

    @Test
    public void editTrimsContentAndPublishesOneUpdatedEvent() {
        var response = service.edit(userId, conversationId, messageId, "  after  ");

        assertThat(response.content()).isEqualTo("after");
        assertThat(response.editedAt()).isNotNull();
        assertThat(message.getContent()).isEqualTo("after");
        assertThat(message.getChangeVersion()).isEqualTo(1L);
        verify(conversationRepository).incrementAndGetChangeVersion(conversationId);
        verify(eventPublisher).publishEvent(any(MessageUpdatedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(MessageDeletedEvent.class));
    }

    @Test
    public void editNonMemberGetsForbiddenBeforeMessageLookup() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(false);

        ApiException error = editError(userId, conversationId, "next");

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(messageRepository, never()).findByIdForUpdate(any());
    }

    @Test
    public void editMissingConversationIsNotMemberBeforeMessageLookup() {
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.empty());

        ApiException error = catchThrowableOfType(ApiException.class,
                () -> service.edit(userId, conversationId, messageId, "next"));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(messageRepository, never()).findByIdForUpdate(any());
    }

    @Test
    public void editWrongConversationIsHiddenAsNotFound() {
        UUID wrongConversationId = UUID.randomUUID();

        ApiException error = editError(userId, wrongConversationId, "next");

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND);
    }

    @Test
    public void editByNonAuthorIsForbidden() {
        ApiException error = editError(otherUserId, conversationId, "next");

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.NOT_MESSAGE_AUTHOR);
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void editDeletedMessageReturnsConflict() {
        ReflectionTestUtils.setField(message, "deletedAt", Instant.parse("2026-11-05T11:00:00Z"));

        ApiException error = editError(userId, conversationId, "next");

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.MESSAGE_DELETED);
    }

    @Test
    public void editRejectsNonTextBlankAndOverlongContent() {
        ReflectionTestUtils.setField(message, "type", Message.Type.FILE);
        assertThat(editError(userId, conversationId, "next").getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        ReflectionTestUtils.setField(message, "type", Message.Type.TEXT);
        assertThat(editError(userId, conversationId, "  \n").getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(editError(userId, conversationId, "x".repeat(10_001)).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void identicalEditDoesNotChangeTimestampOrPublish() {
        Instant editedAt = Instant.parse("2026-11-05T11:00:00Z");
        ReflectionTestUtils.setField(message, "content", "same");
        ReflectionTestUtils.setField(message, "editedAt", editedAt);
        when(messageRepository.findRowById(messageId)).thenReturn(Optional.of(row(message)));

        var response = service.edit(userId, conversationId, messageId, " same ");

        assertThat(response.content()).isEqualTo("same");
        assertThat(response.editedAt()).isEqualTo(editedAt);
        assertThat(message.getChangeVersion()).isZero();
        verify(conversationRepository, never()).incrementAndGetChangeVersion(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void deleteIsAuthorOnlyIdempotentAndPublishesOnce() {
        service.delete(userId, conversationId, messageId);
        Instant deletedAt = message.getDeletedAt();
        service.delete(userId, conversationId, messageId);

        assertThat(deletedAt).isNotNull();
        assertThat(message.getContent()).isNull();
        assertThat(message.getChangeVersion()).isEqualTo(1L);
        verify(conversationRepository, times(1)).incrementAndGetChangeVersion(conversationId);
        verify(reactionRepository).deleteByMessageId(messageId);
        ArgumentCaptor<MessageDeletedEvent> deleted = ArgumentCaptor.forClass(MessageDeletedEvent.class);
        verify(eventPublisher, times(1)).publishEvent(deleted.capture());
        MessageDeletedPayload payload = deleted.getValue().payload();
        assertThat(payload.changeVersion()).isEqualTo(1L);
        assertThat(payload.generation()).isEqualTo(1L);
        assertThat(payload.deletedAt()).isEqualTo(deletedAt);
        verify(eventPublisher, never()).publishEvent(any(MessageUpdatedEvent.class));
    }

    @Test
    public void deleteUsesInjectedClockAndAllowsRecallAtTheExactBoundary() {
        Instant boundary = message.getCreatedAt().plus(MessageRecallProperties.DEFAULT_RECALL_WINDOW);
        service = new MessageService(messageRepository, null, attachmentRepository, reactionRepository,
                mock(ReactionEventRepository.class), conversationRepository, memberRepository,
                pinnedMessageRepository, storageService, eventPublisher, new SyncProperties(),
                Clock.fixed(boundary, ZoneOffset.UTC), new MessageRecallProperties());

        service.delete(userId, conversationId, messageId);

        assertThat(message.getDeletedAt()).isEqualTo(boundary.truncatedTo(ChronoUnit.MICROS));
    }

    @Test
    public void deleteMissingConversationIsNotMemberBeforeMessageLookup() {
        when(conversationRepository.findByIdForUpdate(conversationId)).thenReturn(Optional.empty());

        ApiException error = catchThrowableOfType(ApiException.class,
                () -> service.delete(userId, conversationId, messageId));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(messageRepository, never()).findByIdForUpdate(any());
    }

    @Test
    public void deleteByNonAuthorIsForbidden() {
        ApiException error = catchThrowableOfType(ApiException.class,
                () -> service.delete(otherUserId, conversationId, messageId));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.NOT_MESSAGE_AUTHOR);
        verify(conversationRepository, never()).incrementAndGetChangeVersion(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    // ------------------------------------------------- pre-join history fence

    @Test
    public void editByMemberAdmittedOnlyAfterTheMessageGetsMessageNotFound() {
        // Re-admitted member: joined_at is after the message's created_at.
        when(memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt()))
                .thenReturn(false);

        ApiException error = catchThrowableOfType(ApiException.class,
                () -> service.edit(userId, conversationId, messageId, "next"));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND);
        assertThat(message.getContent()).isEqualTo("before");
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void deleteByMemberAdmittedOnlyAfterTheMessageGetsMessageNotFound() {
        when(memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt()))
                .thenReturn(false);

        ApiException error = catchThrowableOfType(ApiException.class,
                () -> service.delete(userId, conversationId, messageId));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND);
        assertThat(message.getDeletedAt()).isNull();
        verify(reactionRepository, never()).deleteByMessageId(any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void deleteByPostMessageGroupAdminGetsMessageNotFoundForPreJoinMessage() {
        // The actor IS a current group admin, but was not a member when the
        // message was created — the admin delete path must not reach it.
        Conversation group = Conversation.group(author, "Team");
        ReflectionTestUtils.setField(group, "id", conversationId);
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(group));
        // Lenient: the admission fence fires before the admin-role lookup runs.
        lenient().when(conversationRepository.findById(conversationId)).thenReturn(Optional.of(group));
        ReflectionTestUtils.setField(message, "conversation", group);
        lenient().when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.of(adminMember(group)));
        when(memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt()))
                .thenReturn(false);

        ApiException error = catchThrowableOfType(ApiException.class,
                () -> service.delete(userId, conversationId, messageId));

        assertThat(error.getCode()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND);
        assertThat(message.getDeletedAt()).isNull();
        verify(eventPublisher, never()).publishEvent(any());
    }

    private ConversationMember adminMember(Conversation group) {
        return ConversationMember.join(group, author, ConversationMember.Role.ADMIN);
    }

    @Test
    public void deleteRemovesPinAndPublishesPinUpdated() {
        when(pinnedMessageRepository.deleteOne(conversationId, messageId)).thenReturn(1);

        service.delete(userId, conversationId, messageId);

        verify(pinnedMessageRepository).deleteOne(conversationId, messageId);
        verify(eventPublisher).publishEvent(any(PinUpdatedEvent.class));
    }

    @Test
    public void deletedRowsAreSerializedAsTombstonesEvenIfOldContentAndInteractionsRemain() {
        MessageRow raw = new MessageRow(messageId, conversationId, 17L, userId, "Author",
                Message.Type.TEXT, "must not leak", UUID.randomUUID(), null,
                Instant.parse("2026-11-05T10:00:00Z"), null,
                Instant.parse("2026-11-05T11:00:00Z"));
        when(attachmentRepository.findByMessage_IdIn(List.of(messageId))).thenReturn(List.of(
                attachment(userId, message)));
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of(
                new com.nexachat.message.dto.ReactionRow(messageId, otherUserId, "👍")));

        var response = service.toResponses(List.of(raw), otherUserId).get(0);

        assertThat(response.seq()).isEqualTo(17L);
        assertThat(response.content()).isNull();
        assertThat(response.deletedAt()).isNotNull();
        assertThat(response.attachments()).isEmpty();
        assertThat(response.reactions()).isEmpty();
    }

    private ApiException editError(UUID callerId, UUID routeConversationId, String content) {
        if (!routeConversationId.equals(conversationId)) {
            when(memberRepository.existsByConversation_IdAndUser_Id(routeConversationId, callerId)).thenReturn(true);
        }
        return catchThrowableOfType(ApiException.class,
                () -> service.edit(callerId, routeConversationId, messageId, content));
    }

    private MessageRow row(Message value) {
        return new MessageRow(messageId, conversationId, 17L, value.getSender().getId(), "Author",
                value.getType(), value.getContent(), value.getClientMessageId(), null,
                value.getCreatedAt(), value.getEditedAt(), value.getDeletedAt(),
                false, value.getChangeVersion(), 1L);
    }

    private static User user(UUID id, String name) {
        User user = User.create("+84901112233", "hash", name);
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    private static Message message(Conversation conversation, User sender,
                                   Message.Type type, String content) {
        Message message;
        try {
            var constructor = Message.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            message = constructor.newInstance();
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException(exception);
        }
        ReflectionTestUtils.setField(message, "conversation", conversation);
        ReflectionTestUtils.setField(message, "sender", sender);
        ReflectionTestUtils.setField(message, "type", type);
        ReflectionTestUtils.setField(message, "content", content);
        return message;
    }

    private static MessageAttachment attachment(UUID ownerId, Message message) {
        MessageAttachment attachment = MessageAttachment.upload(
                user(ownerId, "Owner"), "attachments/test.png", "test.png", "image/png", 5,
                null, null, null, null);
        ReflectionTestUtils.setField(attachment, "id", UUID.randomUUID());
        attachment.bindTo(message);
        return attachment;
    }
}
