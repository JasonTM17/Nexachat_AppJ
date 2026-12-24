package com.nexachat.core.network.stomp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.client.AppForegroundState;
import com.nexachat.core.network.client.NetworkMonitor;
import com.nexachat.core.network.client.TokenRefreshOutcome;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.PinUpdateDto;
import com.nexachat.core.network.dto.ReactionUpdateDto;
import com.nexachat.core.network.dto.ScheduledMessageUpdateDto;
import com.nexachat.core.network.stomp.dto.ActivityCreatedDto;
import com.nexachat.core.network.stomp.dto.GroupCallUpdateDto;
import com.nexachat.core.network.dto.ConversationUpdateDto;
import com.nexachat.core.network.dto.SendMessageRequest;
import com.nexachat.core.network.stomp.dto.LiveLocationFrameDto;
import com.nexachat.core.network.stomp.dto.MessageDeletedDto;
import com.nexachat.core.network.stomp.dto.PresenceEventDto;
import com.nexachat.core.network.stomp.dto.ReadUpdateDto;
import com.nexachat.core.network.stomp.dto.SendErrorDto;
import com.nexachat.core.network.stomp.dto.TypingSignalDto;
import com.nexachat.core.network.stomp.dto.WsEnvelope;
import com.nexachat.core.storage.TokenStore;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.FlowableProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.core.Scheduler;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;
import java.io.IOException;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import javax.inject.Inject;
import javax.inject.Singleton;
/**
 * Owns the STOMP session lifecycle and maps inbound frames to typed events.
 *
 * <p>The connection loop is caller-owned per the {@link StompClient} contract.
 * It shadows {@link TokenStore}'s valid-session flow, reconnects with
 * {@link ReconnectPolicy}, and re-arms after a user action, a validated
 * network regain, app foregrounding, or a bounded foreground retry timer.
 */
@Singleton
public final class RealtimeSession {

    public static final String APP_PREFIX = "/app";
    public static final String TOPIC_PREFIX = "/topic/conversations.";
    public static final String USER_INBOX_DESTINATION = "/user/queue/inbox";
    public static final String USER_ERRORS_DESTINATION = "/user/queue/errors";
    public static final String USER_PRESENCE_DESTINATION = "/user/queue/presence";
    public static final String USER_ACTIVITY_DESTINATION = "/user/queue/activity";

    public static final String EVENT_MESSAGE_CREATED = "MESSAGE_CREATED";
    public static final String EVENT_MESSAGE_UPDATED = "MESSAGE_UPDATED";
    public static final String EVENT_MESSAGE_DELETED = "MESSAGE_DELETED";
    public static final String EVENT_USER_ONLINE = "USER_ONLINE";
    public static final String EVENT_USER_OFFLINE = "USER_OFFLINE";
    public static final String EVENT_USER_TYPING = "USER_TYPING";
    public static final String EVENT_MESSAGE_READ = "MESSAGE_READ";
    public static final String EVENT_MESSAGE_DELIVERED = "MESSAGE_DELIVERED";
    public static final String EVENT_CONVERSATION_UPDATED = "CONVERSATION_UPDATED";
    public static final String EVENT_REACTION_UPDATED = "REACTION_UPDATED";
    public static final String EVENT_PIN_UPDATED = "PIN_UPDATED";
    public static final String EVENT_SCHEDULED_MESSAGE_UPDATED = "SCHEDULED_MESSAGE_UPDATED";
    public static final String EVENT_LOCATION_LIVE_UPDATED = "LOCATION_LIVE_UPDATED";
    public static final String EVENT_ACTIVITY_CREATED = "ACTIVITY_CREATED";
    public static final String EVENT_GROUP_CALL_UPDATED = "GROUP_CALL_UPDATED";

    /** First parked re-arm delay; doubles per round up to {@link #PARKED_RETRY_MAX_MS}. */
    public static final long PARKED_RETRY_BASE_MS = 5_000L;
    public static final long PARKED_RETRY_MAX_MS = 60_000L;
    public static final long SERVER_WAKE_WINDOW_MS = 90_000L;

    private static final int NORMAL_CODE = 1000;
    private static final int EVENTS_BUFFER = 128;
    private static final int RESYNC_BUFFER = 4;
    private static final long NO_EPOCH = -1L;
    private static final long NO_ATTEMPT = -1L;

    private final StompClient stompClient;
    private final TokenStore tokenStore;
    private final TokenRefresher tokenRefresher;
    private final ReconnectPolicy reconnectPolicy;
    private final NetworkMonitor networkMonitor;
    private final AppForegroundState foreground;
    private final Scheduler reconnectScheduler;
    private final Scheduler observerDeliveryScheduler;

    private final JsonAdapter<WsEnvelope> envelopeAdapter;
    private final JsonAdapter<MessageDto> messageAdapter;
    private final JsonAdapter<SendMessageRequest> sendAdapter;
    private final JsonAdapter<TypingSignalDto> typingAdapter;
    private final JsonAdapter<ReadUpdateDto> readAdapter;
    private final JsonAdapter<SendErrorDto> sendErrorAdapter;
    private final JsonAdapter<ReactionUpdateDto> reactionAdapter;
    private final JsonAdapter<PinUpdateDto> pinAdapter;
    private final JsonAdapter<MessageDeletedDto> messageDeletedAdapter;
    private final JsonAdapter<PresenceEventDto> presenceAdapter;
    private final JsonAdapter<ConversationUpdateDto> conversationUpdateAdapter;
    private final JsonAdapter<ScheduledMessageUpdateDto> scheduledMessageUpdateAdapter;
    private final JsonAdapter<ActivityCreatedDto> activityCreatedAdapter;
    private final JsonAdapter<GroupCallUpdateDto> groupCallUpdateAdapter;
    private final JsonAdapter<LiveLocationFrameDto> liveLocationAdapter;

