package com.nexachat.ws.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.AccessTokenValidityCache;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.auth.service.JwtService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.message.config.MessageRateLimitInterceptor;
import com.nexachat.user.model.UserAuthValidity;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.dto.WsErrorResponse;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.MessageHeaders;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.springframework.web.socket.messaging.SubProtocolWebSocketHandler;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.ArgumentCaptor;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.ws.model.StompUserPrincipal;
import com.nexachat.ws.service.StompSessionRegistry;
import com.nexachat.ws.support.StompRevocationFence;
/**
 * Denial contract: {@code preSend} returns the message to let it through,
 * {@code null} to drop it — CONNECT authN, SUBSCRIBE/SEND authZ (plan §11.3.2).
 */
@ExtendWith(MockitoExtension.class)
public class StompAuthChannelInterceptorTest {

    @Mock
    private JwtService jwtService;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private MessageChannel channel;
    @Mock
    private SimpMessagingTemplate messaging;

    private StompAuthChannelInterceptor interceptor;
    private RateLimitService rateLimitService;

    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        rateLimitService = new RateLimitService();
        interceptor = newInterceptor(rateLimitService);
    }

    private StompAuthChannelInterceptor newInterceptor(RateLimitService limits) {
        return new StompAuthChannelInterceptor(
                jwtService, userRepository, memberRepository, limits, messaging,
                new ObjectMapper(), 2, 60, 3, 10, 3, 10);
    }

    private Message<?> message(StompHeaderAccessor accessor) {
        return message(accessor, new byte[0]);
    }

    private Message<?> message(StompHeaderAccessor accessor, Object payload) {
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(payload, accessor.getMessageHeaders());
    }

    private Message<?> subscribeMessage(String destination, boolean authenticated) {
        return subscribeMessage(destination, authenticated ? userId : null);
    }

    private Message<?> subscribeMessage(String destination, UUID authenticatedUser) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination(destination);
        accessor.setSubscriptionId("sub-1");
        if (authenticatedUser != null) {
            accessor.setUser(new StompUserPrincipal(authenticatedUser));
        }
        return message(accessor);
    }

    private Message<?> sendMessage(String destination, boolean authenticated) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SEND);
        accessor.setDestination(destination);
        if (authenticated) {
            accessor.setUser(new StompUserPrincipal(userId));
        }
        return message(accessor);
    }

    private Message<?> sendMessage(String destination, UUID authenticatedUser, UUID clientMessageId) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SEND);
        accessor.setDestination(destination);
        accessor.setUser(new StompUserPrincipal(authenticatedUser));
        byte[] payload = ("{\"clientMessageId\":\"" + clientMessageId + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        return message(accessor, payload);
    }

    private Message<?> sendAckMessage(String destination, UUID authenticatedUser, UUID targetConversationId) {
        return sendAckMessage(destination, authenticatedUser,
                "{\"conversationId\":\"" + targetConversationId + "\",\"upToSeq\":1}");
    }

    private Message<?> sendAckMessage(String destination, UUID authenticatedUser, String payloadJson) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SEND);
        accessor.setDestination(destination);
        accessor.setUser(new StompUserPrincipal(authenticatedUser));
        return message(accessor, payloadJson.getBytes(StandardCharsets.UTF_8));
    }

    // --------------------------------------------------------------- CONNECT

    @Test
    public void connect_validToken_setsUserPrincipal() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer good-token");
        Message<?> message = message(accessor);
        when(jwtService.parseAccessTokenClaims("good-token"))
                .thenReturn(new JwtService.AccessTokenClaims(userId, Instant.now()));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(userRepository.findAuthValidityById(userId))
                .thenReturn(Optional.of(new UserAuthValidity(userId, null)));

        Message<?> result = interceptor.preSend(message, channel);

        assertThat(result).isSameAs(message);
        StompHeaderAccessor resultAccessor =
                MessageHeaderAccessor.getAccessor(result, StompHeaderAccessor.class);
        assertThat(resultAccessor.getUser()).isInstanceOf(StompUserPrincipal.class);
        assertThat(((StompUserPrincipal) resultAccessor.getUser()).userId()).isEqualTo(userId);
        assertThat(resultAccessor.getUser().getName()).isEqualTo(userId.toString());
    }

    @Test
    public void connect_missingAuthorizationHeader_rejected() {
        Message<?> message = message(StompHeaderAccessor.create(StompCommand.CONNECT));

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void connect_malformedAuthorizationHeader_rejected() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Basic abc123");

        assertThat(interceptor.preSend(message(accessor), channel)).isNull();
    }

    @Test
    public void connect_invalidToken_rejected() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer bad-token");
        when(jwtService.parseAccessTokenClaims("bad-token"))
                .thenThrow(new JwtException("signature invalid"));

        assertThat(interceptor.preSend(message(accessor), channel)).isNull();
    }

    @Test
    public void connect_revokedAccessToken_rejected() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer revoked-token");
        Instant issuedAt = Instant.parse("2026-11-10T00:00:00Z");
        when(jwtService.parseAccessTokenClaims("revoked-token"))
                .thenReturn(new JwtService.AccessTokenClaims(userId, issuedAt));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(userRepository.findAuthValidityById(userId))
                .thenReturn(Optional.of(new UserAuthValidity(userId, issuedAt)));

        assertThat(interceptor.preSend(message(accessor), channel)).isNull();
    }

    @Test
    public void connect_tokenIssuedAfterTheCutoff_allowed() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer fresh-token");
        Instant cutoff = Instant.now().minusSeconds(60);
        when(jwtService.parseAccessTokenClaims("fresh-token"))
                .thenReturn(new JwtService.AccessTokenClaims(userId, Instant.now()));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(userRepository.findAuthValidityById(userId))
                .thenReturn(Optional.of(new UserAuthValidity(userId, cutoff)));

        assertThat(interceptor.preSend(message(accessor), channel)).isNotNull();
    }

    @Test
    public void connectedSession_cannotSendAfterItsTokenIsRevoked() {
        Instant issuedAt = Instant.now().minusSeconds(60);
        StompHeaderAccessor connectAccessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        connectAccessor.setNativeHeader("Authorization", "Bearer session-token");
        when(jwtService.parseAccessTokenClaims("session-token"))
                .thenReturn(new JwtService.AccessTokenClaims(userId, issuedAt));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(userRepository.findAuthValidityById(userId))
                .thenReturn(Optional.of(new UserAuthValidity(userId, null)))
                .thenReturn(Optional.of(new UserAuthValidity(userId, issuedAt.plusSeconds(1))));

        Message<?> connected = interceptor.preSend(message(connectAccessor), channel);
        assertThat(connected).isNotNull();
        StompHeaderAccessor connectedAccessor =
                MessageHeaderAccessor.getAccessor(connected, StompHeaderAccessor.class);

        StompHeaderAccessor sendAccessor = StompHeaderAccessor.create(StompCommand.SEND);
        sendAccessor.setUser(connectedAccessor.getUser());
        sendAccessor.setDestination("/app/conversations/" + conversationId + "/typing");

        assertThat(interceptor.preSend(message(sendAccessor), channel)).isNull();
    }

    @Test
    public void connectedSession_sendProbesAreServedFromTheSharedValidityCache() {
        AccessTokenValidityCache cache = new AccessTokenValidityCache(
                new JwtProperties("test-secret", 3600, 30), 60, java.time.Clock.systemUTC());
        StompAuthChannelInterceptor cached = new StompAuthChannelInterceptor(
                jwtService, userRepository, memberRepository, rateLimitService, messaging,
                new ObjectMapper(), 30, 10, 60, 10, 120, 10, null, null, cache);
        Instant issuedAt = Instant.now().minusSeconds(60);
        StompUserPrincipal principal = new StompUserPrincipal(
                userId, issuedAt, issuedAt.plusSeconds(3600));
        when(userRepository.findAuthValidityById(userId))
                .thenReturn(Optional.of(new UserAuthValidity(userId, null)));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);

        StompHeaderAccessor first = StompHeaderAccessor.create(StompCommand.SEND);
        first.setUser(principal);
        first.setDestination("/app/conversations/" + conversationId + "/typing");
        assertThat(cached.preSend(message(first), channel)).isNotNull();

        StompHeaderAccessor second = StompHeaderAccessor.create(StompCommand.SEND);
        second.setUser(principal);
        second.setDestination("/app/conversations/" + conversationId + "/typing");
        assertThat(cached.preSend(message(second), channel)).isNotNull();

        // The second probe came from the cache — one database read total.
        verify(userRepository).findAuthValidityById(userId);
    }

    @Test
    public void cachedSessionProbeStillDiesAtTheAuthoritativeFence() {
        AccessTokenValidityCache cache = new AccessTokenValidityCache(
                new JwtProperties("test-secret", 3600, 30), 60, java.time.Clock.systemUTC());
        // Stale "valid" answer (no cutoff) while the DB now reports a
        // revocation cutoff newer than the token's issue time.
        cache.put(userId, new AccessTokenValidityCache.Validity(true, null));
        Instant issuedAt = Instant.now().minusSeconds(60);
        Instant cutoff = Instant.now().minusSeconds(1);
        when(userRepository.findAuthValidityById(userId))
                .thenReturn(Optional.of(new UserAuthValidity(userId, cutoff)));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
        StompAuthChannelInterceptor cached = new StompAuthChannelInterceptor(
                jwtService, userRepository, memberRepository, rateLimitService, messaging,
                new ObjectMapper(), 30, 10, 60, 10, 120, 10, null,
                new StompRevocationFence(userRepository), cache);
        StompUserPrincipal principal = new StompUserPrincipal(
                userId, issuedAt, issuedAt.plusSeconds(3600));
        StompHeaderAccessor send = StompHeaderAccessor.create(StompCommand.SEND);
        send.setUser(principal);
        send.setDestination("/app/conversations/" + conversationId + "/typing");

        // The stale cached probe admits the frame past preSend...
        Message<?> framed = cached.preSend(message(send), channel);
        assertThat(framed).isNotNull();
        // ...but the per-frame revocation fence still drops it before any handler.
        assertThat(cached.beforeHandle(framed, channel, mock(MessageHandler.class))).isNull();
    }

    @Test
    public void expiredConnectedSession_cannotSubscribe() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setUser(new StompUserPrincipal(
                userId, Instant.now().minusSeconds(120), Instant.now().minusSeconds(1)));
        accessor.setDestination("/user/queue/inbox");
        accessor.setSubscriptionId("sub-expired");

        assertThat(interceptor.preSend(message(accessor), channel)).isNull();
    }

    @Test
    public void connect_nonexistentUser_rejected() {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setNativeHeader("Authorization", "Bearer good-token");
        when(jwtService.parseAccessTokenClaims("good-token"))
                .thenReturn(new JwtService.AccessTokenClaims(userId, Instant.now()));

        assertThat(interceptor.preSend(message(accessor), channel)).isNull();
    }

    // -------------------------------------------------------------- SUBSCRIBE

    @Test
    public void subscribe_conversationTopic_member_allowed() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
        Message<?> message = subscribeMessage("/topic/conversations." + conversationId, true);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void subscribe_conversationTopic_nonMember_rejected() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(false);
        Message<?> message = subscribeMessage("/topic/conversations." + conversationId, true);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void subscribe_conversationTopic_unauthenticated_rejected() {
        Message<?> message = subscribeMessage("/topic/conversations." + conversationId, false);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void subscribe_userQueue_authenticated_allowed() {
        Message<?> message = subscribeMessage("/user/queue/inbox", true);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void subscribe_userErrors_authenticated_allowed() {
        Message<?> message = subscribeMessage("/user/queue/errors", true);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void subscribe_userPresence_authenticated_allowed() {
        Message<?> message = subscribeMessage("/user/queue/presence", true);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void subscribe_userCallQueue_authenticated_allowed() {
        Message<?> message = subscribeMessage("/user/queue/calls", true);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void subscribe_userActivityQueue_authenticated_allowed() {
        Message<?> message = subscribeMessage("/user/queue/activity", true);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void subscribe_userActivityQueue_unauthenticated_rejected() {
        Message<?> message = subscribeMessage("/user/queue/activity", false);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void subscribe_anotherUsersPresenceQueue_rejected() {
        Message<?> message = subscribeMessage(
                "/user/" + UUID.randomUUID() + "/queue/presence", true);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void subscribe_unknownUserQueue_rejected() {
        Message<?> message = subscribeMessage("/user/queue/admin", true);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void subscribe_userQueue_unauthenticated_rejected() {
        Message<?> message = subscribeMessage("/user/queue/inbox", false);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void subscribe_foreignTopic_rejected() {
        Message<?> message = subscribeMessage("/topic/other", true);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void subscribe_malformedConversationTopic_rejected() {
        Message<?> message = subscribeMessage("/topic/conversations.not-a-uuid", true);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    // ------------------------------------------------------------------- SEND

    @Test
    public void send_conversationDestination_member_allowed() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
        Message<?> message = sendMessage("/app/conversations/" + conversationId + "/messages", true);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void send_typingAndRead_member_allowed() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
        assertThat(interceptor.preSend(
                sendMessage("/app/conversations/" + conversationId + "/typing", true), channel))
                .isNotNull();
        assertThat(interceptor.preSend(
                sendMessage("/app/conversations/" + conversationId + "/read", true), channel))
                .isNotNull();
    }

    @Test
    public void send_conversationDestination_nonMember_rejected() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(false);
        Message<?> message = sendMessage("/app/conversations/" + conversationId + "/messages", true);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void send_callSignal_member_allowed() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
        Message<?> message = sendMessage("/app/calls/" + conversationId + "/signal", true);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void send_callSignal_nonMember_rejected() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(false);
        Message<?> message = sendMessage("/app/calls/" + conversationId + "/signal", true);

        assertThat(interceptor.preSend(message, channel)).isNull();
        verify(messaging).convertAndSendToUser(userId.toString(), "/queue/errors",
                new WsErrorResponse("NOT_MEMBER", null));
    }

    @Test
    public void queuedApplicationErrorCarriesActorAndIsDroppedAfterTokenRevocation() {
        Instant issuedAt = Instant.now().minusSeconds(30).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Instant expiresAt = Instant.now().plusSeconds(300);
        when(userRepository.findAuthValidityById(userId)).thenReturn(
                Optional.of(new UserAuthValidity(userId, null)),
                Optional.of(new UserAuthValidity(userId, issuedAt)));
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(false);
        StompUserPrincipal principal = new StompUserPrincipal(userId, issuedAt, expiresAt);
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SEND);
        accessor.setDestination("/app/calls/" + conversationId + "/signal");
        accessor.setUser(principal);
        Message<?> rejected = message(accessor);

        assertThat(interceptor.preSend(rejected, channel)).isNull();

        WsErrorResponse error = new WsErrorResponse("NOT_MEMBER", null);
        ArgumentCaptor<Map<String, Object>> headers = ArgumentCaptor.forClass(Map.class);
        verify(messaging).convertAndSendToUser(eq(userId.toString()), eq("/queue/errors"), eq(error),
                headers.capture());
        Map<String, Object> errorHeaders = headers.getValue();
        assertThat(errorHeaders).containsEntry("nexachat.internal.revocation.actor", userId.toString())
                .containsEntry("nexachat.internal.revocation.issuedAt", issuedAt.toString())
                .containsEntry("nexachat.internal.revocation.expiresAt", expiresAt.toString());
        assertThat(errorHeaders).isInstanceOf(MessageHeaders.class);
        assertThat(MessageHeaderAccessor.getAccessor((MessageHeaders) errorHeaders,
                SimpMessageHeaderAccessor.class)).isNotNull();

        Message<?> queuedError = MessageBuilder.createMessage(error, (MessageHeaders) errorHeaders);
        queuedError = MessageBuilder.fromMessage(queuedError)
                .setHeader(SimpMessageHeaderAccessor.SESSION_ID_HEADER, "revoked-session")
                .build();
        assertThat(interceptor.beforeHandle(queuedError, channel, mock(SubProtocolWebSocketHandler.class))).isNull();
    }

    @Test
    public void send_unauthenticated_rejected() {
        Message<?> message = sendMessage("/app/conversations/" + conversationId + "/messages", false);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void send_unknownAppDestination_rejected() {
        Message<?> message = sendMessage("/app/admin/shutdown", true);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void send_conversationDelivered_member_allowed() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
        Message<?> message = sendMessage("/app/conversations/" + conversationId + "/delivered", true);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void send_conversationDelivered_nonMember_rejected() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(false);
        Message<?> message = sendMessage("/app/conversations/" + conversationId + "/delivered", true);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void send_chatDeliveryAck_member_allowed() {
        lenient().when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        Message<?> message = sendAckMessage("/app/chat.delivery.ack", userId, conversationId);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void send_chatReadAck_member_allowed() {
        lenient().when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        Message<?> message = sendAckMessage("/app/chat.read.ack", userId, conversationId);

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    @Test
    public void send_chatDeliveryAck_nonMember_rejectedBeforeHandlerDispatch() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(false);
        Message<?> message = sendAckMessage("/app/chat.delivery.ack", userId, conversationId);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void send_chatReadAck_nonMember_rejectedBeforeHandlerDispatch() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(false);
        Message<?> message = sendAckMessage("/app/chat.read.ack", userId, conversationId);

        assertThat(interceptor.preSend(message, channel)).isNull();
    }

    @Test
    public void send_chatAckWithoutConversationId_reachesHandlerValidation() {
        assertThat(interceptor.preSend(sendMessage("/app/chat.delivery.ack", true), channel)).isNotNull();
        assertThat(interceptor.preSend(sendMessage("/app/chat.read.ack", true), channel)).isNotNull();
    }

    @Test
    public void send_chatAckMalformedConversationId_continuesToPayloadConversion() {
        Message<?> delivery = sendAckMessage("/app/chat.delivery.ack", userId,
                "{\"conversationId\":\"not-a-uuid\",\"upToSeq\":1}");
        Message<?> read = sendAckMessage("/app/chat.read.ack", userId,
                "{\"conversationId\":\"not-a-uuid\",\"upToSeq\":1}");

        assertThat(interceptor.preSend(delivery, channel)).isSameAs(delivery);
        assertThat(interceptor.preSend(read, channel)).isSameAs(read);
    }

    @Test
    public void send_chatAckUsesAcksRateLimitForMembers() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
        for (int i = 0; i < 3; i++) {
            Message<?> allowed = sendAckMessage("/app/chat.delivery.ack", userId, conversationId);
            assertThat(interceptor.preSend(allowed, channel)).isSameAs(allowed);
        }

        Message<?> limited = sendAckMessage("/app/chat.read.ack", userId, conversationId);
        assertThat(interceptor.preSend(limited, channel)).isNull();
    }

    @Test
    public void subscribe_matrixDestinationsEnforceTheirDeclaredPolicy() throws Exception {
        List<StompMatrixRoute> routes = readStompMatrix();
        UUID otherUser = UUID.randomUUID();
        int subscriptions = 0;

        for (StompMatrixRoute route : routes) {
            if (!route.kind().equals("SUBSCRIBE")) {
                continue;
            }
            subscriptions++;
            String destination = resolveMatrixDestination(route.destination());
            if (route.policy().equals("OWN_QUEUE")) {
                Message<?> ownQueue = subscribeMessage(destination, true);
                assertThat(interceptor.preSend(ownQueue, channel))
                        .as("own queue in STOMP matrix: " + route.destination())
                        .isSameAs(ownQueue);
            } else if (route.policy().equals("CONVERSATION_MEMBER")) {
                when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                        .thenReturn(true);
                when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, otherUser))
                        .thenReturn(false);
                Message<?> member = subscribeMessage(destination, userId);
                Message<?> outsider = subscribeMessage(destination, otherUser);
                assertThat(interceptor.preSend(member, channel))
                        .as("member topic in STOMP matrix: " + route.destination())
                        .isSameAs(member);
                assertThat(interceptor.preSend(outsider, channel))
                        .as("nonmember topic in STOMP matrix: " + route.destination())
                        .isNull();
            } else {
                throw new AssertionError("Unmapped STOMP SUBSCRIBE policy: " + route.policy());
            }
        }
        assertThat(subscriptions).as("STOMP subscription rows consumed by tests").isPositive();
    }

    @Test
    public void send_matrixDestinationsEnforceTheirDeclaredPolicy() throws Exception {
        List<StompMatrixRoute> routes = readStompMatrix();
        UUID otherUser = UUID.randomUUID();
        int handlers = 0;

        for (StompMatrixRoute route : routes) {
            if (!route.kind().equals("HANDLER")) {
                continue;
            }
            handlers++;
            String destination = resolveMatrixDestination(route.destination());
            StompAuthChannelInterceptor routeInterceptor = newInterceptor(new RateLimitService());
            when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)).thenReturn(true);
            when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, otherUser)).thenReturn(false);
            Message<?> member;
            Message<?> outsider;
            if (route.policy().equals("PAYLOAD_CONVERSATION_MEMBER")) {
                member = sendAckMessage(destination, userId, conversationId);
                outsider = sendAckMessage(destination, otherUser, conversationId);
            } else if (route.policy().equals("CONVERSATION_MEMBER")) {
                member = sendMessage(destination, userId, UUID.randomUUID());
                outsider = sendMessage(destination, otherUser, UUID.randomUUID());
            } else {
                throw new AssertionError("Unmapped STOMP HANDLER policy: " + route.policy());
            }
            assertThat(routeInterceptor.preSend(member, channel))
                    .as("member SEND in STOMP matrix: " + route.destination())
                    .isSameAs(member);
            assertThat(routeInterceptor.preSend(outsider, channel))
                    .as("nonmember SEND in STOMP matrix: " + route.destination())
                    .isNull();
        }
        assertThat(handlers).as("STOMP handler rows consumed by tests").isPositive();
    }

    private static List<StompMatrixRoute> readStompMatrix() throws Exception {
        try (var stream = StompAuthChannelInterceptorTest.class.getResourceAsStream(
                "/stomp-authz-matrix.tsv")) {
            assertThat(stream).as("STOMP authorization matrix resource").isNotNull();
            try (var reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
                List<StompMatrixRoute> routes = new ArrayList<>();
                assertThat(reader.readLine()).isEqualTo("kind\tdestination\tpolicy\trole_scenario");
                String line;
                while ((line = reader.readLine()) != null) {
                    String[] columns = line.split("\\t", -1);
                    assertThat(columns).hasSize(4);
                    assertThat(columns[3]).isNotBlank();
                    routes.add(new StompMatrixRoute(columns[0], columns[1], columns[2]));
                }
                return routes;
            }
        }
    }

    private String resolveMatrixDestination(String template) {
        return template.replaceAll("\\{[^}]+}", conversationId.toString());
    }

    @Test
    public void send_messagesRateLimit_isPerUserAndReportsCorrelatedErrorWithoutDisconnecting() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
        UUID firstId = UUID.randomUUID();
        UUID secondId = UUID.randomUUID();
        UUID rejectedId = UUID.randomUUID();
        Message<?> first = sendMessage("/app/conversations/" + conversationId + "/messages", userId, firstId);
        Message<?> second = sendMessage("/app/conversations/" + conversationId + "/messages", userId, secondId);
        Message<?> rejected = sendMessage("/app/conversations/" + conversationId + "/messages", userId, rejectedId);

        assertThat(interceptor.preSend(first, channel)).isSameAs(first);
        assertThat(interceptor.preSend(second, channel)).isSameAs(second);
        assertThat(interceptor.preSend(rejected, channel)).isNull();
        verify(messaging).convertAndSendToUser(userId.toString(), "/queue/errors",
                new WsErrorResponse("RATE_LIMITED", rejectedId));
        // A reconnect and a new subscription do not reset the shared user bucket.
        StompHeaderAccessor reconnectAccessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        reconnectAccessor.setNativeHeader("Authorization", "Bearer good-token");
        when(jwtService.parseAccessTokenClaims("good-token"))
                .thenReturn(new JwtService.AccessTokenClaims(userId, Instant.now()));
        when(userRepository.existsById(userId)).thenReturn(true);
        when(userRepository.findAuthValidityById(userId))
                .thenReturn(Optional.of(new UserAuthValidity(userId, null)));
        assertThat(interceptor.preSend(message(reconnectAccessor), channel)).isNotNull();
        assertThat(interceptor.preSend(subscribeMessage("/user/queue/inbox", true), channel)).isNotNull();
        assertThat(interceptor.preSend(sendMessage(
                "/app/conversations/" + conversationId + "/messages", userId, UUID.randomUUID()), channel))
                .isNull();

        UUID otherUser = UUID.randomUUID();
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, otherUser))
                .thenReturn(true);
        Message<?> otherUsersFirst = sendMessage(
                "/app/conversations/" + conversationId + "/messages", otherUser, UUID.randomUUID());
        assertThat(interceptor.preSend(otherUsersFirst, channel)).isSameAs(otherUsersFirst);
    }

    @Test
    public void send_typingRateLimitIsSeparateAndCannotCreateMessageTraffic() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);

        for (int i = 0; i < 3; i++) {
            Message<?> typing = sendMessage("/app/conversations/" + conversationId + "/typing", userId,
                    UUID.randomUUID());
            assertThat(interceptor.preSend(typing, channel)).isSameAs(typing);
        }
        Message<?> excessTyping = sendMessage(
                "/app/conversations/" + conversationId + "/typing", userId, UUID.randomUUID());
        assertThat(interceptor.preSend(excessTyping, channel)).isNull();
        verify(messaging).convertAndSendToUser(userId.toString(), "/queue/errors",
                new WsErrorResponse("RATE_LIMITED", null));

        Message<?> chatMessage = sendMessage("/app/conversations/" + conversationId + "/messages",
                userId, UUID.randomUUID());
        assertThat(interceptor.preSend(chatMessage, channel)).isSameAs(chatMessage);
    }

    @Test
    public void restAndStompShareTheSameSendAndAckBuckets() {
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);
        RateLimitService sharedLimits = new RateLimitService();
        StompAuthChannelInterceptor stomp = new StompAuthChannelInterceptor(
                jwtService, userRepository, memberRepository, sharedLimits, messaging,
                new ObjectMapper(), 2, 60, 3, 10, 2, 60);
        MessageRateLimitInterceptor rest = new MessageRateLimitInterceptor(
                sharedLimits, 2, 60, 30, 60, 60, 60, 30, 2, 60, 10, 30, 10);
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        new JwtPrincipal(userId), "", List.of()));
        try {
            // Send budget is 2. One REST send + one STOMP send exhaust it; a
            // third send on EITHER transport is refused (old code kept two
            // independent buckets and allowed four in total).
            assertThat(rest.preHandle(
                    restRequest("POST", "/api/v1/conversations/" + conversationId + "/messages"),
                    new MockHttpServletResponse(), new Object())).isTrue();
            Message<?> stompSend = sendMessage(
                    "/app/conversations/" + conversationId + "/messages", userId, UUID.randomUUID());
            assertThat(stomp.preSend(stompSend, channel)).isSameAs(stompSend);

            ApiException restSendLimited = catchThrowableOfType(ApiException.class,
                    () -> rest.preHandle(
                            restRequest("POST",
                                    "/api/v1/conversations/" + conversationId + "/messages"),
                            new MockHttpServletResponse(), new Object()));
            assertThat(restSendLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
            UUID rejectedSendId = UUID.randomUUID();
            assertThat(stomp.preSend(sendMessage(
                    "/app/conversations/" + conversationId + "/messages", userId, rejectedSendId),
                    channel)).isNull();
            verify(messaging).convertAndSendToUser(userId.toString(), "/queue/errors",
                    new WsErrorResponse("RATE_LIMITED", rejectedSendId));

            // Ack budget is 2. A STOMP ack + a REST ack exhaust it; both the
            // next STOMP ack and the next REST ack are refused.
            Message<?> stompAck = sendAckMessage("/app/chat.read.ack", userId, conversationId);
            assertThat(stomp.preSend(stompAck, channel)).isSameAs(stompAck);
            assertThat(rest.preHandle(
                    restRequest("POST", "/api/v1/conversations/" + conversationId + "/read"),
                    new MockHttpServletResponse(), new Object())).isTrue();

            assertThat(stomp.preSend(sendAckMessage(
                    "/app/chat.delivery.ack", userId, conversationId), channel)).isNull();
            verify(messaging).convertAndSendToUser(userId.toString(), "/queue/errors",
                    new WsErrorResponse("RATE_LIMITED", null));
            ApiException restAckLimited = catchThrowableOfType(ApiException.class,
                    () -> rest.preHandle(
                            restRequest("POST",
                                    "/api/v1/conversations/" + conversationId + "/delivered"),
                            new MockHttpServletResponse(), new Object()));
            assertThat(restAckLimited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private MockHttpServletRequest restRequest(String method, String path) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.setRequestURI(path);
        return request;
    }

    @Test
    public void stompCommandWithoutCredentialsIsRejectedAndClosesTheSocket() throws Exception {
        UserRepository users = mock(UserRepository.class);
        StompSessionRegistry registry = new StompSessionRegistry(users);
        WebSocketSession socket = mock(WebSocketSession.class);
        when(socket.getId()).thenReturn("ws-1");
        when(socket.isOpen()).thenReturn(true);
        WebSocketHandlerDecorator handler = (WebSocketHandlerDecorator) registry.decorate(mock(WebSocketHandler.class));
        handler.afterConnectionEstablished(socket);

        StompAuthChannelInterceptor gated = new StompAuthChannelInterceptor(
                jwtService, userRepository, memberRepository, rateLimitService, messaging,
                new ObjectMapper(), 2, 60, 3, 10, 3, 10, registry);
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.STOMP);
        accessor.setSessionId("ws-1");

        assertThat(gated.preSend(message(accessor), channel)).isNull();
        verify(socket).close(CloseStatus.POLICY_VIOLATION);
    }

    @Test
    public void conversationScopedStompDestinationsApplyTheSameMembershipMatrix() {
        UUID directConversationId = UUID.randomUUID();
        UUID unknownConversationId = UUID.randomUUID();
        UUID removedUser = UUID.randomUUID();
        when(memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId))
                .thenReturn(true);

        // Current member: every conversation-scoped destination is admitted.
        assertThat(interceptor.preSend(
                subscribeMessage("/topic/conversations." + conversationId, true), channel))
                .isNotNull();
        for (String action : List.of("messages", "typing", "read", "delivered")) {
            Message<?> send = sendMessage(
                    "/app/conversations/" + conversationId + "/" + action, true);
            assertThat(interceptor.preSend(send, channel))
                    .as("member SEND /app/conversations/{id}/%s", action).isNotNull();
        }
        // The read and delivered SEND frames already consumed two of the three
        // ack slots; clear the shared bucket so the two payload-scoped ACK
        // routes are probed on the same admission contract.
        rateLimitService.reset();
        assertThat(interceptor.preSend(
                sendAckMessage("/app/chat.delivery.ack", userId, conversationId), channel))
                .isNotNull();
        assertThat(interceptor.preSend(
                sendAckMessage("/app/chat.read.ack", userId, conversationId), channel))
                .isNotNull();
        assertThat(interceptor.preSend(
                sendMessage("/app/calls/" + conversationId + "/signal", true), channel))
                .isNotNull();

        // The interceptor never loads the conversation type: a DIRECT
        // membership passes the same gate as a GROUP one.
        when(memberRepository.existsByConversation_IdAndUser_Id(directConversationId, userId))
                .thenReturn(true);
        assertThat(interceptor.preSend(
                subscribeMessage("/topic/conversations." + directConversationId, true), channel))
                .as("DIRECT conversation topic membership").isNotNull();
        Message<?> directTyping = sendMessage(
                "/app/conversations/" + directConversationId + "/typing", true);
        assertThat(interceptor.preSend(directTyping, channel))
                .as("DIRECT conversation SEND membership").isNotNull();

        // Unknown conversation and removed member: both look like a missing
        // membership row, so every destination of the same shape is denied.
        assertConversationSurfaceDenied(unknownConversationId, userId);
        assertConversationSurfaceDenied(conversationId, removedUser);

        // Unauthenticated caller: the send channel drops the frame before any
        // principal exists.
        for (String action : List.of("messages", "typing", "read", "delivered")) {
            Message<?> send = sendMessage(
                    "/app/conversations/" + conversationId + "/" + action, false);
            assertThat(interceptor.preSend(send, channel))
                    .as("anonymous SEND /app/conversations/{id}/%s", action).isNull();
        }
        assertThat(interceptor.preSend(
                sendMessage("/app/calls/" + conversationId + "/signal", false), channel)).isNull();

        // These denials are silent drops, not STOMP error frames.
        verifyNoInteractions(messaging);

        // The call-signal branch is the one exception: it reports NOT_MEMBER on
        // the caller's own error queue for both an unknown conversation and a
        // removed member.
        assertThat(interceptor.preSend(
                sendMessage("/app/calls/" + unknownConversationId + "/signal", userId, UUID.randomUUID()), channel))
                .isNull();
        assertThat(interceptor.preSend(
                sendMessage("/app/calls/" + conversationId + "/signal", removedUser, UUID.randomUUID()), channel))
                .isNull();
        verify(messaging).convertAndSendToUser(userId.toString(), "/queue/errors",
                new WsErrorResponse("NOT_MEMBER", null));
        verify(messaging).convertAndSendToUser(removedUser.toString(), "/queue/errors",
                new WsErrorResponse("NOT_MEMBER", null));
    }

    private void assertConversationSurfaceDenied(UUID conversation, UUID principal) {
        Message<?> topic = subscribeMessage("/topic/conversations." + conversation, principal);
        assertThat(interceptor.preSend(topic, channel))
                .as("SUBSCRIBE denied for %s", conversation).isNull();
        for (String action : List.of("messages", "typing", "read", "delivered")) {
            Message<?> send = sendMessage(
                    "/app/conversations/" + conversation + "/" + action, principal,
                    UUID.randomUUID());
            assertThat(interceptor.preSend(send, channel))
                    .as("SEND /app/conversations/{id}/%s denied for %s", action, conversation)
                    .isNull();
        }
        assertThat(interceptor.preSend(
                sendAckMessage("/app/chat.delivery.ack", principal, conversation), channel))
                .as("delivery ACK denied for %s", conversation).isNull();
        assertThat(interceptor.preSend(
                sendAckMessage("/app/chat.read.ack", principal, conversation), channel))
                .as("read ACK denied for %s", conversation).isNull();
    }

    @Test
    public void disconnect_passesThrough() {
        Message<?> message = message(StompHeaderAccessor.create(StompCommand.DISCONNECT));

        assertThat(interceptor.preSend(message, channel)).isSameAs(message);
    }

    private record StompMatrixRoute(String kind, String destination, String policy) {
    }
}
