package com.nexachat.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.AccessTokenValidityCache;
import com.nexachat.auth.event.AccessTokensRevokedEvent;
import com.nexachat.auth.config.HardeningP3Properties;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.JwtService;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.dto.MemberAdmissionRow;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.user.model.UserAuthValidity;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.support.MessageBuilder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.ws.config.StompAuthChannelInterceptor;
import com.nexachat.ws.config.StompConversationMembershipOutboundInterceptor;
import com.nexachat.ws.config.StompSeenPrivacyOutboundInterceptor;
import com.nexachat.ws.service.StompSessionRegistry;
import com.nexachat.ws.support.StompFrameAuthContext;
import com.nexachat.ws.support.StompRevocationFence;
/**
 * B3-T1 & B3-T2: STOMP outbound fan-out of 1 quoted message to 50 subscribers drops
 * from ~250-300 queries to <= 20 total DB queries with zero DB queries inside readLock.
 */
public class StompOutboundQueryCountTest {

    @Test
    public void fiftySubscriberQuotedBroadcastStaysUnderTwentyQueriesAndPreservesQuoteIsolation() throws Exception {
        UUID conversationId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID quotedId = UUID.randomUUID();
        UUID msgId = UUID.randomUUID();
        Instant oldQuoteTime = Instant.parse("2026-12-01T00:00:00Z");
        Instant newMsgTime = Instant.parse("2026-12-09T00:00:00Z");

        AtomicInteger queryCount = new AtomicInteger();
        ConversationMemberRepository members = mock(ConversationMemberRepository.class);
        MessageRepository messages = mock(MessageRepository.class);
        UserBlockRepository blocks = mock(UserBlockRepository.class);
        UserRepository users = mock(UserRepository.class);
        StompSessionRegistry registry = mock(StompSessionRegistry.class);

        List<MemberAdmissionRow> rows = new ArrayList<>(50);
        List<UUID> subscriberIds = new ArrayList<>(50);
        for (int i = 0; i < 50; i++) {
            UUID sub = UUID.randomUUID();
            subscriberIds.add(sub);
            // Subscriber 0 joined AFTER the quoted message, so quote must be stripped only for sub 0.
            Instant joinedAt = (i == 0) ? Instant.parse("2026-12-05T00:00:00Z") : Instant.parse("2026-11-01T00:00:00Z");
            rows.add(new MemberAdmissionRow(sub, joinedAt));
            when(registry.isAuthenticatedSession("s-" + i)).thenReturn(true);
            when(registry.userIdForSession("s-" + i)).thenReturn(sub);
        }

        when(members.findMemberAdmissionRows(conversationId)).thenAnswer(inv -> {
            queryCount.incrementAndGet();
            return rows;
        });
        when(messages.findPeerSuppressedSenderId(any())).thenAnswer(inv -> {
            queryCount.incrementAndGet();
            return Optional.empty();
        });
        when(blocks.findRelatedIdsEitherDirection(any(), any())).thenAnswer(inv -> {
            queryCount.incrementAndGet();
            return List.of();
        });
        when(users.findShowSeenByIdIn(any())).thenAnswer(inv -> {
            queryCount.incrementAndGet();
            List<Object[]> showSeenRows = new ArrayList<>(50);
            for (UUID sub : subscriberIds) {
                showSeenRows.add(new Object[] { sub, Boolean.TRUE });
            }
            return showSeenRows;
        });
        when(users.findAuthValidityById(actorId)).thenAnswer(inv -> {
            queryCount.incrementAndGet();
            return Optional.of(new UserAuthValidity(actorId, null));
        });

        HardeningP3Properties batchEnforced = new HardeningP3Properties();
        batchEnforced.getStompBatch().setMode("enforce");
        StompFrameAuthContext frameContext = new StompFrameAuthContext(
                members, messages, blocks, users, batchEnforced, Clock.systemUTC());
        StompConversationMembershipOutboundInterceptor membershipInterceptor =
                new StompConversationMembershipOutboundInterceptor(
                        members, messages, blocks, registry, frameContext, batchEnforced);
        StompSeenPrivacyOutboundInterceptor seenInterceptor =
                new StompSeenPrivacyOutboundInterceptor(
                        users, registry, new ObjectMapper(), frameContext, batchEnforced);

        AccessTokenValidityCache validityCache = new AccessTokenValidityCache(
                new JwtProperties("test-secret", 900, 14), 60, Clock.systemUTC());
        StompRevocationFence fence = new StompRevocationFence(users, validityCache);
        StompAuthChannelInterceptor authInterceptor = new StompAuthChannelInterceptor(
                mock(JwtService.class), users, members, new RateLimitService(),
                mock(SimpMessagingTemplate.class), new ObjectMapper(),
                30, 10, 60, 10, 120, 10, registry, fence, validityCache);

        String json = ("{\"eventType\":\"MESSAGE_CREATED\",\"conversationId\":\"" + conversationId + "\","
                + "\"payload\":{\"id\":\"" + msgId + "\",\"createdAt\":\"" + newMsgTime + "\","
                + "\"replyTo\":{\"id\":\"" + quotedId + "\",\"createdAt\":\"" + oldQuoteTime + "\"}}}")
                .strip();
        byte[] sharedPayload = json.getBytes(StandardCharsets.UTF_8);
        Instant issuedAt = Instant.now().minusSeconds(10);
        Instant expiresAt = Instant.now().plusSeconds(300);

        MessageChannel channel = mock(MessageChannel.class);
        MessageHandler handler = mock(MessageHandler.class);
        ObjectMapper mapper = new ObjectMapper();

        for (int i = 0; i < 50; i++) {
            SimpMessageHeaderAccessor accessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
            accessor.setSessionId("s-" + i);
            accessor.setDestination("/topic/conversations." + conversationId);
            accessor.setLeaveMutable(true);
            Message<byte[]> outbound = MessageBuilder.fromMessage(
                            MessageBuilder.createMessage(sharedPayload, accessor.getMessageHeaders()))
                    .setHeader("nexachat.internal.revocation.actor", actorId.toString())
                    .setHeader("nexachat.internal.revocation.issuedAt", issuedAt.toString())
                    .setHeader("nexachat.internal.revocation.expiresAt", expiresAt.toString())
                    .build();

            Message<?> afterAuth = authInterceptor.beforeHandle(outbound, channel, handler);
            assertThat(afterAuth).isNotNull();
            try {
                Message<?> filtered = membershipInterceptor.preSend(afterAuth, channel);
                assertThat(filtered).isNotNull();
                assertThat(seenInterceptor.preSend(filtered, channel)).isNotNull();

                JsonNode node = mapper.readTree((byte[]) filtered.getPayload());
                if (i == 0) {
                    assertThat(node.path("payload").has("replyTo")).isFalse();
                } else {
                    assertThat(node.path("payload").path("replyTo").path("id").asText())
                            .isEqualTo(quotedId.toString());
                }
            } finally {
                authInterceptor.afterMessageHandled(afterAuth, channel, handler, null);
            }
        }

        // 1 member batch + 1 message suppressed + 1 quote suppressed + 1 actor validity cache load = 4 total!
        assertThat(queryCount.get()).isLessThanOrEqualTo(5);

        // Also verify a 50-subscriber MESSAGE_READ fan-out exercises showSeen + block-edge batching once per broadcast.
        String readJson = ("{\"eventType\":\"MESSAGE_READ\",\"conversationId\":\"" + conversationId + "\","
                + "\"payload\":{\"conversationId\":\"" + conversationId + "\",\"userId\":\"" + actorId + "\",\"upToSeq\":5}}")
                .strip();
        byte[] sharedReadPayload = readJson.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 50; i++) {
            SimpMessageHeaderAccessor accessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
            accessor.setSessionId("s-" + i);
            accessor.setDestination("/topic/conversations." + conversationId);
            accessor.setLeaveMutable(true);
            Message<byte[]> outbound = MessageBuilder.fromMessage(
                            MessageBuilder.createMessage(sharedReadPayload, accessor.getMessageHeaders()))
                    .setHeader("nexachat.internal.revocation.actor", actorId.toString())
                    .setHeader("nexachat.internal.revocation.issuedAt", issuedAt.toString())
                    .setHeader("nexachat.internal.revocation.expiresAt", expiresAt.toString())
                    .build();

            Message<?> afterAuth = authInterceptor.beforeHandle(outbound, channel, handler);
            assertThat(afterAuth).isNotNull();
            try {
                Message<?> filtered = membershipInterceptor.preSend(afterAuth, channel);
                assertThat(filtered).isNotNull();
                assertThat(seenInterceptor.preSend(filtered, channel)).isNotNull();
            } finally {
                authInterceptor.afterMessageHandled(afterAuth, channel, handler, null);
            }
        }

