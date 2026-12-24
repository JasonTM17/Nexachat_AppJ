package com.nexachat.data.support;

import androidx.annotation.NonNull;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.network.client.ApiResult;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.function.BiFunction;
import retrofit2.Call;
/** Cancellable Retrofit calls with distinct rules for typed and empty success bodies. */
public final class ConversationCalls {
    public static final String ERROR_UNEXPECTED_EMPTY_BODY = "UNEXPECTED_EMPTY_BODY";

    private ConversationCalls() {}

    /** Maps network-layer outcomes to the domain Result vocabulary. */
    public static <T> Single<Result<T>> call(@NonNull Call<T> call) {
        return call(call, ApiError::from);
    }

    public static <T> Single<Result<T>> call(
            @NonNull Call<T> call,
            @NonNull BiFunction<Integer, String, ApiError> mapError) {
        return safeApiCall(call).map(result -> toDomainResult(result, mapError));
    }

    public static Single<Result<Void>> callVoid(@NonNull Call<?> call) {
        return callVoid(call, ApiError::from);
    }

    public static Single<Result<Void>> callVoid(
            @NonNull Call<?> call,
            @NonNull BiFunction<Integer, String, ApiError> mapError) {
        return safeApiCall(call).map(result -> {
            if (result instanceof ApiResult.Success<?>) return successVoid();
            if (result instanceof ApiResult.HttpError<?> httpError) {
                return Result.<Void>failure(mapError.apply(httpError.getStatus(), httpError.getErrorCode()));
            }
            ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
            return Result.<Void>failure(new ApiError.Network(networkError.getCause().getMessage()));
        });
    }

    /**
     * Shared Retrofit adapter. IO failures stay typed ApiResult values; an
     * erased empty-body cast becomes an unexpected-body error.
     */
    public static <T> Single<ApiResult<T>> safeApiCall(@NonNull Call<T> call) {
        return Single.defer(() -> ApiResult.safeApiCall(call))
                .onErrorResumeNext(error -> {
                    if (error instanceof ClassCastException) {
                        return Single.just(new ApiResult.HttpError<T>(
                                200, ERROR_UNEXPECTED_EMPTY_BODY));
                    }
                    return Single.error(error);
                })
                .subscribeOn(Schedulers.io());
    }

    private static <T> Result<T> toDomainResult(
            ApiResult<T> result,
            BiFunction<Integer, String, ApiError> mapError) {
        if (result instanceof ApiResult.Success<?> success) {
            Object body = success.getBody();
            if (body == null || body instanceof Unit) {
                return Result.<T>failure(new ApiError.Unknown(ERROR_UNEXPECTED_EMPTY_BODY));
            }
            @SuppressWarnings("unchecked")
            T value = (T) body;
            return new Result.Success<>(value);
        }
        if (result instanceof ApiResult.HttpError<?> httpError) {
            return Result.<T>failure(mapError.apply(httpError.getStatus(), httpError.getErrorCode()));
        }
        ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
        return Result.<T>failure(new ApiError.Network(networkError.getCause().getMessage()));
    }

    @SuppressWarnings("unchecked")
    public static <T> T successValue(Result<T> result) {
        return (T) ((Result.Success<?>) result).getValue();
    }

    public static Result<Void> successVoid() {
        return new Result.Success<>(null);
    }
}
