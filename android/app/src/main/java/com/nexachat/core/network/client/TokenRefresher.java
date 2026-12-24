package com.nexachat.core.network.client;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.WorkerThread;
import com.nexachat.core.network.dto.AuthResponse;
import com.nexachat.core.network.dto.ErrorResponse;
import com.nexachat.core.network.dto.RefreshRequest;
import com.nexachat.core.storage.PendingRefresh;
import com.nexachat.core.storage.RecallWindowConfig;
import com.nexachat.core.storage.SessionSnapshot;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.data.support.AccountDataCleaner;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.FlowableProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.inject.Inject;
import javax.inject.Provider;
import javax.inject.Singleton;
import retrofit2.Response;
import com.nexachat.core.network.api.AuthApi;
/** Serializes token rotation shared by startup restoration and OkHttp 401 recovery. */
@Singleton
public final class TokenRefresher {

    private static final Logger LOGGER = Logger.getLogger("TokenRefresher");

    private static final Scheduler SESSION_SIGNAL_DISPATCHER =
            Schedulers.from(Executors.newSingleThreadExecutor(task -> {
                Thread thread = new Thread(task, "nexachat-session-signals");
                thread.setDaemon(true);
                return thread;
            }));

    private final TokenStore tokenStore;
    private final SessionEvents sessionEvents;
    private final Provider<AuthApi> authApi;
    @Nullable private final ServerWakeGate serverWakeGate;
    @Nullable private final AccountDataCleaner accountDataCleaner;
    private final Object lock = new Object();
    private final AtomicLong sessionEpoch = new AtomicLong();
    private final FlowableProcessor<Boolean> admissionEvents =
            BehaviorProcessor.createDefault(false).toSerialized();
    private final FlowableProcessor<Long> sessionEpochEvents =
            PublishProcessor.<Long>create().toSerialized();
    private final FlowableProcessor<SessionSignal> queuedSessionSignals =
            PublishProcessor.<SessionSignal>create().toSerialized();
    private final FlowableProcessor<SessionSignal> publishedSessionSignals =
            BehaviorProcessor.<SessionSignal>createDefault(
                    new SessionSignal.AdmissionChanged(0L, false)).toSerialized();
    private final Disposable sessionSignalDispatch;
    private volatile boolean admissionOpen;
    private volatile boolean bootstrapComplete;
    private volatile boolean closingOrClosed;
    @Nullable private CachedFlight inFlight;
    @Nullable private volatile AuthResponse pendingSuccessResponse;
    private volatile long pendingSuccessEpoch;
    @Nullable private volatile String pendingSuccessKey;

    @Nullable
    @VisibleForTesting
    public volatile Runnable admissionTestHookBeforeTrue;

    @Nullable
    @VisibleForTesting
    public volatile Runnable terminalRecoveryTestHookAfterAdmissionCheck;

    @Inject
    public TokenRefresher(
            @NonNull TokenStore tokenStore,
            @NonNull SessionEvents sessionEvents,
            @NonNull Provider<AuthApi> authApi,
            @NonNull AccountDataCleaner accountDataCleaner,
            @NonNull ServerWakeGate serverWakeGate) {
        this.tokenStore = tokenStore;
        this.sessionEvents = sessionEvents;
        this.authApi = authApi;
        this.accountDataCleaner = accountDataCleaner;
        this.serverWakeGate = serverWakeGate;
        this.sessionSignalDispatch = startSessionSignalDispatch();
    }

    /** Preserves the constructor used by focused tests without readiness polling. */
    public TokenRefresher(
            @NonNull TokenStore tokenStore,
            @NonNull SessionEvents sessionEvents,
            @NonNull Provider<AuthApi> authApi,
            @NonNull AccountDataCleaner accountDataCleaner) {
        this(tokenStore, sessionEvents, authApi, accountDataCleaner, null);
    }

    /** Test constructor for verifying readiness before a keyed refresh request. */
    public TokenRefresher(
            @NonNull TokenStore tokenStore,
            @NonNull SessionEvents sessionEvents,
            @NonNull Provider<AuthApi> authApi,
            @NonNull ServerWakeGate serverWakeGate) {
        this.tokenStore = tokenStore;
        this.sessionEvents = sessionEvents;
        this.authApi = authApi;
        this.accountDataCleaner = null;
        this.serverWakeGate = serverWakeGate;
        this.sessionSignalDispatch = startSessionSignalDispatch();
    }

