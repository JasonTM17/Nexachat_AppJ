package com.nexachat.ws.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.AccessTokenValidityCache;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.JwtService;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.user.model.UserAuthValidity;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageHandler;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.ws.config.StompAuthChannelInterceptor;
/**
 * B3-T2: Concurrency test verifying zero stale/revoked frames slip past the lock-free
 * AccessTokenValidityCache + write-epoch recheck when revocation commits concurrently.
 */
public class StompRevocationFenceConcurrencyTest {

    @Test
    public void concurrentRevocationWithEpochAdvanceBlocksInFlightOutboundFrameWithoutDbInsideReadLock()
            throws Exception {
        UUID actorId = UUID.randomUUID();
        Instant issuedAt = Instant.now().minusSeconds(30);
        Instant expiresAt = Instant.now().plusSeconds(300);

        UserRepository users = mock(UserRepository.class);
        AtomicReference<Instant> cutoff = new AtomicReference<>(null);
        AtomicBoolean readLockHeldDuringDbProbe = new AtomicBoolean(false);
        AtomicInteger dbProbes = new AtomicInteger();

        AccessTokenValidityCache validityCache = new AccessTokenValidityCache(
                new JwtProperties("test-secret", 900, 14), 60, Clock.systemUTC());
        StompRevocationFence fence = new StompRevocationFence(users, validityCache);

        // Pre-warm cache as an earlier frame already did.
        validityCache.put(actorId, new AccessTokenValidityCache.Validity(true, null));

        CountDownLatch dbProbeEntered = new CountDownLatch(1);
        CountDownLatch allowDbProbeFinish = new CountDownLatch(1);
        AtomicBoolean blockOnProbe = new AtomicBoolean(false);
        when(users.findAuthValidityById(actorId)).thenAnswer(inv -> {
            int probe = dbProbes.incrementAndGet();
            Instant c = cutoff.get();
            if (probe == 1 && blockOnProbe.get()) {
                readLockHeldDuringDbProbe.set(fence.readLockCount(actorId) > 0);
                dbProbeEntered.countDown();
                if (!allowDbProbeFinish.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to resume probe");
                }
            }
            return Optional.of(new UserAuthValidity(actorId, c));
        });

        StompAuthChannelInterceptor interceptor = new StompAuthChannelInterceptor(
                mock(JwtService.class),
                users,
                mock(ConversationMemberRepository.class),
                new RateLimitService(),
                mock(SimpMessagingTemplate.class),
                new ObjectMapper(),
                30, 10, 60, 10, 120, 10,
                null,
                fence,
                validityCache);

        MessageChannel channel = mock(MessageChannel.class);
        MessageHandler handler = mock(MessageHandler.class);

        // 1. Steady-state warm outbound frame: 0 DB queries, admits cleanly.
        Message<?> frame = outboundFrame("s-1", actorId, issuedAt, expiresAt);
        Message<?> allowed = interceptor.beforeHandle(frame, channel, handler);
        assertThat(allowed).isNotNull();
        interceptor.afterMessageHandled(allowed, channel, handler, null);
        assertThat(dbProbes.get()).isZero();
        assertThat(readLockHeldDuringDbProbe.get()).isFalse();

        // 2. Concurrent revocation transaction acquires write fence, commits cutoff >= issuedAt,
        // and releases write fence while an uncached reader pauses after its outside-lock DB probe.
        validityCache.evict(actorId);
        blockOnProbe.set(true);
        AtomicReference<Message<?>> readerResult = new AtomicReference<>();
        Thread readerThread = new Thread(() -> {
            readerResult.set(interceptor.beforeHandle(outboundFrame("s-2", actorId, issuedAt, expiresAt),
                    channel, handler));
        }, "stomp-revocation-concurrency-reader");
        readerThread.start();
        assertThat(dbProbeEntered.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(readLockHeldDuringDbProbe.get()).isFalse();

        TransactionSynchronizationManager.initSynchronization();
        try {
            fence.holdWriteUntilTransactionCompletion(actorId);
            // Commit cutoff >= issuedAt and fire completion hook before releasing write lock.
            cutoff.set(issuedAt.plusSeconds(1));
            TransactionSynchronizationManager.getSynchronizations().forEach(
                    s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
            allowDbProbeFinish.countDown();
            readerThread.join(TimeUnit.SECONDS.toMillis(5));
        }

        // Because revocation committed + evicted cache under write lock + advanced epoch,
        // the competing reader sees the invalid cutoff and drops the frame!
        assertThat(readerResult.get()).isNull();
        assertThat(dbProbes.get()).isGreaterThanOrEqualTo(2);
    }

    private static Message<?> outboundFrame(String sessionId, UUID actorId, Instant issuedAt, Instant expiresAt) {
        SimpMessageHeaderAccessor accessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        accessor.setSessionId(sessionId);
        accessor.setDestination("/topic/conversations." + UUID.randomUUID());
        return MessageBuilder.fromMessage(MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders()))
                .setHeader("nexachat.internal.revocation.actor", actorId.toString())
                .setHeader("nexachat.internal.revocation.issuedAt", issuedAt.toString())
                .setHeader("nexachat.internal.revocation.expiresAt", expiresAt.toString())
                .build();
    }
}
