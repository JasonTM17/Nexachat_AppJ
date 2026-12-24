package com.nexachat.data.support;

import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.client.ApiResult;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.exceptions.Exceptions;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.function.Consumer;
import retrofit2.Call;
/** Adapts message HTTP results and reports reachability without owning subscriptions. */
public final class MessageCalls {
    private final Consumer<Boolean> reachability;

    public MessageCalls(Consumer<Boolean> reachability) {
        this.reachability = reachability;
    }

    /**
     * Adapts safeApiCall into the repository Result contract. Empty successful
     * bodies can surface as an erased cast later, so they become a typed
     * unexpected-empty-body failure instead of escaping the stream.
     */
    public <T> Single<Result<T>> call(Call<T> call) {
        return ApiResult.safeApiCall(call)
                .doOnSuccess(result ->
                        reachability.accept(!(result instanceof ApiResult.NetworkError<?>)))
                .<Result<T>>map(result -> {
            if (result instanceof ApiResult.Success<?> success) {
                @SuppressWarnings("unchecked") T body = (T) success.getBody();
                return new Result.Success<>(body);
            }
            if (result instanceof ApiResult.HttpError<?> http) {
                return Result.failure(ApiError.from(http.getStatus(), http.getErrorCode()));
            }
            ApiResult.NetworkError<?> network = (ApiResult.NetworkError<?>) result;
            return Result.failure(new ApiError.Network(network.getCause().getMessage()));
        }).onErrorReturn(error -> {
            Exceptions.throwIfFatal(error);
            return Result.failure(error instanceof ClassCastException
                    ? new ApiError.Unknown("UNEXPECTED_EMPTY_BODY")
                    : new ApiError.Network(error.getMessage()));
        }).subscribeOn(Schedulers.io());
    }
}
