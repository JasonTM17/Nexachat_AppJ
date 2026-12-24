package com.nexachat.summary.repository;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.data.support.SessionOperationTracker;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import com.nexachat.summary.api.AiConsentApi;
import com.nexachat.summary.dto.AiSummaryConsentRequest;
import com.nexachat.summary.dto.AiSummaryConsentResponse;
import com.nexachat.summary.model.SummaryError;
import com.nexachat.summary.model.SummaryErrorMapper;
/** Account-level consent state with optimistic updates and rollback on failure. */
public final class AiConsentRepository {
    private final AiConsentApi api;
    private final Executor mainExecutor;
    private final SummaryRepository summaryRepository;
    private final SessionOperationTracker sessionOperations;
    private final LongSupplier epoch;
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private final MutableLiveData<Boolean> consent = new MutableLiveData<>(false);
    private final MutableLiveData<SummaryError> lastError = new MutableLiveData<>();
    private final MutableLiveData<SummaryError> updateError = new MutableLiveData<>();

    private final AtomicLong generation = new AtomicLong();
    private long sessionGeneration;
    private boolean sessionOpen = true;
    @Nullable private Confirmed confirmed;
    @Nullable private volatile Pending activeCall;
    // Accessed by the main executor, alongside the LiveData it reflects.
    private boolean lastPublishedConsent;
    @Nullable private SessionScope publishedScope;
    @Nullable private UpdateFailure publishedUpdateFailure;

    public AiConsentRepository(AiConsentApi api, Executor mainExecutor, SummaryRepository summaryRepository,
            SessionEvents sessionEvents, SessionOperationTracker sessionOperations, TokenRefresher tokenRefresher) {
        this(api, mainExecutor, summaryRepository, sessionEvents, sessionOperations, tokenRefresher::sessionEpoch);
    }

    public AiConsentRepository(AiConsentApi api, Executor mainExecutor, SummaryRepository summaryRepository,
            @Nullable SessionEvents sessionEvents, SessionOperationTracker sessionOperations, LongSupplier epoch) {
        this.api = Objects.requireNonNull(api, "api");
        this.mainExecutor = Objects.requireNonNull(mainExecutor, "mainExecutor");
        this.summaryRepository = Objects.requireNonNull(summaryRepository, "summaryRepository");
        this.sessionOperations = Objects.requireNonNull(sessionOperations, "sessionOperations");
        this.epoch = Objects.requireNonNull(epoch, "epoch");
        if (sessionEvents != null) {
            subscriptions.add(sessionEvents.getEvents().subscribe(this::onSessionEvent));
            subscriptions.add(sessionEvents.getLifecycleEvents().subscribe(this::onSessionEvent));
        }
    }

    public AiConsentRepository(AiConsentApi api, Executor mainExecutor, SummaryRepository summaryRepository,
            @Nullable SessionEvents sessionEvents) {
        this(api, mainExecutor, summaryRepository, sessionEvents, new SessionOperationTracker(), () -> 1L);
    }

    public AiConsentRepository(AiConsentApi api, SummaryRepository summaryRepository) {
        this(api, summaryRepository, null);
    }

    public AiConsentRepository(AiConsentApi api, SummaryRepository summaryRepository, @Nullable SessionEvents sessionEvents) {
        this(api, Runnable::run, summaryRepository, sessionEvents);
    }

    private void onSessionEvent(SessionEvents.Event event) {
        if (event instanceof SessionEvents.Event.SessionClosing
                || event instanceof SessionEvents.Event.LoggedOut
                || event instanceof SessionEvents.Event.ReauthenticationRequired
                || event instanceof SessionEvents.Event.SessionAvailable) {
            reset(event instanceof SessionEvents.Event.SessionAvailable);
        }
    }

