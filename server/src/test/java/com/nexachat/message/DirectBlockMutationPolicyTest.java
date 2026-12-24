package com.nexachat.message;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.disappearing.service.DisappearingMessagesService;
import com.nexachat.disappearing.dto.DisappearingRequest;
import com.nexachat.e2ee.service.E2eeConversationService;
import com.nexachat.e2ee.service.E2eeDeviceService;
import com.nexachat.e2ee.config.E2eeProperties;
import com.nexachat.e2ee.dto.E2eeDeviceView;
import com.nexachat.message.dto.EditMessageRequest;
import com.nexachat.message.dto.PinRequest;
import com.nexachat.message.dto.ReactRequest;
import com.nexachat.reminder.repository.ConversationReminderRepository;
import com.nexachat.reminder.service.ReminderService;
import com.nexachat.reminder.dto.CreateReminderRequest;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.message.config.MessageRecallProperties;
import com.nexachat.message.config.SyncProperties;
import com.nexachat.message.entity.Message;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageReactionRepository;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.repository.PinnedMessageRepository;
import com.nexachat.message.repository.ReactionEventRepository;
import com.nexachat.message.repository.RequestIdempotencyRepository;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.service.PinService;
import com.nexachat.message.service.ReactionService;
/**
 * Verifies V38 DIRECT-conversation block enforcement across disappearing timers,
 * E2EE toggles and state device visibility, pins, reactions, reminders, and
 * message edits.
 */
public class DirectBlockMutationPolicyTest {

    private final UUID callerId = UUID.randomUUID();
    private final UUID peerId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();

    private Conversation directConversation() {
        User owner = User.create("+84921110001", "hash", "Caller");
        ReflectionTestUtils.setField(owner, "id", callerId);
        Conversation conversation = Conversation.direct(owner, "direct:pair");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        return conversation;
    }

    private ConversationMember member(Conversation conversation) {
        User user = User.create("+84921110001", "hash", "Caller");
        ReflectionTestUtils.setField(user, "id", callerId);
        return ConversationMember.join(conversation, user, ConversationMember.Role.MEMBER);
    }

