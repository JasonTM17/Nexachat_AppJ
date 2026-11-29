package com.nexachat.feature.notes;

import com.nexachat.core.network.ApiResult;
import com.nexachat.core.network.SessionBoundRequest;
import com.nexachat.core.storage.SessionSnapshot;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.feature.safety.ReportReason;
import com.nexachat.feature.safety.SafetyApiException;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import java.util.function.Function;
import javax.inject.Inject;
import retrofit2.Call;
import retrofit2.Retrofit;

public final class NotesRepository {
    final NotesApi api;
    private final TokenStore tokens;

    @Inject
    public NotesRepository(Retrofit retrofit, TokenStore tokens) {
        this.api = retrofit.create(NotesApi.class);
        this.tokens = tokens;
    }

    Single<SessionSnapshot> session() {
        return tokens.readSessionSnapshot();
    }

    public Completable report(long epoch, String noteId, String version, ReportReason reason, String details) {
        String context = details == null || details.isBlank() ? null : details.strip();
        NotesApi.Report body = new NotesApi.Report(noteId, version, reason.name(), context);
        return request(epoch, tag -> api.report(body, tag)).flatMapCompletable(result -> {
            if (result instanceof ApiResult.HttpError<?> failure) {
                return Completable.error(new SafetyApiException(failure.getStatus(), failure.getErrorCode()));
            }
            if (result instanceof ApiResult.NetworkError<?> failure) {
                return Completable.error(failure.getCause());
            }
            return Completable.complete();
        });
    }

    // A refresh of credentials keeps the epoch. Sign-out or another account
    // changes it and invalidates both outstanding reads and pending replies.
    <T> Single<ApiResult<T>> request(long epoch, Function<SessionBoundRequest, Call<T>> call) {
        return session().flatMap(before -> {
            if (!isSession(before, epoch)) {
                return Single.just(sessionEnded());
            }
            return ApiResult.safeApiCall(call.apply(new SessionBoundRequest(epoch))).flatMap(result -> session()
                    .map(after -> isSession(after, epoch) ? result : sessionEnded()));
        });
    }

    private static boolean isSession(SessionSnapshot snapshot, long epoch) {
        return snapshot.getEpoch() == epoch && snapshot.admitsRefresh();
    }

    private static <T> ApiResult<T> sessionEnded() {
        return new ApiResult.HttpError<>(401, "UNAUTHORIZED");
    }
}