    private final FlowableProcessor<EpochPublication<StompClient.State>> state =
            BehaviorProcessor.<EpochPublication<StompClient.State>>createDefault(
                    new EpochPublication<>(NO_EPOCH, NO_ATTEMPT,
                            new StompClient.State.Closed(NORMAL_CODE, "never connected")))
                    .toSerialized();
    private final BehaviorProcessor<EpochPublication<Boolean>> openState =
            BehaviorProcessor.createDefault(
                    new EpochPublication<>(NO_EPOCH, NO_ATTEMPT, false));
    private final FlowableProcessor<EpochPublication<Boolean>> isOpen = openState.toSerialized();
    private final BehaviorProcessor<Boolean> socketWakeState =
            BehaviorProcessor.createDefault(false);
    private final FlowableProcessor<Boolean> socketWakeStarting = socketWakeState.toSerialized();
    private final FlowableProcessor<EpochPublication<ChatEvent>> events =
            PublishProcessor.<EpochPublication<ChatEvent>>create().toSerialized();
    private final FlowableProcessor<EpochPublication<Object>> resyncRequests =
            PublishProcessor.<EpochPublication<Object>>create().toSerialized();
    private final FlowableProcessor<Runnable> connectionRequests =
            PublishProcessor.<Runnable>create().toSerialized();
    private final FlowableProcessor<Object> rearmRequests = PublishProcessor.create().toSerialized();
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private final SerialDisposable connection = new SerialDisposable();
    private final SerialDisposable parkedWake = new SerialDisposable();
    private final SerialDisposable authRecovery = new SerialDisposable();
    private final SerialDisposable socketWakeTimeout = new SerialDisposable();
    private final AtomicLong connectionAttemptSeq = new AtomicLong();
    private final AtomicLong socketWakeGeneration = new AtomicLong();
    private volatile long activeConnectionAttemptId;
    /** Session epoch captured at {@link #connectOnce()} start; cleared when the attempt ends. */
    private volatile long activeAttemptSessionEpoch = -1L;
    private volatile boolean hasSession;
    private volatile boolean tokensPresent;
    private volatile boolean sessionAdmitted;
    private boolean attemptActive;
    private int failures;
    private int parkedRounds;
    /** Consecutive auth-suspect failures since the last successful CONNECT. */
    /** Set by the attempt's state listener so finishAttempt resolves auth before retrying. */
    private volatile boolean authFailurePending;
    /** Bounds pre-CONNECTED handshake-timeout auth recovery to once per backoff cycle. */
    private volatile boolean handshakeAuthRecoveredInCycle;
    @Nullable private volatile String attemptAccessToken;

    /** Conversation destinations owned by the current account. */
    private final Set<String> wantedSubscriptions = ConcurrentHashMap.newKeySet();

    @Inject
    public RealtimeSession(
            @NonNull StompClient stompClient,
            @NonNull TokenStore tokenStore,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull Moshi moshi,
            @NonNull ReconnectPolicy reconnectPolicy,
            @NonNull NetworkMonitor networkMonitor,
            @NonNull AppForegroundState foreground) {
        this(stompClient, tokenStore, tokenRefresher, moshi, reconnectPolicy,
                networkMonitor, foreground, Schedulers.single(), Schedulers.io());
    }

    /** Deterministic scheduler seam for reconnect policy tests. */
    public RealtimeSession(
            @NonNull StompClient stompClient,
            @NonNull TokenStore tokenStore,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull Moshi moshi,
            @NonNull ReconnectPolicy reconnectPolicy,
            @NonNull NetworkMonitor networkMonitor,
            @NonNull AppForegroundState foreground,
            @NonNull Scheduler reconnectScheduler) {
        this(stompClient, tokenStore, tokenRefresher, moshi, reconnectPolicy,
                networkMonitor, foreground, reconnectScheduler, Schedulers.io());
    }

