package com.nexachat.notification.listener;


import com.nexachat.notification.service.FcmPushService;
import com.nexachat.notification.entity.UserDeviceToken;
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import com.nexachat.activity.dto.ActivityModels.ActivityCreatedEvent;
import com.nexachat.activity.dto.ActivityModels.ActivityKind;
import com.nexachat.call.event.CallAcceptedEvent;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.service.CallRegistry;
import com.nexachat.call.event.CallRingingEvent;
import com.nexachat.call.model.CallSession;
import com.nexachat.call.model.CallState;
import com.nexachat.call.event.CallTerminalEvent;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.dto.PushRecipientRow;
import com.nexachat.message.entity.Message;
import com.nexachat.message.event.MessageCreatedEvent;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.presence.support.PresenceSessionState;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class NotificationEventListenerTest {

    @Mock
    private FcmPushService fcmPushService;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private com.nexachat.message.repository.MessageRepository messageRepository;
    @Mock
    private com.nexachat.user.repository.UserBlockRepository blockRepository;
    @Mock
    private PresenceSessionState presenceState;
    @Mock
    private CallRegistry callRegistry;
    @Mock
    private UserRepository userRepository;
    @Mock
    private UserDeviceTokenRepository tokenRepository;

    private NotificationEventListener listener;

    private final UUID senderId = UUID.randomUUID();
    private final UUID recipientId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID callerId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        listener = new NotificationEventListener(
                fcmPushService, memberRepository, messageRepository, blockRepository,
                presenceState, callRegistry, userRepository,
                tokenRepository, Clock.fixed(Instant.parse("2026-11-11T12:00:00Z"), ZoneOffset.UTC),
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS);
        // The listener batches token reads through findByUserIdIn; route the
        // batch call through the per-user stubs each test sets up.
        List<UserDeviceToken> registered = new java.util.ArrayList<>();
        lenient().when(tokenRepository.findByTokenIn(any())).thenAnswer(inv -> {
            java.util.Collection<String> tokens = inv.getArgument(0);
            return tokens == null ? List.of() : registered.stream()
                    .filter(row -> tokens.contains(row.getToken())).toList();
        });
        lenient().when(tokenRepository.findByUserIdIn(any())).thenAnswer(inv -> {
            java.util.Collection<UUID> ids = inv.getArgument(0);
            List<UserDeviceToken> rows = new java.util.ArrayList<>();
            for (UUID id : ids) {
                List<UserDeviceToken> found = tokenRepository.findByUserId(id);
                if (found != null) {
                    rows.addAll(found);
                }
            }
            registered.clear();
            registered.addAll(rows);
            return rows;
        });
    }

    @Test
    void afterCommitDispatchFailureNeverEscapesToTheCommittedCaller() {
        MessageResponse message = message(Message.Type.TEXT, 13L);
        when(memberRepository.findPushRecipients(eq(conversationId), any(Instant.class), any(Instant.class)))
                .thenThrow(new RuntimeException("statement timeout"));

        org.assertj.core.api.Assertions.assertThatCode(() -> listener.onMessageCreated(
                        new MessageCreatedEvent(conversationId, message)))
                .doesNotThrowAnyException();
    }

    @Test
    void replayedSendDoesNotDispatchPushOrReadRecipients() {
        listener.onMessageCreated(new MessageCreatedEvent(
                conversationId, message(Message.Type.TEXT, 7L), null, true));

        verifyNoInteractions(fcmPushService, memberRepository, presenceState, tokenRepository);
    }

    @Test
    void createdSendDispatchesOnePushForOfflineRecipient() {
        MessageResponse message = message(Message.Type.TEXT, 8L);
        stubOfflineRecipient();

        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        assertSinglePush(message, false);
    }

    @Test
    void onlineMemberViewingAnotherConversationStillReceivesThePush() {
        MessageResponse message = message(Message.Type.TEXT, 11L);
        stubOfflineRecipient();
        // Online but focused elsewhere (or simply not reporting): the gate is
        // presence-conservative, so the notification must still flow.
        when(presenceState.isActiveIn(eq(recipientId), eq(conversationId), anyLong(), anyLong()))
                .thenReturn(false);

        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        assertSinglePush(message, false);
    }

    @Test
    void sameConversationFocusStillSuppressesIosAlerts() {
        MessageResponse message = message(Message.Type.TEXT, 12L);
        when(memberRepository.findPushRecipients(eq(conversationId), any(Instant.class), any(Instant.class)))
                .thenReturn(List.of(new PushRecipientRow(senderId, false),
                        new PushRecipientRow(recipientId, false)));
        when(presenceState.isActiveIn(eq(recipientId), eq(conversationId), anyLong(), anyLong()))
                .thenReturn(true);
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(recipientId);
        UserDeviceToken token = UserDeviceToken.create(
                owner, "ios-token", UserDeviceToken.Platform.IOS, "Tablet");
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(token));

        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        verify(fcmPushService, never()).sendNewMessageNotification(
                any(), any(), any(), any(), anyLong(), any(), anyBoolean());
    }

    @Test
    void createdSystemEventStillDispatchesPushToRemovedSubject() {
        MessageResponse message = message(Message.Type.SYSTEM, 9L);
        // The removed subject is no longer in the member list at fan-out time.
        when(memberRepository.findPushRecipients(eq(conversationId), any(Instant.class), any(Instant.class)))
                .thenReturn(List.of(new PushRecipientRow(senderId, false)));
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(recipientId);
        UserDeviceToken token = UserDeviceToken.create(
                owner, "subject-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(token));

        listener.onMessageCreated(new MessageCreatedEvent(
                conversationId, message, recipientId));

        assertSinglePush(message, false);
    }

    private void stubOfflineRecipient() {
        when(memberRepository.findPushRecipients(eq(conversationId), any(Instant.class), any(Instant.class)))
                .thenReturn(List.of(new PushRecipientRow(senderId, false),
                        new PushRecipientRow(recipientId, false)));
        // The mocked gate defaults to "not actively viewing", which is the
        // not-suppressed admission state for every recipient.
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(recipientId);
        UserDeviceToken token = UserDeviceToken.create(
                owner, "recipient-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(token));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sharedDeviceTokenGetsOnePushForTheAccountSignedInLast() {
        UUID secondRecipientId = UUID.randomUUID();
        MessageResponse message = message(Message.Type.TEXT, 10L);
        when(memberRepository.findPushRecipients(eq(conversationId), any(Instant.class), any(Instant.class)))
                .thenReturn(List.of(new PushRecipientRow(senderId, false),
                        new PushRecipientRow(recipientId, false),
                        new PushRecipientRow(secondRecipientId, false)));
        // Mocked isActiveIn defaults to false: both recipients are treated as
        // not actively viewing this conversation, so each still receives a push.
        UserDeviceToken older = sharedRow(Instant.parse("2026-11-10T08:00:00Z"), recipientId);
        UserDeviceToken newer = sharedRow(Instant.parse("2026-11-11T08:00:00Z"), secondRecipientId);
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(older));
        when(tokenRepository.findByUserId(secondRecipientId)).thenReturn(List.of(newer));

        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        ArgumentCaptor<List<UserDeviceToken>> tokens = ArgumentCaptor.forClass(List.class);
        verify(fcmPushService).sendNewMessageNotification(eq(secondRecipientId), tokens.capture(),
                eq(conversationId), eq(message.id()), eq(message.seq()),
                eq(message.senderDisplayName()), eq(false));
        assertThat(tokens.getValue()).containsExactly(newer);
        verify(fcmPushService, never()).sendNewMessageNotification(eq(recipientId), any(List.class),
                any(UUID.class), any(UUID.class), anyLong(), any(), anyBoolean());
    }

    @Test
    void recipientsAreFilteredByAdmissionAtTheMessageCreationTime() {
        MessageResponse message = message(Message.Type.TEXT, 11L);
        stubOfflineRecipient();

        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        verify(memberRepository).findPushRecipients(
                eq(conversationId), eq(message.createdAt()), any(Instant.class));
    }

    @Test
    void createdSendWithFanOutSnapshotRechecksEligibilityInOneQuery() {
        MessageResponse message = message(Message.Type.TEXT, 12L);
        stubOfflineRecipient();

        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message, null, false,
                List.of(senderId, recipientId), null));

        assertSinglePush(message, false);
        verify(memberRepository).findPushRecipients(
                eq(conversationId), eq(message.createdAt()), any(Instant.class));
        verify(memberRepository, never()).findAdmittedUserIds(any(), any());
        verify(messageRepository, never()).findPeerSuppressedSenderId(any());
    }

    /** The snapshot carries the suppressed sender id: no push is dispatched at all. */
    @Test
    void snapshotPeerSuppressedSendSkipsPushWithoutRequerying() {
        MessageResponse message = message(Message.Type.TEXT, 13L);

        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message, null, false,
                List.of(senderId, recipientId), senderId));

        verifyNoInteractions(fcmPushService, memberRepository, presenceState, tokenRepository);
        verify(messageRepository, never()).findPeerSuppressedSenderId(any());
    }

    // ------------------------------------------------------------- calls

    @Test
    void callRingingAlwaysSendsTheInviteWithoutConsultingPresence() {
        UUID calleeId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        stubRingingCall(callId, calleeId);

        listener.onCallRinging(new CallRingingEvent(callId));

        verify(fcmPushService).sendCallInviteNotification(eq(calleeId), eq(callId), eq(conversationId),
                eq(callerId), eq("Caller"), eq("AUDIO"),
                eq(Instant.parse("2026-11-11T11:30:00Z").toEpochMilli()));
        verifyNoInteractions(presenceState);
    }

    @Test
    void callRingingSendsTheInviteWhileTheCalleeIsOnlineToo() {
        UUID calleeId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        stubRingingCall(callId, calleeId);
        // The listener must push even when the registry reports the callee
        // online: a socket may be half-open, so presence never gates a ring.
        lenient().when(presenceState.isOnline(calleeId)).thenReturn(true);

        listener.onCallRinging(new CallRingingEvent(callId));

        verify(fcmPushService).sendCallInviteNotification(eq(calleeId), eq(callId), eq(conversationId),
                eq(callerId), eq("Caller"), eq("AUDIO"),
                eq(Instant.parse("2026-11-11T11:30:00Z").toEpochMilli()));
    }

    @Test
    void callTerminalMissedSendsDismissAndMissedPushToCalleeWithEndedTimestamp() {
        UUID callId = UUID.randomUUID();
        UUID calleeId = UUID.randomUUID();
        Instant started = Instant.parse("2026-11-11T11:30:00Z");
        Instant ended = Instant.parse("2026-11-11T11:30:45Z");
        CallSession terminal = new CallSession(
                callId, conversationId, callerId, calleeId,
                CallState.ENDED, CallEndReason.MISSED, started, null, ended, 0L,
                CallMediaType.VIDEO);
        when(callRegistry.find(callId)).thenReturn(Optional.of(terminal));
        User caller = mock(User.class);
        when(caller.getDisplayName()).thenReturn("Caller");
        when(userRepository.findById(callerId)).thenReturn(Optional.of(caller));

        listener.onCallTerminal(new CallTerminalEvent(callId));

        verify(fcmPushService).sendCallEndedNotification(calleeId, callId, conversationId,
                callerId, "Caller", "MISSED", "VIDEO", ended.toEpochMilli());
    }

    @Test
    void callTerminalSkipsBusyInvitationThatNeverRang() {
        UUID callId = UUID.randomUUID();
        UUID calleeId = UUID.randomUUID();
        Instant now = Instant.parse("2026-11-11T11:30:00Z");
        CallSession busy = new CallSession(
                callId, conversationId, callerId, calleeId,
                CallState.ENDED, CallEndReason.BUSY, now, null, now, 0L, CallMediaType.AUDIO);
        when(callRegistry.find(callId)).thenReturn(Optional.of(busy));

        listener.onCallTerminal(new CallTerminalEvent(callId));

        verifyNoInteractions(fcmPushService);
    }

    @Test
    void callAcceptedPushesDismissToOtherCalleeDevices() {
        UUID callId = UUID.randomUUID();
        UUID calleeId = UUID.randomUUID();
        Instant started = Instant.parse("2026-11-11T11:30:00Z");
        Instant answered = Instant.parse("2026-11-11T11:30:05Z");
        CallSession active = new CallSession(
                callId, conversationId, callerId, calleeId,
                CallState.ACTIVE, null, started, answered, null, null, CallMediaType.AUDIO);
        when(callRegistry.find(callId)).thenReturn(Optional.of(active));
        User caller = mock(User.class);
        when(caller.getDisplayName()).thenReturn("Caller");
        when(userRepository.findById(callerId)).thenReturn(Optional.of(caller));

        listener.onCallAccepted(new CallAcceptedEvent(callId, calleeId));

        verify(fcmPushService).sendCallEndedNotification(calleeId, callId, conversationId,
                callerId, "Caller", "ACCEPTED", "AUDIO", answered.toEpochMilli());
    }

    private void stubRingingCall(UUID callId, UUID calleeId) {
        CallSession ringing = CallSession.ringing(callId, conversationId, callerId, calleeId,
                CallMediaType.AUDIO, Instant.parse("2026-11-11T11:30:00Z"));
        when(callRegistry.find(callId)).thenReturn(Optional.of(ringing));
        User caller = mock(User.class);
        when(caller.getDisplayName()).thenReturn("Caller");
        when(userRepository.findById(callerId)).thenReturn(Optional.of(caller));
    }

    @Test
    void currentOwnerOutsideChatCannotReceiveMessageOnSharedDevice() {
        MessageResponse message = message(Message.Type.TEXT, 13L);
        when(memberRepository.findPushRecipients(eq(conversationId), any(), any()))
                .thenReturn(List.of(new PushRecipientRow(recipientId, false)));
        when(presenceState.isActiveIn(eq(recipientId), eq(conversationId), anyLong(), anyLong()))
                .thenReturn(true);
        UserDeviceToken stale = sharedRow(Instant.parse("2026-11-10T08:00:00Z"), recipientId);
        UserDeviceToken current = sharedRow(Instant.parse("2026-11-11T08:00:00Z"), UUID.randomUUID());
        lenient().when(stale.getPlatform()).thenReturn(UserDeviceToken.Platform.ANDROID);
        UserDeviceToken mine = UserDeviceToken.create(stale.getUser(), "other-device",
                UserDeviceToken.Platform.ANDROID, "My tablet");
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(stale, mine));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(stale, mine, current));

        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        verify(fcmPushService).sendNewMessageNotification(eq(recipientId), eq(List.of(mine)),
                eq(conversationId), eq(message.id()), eq(message.seq()), any(), eq(false));
        org.mockito.Mockito.verifyNoMoreInteractions(fcmPushService);
    }

    // ------------------------------------------------- social activity policy

    @Test
    void friendRequestPushesEvenWhenSocialNotificationsAreDisabled() {
        UUID notificationId = UUID.randomUUID();
        User recipient = mock(User.class);
        User actor = mock(User.class);
        when(recipient.getId()).thenReturn(recipientId);
        lenient().when(recipient.isSocialNotificationsEnabled()).thenReturn(false);
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRepository.findById(senderId)).thenReturn(Optional.of(actor));
        when(actor.getDisplayName()).thenReturn("Sender Name");
        UserDeviceToken token = UserDeviceToken.create(
                recipient, "recipient-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(token));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(token));

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, senderId, ActivityKind.FRIEND_REQUEST, senderId));

        verify(fcmPushService).sendSocialActivityNotification(
                recipientId, List.of(token), notificationId, "FRIEND_REQUEST", senderId, senderId, "Sender Name");
    }

    @Test
    void friendAcceptedPushesEvenWhenSocialNotificationsAreDisabled() {
        UUID notificationId = UUID.randomUUID();
        UUID accepterId = UUID.randomUUID();
        User recipient = mock(User.class);
        User actor = mock(User.class);
        when(recipient.getId()).thenReturn(recipientId);
        lenient().when(recipient.isSocialNotificationsEnabled()).thenReturn(false);
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRepository.findById(accepterId)).thenReturn(Optional.of(actor));
        when(actor.getDisplayName()).thenReturn("Accepter");
        UserDeviceToken token = UserDeviceToken.create(
                recipient, "recipient-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(token));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(token));

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, accepterId, ActivityKind.FRIEND_ACCEPTED, accepterId));

        verify(fcmPushService).sendSocialActivityNotification(
                recipientId, List.of(token), notificationId, "FRIEND_ACCEPTED", accepterId, accepterId, "Accepter");
    }

    @Test
    void postReactionStillSkipsPushWhenSocialNotificationsAreDisabled() {
        User recipient = mock(User.class);
        when(recipient.isSocialNotificationsEnabled()).thenReturn(false);
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));

        listener.onActivityCreated(new ActivityCreatedEvent(
                UUID.randomUUID(), recipientId, senderId, ActivityKind.POST_REACTION, UUID.randomUUID()));

        verifyNoInteractions(fcmPushService);
        verify(tokenRepository, never()).findByUserId(recipientId);
    }

    @Test
    void socialActivityPushesWhenOptedIn() {
        UUID notificationId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        User recipient = mock(User.class);
        User actor = mock(User.class);
        when(recipient.getId()).thenReturn(recipientId);
        when(recipient.isSocialNotificationsEnabled()).thenReturn(true);
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(userRepository.findById(senderId)).thenReturn(Optional.of(actor));
        when(actor.getDisplayName()).thenReturn("Reactor");
        UserDeviceToken token = UserDeviceToken.create(
                recipient, "recipient-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(token));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(token));

        listener.onActivityCreated(new ActivityCreatedEvent(
                notificationId, recipientId, senderId, ActivityKind.POST_REACTION, postId));

        verify(fcmPushService).sendSocialActivityNotification(
                recipientId, List.of(token), notificationId, "POST_REACTION", postId, senderId, "Reactor");
    }

    @Test
    void deletedRecipientNeverReceivesFriendRequestPush() {
        User recipient = mock(User.class);
        when(recipient.getDeletedAt()).thenReturn(Instant.parse("2026-12-18T00:00:00Z"));
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));

        listener.onActivityCreated(new ActivityCreatedEvent(
                UUID.randomUUID(), recipientId, senderId, ActivityKind.FRIEND_REQUEST, senderId));

        verifyNoInteractions(fcmPushService, tokenRepository);
    }

    @Test
    void staleSocialRegistrationCannotReceiveActivity() {
        UserDeviceToken stale = sharedRow(Instant.parse("2026-11-10T08:00:00Z"), recipientId);
        UserDeviceToken current = sharedRow(Instant.parse("2026-11-11T08:00:00Z"), UUID.randomUUID());
        User recipient = stale.getUser();
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(recipient));
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(stale));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(current, stale));

        listener.onActivityCreated(new ActivityCreatedEvent(UUID.randomUUID(), recipientId,
                senderId, ActivityKind.FRIEND_REQUEST, senderId));

        verifyNoInteractions(fcmPushService);
    }

    @Test
    void missingRegistrationNeverFallsBackToEarlierRows() {
        when(memberRepository.findPushRecipients(eq(conversationId), any(), any()))
                .thenReturn(List.of(new PushRecipientRow(recipientId, false)));
        UserDeviceToken deleted = UserDeviceToken.create(mock(User.class), "deleted-device",
                UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(deleted));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of());
        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message(Message.Type.TEXT, 14L)));
        verifyNoInteractions(fcmPushService);
    }

    @Test
    void groupCallStartedSkipsStarterMutedAndBlockedRecipients() {
        UUID mutedId = UUID.randomUUID();
        UUID blockedId = UUID.randomUUID();
        Instant occurred = Instant.parse("2026-12-19T12:00:00Z");
        when(memberRepository.findPushRecipients(eq(conversationId), any(), any()))
                .thenReturn(List.of(
                        new PushRecipientRow(senderId, false),
                        new PushRecipientRow(recipientId, false),
                        new PushRecipientRow(mutedId, true),
                        new PushRecipientRow(blockedId, false)));
        when(blockRepository.findRelatedIdsEitherDirection(eq(senderId), any()))
                .thenReturn(List.of(blockedId));
        User recipient = mock(User.class);
        when(recipient.getId()).thenReturn(recipientId);
        UserDeviceToken token = UserDeviceToken.create(recipient, "tok-gc-1",
                UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(recipientId)).thenReturn(List.of(token));

        listener.onGroupCallState(new com.nexachat.conversation.event.GroupCallStateEvent(
                conversationId, "Design Team", senderId, "Alice", true, false, true, occurred));

        verify(fcmPushService).sendGroupCallStartedNotification(
                eq(recipientId), eq(List.of(token)), eq(conversationId), eq("Design Team"),
                eq(senderId), eq("Alice"), eq(true), eq(1), eq(occurred.toEpochMilli()));
        verify(fcmPushService, never()).sendGroupCallStartedNotification(
                eq(senderId), any(), any(), any(), any(), any(), anyBoolean(), any(Integer.class), anyLong());
        verify(fcmPushService, never()).sendGroupCallStartedNotification(
                eq(mutedId), any(), any(), any(), any(), any(), anyBoolean(), any(Integer.class), anyLong());
        verify(fcmPushService, never()).sendGroupCallStartedNotification(
                eq(blockedId), any(), any(), any(), any(), any(), anyBoolean(), any(Integer.class), anyLong());
    }

    @Test
    void groupCallEndedNotifiesUnblockedMembersIncludingMuted() {
        UUID mutedId = UUID.randomUUID();
        Instant occurred = Instant.parse("2026-12-19T12:01:00Z");
        when(memberRepository.findPushRecipients(eq(conversationId), any(), any()))
                .thenReturn(List.of(new PushRecipientRow(mutedId, true)));
        User mutedUser = mock(User.class);
        when(mutedUser.getId()).thenReturn(mutedId);
        UserDeviceToken token = UserDeviceToken.create(mutedUser, "tok-gc-2",
                UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(mutedId)).thenReturn(List.of(token));

        listener.onGroupCallState(new com.nexachat.conversation.event.GroupCallStateEvent(
                conversationId, "Design Team", null, null, false, true, false, occurred));

        verify(fcmPushService).sendGroupCallEndedNotification(
                eq(mutedId), eq(List.of(token)), eq(conversationId), eq(occurred.toEpochMilli()));
    }

    @Test
    void silencedRecipientDoesNotReceiveOrdinaryMessageOrSocialPushButCallsStillRing() {
        MessageResponse message = message(Message.Type.TEXT, 99L);
        when(memberRepository.findPushRecipients(eq(conversationId), any(Instant.class), any(Instant.class)))
                .thenReturn(List.of(new PushRecipientRow(senderId, false),
                        new PushRecipientRow(recipientId, false)));
        when(userRepository.findPushSilenceConfigsByIdIn(any()))
                .thenReturn(List.of(new com.nexachat.notification.model.PushSilenceConfig(
                        recipientId, false, 1380, 420, "UTC",
                        Instant.parse("2026-11-11T15:00:00Z"))));

        listener.onMessageCreated(new MessageCreatedEvent(conversationId, message));
        verify(fcmPushService, never()).sendNewMessageNotification(
                any(), any(), any(), any(), anyLong(), any(), anyBoolean());

        User mutedUser = mock(User.class);
        when(mutedUser.getDeletedAt()).thenReturn(null);
        when(mutedUser.getSuspendedAt()).thenReturn(null);
        when(mutedUser.isSocialNotificationsEnabled()).thenReturn(true);
        when(mutedUser.getPushMutedUntil()).thenReturn(Instant.parse("2026-11-11T15:00:00Z"));
        when(userRepository.findById(recipientId)).thenReturn(Optional.of(mutedUser));
        listener.onActivityCreated(new ActivityCreatedEvent(
                UUID.randomUUID(), recipientId, senderId, ActivityKind.POST_REACTION, UUID.randomUUID()));
        verify(fcmPushService, never()).sendSocialActivityNotification(
                any(), any(), any(), any(), any(), any(), any());

        UUID callId = UUID.randomUUID();
        stubRingingCall(callId, recipientId);
        listener.onCallRinging(new CallRingingEvent(callId));
        verify(fcmPushService).sendCallInviteNotification(
                eq(recipientId), eq(callId), eq(conversationId), eq(callerId),
                eq("Caller"), eq("AUDIO"), anyLong());
    }

    private static UserDeviceToken sharedRow(Instant updatedAt, UUID ownerId) {
        UserDeviceToken row = mock(UserDeviceToken.class);
        when(row.getToken()).thenReturn("shared-device-token");
        when(row.getUpdatedAt()).thenReturn(updatedAt);
        User owner = mock(User.class);
        when(owner.getId()).thenReturn(ownerId);
        when(row.getUser()).thenReturn(owner);
        return row;
    }

    @SuppressWarnings("unchecked")
    private void assertSinglePush(MessageResponse message, boolean mentioned) {
        ArgumentCaptor<List<UserDeviceToken>> tokens = ArgumentCaptor.forClass(List.class);
        verify(fcmPushService).sendNewMessageNotification(eq(recipientId), tokens.capture(),
                eq(conversationId), eq(message.id()), eq(message.seq()),
                eq(message.senderDisplayName()), eq(mentioned));
        assertThat(tokens.getValue()).hasSize(1);
    }

    private MessageResponse message(Message.Type type, long seq) {
        return new MessageResponse(
                UUID.randomUUID(), conversationId, seq, senderId, "Sender",
                type.name(), "Test message", UUID.randomUUID(), null,
                null, List.of(), List.of(), Instant.now(), null, null);
    }
}