    private void reset(boolean open) {
        Pending previous;
        long resetGeneration;
        synchronized (this) {
            sessionOpen = open;
            resetGeneration = ++sessionGeneration;
            generation.incrementAndGet();
            previous = activeCall;
            activeCall = null;
            confirmed = null;
        }
        if (previous != null) previous.work().dispose();
        mainExecutor.execute(() -> {
            synchronized (this) {
                if (sessionGeneration != resetGeneration) return;
            }
            if (publishedScope != null && publishedScope.generation() == resetGeneration) return;
            long token = generation.get();
            publishedScope = null;
            lastPublishedConsent = false;
            summaryRepository.clearCache();
            consent.setValue(false);
            if (token != generation.get()) return;
            publishUpdateError(null, null);
            if (token == generation.get()) lastError.setValue(null);
        });
    }

    /** Capture when the view displaying or requesting consent is created. */
    @Nullable
    public SessionScope currentSession() {
        long boundary = sessionOperations.currentGeneration();
        SessionScope scope;
        synchronized (this) {
            scope = new SessionScope(boundary, sessionGeneration);
        }
        return isCurrent(scope) ? scope : null;
    }

    public boolean isCurrent(@Nullable SessionScope scope) {
        if (scope == null || !sessionOperations.isCurrent(scope.boundary())) return false;
        synchronized (this) {
            return accepts(scope);
        }
    }

    private boolean accepts(SessionScope scope) {
        return sessionOpen && sessionGeneration == scope.generation();
    }

    public boolean isConsentConfirmed() {
        return isConsentConfirmed(currentSession());
    }

    public boolean isConsentConfirmed(@Nullable SessionScope scope) {
        if (!isCurrent(scope)) return false;
        synchronized (this) {
            return activeCall == null && accepts(scope) && Boolean.TRUE.equals(confirmedValue(scope));
        }
    }

    public LiveData<Boolean> aiSummaryConsent() {
        return consent;
    }

    public boolean visibleConsent(@Nullable SessionScope scope) {
        return isCurrent(scope) && scope.equals(publishedScope) && lastPublishedConsent;
    }

    public LiveData<SummaryError> error() {
        return lastError;
    }

    /** Errors for explicit writes, separate from passive settings reads. */
    public LiveData<SummaryError> updateError() {
        return updateError;
    }

    @Nullable
    public SummaryError visibleUpdateError(@Nullable SessionScope scope) {
        UpdateFailure failure = publishedUpdateFailure;
        return isCurrent(scope) && failure != null && scope.equals(failure.scope()) ? failure.error() : null;
    }

    public void clearUpdateError(@Nullable SessionScope scope) {
        UpdateFailure expected = publishedUpdateFailure;
        mainExecutor.execute(() -> {
            if (expected != null && expected == publishedUpdateFailure
                    && isCurrent(scope) && scope.equals(expected.scope())) {
                publishUpdateError(null, null);
            }
        });
    }

    public void clearUpdateError() {
        clearUpdateError(currentSession());
    }

    public void refresh() {
        refresh(currentSession());
    }

    public void refresh(@Nullable SessionScope scope) {
        load(scope, null, null);
    }

    public void setConsent(boolean value) {
        setConsent(value, null);
    }

    public void setConsent(boolean value, @Nullable Runnable onConfirmed) {
        setConsent(currentSession(), value, onConfirmed);
    }

    public void setConsent(@Nullable SessionScope scope, boolean value, @Nullable Runnable onConfirmed) {
        load(scope, value, onConfirmed);
    }

