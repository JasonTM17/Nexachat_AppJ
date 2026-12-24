package com.nexachat.location.service;

import com.nexachat.admin.event.UserAccountSuspendedEvent;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.event.ConversationMembershipChangedEvent;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.e2ee.event.ConversationE2eeEnabledEvent;
import com.nexachat.user.event.UserAccountDeletedEvent;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.ws.model.EventEnvelope;
import com.nexachat.ws.model.WsEventType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import com.nexachat.location.config.LiveLocationProperties;
import com.nexachat.location.dto.LiveLocationPayload;
/**
 * Ephemeral live-location sessions: start/update/stop with membership, E2EE
 * rejection (live position cannot ride the TEXT-only encrypted path) re-checked
 * on every update and again after a start reserves its slot, a DIRECT
 * caller-blocked-peer refusal, atomic per-user and per-conversation caps, a
 * start rate limit, a minimum update interval, and a TTL clamped to the
 * disappearing timer. Frames reach each member only through the outbound
 * interceptor's LOCATION_LIVE_UPDATED block gate. State is in-memory; a sweep
 * ends expired sessions once, and disabling the feature clears them. A
 * false-&gt;true E2EE activation ends the conversation's sessions after commit.
 */
@Service
public class LiveLocationService {

    private static final Set<Long> ALLOWED_DURATIONS_SECONDS = Set.of(900L, 3600L, 28800L);
    private static final int MAX_TTL_SECONDS = 28800;

    private final LiveLocationRegistry registry;
    private final ConversationRepository conversations;
    private final ConversationMemberRepository memberRepository;
    private final UserBlockRepository blockRepository;
    private final UserRepository userRepository;
    private final org.springframework.messaging.simp.SimpMessagingTemplate messaging;
    private final RateLimitService rateLimit;
    private final LiveLocationProperties props;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public LiveLocationService(LiveLocationRegistry registry,
                               ConversationRepository conversations,
                               ConversationMemberRepository memberRepository,
                               UserBlockRepository blockRepository,
                               UserRepository userRepository,
                               org.springframework.messaging.simp.SimpMessagingTemplate messaging,
                               RateLimitService rateLimit,
                               LiveLocationProperties props) {
        this(registry, conversations, memberRepository, blockRepository, userRepository, messaging,
                rateLimit, props, Clock.systemUTC());
    }

    public LiveLocationService(LiveLocationRegistry registry,
                        ConversationRepository conversations,
                        ConversationMemberRepository memberRepository,
                        UserBlockRepository blockRepository,
                        UserRepository userRepository,
                        org.springframework.messaging.simp.SimpMessagingTemplate messaging,
                        RateLimitService rateLimit,
                        LiveLocationProperties props,
                        Clock clock) {
        this.registry = registry;
        this.conversations = conversations;
        this.memberRepository = memberRepository;
        this.blockRepository = blockRepository;
        this.userRepository = userRepository;
        this.messaging = messaging;
        this.rateLimit = rateLimit;
        this.props = props;
        this.clock = clock;
    }

