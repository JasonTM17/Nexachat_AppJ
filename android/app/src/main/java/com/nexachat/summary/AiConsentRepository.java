package com.nexachat.summary;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.core.network.SessionEvents;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import javax.inject.Inject;
import javax.inject.Named;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

/** Account-level consent state with optimistic updates and rollback on failure. */
public final class AiConsentRepository {
    private final AiConsentApi api;
    private final Executor mainExecutor;
    private final SummaryRepository summaryRepository;
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private final MutableLiveData<Boolean> consent = new MutableLiveData<>(false);
    private final MutableLiveData<SummaryError> lastError = new MutableLiveData<>();
    private final MutableLiveData<SummaryError> updateError = new MutableLiveData<>();

    private volatile boolean confirmedConsent;
    private volatile boolean confirmedKnown;
    private volatile boolean lastPublishedConsent;
    private final AtomicLong generation = new AtomicLong();
    private volatile Call<AiSummaryConsentResponse> activeCall;

    @Inject
    public AiConsentRepository(
            AiConsentApi api,
            @Named("summary_main") Executor mainExecutor,
            SummaryRepository summaryRepository) {
        this(api, mainExecutor, summaryRepository, null);
    }

    public AiConsentRepository(
            AiConsentApi api,
            @Named("summary_main") Executor mainExecutor,
            SummaryRepository summaryRepository,
            @Nullable SessionEvents sessionEvents) {
        this.api = Objects.requireNonNull(api, "api");
        this.mainExecutor = Objects.requireNonNull(mainExecutor, "mainExecutor");
        this.summaryRepository = Objects.requireNonNull(summaryRepository, "summaryRepository");
        if (sessionEvents != null) {
            subscriptions.add(sessionEvents.getEvents().subscribe(event -> {
                if (event instanceof SessionEvents.Event.LoggedOut
                        || event instanceof SessionEvents.Event.ReauthenticationRequired) {
                    resetForSessionBoundary();
                }
            }, ignored -> { }));
        }
    }

    AiConsentRepository(AiConsentApi api, SummaryRepository summaryRepository) {
        this(api, Runnable::run, summaryRepository, null);
    }

    AiConsentRepository(
            AiConsentApi api,
            SummaryRepository summaryRepository,
            @Nullable SessionEvents sessionEvents) {
        this(api, Runnable::run, summaryRepository, sessionEvents);
    }

    /** Clears account-scoped consent state on logout or re-authentication boundaries. */
    public void resetForSessionBoundary() {
        long token = generation.incrementAndGet();
        cancelActiveCall();
        confirmedConsent = false;
        confirmedKnown = false;
        mainExecutor.execute(() -> {
            if (token != generation.get()) {
                return;
            }
            lastPublishedConsent = false;
            summaryRepository.clearCache();
            consent.setValue(false);
            updateError.setValue(null);
            lastError.setValue(null);
        });
    }

    public boolean isConsentConfirmed() {
        return confirmedKnown && confirmedConsent && activeCall == null;
    }

    public LiveData<Boolean> aiSummaryConsent() {
        return consent;
    }

    public LiveData<SummaryError> error() {
        return lastError;
    }

    /**
     * Error produced by explicit consent mutations ({@link #setConsent}), isolated
     * from background {@link #refresh()} failures so passive listeners do not toast
     * failed updates when opening settings.
     */
    public LiveData<SummaryError> updateError() {
        return updateError;
    }

    /** Clears the latest consent write error once handled by a UI observer. */
    public void clearUpdateError() {
        mainExecutor.execute(() -> updateError.setValue(null));
    }