    /** Scheduler seam for deterministic delivery-boundary and subscriber tests. */
    public RealtimeSession(
            @NonNull StompClient stompClient,
            @NonNull TokenStore tokenStore,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull Moshi moshi,
            @NonNull ReconnectPolicy reconnectPolicy,
            @NonNull NetworkMonitor networkMonitor,
            @NonNull AppForegroundState foreground,
            @NonNull Scheduler reconnectScheduler,
            @NonNull Scheduler observerDeliveryScheduler) {
        this.stompClient = stompClient;
        this.tokenStore = tokenStore;
        this.tokenRefresher = tokenRefresher;
        this.reconnectPolicy = reconnectPolicy;
        this.networkMonitor = networkMonitor;
        this.foreground = foreground;
        this.reconnectScheduler = reconnectScheduler;
        this.observerDeliveryScheduler = observerDeliveryScheduler;

        envelopeAdapter = moshi.adapter(WsEnvelope.class);
        messageAdapter = moshi.adapter(MessageDto.class);
        sendAdapter = moshi.adapter(SendMessageRequest.class);
        typingAdapter = moshi.adapter(TypingSignalDto.class);
        readAdapter = moshi.adapter(ReadUpdateDto.class);
        sendErrorAdapter = moshi.adapter(SendErrorDto.class);
        reactionAdapter = moshi.adapter(ReactionUpdateDto.class);
        pinAdapter = moshi.adapter(PinUpdateDto.class);
        messageDeletedAdapter = moshi.adapter(MessageDeletedDto.class);
        presenceAdapter = moshi.adapter(PresenceEventDto.class);
        conversationUpdateAdapter = moshi.adapter(ConversationUpdateDto.class);
        scheduledMessageUpdateAdapter = moshi.adapter(ScheduledMessageUpdateDto.class);
        activityCreatedAdapter = moshi.adapter(ActivityCreatedDto.class);
        groupCallUpdateAdapter = moshi.adapter(GroupCallUpdateDto.class);
        liveLocationAdapter = moshi.adapter(LiveLocationFrameDto.class);

        // DataStore and the session dispatcher can run concurrently. Serialize both transitions
        // so an old close cannot cancel the next socket, without locking across refresher calls.
        Flowable<Runnable> tokenChanges = tokenStore.getHasValidRefresh()
                .distinctUntilChanged()
                .map(present -> () -> {
                    tokensPresent = present;
                    applySessionSignals();
                });
        Flowable<Runnable> sessionChanges = tokenRefresher.sessionSignals()
                .map(signal -> () -> onSessionSignal(signal));
        // Foreground and retry wakes can arrive even from cancellation callbacks during
        // retirement. Coalesce redundant wakes and run them after the transition completes.
        subscriptions.add(Flowable.merge(connectionRequests.onBackpressureLatest(), tokenChanges, sessionChanges)
                .subscribe(Runnable::run));
        subscriptions.add(foreground.getIsForeground()
                .distinctUntilChanged()
                .subscribe(stompClient::setInForeground));
        subscriptions.add(networkMonitor.getIsOnline()
                .distinctUntilChanged()
                .skipWhile(online -> !online)
                .subscribe(online -> {
                    if (!hasSession || !sessionAdmitted) return;
                    if (!online) {
                        // A socket on the lost route can stay open until its heartbeat expires.
                        stompClient.cancelOnNetworkLoss();
                    } else if (!isCurrentlyOpen()) {
                        ensureConnected();
                    }
                }));
        subscriptions.add(stompClient.getFrames().subscribe(this::dispatch));
    }

    @NonNull
    public Flowable<StompClient.State> getState() {
        return currentPublications(state.onBackpressureLatest());
    }

    @NonNull
    public Flowable<Boolean> getIsOpen() {
        return currentPublications(isOpen.onBackpressureLatest());
    }

    /** Startup state from REST auth preflight or a bounded server-wake STOMP failure window. */
    @NonNull
    public Flowable<Boolean> getIsServerStarting() {
        Flowable<Boolean> refreshWake = tokenRefresher.getServerWakeState();
        if (refreshWake == null) {
            refreshWake = Flowable.just(false);
        }
        return Flowable.combineLatest(
                        socketWakeStarting.onBackpressureLatest(),
                        refreshWake.startWithItem(false).onErrorReturnItem(false),
                        (socket, refresh) -> Boolean.TRUE.equals(socket) || Boolean.TRUE.equals(refresh))
                .distinctUntilChanged();
    }

    @NonNull
    public Flowable<ChatEvent> getEvents() {
        return currentAttemptPublications(events.onBackpressureBuffer(
                EVENTS_BUFFER,
                () -> { },
                io.reactivex.rxjava3.core.BackpressureOverflowStrategy.DROP_OLDEST));
    }

    @NonNull
    public Flowable<Object> getResyncRequests() {
        return currentAttemptPublications(resyncRequests.onBackpressureBuffer(
                RESYNC_BUFFER,
                () -> { },
                io.reactivex.rxjava3.core.BackpressureOverflowStrategy.DROP_OLDEST));
    }

    public boolean isCurrentlyOpen() {
        EpochPublication<Boolean> publication = openState.getValue();
        return publication != null && Boolean.TRUE.equals(publication.value);
    }

    private <T> Flowable<T> currentPublications(
            @NonNull Flowable<EpochPublication<T>> publications) {
        return publications
                .observeOn(observerDeliveryScheduler)
                .filter(this::isCurrentAtDelivery)
                .map(publication -> publication.value);
    }

    private <T> Flowable<T> currentAttemptPublications(
            @NonNull Flowable<EpochPublication<T>> publications) {
        return publications
                .observeOn(observerDeliveryScheduler)
                .filter(this::isCurrentAttemptAtDelivery)
                .map(publication -> publication.value);
    }

    /** Re-checks the stamped session/attempt immediately before downstream observers run. */
    private boolean isCurrentAtDelivery(@NonNull EpochPublication<?> publication) {
        if (publication.sessionEpoch == NO_EPOCH) {
            return true;
        }
        if (publication.attemptId == NO_ATTEMPT) {
            return tokenRefresher.sessionEpoch() == publication.sessionEpoch;
        }
        return tokenRefresher.isSessionCurrent(publication.sessionEpoch)
                && activeConnectionAttemptId == publication.attemptId;
    }