    /** Retained for deterministic tests that do not construct a Room database. */
    public TokenRefresher(
            @NonNull TokenStore tokenStore,
            @NonNull SessionEvents sessionEvents,
            @NonNull Provider<AuthApi> authApi) {
        this.tokenStore = tokenStore;
        this.sessionEvents = sessionEvents;
        this.authApi = authApi;
        this.accountDataCleaner = null;
        this.serverWakeGate = null;
        this.sessionSignalDispatch = startSessionSignalDispatch();
    }

    @NonNull
    public Flowable<Boolean> getServerWakeState() {
        return serverWakeGate == null ? Flowable.just(false) : serverWakeGate.getIsStarting();
    }

    /**
     * Read-only epoch for realtime callers. Waits for an in-flight bootstrap and
     * may perform the first durable-snapshot read on the calling thread; a cheap
     * volatile read once bootstrap completes.
     */
    public long sessionEpoch() {
        ensureBootstrap();
        return sessionEpoch.get();
    }

    /**
     * True only while the supplied epoch is the active admitted session revision.
     * Waits for an in-flight bootstrap so a fence check can never observe the
     * pre-bootstrap state; cheap once bootstrap completes.
     */
    public boolean isSessionCurrent(long expectedEpoch) {
        ensureBootstrap();
        return admissionOpen && sessionEpoch.get() == expectedEpoch;
    }

    /**
     * Runs a short realtime callback atomically with session epoch changes.
     * Self-bootstraps like {@link #isSessionCurrent(long)} so a fenced operation
     * never runs against the pre-bootstrap state.
     */
    public boolean runIfSessionCurrent(long expectedEpoch, @NonNull Runnable action) {
        ensureBootstrap();
        synchronized (lock) {
            if (!admissionOpen || sessionEpoch.get() != expectedEpoch) {
                return false;
            }
            action.run();
            return true;
        }
    }

    /** Replaying admission state for realtime callers; never performs bootstrap or IO. */
    @NonNull
    public Flowable<Boolean> sessionAdmission() {
        return admissionEvents.distinctUntilChanged().onBackpressureLatest();
    }

    /** Emits each persisted login/register session epoch without performing bootstrap or IO. */
    @NonNull
    public Flowable<Long> sessionEpochChanges() {
        return sessionEpochEvents.onBackpressureLatest();
    }

    /** Replays epoch-tagged session transitions on the serialized signal dispatcher. */
    @NonNull
    public Flowable<SessionSignal> sessionSignals() {
        return publishedSessionSignals.onBackpressureLatest();
    }

    /**
     * Admits the durable session for process entry points that never run splash
     * restore (task-state restore, WorkManager, push). Cheap no-op once bootstrap
     * completes. Performs one blocking durable-snapshot read on the calling
     * thread; never call on the main thread.
     */
    @WorkerThread
    public void warmSessionAdmission() {
        ensureBootstrap();
    }

    /** Forced rotation used when restoring a session at startup. */
    @NonNull
    public Single<TokenRefreshOutcome> refresh() {
        return singleFlight(this::forcedOperation);
    }

    /** Returns a usable rotated/current token, or empty when rotation did not succeed. */
    @NonNull
    public Single<Optional<String>> refreshIfNeeded(@Nullable String failedAccessToken) {
        return refreshOutcomeIfNeeded(failedAccessToken).map(TokenRefresher::freshToken);
    }

    /** Preserves the distinction between a rejected refresh token and a retryable network failure. */
    @NonNull
    public Single<TokenRefreshOutcome> refreshOutcomeIfNeeded(@Nullable String failedAccessToken) {
        return singleFlight(epoch -> conditionalOperation(epoch, failedAccessToken));
    }

    /** Clears the stored session and drives the global logged-out navigation. */
    @NonNull
    public Completable logOut() {
        return clear();
    }

    /** Synchronous bridge for OkHttp's Authenticator thread; never call on main. */
    @NonNull
    public TokenRefreshOutcome refreshBlocking() {
        return refresh().blockingGet();
    }

