package com.nexachat.message;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.e2ee.service.E2eeDeviceService;
import com.nexachat.e2ee.dto.E2eeDeviceView;
import com.nexachat.e2ee.dto.E2eeEnvelopeRequest;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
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
import com.nexachat.message.service.MessageService;
/**
 * M-09: an encrypted send must fail loudly when any current member has no
 * active E2EE device, instead of accepting a message that member can never
 * decrypt. Also pins the happy path where every member has a device.
 */
@ExtendWith(MockitoExtension.class)
public class MessageE2eeSendTest {

    private static final Clock CLOCK =
            Clock.fixed(Instant.parse("2026-12-17T12:00:00Z"), ZoneOffset.UTC);

    @Mock
    private MessageRepository messageRepository;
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
    @Mock
    private UserRepository userRepository;
    @Mock
    private E2eeDeviceService e2eeDeviceService;
    @Mock
    private ObjectProvider<E2eeDeviceService> e2eeDeviceServiceProvider;

    private final UUID senderId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID clientMessageId = UUID.randomUUID();
    private final UUID senderDevice = UUID.randomUUID();
    private final UUID peerDevice = UUID.randomUUID();

    private Conversation conversation;
    private MessageService messageService;

    @BeforeEach
    public void setUp() {
        User sender = User.create("+84901112233", "hash", "Alice");
        ReflectionTestUtils.setField(sender, "id", senderId);
        conversation = Conversation.direct(sender, "a:b");
        ReflectionTestUtils.setField(conversation, "id", conversationId);
        conversation.setE2eeEnabled(true);
        messageService = new MessageService(
                messageRepository, null, attachmentRepository, reactionRepository,
                reactionEventRepository, conversationRepository, memberRepository,
                pinnedMessageRepository, storageService, eventPublisher, new SyncProperties(), CLOCK,
                new MessageRecallProperties(), userRepository, e2eeDeviceServiceProvider);

        lenient().when(e2eeDeviceServiceProvider.getObject()).thenReturn(e2eeDeviceService);
        lenient().when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, senderId))
                .thenReturn(true);
        lenient().when(conversationRepository.findByIdForUpdate(conversationId))
                .thenReturn(Optional.of(conversation));
        lenient().when(conversationRepository.findById(conversationId))
                .thenReturn(Optional.of(conversation));
        lenient().when(memberRepository.findMemberUserIds(conversationId))
                .thenReturn(List.of(senderId, peerDeviceOwner()));
        lenient().when(userRepository.findAuthValidityById(senderId)).thenReturn(Optional.empty());
        lenient().when(messageRepository.findRowBySenderAndClientMessageId(senderId, clientMessageId))
                .thenReturn(Optional.empty());
        lenient().when(attachmentRepository.findByMessage_IdIn(any())).thenReturn(List.of());
        lenient().when(reactionRepository.findRowsByMessageIdIn(any())).thenReturn(List.of());
        lenient().when(messageRepository.findE2eeByIdIn(any())).thenReturn(List.of());
        lenient().when(messageRepository.findReplyRefsByIdIn(any())).thenReturn(List.of());
        lenient().when(memberRepository.findAdmittedUserIds(eq(conversationId), any()))
                .thenReturn(List.of(senderId, peerDeviceOwner()));
    }

    private UUID peerId;

    private UUID peerDeviceOwner() {
        if (peerId == null) {
            peerId = UUID.randomUUID();
        }
        return peerId;
    }

    private SendMessageRequest encryptedSend(UUID... deviceIds) {
        List<E2eeEnvelopeRequest> envelopes = java.util.Arrays.stream(deviceIds)
                .map(deviceId -> new E2eeEnvelopeRequest(deviceId, "d3JhcHBlZA"))
                .toList();
        return new SendMessageRequest(clientMessageId, "TEXT", "e2ee1:AAAA", null, List.of(),
                null, null, "E2EE_V1", envelopes);
    }

    @Test
    public void sendRejectedWhenPeerHasNoActiveDevice() {
        // The peer revoke removed the last device; only the sender has one left.
        when(e2eeDeviceService.activeDevicesForMembers(List.of(senderId, peerDeviceOwner())))
                .thenReturn(List.of(new E2eeDeviceView(senderId, senderDevice, "pk")));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> messageService.send(senderId, conversationId,
                        encryptedSend(senderDevice, peerDevice)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.E2EE_PEER_NOT_READY);
        assertThat(ex.getHttpStatus()).isEqualTo(409);
        verify(messageRepository, never()).insertEncryptedIgnoringDuplicateKey(
                any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean());
        verify(messageRepository, never()).insertIgnoringDuplicateKey(
                any(), any(), any(), any(), any(), any(), anyBoolean());
        verify(eventPublisher, never()).publishEvent(any());
        verify(conversationRepository, never()).incrementAndGetChangeVersion(any());
    }

    @Test
    public void sendPassesWhenEveryMemberHasAnActiveDevice() {
        when(e2eeDeviceService.activeDevicesForMembers(List.of(senderId, peerDeviceOwner())))
                .thenReturn(List.of(
                        new E2eeDeviceView(senderId, senderDevice, "pk-a"),
                        new E2eeDeviceView(peerDeviceOwner(), peerDevice, "pk-b")));
        MessageRow stored = new MessageRow(
                UUID.randomUUID(), conversationId, 42L, senderId, "Alice",
                Message.Type.TEXT, "e2ee1:AAAA", clientMessageId, null,
                Instant.parse("2026-12-17T12:00:00Z"), null, null, false, 1L, 1L, null);
        when(messageRepository.insertEncryptedIgnoringDuplicateKey(
                eq(conversationId), eq(senderId), eq(clientMessageId), eq("TEXT"),
                eq("e2ee1:AAAA"), isNull(), eq("E2EE_V1"), anyString(), eq(false)))
                .thenReturn(1);
        when(messageRepository.findRowBySenderAndClientMessageId(senderId, clientMessageId))
                .thenReturn(Optional.empty(), Optional.of(stored));
        when(conversationRepository.incrementAndGetChangeVersion(conversationId)).thenReturn(1L);

        MessageService.SendResult result =
                messageService.send(senderId, conversationId, encryptedSend(senderDevice, peerDevice));

        assertThat(result.created()).isTrue();
        assertThat(result.message().id()).isEqualTo(stored.id());
        verify(messageRepository).insertEncryptedIgnoringDuplicateKey(
                eq(conversationId), eq(senderId), eq(clientMessageId), eq("TEXT"),
                eq("e2ee1:AAAA"), isNull(), eq("E2EE_V1"), anyString(), eq(false));
    }

    @Test
    void sendPassesWithFortyEnvelopesWhenBothMembersReachTheAdminDeviceCap() {
        java.util.ArrayList<E2eeDeviceView> devices = new java.util.ArrayList<>();
        java.util.ArrayList<UUID> envelopeIds = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            UUID senderDeviceId = i == 0 ? senderDevice : UUID.randomUUID();
            UUID peerDeviceId = i == 0 ? peerDevice : UUID.randomUUID();
            devices.add(new E2eeDeviceView(senderId, senderDeviceId, "pk-a" + i));
            devices.add(new E2eeDeviceView(peerDeviceOwner(), peerDeviceId, "pk-b" + i));
            envelopeIds.add(senderDeviceId);
            envelopeIds.add(peerDeviceId);
        }
        when(e2eeDeviceService.activeDevicesForMembers(List.of(senderId, peerDeviceOwner())))
                .thenReturn(devices);
        MessageRow stored = new MessageRow(
                UUID.randomUUID(), conversationId, 42L, senderId, "Alice",
                Message.Type.TEXT, "e2ee1:AAAA", clientMessageId, null,
                Instant.parse("2026-12-17T12:00:00Z"), null, null, false, 1L, 1L, null);
        when(messageRepository.insertEncryptedIgnoringDuplicateKey(
                eq(conversationId), eq(senderId), eq(clientMessageId), eq("TEXT"),
                eq("e2ee1:AAAA"), isNull(), eq("E2EE_V1"), anyString(), eq(false)))
                .thenReturn(1);
        when(messageRepository.findRowBySenderAndClientMessageId(senderId, clientMessageId))
                .thenReturn(Optional.empty(), Optional.of(stored));
        when(conversationRepository.incrementAndGetChangeVersion(conversationId)).thenReturn(1L);

        MessageService.SendResult result = messageService.send(
                senderId, conversationId, encryptedSend(envelopeIds.toArray(UUID[]::new)));

        assertThat(result.created()).isTrue();
        assertThat(result.message().id()).isEqualTo(stored.id());
    }

    @Test
    void sendRejectsMoreThanFortyEnvelopes() {
        UUID[] tooMany = new UUID[41];
        for (int i = 0; i < tooMany.length; i++) {
            tooMany[i] = UUID.randomUUID();
        }

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> messageService.send(senderId, conversationId, encryptedSend(tooMany)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(ex.getHttpStatus()).isEqualTo(400);
        verify(e2eeDeviceService, never()).activeDevicesForMembers(any());
    }
}