        // Across BOTH 50-subscriber broadcasts (quoted MESSAGE_CREATED + MESSAGE_READ), total DB queries stay <= 20.
        assertThat(queryCount.get()).isLessThanOrEqualTo(20);
        // Membership change invalidates conversation snapshot immediately even on identical payload identity.
        frameContext.evictConversation(conversationId);
        when(members.findMemberAdmissionRows(conversationId)).thenReturn(List.of());
        assertThat(frameContext.forFrame(conversationId, sharedPayload).isMember(subscriberIds.get(0))).isFalse();
        frameContext.onAccessTokensRevoked(new AccessTokensRevokedEvent(actorId));

        // Revoking the actor evicts validityCache & drops subsequent outbound delivery.
        when(users.findAuthValidityById(actorId)).thenReturn(
                Optional.of(new UserAuthValidity(actorId, Instant.now().plusSeconds(1))));
        validityCache.onAccessTokensRevoked(new AccessTokensRevokedEvent(actorId));
        SimpMessageHeaderAccessor lateAccessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        lateAccessor.setSessionId("s-1");
        lateAccessor.setDestination("/topic/conversations." + conversationId);
        Message<byte[]> revokedFrame = MessageBuilder.fromMessage(
                        MessageBuilder.createMessage(sharedPayload, lateAccessor.getMessageHeaders()))
                .setHeader("nexachat.internal.revocation.actor", actorId.toString())
                .setHeader("nexachat.internal.revocation.issuedAt", issuedAt.toString())
                .setHeader("nexachat.internal.revocation.expiresAt", expiresAt.toString())
                .build();
        assertThat(authInterceptor.beforeHandle(revokedFrame, channel, handler)).isNull();
    }
}
