package com.nexachat.call.service;

import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.service.CallSystemMessageWriter;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.nexachat.call.config.CallIceConfig;
import com.nexachat.call.dto.CallHistoryPage;
import com.nexachat.call.dto.CallOfferResponse;
import com.nexachat.call.entity.CallRecord;
import com.nexachat.call.event.CallAcceptedEvent;
import com.nexachat.call.event.CallEvent;
import com.nexachat.call.event.CallRingingEvent;
import com.nexachat.call.event.CallStatusProjectionEvent;
import com.nexachat.call.event.CallTerminalEvent;
import com.nexachat.call.exception.CallException;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallHistoryCursor;
import com.nexachat.call.model.CallHistoryItem;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallSession;
import com.nexachat.call.model.CallSignal;
import com.nexachat.call.model.CallState;
import com.nexachat.call.repository.CallRecordRepository;
import com.nexachat.call.support.TurnCredentials;
@Service
public class CallService {

    private static final long SDP_LIMIT = 16 * 1024;
    private static final long ICE_LIMIT = 1024;
    private static final int HISTORY_MAX_LIMIT = 100;
    private static final int E2EE_VERSION = 1;
    private static final int E2EE_PUB_MAX_LENGTH = 128;
    private static final int E2EE_PUB_BYTES = 65;
    private static final byte E2EE_PUB_UNCOMPRESSED_PREFIX = 0x04;
    private static final int E2EE_MAX_MODES = 4;
    private static final Set<String> E2EE_MODES = Set.of("web-v1", "android-v1");

    private final CallRegistry registry;
    private final CallRecordRepository recordRepository;
    private final ConversationRepository conversationRepository;
    private final ConversationMemberRepository memberRepository;
    private final RateLimitService rateLimitService;
    private final CallSystemMessageWriter systemMessageWriter;
    private final UserRepository userRepository;
    private final UserBlockRepository blockRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final TurnCredentialsProvider turnCredentialsProvider;
    private final GroupCallLeaseService groupCallLeases;
    private final ReentrantReadWriteLock registryAccessLock = new ReentrantReadWriteLock(true);
    private final ThreadLocal<MutationScope> mutationScope = new ThreadLocal<>();

    public CallService(CallRegistry registry,
                       @Lazy CallRecordRepository recordRepository,
                       ConversationRepository conversationRepository,
                       ConversationMemberRepository memberRepository,
                       RateLimitService rateLimitService,
                       CallSystemMessageWriter systemMessageWriter,
                       UserRepository userRepository,
                       ApplicationEventPublisher eventPublisher,
                       String iceServers,
                       String turnUrls,
                       String turnUsername,
                       String turnCredential,
                       String turnSharedSecret,
                       UserBlockRepository blockRepository) {
        this(registry, recordRepository, conversationRepository, memberRepository,
                rateLimitService, systemMessageWriter, userRepository, eventPublisher,
                iceServers, turnUrls, turnUsername, turnCredential, turnSharedSecret,
                TurnCredentials.DEFAULT_TTL_SECONDS, Clock.systemUTC(), blockRepository, null);
    }

    @Autowired
    public CallService(CallRegistry registry,
                       @Lazy CallRecordRepository recordRepository,
                       ConversationRepository conversationRepository,
                       ConversationMemberRepository memberRepository,
                       RateLimitService rateLimitService,
                       CallSystemMessageWriter systemMessageWriter,
                       UserRepository userRepository,
                       ApplicationEventPublisher eventPublisher,
                       @Value("${nexachat.calls.ice-servers:stun:stun.l.google.com:19302}") String iceServers,
                       @Value("${nexachat.calls.turn-urls:}") String turnUrls,
                       @Value("${nexachat.calls.turn-username:}") String turnUsername,
                       @Value("${nexachat.calls.turn-credential:}") String turnCredential,
                       @Value("${nexachat.calls.turn-shared-secret:}") String turnSharedSecret,
                       @Value("${nexachat.calls.ice-ttl-seconds:3600}") long iceTtlSeconds,
                       ObjectProvider<Clock> clockProvider,
                       UserBlockRepository blockRepository,
                       GroupCallLeaseService groupCallLeases) {
        this(registry, recordRepository, conversationRepository, memberRepository,
                rateLimitService, systemMessageWriter, userRepository, eventPublisher,
                iceServers, turnUrls, turnUsername, turnCredential, turnSharedSecret,
                iceTtlSeconds, clockProvider != null ? clockProvider.getIfAvailable(Clock::systemUTC) : Clock.systemUTC(),
                blockRepository, groupCallLeases);
    }

