package com.nexachat.message.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.dto.PinRequest;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.PinnedMessageView;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.message.entity.Message;
import com.nexachat.message.entity.PinnedMessage;
import com.nexachat.message.event.PinUpdatedEvent;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
/**
 * Unit coverage for {@link PinService}: the DIRECT/GROUP pin policy, the
 * ≤3 ceiling, cross-conversation rejection, and idempotent pin/unpin
 * semantics — all against the locked conversation row.
 */
@ExtendWith(MockitoExtension.class)
public class PinServiceTest {

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private MessageRepository messageRepository;
    @Mock
    private PinnedMessageRepository pinRepository;
    @Mock
    private MessageService messageService;
    @Mock
    private com.nexachat.user.repository.UserRepository userRepository;
    @Mock
    private ApplicationEventPublisher eventPublisher;

    private PinService pinService;

    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        pinService = new PinService(
                conversationRepository, memberRepository, messageRepository,
                pinRepository, messageService, userRepository, eventPublisher);
    }

    // ------------------------------------------------------------ fixtures

    private Conversation conversation(Conversation.Type type) {
        User owner = User.create("+84921112233", "hash", "Owner");
        ReflectionTestUtils.setField(owner, "id", userId);
        Conversation conversation = type == Conversation.Type.GROUP
                ? Conversation.group(owner, "Team")
                : Conversation.direct(owner, "a:b");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        return conversation;
    }

    private ConversationMember member(Conversation conversation, ConversationMember.Role role) {
        User user = User.create("+84921112233", "hash", "Member");
        ReflectionTestUtils.setField(user, "id", userId);
        return ConversationMember.join(conversation, user, role);
    }

    private Message messageIn(UUID convId) {
        Message message;
        try {
            var ctor = Message.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            message = ctor.newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        ReflectionTestUtils.setField(message, "id", messageId);
        Conversation conversation = conversation(Conversation.Type.DIRECT);
        ReflectionTestUtils.setField(conversation, "id", convId);
        ReflectionTestUtils.setField(message, "conversation", conversation);
        return message;
    }

    private void directConversationWith(ConversationMember.Role role) {
        Conversation conversation = conversation(Conversation.Type.DIRECT);
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.of(member(conversation, role)));
        when(memberRepository.findCurrentRole(conversationId, userId))
                .thenReturn(Optional.of(role));
    }

    private void groupConversationWith(ConversationMember.Role role) {
        Conversation conversation = conversation(Conversation.Type.GROUP);
        when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.of(member(conversation, role)));
        when(memberRepository.findCurrentRole(conversationId, userId))
                .thenReturn(Optional.of(role));
    }

    private void messageFound() {
        Message message = messageIn(conversationId);
        when(messageRepository.findById(messageId))
                .thenReturn(Optional.of(message));
        when(memberRepository.existsAdmittedAt(conversationId, userId, message.getCreatedAt()))
                .thenReturn(true);
    }

    private PinRequest request() {
        return new PinRequest(messageId);
    }

    private PinnedMessage pinned(UUID id, Instant pinnedAt) {
        PinnedMessage pin = mock(PinnedMessage.class);
        Message message = mock(Message.class);
        User pinnedBy = mock(User.class);
        when(message.getId()).thenReturn(id);
        when(pinnedBy.getId()).thenReturn(userId);
        when(pin.getMessage()).thenReturn(message);
        when(pin.getPinnedBy()).thenReturn(pinnedBy);
        when(pin.getPinnedAt()).thenReturn(pinnedAt);
        return pin;
    }

    // -------------------------------------------------------------------- pin

    @Test
    public void pin_directMember_pinsAndPublishes() {
        directConversationWith(ConversationMember.Role.MEMBER);
        messageFound();
        when(pinRepository.existsByConversation_IdAndMessage_Id(conversationId, messageId))
                .thenReturn(false);
        when(pinRepository.countVisibleByConversation(conversationId, userId)).thenReturn(1L);
        when(pinRepository.insertIgnoringConflict(conversationId, messageId, userId)).thenReturn(1);

        pinService.pin(userId, conversationId, request());

        verify(pinRepository).insertIgnoringConflict(conversationId, messageId, userId);
        ArgumentCaptor<PinUpdatedEvent> event = ArgumentCaptor.forClass(PinUpdatedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().conversationId()).isEqualTo(conversationId);
        assertThat(event.getValue().payload().messageId()).isEqualTo(messageId);
        assertThat(event.getValue().payload().pinned()).isTrue();
    }

    @Test
    public void pin_groupMember_throwsNotAdmin() {
        groupConversationWith(ConversationMember.Role.MEMBER);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.pin(userId, conversationId, request()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        verify(pinRepository, never()).insertIgnoringConflict(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void pin_groupAdmin_pins() {
        groupConversationWith(ConversationMember.Role.ADMIN);
        messageFound();
        when(pinRepository.existsByConversation_IdAndMessage_Id(conversationId, messageId))
                .thenReturn(false);
        when(pinRepository.countVisibleByConversation(conversationId, userId)).thenReturn(0L);
        when(pinRepository.insertIgnoringConflict(conversationId, messageId, userId)).thenReturn(1);

        pinService.pin(userId, conversationId, request());

        verify(pinRepository).insertIgnoringConflict(conversationId, messageId, userId);
        verify(eventPublisher).publishEvent(any(PinUpdatedEvent.class));
    }

    @Test
    public void pin_fourthVisiblePin_throwsPinLimit() {
        directConversationWith(ConversationMember.Role.MEMBER);
        messageFound();
        when(pinRepository.existsByConversation_IdAndMessage_Id(conversationId, messageId))
                .thenReturn(false);
        when(pinRepository.countVisibleByConversation(conversationId, userId))
                .thenReturn((long) PinService.MAX_PINS_PER_CONVERSATION);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.pin(userId, conversationId, request()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.PIN_LIMIT);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.CONFLICT.value());
        verify(pinRepository, never()).insertIgnoringConflict(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void pin_suppressedPeerPinsDoNotConsumeTheVictimPinBudget() {
        // A silently blocked peer pinned 3 of its own peer_suppressed
        // messages: the victim must still be able to pin 3 visible ones.
        // Old behavior counted ALL pins (countByConversation_Id = 3) and
        // rejected with PIN_LIMIT here.
        directConversationWith(ConversationMember.Role.MEMBER);
        messageFound();
        when(pinRepository.existsByConversation_IdAndMessage_Id(conversationId, messageId))
                .thenReturn(false);
        // Lenient: the pre-fix code counted ALL pins here (3 suppressed pins
        // ⇒ PIN_LIMIT); the fixed code never reads the unfiltered count.
        lenient().when(pinRepository.countByConversation_Id(conversationId))
                .thenReturn((long) PinService.MAX_PINS_PER_CONVERSATION);
        // Scenario flavor: the 3 existing pins are the peer's suppressed ones.
        lenient().when(pinRepository.countSuppressedByConversation(conversationId))
                .thenReturn((long) PinService.MAX_PINS_PER_CONVERSATION);
        when(pinRepository.countVisibleByConversation(conversationId, userId)).thenReturn(0L);
        when(pinRepository.insertIgnoringConflict(conversationId, messageId, userId)).thenReturn(1);

        pinService.pin(userId, conversationId, request());

        verify(pinRepository).countVisibleByConversation(conversationId, userId);
        verify(pinRepository, never()).countSuppressedByConversation(any());
        verify(pinRepository).insertIgnoringConflict(conversationId, messageId, userId);
    }

    @Test
    public void pin_suppressedMessageCountsAgainstTheSuppressedBudget() {
        // Only the suppressed sender can pin a suppressed row; the ceiling
        // for that path is the suppressed-pin count, not the visible one.
        directConversationWith(ConversationMember.Role.MEMBER);
        Message suppressed = suppressedMessageSentBy(userId);
        when(messageRepository.findById(messageId)).thenReturn(Optional.of(suppressed));
        when(memberRepository.existsAdmittedAt(conversationId, userId, suppressed.getCreatedAt()))
                .thenReturn(true);
        when(pinRepository.existsByConversation_IdAndMessage_Id(conversationId, messageId))
                .thenReturn(false);
        // Lenient: the pre-fix code read the unfiltered count here (0 ⇒ the
        // pin would be inserted); the fixed code must consult the suppressed
        // budget instead.
        lenient().when(pinRepository.countByConversation_Id(conversationId)).thenReturn(0L);
        when(pinRepository.countSuppressedByConversation(conversationId))
                .thenReturn((long) PinService.MAX_PINS_PER_CONVERSATION);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.pin(userId, conversationId, request()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.PIN_LIMIT);
        verify(pinRepository).countSuppressedByConversation(conversationId);
        verify(pinRepository, never()).countVisibleByConversation(any(), any());
        verify(pinRepository, never()).insertIgnoringConflict(any(), any(), any());
    }

    @Test
    public void pin_suppressedMessageWithinBudget_pins() {
        directConversationWith(ConversationMember.Role.MEMBER);
        Message suppressed = suppressedMessageSentBy(userId);
        when(messageRepository.findById(messageId)).thenReturn(Optional.of(suppressed));
        when(memberRepository.existsAdmittedAt(conversationId, userId, suppressed.getCreatedAt()))
                .thenReturn(true);
        when(pinRepository.existsByConversation_IdAndMessage_Id(conversationId, messageId))
                .thenReturn(false);
        when(pinRepository.countSuppressedByConversation(conversationId)).thenReturn(1L);
        when(pinRepository.insertIgnoringConflict(conversationId, messageId, userId)).thenReturn(1);

        pinService.pin(userId, conversationId, request());

        verify(pinRepository).insertIgnoringConflict(conversationId, messageId, userId);
    }

    private Message suppressedMessageSentBy(UUID senderId) {
        Message message = messageIn(conversationId);
        User sender = User.create("+84921112233", "hash", "Sender");
        ReflectionTestUtils.setField(sender, "id", senderId);
        ReflectionTestUtils.setField(message, "sender", sender);
        ReflectionTestUtils.setField(message, "peerSuppressed", true);
        ReflectionTestUtils.setField(message, "createdAt", Instant.parse("2026-12-01T10:00:00Z"));
        return message;
    }

    @Test
    public void pin_alreadyPinned_isIdempotentNoop() {
        directConversationWith(ConversationMember.Role.MEMBER);
        messageFound();
        when(pinRepository.existsByConversation_IdAndMessage_Id(conversationId, messageId))
                .thenReturn(true);

        pinService.pin(userId, conversationId, request());

        // No limit check and no write — but the truthful frame still goes out.
        verify(pinRepository, never()).countVisibleByConversation(any(), any());
        verify(pinRepository, never()).countSuppressedByConversation(any());
        verify(pinRepository, never()).insertIgnoringConflict(any(), any(), any());
        verify(eventPublisher).publishEvent(any(PinUpdatedEvent.class));
    }

    @Test
    public void pin_messageInOtherConversation_throwsValidation() {
        directConversationWith(ConversationMember.Role.MEMBER);
        when(messageRepository.findById(messageId))
                .thenReturn(Optional.of(messageIn(UUID.randomUUID())));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.pin(userId, conversationId, request()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(pinRepository, never()).insertIgnoringConflict(any(), any(), any());
    }

    @Test
    public void pin_messageMissing_throwsMessageNotFound() {
        directConversationWith(ConversationMember.Role.MEMBER);
        when(messageRepository.findById(messageId)).thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.pin(userId, conversationId, request()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.MESSAGE_NOT_FOUND);
    }

    @Test
    public void pin_notMember_throwsNotMember() {
        // Member check runs before the conversation lock — no lock stub.
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.pin(userId, conversationId, request()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
    }

    @Test
    public void pin_conversationMissing_throwsNotMember() {
        // A missing conversation has no member rows either, so the
        // identity-first ordering denies with NOT_MEMBER before the
        // CONVERSATION_NOT_FOUND lock path is ever reached.
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.pin(userId, conversationId, request()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
    }

    // ------------------------------------------------------------------ unpin

    @Test
    public void unpin_member_removesAndPublishesFalse() {
        directConversationWith(ConversationMember.Role.MEMBER);
        messageFound();
        when(pinRepository.deleteOne(conversationId, messageId)).thenReturn(1);

        pinService.unpin(userId, conversationId, messageId);

        ArgumentCaptor<PinUpdatedEvent> event = ArgumentCaptor.forClass(PinUpdatedEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().payload().messageId()).isEqualTo(messageId);
        assertThat(event.getValue().payload().pinned()).isFalse();
    }

    @Test
    public void unpin_groupMember_throwsNotAdmin() {
        groupConversationWith(ConversationMember.Role.MEMBER);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.unpin(userId, conversationId, messageId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);
        verify(pinRepository, never()).deleteOne(any(), any());
    }

    @Test
    public void unpin_notMember_throwsNotMember() {
        when(memberRepository.findByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.unpin(userId, conversationId, messageId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        verify(pinRepository, never()).deleteOne(any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void unpin_messageInOtherConversation_throwsValidation() {
        // Without the same-conversation check a member could inject a
        // spurious PIN_UPDATED{pinned:false} frame for a foreign message id.
        directConversationWith(ConversationMember.Role.MEMBER);
        when(messageRepository.findById(messageId))
                .thenReturn(Optional.of(messageIn(UUID.randomUUID())));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.unpin(userId, conversationId, messageId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(pinRepository, never()).deleteOne(any(), any());
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    public void pin_preJoinMessage_throwsNotMember() {
        groupConversationWith(ConversationMember.Role.ADMIN);
        Message oldMsg = messageIn(conversationId);
        when(messageRepository.findById(messageId)).thenReturn(Optional.of(oldMsg));
        when(memberRepository.existsAdmittedAt(conversationId, userId, oldMsg.getCreatedAt()))
                .thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.pin(userId, conversationId, request()));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(pinRepository, never()).insertIgnoringConflict(any(), any(), any());
    }

    @Test
    public void pin_reclaimsExpiredPinsBeforeLimitCheck() {
        directConversationWith(ConversationMember.Role.MEMBER);
        messageFound();
        when(pinRepository.existsByConversation_IdAndMessage_Id(conversationId, messageId))
                .thenReturn(false);
        when(pinRepository.countVisibleByConversation(conversationId, userId)).thenReturn(2L);
        when(pinRepository.insertIgnoringConflict(conversationId, messageId, userId)).thenReturn(1);

        pinService.pin(userId, conversationId, request());

        verify(pinRepository).deleteExpiredForConversation(org.mockito.ArgumentMatchers.eq(conversationId), any());
        verify(pinRepository).insertIgnoringConflict(conversationId, messageId, userId);
    }

    @Test
    public void unpin_expiredDisappearingMessage_succeeds() {
        directConversationWith(ConversationMember.Role.MEMBER);
        Message expired = messageIn(conversationId);
        expired.setExpiresAt(Instant.now().minusSeconds(60));
        when(messageRepository.findById(messageId)).thenReturn(Optional.of(expired));
        when(memberRepository.existsAdmittedAt(conversationId, userId, expired.getCreatedAt()))
                .thenReturn(true);
        when(pinRepository.deleteOne(conversationId, messageId)).thenReturn(1);

        pinService.unpin(userId, conversationId, messageId);

        verify(pinRepository).deleteOne(conversationId, messageId);
        verify(eventPublisher).publishEvent(any(PinUpdatedEvent.class));
    }

    // -------------------------------------------------------------- listPins

    @Test
    public void listPins_notMember_throwsNotMember() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(false);
        when(conversationRepository.existsById(conversationId)).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.listPins(userId, conversationId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.FORBIDDEN.value());
        verify(pinRepository, never()).findByConversation_IdOrderByPinnedAtDesc(any());
    }

    @Test
    public void listPins_newestFirstBatchHydratesMessagesOnce() {
        Instant newerAt = Instant.parse("2026-01-02T00:00:00Z");
        Instant olderAt = Instant.parse("2026-01-01T00:00:00Z");
        UUID newerId = UUID.randomUUID();
        UUID olderId = UUID.randomUUID();
        PinnedMessage newerPin = pinned(newerId, newerAt);
        PinnedMessage olderPin = pinned(olderId, olderAt);
        Conversation direct = conversation(Conversation.Type.DIRECT);
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        when(pinRepository.findByConversation_IdOrderByPinnedAtDesc(conversationId))
                .thenReturn(List.of(newerPin, olderPin));

        MessageRow newerRow = new MessageRow(
                newerId, conversationId, 2L, userId, "Member", Message.Type.TEXT,
                "newer", UUID.randomUUID(), null, newerAt, null, null);
        MessageRow olderRow = new MessageRow(
                olderId, conversationId, 1L, userId, "Member", Message.Type.TEXT,
                "older", UUID.randomUUID(), null, olderAt, null, null);
        when(messageRepository.findAdmittedRowsByIdIn(userId, List.of(newerId, olderId)))
                .thenReturn(List.of(olderRow, newerRow));
        MessageResponse newerResponse = new MessageResponse(
                newerId, conversationId, 2L, userId, "Member", "TEXT", "newer",
                null, null, null, List.of(), List.of(), newerAt, null, null);
        MessageResponse olderResponse = new MessageResponse(
                olderId, conversationId, 1L, userId, "Member", "TEXT", "older",
                null, null, null, List.of(), List.of(), olderAt, null, null);
        when(messageService.toResponses(List.of(newerRow, olderRow), userId))
                .thenReturn(List.of(newerResponse, olderResponse));

        List<PinnedMessageView> pins = pinService.listPins(userId, conversationId);

        assertThat(pins).extracting(PinnedMessageView::messageId)
                .containsExactly(newerId, olderId);
        verify(messageService, times(1)).toResponses(List.of(newerRow, olderRow), userId);
        verify(messageService, never()).toResponse(any(), any());
    }

    @Test
    public void listPins_conversationMissing_throwsConversationNotFound() {
        when(conversationRepository.existsById(conversationId)).thenReturn(false);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> pinService.listPins(userId, conversationId));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);
        assertThat(ex.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND.value());
        verify(memberRepository).existsByConversation_IdAndUser_Id(conversationId, userId);
    }
}
