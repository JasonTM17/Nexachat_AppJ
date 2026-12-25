package com.nexachat.call.core;

import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallError;
import com.nexachat.call.model.CallEvent;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallState;
import com.nexachat.call.model.CallTerminalSignal;
import com.nexachat.call.repository.CallRepository;
/**
 * Serializes every call-state mutation on one executor and posts LiveData
 * snapshots to the Android main thread.
 */
public final class CallManager implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger("CallManager");
    private static final long RING_TIMEOUT_MS = TimeUnit.SECONDS.toMillis(50);
    private static final long PUSH_REPLAY_WINDOW_MS = TimeUnit.SECONDS.toMillis(60);
    private static final long CONNECTING_SIGNALING_GRACE_MS = TimeUnit.SECONDS.toMillis(15);
    private static final long ACTIVE_SIGNALING_GRACE_MS = TimeUnit.SECONDS.toMillis(30);
    private static final int MAX_TERMINAL_CALL_IDS = 256;
    /**
     * How long a terminal signal stays parked when the transport cannot take it. Past the
     * window the signal is dropped: the caller-side ring timeout already ends the call
     * server-side, so a late REJECT/CANCEL/END only replays a decision the server made.
     */
    private static final long TERMINAL_SIGNAL_DELIVERY_WINDOW_MS = TimeUnit.SECONDS.toMillis(10);
    /** Bounded wait for the STOMP transport that a push-woken answer started. */
    private static final long PUSH_ACCEPT_DELIVERY_WINDOW_MS = TimeUnit.SECONDS.toMillis(10);

    public interface CallListener {
        void onCallChanged(CallSession session);
        void onCallError(CallError error);
    }

    /** Receives engine video tracks on the main thread so the call UI can attach sinks. */
    public interface CallVideoListener {
        void onLocalVideoTrack(@Nullable Object videoTrack, boolean frontFacing);
        void onRemoteVideoTrack(@Nullable Object videoTrack);
    }

    public interface Cancellable {
        void cancel();
    }

    public interface Scheduler {
        void execute(Runnable task);
        Cancellable schedule(Runnable task, long delayMs);
    }

    public interface IceConfigSource {
        CallRepository.Result<IceConfig> load();
    }

    private final CallSignalingClient signaling;
    private final IceConfigSource iceConfigSource;
    private final CallPeerNameResolver peerNameResolver;
    private final Scheduler scheduler;
    private final Executor ioExecutor;
    private final LongSupplier clock;
    private final Supplier<String> callIdFactory;
    private final long ringTimeoutMs;
    private final boolean publishToAndroid;
    private final MutableLiveData<CallSession> session =
            new MutableLiveData<>(CallSession.idle());
    private final Set<CallListener> listeners = new CopyOnWriteArraySet<>();
    private final List<CallSignal> pendingRemoteSignals = new ArrayList<>();
    private final List<QueuedOutboundSignal> pendingOutboundSignals = new ArrayList<>();
    private final Map<String, Long> terminalCallIds = new LinkedHashMap<>();
    private final Handler mainHandler;
    private final CompositeDisposable pendingSubscriptions = new CompositeDisposable();
    private final CallSignalingClient.Listener signalingListener = new CallSignalingClient.Listener() {
        @Override
        public void onEvent(CallEvent event) {
            scheduler.execute(() -> handleEvent(event));
        }

        @Override
        public void onDisconnected() {
            scheduler.execute(CallManager.this::handleSignalingDisconnected);
        }

        @Override
        public void onConnected() {
            scheduler.execute(CallManager.this::handleSignalingConnected);
        }
    };

    private volatile CallSession currentSession = CallSession.idle();
    @Nullable private volatile PushAdmission pushAdmission;
    private long ringDeadlineMs;
    private long rejectNewPushUntilMs;
    private CallMediaEngine mediaEngine;
    private CallVideoListener videoListener;
    private Cancellable ringTimeout;
    private Cancellable reconnectGraceTimer;
    private Cancellable pendingAcceptTimeout;
    @Nullable private String pendingAcceptCallId;
    @Nullable private PendingCallerE2ee pendingCallerE2ee;
    private boolean pendingCallerE2eeRequired;
    @Nullable private IncomingE2eeOffer incomingE2eeOffer;
    private boolean incomingE2eeRequired;
    @Nullable private ActiveE2ee activeE2ee;
    @Nullable private String deferredAcceptCallId;
    private boolean deferredAcceptVoiceOnly;
    @Nullable private Cancellable deferredAcceptTimeout;
    private boolean mediaStarted;
    private boolean mediaStartPending;
    private boolean mediaConnected;
    private boolean mediaStartedAsCaller;
    private CallState reconnectResumeState;
    private boolean signalingStarted;
    private boolean closed;

    /** Creates a manager backed by the app's authenticated call transport and REST API. */
    public CallManager(CallSignalingClient signaling, CallRepository repository) {
        this(signaling, repository, fallbackOnlyNameResolver());
    }

    /** Creates a manager with an injectable local caller-name resolver. */
    public CallManager(
            CallSignalingClient signaling,
            CallRepository repository,
            CallPeerNameResolver peerNameResolver) {
        this(
                signaling,
                repository::getIceConfig,
                new ExecutorScheduler(),
                newIoExecutor(),
                System::currentTimeMillis,
                () -> UUID.randomUUID().toString(),
                RING_TIMEOUT_MS,
                true,
                peerNameResolver);
    }

    public CallManager(
            CallSignalingClient signaling,
            IceConfigSource iceConfigSource,
            Scheduler scheduler,
            Executor ioExecutor,
            LongSupplier clock,
            Supplier<String> callIdFactory,
            long ringTimeoutMs,
            boolean publishToAndroid) {
        this(signaling, iceConfigSource, scheduler, ioExecutor, clock, callIdFactory,
                ringTimeoutMs, publishToAndroid, fallbackOnlyNameResolver());
    }

    public CallManager(
            CallSignalingClient signaling,
            IceConfigSource iceConfigSource,
            Scheduler scheduler,
            Executor ioExecutor,
            LongSupplier clock,
            Supplier<String> callIdFactory,
            long ringTimeoutMs,
            boolean publishToAndroid,
            CallPeerNameResolver peerNameResolver) {
        this.signaling = signaling;
        this.iceConfigSource = iceConfigSource;
        this.peerNameResolver = peerNameResolver == null
                ? fallbackOnlyNameResolver() : peerNameResolver;
        this.scheduler = scheduler;
        this.ioExecutor = ioExecutor;
        this.clock = clock;
        this.callIdFactory = callIdFactory;
        this.ringTimeoutMs = Math.max(1L, ringTimeoutMs);
        this.publishToAndroid = publishToAndroid;
        this.mainHandler = publishToAndroid ? new Handler(Looper.getMainLooper()) : null;
    }

    /**
     * Starts the signaling transport on demand. The application calls this when the
     * process enters the foreground; call use also ensures it has started. Idempotent
     * and serialized with call-state mutations on the scheduler.
     */
    public void startSignaling() {
        scheduler.execute(this::ensureSignalingStarted);
    }

    private void ensureSignalingStarted() {
        if (signalingStarted || closed) return;
        signalingStarted = true;
        try {
            signaling.start(signalingListener);
        } catch (RuntimeException exception) {
            notifyError(new CallError(CallError.Code.NETWORK));
        }
    }

    /** Starts an outgoing direct voice call. A second call is ignored while one is active. */
    public void startOutgoing(String conversationId, String peerUserId, String peerName) {
        startOutgoing(conversationId, peerUserId, peerName, CallMediaType.AUDIO);
    }

    /** Starts an outgoing direct call of the given media kind. */
    public void startOutgoing(
            String conversationId,
            String peerUserId,
            String peerName,
            CallMediaType mediaType) {
        startOutgoing(conversationId, peerUserId, peerName, mediaType, false);
    }

    /**
     * Starts an outgoing direct call; {@code e2eeRequired} comes from the
     * conversation's E2EE state and makes both the INVITE offer and the ACCEPT
     * check fail closed even if the server does not enforce it.
     */
    public void startOutgoing(
            String conversationId,
            String peerUserId,
            String peerName,
            CallMediaType mediaType,
            boolean e2eeRequired) {
        CallMediaType resolvedMediaType = CallMediaType.orAudio(mediaType);
        scheduler.execute(() -> {
            if (closed || isCallInProgress(currentSession.getState())) return;
            ensureSignalingStarted();
            if (blank(conversationId) || blank(peerUserId)) {
                notifyError(new CallError(CallError.Code.VALIDATION_FAILED));
                return;
            }
            String callId = callIdFactory.get();
            if (blank(callId)) {
                notifyError(new CallError(CallError.Code.UNKNOWN));
                return;
            }
            boolean video = resolvedMediaType == CallMediaType.VIDEO;
            pushAdmission = null;
            clearE2eeState();
            ringDeadlineMs = safeDeadline(clock.getAsLong(), ringTimeoutMs);
            CallE2ee.CallerInvite prepared = null;
            try {
                prepared = CallE2ee.prepareCallerInvite(conversationId, callId, e2eeRequired);
            } catch (CallE2ee.E2eeException | RuntimeException cryptoFailure) {
                // Optional E2EE preparation failure degrades to a transport-secure
                // INVITE; a required E2EE conversation fails closed before dialing.
                prepared = null;
            }
            if (e2eeRequired && prepared == null) {
                notifyError(new CallError(CallError.Code.E2EE_FAILED));
                return;
            }
            CallSignal.E2ee offer = prepared == null ? null : prepared.getOffer();
            pendingCallerE2ee = prepared == null ? null : new PendingCallerE2ee(callId, prepared);
            pendingCallerE2eeRequired = prepared != null && e2eeRequired;
            setSession(new CallSession(
                    callId,
                    conversationId,
                    peerUserId,
                    peerName,
                    CallSession.Direction.OUTGOING,
                    CallState.OUTGOING_RINGING,
                    null,
                    clock.getAsLong(),
                    null,
                    false,
                    video,
                    resolvedMediaType,
                    video,
                    offer == null ? CallSession.E2eeStatus.NONE : CallSession.E2eeStatus.NEGOTIATING,
                    null));
            scheduleRingTimeout(callId);
            if (!signaling.send(conversationId,
                    CallSignal.control(CallSignal.Type.INVITE, callId, resolvedMediaType, offer))) {
                // The server never saw the INVITE, so no terminal signal may be sent.
                finish(CallEndReason.FAILED, CallTerminalSignal.NONE.signalType(),
                        new CallError(CallError.Code.NETWORK));
            }
        });
    }

    /** Compatibility helper retained for the call-state tests. */
    @VisibleForTesting
    public void hydrateIncomingCall(
            String callId,
            String conversationId,
            String callerId,
            String callerName,
            long serverTs) {
        hydrateIncomingCall(callId, conversationId, callerId, callerName, serverTs,
                CallMediaType.AUDIO);
    }

    /** Compatibility helper retained for the call-state tests. */
    @VisibleForTesting
    public void hydrateIncomingCall(
            String callId,
            String conversationId,
            String callerId,
            String callerName,
            long serverTs,
            CallMediaType mediaType) {
        long startedAtMs = serverTs > 0L ? serverTs : clock.getAsLong();
        long deadlineMs = safeDeadline(startedAtMs, ringTimeoutMs);
        pendingSubscriptions.add(admitIncomingPush(
                        callId, conversationId, callerId, callerName, startedAtMs,
                        "test-recipient", 0L, deadlineMs, mediaType, () -> true)
                .subscribe(ignored -> { }, ignored -> { }));
    }

    /**
     * Admits a server-targeted push only while its local account epoch is current and the
     * server's absolute ringing deadline has not passed. A successful Maybe value is emitted
     * after the serialized call state and timers are installed.
     */
    public Maybe<CallSession> admitIncomingPush(
            String callId,
            String conversationId,
            String callerId,
            String callerName,
            long startedAtMs,
            String recipientId,
            long sessionEpoch,
            long ringExpiresAtMs,
            BooleanSupplier sessionIsCurrent) {
        return admitIncomingPush(callId, conversationId, callerId, callerName, startedAtMs,
                recipientId, sessionEpoch, ringExpiresAtMs, CallMediaType.AUDIO, sessionIsCurrent);
    }

    public Maybe<CallSession> admitIncomingPush(
            String callId,
            String conversationId,
            String callerId,
            String callerName,
            long startedAtMs,
            String recipientId,
            long sessionEpoch,
            long ringExpiresAtMs,
            CallMediaType mediaType,
            BooleanSupplier sessionIsCurrent) {
        return Maybe.create(emitter -> scheduler.execute(() -> {
            long now = clock.getAsLong();
            if (emitter.isDisposed()
                    || closed
                    || blank(callId)
                    || blank(conversationId)
                    || blank(callerId)
                    || blank(recipientId)
                    || startedAtMs <= 0L
                    || ringExpiresAtMs <= startedAtMs
                    || now >= ringExpiresAtMs
                    || !sessionIsCurrent.getAsBoolean()) {
                emitter.onComplete();
                return;
            }
            purgeExpiredTerminalCallIds(now);
            if (now < rejectNewPushUntilMs || terminalCallIds.containsKey(callId)) {
                emitter.onComplete();
                return;
            }
            ensureSignalingStarted();

            CallState state = currentSession.getState();
            boolean sameCall = callId.equals(currentSession.getCallId());
            if (sameCall && pushAdmission != null) {
                emitter.onComplete();
                return;
            }

            if (sameCall && state == CallState.INCOMING_RINGING
                    && currentSession.getDirection() == CallSession.Direction.INCOMING
                    && conversationId.equals(currentSession.getConversationId())
                    && callerId.equals(currentSession.getPeerUserId())) {
                long currentDeadline = ringDeadlineMs > 0L
                        ? Math.min(ringDeadlineMs, ringExpiresAtMs)
                        : ringExpiresAtMs;
                if (now >= currentDeadline) {
                    rememberTerminalCall(callId, now);
                    emitter.onComplete();
                    return;
                }
                pushAdmission = new PushAdmission(
                        callId, recipientId, sessionEpoch, currentDeadline, sessionIsCurrent);
                ringDeadlineMs = currentDeadline;
                scheduleRingTimeout(callId);
                emitter.onSuccess(currentSession);
                return;
            }

            if (isCallInProgress(state)) {
                rememberTerminalCall(callId, now);
                emitter.onComplete();
                return;
            }

            String name = callerName != null && !callerName.isBlank()
                    ? callerName
                    : unknownCallerDisplayName(callerId);
            CallMediaType resolvedMediaType = CallMediaType.orAudio(mediaType);
            boolean video = resolvedMediaType == CallMediaType.VIDEO;
            pushAdmission = new PushAdmission(
                    callId, recipientId, sessionEpoch, ringExpiresAtMs, sessionIsCurrent);
            ringDeadlineMs = ringExpiresAtMs;
            setSession(new CallSession(
                    callId,
                    conversationId,
                    callerId,
                    name,
                    CallSession.Direction.INCOMING,
                    CallState.PENDING_INCOMING,
                    null,
                    startedAtMs,
                    null,
                    false,
                    video,
                    resolvedMediaType,
                    video));
            cancelRingTimeout();
            ringTimeout = scheduler.schedule(
                    () -> {
                        if (isCurrentPushSession()) {
                            // Ring until the server-issued absolute deadline. The
                            // STOMP invite (when connected) or a CALL_ENDED push
                            // can cancel earlier; a push-only closed app still
                            // gets the full ring window like the caller does.
                            finishLocal(CallEndReason.MISSED, null);
                        }
                    },
                    Math.max(1L, ringExpiresAtMs - now));
            emitter.onSuccess(currentSession);
        }));
    }

    /** Current snapshot for consumers that must not wait for LiveData.postValue. */
    public CallSession currentSessionSnapshot() {
        return currentSession;
    }

    public boolean hasIncomingPushAdmission(String callId) {
        PushAdmission admission = pushAdmission;
        return admission != null && admission.callId.equals(callId);
    }

    public boolean isIncomingPushAdmissionCurrent(String callId) {
        PushAdmission admission = pushAdmission;
        if (admission == null || !admission.callId.equals(callId)
                || !callId.equals(currentSession.getCallId())) {
            return false;
        }
        if (!admission.sessionIsCurrent.getAsBoolean()) return false;
        return !isRinging(currentSession.getState())
                || clock.getAsLong() < admission.ringExpiresAtMs;
    }

    public boolean isIncomingPushAdmissionCurrent(
            String callId, String recipientId, long sessionEpoch, long ringExpiresAtMs) {
        PushAdmission admission = pushAdmission;
        return admission != null
                && admission.matches(callId, recipientId, sessionEpoch, ringExpiresAtMs)
                && isIncomingPushAdmissionCurrent(callId);
    }

    /** Returns the complete current push identity used to rebuild notification actions. */
    @Nullable
    public IncomingCallPushData currentIncomingPushData(String callId) {
        PushAdmission admission = pushAdmission;
        CallSession active = currentSession;
        if (admission == null
                || callId == null
                || !admission.callId.equals(callId)
                || !callId.equals(active.getCallId())
                || active.getDirection() != CallSession.Direction.INCOMING
                || (active.getState() != CallState.INCOMING_RINGING
                    && active.getState() != CallState.PENDING_INCOMING)
                || !isIncomingPushAdmissionCurrent(callId)) {
            return null;
        }
        return new IncomingCallPushData(
                active.getCallId(),
                active.getConversationId(),
                active.getPeerUserId(),
                active.getPeerDisplayName(),
                active.getStartedAtMs(),
                admission.recipientId,
                admission.ringExpiresAtMs,
                admission.sessionEpoch,
                active.getMediaType());
    }

    /**
     * Applies a terminal call state delivered by the server's high-priority
     * CALL_ENDED push, for a closed or push-only session whose STOMP
     * signalling was not connected. {@code ACCEPTED} means another device of
     * this account answered: it only clears a still-ringing local session and
     * is ignored by the device that is already connecting/active.
     */
    public void onPushCallEnded(@Nullable String callId, @Nullable String reasonText) {
        if (blank(callId) || blank(reasonText)) return;
        scheduler.execute(() -> {
            String reason = reasonText.trim().toUpperCase(java.util.Locale.ROOT);
            CallEndReason endReason = null;
            boolean acceptedElsewhere = "ACCEPTED".equals(reason);
            if (!acceptedElsewhere) {
                switch (reason) {
                    case "MISSED" -> endReason = CallEndReason.MISSED;
                    case "CANCELLED" -> endReason = CallEndReason.CANCELLED;
                    case "REJECTED" -> endReason = CallEndReason.REJECTED;
                    case "BUSY" -> endReason = CallEndReason.BUSY;
                    case "FAILED" -> endReason = CallEndReason.FAILED;
                    case "COMPLETED" -> endReason = CallEndReason.COMPLETED;
                    default -> {
                        return;
                    }
                }
            }
            // Remember the terminal id even if no local session exists yet, so
            // a delayed CALL_INVITE push cannot start a dead call afterwards.
            rememberTerminalCall(callId, clock.getAsLong());
            if (!matches(callId)
                    || currentSession.getDirection() != CallSession.Direction.INCOMING) {
                return;
            }
            CallState state = currentSession.getState();
            if (acceptedElsewhere) {
                if (isRinging(state)) {
                    finishFromServer(CallEndReason.COMPLETED, null);
                }
                return;
            }
            if (isRinging(state) || state == CallState.CONNECTING
                    || state == CallState.ACTIVE || state == CallState.RECONNECTING_NETWORK) {
                finishFromServer(endReason, null);
            }
        });
    }

    /** Rechecks the active push session after a TokenRefresher epoch/admission signal. */
    public void onSessionStateChanged() {
        scheduler.execute(() -> {
            PushAdmission admission = pushAdmission;
            if (admission != null && !admission.sessionIsCurrent.getAsBoolean()) {
                discardStalePushCall(admission);
            }
        });
    }

    /** Accepts the matching incoming call and starts the callee media setup. */
    public void accept(String callId) {
        acceptInternal(callId, false);
    }

    /** Answers a video offer as a voice call; the peer only receives an audio track. */
    public void acceptAsVoice(String callId) {
        acceptInternal(callId, true);
    }

    private void acceptInternal(String callId, boolean voiceOnly) {
        scheduler.execute(() -> {
            if (!canResolveIncomingCall(callId)) return;
            if (currentSession.getState() == CallState.PENDING_INCOMING
                    && !hasIncomingE2eeOffer(callId)) {
                // Push wake can surface Accept before the STOMP INVITE (and its
                // E2EE offer) arrives. Answering now would omit the E2EE handshake
                // and silently downgrade a call both sides support.
                deferPushAccept(callId, voiceOnly);
                return;
            }
            completeAccept(callId, voiceOnly);
        });
    }

    private boolean hasIncomingE2eeOffer(String callId) {
        IncomingE2eeOffer stored = incomingE2eeOffer;
        return stored != null && callId.equals(stored.callId);
    }

    /**
     * Parks a push-woken answer until its STOMP CALL_INVITE reveals the caller's
     * E2EE offer, within the same bounded window used for a parked ACCEPT.
     */
    private void deferPushAccept(String callId, boolean voiceOnly) {
        deferredAcceptCallId = callId;
        deferredAcceptVoiceOnly = voiceOnly;
        clearDeferredAcceptTimeout();
        transition(CallState.CONNECTING, null, currentSession.getAnsweredAtMs());
        deferredAcceptTimeout = scheduler.schedule(() -> {
            deferredAcceptTimeout = null;
            if (!callId.equals(deferredAcceptCallId) || !matches(callId)) return;
            clearDeferredAccept();
            finish(CallEndReason.FAILED, CallSignal.Type.REJECT,
                    new CallError(CallError.Code.NETWORK));
        }, PUSH_ACCEPT_DELIVERY_WINDOW_MS);
    }

    private void clearDeferredAcceptTimeout() {
        if (deferredAcceptTimeout != null) {
            deferredAcceptTimeout.cancel();
            deferredAcceptTimeout = null;
        }
    }

    private void clearDeferredAccept() {
        clearDeferredAcceptTimeout();
        deferredAcceptCallId = null;
        deferredAcceptVoiceOnly = false;
    }

    /** Sends the ACCEPT (with its E2EE answer when known) and starts media setup. */
    private void completeAccept(String callId, boolean voiceOnly) {
        if (voiceOnly && currentSession.getMediaType() == CallMediaType.VIDEO) {
            currentSession = currentSession.withMedia(CallMediaType.AUDIO, false);
            publishSession();
        }
        cancelRingTimeout();
        cancelReconnectGraceTimer();
        clearDeferredAccept();
        String conversationId = currentSession.getConversationId();
        IncomingE2eeOffer storedOffer = incomingE2eeOffer;
        CallSignal.E2ee offer = storedOffer != null && callId.equals(storedOffer.callId)
                ? storedOffer.offer : null;
        boolean compatible = CallE2ee.supportsAndroidMode(offer);
        boolean required = incomingE2eeRequired || (offer != null && offer.isRequired());
        CallSignal.E2ee answer = null;
        CallE2ee.Material material = null;
        if (compatible) {
            try {
                CallE2ee.Accepter accepter =
                        CallE2ee.prepareAccepter(conversationId, callId, offer);
                answer = accepter.getAnswer();
                material = accepter.getMaterial();
            } catch (CallE2ee.E2eeException | RuntimeException cryptoFailure) {
                answer = null;
                material = null;
                if (required) {
                    // Required E2EE cannot silently degrade to transport-only.
                    finishBeforeAccept(new CallError(CallError.Code.E2EE_FAILED));
                    return;
                }
            }
        }
        CallSignal acceptSignal = CallSignal.control(CallSignal.Type.ACCEPT, callId, answer);
        if (!sendSignal(conversationId, acceptSignal)
                && !parkPushAccept(callId, conversationId, acceptSignal)) {
            if (material != null) material.destroy();
            finishBeforeAccept(new CallError(CallError.Code.NETWORK));
            return;
        }
        clearIncomingE2eeOffer();
        if (material != null) {
            activeE2ee = new ActiveE2ee(callId, material);
        }
        transition(CallState.CONNECTING, null, currentSession.getAnsweredAtMs());
        if (material != null) {
            setSessionE2ee(CallSession.E2eeStatus.ACTIVE, material.getCode());
        } else {
            setSessionE2ee(CallSession.E2eeStatus.NONE, null);
        }
        beginMedia(callId, false);
    }

    /**
     * No ACCEPT was delivered yet (ringing or deferred push accept), so REJECT is
     * the terminal signal the server can apply to the still-RINGING call.
     */
    private void finishBeforeAccept(CallError error) {
        finish(CallEndReason.FAILED, CallSignal.Type.REJECT, error);
    }

    /**
     * A push-woken answer may race the STOMP reconnect started by the push
     * admission. Park the exact ACCEPT signal (including its e2ee answer) on the
     * connected-flush queue for a bounded window instead of failing on a closed
     * socket. STOMP-invited calls keep the fail-fast path.
     */
    private boolean parkPushAccept(String callId, String conversationId, CallSignal acceptSignal) {
        if (!isCurrentPushSession()) return false;
        pendingOutboundSignals.add(new QueuedOutboundSignal(
                conversationId,
                acceptSignal,
                safeDeadline(clock.getAsLong(), PUSH_ACCEPT_DELIVERY_WINDOW_MS)));
        pendingAcceptCallId = callId;
        clearPendingAcceptTimeout();
        pendingAcceptTimeout = scheduler.schedule(() -> {
            pendingAcceptTimeout = null;
            if (!callId.equals(pendingAcceptCallId)) return;
            pendingAcceptCallId = null;
            if (matches(callId) && currentSession.getState() == CallState.CONNECTING) {
                finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.NETWORK));
            }
        }, PUSH_ACCEPT_DELIVERY_WINDOW_MS);
        return true;
    }

    private void clearPendingAcceptTimeout() {
        if (pendingAcceptTimeout != null) {
            pendingAcceptTimeout.cancel();
            pendingAcceptTimeout = null;
        }
    }

    private void clearPendingAccept() {
        clearPendingAcceptTimeout();
        pendingAcceptCallId = null;
    }

    /** Declines the matching incoming call. */
    public void reject(String callId) {
        scheduler.execute(() -> {
            if (!canResolveIncomingCall(callId)) return;
            finish(CallEndReason.REJECTED, CallSignal.Type.REJECT, null);
        });
    }

    /** A delayed action for a different call must not invalidate the current push admission. */
    private boolean canResolveIncomingCall(String callId) {
        if (!matches(callId)) return false;
        if (isCurrentPushSession() && !isIncomingPushAdmissionCurrent(callId)) {
            discardStalePushCall(pushAdmission);
            return false;
        }
        return currentSession.getState() == CallState.INCOMING_RINGING
                || currentSession.getState() == CallState.PENDING_INCOMING;
    }

    /** Cancels an outgoing call that is still ringing. */
    public void cancel() {
        scheduler.execute(() -> {
            if (currentSession.getState() != CallState.OUTGOING_RINGING) return;
            finish(CallEndReason.CANCELLED, CallSignal.Type.CANCEL, null);
        });
    }

    /** Ends the current call, using CANCEL/REJECT while ringing and END after acceptance. */
    public void hangUp() {
        scheduler.execute(this::hangUpCurrent);
    }

    /** Ends only the identified call, including when the action waited in the scheduler queue. */
    public void hangUp(String callId) {
        scheduler.execute(() -> {
            if (matches(callId)) hangUpCurrent();
        });
    }

    private void hangUpCurrent() {
        CallState state = currentSession.getState();
        if (!isCallInProgress(state)) return;
        CallSignal.Type signalType =
                CallTerminalSignal.forLocalFailure(state, false).signalType();
        CallEndReason reason;
        if (state == CallState.OUTGOING_RINGING) {
            reason = CallEndReason.CANCELLED;
        } else if (state == CallState.INCOMING_RINGING || state == CallState.PENDING_INCOMING) {
            reason = CallEndReason.REJECTED;
        } else {
            reason = state == CallState.ACTIVE
                    ? CallEndReason.COMPLETED
                    : CallEndReason.CANCELLED;
        }
        finish(reason, signalType, null);
    }

    /** Changes the local microphone mute state. */
    public void setMuted(boolean muted) {
        scheduler.execute(() -> {
            if (!isCallInProgress(currentSession.getState())) return;
            currentSession = currentSession.withAudio(muted, currentSession.isSpeakerOn());
            publishSession();
            if (mediaEngine != null) mediaEngine.setMuted(muted);
        });
    }

    /** Changes the local audio output route. */
    public void setSpeaker(boolean speakerOn) {
        scheduler.execute(() -> {
            if (!isCallInProgress(currentSession.getState())) return;
            currentSession = currentSession.withAudio(currentSession.isMuted(), speakerOn);
            publishSession();
            if (mediaEngine != null) mediaEngine.setSpeaker(speakerOn);
        });
    }

    /** Enables or disables the local camera during a video call. */
    public void setCameraEnabled(boolean enabled) {
        scheduler.execute(() -> {
            if (!isCallInProgress(currentSession.getState())
                    || currentSession.getMediaType() != CallMediaType.VIDEO) return;
            currentSession = currentSession.withMedia(CallMediaType.VIDEO, enabled);
            publishSession();
            if (mediaEngine != null) mediaEngine.setCameraEnabled(enabled);
        });
    }

    /** Toggles between the front and back camera during a video call. */
    public void switchCamera() {
        scheduler.execute(() -> {
            if (!isCallInProgress(currentSession.getState())
                    || currentSession.getMediaType() != CallMediaType.VIDEO) return;
            if (mediaEngine != null) mediaEngine.switchCamera();
        });
    }

    /** Registers the UI video-sink listener; the engine replays current tracks on bind. */
    public void setCallVideoListener(@Nullable CallVideoListener listener) {
        scheduler.execute(() -> {
            videoListener = listener;
            if (listener != null && mediaEngine != null
                    && currentSession.getMediaType() == CallMediaType.VIDEO) {
                mediaEngine.replayVideoTracks();
            }
        });
    }

    /** Returns the observable session; every value is posted on the main thread. */
    public LiveData<CallSession> session() {
        return session;
    }

    /** Adds a listener whose callbacks are delivered on the main thread. */
    public void addListener(CallListener listener) {
        if (listener != null) listeners.add(listener);
    }

    /** Removes a listener previously registered with {@link #addListener(CallListener)}. */
    public void removeListener(CallListener listener) {
        if (listener != null) listeners.remove(listener);
    }

    /** Attaches the UI-owned audio engine used for the current or next call. */
    public void attachMediaEngine(CallMediaEngine mediaEngine) {
        scheduler.execute(() -> {
            if (this.mediaEngine == mediaEngine) return;
            if (this.mediaEngine != null) this.mediaEngine.stop();
            this.mediaEngine = mediaEngine;
            if (mediaEngine != null) {
                mediaEngine.setMuted(currentSession.isMuted());
                mediaEngine.setSpeaker(currentSession.isSpeakerOn());
                mediaEngine.setCameraEnabled(currentSession.isCameraOn());
            }
        });
    }

    /** Immediately aborts any live or pending call when an account logs out or loses session validity. */
    public void onSessionBoundary() {
        scheduler.execute(() -> {
            if (closed) return;
            cancelRingTimeout();
            cancelReconnectGraceTimer();
            clearPendingAccept();
            clearDeferredAccept();
            clearE2eeState();
            pendingSubscriptions.clear();
            pendingRemoteSignals.clear();
            pendingOutboundSignals.clear();
            terminalCallIds.clear();
            pushAdmission = null;
            ringDeadlineMs = 0L;
            reconnectResumeState = null;
            rejectNewPushUntilMs = 0L;
            if (isCallInProgress(currentSession.getState())) {
                rememberTerminalCall(currentSession.getCallId(), clock.getAsLong());
                stopMedia();
                transition(CallState.ENDED, CallEndReason.FAILED, currentSession.getAnsweredAtMs());
            } else {
                stopMedia();
                if (currentSession.getState() != CallState.IDLE) {
                    currentSession = CallSession.idle();
                    publishSession();
                }
            }
        });
    }

    @Override
    public void close() {
        scheduler.execute(() -> {
            if (closed) return;
            if (isCallInProgress(currentSession.getState())) {
                finishLocal(CallEndReason.FAILED, null);
            }
            closed = true;
            pendingSubscriptions.clear();
            cancelRingTimeout();
            clearDeferredAccept();
            clearE2eeState();
            stopMedia();
            signaling.stop();
            listeners.clear();
            if (scheduler instanceof AutoCloseable) {
                try {
                    ((AutoCloseable) scheduler).close();
                } catch (Exception ignored) {
                    // Teardown is best effort after the call is terminal.
                }
            }
            if (ioExecutor instanceof ExecutorService) {
                ((ExecutorService) ioExecutor).shutdownNow();
            }
        });
    }

    private void handleEvent(CallEvent event) {
        if (closed || event == null || event.getType() == null) return;
        if (event.getType() == CallEvent.Type.CALL_INVITE) {
            handleInvite(event);
            return;
        }
        if (event.getType() == CallEvent.Type.CALL_ERROR) {
            handleCallError(event);
            return;
        }
        if (isTerminalEvent(event.getType())) {
            rememberTerminalCall(event.getCallId(), clock.getAsLong());
        }
        if (isCurrentPushSession() && !isIncomingPushAdmissionCurrent(currentSession.getCallId())) {
            discardStalePushCall(pushAdmission);
            return;
        }
        if (!matches(event.getCallId()) || currentSession.getState() == CallState.ENDED) return;

        switch (event.getType()) {
            case CALL_ACCEPTED:
                if (currentSession.getState() == CallState.OUTGOING_RINGING) {
                    cancelRingTimeout();
                    handleOutgoingAccepted(event);
                } else if (isRinging(currentSession.getState())) {
                    // Another device of this account answered; stop ringing here.
                    finishFromServer(CallEndReason.COMPLETED, null);
                }
                break;
            case CALL_REJECTED:
                if (currentSession.getState() == CallState.OUTGOING_RINGING) {
                    finishFromServer(CallEndReason.REJECTED, null);
                } else if (isRinging(currentSession.getState())) {
                    finishFromServer(CallEndReason.REJECTED, null);
                }
                break;
            case CALL_CANCELLED:
                if (isRinging(currentSession.getState())) {
                    finishFromServer(CallEndReason.CANCELLED, null);
                }
                break;
            case CALL_BUSY:
                if (currentSession.getState() == CallState.OUTGOING_RINGING) {
                    finishFromServer(CallEndReason.BUSY, new CallError(CallError.Code.BUSY));
                } else if (isRinging(currentSession.getState())) {
                    finishFromServer(CallEndReason.BUSY, null);
                }
                break;
            case CALL_TIMEOUT:
                if (isRinging(currentSession.getState())) {
                    finishFromServer(CallEndReason.MISSED, null);
                }
                break;
            case CALL_ENDED:
                finishFromServer(parseEndReason(event.getReason()), null);
                break;
            case CALL_SDP:
            case CALL_ICE:
                handleRemoteSignal(event.getSignal());
                break;
            default:
                break;
        }
    }

    /**
     * Caller side of CALL_ACCEPTED: derive the E2EE material when the callee answered
     * with a valid matching android-v1 ACCEPT, fall back to transport-secure media when
     * the callee omitted e2ee, and fail closed with E2EE_FAILED on any invalid answer.
     */
    private void handleOutgoingAccepted(CallEvent event) {
        String callId = currentSession.getCallId();
        CallSignal signal = event.getSignal();
        CallSignal.E2ee accepted = signal == null ? null : signal.getE2ee();
        PendingCallerE2ee pending = pendingCallerE2ee;
        pendingCallerE2ee = null;
        boolean required = pendingCallerE2eeRequired;
        pendingCallerE2eeRequired = false;
        if (pending != null && !callId.equals(pending.callId)) {
            pending.invite.destroy();
            pending = null;
        }
        if (accepted == null) {
            if (pending != null) pending.invite.destroy();
            clearIncomingE2eeOffer();
            transition(CallState.CONNECTING, null, currentSession.getAnsweredAtMs());
            if (required) {
                // Required E2EE (conversation flag or required offer) never falls
                // back to transport media, even if a server omitted the e2ee field.
                finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.E2EE_FAILED));
                return;
            }
            setSessionE2ee(CallSession.E2eeStatus.NONE, null);
            beginMedia(callId, true);
            return;
        }
        if (pending == null) {
            // An E2EE ACCEPT for a call that never offered E2EE is a protocol violation.
            transition(CallState.CONNECTING, null, currentSession.getAnsweredAtMs());
            finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.E2EE_FAILED));
            return;
        }
        CallE2ee.Material material;
        try {
            material = CallE2ee.completeCaller(pending.invite,
                    currentSession.getConversationId(), callId, accepted);
        } catch (CallE2ee.E2eeException | RuntimeException failure) {
            pending.invite.destroy();
            transition(CallState.CONNECTING, null, currentSession.getAnsweredAtMs());
            finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.E2EE_FAILED));
            return;
        }
        activeE2ee = new ActiveE2ee(callId, material);
        transition(CallState.CONNECTING, null, currentSession.getAnsweredAtMs());
        setSessionE2ee(CallSession.E2eeStatus.ACTIVE, material.getCode());
        beginMedia(callId, true);
    }

    private void handleInvite(CallEvent event) {
        String callId = event.getCallId();
        if (blank(callId) || blank(event.getConversationId()) || blank(event.getFromUserId())) return;
        long now = clock.getAsLong();
        purgeExpiredTerminalCallIds(now);
        if (now < rejectNewPushUntilMs || terminalCallIds.containsKey(callId)) return;
        if (isCurrentPushSession() && !isIncomingPushAdmissionCurrent(currentSession.getCallId())) {
            discardStalePushCall(pushAdmission);
            return;
        }
        CallSignal signal = event.getSignal();
        CallSignal.E2ee offer = signal == null ? null : signal.getE2ee();
        boolean compatible = CallE2ee.supportsAndroidMode(offer);
        boolean required = event.isE2eeEnabled() || (offer != null && offer.isRequired());
        if (callId.equals(deferredAcceptCallId)) {
            if (!callId.equals(currentSession.getCallId())
                    || !event.getConversationId().equals(currentSession.getConversationId())
                    || !event.getFromUserId().equals(currentSession.getPeerUserId())) {
                return;
            }
            boolean voiceOnly = deferredAcceptVoiceOnly;
            clearDeferredAccept();
            if (required && !compatible) {
                // This push-woken answer was waiting for the invite; the offer
                // demands an E2EE mode this build cannot speak. Nothing was sent yet.
                finishBeforeAccept(new CallError(CallError.Code.E2EE_FAILED));
                return;
            }
            CallMediaType inviteMedia = voiceOnly ? CallMediaType.AUDIO : mediaTypeOf(event);
            currentSession = currentSession.withMedia(
                    inviteMedia, inviteMedia == CallMediaType.VIDEO);
            if (offer != null) {
                incomingE2eeOffer = new IncomingE2eeOffer(callId, offer);
                incomingE2eeRequired = required;
            }
            if (compatible) {
                currentSession = currentSession.withE2ee(CallSession.E2eeStatus.NEGOTIATING, null);
            }
            publishSession();
            completeAccept(callId, voiceOnly);
            return;
        }
        if (required && !compatible) {
            if (callId.equals(currentSession.getCallId())
                    && !isRinging(currentSession.getState())) {
                // Late/duplicate INVITE for a call already answered or active here.
                return;
            }
            // E2EE is required but this device cannot speak any offered mode. Ignore
            // silently (no ring, no decline) so another device on the account can answer.
            dropIncompatibleRequiredInvite(callId, now);
            return;
        }
        if (callId.equals(currentSession.getCallId())) {
            if (!event.getConversationId().equals(currentSession.getConversationId())
                    || !event.getFromUserId().equals(currentSession.getPeerUserId())) {
                return;
            }
            if (currentSession.getState() == CallState.PENDING_INCOMING) {
                cancelRingTimeout();
                transition(CallState.INCOMING_RINGING, null, null);
                CallMediaType inviteMedia = mediaTypeOf(event);
                boolean mediaChanged = inviteMedia != currentSession.getMediaType();
                if (mediaChanged) {
                    // The signaling INVITE is authoritative when the push data
                    // predates or lacks the call's media kind.
                    currentSession = currentSession.withMedia(
                            inviteMedia, inviteMedia == CallMediaType.VIDEO);
                }
                if (offer != null) {
                    incomingE2eeOffer = new IncomingE2eeOffer(callId, offer);
                    incomingE2eeRequired = required;
                }
                if (compatible) {
                    currentSession = currentSession.withE2ee(
                            CallSession.E2eeStatus.NEGOTIATING, null);
                }
                if (mediaChanged || offer != null) publishSession();
                scheduleRingTimeout(callId);
                String fallbackName = currentSession.getPeerDisplayName() != null
                        ? currentSession.getPeerDisplayName()
                        : unknownCallerDisplayName(event.getFromUserId());
                resolveIncomingPeerName(callId, event.getConversationId(), event.getFromUserId(), fallbackName);
            }
            return;
        }

        CallState state = currentSession.getState();
        if (state == CallState.OUTGOING_RINGING || state == CallState.PENDING_INCOMING) {
            // A server-delivered INVITE is the server's glare winner; the local call yields
            // with the terminal signal its own role allows (caller CANCELs, callee REJECTs).
            CallSignal.Type glareSignal =
                    CallTerminalSignal.forLocalFailure(state, false).signalType();
            if (glareSignal != null) {
                send(currentSession.getConversationId(), glareSignal, currentSession.getCallId());
            }
            cancelRingTimeout();
            pendingRemoteSignals.clear();
        } else if (isCallInProgress(state)) {
            return;
        }

        pushAdmission = null;
        clearE2eeState();
        ringDeadlineMs = safeDeadline(clock.getAsLong(), ringTimeoutMs);
        String fallbackName = unknownCallerDisplayName(event.getFromUserId());
        CallMediaType mediaType = mediaTypeOf(event);
        boolean video = mediaType == CallMediaType.VIDEO;
        if (offer != null) {
            incomingE2eeOffer = new IncomingE2eeOffer(callId, offer);
            incomingE2eeRequired = required;
        }
        setSession(new CallSession(
                callId,
                event.getConversationId(),
                event.getFromUserId(),
                fallbackName,
                CallSession.Direction.INCOMING,
                CallState.INCOMING_RINGING,
                null,
                parseTimestamp(event.getServerTs(), clock.getAsLong()),
                null,
                false,
                video,
                mediaType,
                video,
                compatible ? CallSession.E2eeStatus.NEGOTIATING : CallSession.E2eeStatus.NONE,
                null));
        scheduleRingTimeout(callId);
        resolveIncomingPeerName(callId, event.getConversationId(), event.getFromUserId(), fallbackName);
    }

    /**
     * Drops this device's ring for an invite that requires E2EE but offers no mode
     * this build supports. No terminal signal is sent: the call stays alive for the
     * account's other devices. The call id is remembered locally to ignore replays.
     */
    private void dropIncompatibleRequiredInvite(String callId, long now) {
        rememberTerminalCall(callId, now);
        if (!callId.equals(currentSession.getCallId())) return;
        cancelRingTimeout();
        cancelReconnectGraceTimer();
        clearPendingAccept();
        clearDeferredAccept();
        pendingRemoteSignals.clear();
        pendingOutboundSignals.clear();
        clearE2eeState();
        pushAdmission = null;
        ringDeadlineMs = 0L;
        currentSession = CallSession.idle();
        publishSession();
    }

    private static CallMediaType mediaTypeOf(CallEvent event) {
        CallSignal signal = event.getSignal();
        return signal == null ? CallMediaType.AUDIO : CallMediaType.orAudio(signal.getMediaType());
    }

    private void resolveIncomingPeerName(
            String callId,
            String conversationId,
            String peerUserId,
            String fallbackName) {
        try {
            ioExecutor.execute(() -> {
                try {
                    peerNameResolver.resolve(conversationId, peerUserId, displayName ->
                            scheduler.execute(() -> updateIncomingPeerName(
                                    callId, conversationId, peerUserId, fallbackName, displayName)));
                } catch (RuntimeException ignored) {
                    // The already-published localized fallback remains safe if local lookup fails.
                }
            });
        } catch (RuntimeException ignored) {
            // The already-published localized fallback remains safe if the IO executor is unavailable.
        }
    }

    private void updateIncomingPeerName(
            String callId,
            String conversationId,
            String peerUserId,
            String fallbackName,
            String displayName) {
        if (!matches(callId) || currentSession.getState() == CallState.ENDED
                || currentSession.getDirection() != CallSession.Direction.INCOMING
                || !same(conversationId, currentSession.getConversationId())
                || !same(peerUserId, currentSession.getPeerUserId())) return;
        String safeName = safeDisplayName(displayName, peerUserId);
        if (safeName == null) safeName = fallbackName;
        if (same(safeName, currentSession.getPeerDisplayName())) return;
        currentSession = currentSession.withPeerDisplayName(safeName);
        publishSession();
    }

    private String unknownCallerDisplayName(String peerUserId) {
        String fallback = null;
        try {
            fallback = peerNameResolver.unknownCallerDisplayName();
        } catch (RuntimeException ignored) {
            // Fall through to a neutral non-identifier label.
        }
        String safeFallback = safeDisplayName(fallback, peerUserId);
        return safeFallback == null ? "Unknown caller" : safeFallback;
    }

    private static String safeDisplayName(String displayName, String peerUserId) {
        if (blank(displayName)) return null;
        String value = displayName.trim();
        if (!blank(peerUserId) && peerUserId.trim().equalsIgnoreCase(value)) return null;
        return value;
    }

    private static boolean same(String left, String right) {
        return left != null && left.equals(right);
    }

    private static CallPeerNameResolver fallbackOnlyNameResolver() {
        return new CallPeerNameResolver() {
            @Override
            public String unknownCallerDisplayName() {
                return "Unknown caller";
            }

            @Override
            public void resolve(String conversationId, String peerUserId, Callback callback) {
                if (callback != null) callback.onResolved(null);
            }
        };
    }

    private void handleCallError(CallEvent event) {
        // Errors without a callId never reach this client (dropped upstream);
        // a delayed error from an earlier SEND must not end a newer call.
        if (!matches(event.getCallId())) return;
        CallError error = CallError.fromServerCode(event.getErrorCode());
        notifyError(error);
        if (isCallInProgress(currentSession.getState())) {
            finishFromServer(error.getCode() == CallError.Code.BUSY
                    ? CallEndReason.BUSY
                    : CallEndReason.FAILED, null);
        }
    }

    private void handleRemoteSignal(CallSignal signal) {
        if (signal == null || !matches(signal.getCallId())) return;
        CallState state = currentSession.getState();
        if (state != CallState.CONNECTING && state != CallState.ACTIVE
                && state != CallState.RECONNECTING_NETWORK) return;
        if (mediaEngine == null || !mediaStarted) {
            pendingRemoteSignals.add(signal);
            return;
        }
        // While roaming the peer's re-offer/candidates are buffered, not dropped:
        // the reconnect path replays them once media is live again.
        if (state == CallState.RECONNECTING_NETWORK) {
            pendingRemoteSignals.add(signal);
            return;
        }
        deliverRemoteSignal(signal);
    }

    private void deliverRemoteSignal(CallSignal signal) {
        if (mediaEngine == null) return;
        try {
            if (signal.getType() == CallSignal.Type.SDP && signal.getSdp() != null) {
                mediaEngine.onRemoteSdp(signal.getSdp());
            } else if (signal.getType() == CallSignal.Type.ICE && signal.getCandidate() != null) {
                mediaEngine.onRemoteIce(signal.getCandidate());
            }
        } catch (RuntimeException exception) {
            finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.MEDIA_UNAVAILABLE));
        }
    }

    private void beginMedia(String callId, boolean isCaller) {
        if (mediaStartPending || mediaStarted) return;
        if (mediaEngine == null) {
            finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.MEDIA_UNAVAILABLE));
            return;
        }
        mediaStartPending = true;
        ioExecutor.execute(() -> {
            CallRepository.Result<IceConfig> result;
            try {
                result = iceConfigSource.load();
            } catch (RuntimeException exception) {
                result = CallRepository.Result.failure(new CallError(CallError.Code.NETWORK));
            }
            CallRepository.Result<IceConfig> finalResult = result;
            scheduler.execute(() -> finishMediaStart(callId, isCaller, finalResult));
        });
    }

    private void finishMediaStart(
            String callId,
            boolean isCaller,
            CallRepository.Result<IceConfig> result) {
        if (!matches(callId)) return;
        mediaStartPending = false;
        if (currentSession.getState() != CallState.CONNECTING) return;
        if (result == null || !result.isSuccess() || result.getValue() == null) {
            CallError error = result == null || result.getError() == null
                    ? new CallError(CallError.Code.NETWORK)
                    : result.getError();
            finishLocal(CallEndReason.FAILED, error);
            return;
        }
        if (mediaEngine == null) {
            finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.MEDIA_UNAVAILABLE));
            return;
        }
        String startedCallId = currentSession.getCallId();
        CallMediaType mediaType = currentSession.getMediaType();
        CallE2ee.Material e2ee = activeE2eeMaterialFor(startedCallId);
        try {
            mediaEngine.start(isCaller, mediaType, result.getValue(), e2ee, new CallMediaEngine.Listener() {
                @Override
                public void onLocalSdp(CallSignal.Sdp sdp) {
                    scheduler.execute(() -> sendLocalSignal(startedCallId, CallSignal.Type.SDP, sdp, null));
                }

                @Override
                public void onLocalIce(CallSignal.IceCandidate candidate) {
                    scheduler.execute(() -> sendLocalSignal(startedCallId, CallSignal.Type.ICE, null, candidate));
                }

                @Override
                public void onConnected() {
                    scheduler.execute(() -> markConnected(startedCallId));
                }

                @Override
                public void onFailed(String reason) {
                    scheduler.execute(() -> {
                        if (matches(startedCallId) && isCallInProgress(currentSession.getState())) {
                            finishLocal(CallEndReason.FAILED,
                                    new CallError(CallError.Code.MEDIA_UNAVAILABLE));
                        }
                    });
                }

                @Override
                public void onE2eeFailed() {
                    scheduler.execute(() -> {
                        if (matches(startedCallId) && isCallInProgress(currentSession.getState())) {
                            finishLocal(CallEndReason.FAILED,
                                    new CallError(CallError.Code.E2EE_FAILED));
                        }
                    });
                }

                @Override
                public void onCameraUnavailable() {
                    scheduler.execute(() -> {
                        if (!matches(startedCallId)
                                || !isCallInProgress(currentSession.getState())
                                || currentSession.getMediaType() != CallMediaType.VIDEO
                                || !currentSession.isCameraOn()) return;
                        currentSession = currentSession.withMedia(CallMediaType.VIDEO, false);
                        publishSession();
                    });
                }

                @Override
                public void onLocalVideoTrack(Object videoTrack, boolean frontFacing) {
                    postToMain(() -> {
                        CallVideoListener listener = videoListener;
                        if (listener != null) listener.onLocalVideoTrack(videoTrack, frontFacing);
                    });
                }

                @Override
                public void onRemoteVideoTrack(Object videoTrack) {
                    postToMain(() -> {
                        CallVideoListener listener = videoListener;
                        if (listener != null) listener.onRemoteVideoTrack(videoTrack);
                    });
                }
            });
            mediaStarted = true;
            mediaStartedAsCaller = isCaller;
            mediaEngine.setMuted(currentSession.isMuted());
            mediaEngine.setSpeaker(currentSession.isSpeakerOn());
            mediaEngine.setCameraEnabled(currentSession.isCameraOn());
            List<CallSignal> queued = new ArrayList<>(pendingRemoteSignals);
            pendingRemoteSignals.clear();
            for (CallSignal pending : queued) deliverRemoteSignal(pending);
        } catch (RuntimeException exception) {
            finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.MEDIA_UNAVAILABLE));
        }
    }

    private void cancelReconnectGraceTimer() {
        if (reconnectGraceTimer != null) {
            reconnectGraceTimer.cancel();
            reconnectGraceTimer = null;
        }
    }

    private void sendLocalSignal(
            String callId,
            CallSignal.Type type,
            CallSignal.Sdp sdp,
            CallSignal.IceCandidate candidate) {
        if (!matches(callId)) return;
        CallState state = currentSession.getState();
        if (state != CallState.CONNECTING
                && state != CallState.ACTIVE
                && state != CallState.RECONNECTING_NETWORK) return;
        CallSignal signal = new CallSignal(type, callId, sdp, candidate);
        String conversationId = currentSession.getConversationId();
        if (state != CallState.RECONNECTING_NETWORK) {
            if (signaling.send(conversationId, signal)) return;
            if (state != CallState.ACTIVE || type != CallSignal.Type.ICE) {
                finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.NETWORK));
                return;
            }
            // A candidate can hit the closed socket before its disconnect callback is delivered.
            handleSignalingDisconnected();
        }
        pendingOutboundSignals.add(new QueuedOutboundSignal(conversationId, signal, Long.MAX_VALUE));
    }

    private void markConnected(String callId) {
        if (!matches(callId)) return;
        CallState state = currentSession.getState();
        if (state != CallState.CONNECTING && state != CallState.RECONNECTING_NETWORK) return;
        mediaConnected = true;
        if (state == CallState.CONNECTING) {
            transition(CallState.ACTIVE, null, clock.getAsLong());
        }
    }

    private void handleSignalingDisconnected() {
        if (closed) return;
        CallState droppedState = currentSession.getState();
        if (droppedState == CallState.ACTIVE || droppedState == CallState.CONNECTING) {
            // CONNECTING is mid-ICE-setup with its own engine timeout; a brief
            // transport blip must not kill a call that would connect a second later.
            reconnectResumeState = droppedState;
            transition(CallState.RECONNECTING_NETWORK, null, currentSession.getAnsweredAtMs());
            cancelReconnectGraceTimer();
            // An established call can keep media alive through Android's validated-network
            // handoff. Let signaling return within the established ICE recovery window.
            long graceMs = droppedState == CallState.ACTIVE
                    ? ACTIVE_SIGNALING_GRACE_MS : CONNECTING_SIGNALING_GRACE_MS;
            reconnectGraceTimer = scheduler.schedule(() -> {
                if (currentSession.getState() == CallState.RECONNECTING_NETWORK) {
                    finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.NETWORK));
                }
            }, graceMs);
        } else if (currentSession.getState() == CallState.OUTGOING_RINGING) {
            // An outgoing ring needs signaling to carry the INVITE/answer; a push-backed
            // incoming ring keeps its server-issued deadline and terminal pushes even
            // while STOMP reconnects, so a transient socket drop must not silence it.
            finishLocal(CallEndReason.FAILED, new CallError(CallError.Code.NETWORK));
        }
    }

    private void handleSignalingConnected() {
        if (currentSession.getState() == CallState.RECONNECTING_NETWORK) {
            cancelReconnectGraceTimer();
            CallState resumeState = reconnectResumeState == CallState.CONNECTING
                    ? CallState.CONNECTING : CallState.ACTIVE;
            // Media is P2P and may have finished ICE setup during the blip; a
            // remembered connect means the call is already live and resumes
            // straight into ACTIVE — and its fresh ICE must not be restarted.
            boolean mediaCameUpDuringBlip = mediaConnected && resumeState == CallState.CONNECTING;
            if (mediaCameUpDuringBlip) {
                transition(CallState.ACTIVE, null, clock.getAsLong());
            } else {
                transition(resumeState, null, currentSession.getAnsweredAtMs());
            }
            if (resumeState == CallState.ACTIVE && mediaEngine != null && mediaStartedAsCaller) {
                mediaEngine.restartIce();
            }
            if (!mediaConnected && !mediaStarted && resumeState == CallState.CONNECTING) {
                // The ICE-config load that was in flight when the transport dropped
                // is discarded by finishMediaStart; re-drive it or the call sits in
                // CONNECTING forever with no engine and no timeout.
                beginMedia(currentSession.getCallId(),
                        currentSession.getDirection() == CallSession.Direction.OUTGOING);
            }
            List<CallSignal> queuedRemote = new ArrayList<>(pendingRemoteSignals);
            pendingRemoteSignals.clear();
            for (CallSignal pending : queuedRemote) deliverRemoteSignal(pending);
        }
        // Also outside RECONNECTING_NETWORK: a cold-start decline parks its terminal
        // signal before the transport is up and expects it on this callback.
        flushPendingOutboundSignals();
    }

    /**
     * Relays queued outbound signals once the transport is open again. Terminal
     * signals parked by {@link #sendSafely} expire with their delivery window; roaming
     * media frames ({@code Long.MAX_VALUE}) never do.
     */
    private void flushPendingOutboundSignals() {
        if (pendingOutboundSignals.isEmpty()) return;
        long now = clock.getAsLong();
        List<QueuedOutboundSignal> queued = new ArrayList<>(pendingOutboundSignals);
        pendingOutboundSignals.clear();
        for (QueuedOutboundSignal item : queued) {
            if (item.expiresAtMs <= now) {
                LOGGER.warning("terminal-signal=" + item.signal.getType()
                        + " delivery-window-closed callId=" + idPrefix(item.signal.getCallId()));
                continue;
            }
            boolean delivered;
            try {
                delivered = signaling.send(item.conversationId, item.signal);
            } catch (RuntimeException exception) {
                delivered = false;
            }
            if (!delivered) {
                pendingOutboundSignals.add(item);
            } else if (item.signal.getType() == CallSignal.Type.ACCEPT
                    && item.signal.getCallId() != null
                    && item.signal.getCallId().equals(pendingAcceptCallId)) {
                clearPendingAccept();
            }
        }
    }

    private boolean send(String conversationId, CallSignal.Type type, String callId) {
        return sendSignal(conversationId, CallSignal.control(type, callId));
    }

    private boolean sendSignal(String conversationId, CallSignal signal) {
        ensureSignalingStarted();
        return signaling.send(conversationId, signal);
    }

    /** Best-effort terminal signal. A dropping transport must not lose the decision:
     *  while it cannot send now, the control frame is parked for one short delivery
     *  window ({@link #TERMINAL_SIGNAL_DELIVERY_WINDOW_MS}) and flushed once the
     *  signaling transport reconnects. A throwing transport must not hold the
     *  terminal state open either. */
    private boolean sendSafely(String conversationId, CallSignal.Type type, String callId) {
        boolean sent;
        try {
            sent = send(conversationId, type, callId);
        } catch (RuntimeException exception) {
            sent = false;
        }
        if (sent) {
            return true;
        }
        pendingOutboundSignals.add(new QueuedOutboundSignal(
                conversationId,
                CallSignal.control(type, callId),
                safeDeadline(clock.getAsLong(), TERMINAL_SIGNAL_DELIVERY_WINDOW_MS)));
        // Signal type and call-id prefix only; never peer ids, names or tokens.
        LOGGER.warning("terminal-signal=" + type + " parked-for-reconnect callId=" + idPrefix(callId));
        return false;
    }

    private static String idPrefix(String callId) {
        return callId == null ? "none" : callId.substring(0, Math.min(8, callId.length()));
    }

    /**
     * Ends the call for a local reason. The terminal signal sent to the server is decided in
     * one place by {@link CallTerminalSignal}; sending stays best-effort on the state executor.
     */
    private void finishLocal(CallEndReason reason, @Nullable CallError error) {
        finish(reason,
                CallTerminalSignal.forLocalFailure(currentSession.getState(), false).signalType(),
                error);
    }

    /** Ends the call because an inbound server event already ended it; nothing is echoed back. */
    private void finishFromServer(CallEndReason reason, @Nullable CallError error) {
        finish(reason,
                CallTerminalSignal.forLocalFailure(currentSession.getState(), true).signalType(),
                error);
    }

    private void finish(CallEndReason reason, CallSignal.Type signalType, CallError error) {
        if (!isCallInProgress(currentSession.getState())) return;
        if (isCurrentPushSession()) {
            PushAdmission admission = pushAdmission;
            boolean sessionCurrent = admission != null && admission.sessionIsCurrent.getAsBoolean();
            boolean deadlineExpired = admission != null
                    && isRinging(currentSession.getState())
                    && clock.getAsLong() >= admission.ringExpiresAtMs;
            if (!sessionCurrent || (deadlineExpired && reason != CallEndReason.MISSED)) {
                discardStalePushCall(admission);
                return;
            }
        }
        CallSession old = currentSession;
        rememberTerminalCall(old.getCallId(), clock.getAsLong());
        // Drop this call's reconnect backlog before parking its terminal signal below,
        // or the wipe would undo the park the very next line.
        cancelRingTimeout();
        cancelReconnectGraceTimer();
        clearPendingAccept();
        clearDeferredAccept();
        clearE2eeState();
        mediaStartPending = false;
        pendingRemoteSignals.clear();
        pendingOutboundSignals.clear();
        boolean sent = signalType == null
                || sendSafely(old.getConversationId(), signalType, old.getCallId());
        stopMedia();
        ringDeadlineMs = 0L;
        transition(CallState.ENDED, reason, old.getAnsweredAtMs());
        if (error != null) {
            notifyError(error);
        } else if (!sent && shouldNotifyTerminalError(reason)) {
            notifyError(new CallError(CallError.Code.NETWORK));
        }
    }

    /**
     * Terminal-error policy: an error object always reaches the UI. An undelivered
     * terminal signal is raised as a network error only when the call failed on its
     * own; a user-chosen COMPLETED/CANCELLED/REJECTED end and a benign MISSED/BUSY
     * must not raise a fake network-error dialog — the server's own ring timeout
     * covers the silently missed REJECT/CANCEL.
     */
    public static boolean shouldNotifyTerminalError(CallEndReason reason) {
        return reason == CallEndReason.FAILED;
    }

    private void transition(CallState state, CallEndReason reason, Long answeredAtMs) {
        CallSession old = currentSession;
        boolean terminal = state == CallState.ENDED || state == CallState.IDLE;
        currentSession = new CallSession(
                old.getCallId(),
                old.getConversationId(),
                old.getPeerUserId(),
                old.getPeerDisplayName(),
                old.getDirection(),
                state,
                reason,
                old.getStartedAtMs(),
                answeredAtMs,
                old.isMuted(),
                old.isSpeakerOn(),
                old.getMediaType(),
                old.isCameraOn(),
                terminal ? CallSession.E2eeStatus.NONE : old.getE2eeStatus(),
                terminal ? null : old.getE2eeCode());
        publishSession();
    }

    /** Replaces the session's E2EE status/code and publishes only when it changed. */
    private void setSessionE2ee(CallSession.E2eeStatus status, @Nullable String code) {
        CallSession.E2eeStatus resolved = status == null ? CallSession.E2eeStatus.NONE : status;
        String resolvedCode = resolved == CallSession.E2eeStatus.ACTIVE ? code : null;
        if (currentSession.getE2eeStatus() == resolved
                && java.util.Objects.equals(currentSession.getE2eeCode(), resolvedCode)) {
            return;
        }
        currentSession = currentSession.withE2ee(resolved, resolvedCode);
        publishSession();
    }

    /** Drops pending/active call E2EE state and wipes any held key material. */
    private void clearE2eeState() {
        PendingCallerE2ee pending = pendingCallerE2ee;
        pendingCallerE2ee = null;
        pendingCallerE2eeRequired = false;
        if (pending != null) pending.invite.destroy();
        incomingE2eeOffer = null;
        incomingE2eeRequired = false;
        ActiveE2ee active = activeE2ee;
        activeE2ee = null;
        if (active != null) active.material.destroy();
    }

    private void clearIncomingE2eeOffer() {
        incomingE2eeOffer = null;
        incomingE2eeRequired = false;
    }

    @Nullable
    private CallE2ee.Material activeE2eeMaterialFor(String callId) {
        ActiveE2ee active = activeE2ee;
        return active != null && active.callId.equals(callId) ? active.material : null;
    }

    private void setSession(CallSession next) {
        currentSession = next;
        publishSession();
    }

    private void postToMain(Runnable task) {
        if (publishToAndroid && mainHandler != null) mainHandler.post(task);
    }

    private void publishSession() {
        if (!publishToAndroid) return;
        session.postValue(currentSession);
        for (CallListener listener : listeners) {
            CallSession value = currentSession;
            mainHandler.post(() -> {
                if (listeners.contains(listener)) listener.onCallChanged(value);
            });
        }
    }

    private void notifyError(CallError error) {
        if (!publishToAndroid) return;
        for (CallListener listener : listeners) {
            mainHandler.post(() -> {
                if (listeners.contains(listener)) listener.onCallError(error);
            });
        }
    }

    private void scheduleRingTimeout(String callId) {
        cancelRingTimeout();
        if (ringDeadlineMs <= 0L) {
            ringDeadlineMs = safeDeadline(clock.getAsLong(), ringTimeoutMs);
        }
        long delayMs = Math.max(0L, ringDeadlineMs - clock.getAsLong());
        ringTimeout = scheduler.schedule(() -> {
            if (matches(callId) && (currentSession.getState() == CallState.OUTGOING_RINGING
                    || currentSession.getState() == CallState.INCOMING_RINGING)) {
                finishLocal(CallEndReason.MISSED, null);
            }
        }, delayMs);
    }

    private void cancelRingTimeout() {
        if (ringTimeout != null) {
            ringTimeout.cancel();
            ringTimeout = null;
        }
    }

    private void stopMedia() {
        clearE2eeState();
        boolean wasStarted = mediaStarted;
        mediaStarted = false;
        mediaConnected = false;
        mediaStartedAsCaller = false;
        reconnectResumeState = null;
        mediaStartPending = false;
        if (!wasStarted || mediaEngine == null) {
            return;
        }
        try {
            mediaEngine.stop();
        } catch (RuntimeException ignored) {
            // A terminal state must not be held open by engine teardown.
        }
        mediaEngine = null;
    }

    private boolean matches(String callId) {
        return callId != null && callId.equals(currentSession.getCallId());
    }

    private boolean isCurrentPushSession() {
        PushAdmission admission = pushAdmission;
        return admission != null && admission.callId.equals(currentSession.getCallId());
    }

    private void discardStalePushCall(@Nullable PushAdmission admission) {
        if (admission == null || pushAdmission != admission) return;
        pushAdmission = null;
        rememberTerminalCall(admission.callId, clock.getAsLong());
        if (!admission.callId.equals(currentSession.getCallId())) return;
        cancelRingTimeout();
        cancelReconnectGraceTimer();
        clearPendingAccept();
        clearDeferredAccept();
        clearE2eeState();
        pendingRemoteSignals.clear();
        pendingOutboundSignals.clear();
        stopMedia();
        ringDeadlineMs = 0L;
        currentSession = CallSession.idle();
        publishSession();
    }

    private void rememberTerminalCall(String callId, long now) {
        if (blank(callId)) return;
        purgeExpiredTerminalCallIds(now);
        long expiresAt = safeDeadline(now, PUSH_REPLAY_WINDOW_MS);
        PushAdmission admission = pushAdmission;
        if (admission != null && callId.equals(admission.callId)) {
            expiresAt = Math.max(expiresAt, admission.ringExpiresAtMs);
        }
        terminalCallIds.put(callId, expiresAt);
        while (terminalCallIds.size() > MAX_TERMINAL_CALL_IDS) {
            rejectNewPushUntilMs = Math.max(
                    rejectNewPushUntilMs, safeDeadline(now, PUSH_REPLAY_WINDOW_MS));
            String oldest = terminalCallIds.keySet().iterator().next();
            terminalCallIds.remove(oldest);
        }
    }

    private void purgeExpiredTerminalCallIds(long now) {
        terminalCallIds.entrySet().removeIf(entry -> entry.getValue() <= now);
    }

    private static boolean isTerminalEvent(CallEvent.Type type) {
        return type == CallEvent.Type.CALL_REJECTED
                || type == CallEvent.Type.CALL_CANCELLED
                || type == CallEvent.Type.CALL_BUSY
                || type == CallEvent.Type.CALL_TIMEOUT
                || type == CallEvent.Type.CALL_ENDED;
    }

    private static long safeDeadline(long startedAtMs, long durationMs) {
        try {
            return Math.addExact(startedAtMs, durationMs);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    public static boolean isCallInProgress(CallState state) {
        return state == CallState.OUTGOING_RINGING
                || state == CallState.INCOMING_RINGING
                || state == CallState.PENDING_INCOMING
                || state == CallState.CONNECTING
                || state == CallState.ACTIVE
                || state == CallState.RECONNECTING_NETWORK;
    }

    private static boolean isRinging(CallState state) {
        return state == CallState.OUTGOING_RINGING
                || state == CallState.INCOMING_RINGING
                || state == CallState.PENDING_INCOMING;
    }

    private static CallEndReason parseEndReason(String reason) {
        if (reason == null) return CallEndReason.FAILED;
        try {
            return CallEndReason.valueOf(reason.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return CallEndReason.FAILED;
        }
    }

    private static long parseTimestamp(String timestamp, long fallback) {
        if (timestamp == null) return fallback;
        try {
            return java.time.Instant.parse(timestamp).toEpochMilli();
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public CallSession currentSessionForTest() {
        return currentSession;
    }

    private static final class PushAdmission {
        public final String callId;
        public final String recipientId;
        public final long sessionEpoch;
        public final long ringExpiresAtMs;
        public final BooleanSupplier sessionIsCurrent;

        public PushAdmission(
                String callId,
                String recipientId,
                long sessionEpoch,
                long ringExpiresAtMs,
                BooleanSupplier sessionIsCurrent) {
            this.callId = callId;
            this.recipientId = recipientId;
            this.sessionEpoch = sessionEpoch;
            this.ringExpiresAtMs = ringExpiresAtMs;
            this.sessionIsCurrent = sessionIsCurrent;
        }

        public boolean matches(String callId, String recipientId, long sessionEpoch, long ringExpiresAtMs) {
            return this.callId.equals(callId)
                    && this.recipientId.equals(recipientId)
                    && this.sessionEpoch == sessionEpoch
                    && this.ringExpiresAtMs == ringExpiresAtMs;
        }
    }

    private static ExecutorService newIoExecutor() {
        return Executors.newSingleThreadExecutor(daemonThreadFactory("nexachat-call-io"));
    }

    private static ThreadFactory daemonThreadFactory(String name) {
        return task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private static final class ExecutorScheduler implements Scheduler, AutoCloseable {
        private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(
                daemonThreadFactory("nexachat-call-state"));

        @Override
        public void execute(Runnable task) {
            executor.execute(task);
        }

        @Override
        public Cancellable schedule(Runnable task, long delayMs) {
            ScheduledFuture<?> future = executor.schedule(task, delayMs, TimeUnit.MILLISECONDS);
            return () -> future.cancel(false);
        }

        @Override
        public void close() {
            executor.shutdownNow();
        }
    }

    /** Caller identity + INVITE offer awaiting CALL_ACCEPTED for one call. */
    private static final class PendingCallerE2ee {
        public final String callId;
        public final CallE2ee.CallerInvite invite;

        public PendingCallerE2ee(String callId, CallE2ee.CallerInvite invite) {
            this.callId = callId;
            this.invite = invite;
        }
    }

    /** Relayed INVITE e2ee offer captured for the ringing call. */
    private static final class IncomingE2eeOffer {
        public final String callId;
        public final CallSignal.E2ee offer;

        public IncomingE2eeOffer(String callId, CallSignal.E2ee offer) {
            this.callId = callId;
            this.offer = offer;
        }
    }

    /** Active per-call directional key material, shared with the media engine. */
    private static final class ActiveE2ee {
        public final String callId;
        public final CallE2ee.Material material;

        public ActiveE2ee(String callId, CallE2ee.Material material) {
            this.callId = callId;
            this.material = material;
        }
    }

    /** One outbound frame parked until the signaling transport can take it again. */
    private static final class QueuedOutboundSignal {
        public final String conversationId;
        public final CallSignal signal;
        /** System time after which a parked terminal frame is dropped, not replayed. */
        public final long expiresAtMs;

        public QueuedOutboundSignal(String conversationId, CallSignal signal, long expiresAtMs) {
            this.conversationId = conversationId;
            this.signal = signal;
            this.expiresAtMs = expiresAtMs;
        }
    }
}