    public CallService(CallRegistry registry,
                       CallRecordRepository recordRepository,
                       ConversationRepository conversationRepository,
                       ConversationMemberRepository memberRepository,
                       RateLimitService rateLimitService,
                       CallSystemMessageWriter systemMessageWriter,
                       UserRepository userRepository,
                       ApplicationEventPublisher eventPublisher,
                       String iceServers,
                       String turnUrls,
                       String turnUsername,
                       String turnCredential,
                       String turnSharedSecret,
                       long iceTtlSeconds,
                       Clock clock,
                       UserBlockRepository blockRepository,
                       GroupCallLeaseService groupCallLeases) {
        this.registry = registry;
        this.recordRepository = recordRepository;
        this.conversationRepository = conversationRepository;
        this.memberRepository = memberRepository;
        this.rateLimitService = rateLimitService;
        this.systemMessageWriter = systemMessageWriter;
        this.userRepository = userRepository;
        this.eventPublisher = eventPublisher;
        this.blockRepository = blockRepository;
        this.groupCallLeases = groupCallLeases;
        this.turnCredentialsProvider = new TurnCredentialsProvider(
                iceServers, turnUrls, turnUsername, turnCredential, turnSharedSecret,
                iceTtlSeconds, clock);
    }

    @Transactional(noRollbackFor = CallException.class)
    public void signal(UUID conversationId, UUID actorId, CallSignal signal) {
        validateEnvelope(signal);
        if (signal.type() == CallSignal.Type.SDP || signal.type() == CallSignal.Type.ICE) {
            withRegistryRead(() -> relay(conversationId, actorId, signal));
            return;
        }
        withRegistryMutation(() -> {
            switch (signal.type()) {
                case INVITE -> invite(conversationId, actorId, signal);
                case ACCEPT -> accept(conversationId, actorId, signal);
                case REJECT -> terminate(conversationId, actorId, signal, CallEndReason.REJECTED,
                        "CALL_REJECTED");
                case CANCEL -> terminate(conversationId, actorId, signal, CallEndReason.CANCELLED,
                        "CALL_CANCELLED");
                case END -> terminate(conversationId, actorId, signal, CallEndReason.COMPLETED,
                        "CALL_ENDED");
                case SDP, ICE -> throw new IllegalStateException("Media frame entered the mutation path");
            }
        });
    }

