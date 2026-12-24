package com.nexachat.data.support;

import static com.nexachat.data.support.ConversationCalls.call;
import static com.nexachat.data.support.ConversationCalls.callVoid;
import static com.nexachat.data.support.ConversationCalls.successValue;
import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.media.ImageCompressor;
import com.nexachat.core.network.api.ConversationSettingsApi;
import com.nexachat.core.network.dto.ConversationAiOptOutDto;
import com.nexachat.core.network.dto.ConversationUpdateDto;
import com.nexachat.core.network.dto.DisappearingRequest;
import com.nexachat.core.network.dto.WallpaperRequest;
import com.nexachat.core.network.dto.WallpaperResponse;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Optional;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import retrofit2.Call;
/** Writes server-confirmed AI, wallpaper and disappearing-message settings through to Room. */
public final class ConversationSettings {
    private final ConversationSettingsApi settingsApi;
    private final ConversationDao conversationDao;
    private final SessionOperationTracker operationTracker;
    private final Context context;
    @Nullable private final ImageCompressor imageCompressor;
    private final int maxAvatarBytes;

    public ConversationSettings(ConversationSettingsApi settingsApi, ConversationDao conversationDao,
            SessionOperationTracker operationTracker, Context context,
            @Nullable ImageCompressor imageCompressor, int maxAvatarBytes) {
        this.settingsApi = settingsApi;
        this.conversationDao = conversationDao;
        this.operationTracker = operationTracker;
        this.context = context;
        this.imageCompressor = imageCompressor;
        this.maxAvatarBytes = maxAvatarBytes;
    }

    public Single<Result<Boolean>> getAiOptOut(@NonNull String conversationId) {
        return operationTracker.track(call(settingsApi.getAiOptOut(conversationId))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Boolean>>just(Result.cast(result));
                    }
                    Boolean optOut = successValue(result).getAiOptOut();
                    boolean value = Boolean.TRUE.equals(optOut);
                    return conversationDao.updateAiOptOut(conversationId, value)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(value)));
                })
                .subscribeOn(Schedulers.io()));
    }

    public Single<Result<Boolean>> setAiOptOut(
            @NonNull String conversationId, boolean optOut) {
        Call<ConversationAiOptOutDto> call = optOut
                ? settingsApi.optOutOfAi(conversationId)
                : settingsApi.clearAiOptOut(conversationId);
        return operationTracker.track(call(call)
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Boolean>>just(Result.cast(result));
                    }
                    Boolean resolved = successValue(result).getAiOptOut();
                    boolean value = resolved == null ? optOut : resolved;
                    return conversationDao.updateAiOptOut(conversationId, value)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(value)));
                })
                .subscribeOn(Schedulers.io()));
    }

    public Single<Result<Unit>> setWallpaper(
            @NonNull String conversationId,
            @Nullable String wallpaperKey,
            int wallpaperDim) {
        String normalizedKey = wallpaperKey == null || wallpaperKey.isBlank()
                ? null
                : wallpaperKey.trim();
        if (normalizedKey == null) {
            return clearWallpaper(conversationId);
        }
        int clampedDim = Math.max(0, Math.min(100, wallpaperDim));
        return operationTracker.track(callVoid(settingsApi.setWallpaper(
                        conversationId, new WallpaperRequest(normalizedKey, clampedDim)))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Unit>>just(Result.cast(result));
                    }
                    return conversationDao.updateWallpaper(conversationId, normalizedKey, clampedDim)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(Unit.INSTANCE)));
                })
                .subscribeOn(Schedulers.io()));
    }

    public Single<Result<WallpaperResponse>> uploadWallpaperPhoto(
            @NonNull String conversationId,
            @NonNull Uri uri,
            @Nullable Integer dim) {
        return operationTracker.track(Maybe.fromCallable(() ->
                        AvatarUploadSanitizer.prepare(
                                context, imageCompressor, uri, "wallpaper", maxAvatarBytes))
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .subscribeOn(Schedulers.io())
                .flatMap(payloadOpt -> {
                    if (payloadOpt.isEmpty()) {
                        return Single.just(Result.failure(
                                new ApiError.Network("wallpaper read failed")));
                    }
                    AvatarUploadSanitizer.Payload payload = payloadOpt.get();
                    MultipartBody.Part part = MultipartBody.Part.createFormData(
                            "file", payload.fileName,
                            RequestBody.create(MediaType.parse(payload.mimeType), payload.bytes));
                    Integer clampedDim = dim == null ? null : Math.max(0, Math.min(100, dim));
                    return call(settingsApi.uploadWallpaperPhoto(conversationId, part, clampedDim))
                            .flatMap(result -> {
                                if (result instanceof Result.Failure<?>) {
                                    return Single.<Result<WallpaperResponse>>just(
                                            Result.cast(result));
                                }
                                WallpaperResponse response = successValue(result);
                                return conversationDao.updateWallpaper(
                                                conversationId,
                                                response.getWallpaperKey(),
                                                response.getWallpaperDim())
                                        .andThen(Single.fromCallable(
                                                () -> new Result.Success<>(response)));
                            });
                }));
    }

    public Single<Result<Unit>> clearWallpaper(@NonNull String conversationId) {
        return operationTracker.track(callVoid(settingsApi.clearWallpaper(conversationId))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Unit>>just(Result.cast(result));
                    }
                    return conversationDao.updateWallpaper(conversationId, null, 0)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(Unit.INSTANCE)));
                })
                .subscribeOn(Schedulers.io()));
    }

    public Single<Result<Integer>> setDisappearing(
            @NonNull String conversationId, int seconds) {
        return operationTracker.track(call(settingsApi.setDisappearing(
                        conversationId, new DisappearingRequest(seconds)))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?>) {
                        return Single.<Result<Integer>>just(Result.cast(result));
                    }
                    ConversationUpdateDto updated = successValue(result);
                    Integer resolved = updated == null ? null : updated.getDisappearingSeconds();
                    int value = resolved == null ? Math.max(0, seconds) : Math.max(0, resolved);
                    return conversationDao.updateDisappearingSeconds(conversationId, value)
                            .andThen(Single.fromCallable(() -> new Result.Success<>(value)));
                })
                .subscribeOn(Schedulers.io()));
    }
}