    private boolean isCurrentAttemptAtDelivery(@NonNull EpochPublication<?> publication) {
        return publication.sessionEpoch != NO_EPOCH
                && publication.attemptId != NO_ATTEMPT
                && tokenRefresher.isSessionCurrent(publication.sessionEpoch)
                && activeConnectionAttemptId == publication.attemptId;
    }

    private void publishState(
            @NonNull StompClient.State value, long sessionEpoch, long attemptId) {
        state.onNext(new EpochPublication<>(sessionEpoch, attemptId, value));
    }

    private void publishOpenState(boolean value, long sessionEpoch, long attemptId) {
        isOpen.onNext(new EpochPublication<>(sessionEpoch, attemptId, value));
    }

    private void publishResyncRequest(long sessionEpoch, long attemptId) {
        resyncRequests.onNext(new EpochPublication<>(sessionEpoch, attemptId, new Object()));
    }

    private void applySessionSignals() {
        if (!tokensPresent) {
            tearDownLoggedOutSession();
            return;
        }
        if (!sessionAdmitted) {
            closeForAdmissionBoundary();
            return;
        }
        boolean wasAdmitted = hasSession;
        hasSession = true;
        if (!wasAdmitted) {
            failures = 0;
            parkedRounds = 0;
        }
        launchConnectionLoop();
    }

    private void onSessionSignal(TokenRefresher.SessionSignal signal) {
        if (signal.epoch() != tokenRefresher.sessionEpoch()) {
            return;
        }
        if (signal instanceof TokenRefresher.SessionSignal.EpochChanged changed) {
            if (tokenRefresher.isSessionCurrent(changed.epoch())) {
                clearSocketWakeState();
                launchConnectionLoop();
            }
            return;
        }
        TokenRefresher.SessionSignal.AdmissionChanged changed =
                (TokenRefresher.SessionSignal.AdmissionChanged) signal;
        if (changed.admitted() != tokenRefresher.isSessionCurrent(changed.epoch())) {
            return;
        }
        sessionAdmitted = changed.admitted();
        applySessionSignals();
    }

    private void tearDownLoggedOutSession() {
        clearSocketWakeState();
        hasSession = false;
        synchronized (this) {
            attemptActive = false;
        }
        authRecovery.set(Disposable.empty());
        wantedSubscriptions.clear();
        connection.set(Disposable.empty());
        parkedWake.set(Disposable.empty());
        stompClient.close();
        long sessionEpoch = tokenRefresher.sessionEpoch();
        publishOpenState(false, sessionEpoch, NO_ATTEMPT);
        publishState(new StompClient.State.Closed(NORMAL_CODE, "logged out"),
                sessionEpoch, NO_ATTEMPT);
    }

    /** Closes the socket when admission closes while refresh bytes may still exist. */
    private void closeForAdmissionBoundary() {
        clearSocketWakeState();
        hasSession = tokensPresent;
        synchronized (this) {
            attemptActive = false;
        }
        authRecovery.set(Disposable.empty());
        connection.set(Disposable.empty());
        parkedWake.set(Disposable.empty());
        stompClient.close();
        publishOpenState(false, tokenRefresher.sessionEpoch(), NO_ATTEMPT);
    }

    /**
     * Starts at most one socket attempt; SerialDisposable cancels the previous attempt or timer.
     * A new establishment retires the prior epoch's socket before checking the open state.
     */
    private void launchConnectionLoop() {
        retirePriorSessionEpoch();
        long epoch = tokenRefresher.sessionEpoch();
        if (!tokenRefresher.isSessionCurrent(epoch)) {
            return;
        }
        synchronized (this) {
            if (!hasSession || !sessionAdmitted || !tokensPresent || isCurrentlyOpen() || attemptActive) {
                return;
            }
            attemptActive = true;
        }
        connectOnce();
    }

    /** Cancels an open or pending socket whose bearer belongs to the previous account session. */
    private void retirePriorSessionEpoch() {
        long currentEpoch = tokenRefresher.sessionEpoch();
        synchronized (this) {
            if (activeAttemptSessionEpoch < 0L || activeAttemptSessionEpoch == currentEpoch) {
                return;
            }
            activeAttemptSessionEpoch = -1L;
            attemptActive = false;
        }
        authRecovery.set(Disposable.empty());
        connection.set(Disposable.empty());
        parkedWake.set(Disposable.empty());
        stompClient.close();
        publishOpenState(false, currentEpoch, NO_ATTEMPT);
    }

    /** Starts the loop if needed and wakes it after retry-budget exhaustion. */
    public void ensureConnected() {
        rearmRequests.onNext(new Object());
        connectionRequests.onNext(this::launchConnectionLoop);
    }

    /** Re-arms a socket that died while the app was backgrounded. */
    public void onAppForeground() {
        if (hasSession && !isCurrentlyOpen()) ensureConnected();
    }

    public void dispose() {
        hasSession = false;
        tokensPresent = false;
        sessionAdmitted = false;
        synchronized (this) {
            attemptActive = false;
        }
        authRecovery.dispose();
        subscriptions.dispose();
        connection.dispose();
        parkedWake.dispose();
        stompClient.close();
        publishOpenState(false, tokenRefresher.sessionEpoch(), NO_ATTEMPT);
    }