    public LiveLocationPayload start(UUID userId, UUID conversationId, long durationSeconds, double lat, double lon) {
        if (!props.enabled()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live location is disabled");
        }
        RateLimitService.Consumption startBudget =
                rateLimit.tryConsume("loc-live:start|user:" + userId, props.startRatePerMinute(), Duration.ofMinutes(1));
        if (!startBudget.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many live sessions started");
        }
        Conversation conversation = conversations.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, userId);
        requireNotSuspended(userId);
        if (!Double.isFinite(lat) || Math.abs(lat) > 90 || !Double.isFinite(lon) || Math.abs(lon) > 180) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "coordinate out of range");
        }
        if (!ALLOWED_DURATIONS_SECONDS.contains(durationSeconds)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "duration not allowed");
        }
        if (conversation.isE2eeEnabled()) {
            throw encryptedConversationRefusal();
        }
        if (conversation.getType() == Conversation.Type.DIRECT && callerBlockedPeer(conversationId, userId)) {
            throw ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
        }
        Instant now = Instant.now(clock);
        Instant expiresAt = now.plusSeconds(clampedTtlSeconds(durationSeconds, conversation));
        LiveLocationRegistry.LiveSession session = new LiveLocationRegistry.LiveSession(
                UUID.randomUUID(), conversationId, userId, expiresAt, lat, lon,
                LiveLocationRegistry.Status.ACTIVE, now.toEpochMilli());
        if (!registry.reserveIfAllowed(session, props.maxActivePerUser())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live session limit reached");
        }
        // A false->true E2EE switch could have committed after the first read
        // while its AFTER_COMMIT purge ran before this reservation. Re-read the
        // authoritative state and drop only this freshly reserved session so no
        // ACTIVE frame ever leaves for an encrypted conversation.
        Optional<Conversation> current = conversations.findById(conversationId);
        if (current.isEmpty()) {
            registry.removeIfSame(session);
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        if (current.get().isE2eeEnabled()) {
            registry.removeIfSame(session);
            throw encryptedConversationRefusal();
        }
        broadcast(session, "ACTIVE");
        return toPayload(session, "ACTIVE");
    }

    public LiveLocationPayload update(UUID userId, UUID conversationId, UUID sessionId, double lat, double lon) {
        if (!props.enabled()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live location is disabled");
        }
        // Conversation existence and membership are decided before the session
        // lookup: an unknown conversation is 404, a non-member is 403, and
        // neither caller learns whether the session exists.
        Conversation conversation = conversations.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, userId);
        if (sessionId == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "sessionId is required");
        }
        LiveLocationRegistry.LiveSession session = registry.get(sessionId);
        if (session == null || !session.sharerId().equals(userId) || !session.conversationId().equals(conversationId)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "No such live session");
        }
        Instant now = Instant.now(clock);
        if (!session.expiresAt().isAfter(now)) {
            if (registry.removeIfSame(session)) broadcast(session, "EXPIRED");
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live session has ended");
        }
        if (now.toEpochMilli() - session.lastUpdateMs() < props.updateMinIntervalMs()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Update too soon");
        }
        if (!Double.isFinite(lat) || Math.abs(lat) > 90 || !Double.isFinite(lon) || Math.abs(lon) > 180) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "coordinate out of range");
        }
        if (conversation.isE2eeEnabled()) {
            if (registry.removeIfSame(session)) broadcast(session, "STOPPED");
            throw encryptedConversationRefusal();
        }
        LiveLocationRegistry.LiveSession next = new LiveLocationRegistry.LiveSession(
                session.id(), session.conversationId(), session.sharerId(), session.expiresAt(),
                lat, lon, LiveLocationRegistry.Status.ACTIVE, now.toEpochMilli());
        // CAS: a lost race means the session was stopped/expired/removed
        // concurrently — never broadcast "ACTIVE" for a stale update.
        if (!registry.putFor(next, session)) {
            LiveLocationRegistry.LiveSession current = registry.get(sessionId);
            if (current == null) {
                throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live session has ended");
            }
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Live session was updated concurrently");
        }
        broadcast(next, "ACTIVE");
        return toPayload(next, "ACTIVE");
    }

    public void stop(UUID userId, UUID conversationId, UUID sessionId) {
        if (!props.enabled()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live location is disabled");
        }
        conversations.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        requireMember(conversationId, userId);
        if (sessionId == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "sessionId is required");
        }
        LiveLocationRegistry.LiveSession session = registry.get(sessionId);
        if (session == null) return;
        if (!session.sharerId().equals(userId) || !session.conversationId().equals(conversationId)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "No such live session");
        }
        if (registry.removeIfSame(session)) broadcast(session, "STOPPED");
    }

    @Scheduled(fixedDelayString = "${nexachat.location-live.sweep-interval-ms:5000}")
    public void scheduledSweep() {
        if (!props.enabled()) {
            registry.clear();
            return;
        }
        expireSweep(Instant.now(clock));
    }

    /**
     * Membership-removal cleanup: when a user is removed from (or leaves) a
     * conversation after the membership transaction commits, every live
     * session they shared there ends immediately and the removed member's
     * peers receive the terminal {@code STOPPED} frame.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMembershipChanged(ConversationMembershipChangedEvent event) {
        for (UUID removedUserId : event.removedUserIds()) {
            for (LiveLocationRegistry.LiveSession session
                    : registry.removeByConversationAndUser(event.conversationId(), removedUserId)) {
                broadcast(session, "STOPPED");
            }
        }
    }

    /**
     * Conversation-deleted cleanup hook: ends every live session in the
     * conversation and broadcasts {@code STOPPED} to its subscribers.
     */
    public void onConversationDeleted(UUID conversationId) {
        stopAllSessionsForConversation(conversationId);
    }

    /**
     * E2EE activation cleanup hook: once a false-&gt;true E2EE switch commits,
     * end every live session in that conversation so no position keeps
     * broadcasting in an encrypted chat. Consumed AFTER COMMIT so a
     * rolled-back switch leaves active sessions untouched.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onConversationE2eeEnabled(ConversationE2eeEnabledEvent event) {
        stopAllSessionsForConversation(event.conversationId());
    }

    private void stopAllSessionsForConversation(UUID conversationId) {
        for (LiveLocationRegistry.LiveSession session : registry.removeByConversation(conversationId)) {
            broadcast(session, "STOPPED");
        }
    }

    /**
     * Account-deleted cleanup hook: ends every live session shared by the
     * deleted account and broadcasts {@code STOPPED} to subscribers.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAccountDeleted(UserAccountDeletedEvent event) {
        stopAllSessionsForUser(event.userId());
    }

    /**
     * Account-suspended cleanup hook: ends every live session shared by the
     * suspended account and broadcasts {@code STOPPED} to subscribers.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAccountSuspended(UserAccountSuspendedEvent event) {
        stopAllSessionsForUser(event.userId());
    }

    private void stopAllSessionsForUser(UUID userId) {
        for (LiveLocationRegistry.LiveSession session : registry.removeByUser(userId)) {
            broadcast(session, "STOPPED");
        }
    }

    public int expireSweep(Instant now) {
        List<LiveLocationRegistry.LiveSession> due = registry.expired(now);
        int ended = 0;
        for (LiveLocationRegistry.LiveSession session : due) {
            if (registry.removeIfSame(session)) {
                broadcast(session, "EXPIRED");
                ended++;
            }
        }
        return ended;
    }

    private long clampedTtlSeconds(long durationSeconds, Conversation conversation) {
        Integer disappearing = conversation.getDisappearingSeconds();
        if (disappearing == null || disappearing <= 0) {
            return Math.min(durationSeconds, MAX_TTL_SECONDS);
        }
        return Math.min(durationSeconds, disappearing.longValue());
    }

    private boolean callerBlockedPeer(UUID conversationId, UUID userId) {
        List<UUID> peers = memberRepository.findOtherMemberIds(conversationId, userId);
        if (peers.isEmpty()) return false;
        return blockRepository.existsByBlocker_IdAndBlocked_Id(userId, peers.get(0));
    }

    private void requireMember(UUID conversationId, UUID userId) {
        if (!memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this conversation");
        }
    }

    private void requireNotSuspended(UUID userId) {
        userRepository.findAuthValidityById(userId)
                .filter(com.nexachat.user.model.UserAuthValidity::suspended)
                .ifPresent(v -> {
                    throw ApiException.of(ApiErrorCode.ACCOUNT_SUSPENDED, "Account is suspended");
                });
    }

    private void broadcast(LiveLocationRegistry.LiveSession session, String status) {
        EventEnvelope envelope = EventEnvelope.of(
                WsEventType.LOCATION_LIVE_UPDATED,
                session.conversationId(),
                new LiveLocationPayload(session.id(), session.sharerId(), session.lat(), session.lon(),
                        session.expiresAt(), status));
        messaging.convertAndSend("/topic/conversations." + session.conversationId(), envelope);
    }

    private static LiveLocationPayload toPayload(LiveLocationRegistry.LiveSession s, String status) {
        return new LiveLocationPayload(s.id(), s.sharerId(), s.lat(), s.lon(), s.expiresAt(), status);
    }

    private static ApiException encryptedConversationRefusal() {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                "Live location is not available in encrypted conversations");
    }
}
