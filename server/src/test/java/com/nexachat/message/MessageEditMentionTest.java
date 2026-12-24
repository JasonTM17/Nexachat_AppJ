package com.nexachat.message;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.EditMessageRequest;
import com.nexachat.message.dto.MessageMentionRequest;
import com.nexachat.message.dto.MessageMentionResponse;
import com.nexachat.message.dto.MessageResponse;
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
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.message.entity.Message;
import com.nexachat.message.event.MessageUpdatedEvent;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageMentionRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.service.MessageService;
/**
 * B-07: editing a message with mentions must never carry stale offsets onto
 * new content, and a mention of a member who has since left must be stripped
 * instead of failing the whole text edit — while a genuinely new mention of a
 * non-member stays rejected.
 */
@ExtendWith(MockitoExtension.class)
public class MessageEditMentionTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-17T12:00:00Z"), ZoneOffset.UTC);
    private static final Instant CREATED_AT = Instant.parse("2026-12-17T10:00:00Z");

    @Mock
    private MessageRepository messageRepository;
    @Mock
    private MessageMentionRepository mentionRepository;
    @Mock
    private MessageAttachmentRepository attachmentRepository;
    @Mock
    private MessageReactionRepository reactionRepository;
    @Mock
    private ReactionEventRepository reactionEventRepository;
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

    private final UUID aliceId = UUID.randomUUID();
    private final UUID bobId = UUID.randomUUID();
    private final UUID carolId = UUID.randomUUID();
    private final UUID daveId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();

    private Conversation conversation;
    private MessageService messageService;

    @BeforeEach
    public void setUp() {
        User alice = User.create("+84901112233", "hash", "Alice");
        ReflectionTestUtils.setField(alice, "id", aliceId);
        conversation = Conversation.group(alice, "Mentions");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        messageService = new MessageService(messageRepository, mentionRepository,
                attachmentRepository, reactionRepository, reactionEventRepository,
                conversationRepository, memberRepository, pinnedMessageRepository,
                storageService, eventPublisher, new SyncProperties(), CLOCK);

        lenient().when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        lenient().when(conversationRepository.findById(conversationId))
                .thenReturn(Optional.of(conversation));
        lenient().when(conversationRepository.incrementAndGetChangeVersion(conversationId))
                .thenReturn(7L);
        lenient().when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, aliceId))
                .thenReturn(true);
        lenient().when(memberRepository.existsAdmittedAt(eq(conversationId), eq(aliceId), any()))
                .thenReturn(true);
        lenient().when(attachmentRepository.findByMessage_IdIn(any())).thenReturn(List.of());
        lenient().when(reactionRepository.findRowsByMessageIdIn(any())).thenReturn(List.of());
        lenient().when(messageRepository.findE2eeByIdIn(any())).thenReturn(List.of());
        lenient().when(messageRepository.findReplyRefsByIdIn(any())).thenReturn(List.of());
    }

    private Message stubMessage(String content, List<MessageMentionResponse> existingMentions) {
        User alice = User.create("+84901112233", "hash", "Alice");
        ReflectionTestUtils.setField(alice, "id", aliceId);
        Message message = newMessageWithId(messageId);
        ReflectionTestUtils.setField(message, "conversation", conversation);
        ReflectionTestUtils.setField(message, "sender", alice);
        ReflectionTestUtils.setField(message, "clientMessageId", UUID.randomUUID());
        ReflectionTestUtils.setField(message, "type", Message.Type.TEXT);
        ReflectionTestUtils.setField(message, "content", content);
        ReflectionTestUtils.setField(message, "createdAt", CREATED_AT);
        ReflectionTestUtils.setField(message, "mentionAll", false);
        when(messageRepository.findByIdForUpdate(messageId)).thenReturn(Optional.of(message));
        lenient().when(mentionRepository.findByMessageId(messageId)).thenReturn(existingMentions);
        lenient().when(messageRepository.findRowById(messageId)).thenAnswer(invocation -> Optional.of(
                new MessageRow(messageId, conversationId, 1L, aliceId, "Alice", Message.Type.TEXT,
                        message.getContent(), message.getClientMessageId(), null, message.getCreatedAt(),
                        message.getEditedAt(), null, message.isMentionAll(), 7L, 1L)));
        return message;
    }

    private static Message newMessageWithId(UUID id) {
        try {
            var ctor = Message.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            Message message = ctor.newInstance();
            ReflectionTestUtils.setField(message, "id", id);
            return message;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MessageMentionResponse mention(UUID userId, int offset, int length) {
        return new MessageMentionResponse(userId, offset, length);
    }

    private static MessageMentionRequest requestedMention(UUID userId, int offset, int length) {
        return new MessageMentionRequest(userId, offset, length);
    }

    @Test
    public void contentOnlyEditWithLiveMentionIsRejectedInsteadOfReusingStaleOffsets() {
        Message message = stubMessage("Meet @Bob", List.of(mention(bobId, 5, 4)));
        when(memberRepository.findMemberUserIds(conversationId))
                .thenReturn(List.of(aliceId, bobId, carolId));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> messageService.edit(aliceId, conversationId, messageId,
                        new EditMessageRequest("Meet @Bobby", null, null)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(message.getContent()).isEqualTo("Meet @Bob");
        verify(mentionRepository, never()).replace(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
        verify(conversationRepository, never()).incrementAndGetChangeVersion(any());
    }

    @Test
    public void resentMentionsAreValidatedAgainstNewContentAndReplaceOldOffsets() {
        Message message = stubMessage("Meet @Bob", List.of(mention(bobId, 5, 4)));
        when(memberRepository.findMemberUserIds(conversationId))
                .thenReturn(List.of(aliceId, bobId, carolId));
        when(mentionRepository.findByMessageIds(any()))
                .thenReturn(Map.of(messageId, List.of(mention(carolId, 7, 6))));

        MessageResponse response = messageService.edit(aliceId, conversationId, messageId,
                new EditMessageRequest("Say hi @Carol",
                        List.of(requestedMention(carolId, 7, 6)), false));

        assertThat(message.getContent()).isEqualTo("Say hi @Carol");
        assertThat(message.getEditedAt()).isNotNull();
        assertThat(response.mentions())
                .containsExactly(mention(carolId, 7, 6));
        verify(mentionRepository).replace(messageId, conversationId,
                List.of(mention(carolId, 7, 6)));
        ArgumentCaptor<MessageUpdatedEvent> event = ArgumentCaptor.forClass(MessageUpdatedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().conversationId()).isEqualTo(conversationId);
    }

    @Test
    public void contentOnlyEditStripsMentionOfMemberWhoHasLeft() {
        Message message = stubMessage("Meet @Bob", List.of(mention(bobId, 5, 4)));
        // Bob left the group; Alice and Carol remain.
        when(memberRepository.findMemberUserIds(conversationId))
                .thenReturn(List.of(aliceId, carolId));

        MessageResponse response = messageService.edit(aliceId, conversationId, messageId,
                new EditMessageRequest("Meet @Bob!", null, null));

        assertThat(message.getContent()).isEqualTo("Meet @Bob!");
        assertThat(response.mentions()).isEmpty();
        verify(mentionRepository).replace(messageId, conversationId, List.of());
        verify(eventPublisher).publishEvent(any(MessageUpdatedEvent.class));
    }

    @Test
    public void resendingAnOldMentionOfAMemberWhoLeftIsStrippedNotRejected() {
        Message message = stubMessage("Meet @Bob", List.of(mention(bobId, 5, 4)));
        when(memberRepository.findMemberUserIds(conversationId))
                .thenReturn(List.of(aliceId, carolId));

        MessageResponse response = messageService.edit(aliceId, conversationId, messageId,
                new EditMessageRequest("Meet @Bob!",
                        List.of(requestedMention(bobId, 5, 4)), false));

        assertThat(message.getContent()).isEqualTo("Meet @Bob!");
        assertThat(response.mentions()).isEmpty();
        verify(mentionRepository).replace(messageId, conversationId, List.of());
    }

    @Test
    public void newMentionOfNonMemberIsRejected() {
        Message message = stubMessage("Meet @Carol", List.of(mention(carolId, 5, 6)));
        when(memberRepository.findMemberUserIds(conversationId))
                .thenReturn(List.of(aliceId, carolId));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> messageService.edit(aliceId, conversationId, messageId,
                        new EditMessageRequest("Hi @Dave",
                                List.of(requestedMention(daveId, 3, 5)), false)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(message.getContent()).isEqualTo("Meet @Carol");
        verify(mentionRepository, never()).replace(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void newRangeForADepartedMemberIsRejectedRatherThanTreatedAsStale() {
        Message message = stubMessage("Meet @Bob", List.of(mention(bobId, 5, 4)));
        when(memberRepository.findMemberUserIds(conversationId))
                .thenReturn(List.of(aliceId, carolId));

        // Bob is no longer a member and (6,4) is a NEW range, not the stored
        // legacy (5,4) mention that echoing clients may resend.
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> messageService.edit(aliceId, conversationId, messageId,
                        new EditMessageRequest("Hello @Bob",
                                List.of(requestedMention(bobId, 6, 4)), false)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(message.getContent()).isEqualTo("Meet @Bob");
        verify(mentionRepository, never()).replace(any(), any(), any());
    }
}