    private void connectOnce() {
        final long sessionEpoch = tokenRefresher.sessionEpoch();
        final long attemptId;
        synchronized (this) {
            if (!tokenRefresher.isSessionCurrent(sessionEpoch)) {
                attemptActive = false;
                return;
            }
            attemptId = connectionAttemptSeq.incrementAndGet();
            activeConnectionAttemptId = attemptId;
            activeAttemptSessionEpoch = sessionEpoch;
        }
        SerialDisposable attemptHolder = new SerialDisposable();
        connection.set(attemptHolder);
        authRecovery.set(Disposable.empty());
        authFailurePending = false;
        Flowable<StompClient.State> prepared = tokenStore.readTokens()
                .flatMapPublisher(tokens -> {
                    if (!isAttemptLive(sessionEpoch, attemptId)) {
                        return Flowable.empty();
                    }
                    String storedBearer = tokens.getAccessToken();
                    if (!tokens.isAccessExpired()) {
                        attemptAccessToken = storedBearer;
                        return stompClient.connect(
                                storedBearer,
                                action -> tokenRefresher.runIfSessionCurrent(sessionEpoch, action));
                    }
                    return tokenRefresher.refreshOutcomeIfNeeded(storedBearer)
                            .flatMapPublisher(outcome -> {
                                AtomicReference<Flowable<StompClient.State>> next =
                                        new AtomicReference<>(Flowable.empty());
                                runIfAttemptLive(sessionEpoch, attemptId, () -> {
                                    if (outcome instanceof TokenRefreshOutcome.FreshToken fresh) {
                                        String rotated = fresh.getAccessToken();
                                        attemptAccessToken = rotated;
                                        next.set(stompClient.connect(
                                                rotated,
                                                action -> tokenRefresher.runIfSessionCurrent(
                                                        sessionEpoch, action)));
                                    } else if (outcome instanceof TokenRefreshOutcome.Rejected) {
                                        tearDownLoggedOutSession();
                                    } else {
                                        next.set(Flowable.just(new StompClient.State.Failed(
                                                StompClient.REASON_OFFLINE)));
                                    }
                                });
                                return next.get();
                            });
                })
                .switchIfEmpty(Flowable.just(new StompClient.State.Failed(StompClient.REASON_NO_TOKEN)));
        AtomicBoolean attemptTerminal = new AtomicBoolean();
        Disposable attempt = prepared.subscribe(
                connectionState -> runIfAttemptLive(sessionEpoch, attemptId, () -> {
                    if (connectionState instanceof StompClient.State.Open) {
                        clearSocketWakeState();
                    } else if (connectionState instanceof StompClient.State.Failed failed
                            && failed.isWakeRetryable()) {
                        beginSocketWakeState(sessionEpoch);
                    }
                    publishState(connectionState, sessionEpoch, attemptId);
                    if (connectionState instanceof StompClient.State.Open) {
                        failures = 0;
                        parkedRounds = 0;
                        handshakeAuthRecoveredInCycle = false;
                        publishOpenState(true, sessionEpoch, attemptId);
                        resubscribeWanted();
                        publishResyncRequest(sessionEpoch, attemptId);
                    } else {
                        publishOpenState(false, sessionEpoch, attemptId);
                        if (shouldTriggerAuthRecovery(connectionState)) {
                            authFailurePending = true;
                        }
                        if ((connectionState instanceof StompClient.State.Failed
                                || connectionState instanceof StompClient.State.Closed)
                                && attemptTerminal.compareAndSet(false, true)) {
                            finishAttempt(sessionEpoch, attemptId);
                        }
                    }
                }),
                ignored -> {
                    if (attemptTerminal.compareAndSet(false, true)) {
                        finishAttempt(sessionEpoch, attemptId);
                    }
                },
                () -> {
                    if (attemptTerminal.compareAndSet(false, true)) {
                        finishAttempt(sessionEpoch, attemptId);
                    }
                });
        attemptHolder.set(attempt);
    }

    private boolean isAttemptLive(long sessionEpoch, long attemptId) {
        return tokenRefresher.isSessionCurrent(sessionEpoch)
                && activeConnectionAttemptId == attemptId;
    }

    private void beginSocketWakeState(long sessionEpoch) {
        if (Boolean.TRUE.equals(socketWakeState.getValue())) {
            return;
        }
        long generation = socketWakeGeneration.incrementAndGet();
        socketWakeStarting.onNext(true);
        socketWakeTimeout.set(reconnectScheduler.scheduleDirect(() -> {
            if (socketWakeGeneration.get() == generation
                    && tokenRefresher.isSessionCurrent(sessionEpoch)) {
                socketWakeStarting.onNext(false);
            }
        }, SERVER_WAKE_WINDOW_MS, TimeUnit.MILLISECONDS));
    }

    private void clearSocketWakeState() {
        socketWakeGeneration.incrementAndGet();
        socketWakeTimeout.set(Disposable.empty());
        socketWakeStarting.onNext(false);
    }

    /** Serializes attempt state publication with both attempt replacement and session changes. */
    private boolean runIfAttemptLive(long sessionEpoch, long attemptId, Runnable action) {
        AtomicBoolean ran = new AtomicBoolean();
        boolean sessionCurrent = tokenRefresher.runIfSessionCurrent(sessionEpoch, () -> {
            synchronized (this) {
                if (activeConnectionAttemptId == attemptId) {
                    action.run();
                    ran.set(true);
                }
            }
        });
        return sessionCurrent && ran.get();
    }