    /** Synchronous bridge for OkHttp's Authenticator thread; null means no retry. */
    @Nullable
    public String refreshIfNeededBlocking(@Nullable String failedAccessToken) {
        return refreshIfNeeded(failedAccessToken).blockingGet().orElse(null);
    }

    /** Retries deferred work only under the same durable login epoch. */
    @Nullable
    public String refreshIfNeededBlocking(long expectedEpoch, @Nullable String failedAccessToken) {
        TokenRefreshOutcome outcome = singleFlight(expectedEpoch,
                epoch -> conditionalOperation(epoch, failedAccessToken,
                        tokenStore.readTokensForSession(epoch))).blockingGet();
        if (!(outcome instanceof TokenRefreshOutcome.FreshToken) || !isSessionCurrent(expectedEpoch)) {
            return null;
        }
        // A replacement session can persist before it publishes its in-memory epoch.
        return tokenStore.readTokensForSession(expectedEpoch)
                .map(Tokens::getAccessToken).blockingGet();
    }

    /** Called when a new login or register persists credentials. */
    public void onSessionEstablished(long newEpoch) {
        synchronized (lock) {
            sessionEpoch.set(newEpoch);
            admissionOpen = true;
            closingOrClosed = false;
            inFlight = null;
            pendingSuccessResponse = null;
            bootstrapComplete = true;
            queuedSessionSignals.onNext(new SessionSignal.EpochChanged(newEpoch));
        }
        Runnable hook = admissionTestHookBeforeTrue;
        if (hook != null) {
            hook.run();
        }
        synchronized (lock) {
            if (admissionOpen && sessionEpoch.get() == newEpoch) {
                queuedSessionSignals.onNext(
                        new SessionSignal.AdmissionChanged(newEpoch, true));
            }
        }
    }