    private void invite(UUID conversationId, UUID callerId, CallSignal signal) {
        Conversation conversation = requireDirectConversation(conversationId);
        UUID calleeId = directPeer(conversationId, callerId);
        Map<UUID, User> participants = requireActiveParticipants(callerId, calleeId);
        // V38 block policy: a blocked pair cannot ring each other. The caller's
        // own block is a typed BLOCKED (they created it); the callee's block
        // refuses with the same NOT_MEMBER a non-member gets — the callee's
        // block stays indistinguishable from any other unavailable target.
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(callerId, calleeId)) {
            throw CallException.blocked();
        }
        if (blockRepository.existsByBlocker_IdAndBlocked_Id(calleeId, callerId)) {
            throw CallException.notMember();
        }
        // B-01: a group-call seat and a direct call are mutually exclusive. The
        // caller's own group lease is a typed conflict; a callee holding one is
        // treated like any other busy callee below (CALL_BUSY, no ring).
        if (hasActiveGroupCall(callerId)) {
            throw CallException.invalidState();
        }
        boolean conversationE2ee = conversation.isE2eeEnabled();
        if (conversationE2ee && signal.e2ee() == null) {
            throw CallException.invalidState(
                    "End-to-end encryption is required for calls in this conversation");
        }
        CallSignal.E2ee inviteE2ee = normalizeInviteE2ee(signal.e2ee(), conversationE2ee);
        boolean calleeBusyInGroupCall = hasActiveGroupCall(calleeId);
        consume(callerId, "invite", 20);
        if (registry.hasCall(signal.callId())
                || registry.activeCallForUser(callerId)
                .filter(existing -> existing.state() != CallState.ACTIVE)
                .isPresent()) {
            throw CallException.invalidState();
        }
        endStaleActiveCall(callerId, signal.callId());
        CallRegistry.Invitation invitation = registry.invite(signal.callId(), conversationId,
                callerId, calleeId, CallMediaType.orAudio(signal.mediaType()), registry.now(),
                calleeBusyInGroupCall);
        recordRollback(() -> registry.rollback(invitation));
        CallSession call = invitation.session();
        if (invitation.busy()) {
            persistTerminal(call);
            deliver(callerId, event("CALL_BUSY", call, calleeId, signal,
                    CallEndReason.BUSY, call.durationSeconds()));
            return;
        }
        persist(call);
        if (signal.sdp() != null) {
            registry.saveOffer(signal.callId(), signal.sdp());
        }
        if (inviteE2ee != null) {
            registry.saveE2eeOffer(signal.callId(), inviteE2ee);
        }
        eventPublisher.publishEvent(new CallRingingEvent(call.callId()));
        User caller = participants.get(callerId);
        deliver(call.calleeId(), event("CALL_INVITE", call, call.callerId(), signal, null, null,
                conversationE2ee, caller.getDisplayName(), caller.getAvatarUrl(), inviteE2ee));
    }

    /** Normalizes the caller's INVITE offer; conversation E2EE forces required=true. */
    private static CallSignal.E2ee normalizeInviteE2ee(CallSignal.E2ee requested,
                                                       boolean conversationE2ee) {
        if (requested == null) {
            return null;
        }
        boolean required = conversationE2ee || Boolean.TRUE.equals(requested.required());
        return new CallSignal.E2ee(E2EE_VERSION, List.copyOf(requested.modes()),
                null, requested.pub(), required);
    }

    /**
     * A client holds at most one call, so a user who sends a new INVITE is no longer in an
     * earlier ACTIVE media call (for example one whose media setup failed and was never
     * ended). Ends that call as FAILED through the same path as a disconnect so both
     * participants are released and notified. A RINGING call is left alone: the ring
     * timeout frees it and a duplicate invite stays refused.
     */
    private void endStaleActiveCall(UUID callerId, UUID newCallId) {
        boolean stale = registry.activeCallForUser(callerId)
                .filter(call -> call.state() == CallState.ACTIVE && !call.callId().equals(newCallId))
                .isPresent();
        if (!stale) {
            return;
        }
        registry.failForUser(callerId, registry.now()).ifPresent(transition -> {
            recordRollback(() -> registry.rollback(transition));
            finish(transition.session(), "CALL_ENDED", callerId);
        });
    }

    private void accept(UUID conversationId, UUID actorId, CallSignal signal) {
        CallSession current = registry.requireParticipant(signal.callId(), conversationId, actorId);
        if (!current.calleeId().equals(actorId) || current.state() != CallState.RINGING) {
            throw CallException.invalidState();
        }
        // E2EE can be enabled while the call is still ringing (for example from
        // another device). Re-check the current conversation flag at ACCEPT so a
        // plaintext answer can never complete after that switch.
        boolean conversationE2ee = requireDirectConversation(conversationId).isE2eeEnabled();
        CallSignal.E2ee acceptedE2ee = resolveAcceptedE2ee(signal, conversationE2ee);
        // Lock both participant user rows in canonical UUID order before checking
        // group-call leases or blocks, matching invite() and GroupCallController.join().
        List<UUID> orderedParticipants = Stream.of(current.callerId(), current.calleeId())
                .distinct().sorted().toList();
        userRepository.lockForNoKeyUpdateSorted(orderedParticipants);
        if (blockRepository.existsBetweenEitherDirection(current.callerId(), current.calleeId())) {
            registry.terminateBlocked(signal.callId(), conversationId, actorId, registry.now())
                    .ifPresent(transition -> {
                        recordRollback(() -> registry.rollback(transition));
                        finish(transition.session(), "CALL_ENDED", actorId);
                    });
            commitMutationBeforeThrow();
            throw CallException.notMember();
        }
        // A group-call seat acquired while the direct call was ringing makes the
        // acceptance invalid; never let both calls become active for one user.
        if (hasActiveGroupCall(current.callerId()) || hasActiveGroupCall(current.calleeId())) {
            throw CallException.invalidState();
        }
        CallRegistry.Transition transition = registry.accept(
                signal.callId(), conversationId, actorId, registry.now());
        recordRollback(() -> registry.rollback(transition));
        CallSession call = transition.session();
        if (transition.timedOut()) {
            finish(call, "CALL_TIMEOUT", call.callerId());
            return;
        }
        persist(call);
        eventPublisher.publishEvent(new CallAcceptedEvent(call.callId(), actorId));
        deliver(call.callerId(), event("CALL_ACCEPTED", call, call.calleeId(), signal, null, null,
                null, null, null, acceptedE2ee));
        deliver(call.calleeId(), event("CALL_ACCEPTED", call, call.callerId(), signal, null, null,
                null, null, null, acceptedE2ee));
    }

    /**
     * Enforces the E2EE offer/accept contract. A call without an E2EE offer is
     * legacy/transport-secure and cannot be answered with E2EE; a call with a
     * required offer cannot be answered without E2EE.
     */
    private CallSignal.E2ee resolveAcceptedE2ee(CallSignal signal, boolean conversationE2ee) {
        Optional<CallSignal.E2ee> storedOffer = registry.findE2eeOffer(signal.callId());
        CallSignal.E2ee requested = signal.e2ee();
        if (storedOffer.isEmpty()) {
            if (requested != null) {
                throw CallException.validation("e2ee ACCEPT requires an e2ee INVITE offer");
            }
            if (conversationE2ee) {
                throw CallException.invalidState("End-to-end encryption is required for this call");
            }
            return null;
        }
        CallSignal.E2ee offer = storedOffer.get();
        if (requested == null) {
            if (conversationE2ee || Boolean.TRUE.equals(offer.required())) {
                throw CallException.invalidState("End-to-end encryption is required for this call");
            }
            return null;
        }
        if (!offer.modes().contains(requested.mode())) {
            throw CallException.validation("e2ee mode was not offered");
        }
        return new CallSignal.E2ee(E2EE_VERSION, null, requested.mode(), requested.pub(), null);
    }

    private void terminate(UUID conversationId, UUID actorId, CallSignal signal,
                           CallEndReason reason, String eventType) {
        CallRegistry.Transition transition = switch (reason) {
            case REJECTED -> registry.reject(signal.callId(), conversationId, actorId, registry.now());
            case CANCELLED -> registry.cancel(signal.callId(), conversationId, actorId, registry.now());
            case COMPLETED -> registry.end(signal.callId(), conversationId, actorId, registry.now());
            default -> throw new IllegalStateException("Unsupported call action");
        };
        recordRollback(() -> registry.rollback(transition));
        CallSession call = transition.session();
        finish(call, eventType, actorId);
    }

    private void relay(UUID conversationId, UUID actorId, CallSignal signal) {
        CallSession call = registry.requireParticipant(signal.callId(), conversationId, actorId);
        UUID peerId = registry.mediaPeer(signal.callId(), conversationId, actorId);
        // A block landing mid-call makes the pair unreachable: signalling
        // stops in both directions (the media session cannot be kept alive
        // by either side), refused with the neutral member error.
        if (blockRepository.existsBetweenEitherDirection(actorId, peerId)) {
            throw CallException.notMember();
        }
        if (signal.type() == CallSignal.Type.SDP) {
            consume(actorId, "media", 300);
            if (signal.sdp() == null || signal.sdp().type() == null
                    || !("offer".equals(signal.sdp().type()) || "answer".equals(signal.sdp().type()))
                    || signal.sdp().description() == null || signal.sdp().description().isBlank()
                    || exceedsUtf8Limit(signal.sdp().description(), SDP_LIMIT)) {
                throw CallException.validation("Invalid or oversized SDP payload");
            }
        } else {
            consume(actorId, "media", 300);
            if (signal.candidate() == null || signal.candidate().candidate() == null
                    || signal.candidate().candidate().isBlank()
                    || exceedsUtf8Limit(signal.candidate().candidate(), ICE_LIMIT)
                    || (signal.candidate().sdpMid() != null && signal.candidate().sdpMid().length() > 256)
                    || (signal.candidate().sdpMLineIndex() != null
                    && signal.candidate().sdpMLineIndex() < 0)) {
                throw CallException.validation("Invalid or oversized ICE candidate");
            }
        }
        String eventType = signal.type() == CallSignal.Type.SDP ? "CALL_SDP" : "CALL_ICE";
        deliver(peerId, event(eventType, call, actorId, signal, null, null));
    }

    @Transactional
    public void timeout(UUID callId) {
        withRegistryMutation(() -> registry.timeout(callId, registry.now()).ifPresent(transition -> {
            recordRollback(() -> registry.rollback(transition));
            finish(transition.session(), "CALL_TIMEOUT", transition.session().callerId());
        }));
    }

    @Transactional
    public void disconnect(UUID userId) {
        disconnectIfCurrent(userId, null);
    }

    @Transactional
    public void disconnectIfCurrent(UUID userId, UUID expectedCallId) {
        withRegistryMutation(() -> {
            if (expectedCallId != null && registry.activeCallForUser(userId)
                    .filter(call -> call.callId().equals(expectedCallId)).isEmpty()) {
                return;
            }
            registry.failForUser(userId, registry.now()).ifPresent(transition -> {
                recordRollback(() -> registry.rollback(transition));
                finish(transition.session(), "CALL_ENDED", userId);
            });
        });
    }

    public CallIceConfig iceConfig() {
        return turnCredentialsProvider.currentIceConfig();
    }

    /**
     * Visits the current active-call snapshot while holding the registry read lock.
     * Projection renewals use this to avoid writing an old ACTIVE state after a terminal transition.
     */
    public void withActiveCallSessions(Consumer<List<CallSession>> visitor) {
        Objects.requireNonNull(visitor, "visitor");
        Lock lock = registryAccessLock.readLock();
        lock.lock();
        try {
            visitor.accept(registry.activeCallSessions());
        } finally {
            lock.unlock();
        }
    }

    @Transactional(readOnly = true)
    public CallHistoryPage history(UUID userId, UUID conversationId, int limit, String rawCursor) {
        if (limit < 1 || limit > HISTORY_MAX_LIMIT) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "limit must be between 1 and 100");
        }
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found"));
        if (!memberRepository.existsByConversation_IdAndUser_Id(conversationId, userId)) {
            throw ApiException.of(ApiErrorCode.NOT_MEMBER, "Conversation member required");
        }
        if (conversation.getType() != Conversation.Type.DIRECT) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Call history is available for direct conversations");
        }

        CallHistoryCursor cursor = rawCursor == null || rawCursor.isBlank()
                ? null : decodeCursor(rawCursor);
        var records = cursor == null
                ? recordRepository.findConversationPage(conversationId, PageRequest.of(0, limit + 1))
                : recordRepository.findConversationPageAfter(conversationId,
                        cursor.startedAt(), cursor.callId(), PageRequest.of(0, limit + 1));
        boolean hasMore = records.size() > limit;
        List<CallRecord> page = hasMore ? records.subList(0, limit) : records;
        String nextCursor = hasMore ? CallHistoryCursor.encode(page.get(page.size() - 1)) : null;
        return new CallHistoryPage(page.stream().map(CallHistoryItem::from).toList(), nextCursor);
    }

    @Transactional(readOnly = true)
    public CallOfferResponse getOffer(UUID userId, UUID callId) {
        CallSession session = registry.find(callId)
                .orElseThrow(CallException::notFound);
        if (session.peerOf(userId) == null) {
            throw CallException.notMember();
        }
        if (blockRepository.existsBetweenEitherDirection(session.callerId(), session.calleeId())) {
            throw CallException.notMember();
        }
        // The offer exists for the push-wake fast path while the call rings;
        // fetching it for an answered or ended call is meaningless.
        if (session.state() != CallState.RINGING) {
            throw CallException.notFound();
        }
        CallSignal.Sdp sdp = registry.findOffer(callId)
                .orElseThrow(CallException::notFound);
        return new CallOfferResponse(callId, sdp, turnCredentialsProvider.currentIceConfig());
    }

    private CallHistoryCursor decodeCursor(String cursor) {
        try {
            return CallHistoryCursor.decode(cursor);
        } catch (CallException exception) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid call history cursor");
        }
    }

    private void finish(CallSession call, String eventType, UUID fromUserId) {
        persistTerminal(call);
        CallEvent callEvent = event(eventType, call, fromUserId, null, call.endReason(), call.durationSeconds());
        deliver(call.callerId(), callEvent);
        if (!call.calleeId().equals(call.callerId())) {
            deliver(call.calleeId(), callEvent);
        }
    }

    private void persistTerminal(CallSession call) {
        persist(call);
        systemMessageWriter.write(call);
        eventPublisher.publishEvent(new CallTerminalEvent(call.callId()));
    }

    private void persist(CallSession call) {
        // The call record references the conversation and both participants.
        // Lock the participant parents first (fixed UUID order) so the deferred
        // call-record flush cannot take a conversation key-share before them.
        userRepository.lockForKeyShareSorted(
                java.util.List.of(call.callerId(), call.calleeId()));
        recordRepository.save(CallRecord.from(call));
        eventPublisher.publishEvent(new CallStatusProjectionEvent(call));
    }

    private CallEvent event(String eventType, CallSession call, UUID fromUserId, CallSignal signal,
                            CallEndReason reason, Long durationSeconds) {
        return event(eventType, call, fromUserId, signal, reason, durationSeconds,
                null, null, null, null);
    }

    private CallEvent event(String eventType, CallSession call, UUID fromUserId, CallSignal signal,
                            CallEndReason reason, Long durationSeconds,
                            Boolean e2eeEnabled, String callerDisplayName, String callerAvatarUrl,
                            CallSignal.E2ee payloadE2ee) {
        CallEvent.Payload payload = new CallEvent.Payload(
                signal == null ? null : signal.type().name(), call.callId(),
                signal == null ? null : signal.sdp(), signal == null ? null : signal.candidate(),
                reason == null ? null : reason.name(), durationSeconds, call.mediaType().name(),
                payloadE2ee);
        return new CallEvent(eventType, call.callId(), call.conversationId(), fromUserId,
                registry.now(), payload, e2eeEnabled, callerDisplayName, callerAvatarUrl);
    }

    private void deliver(UUID recipientId, CallEvent event) {
        eventPublisher.publishEvent(new CallDelivery(recipientId, event));
    }

    private void withRegistryMutation(Runnable operation) {
        MutationLease lease = beginMutationScope();
        try {
            operation.run();
        } catch (RuntimeException | Error failure) {
            if (!lease.transactionManaged) {
                lease.scope.rollback();
            }
            throw failure;
        } finally {
            if (lease.releaseOnExit) {
                if (lease.removeOnExit) {
                    mutationScope.remove();
                }
                registryAccessLock.writeLock().unlock();
            }
        }
    }

    private void withRegistryRead(Runnable operation) {
        Lock lock = registryAccessLock.readLock();
        lock.lock();
        boolean transactionManaged = deferUnlockUntilCompletion(lock, null);
        try {
            operation.run();
        } finally {
            if (!transactionManaged) {
                lock.unlock();
            }
        }
    }

    private MutationLease beginMutationScope() {
        registryAccessLock.writeLock().lock();
        MutationScope existing = mutationScope.get();
        if (existing != null) {
            return new MutationLease(existing, existing.transactionManaged, true, false);
        }
        boolean transactionManaged = TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive();
        MutationScope scope = new MutationScope(transactionManaged);
        mutationScope.set(scope);
        if (transactionManaged) {
            try {
                deferUnlockUntilCompletion(registryAccessLock.writeLock(), scope);
            } catch (RuntimeException | Error failure) {
                mutationScope.remove();
                throw failure;
            }
            return new MutationLease(scope, true, false, false);
        }
        return new MutationLease(scope, false, true, true);
    }

    private boolean deferUnlockUntilCompletion(Lock lock, MutationScope scope) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            return false;
        }
        try {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    try {
                        if (scope != null && status != STATUS_COMMITTED) {
                            scope.rollback();
                        }
                    } finally {
                        if (scope != null && mutationScope.get() == scope) {
                            mutationScope.remove();
                        }
                        lock.unlock();
                    }
                }
            });
        } catch (RuntimeException | Error failure) {
            lock.unlock();
            throw failure;
        }
        return true;
    }

    private void recordRollback(Runnable rollback) {
        MutationScope scope = mutationScope.get();
        if (scope == null) {
            throw new IllegalStateException("Call registry mutation scope is missing");
        }
        scope.rollbacks.add(rollback);
    }

    private void commitMutationBeforeThrow() {
        MutationScope scope = mutationScope.get();
        if (scope != null) {
            scope.rollbacks.clear();
        }
    }

    /** Locks both participants in UUID order and rejects missing or tombstoned accounts. */
    private Map<UUID, User> requireActiveParticipants(UUID callerId, UUID calleeId) {
        List<UUID> orderedIds = Stream.of(callerId, calleeId).distinct().sorted().toList();
        Map<UUID, User> users = userRepository.findActiveUsersByIdsForUpdate(orderedIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        for (UUID userId : orderedIds) {
            User user = users.get(userId);
            if (user == null || user.getDeletedAt() != null) {
                throw CallException.notMember();
            }
        }
        return users;
    }

    private Conversation requireDirectConversation(UUID conversationId) {
        Conversation conversation = conversationRepository.findById(conversationId)
                .orElseThrow(CallException::notMember);
        if (conversation.getType() != Conversation.Type.DIRECT) {
            throw CallException.notMember();
        }
        return conversation;
    }

    private UUID directPeer(UUID conversationId, UUID callerId) {
        List<UUID> memberIds = memberRepository.findMemberUserIds(conversationId);
        if (memberIds.size() != 2 || !memberIds.contains(callerId)) {
            throw CallException.notMember();
        }
        UUID peerId = memberIds.get(0).equals(callerId) ? memberIds.get(1) : memberIds.get(0);
        if (callerId.equals(peerId)) {
            throw CallException.validation("Cannot invite yourself");
        }
        return peerId;
    }

    private void consume(UUID userId, String action, long capacity) {
        RateLimitService.Consumption consumption = rateLimitService.tryConsume(
                "call:" + action + ":" + userId, capacity, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw CallException.rateLimited(consumption.retryAfterSeconds());
        }
    }

    /** True when the account holds an active group-call lease (B-01). */
    private boolean hasActiveGroupCall(UUID userId) {
        return groupCallLeases != null && groupCallLeases.hasActiveLease(userId);
    }

    private static void validateEnvelope(CallSignal signal) {
        if (signal == null || signal.type() == null || signal.callId() == null) {
            throw CallException.validation("type and callId are required");
        }
        // The media type describes the offer; on any other frame it is meaningless.
        if (signal.type() != CallSignal.Type.INVITE && signal.mediaType() != null) {
            throw CallException.validation("mediaType is only allowed on INVITE");
        }
        validateE2ee(signal);
        if (signal.type() == CallSignal.Type.INVITE) {
            // An INVITE may carry the SDP offer for the push-wake fast path
            // (GET /calls/{id}/offer); ICE candidates still travel as ICE frames.
            if (signal.candidate() != null) {
                throw CallException.validation("INVITE cannot include ICE data");
            }
            if (signal.sdp() != null && (signal.sdp().type() == null
                    || !"offer".equals(signal.sdp().type())
                    || signal.sdp().description() == null || signal.sdp().description().isBlank()
                    || exceedsUtf8Limit(signal.sdp().description(), SDP_LIMIT))) {
                throw CallException.validation("Invalid or oversized SDP payload");
            }
        } else if (signal.type() == CallSignal.Type.SDP && signal.candidate() != null) {
            throw CallException.validation("SDP cannot include an ICE candidate");
        } else if (signal.type() == CallSignal.Type.ICE && signal.sdp() != null) {
            throw CallException.validation("ICE cannot include SDP");
        } else if (signal.type() != CallSignal.Type.SDP && signal.type() != CallSignal.Type.ICE
                && (signal.sdp() != null || signal.candidate() != null)) {
            throw CallException.validation("Call control frames cannot include SDP or ICE");
        }
    }

    private static void validateE2ee(CallSignal signal) {
        CallSignal.E2ee e2ee = signal.e2ee();
        if (e2ee == null) {
            return;
        }
        if (signal.type() != CallSignal.Type.INVITE && signal.type() != CallSignal.Type.ACCEPT) {
            throw CallException.validation("e2ee is only allowed on INVITE and ACCEPT");
        }
        if (e2ee.v() == null || e2ee.v() != E2EE_VERSION) {
            throw CallException.validation("Unsupported e2ee version");
        }
        validateE2eePublicKey(e2ee.pub());
        if (signal.type() == CallSignal.Type.INVITE) {
            List<String> modes = e2ee.modes();
            if (modes == null || modes.isEmpty() || modes.size() > E2EE_MAX_MODES) {
                throw CallException.validation("e2ee.modes must contain 1 to 4 modes");
            }
            Set<String> seen = new HashSet<>();
            for (String mode : modes) {
                if (mode == null || !E2EE_MODES.contains(mode) || !seen.add(mode)) {
                    throw CallException.validation("e2ee.modes contains an invalid or duplicate mode");
                }
            }
            if (e2ee.mode() != null) {
                throw CallException.validation("e2ee.mode is only allowed on ACCEPT");
            }
            return;
        }
        if (e2ee.mode() == null || !E2EE_MODES.contains(e2ee.mode())) {
            throw CallException.validation("e2ee.mode is invalid");
        }
        if (e2ee.modes() != null) {
            throw CallException.validation("e2ee.modes is only allowed on INVITE");
        }
        if (e2ee.required() != null) {
            throw CallException.validation("e2ee.required is only allowed on INVITE");
        }
    }

    private static void validateE2eePublicKey(String pub) {
        if (pub == null || pub.isEmpty() || pub.length() > E2EE_PUB_MAX_LENGTH) {
            throw CallException.validation("Invalid e2ee public key");
        }
        for (int index = 0; index < pub.length(); index++) {
            char ch = pub.charAt(index);
            boolean base64url = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_';
            if (!base64url) {
                throw CallException.validation("Invalid e2ee public key");
            }
        }
        byte[] decoded;
        try {
            decoded = Base64.getUrlDecoder().decode(pub);
        } catch (IllegalArgumentException exception) {
            throw CallException.validation("Invalid e2ee public key");
        }
        if (decoded.length != E2EE_PUB_BYTES || decoded[0] != E2EE_PUB_UNCOMPRESSED_PREFIX
                || !Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(pub)) {
            throw CallException.validation("Invalid e2ee public key");
        }
    }

    private static boolean exceedsUtf8Limit(String value, long limit) {
        return value.length() > limit || value.getBytes(StandardCharsets.UTF_8).length > limit;
    }

    private static final class MutationScope {
        private final boolean transactionManaged;
        private final List<Runnable> rollbacks = new ArrayList<>();
        private boolean rolledBack;

        private MutationScope(boolean transactionManaged) {
            this.transactionManaged = transactionManaged;
        }

        private void rollback() {
            if (rolledBack) {
                return;
            }
            rolledBack = true;
            for (int index = rollbacks.size() - 1; index >= 0; index--) {
                rollbacks.get(index).run();
            }
        }
    }

    private record MutationLease(MutationScope scope, boolean transactionManaged,
                                 boolean releaseOnExit, boolean removeOnExit) {
    }
}