    /**
     * Explicit STOMP authentication failures always trigger token recovery. A
     * pre-CONNECTED drop/timeout after WebSocket upgrade attempts token recovery
     * at most once per backoff cycle when refresh credentials are present.
     */
    private boolean shouldTriggerAuthRecovery(StompClient.State state) {
        if (!(state instanceof StompClient.State.Failed failed)) {
            return false;
        }
        if (failed.isAuth()) {
            return true;
        }
        if (failed.isConnectHandshakingTimeout()
                && tokensPresent
                && !handshakeAuthRecoveredInCycle) {
            handshakeAuthRecoveredInCycle = true;
            return true;
        }
        return false;
    }

    private void finishAttempt(long sessionEpoch, long attemptId) {
        runIfAttemptLive(sessionEpoch, attemptId, () -> {
            attemptActive = false;
            if (activeConnectionAttemptId == attemptId) {
                activeAttemptSessionEpoch = -1L;
            }
            publishOpenState(false, sessionEpoch, attemptId);
            if (!hasSession || !sessionAdmitted) {
                return;
            }
            if (authFailurePending) {
                authFailurePending = false;
                recoverFromAuthFailure(sessionEpoch, attemptId);
                return;
            }
            failures++;
            if (reconnectPolicy.shouldRetry(failures)) {
                Disposable timer = reconnectScheduler.scheduleDirect(
                        () -> {
                            if (isAttemptLive(sessionEpoch, attemptId)) {
                                connectionRequests.onNext(this::launchConnectionLoop);
                            }
                        },
                        reconnectPolicy.delayMillis(failures),
                        TimeUnit.MILLISECONDS);
                connection.set(timer);
                return;
            }
            failures = 0;
            parkedRounds++;
            handshakeAuthRecoveredInCycle = false;
            publishState(new StompClient.State.Failed(StompClient.REASON_OFFLINE),
                    sessionEpoch, attemptId);
            long delay = reconnectPolicy.parkedDelayMillis(parkedRounds);
            // NetworkMonitor replays its latest value, so subscribing to it here would fire at once
            // while the network is merely online and defeat the parked delay. A validated regain
            // already reaches this loop through ensureConnected() -> rearmRequests.
            Flowable<Object> wakeSignals = rearmRequests;
            Flowable<Object> foregroundTimer = foreground.getIsForeground()
                    .distinctUntilChanged()
                    .switchMap(isForeground -> isForeground
                            ? Flowable.timer(delay, TimeUnit.MILLISECONDS, reconnectScheduler)
                                    .map(value -> new Object())
                            : Flowable.never());
            Disposable wake = Flowable.merge(wakeSignals, foregroundTimer)
                    .take(1)
                    .subscribe(
                            ignored -> {
                                if (isAttemptLive(sessionEpoch, attemptId)) {
                                    connectionRequests.onNext(this::launchConnectionLoop);
                                }
                            },
                            ignored -> { });
            parkedWake.set(wake);
        });
    }

    /** A transient refresh failure follows the same bounded backoff as socket failures. */
    private void recoverFromAuthFailure(long sessionEpoch, long attemptId) {
        if (!hasSession || !sessionAdmitted) {
            return;
        }
        final String failedBearer = attemptAccessToken;
        authRecovery.set(tokenRefresher.refreshOutcomeIfNeeded(failedBearer)
                .subscribe(outcome -> runIfAttemptLive(sessionEpoch, attemptId, () -> {
                    if (!hasSession || !sessionAdmitted) {
                        return;
                    }
                    if (outcome instanceof TokenRefreshOutcome.Rejected) {
                        tearDownLoggedOutSession();
                        return;
                    }
                    if (outcome instanceof TokenRefreshOutcome.RecoveryRequired) {
                        failures = 0;
                        parkedRounds++;
                        publishState(new StompClient.State.Failed(StompClient.REASON_OFFLINE),
                                sessionEpoch, attemptId);
                        return;
                    }
                    finishAttempt(sessionEpoch, attemptId);
                }), ignored -> finishAttempt(sessionEpoch, attemptId)));
    }

    private void resubscribeWanted() {
        stompClient.subscribe(USER_INBOX_DESTINATION);
        stompClient.subscribe(USER_ERRORS_DESTINATION);
        stompClient.subscribe(USER_PRESENCE_DESTINATION);
        stompClient.subscribe(USER_ACTIVITY_DESTINATION);
        for (String destination : wantedSubscriptions) {
            stompClient.subscribe(destination);
        }
    }

    /** Subscribes to {@code /topic/conversations.{id}} and remembers it across reconnects. */
    public void watchConversation(@NonNull String conversationId) {
        String destination = topicDestination(conversationId);
        wantedSubscriptions.add(destination);
        if (isCurrentlyOpen()) {
            stompClient.subscribe(destination);
        }
    }

    public void unwatchConversation(@NonNull String conversationId) {
        String destination = topicDestination(conversationId);
        if (wantedSubscriptions.remove(destination)) {
            stompClient.unsubscribe(destination);
        }
    }

    /** STOMP SEND to {@code /app/conversations/{id}/messages}. */
    public boolean sendMessage(
            @NonNull String conversationId,
            @NonNull SendMessageRequest request) {
        return stompClient.send(
                APP_PREFIX + "/conversations/" + conversationId + "/messages",
                sendAdapter.toJson(request));
    }

