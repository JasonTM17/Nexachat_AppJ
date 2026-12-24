package com.nexachat.feature.ask.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.data.support.SessionOperationTracker;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;
import com.nexachat.feature.ask.api.AskApi;
import com.nexachat.feature.ask.dto.AskHistoryValidation;
import com.nexachat.feature.ask.dto.AskRequest;
import com.nexachat.feature.ask.dto.AskResponse;
import com.nexachat.feature.ask.dto.AskVerifiedPriorTurn;
import com.nexachat.feature.ask.model.AskError;
import com.nexachat.feature.ask.model.AskErrorMapper;
import com.nexachat.feature.ask.model.AskErrorMapping;
/** Cancellable ask API boundary. Answers are returned to the caller and never cached. */
public final class AskRepository {
    private final AskApi api;
    private final SessionOperationTracker sessions;
    private final LongSupplier epoch;
    private final Scheduler requestScheduler;

    public AskRepository(AskApi api, SessionOperationTracker sessions, TokenRefresher tokenRefresher) {
        this(api, sessions, tokenRefresher::sessionEpoch, Schedulers.io());
    }

    public AskRepository(AskApi api, SessionOperationTracker sessions, LongSupplier epoch, Scheduler requestScheduler) {
        this.api = Objects.requireNonNull(api, "api");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.epoch = Objects.requireNonNull(epoch, "epoch");
        this.requestScheduler = Objects.requireNonNull(requestScheduler, "requestScheduler");
    }

    public long sessionBoundary() {
        return sessions.currentGeneration();
    }

    public boolean isSessionCurrent(long boundary) {
        return sessions.isCurrent(boundary);
    }

    @NonNull
    public Cancellable ask(
            @NonNull String conversationId,
            @NonNull AskRequest request,
            long boundary,
            @NonNull ResultCallback callback) {
        Objects.requireNonNull(conversationId, "conversationId");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(callback, "callback");

        String question = request.getQuestion().trim();
        if (conversationId.trim().isEmpty() || question.isEmpty() || question.length() > 500
                || !areVerifiedTurnsValid(request.getVerifiedPriorTurns())) {
            callback.onError(new AskErrorMapping(AskError.VALIDATION, null));
            return () -> { };
        }

        AskRequest normalized = request.withQuestion(question);
        return execute(boundary, session -> api.ask(conversationId, normalized, session),
                callback::onSuccess, callback::onError);
    }

    @NonNull
    public Cancellable validateHistory(
            @NonNull String conversationId,
            @NonNull List<String> receipts,
            long boundary,
            @NonNull HistoryCallback callback) {
        Objects.requireNonNull(conversationId, "conversationId");
        Objects.requireNonNull(receipts, "receipts");
        Objects.requireNonNull(callback, "callback");

        List<String> batch = new ArrayList<>(receipts);
        if (conversationId.trim().isEmpty() || batch.isEmpty() || batch.size() > AskHistoryValidation.MAX_RECEIPTS
                || !batch.stream().allMatch(AskRepository::isReceiptValid)) {
            callback.onError(new AskErrorMapping(AskError.VALIDATION, null));
            return () -> { };
        }

        AskHistoryValidation.Request request = new AskHistoryValidation.Request(batch);
        return execute(boundary, session -> api.validateHistory(conversationId, request, session),
                response -> {
                    List<Boolean> validity = response.validatedResults(batch.size());
                    if (validity == null) {
                        callback.onError(new AskErrorMapping(AskError.UNKNOWN, null));
                    } else {
                        callback.onSuccess(validity, response.validatedReasons(batch.size()));
                    }
                }, callback::onError);
    }

    private <T> Cancellable execute(
            long boundary,
            Function<SessionBoundRequest, Call<T>> newCall,
            Consumer<T> onSuccess,
            Consumer<AskErrorMapping> onError) {
        Single<Response<T>> execution = Single.create(emitter -> {
            if (!isSessionCurrent(boundary)) {
                emitter.tryOnError(new CancellationException("Ask session ended"));
                return;
            }
            long authorizedEpoch = epoch.getAsLong();
            if (!isSessionCurrent(boundary) || emitter.isDisposed()) {
                emitter.tryOnError(new CancellationException("Ask session ended"));
                return;
            }
            Call<T> call = newCall.apply(new SessionBoundRequest(authorizedEpoch));
            emitter.setCancellable(call::cancel);
            if (!emitter.isDisposed()) {
                call.enqueue(new Callback<>() {
                    @Override
                    public void onResponse(Call<T> ignored, Response<T> response) {
                        if (emitter.isDisposed()) {
                            closeBody(response.errorBody());
                        } else {
                            emitter.onSuccess(response);
                        }
                    }

                    @Override
                    public void onFailure(Call<T> ignored, Throwable failure) {
                        emitter.tryOnError(failure);
                    }
                });
            }
        });
        return sessions.track(execution).subscribeOn(requestScheduler).subscribe(response -> {
            if (!isSessionCurrent(boundary)) {
                closeBody(response.errorBody());
            } else if (response.isSuccessful() && response.body() != null) {
                onSuccess.accept(response.body());
            } else if (response.isSuccessful()) {
                onError.accept(new AskErrorMapping(AskError.UNKNOWN, null));
            } else {
                AskErrorMapping error = AskErrorMapper.fromHttp(response.code(), readBody(response.errorBody()));
                if (isSessionCurrent(boundary)) onError.accept(error);
            }
        }, failure -> {
            if (isSessionCurrent(boundary)) onError.accept(AskErrorMapper.fromFailure(failure));
        })::dispose;
    }

    private static boolean areVerifiedTurnsValid(List<AskVerifiedPriorTurn> turns) {
        if (turns.size() > 3) return false;
        for (AskVerifiedPriorTurn turn : turns) {
            if (turn == null || turn.getQuestion().isBlank() || turn.getQuestion().length() > 500
                    || turn.getAnswer().isBlank() || turn.getAnswer().length() > 4000
                    || !isReceiptValid(turn.getReceipt())) {
                return false;
            }
        }
        return true;
    }

    private static boolean isReceiptValid(@Nullable String value) {
        return value != null && !value.isBlank() && value.length() <= AskHistoryValidation.MAX_RECEIPT_LENGTH;
    }

    private static void closeBody(@Nullable ResponseBody body) {
        if (body != null) body.close();
    }

    @Nullable
    private static String readBody(@Nullable ResponseBody body) {
        if (body == null) {
            return null;
        }
        try (body) {
            return body.string();
        } catch (IOException ignored) {
            return null;
        }
    }

    public interface ResultCallback {
        void onSuccess(@NonNull AskResponse response);
        void onError(@NonNull AskErrorMapping error);
    }

    public interface HistoryCallback {
        void onSuccess(@NonNull List<Boolean> valid, @Nullable List<String> reasons);
        void onError(@NonNull AskErrorMapping error);
    }

    public interface Cancellable {
        void cancel();
    }
}