    private Message directTextMessage(Conversation conversation, UUID senderId, boolean peerSuppressed) {
        try {
            var ctor = Message.class.getDeclaredConstructor();
            ctor.setAccessible(true);
            Message msg = ctor.newInstance();
            User sender = User.create("+84921110002", "hash", "Sender");
            ReflectionTestUtils.setField(sender, "id", senderId);
            ReflectionTestUtils.setField(msg, "id", messageId);
            ReflectionTestUtils.setField(msg, "conversation", conversation);
            ReflectionTestUtils.setField(msg, "sender", sender);
            ReflectionTestUtils.setField(msg, "type", Message.Type.TEXT);
            ReflectionTestUtils.setField(msg, "content", "original");
            ReflectionTestUtils.setField(msg, "createdAt", Instant.parse("2026-11-15T10:00:00Z"));
            ReflectionTestUtils.setField(msg, "peerSuppressed", peerSuppressed);
            return msg;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    public void disappearingSetTimerRejectsBlockedAndForbidden() {
        ConversationRepository conversationRepo = mock(ConversationRepository.class);
        ConversationMemberRepository memberRepo = mock(ConversationMemberRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        UserBlockRepository blockRepo = mock(UserBlockRepository.class);
        DisappearingMessagesService service = new DisappearingMessagesService(
                conversationRepo, memberRepo, userRepo, blockRepo,
                mock(MessageService.class), mock(ApplicationEventPublisher.class));

        Conversation conv = directConversation();
        when(conversationRepo.findByIdForUpdate(conversationId)).thenReturn(Optional.of(conv));
        when(memberRepo.findByConversation_IdAndUser_Id(conversationId, callerId))
                .thenReturn(Optional.of(member(conv)));
        when(memberRepo.findOtherMemberIds(conversationId, callerId)).thenReturn(List.of(peerId));

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(true);
        ApiException callerBlocked = catchThrowableOfType(ApiException.class,
                () -> service.setTimer(callerId, conversationId, new DisappearingRequest(3600)));
        assertThat(callerBlocked.getCode()).isEqualTo(ApiErrorCode.BLOCKED);

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(false);
        when(blockRepo.existsByBlocker_IdAndBlocked_Id(peerId, callerId)).thenReturn(true);
        ApiException peerBlocked = catchThrowableOfType(ApiException.class,
                () -> service.setTimer(callerId, conversationId, new DisappearingRequest(3600)));
        assertThat(peerBlocked.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
    }

    @Test
    public void e2eeSetEnabledAndGetStateEnforceDirectBlockPolicy() {
        ConversationRepository conversationRepo = mock(ConversationRepository.class);
        ConversationMemberRepository memberRepo = mock(ConversationMemberRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        UserBlockRepository blockRepo = mock(UserBlockRepository.class);
        E2eeDeviceService deviceService = mock(E2eeDeviceService.class);
        E2eeProperties props = new E2eeProperties();
        props.setV1ActivationEnabled(true);
        E2eeConversationService service = new E2eeConversationService(
                conversationRepo, memberRepo, userRepo, blockRepo,
                deviceService, mock(MessageService.class), mock(ApplicationEventPublisher.class), props);

        Conversation conv = directConversation();
        when(conversationRepo.findByIdForUpdate(conversationId)).thenReturn(Optional.of(conv));
        when(conversationRepo.findById(conversationId)).thenReturn(Optional.of(conv));
        when(memberRepo.existsByConversation_IdAndUser_Id(conversationId, callerId)).thenReturn(true);
        when(memberRepo.findOtherMemberIds(conversationId, callerId)).thenReturn(List.of(peerId));
        when(memberRepo.findMemberUserIds(conversationId)).thenReturn(List.of(callerId, peerId));

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(true);
        ApiException callerBlocked = catchThrowableOfType(ApiException.class,
                () -> service.setEnabled(callerId, conversationId, true));
        assertThat(callerBlocked.getCode()).isEqualTo(ApiErrorCode.BLOCKED);

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(false);
        when(blockRepo.existsByBlocker_IdAndBlocked_Id(peerId, callerId)).thenReturn(true);
        ApiException peerBlockedEnable = catchThrowableOfType(ApiException.class,
                () -> service.setEnabled(callerId, conversationId, true));
        assertThat(peerBlockedEnable.getCode()).isEqualTo(ApiErrorCode.E2EE_PEER_NOT_READY);

        ApiException peerBlockedDisable = catchThrowableOfType(ApiException.class,
                () -> service.setEnabled(callerId, conversationId, false));
        assertThat(peerBlockedDisable.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);

        when(blockRepo.existsBetweenEitherDirection(callerId, peerId)).thenReturn(true);
        E2eeDeviceView ownDevice = new E2eeDeviceView(UUID.randomUUID(), callerId, "pk");
        when(deviceService.activeDevicesForMembers(anyCollection())).thenReturn(List.of(ownDevice));

        var state = service.getState(callerId, conversationId);
        assertThat(state.devices()).containsExactly(ownDevice);
        verify(deviceService).activeDevicesForMembers(List.of(callerId));
    }

    @Test
    public void pinAndUnpinRejectBlockedDirectPeer() {
        ConversationRepository conversationRepo = mock(ConversationRepository.class);
        ConversationMemberRepository memberRepo = mock(ConversationMemberRepository.class);
        MessageRepository messageRepo = mock(MessageRepository.class);
        PinnedMessageRepository pinRepo = mock(PinnedMessageRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        UserBlockRepository blockRepo = mock(UserBlockRepository.class);
        PinService pinService = new PinService(
                conversationRepo, memberRepo, messageRepo, pinRepo,
                mock(MessageService.class), userRepo, blockRepo, mock(ApplicationEventPublisher.class));

        Conversation conv = directConversation();
        when(memberRepo.findByConversation_IdAndUser_Id(conversationId, callerId))
                .thenReturn(Optional.of(member(conv)));
        when(conversationRepo.findByIdForUpdate(conversationId)).thenReturn(Optional.of(conv));
        when(memberRepo.findCurrentRole(conversationId, callerId))
                .thenReturn(Optional.of(ConversationMember.Role.MEMBER));
        when(memberRepo.findOtherMemberIds(conversationId, callerId)).thenReturn(List.of(peerId));

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(true);
        ApiException pinBlocked = catchThrowableOfType(ApiException.class,
                () -> pinService.pin(callerId, conversationId, new PinRequest(messageId)));
        assertThat(pinBlocked.getCode()).isEqualTo(ApiErrorCode.BLOCKED);

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(false);
        when(blockRepo.existsByBlocker_IdAndBlocked_Id(peerId, callerId)).thenReturn(true);
        ApiException unpinForbidden = catchThrowableOfType(ApiException.class,
                () -> pinService.unpin(callerId, conversationId, messageId));
        assertThat(unpinForbidden.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
    }

    @Test
    public void reactionToggleRejectsBlockedDirectPeer() {
        MessageRepository messageRepo = mock(MessageRepository.class);
        ConversationMemberRepository memberRepo = mock(ConversationMemberRepository.class);
        ConversationRepository conversationRepo = mock(ConversationRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        UserBlockRepository blockRepo = mock(UserBlockRepository.class);
        ReactionService reactionService = new ReactionService(
                messageRepo, mock(MessageReactionRepository.class), mock(ReactionEventRepository.class),
                memberRepo, conversationRepo, userRepo, blockRepo, mock(ApplicationEventPublisher.class));

        Conversation conv = directConversation();
        Message msg = directTextMessage(conv, peerId, false);
        when(messageRepo.findConversationIdById(messageId)).thenReturn(Optional.of(conversationId));
        when(conversationRepo.findByIdForUpdate(conversationId)).thenReturn(Optional.of(conv));
        when(messageRepo.findByIdForUpdate(messageId)).thenReturn(Optional.of(msg));
        when(memberRepo.existsAdmittedAt(conversationId, callerId, msg.getCreatedAt())).thenReturn(true);
        when(memberRepo.findOtherMemberIds(conversationId, callerId)).thenReturn(List.of(peerId));

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(true);
        ApiException blocked = catchThrowableOfType(ApiException.class,
                () -> reactionService.toggle(callerId, messageId, new ReactRequest("\uD83D\uDC4D")));
        assertThat(blocked.getCode()).isEqualTo(ApiErrorCode.BLOCKED);

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(false);
        when(blockRepo.existsByBlocker_IdAndBlocked_Id(peerId, callerId)).thenReturn(true);
        ApiException forbidden = catchThrowableOfType(ApiException.class,
                () -> reactionService.toggle(callerId, messageId, new ReactRequest("\uD83D\uDC4D")));
        assertThat(forbidden.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
    }

    @Test
    public void reminderCreateRejectsBlockedDirectPeer() {
        ConversationRepository conversationRepo = mock(ConversationRepository.class);
        ConversationMemberRepository memberRepo = mock(ConversationMemberRepository.class);
        UserRepository userRepo = mock(UserRepository.class);
        UserBlockRepository blockRepo = mock(UserBlockRepository.class);
        ReminderService reminderService = new ReminderService(
                conversationRepo, memberRepo, mock(ConversationReminderRepository.class),
                mock(RequestIdempotencyRepository.class), mock(ApplicationEventPublisher.class),
                userRepo, blockRepo);

        Conversation conv = directConversation();
        when(conversationRepo.findByIdForUpdate(conversationId)).thenReturn(Optional.of(conv));
        when(memberRepo.findByConversation_IdAndUser_Id(conversationId, callerId))
                .thenReturn(Optional.of(member(conv)));
        when(memberRepo.findOtherMemberIds(conversationId, callerId)).thenReturn(List.of(peerId));

        CreateReminderRequest request = new CreateReminderRequest(
                "Call back", Instant.now().plusSeconds(3600), null);

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(true);
        ApiException blocked = catchThrowableOfType(ApiException.class,
                () -> reminderService.create(callerId, conversationId, request, null));
        assertThat(blocked.getCode()).isEqualTo(ApiErrorCode.BLOCKED);

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(false);
        when(blockRepo.existsByBlocker_IdAndBlocked_Id(peerId, callerId)).thenReturn(true);
        ApiException forbidden = catchThrowableOfType(ApiException.class,
                () -> reminderService.create(callerId, conversationId, request, null));
        assertThat(forbidden.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void messageEditEnforcesDirectBlockPolicy() {
        MessageRepository messageRepo = mock(MessageRepository.class);
        ConversationRepository conversationRepo = mock(ConversationRepository.class);
        ConversationMemberRepository memberRepo = mock(ConversationMemberRepository.class);
        UserBlockRepository blockRepo = mock(UserBlockRepository.class);
        MessageService messageService = new MessageService(
                messageRepo, null, mock(MessageAttachmentRepository.class),
                mock(MessageReactionRepository.class), mock(ReactionEventRepository.class),
                conversationRepo, memberRepo, mock(PinnedMessageRepository.class),
                mock(StorageService.class), mock(ApplicationEventPublisher.class),
                new SyncProperties(),
                Clock.fixed(Instant.parse("2026-11-15T12:00:00Z"), ZoneOffset.UTC),
                new MessageRecallProperties(), null, mock(ObjectProvider.class), blockRepo);

        Conversation conv = directConversation();
        Message ownNormalMessage = directTextMessage(conv, callerId, false);
        when(memberRepo.existsByConversation_IdAndUser_Id(conversationId, callerId)).thenReturn(true);
        when(conversationRepo.findByIdForUpdate(conversationId)).thenReturn(Optional.of(conv));
        when(messageRepo.findByIdForUpdate(messageId)).thenReturn(Optional.of(ownNormalMessage));
        when(memberRepo.findOtherMemberIds(conversationId, callerId)).thenReturn(List.of(peerId));
        when(memberRepo.existsAdmittedAt(eq(conversationId), eq(callerId), any())).thenReturn(true);

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(true);
        ApiException blocked = catchThrowableOfType(ApiException.class,
                () -> messageService.edit(callerId, conversationId, messageId, new EditMessageRequest("edited")));
        assertThat(blocked.getCode()).isEqualTo(ApiErrorCode.BLOCKED);

        when(blockRepo.existsByBlocker_IdAndBlocked_Id(callerId, peerId)).thenReturn(false);
        when(blockRepo.existsByBlocker_IdAndBlocked_Id(peerId, callerId)).thenReturn(true);
        ApiException forbidden = catchThrowableOfType(ApiException.class,
                () -> messageService.edit(callerId, conversationId, messageId, new EditMessageRequest("edited")));
        assertThat(forbidden.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
    }
}