    /** Typing ping with an empty body; client throttling happens upstream. */
    public boolean sendTyping(@NonNull String conversationId) {
        return stompClient.send(
                APP_PREFIX + "/conversations/" + conversationId + "/typing",
                "{}");
    }

    /** Delivery receipt ack to /app/chat.delivery.ack. */
    public boolean sendDeliveryAck(
            @NonNull String conversationId,
            long upToSeq) {
        String payload = "{\"conversationId\":\"" + conversationId + "\",\"upToSeq\":" + upToSeq + "}";
        return stompClient.send(APP_PREFIX + "/chat.delivery.ack", payload);
    }

    /** Read receipt ack to /app/chat.read.ack. */
    public boolean sendReadAck(
            @NonNull String conversationId,
            long upToSeq) {
        String payload = "{\"conversationId\":\"" + conversationId + "\",\"upToSeq\":" + upToSeq + "}";
        return stompClient.send(APP_PREFIX + "/chat.read.ack", payload);
    }

    private void dispatch(@NonNull StompFrame frame) {
        long attemptEpoch = activeAttemptSessionEpoch;
        long attemptId = activeConnectionAttemptId;
        if (attemptEpoch >= 0L && !tokenRefresher.isSessionCurrent(attemptEpoch)) {
            return;
        }
        if (!StompCommand.MESSAGE.equals(frame.getCommand())) {
            return;
        }

        // Error-queue frames are identified by subscription id because the
        // broker rewrites user queues to /queue/errors-user<sessionId>.
        if (Objects.equals(
                stompClient.subscriptionIdFor(USER_ERRORS_DESTINATION),
                frame.getHeaders().get("subscription"))) {
            SendErrorDto error = parse(sendErrorAdapter, frame.getBody());
            publishEvent(attemptEpoch, attemptId,
                    new ChatEvent.SendRejected(
                            error == null ? null : error.getCode(),
                            error == null ? null : error.getClientMessageId(),
                            error == null ? null : error.getCallId(),
                            error == null ? null : error.getConversationId()));
            return;
        }

        WsEnvelope envelope = parse(envelopeAdapter, frame.getBody());
        if (envelope == null) {
            return;
        }
        publishEvent(attemptEpoch, attemptId, toChatEvent(envelope, payloadJson(frame.getBody())));
    }

    private void publishEvent(long sessionEpoch, long attemptId, @NonNull ChatEvent event) {
        events.onNext(new EpochPublication<>(sessionEpoch, attemptId, event));
    }