    private void load(@Nullable SessionScope scope, @Nullable Boolean requested, @Nullable Runnable onConfirmed) {
        if (!isCurrent(scope)) return;

        Pending previous;
        Pending request;
        long token;
        synchronized (this) {
            if (!accepts(scope)) return;
            previous = activeCall;
            if (requested != null && requested.equals(confirmedValue(scope)) && previous == null) {
                token = generation.get();
                request = null;
            } else {
                token = generation.incrementAndGet();
                activeCall = request = new Pending(scope, token, requested, onConfirmed, new SerialDisposable());
            }
        }
        if (request == null) {
            if (onConfirmed != null) {
                mainExecutor.execute(() -> {
                    if (isLatest(scope, token)) onConfirmed.run();
                });
            }
            return;
        }
        if (previous != null) previous.work().dispose();
        if (requested != null) {
            mainExecutor.execute(() -> publish(scope, token, requested, null, true));
        }
        request.work().set(sessionOperations.track(Single.defer(() -> {
            if (!isLatest(scope, token)) return Single.error(new CancellationException("Consent session ended"));
            long sessionEpoch = epoch.getAsLong();
            if (!isLatest(scope, token)) return Single.error(new CancellationException("Consent session ended"));
            SessionBoundRequest session = new SessionBoundRequest(sessionEpoch);
            return ApiResult.safeApiCall(requested == null ? api.getSettings(session)
                    : api.updateSettings(new AiSummaryConsentRequest(requested), session));
        })).subscribeOn(Schedulers.io()).subscribe(
                result -> mainExecutor.execute(() -> complete(request, result)),
                error -> mainExecutor.execute(() -> complete(request, null, SummaryErrorMapper.fromFailure(error)))));
    }

    private void complete(Pending request, ApiResult<AiSummaryConsentResponse> result) {
        if (result instanceof ApiResult.Success<AiSummaryConsentResponse> success
                && success.getBody() != null && success.getBody().getAiSummaryConsent() != null) {
            complete(request, success.getBody().getAiSummaryConsent(), null);
        } else if (result instanceof ApiResult.HttpError<AiSummaryConsentResponse> failure) {
            complete(request, null, SummaryErrorMapper.fromHttpCode(failure.getStatus(), failure.getErrorCode(), false));
        } else if (result instanceof ApiResult.NetworkError<AiSummaryConsentResponse> failure) {
            complete(request, null, SummaryErrorMapper.fromFailure(failure.getCause()));
        } else {
            complete(request, null, SummaryError.UNKNOWN);
        }
    }

    private void complete(Pending request, @Nullable Boolean value, @Nullable SummaryError error) {
        SessionScope scope = request.scope();
        if (!isLatest(scope, request.token())) return;
        boolean published;
        synchronized (this) {
            if (!accepts(scope) || activeCall != request) return;
            activeCall = null;
            if (value != null) confirmed = new Confirmed(scope, value);
            published = Boolean.TRUE.equals(confirmedValue(scope));
        }
        boolean write = request.requested() != null;
        if (write && value != null && !request.requested().equals(value)) error = SummaryError.UNKNOWN;
        publish(scope, request.token(), published, error, write);
        if (error == null && write && value != null && request.onConfirmed() != null
                && isLatest(scope, request.token())) {
            request.onConfirmed().run();
        }
    }

    @Nullable
    private Boolean confirmedValue(SessionScope scope) {
        return confirmed != null && confirmed.scope().equals(scope) ? confirmed.value() : null;
    }

    private boolean isLatest(@Nullable SessionScope scope, long token) {
        return generation.get() == token && isCurrent(scope);
    }

    private void publish(SessionScope scope, long token, boolean value, @Nullable SummaryError error, boolean write) {
        if (!isLatest(scope, token)) return;
        publishedScope = scope;
        if (value != lastPublishedConsent) {
            lastPublishedConsent = value;
            summaryRepository.clearCache();
        }
        if (!isLatest(scope, token)) return;
        consent.setValue(value);
        if (!isLatest(scope, token)) return;
        if (write) publishUpdateError(scope, error);
        if (isLatest(scope, token)) lastError.setValue(error);
    }

    private void publishUpdateError(@Nullable SessionScope scope, @Nullable SummaryError error) {
        publishedUpdateFailure = scope == null || error == null ? null : new UpdateFailure(scope, error);
        updateError.setValue(error);
    }

    public record SessionScope(long boundary, long generation) { }

    private record Confirmed(SessionScope scope, boolean value) { }

    private record UpdateFailure(SessionScope scope, SummaryError error) { }

    private record Pending(SessionScope scope, long token, @Nullable Boolean requested,
            @Nullable Runnable onConfirmed, SerialDisposable work) { }
}
