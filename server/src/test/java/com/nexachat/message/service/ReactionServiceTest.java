package com.nexachat.message.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.ReactRequest;
import com.nexachat.message.dto.ReactionRow;
import com.nexachat.message.dto.ReactionSlice;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.message.entity.Message;
import com.nexachat.message.event.ReactionUpdatedEvent;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
/**
 * Unit coverage for {@link ReactionService}: the toggle contract
 * (delete-then-insert, never check-then-act), member enforcement, emoji
 * validation, and the post-toggle aggregate carried by the event.
 */
@ExtendWith(MockitoExtension.class)
public class ReactionServiceTest {

    @Mock
    private MessageRepository messageRepository;
    @Mock
    private MessageReactionRepository reactionRepository;
    @Mock
    private ReactionEventRepository reactionEventRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private ReactionService reactionService;

    private final UUID userId = UUID.randomUUID();
    private final UUID otherId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        reactionService = new ReactionService(
                messageRepository, reactionRepository, reactionEventRepository,
                memberRepository, conversationRepository, userRepository, eventPublisher);
    }

    private Message messageInConversation() {
        User user = User.create("+84921112233", "hash", "Sender");
        ReflectionTestUtils.setField(user, "id", userId);
        Conversation conversation = Conversation.direct(user, "a:b");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        Message message = newMessageWithId(messageId);
        ReflectionTestUtils.setField(message, "conversation", conversation);
        return message;
    }

    private static Message newMessageWithId(UUID id) {
        Message message;
        try {
            var ctor = Message.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            message = ctor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        ReflectionTestUtils.setField(message, "id", id);
        return message;
    }

    private void memberMessage() {
        when(messageRepository.findConversationIdById(messageId))
                .thenReturn(Optional.of(conversationId));
        Message message = messageInConversation();
        when(messageRepository.findByIdForUpdate(messageId))
                .thenReturn(Optional.of(message));
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(message.getConversation()));
        when(memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt()))
                .thenReturn(true);
    }

    @Test
    public void toggle_noExisting_insertsAndPublishesAggregate() {
        memberMessage();
        when(reactionRepository.deleteOne(messageId, userId, "👍")).thenReturn(0);
        when(reactionRepository.insertIgnoringConflict(messageId, userId, "👍")).thenReturn(1);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of(
                new ReactionRow(messageId, userId, "👍"),
                new ReactionRow(messageId, otherId, "👍"),
                new ReactionRow(messageId, otherId, "❤️")));

        reactionService.toggle(userId, messageId, new ReactRequest("👍"));

        verify(reactionRepository).insertIgnoringConflict(messageId, userId, "👍");
        ArgumentCaptor<ReactionUpdatedEvent> event =
                ArgumentCaptor.forClass(ReactionUpdatedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().conversationId()).isEqualTo(conversationId);
        assertThat(event.getValue().payload().messageId()).isEqualTo(messageId);
        assertThat(event.getValue().payload().reactions()).containsExactly(
                new ReactionSlice("❤️", 1, List.of(otherId)),
                new ReactionSlice("👍", 2, List.of(userId, otherId)));
    }

    @Test
    public void toggle_existing_removesAndNeverInserts() {
        memberMessage();
        when(reactionRepository.deleteOne(messageId, userId, "👍")).thenReturn(1);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId)))
                .thenReturn(List.of()); // post-state: nothing left

        reactionService.toggle(userId, messageId, new ReactRequest("👍"));

        verify(reactionRepository, never()).insertIgnoringConflict(any(), any(), any());
        ArgumentCaptor<ReactionUpdatedEvent> event =
                ArgumentCaptor.forClass(ReactionUpdatedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().payload().reactions()).isEmpty();
    }

    @Test
    public void toggle_messageMissing_throwsMessageNotFound() {
        when(messageRepository.findConversationIdById(messageId)).thenReturn(Optional.empty());
        when(messageRepository.findByIdForUpdate(messageId)).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> reactionService.toggle(userId, messageId, new ReactRequest("👍")));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        verify(reactionRepository, never()).deleteOne(any(), any(), any());
    }

    @Test
    public void toggle_peerSuppressedMessageOfSomeoneElse_looksLikeAMissingMessage() {
        Message hidden = messageInConversation();
        User sender = User.create("+84921112244", "hash", "Blocked sender");
        ReflectionTestUtils.setField(sender, "id", otherId);
        ReflectionTestUtils.setField(hidden, "sender", sender);
        ReflectionTestUtils.setField(hidden, "peerSuppressed", true);
        when(messageRepository.findConversationIdById(messageId))
                .thenReturn(Optional.of(conversationId));
        when(messageRepository.findByIdForUpdate(messageId)).thenReturn(Optional.of(hidden));
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(hidden.getConversation()));
        when(memberRepository.existsAdmittedAt(conversationId, userId, hidden.getCreatedAt()))
                .thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> reactionService.toggle(userId, messageId, new ReactRequest("👍")));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND);
        verify(reactionRepository, never()).deleteOne(any(), any(), any());
    }

    @Test
    public void toggle_expiredMessage_isRejectedBeforeThePurgeSweepRuns() {
        Message expired = messageInConversation();
        expired.setExpiresAt(java.time.Instant.now().minusSeconds(60));
        when(messageRepository.findConversationIdById(messageId))
                .thenReturn(Optional.of(conversationId));
        when(messageRepository.findByIdForUpdate(messageId)).thenReturn(Optional.of(expired));
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(expired.getConversation()));
        when(memberRepository.existsAdmittedAt(conversationId, userId, expired.getCreatedAt()))
                .thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> reactionService.toggle(userId, messageId, new ReactRequest("👍")));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.MESSAGE_DELETED);
        verify(reactionRepository, never()).deleteOne(any(), any(), any());
        verify(reactionRepository, never()).insertIgnoringConflict(any(), any(), any());
    }

    @Test
    public void toggle_notMember_throwsNotMember() {
        Message message = messageInConversation();
        when(messageRepository.findConversationIdById(messageId))
                .thenReturn(Optional.of(conversationId));
        when(messageRepository.findByIdForUpdate(messageId))
                .thenReturn(Optional.of(message));
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(message.getConversation()));
        when(memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt()))
                .thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> reactionService.toggle(userId, messageId, new ReactRequest("👍")));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        verify(reactionRepository, never()).deleteOne(any(), any(), any());
    }

    @Test
    public void toggle_preJoinGroupMessage_throwsNotMember() {
        Message preJoin = messageInConversation();
        when(messageRepository.findConversationIdById(messageId))
                .thenReturn(Optional.of(conversationId));
        when(messageRepository.findByIdForUpdate(messageId))
                .thenReturn(Optional.of(preJoin));
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(preJoin.getConversation()));
        when(memberRepository.existsAdmittedAt(conversationId, userId, preJoin.getCreatedAt()))
                .thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> reactionService.toggle(userId, messageId, new ReactRequest("👍")));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(reactionRepository, never()).deleteOne(any(), any(), any());
        verify(reactionRepository, never()).insertIgnoringConflict(any(), any(), any());
    }

    @Test
    public void toggle_blankOrMissingEmoji_throwsValidation() {
        for (ReactRequest bad : new ReactRequest[] {
                new ReactRequest(null), new ReactRequest(""), new ReactRequest("   ")}) {
            ApiException ex = catchThrowableOfType(ApiException.class,
                    () -> reactionService.toggle(userId, messageId, bad));
            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> reactionService.toggle(userId, messageId, null));
        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(messageRepository, never()).findByIdForUpdate(any());
    }

    @Test
    public void toggle_tooLongEmoji_throwsValidation() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> reactionService.toggle(userId, messageId,
                        new ReactRequest("👍".repeat(17))));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(messageRepository, never()).findByIdForUpdate(any());
    }

    @Test
    public void toggle_emojiBoundary_sixteenCodepointsAccepted() {
        memberMessage();
        String maxEmoji = "👍".repeat(16); // 16 code points — VARCHAR(16) fits
        when(reactionRepository.deleteOne(messageId, userId, maxEmoji)).thenReturn(0);
        when(reactionRepository.insertIgnoringConflict(messageId, userId, maxEmoji)).thenReturn(1);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of());

        reactionService.toggle(userId, messageId, new ReactRequest(maxEmoji));

        verify(reactionRepository).insertIgnoringConflict(messageId, userId, maxEmoji);
    }

    @Test
    public void toggle_equivalentUnicodeFormsCollapseToSameReaction() {
        memberMessage();
        String composed = "\u00e9";
        String decomposed = "e\u0301";
        when(reactionRepository.deleteOne(messageId, userId, composed))
                .thenReturn(0)
                .thenReturn(1);
        when(reactionRepository.insertIgnoringConflict(messageId, userId, composed)).thenReturn(1);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of());

        reactionService.toggle(userId, messageId, new ReactRequest(decomposed));
        reactionService.toggle(userId, messageId, new ReactRequest(composed));

        verify(reactionRepository, org.mockito.Mockito.times(2))
                .deleteOne(messageId, userId, composed);
        verify(reactionRepository).insertIgnoringConflict(messageId, userId, composed);
    }

    @Test
    public void toggle_add_recordsAddEvent() {
        memberMessage();
        when(reactionRepository.deleteOne(messageId, userId, "👍")).thenReturn(0);
        when(reactionRepository.insertIgnoringConflict(messageId, userId, "👍")).thenReturn(1);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of());

        reactionService.toggle(userId, messageId, new ReactRequest("👍"));

        verify(reactionEventRepository).insert(conversationId, messageId, userId, "👍", "ADD");
    }

    @Test
    public void toggle_remove_recordsRemoveEvent() {
        memberMessage();
        when(reactionRepository.deleteOne(messageId, userId, "👍")).thenReturn(1);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of());

        reactionService.toggle(userId, messageId, new ReactRequest("👍"));

        verify(reactionEventRepository).insert(conversationId, messageId, userId, "👍", "REMOVE");
    }

    @Test
    public void add_insertsAndRecordsAddEvent() {
        memberMessage();
        when(reactionRepository.insertIgnoringConflict(messageId, userId, "👍")).thenReturn(1);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of());

        reactionService.add(userId, messageId, "👍");

        verify(reactionRepository).insertIgnoringConflict(messageId, userId, "👍");
        verify(reactionEventRepository).insert(conversationId, messageId, userId, "👍", "ADD");
    }

    @Test
    public void add_alreadyPresent_isNoopWithoutEvent() {
        memberMessage();
        when(reactionRepository.insertIgnoringConflict(messageId, userId, "👍")).thenReturn(0);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of());

        reactionService.add(userId, messageId, "👍");

        verify(reactionEventRepository, never()).insert(any(), any(), any(), any(), any());
    }

    @Test
    public void remove_deletesAndRecordsRemoveEvent() {
        memberMessage();
        when(reactionRepository.deleteOne(messageId, userId, "👍")).thenReturn(1);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of());

        reactionService.remove(userId, messageId, "👍");

        verify(reactionRepository).deleteOne(messageId, userId, "👍");
        verify(reactionEventRepository).insert(conversationId, messageId, userId, "👍", "REMOVE");
    }

    @Test
    public void remove_notPresent_isNoopWithoutEvent() {
        memberMessage();
        when(reactionRepository.deleteOne(messageId, userId, "👍")).thenReturn(0);
        when(reactionRepository.findRowsByMessageIdIn(List.of(messageId))).thenReturn(List.of());

        reactionService.remove(userId, messageId, "👍");

        verify(reactionEventRepository, never()).insert(any(), any(), any(), any(), any());
    }

    @Test
    public void add_blankEmoji_throwsValidationWithoutEvent() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> reactionService.add(userId, messageId, "  "));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(messageRepository, never()).findByIdForUpdate(any());
        verify(reactionEventRepository, never()).insert(any(), any(), any(), any(), any());
    }
}
