package com.nexachat.summary;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import java.io.IOException;
import java.util.Objects;
import java.util.concurrent.Executor;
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
    private final MutableLiveData<Boolean> consent = new MutableLiveData<>(false);
    private final MutableLiveData<SummaryError> lastError = new MutableLiveData<>();
    private final MutableLiveData<SummaryError> updateError = new MutableLiveData<>();

    private volatile boolean confirmedConsent;
    private volatile boolean lastPublishedConsent;
    private volatile long generation;
    private volatile Call<AiSummaryConsentResponse> activeCall;

    @Inject
    public AiConsentRepository(
            AiConsentApi api,
            @Named("summary_main") Executor mainExecutor,
            SummaryRepository summaryRepository) {
        this.api = Objects.requireNonNull(api, "api");
        this.mainExecutor = Objects.requireNonNull(mainExecutor, "mainExecutor");
        this.summaryRepository = Objects.requireNonNull(summaryRepository, "summaryRepository");
    }

    AiConsentRepository(AiConsentApi api, SummaryRepository summaryRepository) {
        this(api, Runnable::run, summaryRepository);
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
        long token = ++generation;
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
                if (token != generation) {
                    return;
                }
                if (response.isSuccessful() && response.body() != null
                        && response.body().getAiSummaryConsent() != null) {
                    confirmedConsent = response.body().getAiSummaryConsent();
                    publish(token, confirmedConsent, null);
                    activeCall = null;
                    return;
                }
                publish(token, confirmedConsent, mapResponseError(response));
                activeCall = null;
            }

            @Override
            public void onFailure(Call<AiSummaryConsentResponse> ignored, Throwable failure) {
                if (token == generation) {
                    publish(token, confirmedConsent, SummaryErrorMapper.fromFailure(failure));
                    activeCall = null;
                }
            }
        });
    }

    public void setConsent(boolean value) {
        setConsent(value, null);
    }

    public void setConsent(boolean value, @Nullable Runnable onConfirmed) {
        Boolean current = consent.getValue();
        if (current != null && current == value && activeCall == null) {
            if (onConfirmed != null) {
                mainExecutor.execute(onConfirmed);
            }
            return;
        }

        long token = ++generation;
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
                if (token != generation) {
                    return;
                }
                if (response.isSuccessful() && response.body() != null
                        && response.body().getAiSummaryConsent() != null) {
                    confirmedConsent = response.body().getAiSummaryConsent();
                    publish(token, confirmedConsent, null, true);
                    activeCall = null;
                    if (onConfirmed != null) {
                        mainExecutor.execute(onConfirmed);
                    }
                    return;
                }
                publish(token, confirmedConsent, mapResponseError(response), true);
                activeCall = null;
            }

            @Override
            public void onFailure(Call<AiSummaryConsentResponse> ignored, Throwable failure) {
                if (token == generation) {
                    publish(token, confirmedConsent, SummaryErrorMapper.fromFailure(failure), true);
                    activeCall = null;
                }
            }
        });
    }

    private void publish(long token, boolean value, SummaryError error) {
        publish(token, value, error, false);
    }

    private void publish(long token, boolean value, SummaryError error, boolean fromWrite) {
        mainExecutor.execute(() -> {
            if (token != generation) {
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
