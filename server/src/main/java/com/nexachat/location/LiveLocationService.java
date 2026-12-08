package com.nexachat.location;

import com.nexachat.auth.RateLimitService;
import com.nexachat.conversation.Conversation;
import com.nexachat.conversation.ConversationMemberRepository;
import com.nexachat.conversation.ConversationRepository;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.UserBlockRepository;
import com.nexachat.user.UserRepository;
import com.nexachat.ws.EventEnvelope;
import com.nexachat.ws.WsEventType;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Ephemeral live-location sessions: start/update/stop with membership, E2EE
 * rejection (live position cannot ride the TEXT-only encrypted path), a DIRECT
 * caller-blocked-peer refusal, per-user and per-conversation caps, a minimum
 * update interval, and a TTL clamped to the conversation disappearing timer.
 * Frames are broadcast to the conversation topic and reach each member only
 * through the outbound interceptor's LOCATION_LIVE_UPDATED block gate. State is
 * in-memory only; a scheduled sweep ends expired sessions once.
 */
@Service
public class LiveLocationService {

    private static final Set<Long> ALLOWED_DURATIONS_SECONDS = Set.of(900L, 3600L, 28800L);
    private static final int MAX_UPDATE_SECONDS = 28800;

    private final LiveLocationRegistry registry;
    private final ConversationRepository conversations;
    private final ConversationMemberRepository memberRepository;
    private final UserBlockRepository blockRepository;
    private final UserRepository userRepository;
    private final org.springframework.messaging.simp.SimpMessagingTemplate messaging;
    private final LiveLocationProperties props;
    private final Clock clock;

    public LiveLocationService(LiveLocationRegistry registry,
                               ConversationRepository conversations,
                               ConversationMemberRepository memberRepository,
                               UserBlockRepository blockRepository,
                               UserRepository userRepository,
                               org.springframework.messaging.simp.SimpMessagingTemplate messaging,
                               LiveLocationProperties props) {
        this(registry, conversations, memberRepository, blockRepository, userRepository, messaging, props, Clock.systemUTC());
    }

    LiveLocationService(LiveLocationRegistry registry,
                        ConversationRepository conversations,
                        ConversationMemberRepository memberRepository,
                        UserBlockRepository blockRepository,
                        UserRepository userRepository,
                        org.springframework.messaging.simp.SimpMessagingTemplate messaging,
                        LiveLocationProperties props,
                        Clock clock) {
        this.registry = registry;
        this.conversations = conversations;
        this.memberRepository = memberRepository;
        this.blockRepository = blockRepository;
        this.userRepository = userRepository;
        this.messaging = messaging;
        this.props = props;
        this.clock = clock;
    }

    public LiveLocationPayload start(UUID userId, UUID conversationId, long durationSeconds, double lat, double lon) {
        if (!props.enabled()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live location is disabled");
        }
        requireMember(conversationId, userId);
        requireNotSuspended(userId);
        if (!Double.isFinite(lat) || Math.abs(lat) > 90 || !Double.isFinite(lon) || Math.abs(lon) > 180) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "coordinate out of range");
        }
        if (!ALLOWED_DURATIONS_SECONDS.contains(durationSeconds)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "duration not allowed");
        }
        Conversation conversation = conversations.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        if (conversation.isE2eeEnabled()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live location is not available in encrypted conversations");
        }
        if (conversation.getType() == Conversation.Type.DIRECT && callerBlockedPeer(conversationId, userId)) {
            throw ApiException.of(ApiErrorCode.BLOCKED, "You blocked this user");
        }
        if (registry.hasActiveForUserConversation(userId, conversationId)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "A live session is already active here");
        }
        if (registry.activeCountForUser(userId) >= props.maxActivePerUser()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live session limit reached");
        }
        Instant now = Instant.now(clock);
        Instant expiresAt = now.plusSeconds(clampedTtlSeconds(durationSeconds, conversation));
        LiveLocationRegistry.LiveSession session = new LiveLocationRegistry.LiveSession(
                UUID.randomUUID(), conversationId, userId, expiresAt, lat, lon,
                LiveLocationRegistry.Status.ACTIVE, now.toEpochMilli());
        registry.put(session);
        broadcast(session, "ACTIVE");
        return toPayload(session, "ACTIVE");
    }

    public LiveLocationPayload update(UUID userId, UUID sessionId, double lat, double lon) {
        if (!props.enabled()) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live location is disabled");
        }
        LiveLocationRegistry.LiveSession session = registry.get(sessionId);
        if (session == null || !session.sharerId().equals(userId)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "No such live session");
        }
        requireMember(session.conversationId(), userId);
        Instant now = Instant.now(clock);
        if (!session.expiresAt().isAfter(now)) {
            registry.remove(sessionId);
            broadcast(session, "EXPIRED");
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Live session has ended");
        }
        if (now.toEpochMilli() - session.lastUpdateMs() < props.updateMinIntervalMs()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Update too soon");
        }
        if (!Double.isFinite(lat) || Math.abs(lat) > 90 || !Double.isFinite(lon) || Math.abs(lon) > 180) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "coordinate out of range");
        }
        LiveLocationRegistry.LiveSession next = new LiveLocationRegistry.LiveSession(
                session.id(), session.conversationId(), session.sharerId(), session.expiresAt(),
                lat, lon, LiveLocationRegistry.Status.ACTIVE, now.toEpochMilli());
        registry.put(next);
        broadcast(next, "ACTIVE");
        return toPayload(next, "ACTIVE");
    }

    public void stop(UUID userId, UUID sessionId) {
        LiveLocationRegistry.LiveSession session = registry.get(sessionId);
        if (session == null) return;
        if (!session.sharerId().equals(userId)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "No such live session");
        }
        registry.remove(sessionId);
        broadcast(session, "STOPPED");
    }

    @Scheduled(fixedDelayString = "${nexachat.location-live.sweep-interval-ms:5000}")
    public void scheduledSweep() {
        if (!props.enabled()) return;
        expireSweep(Instant.now(clock));
    }

    int expireSweep(Instant now) {
        List<LiveLocationRegistry.LiveSession> due = registry.expired(now);
        for (LiveLocationRegistry.LiveSession session : due) {
            registry.remove(session.id());
            broadcast(session, "EXPIRED");
        }
        return due.size();
    }

    private long clampedTtlSeconds(long durationSeconds, Conversation conversation) {
        Integer disappearing = conversation.getDisappearingSeconds();
        if (disappearing == null || disappearing <= 0) {
            return Math.min(durationSeconds, MAX_UPDATE_SECONDS);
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
        if (userRepository == null) return;
        userRepository.findAuthValidityById(userId)
                .filter(com.nexachat.user.UserAuthValidity::suspended)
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
}