    /** Invalidates pending refresh writes before the session is cleared. */
    public void onLogout() {
        SessionCloseMarker marker = closeAdmissionSynchronously();
        Disposable disposable = tokenStore.reserveSessionClosing(marker.activeEpoch)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        ignored -> { },
                        ignored -> { });
    }

    /** Clears all account data and tokens, then publishes logout as one boundary. */
    @NonNull
    public Completable clear() {
        SessionCloseMarker marker = closeAdmissionSynchronously();
        Completable physicalClear = accountDataCleaner == null
                ? tokenStore.clear().andThen(
                        tokenStore.markSessionClosed(marker.closingEpoch))
                        .andThen(Completable.fromAction(sessionEvents::emitLoggedOut))
                : accountDataCleaner.clearForLogout(
                        tokenStore.clear()
                                .andThen(tokenStore.markSessionClosed(marker.closingEpoch))
                                .andThen(Completable.fromAction(sessionEvents::emitLoggedOut)));
        return Completable.fromAction(() ->
                        tokenStore.reserveSessionClosing(marker.activeEpoch).blockingGet())
                .andThen(physicalClear)
                .subscribeOn(Schedulers.io());
    }

    private SessionCloseMarker closeAdmissionSynchronously() {
        SessionCloseMarker marker;
        synchronized (lock) {
            marker = closeAdmissionUnderLock();
        }
        sessionEvents.emitSessionClosing();
        return marker;
    }

    @Nullable
    private SessionCloseMarker closeAdmissionIfCurrentSynchronously(long expectedEpoch) {
        SessionCloseMarker marker;
        synchronized (lock) {
            if (!admissionOpen || sessionEpoch.get() != expectedEpoch) {
                return null;
            }
            marker = closeAdmissionUnderLock();
        }
        sessionEvents.emitSessionClosing();
        return marker;
    }

    /** Caller must hold {@link #lock}. */
    private SessionCloseMarker closeAdmissionUnderLock() {
        long activeEpoch = sessionEpoch.get();
        long closingEpoch = activeEpoch + 1L;
        sessionEpoch.set(closingEpoch);
        admissionOpen = false;
        closingOrClosed = true;
        bootstrapComplete = true;
        inFlight = null;
        pendingSuccessResponse = null;
        pendingSuccessKey = null;
        queuedSessionSignals.onNext(new SessionSignal.AdmissionChanged(closingEpoch, false));
        return new SessionCloseMarker(activeEpoch, closingEpoch);
    }

    private void ensureBootstrap() {
        if (bootstrapComplete) {
            return;
        }
        synchronized (lock) {
            if (bootstrapComplete) {
                return;
            }
            if (closingOrClosed) {
                admissionOpen = false;
                bootstrapComplete = true;
                return;
            }
            try {
                SessionSnapshot snapshot = tokenStore.readSessionSnapshot().blockingGet();
                if (snapshot.getLifecycle() == SessionSnapshot.Lifecycle.ACTIVE) {
                    sessionEpoch.set(snapshot.getEpoch());
                    admissionOpen = true;
                } else if (snapshot.getEpoch() == 0L) {
                    long epoch = tokenStore.bootstrapLegacySessionIfNeeded().blockingGet();
                    if (epoch > 0L) {
                        sessionEpoch.set(epoch);
                        admissionOpen = true;
                    }
                } else {
                    sessionEpoch.set(snapshot.getEpoch());
                    admissionOpen = false;
                    closingOrClosed = snapshot.getLifecycle() != SessionSnapshot.Lifecycle.ACTIVE;
                }
                bootstrapComplete = true;
                if (admissionOpen) {
                    queuedSessionSignals.onNext(new SessionSignal.AdmissionChanged(
                            sessionEpoch.get(), true));
                }
            } catch (Exception bootstrapFailure) {
                // bootstrapComplete stays false so the next fence retries; a
                // permanently failing store degrades to fail-closed.
                if (bootstrapFailure instanceof InterruptedException
                        || bootstrapFailure.getCause() instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                LOGGER.log(Level.WARNING,
                        "session admission bootstrap failed; staying fenced out",
                        bootstrapFailure);
            }
        }
    }

    private Disposable startSessionSignalDispatch() {
        return queuedSessionSignals
                .observeOn(SESSION_SIGNAL_DISPATCHER)
                .subscribe(this::dispatchSessionSignal, RxJavaPlugins::onError);
    }

    private void dispatchSessionSignal(SessionSignal signal) {
        if (!isSessionSignalCurrent(signal)) {
            return;
        }
        publishedSessionSignals.onNext(signal);
        if (!isSessionSignalCurrent(signal)) {
            return;
        }
        if (signal instanceof SessionSignal.EpochChanged changed) {
            sessionEpochEvents.onNext(changed.epoch());
        } else if (signal instanceof SessionSignal.AdmissionChanged changed) {
            admissionEvents.onNext(changed.admitted());
        }
    }

    private boolean isSessionSignalCurrent(SessionSignal signal) {
        synchronized (lock) {
            if (sessionEpoch.get() != signal.epoch()) {
                return false;
            }
            if (signal instanceof SessionSignal.EpochChanged) {
                return admissionOpen;
            }
            return admissionOpen == ((SessionSignal.AdmissionChanged) signal).admitted();
        }
    }

    private Single<TokenRefreshOutcome> singleFlight(
            java.util.function.LongFunction<Single<TokenRefreshOutcome>> operation) {
        return singleFlight(null, operation);
    }

    private Single<TokenRefreshOutcome> singleFlight(@Nullable Long expectedEpoch,
            java.util.function.LongFunction<Single<TokenRefreshOutcome>> operation) {
        ensureBootstrap();
        final long capturedEpoch;
        final long flightId = System.nanoTime();
        synchronized (lock) {
            capturedEpoch = sessionEpoch.get();
            if (!admissionOpen || (expectedEpoch != null && expectedEpoch != capturedEpoch)) {
                return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
            }
            if (inFlight != null && inFlight.epoch == capturedEpoch) {
                return fenceDelivery(inFlight.shared, capturedEpoch);
            }
            AtomicReference<CachedFlight> holder = new AtomicReference<>();
            Single<TokenRefreshOutcome> shared = Single.defer(() ->
                            operation.apply(capturedEpoch).flatMap(outcome ->
                                    fenceOutcome(outcome, capturedEpoch, flightId)))
                    .subscribeOn(Schedulers.io())
                    .doOnSuccess(outcome -> releaseOnTerminal(holder, outcome))
                    .doOnError(ignored -> clearInFlight(holder))
                    .cache();
            CachedFlight flight = new CachedFlight(capturedEpoch, flightId, shared, holder);
            holder.set(flight);
            inFlight = flight;
            return fenceDelivery(shared, capturedEpoch);
        }
    }

    private Single<TokenRefreshOutcome> forcedOperation(long capturedEpoch) {
        return tokenStore.readTokens()
                .map(Tokens::getRefreshToken)
                .flatMapSingle(token -> rotateOrRetry(token, capturedEpoch, null))
                .defaultIfEmpty(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
    }

    private Single<TokenRefreshOutcome> conditionalOperation(
            long capturedEpoch, @Nullable String failedAccessToken) {
        return conditionalOperation(capturedEpoch, failedAccessToken, tokenStore.readTokens());
    }

    private Single<TokenRefreshOutcome> conditionalOperation(long capturedEpoch,
            @Nullable String failedAccessToken, Maybe<Tokens> credentials) {
        return credentials.flatMapSingle(tokens -> {
            if (!isSessionCurrent(capturedEpoch)) {
                return Single.just((TokenRefreshOutcome) TokenRefreshOutcome.NoRefreshToken.INSTANCE);
            }
            if (failedAccessToken != null
                    && !failedAccessToken.equals(tokens.getAccessToken())) {
                return Single.just(
                        (TokenRefreshOutcome) new TokenRefreshOutcome.FreshToken(
                                tokens.getAccessToken()));
            }
            return rotateOrRetry(tokens.getRefreshToken(), capturedEpoch, failedAccessToken);
        }).defaultIfEmpty(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
    }

    private Single<TokenRefreshOutcome> rotateOrRetry(
            String refreshToken, long capturedEpoch, @Nullable String failedAccessToken) {
        if (!admitDispatch(capturedEpoch)) {
            return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
        }
        AuthResponse retryResponse = pendingSuccessResponse;
        if (retryResponse != null
                && pendingSuccessEpoch == capturedEpoch
                && pendingSuccessKey != null) {
            return persistSuccess(
                    capturedEpoch, pendingSuccessKey, retryResponse, failedAccessToken);
        }
        PendingRefresh record = tokenStore.readPendingRefresh().blockingGet();
        final String requestKey;
        if (record != null) {
            if (record.getSessionEpoch() != capturedEpoch
                    || !record.getPredecessorRefreshToken().equals(refreshToken)) {
                return finalizeTerminalRecovery(capturedEpoch);
            }
            requestKey = record.getRequestKey();
        } else {
            requestKey = UUID.randomUUID().toString();
        }
        final String dispatchKey = requestKey;
        if (!tokenStore.reservePendingRefresh(
                capturedEpoch, refreshToken, dispatchKey).blockingGet()) {
            return Single.just(TokenRefreshOutcome.TransientFailure.INSTANCE);
        }
        if (!admitDispatch(capturedEpoch)) {
            return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
        }
        Single<Boolean> readiness = serverWakeGate == null
                ? Single.just(true)
                : serverWakeGate.awaitReady();
        return readiness.flatMap(ready -> {
            if (!ready) {
                return Single.just(TokenRefreshOutcome.TransientFailure.INSTANCE);
            }
            // Readiness may take most of the wake window; logout or account
            // replacement during that wait must fence the old refresh POST.
            if (!admitDispatch(capturedEpoch)) {
                return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
            }
            return Single.fromCallable(() -> authApi.get()
                            .refresh(dispatchKey, new RefreshRequest(refreshToken))
                            .execute())
                    .flatMap(response -> handleResponse(
                            response, capturedEpoch, dispatchKey, failedAccessToken))
                    .onErrorResumeNext(error -> {
                        if (error instanceof IOException) {
                            return Single.just(TokenRefreshOutcome.TransientFailure.INSTANCE);
                        }
                        return Single.error(error);
                    });
        });
    }

    private boolean admitDispatch(long expectedEpoch) {
        return admissionOpen && sessionEpoch.get() == expectedEpoch;
    }

    private Single<TokenRefreshOutcome> handleResponse(
            Response<AuthResponse> response,
            long capturedEpoch,
            String requestKey,
            @Nullable String failedAccessToken) throws IOException {
        if (!admitDispatch(capturedEpoch)) {
            return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
        }
        AuthResponse body = response.body();
        if (response.isSuccessful() && body != null) {
            pendingSuccessResponse = body;
            pendingSuccessEpoch = capturedEpoch;
            pendingSuccessKey = requestKey;
            return persistSuccess(capturedEpoch, requestKey, body, failedAccessToken);
        }
        String rawError = response.errorBody() == null ? null : response.errorBody().string();
        String errorCode = ErrorResponse.errorCodeOf(rawError);
        int status = response.code();
        if (TokenRefreshRules.isRecoveryUnavailable(status, errorCode)) {
            return finalizeTerminalRecovery(capturedEpoch);
        }
        if (TokenRefreshRules.isDefinitiveRejection(status, errorCode)) {
            return rejectIfCurrent(capturedEpoch);
        }
        if (TokenRefreshRules.isTransientStatus(status, errorCode)
                || status == 408
                || (status >= 400 && !TokenRefreshRules.isDefinitiveRejection(status, errorCode))) {
            return Single.just(TokenRefreshOutcome.TransientFailure.INSTANCE);
        }
        return Single.just(TokenRefreshOutcome.TransientFailure.INSTANCE);
    }

    private Single<TokenRefreshOutcome> persistSuccess(
            long capturedEpoch,
            String requestKey,
            AuthResponse body,
            @Nullable String failedAccessToken) {
        long responseDeadline = System.currentTimeMillis()
                + body.getAccessTokenExpiresIn() * 1_000L;
        Long jwtExp = jwtExpEpochMs(body.getAccessToken());
        long expiresAt = jwtExp == null
                ? responseDeadline
                : Math.min(responseDeadline, jwtExp);
        RecallWindowConfig recall = new RecallWindowConfig(
                body.getRecallWindowSeconds(), body.getGroupAdminMayRecallAfterWindow());
        return tokenStore.commitRefreshRotation(
                        capturedEpoch,
                        requestKey,
                        body.getAccessToken(),
                        expiresAt,
                        body.getRefreshToken(),
                        recall)
                .andThen(Single.fromCallable(() -> {
                    if (!admitDispatch(capturedEpoch)) {
                        return TokenRefreshOutcome.NoRefreshToken.INSTANCE;
                    }
                    pendingSuccessResponse = null;
                    pendingSuccessKey = null;
                    detachMatchingFlight(capturedEpoch);
                    sessionEvents.emitSessionRefreshed();
                    return new TokenRefreshOutcome.FreshToken(body.getAccessToken());
                }))
                .onErrorResumeNext(error -> {
                    if (admitDispatch(capturedEpoch)) {
                        return Single.just(TokenRefreshOutcome.TransientFailure.INSTANCE);
                    }
                    return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
                });
    }

    private Single<TokenRefreshOutcome> finalizeTerminalRecovery(long expectedEpoch) {
        synchronized (lock) {
            if (!admissionOpen || sessionEpoch.get() != expectedEpoch) {
                return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
            }
        }
        Runnable hook = terminalRecoveryTestHookAfterAdmissionCheck;
        if (hook != null) {
            hook.run();
        }
        SessionCloseMarker marker = closeAdmissionIfCurrentSynchronously(expectedEpoch);
        if (marker == null) {
            return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
        }
        tokenStore.markSessionReauthRequired(expectedEpoch).blockingAwait();
        sessionEvents.emitReauthenticationRequired();
        return Single.just(TokenRefreshOutcome.RecoveryRequired.INSTANCE);
    }

    private Single<TokenRefreshOutcome> rejectIfCurrent(long expectedEpoch) {
        SessionCloseMarker marker = closeAdmissionIfCurrentSynchronously(expectedEpoch);
        if (marker == null) {
            return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
        }
        Completable finish = tokenStore.clear()
                .andThen(tokenStore.markSessionClosed(marker.closingEpoch))
                .andThen(Completable.fromAction(sessionEvents::emitLoggedOut));
        Completable cleanup;
        if (accountDataCleaner == null) {
            cleanup = tokenStore.reserveSessionClosing(expectedEpoch).ignoreElement().andThen(finish);
        } else {
            cleanup = tokenStore.reserveSessionClosing(expectedEpoch)
                    .ignoreElement()
                    .andThen(accountDataCleaner.clearForLogout(finish));
        }
        return cleanup.andThen(Single.just(TokenRefreshOutcome.Rejected.INSTANCE));
    }

    private void releaseOnTerminal(
            AtomicReference<CachedFlight> holder, TokenRefreshOutcome outcome) {
        if (outcome instanceof TokenRefreshOutcome.TransientFailure
                || outcome instanceof TokenRefreshOutcome.RecoveryRequired) {
            clearInFlight(holder);
            return;
        }
        if (outcome instanceof TokenRefreshOutcome.FreshToken) {
            detachFlightHolder(holder);
        }
    }

    private void detachMatchingFlight(long epoch) {
        synchronized (lock) {
            if (inFlight != null && inFlight.epoch == epoch) {
                inFlight = null;
            }
        }
    }

    private void detachFlightHolder(AtomicReference<CachedFlight> holder) {
        synchronized (lock) {
            CachedFlight flight = holder.get();
            if (flight != null && inFlight == flight) {
                inFlight = null;
            }
        }
    }

    private void clearInFlight(AtomicReference<CachedFlight> holder) {
        synchronized (lock) {
            CachedFlight flight = holder.get();
            if (flight != null && inFlight == flight) {
                inFlight = null;
            }
        }
    }

    private Single<TokenRefreshOutcome> fenceDelivery(
            Single<TokenRefreshOutcome> upstream, long capturedEpoch) {
        return upstream.flatMap(outcome -> fenceOutcome(outcome, capturedEpoch, Long.MIN_VALUE));
    }

    private Single<TokenRefreshOutcome> fenceOutcome(
            TokenRefreshOutcome outcome, long capturedEpoch, long flightId) {
        if (!isSessionCurrent(capturedEpoch)) {
            if (outcome instanceof TokenRefreshOutcome.Rejected
                    || outcome instanceof TokenRefreshOutcome.RecoveryRequired) {
                return Single.just(outcome);
            }
            return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
        }
        synchronized (lock) {
            if (inFlight != null
                    && inFlight.epoch == capturedEpoch
                    && inFlight.flightId != flightId
                    && outcome instanceof TokenRefreshOutcome.FreshToken) {
                return Single.just(TokenRefreshOutcome.NoRefreshToken.INSTANCE);
            }
        }
        return Single.just(outcome);
    }

    @Nullable
    private static Long jwtExpEpochMs(@NonNull String accessToken) {
        String[] parts = accessToken.split("\\.");
        if (parts.length < 2) {
            return null;
        }
        try {
            String payloadJson = new String(
                    Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            int expIndex = payloadJson.indexOf("\"exp\":");
            if (expIndex < 0) {
                return null;
            }
            int start = expIndex + 6;
            int end = start;
            while (end < payloadJson.length()
                    && Character.isDigit(payloadJson.charAt(end))) {
                end++;
            }
            if (end == start) {
                return null;
            }
            return Long.parseLong(payloadJson.substring(start, end)) * 1_000L;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Optional<String> freshToken(TokenRefreshOutcome outcome) {
        return outcome instanceof TokenRefreshOutcome.FreshToken fresh
                ? Optional.of(fresh.getAccessToken())
                : Optional.empty();
    }

    private record SessionCloseMarker(long activeEpoch, long closingEpoch) {
    }

    public sealed interface SessionSignal
            permits SessionSignal.EpochChanged, SessionSignal.AdmissionChanged {
        long epoch();

        record EpochChanged(long epoch) implements SessionSignal {
        }

        record AdmissionChanged(long epoch, boolean admitted) implements SessionSignal {
        }
    }

    private static final class CachedFlight {
        public final long epoch;
        public final long flightId;
        public final Single<TokenRefreshOutcome> shared;
        public final AtomicReference<CachedFlight> holder;

        public CachedFlight(
                long epoch,
                long flightId,
                Single<TokenRefreshOutcome> shared,
                AtomicReference<CachedFlight> holder) {
            this.epoch = epoch;
            this.flightId = flightId;
            this.shared = shared;
            this.holder = holder;
        }
    }
}