    public void refresh() {
        long token = generation.incrementAndGet();
        cancelActiveCall();
        final Call<AiSummaryConsentResponse> call;
        try {
            call = api.getSettings();
        } catch (RuntimeException failure) {
            publish(token, confirmedConsent, SummaryErrorMapper.fromFailure(failure));
            return;
        }
        activeCall = call;
        call.enqueue(new Callback<>() {
            @Override
            public void onResponse(
                    Call<AiSummaryConsentResponse> ignored,
                    Response<AiSummaryConsentResponse> response) {
                if (token != generation.get()) {
                    return;
                }
                if (response.isSuccessful() && response.body() != null
                        && response.body().getAiSummaryConsent() != null) {
                    confirmedConsent = response.body().getAiSummaryConsent();
                    confirmedKnown = true;
                    activeCall = null;
                    publish(token, confirmedConsent, null);
                    return;
                }
                activeCall = null;
                publish(token, confirmedConsent, mapResponseError(response));
            }

            @Override
            public void onFailure(Call<AiSummaryConsentResponse> ignored, Throwable failure) {
                if (token == generation.get()) {
                    activeCall = null;
                    publish(token, confirmedConsent, SummaryErrorMapper.fromFailure(failure));
                }
            }
        });
    }

    public void setConsent(boolean value) {
        setConsent(value, null);
    }

    public void setConsent(boolean value, @Nullable Runnable onConfirmed) {
        if (confirmedKnown && confirmedConsent == value && activeCall == null) {
            if (onConfirmed != null) {
                mainExecutor.execute(onConfirmed);
            }
            return;
        }

        long token = generation.incrementAndGet();
        cancelActiveCall();
        publish(token, value, null, true);
        final Call<AiSummaryConsentResponse> call;
        try {
            call = api.updateSettings(new AiSummaryConsentRequest(value));
        } catch (RuntimeException failure) {
            publish(token, confirmedConsent, SummaryErrorMapper.fromFailure(failure), true);
            return;
        }
        activeCall = call;
        call.enqueue(new Callback<>() {
            @Override
            public void onResponse(
                    Call<AiSummaryConsentResponse> ignored,
                    Response<AiSummaryConsentResponse> response) {
                if (token != generation.get()) {
                    return;
                }
                if (response.isSuccessful() && response.body() != null
                        && response.body().getAiSummaryConsent() != null) {
                    confirmedConsent = response.body().getAiSummaryConsent();
                    confirmedKnown = true;
                    activeCall = null;
                    publish(token, confirmedConsent, null, true);
                    if (onConfirmed != null) {
                        mainExecutor.execute(onConfirmed);
                    }
                    return;
                }
                activeCall = null;
                publish(token, confirmedConsent, mapResponseError(response), true);
            }

            @Override
            public void onFailure(Call<AiSummaryConsentResponse> ignored, Throwable failure) {
                if (token == generation.get()) {
                    activeCall = null;
                    publish(token, confirmedConsent, SummaryErrorMapper.fromFailure(failure), true);
                }
            }
        });
    }

    private void publish(long token, boolean value, SummaryError error) {
        publish(token, value, error, false);
    }

    private void publish(long token, boolean value, SummaryError error, boolean fromWrite) {
        mainExecutor.execute(() -> {
            if (token != generation.get()) {
                return;
            }
            if (value != lastPublishedConsent) {
                // A different consent generation means cached summaries were produced under
                // other terms; drop them so the next request is answered fresh.
                lastPublishedConsent = value;
                summaryRepository.clearCache();
            }
            consent.setValue(value);
            if (fromWrite) {
                updateError.setValue(error);
            }
            lastError.setValue(error);
        });
    }

    private void cancelActiveCall() {
        if (activeCall != null) {
            activeCall.cancel();
            activeCall = null;
        }
    }

    private static SummaryError mapResponseError(Response<?> response) {
        if (response.isSuccessful()) {
            return SummaryError.UNKNOWN;
        }
        String body = null;
        if (response.errorBody() != null) {
            try {
                body = response.errorBody().string();
            } catch (IOException ignored) {
                body = null;
            }
        }
        return SummaryErrorMapper.fromHttp(response.code(), body);
    }
}
