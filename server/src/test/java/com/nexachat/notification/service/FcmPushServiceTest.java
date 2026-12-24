package com.nexachat.notification.service;


import com.nexachat.notification.listener.NotificationEventListener;
import com.nexachat.notification.model.PushResult;
import com.nexachat.notification.entity.UserDeviceToken;
import com.nexachat.notification.repository.UserDeviceTokenRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.call.service.CallRegistry;
import com.nexachat.call.event.CallRingingEvent;
import com.nexachat.call.model.CallSession;
import com.nexachat.call.model.CallState;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FcmPushServiceTest {

    @Mock
    private UserDeviceTokenRepository tokenRepository;
    @Mock
    private PresenceSessionState presenceState;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private CallRegistry callRegistry;
    @Mock
    private UserRepository userRepository;

    private MockFcmGateway mockGateway;
    private DefaultFcmPushService pushService;
    private NotificationEventListener eventListener;
    private final ObjectMapper objectMapper = new ObjectMapper();

    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        mockGateway = new MockFcmGateway();
        pushService = new DefaultFcmPushService(tokenRepository, mockGateway);
        eventListener = new NotificationEventListener(
                pushService, memberRepository,
                mock(com.nexachat.message.repository.MessageRepository.class),
                mock(com.nexachat.user.repository.UserBlockRepository.class),
                presenceState, callRegistry, userRepository,
                tokenRepository, Clock.systemUTC(),
                com.nexachat.presence.support.PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS);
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
    void newMessageNotificationPayloadIsLightweightUnder500Bytes() throws Exception {
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(user, "fcm-token-abc-123", UserDeviceToken.Platform.ANDROID, "Pixel 8");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));

        UUID messageId = UUID.randomUUID();
        pushService.sendNewMessageNotification(
                userId, conversationId, messageId, 105L, "Nguyễn Văn A"
        );

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        MockFcmGateway.SentPush push = sent.get(0);
        assertThat(push.token()).isEqualTo("fcm-token-abc-123");
        assertThat(push.priority()).isEqualTo("HIGH");
        assertThat(push.data().get("type")).isEqualTo("NEW_MESSAGE");
        assertThat(push.data().get("recipientId")).isEqualTo(userId.toString());
        assertThat(push.data().get("conversationId")).isEqualTo(conversationId.toString());
        assertThat(push.data().get("messageId")).isEqualTo(messageId.toString());
        assertThat(push.data().get("seq")).isEqualTo("105");

        byte[] jsonBytes = objectMapper.writeValueAsString(push.data()).getBytes(StandardCharsets.UTF_8);
        assertThat(jsonBytes.length).as("FCM pointer payload must be < 500 bytes").isLessThan(500);
    }

    @Test
    void longSenderNameIsTruncatedToKeepThePointerUnderTheClientCeiling() throws Exception {
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(user, "fcm-token-long-name",
                UserDeviceToken.Platform.ANDROID, "Pixel 8");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));

        String veryLongName = "Nguy\u1ec5n ".repeat(40) + "\ud83d\ude00".repeat(20);
        pushService.sendNewMessageNotification(
                userId, conversationId, UUID.randomUUID(), 106L, veryLongName);

        MockFcmGateway.SentPush push = mockGateway.getSentPushes().get(0);
        String senderName = push.data().get("senderName");
        assertThat(senderName.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(96);
        int pointerBytes = push.data().entrySet().stream()
                .mapToInt(entry -> entry.getKey().getBytes(StandardCharsets.UTF_8).length
                        + entry.getValue().getBytes(StandardCharsets.UTF_8).length)
                .sum();
        assertThat(pointerBytes).as("key + value UTF-8 bytes must stay within the 512-byte client guard")
                .isLessThanOrEqualTo(512);
    }

    @Test
    void rejectedPushLogsErrorCodeWithoutTheRegistrationToken() {
        FcmGateway failingGateway = (targetToken, data, priority, ttlSeconds) ->
                java.util.concurrent.CompletableFuture.completedFuture(
                        PushResult.failure("HTTP_503", false));
        DefaultFcmPushService failingService =
                new DefaultFcmPushService(tokenRepository, failingGateway);
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(user, "SECRET-REJECTED-TOKEN",
                UserDeviceToken.Platform.ANDROID, "Pixel");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(
                        DefaultFcmPushService.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            failingService.sendNewMessageNotification(
                    userId, conversationId, UUID.randomUUID(), 1L, "Alice");
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list)
                .anyMatch(event -> event.getFormattedMessage().contains("FCM push rejected")
                        && event.getFormattedMessage().contains("HTTP_503"));
        assertThat(appender.list)
                .noneMatch(event -> event.getFormattedMessage().contains("SECRET-REJECTED-TOKEN"));
    }

    @Test
    void newMessageNotificationNeverCarriesMessageContent() {
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(user, "fcm-token-content", UserDeviceToken.Platform.ANDROID, "Pixel 8");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));

        String secret = "TOC-MESSAGE-CONTENT-MUST-NOT-LEAVE-THE-SERVER";
        pushService.sendNewMessageNotification(
                userId, conversationId, UUID.randomUUID(), 1L, "Alice"
        );

        MockFcmGateway.SentPush push = mockGateway.getSentPushes().get(0);
        assertThat(push.data()).doesNotContainKey("snippet");
        assertThat(push.data().values())
                .as("push payload must not contain message plaintext")
                .noneMatch(value -> value != null && value.contains(secret));
    }

    @Test
    void expiredTokenCleanupDoesNotLogTheRegistrationToken() {
        mockGateway.setSimulateUnregistered(true);

        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(
                user, "SECRET-REGISTRATION-TOKEN", UserDeviceToken.Platform.ANDROID, "Old Phone");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(DefaultFcmPushService.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            pushService.sendNewMessageNotification(
                    userId, conversationId, UUID.randomUUID(), 1L, "Alice");
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list)
                .as("registration token must never reach the log")
                .noneMatch(event -> event.getFormattedMessage().contains("SECRET-REGISTRATION-TOKEN"));
    }

    @Test
    void acceptedPushIsLoggedWithoutTheRegistrationToken() {
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(
                user, "SECRET-ACCEPTED-TOKEN", UserDeviceToken.Platform.ANDROID, "Pixel");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(DefaultFcmPushService.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            pushService.sendNewMessageNotification(
                    userId, conversationId, UUID.randomUUID(), 1L, "Alice");
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list)
                .anyMatch(event -> event.getFormattedMessage().contains("FCM push accepted")
                        && event.getFormattedMessage().contains("ANDROID"));
        assertThat(appender.list)
                .noneMatch(event -> event.getFormattedMessage().contains("SECRET-ACCEPTED-TOKEN"));
    }

    @Test
    void acceptedPushDoesNotLogTheUserControlledDeviceLabel() {
        String privateLabel = "PERSONAL-DEVICE-LABEL-SENTINEL";
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(
                user, "SAFE-SYNTHETIC-TOKEN", UserDeviceToken.Platform.ANDROID, privateLabel);
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(DefaultFcmPushService.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            pushService.sendNewMessageNotification(
                    userId, conversationId, UUID.randomUUID(), 1L, "Alice");
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list)
                .as("device labels are user-controlled and may contain personal information")
                .noneMatch(event -> event.getFormattedMessage().contains(privateLabel));
    }

    @Test
    void unregisterFailureDoesNotLogTheRegistrationToken() {
        mockGateway.setSimulateUnregistered(true);

        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(
                user, "SECRET-REGISTRATION-TOKEN", UserDeviceToken.Platform.ANDROID, "Old Phone");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));
        doThrow(new RuntimeException(
                "DELETE FROM user_device_tokens WHERE token = 'SECRET-REGISTRATION-TOKEN'"))
                .when(tokenRepository).deleteByToken("SECRET-REGISTRATION-TOKEN");

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(DefaultFcmPushService.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            pushService.sendNewMessageNotification(
                    userId, conversationId, UUID.randomUUID(), 1L, "Alice");
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list)
                .as("a SQL error message can echo the registration token; it must not be logged")
                .noneMatch(event -> event.getFormattedMessage().contains("SECRET-REGISTRATION-TOKEN"));
    }

    @Test
    void mockGatewayDoesNotLogTheRegistrationToken() {
        MockFcmGateway gateway = new MockFcmGateway();
        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(MockFcmGateway.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            gateway.sendDataPush("SECRET-MOCK-TOKEN", Map.of("type", "NEW_MESSAGE"), "HIGH", 1L);
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list)
                .as("registration token must never reach the log")
                .noneMatch(event -> event.getFormattedMessage().contains("SECRET-MOCK-TOKEN"));
    }

    @Test
    void callInviteNotificationPayloadIsLightweightUnder500Bytes() throws Exception {
        User user = mock(User.class);
        when(user.getId()).thenReturn(userId);
        UserDeviceToken token = UserDeviceToken.create(user, "fcm-token-call-456", UserDeviceToken.Platform.ANDROID, "Samsung S24");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(token));

        UUID callId = UUID.randomUUID();
        UUID callerId = UUID.randomUUID();
        long nowMs = System.currentTimeMillis();

        pushService.sendCallInviteNotification(
                userId, callId, conversationId, callerId, "Trần Thị B", "AUDIO", nowMs
        );

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        MockFcmGateway.SentPush push = sent.get(0);
        assertThat(push.data().get("type")).isEqualTo("CALL_INVITE");
        assertThat(push.data().get("callId")).isEqualTo(callId.toString());
        assertThat(push.data().get("recipientId")).isEqualTo(userId.toString());
        assertThat(push.data().get("ringExpiresAt")).isEqualTo(String.valueOf(nowMs + 45_000L));
        assertThat(push.data().get("callerName")).isEqualTo("Trần Thị B");
        assertThat(push.data().get("callType")).isEqualTo("AUDIO");

        byte[] jsonBytes = objectMapper.writeValueAsString(push.data()).getBytes(StandardCharsets.UTF_8);
        assertThat(jsonBytes.length).as("Call invite payload must be < 500 bytes").isLessThan(500);
    }

    @Test
    void callInviteCallerNameIsUtf8TruncatedBeforeTheClientDropCeiling() throws Exception {
        User user = mock(User.class);
        when(user.getId()).thenReturn(userId);
        UserDeviceToken token = UserDeviceToken.create(user, "fcm-token-long-caller", UserDeviceToken.Platform.ANDROID, "Pixel 8");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(token));

        String longName = "Trần".repeat(80) + "🙂".repeat(80);
        pushService.sendCallInviteNotification(
                userId, UUID.randomUUID(), conversationId, UUID.randomUUID(), longName, "AUDIO", System.currentTimeMillis());

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        String callerName = sent.get(0).data().get("callerName");
        assertThat(callerName.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(96);
        assertThat(callerName).isEqualTo("Trần".repeat(16));
        byte[] jsonBytes = objectMapper.writeValueAsString(sent.get(0).data()).getBytes(StandardCharsets.UTF_8);
        assertThat(jsonBytes.length).isLessThan(500);
    }

    @Test
    void callEndedNotificationPayloadCarriesReasonAndStaysUnder500Bytes() throws Exception {
        User user = mock(User.class);
        when(user.getId()).thenReturn(userId);
        UserDeviceToken token = UserDeviceToken.create(
                user, "fcm-token-call-ended", UserDeviceToken.Platform.ANDROID, "Pixel 8");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(token));

        UUID callId = UUID.randomUUID();
        UUID callerId = UUID.randomUUID();
        long nowMs = System.currentTimeMillis();
        String longName = "Nguyễn".repeat(20);

        pushService.sendCallEndedNotification(
                userId, callId, conversationId, callerId, longName, "MISSED", "VIDEO", nowMs);

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        MockFcmGateway.SentPush push = sent.get(0);
        assertThat(push.priority()).isEqualTo("HIGH");
        assertThat(push.ttlSeconds()).isEqualTo(120L);
        assertThat(push.data().get("type")).isEqualTo("CALL_ENDED");
        assertThat(push.data().get("callId")).isEqualTo(callId.toString());
        assertThat(push.data().get("conversationId")).isEqualTo(conversationId.toString());
        assertThat(push.data().get("recipientId")).isEqualTo(userId.toString());
        assertThat(push.data().get("callerId")).isEqualTo(callerId.toString());
        assertThat(push.data().get("reason")).isEqualTo("MISSED");
        assertThat(push.data().get("callType")).isEqualTo("VIDEO");
        assertThat(push.data().get("expiresAt")).isEqualTo(String.valueOf(nowMs + 120_000L));
        assertThat(push.data().get("callerName").getBytes(StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(96);
        byte[] jsonBytes = objectMapper.writeValueAsString(push.data()).getBytes(StandardCharsets.UTF_8);
        assertThat(jsonBytes.length).as("Call ended payload must be < 500 bytes").isLessThan(500);
    }

    @Test
    void callEndedSkipsTokenOwnedByAnotherAccount() {
        User recipient = mock(User.class);
        when(recipient.getId()).thenReturn(userId);
        User other = mock(User.class);
        when(other.getId()).thenReturn(UUID.randomUUID());
        UserDeviceToken stale = UserDeviceToken.create(
                recipient, "shared-call-ended-token", UserDeviceToken.Platform.ANDROID, "Phone");
        UserDeviceToken current = UserDeviceToken.create(
                other, "shared-call-ended-token", UserDeviceToken.Platform.ANDROID, "Phone");
        org.springframework.test.util.ReflectionTestUtils.setField(
                current, "updatedAt", Instant.now().plusSeconds(60));
        org.springframework.test.util.ReflectionTestUtils.setField(
                current, "lastUsedAt", Instant.now().plusSeconds(60));
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(stale));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(stale, current));

        pushService.sendCallEndedNotification(
                userId, UUID.randomUUID(), conversationId, UUID.randomUUID(),
                "Alice", "CANCELLED", "AUDIO", System.currentTimeMillis());

        assertThat(mockGateway.getSentPushes()).isEmpty();
    }

    @Test
    void callInviteCallerNameTruncationDoesNotSplitAWideUtf8CodePoint() {
        assertThat(DefaultFcmPushService.truncateUtf8("🙂🙂🙂", 5)).isEqualTo("🙂");
        assertThat(DefaultFcmPushService.truncateUtf8("🙂🙂🙂", 8)).isEqualTo("🙂🙂");
        assertThat(DefaultFcmPushService.truncateUtf8(null, 96)).isEmpty();
    }

    @Test
    void callInviteExpiryUsesTheConfiguredServerRingTimeout() {
        User user = mock(User.class);
        when(user.getId()).thenReturn(userId);
        UserDeviceToken token = UserDeviceToken.create(
                user, "fcm-token-configured-ring", UserDeviceToken.Platform.ANDROID, "Pixel 8");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(token));
        DefaultFcmPushService configuredPushService = new DefaultFcmPushService(
                tokenRepository, mockGateway, null, 30_000L);
        long nowMs = System.currentTimeMillis();

        configuredPushService.sendCallInviteNotification(
                userId, UUID.randomUUID(), conversationId, UUID.randomUUID(), "Alice", "AUDIO", nowMs);

        assertThat(mockGateway.getSentPushes()).hasSize(1);
        assertThat(mockGateway.getSentPushes().get(0).data().get("recipientId"))
                .isEqualTo(userId.toString());
        assertThat(mockGateway.getSentPushes().get(0).data().get("ringExpiresAt"))
                .isEqualTo(String.valueOf(nowMs + 30_000L));
    }

    @Test
    void unregistersTokenWhenGatewayReturnsUnregistered() {
        mockGateway.setSimulateUnregistered(true);

        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(user, "stale-fcm-token", UserDeviceToken.Platform.ANDROID, "Old Phone");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));

        pushService.sendNewMessageNotification(
                userId, conversationId, UUID.randomUUID(), 1L, "Alice"
        );

        verify(tokenRepository).deleteByToken("stale-fcm-token");
    }

    @Test
    void sameChatFocusOnAnotherDeviceDoesNotSuppressAndroidDataPush() {
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, userId), List.of());
        when(presenceState.isActiveIn(eq(userId), eq(conversationId), anyLong(), anyLong()))
                .thenReturn(true);
        User recipient = mock(User.class);
        when(recipient.getId()).thenReturn(userId);
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(
                UserDeviceToken.create(recipient, "android-token", UserDeviceToken.Platform.ANDROID, "Phone"),
                UserDeviceToken.create(recipient, "ios-token", UserDeviceToken.Platform.IOS, "Tablet")));
        MessageResponse message = new MessageResponse(
                UUID.randomUUID(), conversationId, 1L, senderId, "Sender",
                Message.Type.TEXT.name(), "Private message", UUID.randomUUID(), null,
                null, List.of(), List.of(), Instant.now(), null, null);

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        assertThat(mockGateway.getSentPushes()).singleElement().satisfies(push -> {
            assertThat(push.token()).isEqualTo("android-token");
            assertThat(push.priority()).isEqualTo("HIGH");
            assertThat(push.data()).containsEntry("type", "NEW_MESSAGE")
                    .containsEntry("recipientId", userId.toString())
                    .doesNotContainValue("Private message");
        });
    }

    @Test
    void notificationEventListenerSkipsFocusedIosAndPushesToOfflineAndroid() {
        UUID onlineMember = UUID.randomUUID();
        UUID offlineMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();

        stubPushRecipients(List.of(senderId, onlineMember, offlineMember), List.of());
        when(presenceState.isActiveIn(eq(onlineMember), eq(conversationId), anyLong(), anyLong()))
                .thenReturn(true);
        User online = mock(User.class);
        when(online.getId()).thenReturn(onlineMember);
        when(tokenRepository.findByUserId(onlineMember)).thenReturn(List.of(
                UserDeviceToken.create(online, "online-token", UserDeviceToken.Platform.IOS, "Tablet")));

        User user = mock(User.class);
        when(user.getId()).thenReturn(offlineMember);
        UserDeviceToken token = UserDeviceToken.create(user, "offline-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(offlineMember)).thenReturn(List.of(token));

        MessageResponse message = new MessageResponse(
                UUID.randomUUID(), conversationId, 1L, senderId, "Sender",
                Message.Type.TEXT.name(), "Test message", UUID.randomUUID(), null,
                null, List.of(), List.of(), Instant.now(), null, null
        );

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("offline-token");
    }

    @Test
    void notificationEventListenerPushesCallInviteToOfflineCallee() {
        UUID callerId = UUID.randomUUID();
        UUID calleeId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();

        CallSession session = CallSession.ringing(callId, conversationId, callerId, calleeId, Instant.now());
        when(callRegistry.find(callId)).thenReturn(Optional.of(session));
        // W2A-01: presence no longer gates the ring; this offline stub is
        // documentation only, so it must not fail the strict-stub check.
        lenient().when(presenceState.isOnline(calleeId)).thenReturn(false);

        User caller = mock(User.class);
        when(caller.getDisplayName()).thenReturn("John Caller");
        when(userRepository.findById(callerId)).thenReturn(Optional.of(caller));

        User callee = mock(User.class);
        when(callee.getId()).thenReturn(calleeId);
        UserDeviceToken calleeToken = UserDeviceToken.create(callee, "callee-fcm-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(calleeId)).thenReturn(List.of(calleeToken));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(calleeToken));

        eventListener.onCallRinging(new CallRingingEvent(callId));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("callee-fcm-token");
        assertThat(sent.get(0).data().get("type")).isEqualTo("CALL_INVITE");
        assertThat(sent.get(0).data().get("callerName")).isEqualTo("John Caller");
    }

    @Test
    void dispatchToTokensDeduplicatesByTokenValue() {
        User user = mock(User.class);
        UserDeviceToken first = UserDeviceToken.create(
                user, "shared-token", UserDeviceToken.Platform.ANDROID, "Phone A");
        UserDeviceToken second = UserDeviceToken.create(
                user, "shared-token", UserDeviceToken.Platform.ANDROID, "Phone B");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(first, second));

        pushService.sendNewMessageNotification(userId, conversationId, UUID.randomUUID(), 1L, "Alice");

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("shared-token");
    }

    @Test
    void notificationEventListenerDeduplicatesSharedTokenAcrossMembers() {
        UUID memberA = UUID.randomUUID();
        UUID memberB = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, memberA, memberB), List.of());
        lenient().when(presenceState.isOnline(memberA)).thenReturn(false);
        lenient().when(presenceState.isOnline(memberB)).thenReturn(false);

        User userA = mock(User.class);
        when(userA.getId()).thenReturn(memberA);
        User userB = mock(User.class);
        when(userB.getId()).thenReturn(memberB);
        UserDeviceToken tokenA = UserDeviceToken.create(
                userA, "shared-device-token", UserDeviceToken.Platform.ANDROID, "Phone");
        UserDeviceToken tokenB = UserDeviceToken.create(
                userB, "shared-device-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(memberA)).thenReturn(List.of(tokenA));
        when(tokenRepository.findByUserId(memberB)).thenReturn(List.of(tokenB));

        MessageResponse message = new MessageResponse(
                UUID.randomUUID(), conversationId, 1L, senderId, "Sender",
                Message.Type.TEXT.name(), "Test message", UUID.randomUUID(), null,
                null, List.of(), List.of(), Instant.now(), null, null
        );

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("shared-device-token");
        assertThat(sent.get(0).data().get("recipientId"))
                .isIn(memberA.toString(), memberB.toString());
    }

    // ------------------------------------------------------------ mute gating

    @Test
    void notificationEventListenerSkipsNewMessagePushForMutedMember() {
        UUID mutedMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, mutedMember), List.of(mutedMember));

        MessageResponse message = new MessageResponse(
                UUID.randomUUID(), conversationId, 1L, senderId, "Sender",
                Message.Type.TEXT.name(), "Muted message", UUID.randomUUID(), null,
                null, List.of(), List.of(), Instant.now(), null, null
        );

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        assertThat(mockGateway.getSentPushes()).isEmpty();
        verify(tokenRepository, never()).findByUserId(mutedMember);
    }

    @Test
    void notificationEventListenerStillPushesToUnmutedMember() {
        UUID unmutedMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, unmutedMember), List.of());
        lenient().when(presenceState.isOnline(unmutedMember)).thenReturn(false);

        User user = mock(User.class);
        when(user.getId()).thenReturn(unmutedMember);
        UserDeviceToken token = UserDeviceToken.create(
                user, "unmuted-member-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(unmutedMember)).thenReturn(List.of(token));

        MessageResponse message = new MessageResponse(
                UUID.randomUUID(), conversationId, 1L, senderId, "Sender",
                Message.Type.TEXT.name(), "Loud message", UUID.randomUUID(), null,
                null, List.of(), List.of(), Instant.now(), null, null
        );

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("unmuted-member-token");
    }

    @Test
    void notificationEventListenerSkipsSystemMessagePushForMutedMember() {
        UUID mutedMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, mutedMember), List.of(mutedMember));

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId,
                systemMessage(conversationId, senderId, "Alice added Bob")));

        assertThat(mockGateway.getSentPushes()).isEmpty();
        verify(tokenRepository, never()).findByUserId(mutedMember);
    }

    @Test
    void notificationEventListenerPushesSystemMessageToUnmutedMember() {
        UUID unmutedMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, unmutedMember), List.of());
        lenient().when(presenceState.isOnline(unmutedMember)).thenReturn(false);

        User user = mock(User.class);
        when(user.getId()).thenReturn(unmutedMember);
        UserDeviceToken token = UserDeviceToken.create(
                user, "system-unmuted-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(unmutedMember)).thenReturn(List.of(token));

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId,
                systemMessage(conversationId, senderId, "Alice added Bob")));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("system-unmuted-token");
        assertThat(sent.get(0).data().get("type")).isEqualTo("NEW_MESSAGE");
    }

    @Test
    void notificationEventListenerPushesSystemMessageToMutedSubject() {
        UUID mutedMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, mutedMember), List.of(mutedMember));
        lenient().when(presenceState.isOnline(mutedMember)).thenReturn(false);

        User user = mock(User.class);
        when(user.getId()).thenReturn(mutedMember);
        UserDeviceToken token = UserDeviceToken.create(
                user, "system-subject-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(mutedMember)).thenReturn(List.of(token));

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId,
                systemMessage(conversationId, senderId, "Alice changed Bob's role"), mutedMember));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("system-subject-token");
    }

    @Test
    void notificationEventListenerPushesRemovalNoticeToSubjectWhoIsNoLongerMember() {
        UUID mutedMember = UUID.randomUUID();
        UUID removedMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, mutedMember), List.of(mutedMember));
        lenient().when(presenceState.isOnline(removedMember)).thenReturn(false);

        User user = mock(User.class);
        when(user.getId()).thenReturn(removedMember);
        UserDeviceToken token = UserDeviceToken.create(
                user, "removed-subject-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(removedMember)).thenReturn(List.of(token));

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId,
                systemMessage(conversationId, senderId, "Alice removed Bob"), removedMember));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("removed-subject-token");
        verify(tokenRepository, never()).findByUserId(mutedMember);
    }

    @Test
    void notificationEventListenerSkipsSystemMessagePushForMutedNonSubject() {
        UUID mutedMember = UUID.randomUUID();
        UUID subjectMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, mutedMember, subjectMember), List.of(mutedMember));
        lenient().when(presenceState.isOnline(subjectMember)).thenReturn(false);

        User user = mock(User.class);
        when(user.getId()).thenReturn(subjectMember);
        UserDeviceToken token = UserDeviceToken.create(
                user, "other-subject-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(subjectMember)).thenReturn(List.of(token));

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId,
                systemMessage(conversationId, senderId, "Alice removed Carol"), subjectMember));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("other-subject-token");
        verify(tokenRepository, never()).findByUserId(mutedMember);
    }

    @Test
    void notificationEventListenerPushesMentionedMutedMemberForSystemMessage() {
        UUID mutedMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, mutedMember), List.of(mutedMember));
        lenient().when(presenceState.isOnline(mutedMember)).thenReturn(false);

        User user = mock(User.class);
        when(user.getId()).thenReturn(mutedMember);
        UserDeviceToken token = UserDeviceToken.create(
                user, "system-mention-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(mutedMember)).thenReturn(List.of(token));

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId,
                systemMessage(conversationId, senderId, "Alice added Bob",
                        List.of(new com.nexachat.message.dto.MessageMentionResponse(mutedMember, 0, 3)))));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("system-mention-token");
        assertThat(sent.get(0).data().get("mentioned")).isEqualTo("true");
    }

    @Test
    void notificationEventListenerPushesMentionAllMutedMemberForSystemMessage() {
        UUID mutedMember = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, mutedMember), List.of(mutedMember));
        lenient().when(presenceState.isOnline(mutedMember)).thenReturn(false);

        User user = mock(User.class);
        when(user.getId()).thenReturn(mutedMember);
        UserDeviceToken token = UserDeviceToken.create(
                user, "system-mention-all-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(mutedMember)).thenReturn(List.of(token));

        MessageResponse message = new MessageResponse(
                UUID.randomUUID(), conversationId, 1L, senderId, "Sender",
                Message.Type.SYSTEM.name(), "Alice added Bob", UUID.randomUUID(), null,
                null, List.of(), List.of(), Instant.now(), null, null,
                List.of(), true
        );

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("system-mention-all-token");
        assertThat(sent.get(0).data().get("mentioned")).isEqualTo("true");
    }

    @Test
    void notificationEventListenerPushesSystemMessageWhenMuteExpired() {
        UUID member = UUID.randomUUID();
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId, member), List.of()); // an expired mute is not active
        lenient().when(presenceState.isOnline(member)).thenReturn(false);

        User user = mock(User.class);
        when(user.getId()).thenReturn(member);
        UserDeviceToken token = UserDeviceToken.create(
                user, "expired-mute-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(member)).thenReturn(List.of(token));

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId,
                systemMessage(conversationId, senderId, "Alice added Bob")));

        assertThat(mockGateway.getSentPushes()).hasSize(1);
    }

    @Test
    void notificationEventListenerNeverGatesCallInvite() {
        UUID callerId = UUID.randomUUID();
        UUID calleeId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();

        CallSession session = CallSession.ringing(callId, conversationId, callerId, calleeId, Instant.now());
        when(callRegistry.find(callId)).thenReturn(Optional.of(session));
        // W2A-01: even a callee the registry reports online must be invited,
        // so the never-gate test keeps the online answer and tolerates the
        // stub going unused now that the listener never consults presence.
        lenient().when(presenceState.isOnline(calleeId)).thenReturn(true);

        User caller = mock(User.class);
        when(caller.getDisplayName()).thenReturn("John Caller");
        when(userRepository.findById(callerId)).thenReturn(Optional.of(caller));

        User callee = mock(User.class);
        when(callee.getId()).thenReturn(calleeId);
        UserDeviceToken calleeToken = UserDeviceToken.create(
                callee, "muted-callee-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(calleeId)).thenReturn(List.of(calleeToken));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(calleeToken));

        eventListener.onCallRinging(new CallRingingEvent(callId));

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(1);
        assertThat(sent.get(0).token()).isEqualTo("muted-callee-token");
        assertThat(sent.get(0).data().get("type")).isEqualTo("CALL_INVITE");
        verify(memberRepository, never()).findPushRecipients(any(), any(), any());
    }

    @Test
    void callInviteSkipsTokenOwnedByAnotherAccount() {
        User recipient = mock(User.class);
        when(recipient.getId()).thenReturn(userId);
        UserDeviceToken stale = UserDeviceToken.create(
                recipient, "shared-device-token", UserDeviceToken.Platform.ANDROID, "Phone");
        User other = mock(User.class);
        when(other.getId()).thenReturn(UUID.randomUUID());
        UserDeviceToken current = UserDeviceToken.create(
                other, "shared-device-token", UserDeviceToken.Platform.ANDROID, "Phone");
        org.springframework.test.util.ReflectionTestUtils.setField(
                current, "updatedAt", Instant.now().plusSeconds(60));
        org.springframework.test.util.ReflectionTestUtils.setField(
                current, "lastUsedAt", Instant.now().plusSeconds(60));
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(stale));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(stale, current));

        pushService.sendCallInviteNotification(
                userId, UUID.randomUUID(), conversationId, UUID.randomUUID(),
                "Alice", "AUDIO", System.currentTimeMillis());

        assertThat(mockGateway.getSentPushes()).isEmpty();
    }

    // -------------------------------------------- social activity priorities

    @Test
    void friendRequestSocialActivityUsesHighPriorityAndUnchangedTtl() {
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(
                user, "friend-request-token", UserDeviceToken.Platform.ANDROID, "Phone");
        UUID notificationId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        pushService.sendSocialActivityNotification(
                userId, List.of(token), notificationId, "FRIEND_REQUEST", targetId, actorId, "Nguyễn Văn A");

        assertThat(mockGateway.getSentPushes()).singleElement().satisfies(push -> {
            assertThat(push.token()).isEqualTo("friend-request-token");
            assertThat(push.priority()).isEqualTo("HIGH");
            assertThat(push.ttlSeconds()).isEqualTo(86400L);
            assertThat(push.data())
                    .containsEntry("type", "SOCIAL_ACTIVITY")
                    .containsEntry("recipientId", userId.toString())
                    .containsEntry("notificationId", notificationId.toString())
                    .containsEntry("kind", "FRIEND_REQUEST")
                    .containsEntry("targetId", targetId.toString())
                    .containsEntry("actorId", actorId.toString())
                    .containsEntry("actorName", "Nguyễn Văn A");
        });
    }

    @Test
    void friendAcceptedSocialActivityUsesHighPriority() {
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(
                user, "friend-accepted-token", UserDeviceToken.Platform.ANDROID, "Phone");

        pushService.sendSocialActivityNotification(
                userId, List.of(token), UUID.randomUUID(), "FRIEND_ACCEPTED", UUID.randomUUID(), "An");

        assertThat(mockGateway.getSentPushes()).singleElement()
                .extracting(MockFcmGateway.SentPush::priority).isEqualTo("HIGH");
    }

    @Test
    void otherSocialActivityKeepsNormalPriority() {
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(
                user, "reaction-token", UserDeviceToken.Platform.ANDROID, "Phone");

        pushService.sendSocialActivityNotification(
                userId, List.of(token), UUID.randomUUID(), "POST_REACTION", UUID.randomUUID(), "An");

        assertThat(mockGateway.getSentPushes()).singleElement().satisfies(push -> {
            assertThat(push.priority()).isEqualTo("NORMAL");
            assertThat(push.ttlSeconds()).isEqualTo(86400L);
        });
    }

    @Test
    void notificationEventListenerPushesFriendRequestHighPriorityWithoutOptIn() {
        UUID senderId = UUID.randomUUID();
        UUID notificationId = UUID.randomUUID();
        User recipient = mock(User.class);
        when(recipient.getId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(recipient));
        User actor = mock(User.class);
        when(actor.getDisplayName()).thenReturn("An");
        when(userRepository.findById(senderId)).thenReturn(Optional.of(actor));
        UserDeviceToken token = UserDeviceToken.create(
                recipient, "friend-fcm-token", UserDeviceToken.Platform.ANDROID, "Phone");
        when(tokenRepository.findByUserId(userId)).thenReturn(List.of(token));
        when(tokenRepository.findByTokenIn(any())).thenReturn(List.of(token));

        eventListener.onActivityCreated(new com.nexachat.activity.dto.ActivityModels.ActivityCreatedEvent(
                notificationId, userId, senderId,
                com.nexachat.activity.dto.ActivityModels.ActivityKind.FRIEND_REQUEST, senderId));

        assertThat(mockGateway.getSentPushes()).singleElement().satisfies(push -> {
            assertThat(push.token()).isEqualTo("friend-fcm-token");
            assertThat(push.priority()).isEqualTo("HIGH");
            assertThat(push.data())
                    .containsEntry("type", "SOCIAL_ACTIVITY")
                    .containsEntry("recipientId", userId.toString())
                    .containsEntry("notificationId", notificationId.toString())
                    .containsEntry("kind", "FRIEND_REQUEST")
                    .containsEntry("targetId", senderId.toString())
                    .containsEntry("actorId", senderId.toString())
                    .containsEntry("actorName", "An");
        });
    }

    @Test
    void notificationEventListenerSkipsReactionPushWhenOptInIsDisabled() {
        User recipient = mock(User.class);
        when(recipient.isSocialNotificationsEnabled()).thenReturn(false);
        when(userRepository.findById(userId)).thenReturn(Optional.of(recipient));

        eventListener.onActivityCreated(new com.nexachat.activity.dto.ActivityModels.ActivityCreatedEvent(
                UUID.randomUUID(), userId, UUID.randomUUID(),
                com.nexachat.activity.dto.ActivityModels.ActivityKind.POST_REACTION, UUID.randomUUID()));

        assertThat(mockGateway.getSentPushes()).isEmpty();
    }

    private void stubPushRecipients(List<UUID> admitted, List<UUID> muted) {
        when(memberRepository.findPushRecipients(eq(conversationId), any(Instant.class), any(Instant.class)))
                .thenReturn(admitted.stream()
                        .map(userId -> new PushRecipientRow(userId, muted.contains(userId))).toList());
    }

    private MessageResponse systemMessage(UUID conversationId, UUID senderId, String content) {
        return systemMessage(conversationId, senderId, content, List.of());
    }

    private MessageResponse systemMessage(UUID conversationId, UUID senderId, String content,
                                          List<com.nexachat.message.dto.MessageMentionResponse> mentions) {
        return new MessageResponse(
                UUID.randomUUID(), conversationId, 1L, senderId, "Sender",
                Message.Type.SYSTEM.name(), content, UUID.randomUUID(), null,
                null, List.of(), List.of(), Instant.now(), null, null,
                mentions, false
        );
    }

    @Test
    void notificationEventListenerDoesNotPushToTheSender() {
        UUID senderId = UUID.randomUUID();
        stubPushRecipients(List.of(senderId), List.of());

        MessageResponse message = new MessageResponse(
                UUID.randomUUID(), conversationId, 1L, senderId, "Sender",
                Message.Type.TEXT.name(), "Note to self", UUID.randomUUID(), null,
                null, List.of(), List.of(), Instant.now(), null, null
        );

        eventListener.onMessageCreated(new MessageCreatedEvent(conversationId, message));

        assertThat(mockGateway.getSentPushes()).isEmpty();
    }

    @Test
    void groupCallStartedAndEndedPayloadsStayUnder512BytesWithLongVietnameseNames() throws Exception {
        User user = mock(User.class);
        UserDeviceToken token = UserDeviceToken.create(user, "fcm-token-gc", UserDeviceToken.Platform.ANDROID, "Pixel");
        String longGroup = "Nhóm học tập phát triển ứng dụng di động và kiểm thử tự động hàng tuần cực kỳ dài";
        String longStarter = "Nguyễn Thị Phương Thảo Hoàn Mỹ Trường An Đông Nam Á Cực Kỳ Dài";
        long nowMs = 1797730000000L;

        pushService.sendGroupCallStartedNotification(
                userId, List.of(token), conversationId, longGroup, UUID.randomUUID(), longStarter, true, 2, nowMs);
        pushService.sendGroupCallEndedNotification(userId, List.of(token), conversationId, nowMs + 5000L);

        List<MockFcmGateway.SentPush> sent = mockGateway.getSentPushes();
        assertThat(sent).hasSize(2);

        MockFcmGateway.SentPush started = sent.get(0);
        assertThat(started.priority()).isEqualTo("HIGH");
        assertThat(started.data().get("type")).isEqualTo("GROUP_CALL_STARTED");
        assertThat(started.data().get("video")).isEqualTo("true");
        assertThat(started.data().get("participants")).isEqualTo("2");
        assertThat(started.data().get("expiresAt")).isEqualTo(String.valueOf(nowMs + 90_000L));
        int rawBytes = started.data().entrySet().stream()
                .mapToInt(e -> e.getKey().getBytes(StandardCharsets.UTF_8).length
                        + e.getValue().getBytes(StandardCharsets.UTF_8).length)
                .sum();
        assertThat(rawBytes).as("GROUP_CALL_STARTED key+value UTF-8 bytes must stay < 512").isLessThan(512);

        MockFcmGateway.SentPush ended = sent.get(1);
        assertThat(ended.priority()).isEqualTo("HIGH");
        assertThat(ended.data().get("type")).isEqualTo("GROUP_CALL_ENDED");
        assertThat(ended.data().get("conversationId")).isEqualTo(conversationId.toString());
        assertThat(ended.data().get("recipientId")).isEqualTo(userId.toString());
    }
}
