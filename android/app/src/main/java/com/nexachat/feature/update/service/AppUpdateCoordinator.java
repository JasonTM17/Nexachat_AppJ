package com.nexachat.feature.update.service;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.BuildConfig;
import com.nexachat.core.network.client.UploadOkHttpClient;
import com.nexachat.feature.feed.api.FeedApi;
import com.nexachat.feature.feed.dto.FeedSocialConfigDto;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Observable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.PublishSubject;
import io.reactivex.rxjava3.subjects.Subject;
import java.io.File;
import java.io.IOException;
import java.time.Instant;
import javax.inject.Inject;
import javax.inject.Singleton;
import okhttp3.OkHttpClient;
import retrofit2.Call;
import retrofit2.Response;
/**
 * Coordinates periodic remote version checks against {@code GET /api/social/v1/config},
 * deriving reference time from HTTP {@code Date} headers and managing verified APK downloads.
 */
@Singleton
public final class AppUpdateCoordinator {

    private static final String PREFS_NAME = "nexachat_app_update";

    private final Context appContext;
    private final FeedApi feedApi;
    private final AppUpdateManager manager;
    private final ApkDownloader downloader;
    private final Subject<AppUpdateManager.Decision> liveDecisions =
            PublishSubject.<AppUpdateManager.Decision>create().toSerialized();

    @Inject
    public AppUpdateCoordinator(
            @NonNull @ApplicationContext Context context,
            @NonNull FeedApi feedApi,
            @UploadOkHttpClient @NonNull OkHttpClient okHttpClient) {
        this.appContext = context.getApplicationContext();
        this.feedApi = feedApi;
        this.manager = new AppUpdateManager(
                this.appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE));
        this.downloader = new ApkDownloader(okHttpClient);
    }

    public @Nullable AppUpdateManager.Decision cachedDecision() {
        return manager.evaluateCached(BuildConfig.VERSION_CODE, System.currentTimeMillis());
    }

    public boolean shouldPollRemote() {
        return manager.shouldPollRemote(System.currentTimeMillis(), BuildConfig.VERSION_CODE);
    }

    public boolean shouldShowGraceBanner(@NonNull AppUpdateManager.Decision decision) {
        return manager.shouldShowGraceBanner(decision, System.currentTimeMillis());
    }

    public void snoozeGraceBanner(@NonNull AppUpdateManager.Metadata metadata) {
        manager.snoozeGraceBanner(metadata.latestVersionCode(), System.currentTimeMillis());
    }

    public @NonNull Observable<AppUpdateManager.Decision> liveDecisions() {
        return liveDecisions.hide();
    }

    public boolean shouldNotifyPush(int latestVersionCode) {
        return manager.shouldNotifyPush(latestVersionCode, BuildConfig.VERSION_CODE);
    }

    public void markPushNotified(int latestVersionCode) {
        manager.markPushNotified(latestVersionCode);
    }

    public @NonNull Single<AppUpdateManager.Decision> forceCheckForUpdate() {
        manager.invalidateCheckCooldown();
        return checkForUpdate().doOnSuccess(liveDecisions::onNext);
    }

    public @NonNull Completable onRemoteUpdateAvailable() {
        return forceCheckForUpdate()
                .ignoreElement()
                .onErrorComplete();
    }

    public @NonNull Single<AppUpdateManager.Decision> checkForUpdate() {
        return fetchConfig(feedApi).map(response -> {
            long localNow = System.currentTimeMillis();
            if (!response.isSuccessful() || response.body() == null) {
                AppUpdateManager.Decision cached = manager.evaluateCached(
                        BuildConfig.VERSION_CODE, localNow);
                if (cached != null) {
                    return cached;
                }
                return new AppUpdateManager.Decision(
                        AppUpdateManager.Status.UP_TO_DATE,
                        BuildConfig.VERSION_CODE,
                        null,
                        0,
                        localNow,
                        AppUpdateManager.BlockReason.NONE);
            }
            Instant headerDate = response.headers().getInstant("Date");
            long serverNow = headerDate != null ? headerDate.toEpochMilli() : localNow;
            AppUpdateManager.Metadata metadata = toMetadata(response.body().getAppUpdate());
            manager.saveRemoteResult(metadata, serverNow, localNow);
            return AppUpdateManager.evaluate(BuildConfig.VERSION_CODE, metadata, serverNow);
        }).subscribeOn(Schedulers.io());
    }

    public static Single<Response<FeedSocialConfigDto>> fetchConfig(FeedApi api) {
        return Single.create(emitter -> {
            Call<FeedSocialConfigDto> call = api.getSocialConfig();
            emitter.setCancellable(call::cancel);
            if (emitter.isDisposed()) return;
            try {
                emitter.onSuccess(call.execute());
            } catch (IOException failure) {
                // The activity may already have disposed this check while the socket was blocked.
                emitter.tryOnError(failure);
            }
        });
    }

    public @NonNull Single<File> downloadVerifiedApk(
            @NonNull AppUpdateManager.Metadata metadata,
            @Nullable ApkDownloader.ProgressCallback progressCallback) {
        return Single.fromCallable(() -> {
            File updatesDir = new File(appContext.getFilesDir(), "updates");
            return downloader.downloadAndVerify(
                    updatesDir,
                    metadata.apkUrl(),
                    metadata.latestVersionCode(),
                    metadata.sha256(),
                    progressCallback);
        }).subscribeOn(Schedulers.io());
    }

    private static @Nullable AppUpdateManager.Metadata toMetadata(
            @Nullable FeedSocialConfigDto.AppUpdateDto dto) {
        if (dto == null || dto.getLatestVersionCode() == null || dto.getLatestVersionCode() <= 0) {
            return null;
        }
        return new AppUpdateManager.Metadata(
                dto.getLatestVersionCode(),
                nonNull(dto.getLatestVersionName()),
                dto.getMinSupportedVersionCode() == null ? 0 : dto.getMinSupportedVersionCode(),
                dto.getReleasedAt(),
                dto.getGracePeriodDays() == null
                        ? AppUpdateManager.DEFAULT_GRACE_PERIOD_DAYS
                        : dto.getGracePeriodDays(),
                nonNull(dto.getApkUrl()),
                nonNull(dto.getSha256()),
                nonNull(dto.getReleaseNotes()));
    }

    private static String nonNull(@Nullable String value) {
        return value == null ? "" : value;
    }
}
