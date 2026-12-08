package com.nexachat.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.Conversation;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.user.UserBlockRepository;
import com.nexachat.user.UserRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

class LiveLocationServiceTest {

    private final UUID convId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();
    private final Instant t0 = Instant.parse("2026-12-08T00:00:00Z");

    private MutableClock clock;
    private ConversationRepository conversations;
    private ConversationMemberRepository members;
    private UserBlockRepository blocks;
    private UserRepository users;
    private SimpMessagingTemplate messaging;
    private LiveLocationRegistry registry;
    private LiveLocationService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock(t0);
        conversations = mock(ConversationRepository.class);
        members = mock(ConversationMemberRepository.class);
        blocks = mock(UserBlockRepository.class);
        users = mock(UserRepository.class);
        messaging = mock(SimpMessagingTemplate.class);
        registry = new LiveLocationRegistry();
        when(members.existsByConversation_IdAndUser_Id(convId, userId)).thenReturn(true);
        when(members.findOtherMemberIds(convId, userId)).thenReturn(List.of(peer));
        when(blocks.existsByBlocker_IdAndBlocked_Id(userId, peer)).thenReturn(false);
        when(users.findAuthValidityById(any())).thenReturn(Optional.empty());
        Conversation base = conversation(false, null);
        when(conversations.findById(convId)).thenReturn(Optional.of(base));
        service = new LiveLocationService(registry, conversations, members, blocks, users, messaging,
                new LiveLocationProperties(true, 3000, 3), clock);
    }

    private Conversation conversation(boolean e2ee, Integer disappearingSeconds) {
        Conversation c = mock(Conversation.class);
        when(c.isE2eeEnabled()).thenReturn(e2ee);
        when(c.getType()).thenReturn(Conversation.Type.DIRECT);
        when(c.getDisappearingSeconds()).thenReturn(disappearingSeconds);
        return c;
    }

    @Test
    void startRegistersAndBroadcastsActive() {
        var payload = service.start(userId, convId, 900, 21.0278, 105.8342);
        assertThat(payload.status()).isEqualTo("ACTIVE");
        assertThat(payload.userId()).isEqualTo(userId);
        assertThat(registry.get(payload.sessionId())).isNotNull();
        verify(messaging, times(1)).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    void disabledRejects() {
        LiveLocationService off = new LiveLocationService(registry, conversations, members, blocks, users, messaging,
                new LiveLocationProperties(false, 3000, 3), clock);
        assertThatThrownBy(() -> off.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void e2eeConversationRejectsStart() {
        Conversation e2ee = conversation(true, null);
        when(conversations.findById(convId)).thenReturn(Optional.of(e2ee));
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(messaging, never()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    void callerBlockedPeerRejectsStart() {
        when(blocks.existsByBlocker_IdAndBlocked_Id(userId, peer)).thenReturn(true);
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.BLOCKED);
    }

    @Test
    void nonMemberRejected() {
        when(members.existsByConversation_IdAndUser_Id(convId, userId)).thenReturn(false);
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
    }

    @Test
    void badDurationAndCoordsRejected() {
        assertThatThrownBy(() -> service.start(userId, convId, 1234, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.start(userId, convId, 900, 91, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void secondStartSameConversationRejected() {
        service.start(userId, convId, 900, 1, 1);
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void updateThrottledThenSucceedsAfterInterval() {
        var started = service.start(userId, convId, 900, 1, 1);
        assertThatThrownBy(() -> service.update(userId, started.sessionId(), 2, 2))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        clock.advance(java.time.Duration.ofSeconds(4));
        var updated = service.update(userId, started.sessionId(), 2, 2);
        assertThat(updated.lat()).isEqualTo(2);
        verify(messaging, atLeastOnce()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    void updateByNonOwnerRejected() {
        var started = service.start(userId, convId, 900, 1, 1);
        clock.advance(java.time.Duration.ofSeconds(4));
        assertThatThrownBy(() -> service.update(UUID.randomUUID(), started.sessionId(), 2, 2))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void stopRemovesAndBroadcasts() {
        var started = service.start(userId, convId, 900, 1, 1);
        service.stop(userId, started.sessionId());
        assertThat(registry.get(started.sessionId())).isNull();
        service.stop(userId, started.sessionId()); // unknown → no-op
    }

    @Test
    void sweepEndsExpiredSessions() {
        service.start(userId, convId, 900, 1, 1);
        clock.advance(java.time.Duration.ofSeconds(901));
        int ended = service.expireSweep(Instant.now(clock));
        assertThat(ended).isEqualTo(1);
        assertThat(registry.activeCountForUser(userId)).isZero();
    }

    @Test
    void ttlClampedToDisappearingSeconds() {
        Conversation disappearing = conversation(false, 120);
        when(conversations.findById(convId)).thenReturn(Optional.of(disappearing));
        var started = service.start(userId, convId, 900, 1, 1);
        // TTL clamped to 120s: expiring at +121 must sweep it.
        clock.advance(java.time.Duration.ofSeconds(121));
        assertThat(service.expireSweep(Instant.now(clock))).isEqualTo(1);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;
        MutableClock(Instant start) { this.instant = start; }
        void advance(java.time.Duration d) { this.instant = this.instant.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
}