    @NonNull
    private ChatEvent toChatEvent(@NonNull WsEnvelope envelope, @Nullable String payload) {
        String eventType = envelope.getEventType();
        String conversationId = envelope.getConversationId();
        switch (eventType == null ? "" : eventType) {
            case EVENT_MESSAGE_CREATED: {
                MessageDto message = parse(messageAdapter, payload);
                if (message == null) {
                    return new ChatEvent.Unknown(eventType, conversationId);
                }
                String resolvedConversationId = conversationId != null
                        ? conversationId
                        : message.getConversationId();
                return new ChatEvent.MessageCreated(
                        message, resolvedConversationId, envelope.getServerTs());
            }
            case EVENT_USER_TYPING: {
                TypingSignalDto signal = parse(typingAdapter, payload);
                return new ChatEvent.UserTyping(
                        conversationId,
                        signal == null ? null : signal.getUserId(),
                        signal == null ? null : signal.getDisplayName());
            }
            case EVENT_MESSAGE_UPDATED: {
                MessageDto message = parse(messageAdapter, payload);
                if (message == null) {
                    return new ChatEvent.Unknown(eventType, conversationId);
                }
                String resolvedConversationId = conversationId != null
                        ? conversationId
                        : message.getConversationId();
                return new ChatEvent.MessageUpdated(
                        message, resolvedConversationId, envelope.getServerTs());
            }
            case EVENT_MESSAGE_DELETED: {
                MessageDeletedDto update = parse(messageDeletedAdapter, payload);
                return new ChatEvent.MessageDeleted(
                        conversationId,
                        update == null ? null : update.getMessageId(),
                        update == null ? null : update.getDeletedAt(),
                        update == null ? null : update.getChangeVersion(),
                        update == null ? null : update.getGeneration());
            }
            case EVENT_USER_ONLINE:
            case EVENT_USER_OFFLINE: {
                PresenceEventDto presence = parse(presenceAdapter, payload);
                Boolean payloadOnline = presence == null ? null : presence.getOnline();
                boolean online = payloadOnline != null
                        ? payloadOnline
                        : EVENT_USER_ONLINE.equals(eventType);
                return new ChatEvent.Presence(
                        presence == null ? null : presence.getUserId(),
                        online,
                        presence == null ? null : presence.getLastSeenAt(),
                        envelope.getServerTs());
            }
            case EVENT_MESSAGE_READ: {
                ReadUpdateDto update = parse(readAdapter, payload);
                return new ChatEvent.MessageRead(
                        conversationId,
                        update == null ? null : update.getResolvedUserId(),
                        update == null ? null : update.getResolvedSeq());
            }
            case EVENT_MESSAGE_DELIVERED: {
                ReadUpdateDto update = parse(readAdapter, payload);
                return new ChatEvent.MessageDelivered(
                        conversationId,
                        update == null ? null : update.getResolvedUserId(),
                        update == null ? null : update.getResolvedSeq());
            }
            case EVENT_CONVERSATION_UPDATED:
                ConversationUpdateDto conversationUpdate =
                        parse(conversationUpdateAdapter, payload);
                return new ChatEvent.ConversationUpdated(
                        conversationId,
                        conversationUpdate == null ? null : conversationUpdate.getChange(),
                        conversationUpdate == null
                                ? Collections.emptyList()
                                : conversationUpdate.getMemberIds(),
                        conversationUpdate == null ? null : conversationUpdate.getE2eeEnabled(),
                        conversationUpdate == null ? null : conversationUpdate.getTitle(),
                        conversationUpdate == null ? null : conversationUpdate.getDisappearingSeconds(),
                        conversationUpdate == null ? null : conversationUpdate.getWallpaperKey(),
                        conversationUpdate == null ? null : conversationUpdate.getWallpaperDim());
            case EVENT_REACTION_UPDATED: {
                ReactionUpdateDto update = parse(reactionAdapter, payload);
                return new ChatEvent.ReactionUpdated(
                        conversationId,
                        update == null ? null : update.getMessageId(),
                        update == null ? Collections.emptyList() : update.getReactions());
            }
            case EVENT_PIN_UPDATED: {
                PinUpdateDto update = parse(pinAdapter, payload);
                return new ChatEvent.PinUpdated(
                        conversationId,
                        update == null ? null : update.getMessageId(),
                        update == null ? null : update.getPinned());
            }
            case EVENT_SCHEDULED_MESSAGE_UPDATED: {
                ScheduledMessageUpdateDto update = parse(scheduledMessageUpdateAdapter, payload);
                return new ChatEvent.ScheduledMessageUpdated(
                        conversationId,
                        update == null ? null : update.getScheduledId(),
                        update == null ? null : update.getClientMessageId(),
                        update == null ? null : update.getStatus(),
                        update == null ? null : update.getFailureCode(),
                        update == null ? null : update.getSendAt(),
                        update == null ? null : update.getSentMessageId());
            }
            case EVENT_LOCATION_LIVE_UPDATED: {
                LiveLocationFrameDto frame = parse(liveLocationAdapter, payload);
                if (frame == null) {
                    return new ChatEvent.Unknown(eventType, conversationId);
                }
                return new ChatEvent.LocationLiveUpdated(
                        frame, conversationId, envelope.getServerTs());
            }
            case EVENT_ACTIVITY_CREATED: {
                ActivityCreatedDto activity = parse(activityCreatedAdapter, payload);
                if (activity == null || activity.getKind() == null
                        || activity.getKind().isBlank()) {
                    return new ChatEvent.Unknown(eventType, conversationId);
                }
                return new ChatEvent.ActivityCreated(
                        activity.getId(),
                        activity.getKind(),
                        activity.getActorId(),
                        activity.getActorName(),
                        activity.getActorAvatarUrl(),
                        activity.getTargetId(),
                        activity.getCreatedAt(),
                        envelope.getServerTs());
            }
            case EVENT_GROUP_CALL_UPDATED: {
                GroupCallUpdateDto update = parse(groupCallUpdateAdapter, payload);
                if (update == null || conversationId == null || conversationId.isBlank()) {
                    return new ChatEvent.Unknown(eventType, conversationId);
                }
                return new ChatEvent.GroupCallUpdated(
                        conversationId,
                        update.resolvedActive(),
                        update.resolvedParticipants(),
                        update.resolvedVideo(),
                        update.resolvedStarted(),
                        update.resolvedEnded(),
                        update.getStarterUserId(),
                        update.getStarterName(),
                        update.getGroupName(),
                        update.resolvedStartedAtMs(),
                        envelope.getServerTs());
            }
            default:
                return new ChatEvent.Unknown(eventType, conversationId);
        }
    }

    /** Keep the original numeric tokens: Map<String,Object> rounds signed-64-bit revisions to Double. */
    @Nullable
    private static String payloadJson(@Nullable String body) {
        if (body == null) return null;
        try (com.squareup.moshi.JsonReader reader = com.squareup.moshi.JsonReader.of(
                new okio.Buffer().writeUtf8(body))) {
            reader.beginObject();
            while (reader.hasNext()) {
                if ("payload".equals(reader.nextName())) {
                    try (okio.BufferedSource payload = reader.nextSource()) { return payload.readUtf8(); }
                }
                reader.skipValue();
            }
        } catch (IOException | RuntimeException malformedPayload) {
            return null;
        }
        return null;
    }

    @Nullable
    private static <T> T parse(@NonNull JsonAdapter<T> adapter, @Nullable String json) {
        if (json == null) {
            return null;
        }
        try {
            return adapter.fromJson(json);
        } catch (IOException | RuntimeException malformedJson) {
            return null;
        }
    }

    @NonNull
    public static String topicDestination(@NonNull String conversationId) {
        return TOPIC_PREFIX + conversationId;
    }

    private static final class EpochPublication<T> {
        private final long sessionEpoch;
        private final long attemptId;
        @NonNull private final T value;

        private EpochPublication(long sessionEpoch, long attemptId, @NonNull T value) {
            this.sessionEpoch = sessionEpoch;
            this.attemptId = attemptId;
            this.value = value;
        }
    }
}
