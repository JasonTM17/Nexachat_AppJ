package com.nexachat.location.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.e2ee.event.ConversationE2eeEnabledEvent;
import com.nexachat.user.model.UserAuthValidity;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.model.EventEnvelope;
import com.nexachat.ws.model.WsEventType;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import com.nexachat.location.config.LiveLocationProperties;
import com.nexachat.location.dto.LiveLocationPayload;
public class LiveLocationServiceTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID convId = UUID.randomUUID();
    private final UUID peer = UUID.randomUUID();
    private final Instant t0 = Instant.parse("2026-12-08T00:00:00Z");

    private MutableClock clock;
    private ConversationRepository conversations;
    private ConversationMemberRepository members;
    private UserBlockRepository blocks;
    private UserRepository users;
    private SimpMessagingTemplate messaging;
    private RateLimitService rateLimit;
    private LiveLocationRegistry registry;
    private LiveLocationService service;

    @BeforeEach
    public void setUp() {
        clock = new MutableClock(t0);
        conversations = mock(ConversationRepository.class);
        members = mock(ConversationMemberRepository.class);
        blocks = mock(UserBlockRepository.class);
        users = mock(UserRepository.class);
        messaging = mock(SimpMessagingTemplate.class);
        rateLimit = mock(RateLimitService.class);
        registry = new LiveLocationRegistry();
        when(rateLimit.tryConsume(anyString(), anyLong(), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        when(members.existsByConversation_IdAndUser_Id(any(), eq(userId))).thenReturn(true);
        when(members.findOtherMemberIds(any(), eq(userId))).thenReturn(List.of(peer));
        when(blocks.existsByBlocker_IdAndBlocked_Id(eq(userId), any())).thenReturn(false);
        when(users.findAuthValidityById(any())).thenReturn(Optional.empty());
        Conversation defaultConv = conversation(Conversation.Type.DIRECT, false, null);
        when(conversations.findById(any())).thenReturn(Optional.of(defaultConv));
        service = newService(true, 3000, 3, 10);
    }

    private LiveLocationService newService(boolean enabled, long minInterval, int maxPerUser, long startRate) {
        return new LiveLocationService(registry, conversations, members, blocks, users, messaging, rateLimit,
                new LiveLocationProperties(enabled, minInterval, maxPerUser, startRate), clock);
    }

    private Conversation conversation(Conversation.Type type, boolean e2ee, Integer disappearingSeconds) {
        Conversation c = mock(Conversation.class);
        when(c.getType()).thenReturn(type);
        when(c.isE2eeEnabled()).thenReturn(e2ee);
        when(c.getDisappearingSeconds()).thenReturn(disappearingSeconds);
        return c;
    }

    @Test
    public void startRegistersAndBroadcastsActive() {
        var payload = service.start(userId, convId, 900, 21.0278, 105.8342);
        assertThat(payload.status()).isEqualTo("ACTIVE");
        assertThat(registry.get(payload.sessionId())).isNotNull();
        verify(messaging, times(1)).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    public void disabledRejects() {
        LiveLocationService off = newService(false, 3000, 3, 10);
        assertThatThrownBy(() -> off.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void startIsRateLimited() {
        when(rateLimit.tryConsume(anyString(), anyLong(), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(false, 30));
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
    }

    @Test
    public void e2eeConversationRejectsStart() {
        Conversation e2ee = conversation(Conversation.Type.DIRECT, true, null);
        when(conversations.findById(convId)).thenReturn(Optional.of(e2ee));
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(messaging, never()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    public void startRechecksE2eeAfterReservingAndDropsOnlyItsSessionWhenActivationWonTheRace() {
        Conversation open = conversation(Conversation.Type.DIRECT, false, null);
        Conversation encrypted = conversation(Conversation.Type.DIRECT, true, null);
        LiveLocationRegistry spyRegistry = spy(new LiveLocationRegistry());
        LiveLocationService racing = new LiveLocationService(spyRegistry, conversations, members, blocks,
                users, messaging, rateLimit,
                new LiveLocationProperties(true, 3000, 3, 10), clock);

        // Someone else's session in the same conversation must not be touched
        // by this caller's failed start.
        UUID otherSharer = UUID.randomUUID();
        when(members.existsByConversation_IdAndUser_Id(convId, otherSharer)).thenReturn(true);
        when(conversations.findById(convId)).thenReturn(Optional.of(open));
        var existing = racing.start(otherSharer, convId, 900, 2, 2);

        // The switch commits between this caller's pre-reservation read and
        // the authoritative read after the reservation (its AFTER_COMMIT purge
        // already ran before the reservation).
        when(conversations.findById(convId)).thenReturn(
                Optional.of(open), Optional.of(encrypted));

        assertThatThrownBy(() -> racing.start(userId, convId, 900, 1, 1))
                .isInstanceOf(ApiException.class)
                .hasMessage("Live location is not available in encrypted conversations")
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        ArgumentCaptor<LiveLocationRegistry.LiveSession> reservations =
                ArgumentCaptor.forClass(LiveLocationRegistry.LiveSession.class);
        verify(spyRegistry, times(2)).reserveIfAllowed(reservations.capture(), eq(3));
        verify(spyRegistry).removeIfSame(reservations.getAllValues().get(1));

        assertThat(spyRegistry.get(existing.sessionId())).isNotNull();
        assertThat(spyRegistry.snapshot()).hasSize(1);
        verify(messaging, times(1)).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    public void startDropsItsReservationWhenTheConversationDisappearsBeforeTheRecheck() {
        Conversation open = conversation(Conversation.Type.DIRECT, false, null);
        when(conversations.findById(convId)).thenReturn(Optional.of(open), Optional.empty());

        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.CONVERSATION_NOT_FOUND);

        assertThat(registry.snapshot()).isEmpty();
        verify(messaging, never()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    public void groupConversationAllowsStart() {
        Conversation group = conversation(Conversation.Type.GROUP, false, null);
        when(conversations.findById(convId)).thenReturn(Optional.of(group));
        var payload = service.start(userId, convId, 900, 1, 1);
        assertThat(payload.status()).isEqualTo("ACTIVE");
    }

    @Test
    public void callerBlockedPeerRejectsStart() {
        when(blocks.existsByBlocker_IdAndBlocked_Id(eq(userId), any())).thenReturn(true);
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.BLOCKED);
    }

    @Test
    public void suspendedAccountRejected() {
        UserAuthValidity validity = mock(UserAuthValidity.class);
        when(validity.suspended()).thenReturn(true);
        when(users.findAuthValidityById(userId)).thenReturn(Optional.of(validity));
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.ACCOUNT_SUSPENDED);
    }

    @Test
    public void nonMemberRejected() {
        when(members.existsByConversation_IdAndUser_Id(convId, userId)).thenReturn(false);
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
    }

    @Test
    public void badDurationAndCoordsRejected() {
        assertThatThrownBy(() -> service.start(userId, convId, 1234, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThatThrownBy(() -> service.start(userId, convId, 900, 91, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void secondStartSameConversationRejected() {
        service.start(userId, convId, 900, 1, 1);
        assertThatThrownBy(() -> service.start(userId, convId, 900, 1, 1))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void capLimitsConcurrentStartsAcrossConversations() {
        AtomicInteger ok = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            for (int i = 0; i < 8; i++) {
                final UUID c = UUID.randomUUID();
                pool.submit(() -> {
                    try {
                        service.start(userId, c, 900, 1, 1);
                        ok.incrementAndGet();
                    } catch (RuntimeException ignored) {
                    }
                });
            }
            pool.shutdown();
            pool.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        assertThat(ok.get()).isEqualTo(3);
        assertThat(registry.activeCountForUser(userId)).isEqualTo(3);
    }

    @Test
    public void updateThrottledThenSucceedsAfterInterval() {
        var started = service.start(userId, convId, 900, 1, 1);
        assertThatThrownBy(() -> service.update(userId, convId, started.sessionId(), 2, 2))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        clock.advance(Duration.ofSeconds(4));
        assertThat(service.update(userId, convId, started.sessionId(), 2, 2).lat()).isEqualTo(2);
    }

    @Test
    public void updateAcrossWrongConversationRejected() {
        var started = service.start(userId, convId, 900, 1, 1);
        clock.advance(Duration.ofSeconds(4));
        assertThatThrownBy(() -> service.update(userId, UUID.randomUUID(), started.sessionId(), 2, 2))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void updateStopsWhenConversationBecomesE2ee() {
        var started = service.start(userId, convId, 900, 1, 1);
        clock.advance(Duration.ofSeconds(4));
        Conversation e2ee = conversation(Conversation.Type.DIRECT, true, null);
        when(conversations.findById(convId)).thenReturn(Optional.of(e2ee));
        assertThatThrownBy(() -> service.update(userId, convId, started.sessionId(), 2, 2))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(registry.get(started.sessionId())).isNull();
    }

    @Test
    public void updateByNonOwnerRejected() {
        var started = service.start(userId, convId, 900, 1, 1);
        clock.advance(Duration.ofSeconds(4));
        UUID otherMember = UUID.randomUUID();
        when(members.existsByConversation_IdAndUser_Id(convId, otherMember)).thenReturn(true);
        assertThatThrownBy(() -> service.update(otherMember, convId, started.sessionId(), 2, 2))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    public void updateAndStopRefuseNonMembersBeforeTheSessionLookup() {
        var started = service.start(userId, convId, 900, 1, 1);
        UUID outsider = UUID.randomUUID();
        assertThatThrownBy(() -> service.update(outsider, convId, started.sessionId(), 2, 2))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        assertThatThrownBy(() -> service.stop(outsider, convId, started.sessionId()))
                .extracting(e -> ((ApiException) e).getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        assertThat(registry.get(started.sessionId())).isNotNull();
    }

    @Test
    public void stopRemovesAndBroadcasts() {
        var started = service.start(userId, convId, 900, 1, 1);
        service.stop(userId, convId, started.sessionId());
        assertThat(registry.get(started.sessionId())).isNull();
        service.stop(userId, convId, started.sessionId()); // unknown → no-op
    }

    @Test
    public void sweepEndsExpiredSessions() {
        service.start(userId, convId, 900, 1, 1);
        clock.advance(Duration.ofSeconds(901));
        assertThat(service.expireSweep(Instant.now(clock))).isEqualTo(1);
        assertThat(registry.activeCountForUser(userId)).isZero();
    }

    @Test
    public void disablingClearsSessions() {
        service.start(userId, convId, 900, 1, 1);
        newService(false, 3000, 3, 10).scheduledSweep();
        assertThat(registry.activeCountForUser(userId)).isZero();
    }

    @Test
    public void ttlClampedToDisappearingSeconds() {
        Conversation disappearing = conversation(Conversation.Type.DIRECT, false, 120);
        when(conversations.findById(convId)).thenReturn(Optional.of(disappearing));
        service.start(userId, convId, 900, 1, 1);
        clock.advance(Duration.ofSeconds(121));
        assertThat(service.expireSweep(Instant.now(clock))).isEqualTo(1);
    }

    @Test
    public void updateOnALostCasWithTheSessionGoneFailsValidationAndNeverBroadcastsActive() {
        CasLosingRegistry rigged = new CasLosingRegistry(true);
        LiveLocationService casService = new LiveLocationService(rigged, conversations, members, blocks,
                users, messaging, rateLimit,
                new LiveLocationProperties(true, 3000, 3, 10), clock);
        var started = casService.start(userId, convId, 900, 1, 1);
        clock.advance(Duration.ofSeconds(4));

        assertThatThrownBy(() -> casService.update(userId, convId, started.sessionId(), 2, 2))
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        // Only the start frame went out — the lost CAS must not broadcast "ACTIVE".
        verify(messaging, times(1)).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    public void updateOnALostCasWithTheSessionReplacedFailsRateLimited() {
        CasLosingRegistry rigged = new CasLosingRegistry(false);
        LiveLocationService casService = new LiveLocationService(rigged, conversations, members, blocks,
                users, messaging, rateLimit,
                new LiveLocationProperties(true, 3000, 3, 10), clock);
        var started = casService.start(userId, convId, 900, 1, 1);
        clock.advance(Duration.ofSeconds(4));

        assertThatThrownBy(() -> casService.update(userId, convId, started.sessionId(), 2, 2))
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(ApiErrorCode.RATE_LIMITED);

        verify(messaging, times(1)).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    public void membershipRemovalStopsTheRemovedMembersSessionAndBroadcastsStopped() {
        var started = service.start(userId, convId, 900, 1, 1);

        service.onMembershipChanged(
                new com.nexachat.conversation.event.ConversationMembershipChangedEvent(convId, List.of(userId)));

        assertThat(registry.get(started.sessionId())).isNull();
        org.mockito.ArgumentCaptor<Object> frames = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(messaging, times(2)).convertAndSend(anyString(), frames.capture());
        Object last = frames.getAllValues().get(1);
        assertThat(last).isInstanceOf(com.nexachat.ws.model.EventEnvelope.class);
        var envelope = (com.nexachat.ws.model.EventEnvelope) last;
        assertThat(envelope.payload()).isInstanceOf(LiveLocationPayload.class);
        assertThat(((LiveLocationPayload) envelope.payload()).status()).isEqualTo("STOPPED");
    }

    @Test
    public void membershipRemovalOfAnotherUserKeepsMySession() {
        var started = service.start(userId, convId, 900, 1, 1);

        service.onMembershipChanged(
                new com.nexachat.conversation.event.ConversationMembershipChangedEvent(convId, List.of(peer)));

        assertThat(registry.get(started.sessionId())).isNotNull();
    }

    @Test
    public void conversationDeletionStopsEverySessionInIt() {
        var started = service.start(userId, convId, 900, 1, 1);

        service.onConversationDeleted(convId);

        assertThat(registry.get(started.sessionId())).isNull();
        verify(messaging, times(2)).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    public void accountDeletionStopsEveryActiveSessionForThatUser() {
        UUID otherConvId = UUID.randomUUID();
        var s1 = service.start(userId, convId, 900, 1, 1);
        var s2 = service.start(userId, otherConvId, 900, 2, 2);

        service.onAccountDeleted(new com.nexachat.user.event.UserAccountDeletedEvent(
                userId, List.of(), List.of(), List.of(), List.of()));

        assertThat(registry.get(s1.sessionId())).isNull();
        assertThat(registry.get(s2.sessionId())).isNull();
        verify(messaging, times(4)).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    public void onAccountSuspendedStopsAllUserSessionsAndBroadcastsStopped() {
        var s1 = service.start(userId, convId, 900, 1, 1);
        UUID conv2 = UUID.randomUUID();
        Conversation secondConv = conversation(Conversation.Type.GROUP, false, null);
        when(conversations.findById(conv2)).thenReturn(Optional.of(secondConv));
        when(members.existsByConversation_IdAndUser_Id(conv2, userId)).thenReturn(true);
        var s2 = service.start(userId, conv2, 900, 2, 2);

        service.onAccountSuspended(new com.nexachat.admin.event.UserAccountSuspendedEvent(userId));

        assertThat(registry.get(s1.sessionId())).isNull();
        assertThat(registry.get(s2.sessionId())).isNull();
        verify(messaging, times(4)).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    public void e2eeActivationStopsEverySessionInTheConversationAndBroadcastsStopped() {
        var mine = service.start(userId, convId, 900, 1, 1);
        UUID otherSharer = UUID.randomUUID();
        when(members.existsByConversation_IdAndUser_Id(convId, otherSharer)).thenReturn(true);
        var theirs = service.start(otherSharer, convId, 900, 2, 2);
        UUID otherConvId = UUID.randomUUID();
        Conversation otherConv = conversation(Conversation.Type.DIRECT, false, null);
        when(conversations.findById(otherConvId)).thenReturn(Optional.of(otherConv));
        when(members.existsByConversation_IdAndUser_Id(otherConvId, userId)).thenReturn(true);
        var unrelated = service.start(userId, otherConvId, 900, 3, 3);

        service.onConversationE2eeEnabled(new ConversationE2eeEnabledEvent(convId));

        assertThat(registry.get(mine.sessionId())).isNull();
        assertThat(registry.get(theirs.sessionId())).isNull();
        assertThat(registry.get(unrelated.sessionId())).isNotNull();

        ArgumentCaptor<Object> frames = ArgumentCaptor.forClass(Object.class);
        verify(messaging, times(5)).convertAndSend(anyString(), frames.capture());
        List<Object> terminal = frames.getAllValues().subList(3, 5);
        for (Object frame : terminal) {
            EventEnvelope envelope = (EventEnvelope) frame;
            assertThat(envelope.eventType()).isEqualTo(WsEventType.LOCATION_LIVE_UPDATED);
            assertThat(envelope.conversationId()).isEqualTo(convId);
            LiveLocationPayload payload = (LiveLocationPayload) envelope.payload();
            assertThat(payload.status()).isEqualTo("STOPPED");
            assertThat(payload.sessionId()).isIn(mine.sessionId(), theirs.sessionId());
        }
    }

    @Test
    public void e2eeEnabledHandlerRunsAfterCommitOnly() throws Exception {
        Method method = LiveLocationService.class.getMethod(
                "onConversationE2eeEnabled", ConversationE2eeEnabledEvent.class);
        TransactionalEventListener annotation = method.getAnnotation(TransactionalEventListener.class);

        assertThat(annotation).isNotNull();
        assertThat(annotation.phase()).isEqualTo(TransactionPhase.AFTER_COMMIT);
        assertThat(annotation.fallbackExecution()).isFalse();
    }

    /** Registry whose CAS always loses, optionally simulating the session vanishing. */
    private static final class CasLosingRegistry extends LiveLocationRegistry {
        private final boolean vanish;
        private LiveSession current;

        private CasLosingRegistry(boolean vanish) {
            this.vanish = vanish;
        }

        @Override
        public LiveSession get(UUID id) {
            return current;
        }

        @Override
        public boolean putFor(LiveSession next, LiveSession expected) {
            if (vanish) {
                current = null;
            }
            return false;
        }

        @Override
        public synchronized boolean reserveIfAllowed(LiveSession session, int maxPerUser) {
            this.current = session;
            return super.reserveIfAllowed(session, maxPerUser);
        }
    }

    @Test
    public void nullSessionIdIsRejectedWithValidationFailedNeverNpe() {
        assertThatThrownBy(() -> service.update(userId, convId, null, 21.0, 105.8))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> service.stop(userId, convId, null))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED));
    }

    private static final class MutableClock extends Clock {
        private Instant instant;
        public MutableClock(Instant start) { this.instant = start; }
        public void advance(Duration d) { this.instant = this.instant.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }
}
