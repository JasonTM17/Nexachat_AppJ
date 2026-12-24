package com.nexachat.data.repository;

import androidx.annotation.NonNull;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.PhoneNormalizer;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.api.AuthApi;
import com.nexachat.core.network.dto.PasswordResetConfirmRequest;
import com.nexachat.core.network.dto.PasswordResetRequest;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Objects;
import javax.inject.Inject;
import javax.inject.Singleton;
import retrofit2.Call;
/** Public password-reset OTP API (brief 306 contract). */
@Singleton
public final class PasswordResetRepository {

    private final AuthApi authApi;

    @Inject
    public PasswordResetRepository(@NonNull AuthApi authApi) {
        this.authApi = Objects.requireNonNull(authApi, "authApi");
    }

    @NonNull
    public Single<Result<Unit>> requestResetCode(@NonNull String identifier) {
        if (isEmail(identifier)) {
            return callAccepted(authApi.requestPasswordReset(
                    PasswordResetRequest.byEmail(normalizeEmail(identifier))));
        }
        String normalized = PhoneNormalizer.toE164(identifier);
        return callAccepted(authApi.requestPasswordReset(new PasswordResetRequest(normalized)));
    }

    @NonNull
    public Single<Result<Unit>> confirmReset(
            @NonNull String identifier, @NonNull String code, @NonNull String newPassword) {
        if (isEmail(identifier)) {
            return callNoContent(authApi.confirmPasswordReset(PasswordResetConfirmRequest.byEmail(
                    normalizeEmail(identifier), code.trim(), newPassword)));
        }
        String normalized = PhoneNormalizer.toE164(identifier);
        return callNoContent(authApi.confirmPasswordReset(
                new PasswordResetConfirmRequest(normalized, code.trim(), newPassword)));
    }

    private static boolean isEmail(@NonNull String identifier) {
        return identifier.contains("@");
    }

    private static String normalizeEmail(@NonNull String identifier) {
        return identifier.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private Single<Result<Unit>> callAccepted(@NonNull Call<Void> call) {
        return ApiResult.safeApiCall(call)
                .subscribeOn(Schedulers.io())
                .map(result -> {
                    if (result instanceof ApiResult.Success<?>) {
                        return new Result.Success<>(Unit.INSTANCE);
                    }
                    if (result instanceof ApiResult.HttpError<?> httpError) {
                        return Result.<Unit>failure(mapResetError(
                                httpError.getStatus(), httpError.getErrorCode()));
                    }
                    ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
                    return Result.<Unit>failure(
                            new ApiError.Network(networkError.getCause().getMessage()));
                });
    }

    private Single<Result<Unit>> callNoContent(@NonNull Call<Void> call) {
        return ApiResult.safeApiCall(call)
                .subscribeOn(Schedulers.io())
                .map(result -> {
                    if (result instanceof ApiResult.Success<?>) {
                        return new Result.Success<>(Unit.INSTANCE);
                    }
                    if (result instanceof ApiResult.HttpError<?> httpError) {
                        return Result.<Unit>failure(mapResetError(
                                httpError.getStatus(), httpError.getErrorCode()));
                    }
                    ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
                    return Result.<Unit>failure(
                            new ApiError.Network(networkError.getCause().getMessage()));
                });
    }

    public static ApiError mapResetError(int status, String code) {
        if ("INVALID_OR_EXPIRED_CODE".equals(code)) {
            return ApiError.InvalidOrExpiredCode.INSTANCE;
        }
        return ApiError.from(status, code);
    }
}
