package com.nexachat.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.Glide;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.media.BlurHashCache;
import com.nexachat.core.media.VideoThumbnailLoader;
import com.nexachat.core.network.ApiResult;
import com.nexachat.core.network.SessionBoundRequest;
import com.nexachat.core.network.SessionEvents;
import com.nexachat.core.network.TokenRefresher;
import com.nexachat.core.network.UserApi;
import com.nexachat.core.network.dto.UpdateUserSettingsRequest;
import com.nexachat.core.network.dto.UserSettingsDto;
import com.nexachat.core.storage.TokenStore;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Function;
import javax.inject.Inject;
import javax.inject.Singleton;
import retrofit2.Call;

/**
 * Local preferences (theme, chat colour) plus the server-backed privacy flag.
 *
 * <p>Theme and chat colour are device-level and never cleared on logout.
 * Presence visibility is account-level and resets to the permissive default
 * when the session ends.
 * Public state is exposed as read-only RxJava streams; API work uses the network
 * wrapper's IO scheduler.
 */
@Singleton
public final class SettingsRepository implements AutoCloseable {

    private static final String PREFS = "nexachat_settings";
    private static final String KEY_THEME = "theme_mode";
    private static final String KEY_CHAT_COLOR = "chat_color";
    private static final String KEY_AMOLED_BLACK = "amoled_black";
    private static final String KEY_NOTIFICATION_PROMPT_AT = "notification_permission_prompted_at";
    /**
     * Cooldown before the inbox re-prompts a user who denied
     * {@code POST_NOTIFICATIONS}: long enough to respect a denial, short enough
     * that a user who missed the dialog sees it again within days.
     */
    private static final long NOTIFICATION_PROMPT_COOLDOWN_MS = 3L * 24L * 60L * 60L * 1000L;
    /** Single daemon thread for the disk half of the logout image-cache wipe. */
    private static final Executor IMAGE_CACHE_EXECUTOR = Executors.newSingleThreadExecutor(
            runnable -> {
                Thread thread = new Thread(runnable, "image-cache-clear");
                thread.setDaemon(true);
                return thread;
            });

    private final UserApi userApi;
    private final SessionOperationTracker sessionOperations;
    private final TokenRefresher tokenRefresher;
    private final Context appContext;
    private final SharedPreferences prefs;
    private final BehaviorProcessor<ThemeMode> mutableThemeMode;
    private final Flowable<ThemeMode> themeMode;
    private final BehaviorProcessor<ChatColor> mutableChatColor;
    private final Flowable<ChatColor> chatColor;
    private final BehaviorProcessor<Boolean> mutableAmoledBlack;
    private final Flowable<Boolean> amoledBlack;
    private final PrivacyFlag presence = new PrivacyFlag();
    private final PrivacyFlag seen = new PrivacyFlag();
    private final BehaviorProcessor<Boolean> mutableStreakReminders =
            BehaviorProcessor.createDefault(Boolean.FALSE);
    private final Flowable<Boolean> streakReminders =
            mutableStreakReminders.hide().distinctUntilChanged();
    private final BehaviorProcessor<String> mutableTranslateTargetLang =
            BehaviorProcessor.create();
    private final Flowable<String> translateTargetLang =
            mutableTranslateTargetLang.hide().distinctUntilChanged();
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private long sessionGeneration;
    private long nextRefresh;
    private long appliedRefresh;
    private long automaticRefreshBoundary = -1;

    @Inject
    public SettingsRepository(
            @ApplicationContext @NonNull Context context,
            @NonNull UserApi userApi,
            @NonNull TokenStore tokenStore,
            @NonNull SessionEvents sessionEvents,
            @NonNull SessionOperationTracker sessionOperations,
            @NonNull TokenRefresher tokenRefresher) {
        this.userApi = Objects.requireNonNull(userApi, "userApi");
        this.sessionOperations = Objects.requireNonNull(sessionOperations, "sessionOperations");
        this.tokenRefresher = Objects.requireNonNull(tokenRefresher, "tokenRefresher");
        this.appContext = Objects.requireNonNull(context, "context").getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        this.mutableThemeMode = BehaviorProcessor.createDefault(
                ThemeMode.fromName(prefs.getString(KEY_THEME, null)));
        this.themeMode = mutableThemeMode.hide().distinctUntilChanged();
        this.mutableChatColor = BehaviorProcessor.createDefault(
                ChatColor.fromName(prefs.getString(KEY_CHAT_COLOR, null)));
        this.chatColor = mutableChatColor.hide().distinctUntilChanged();
        this.mutableAmoledBlack = BehaviorProcessor.createDefault(
                prefs.getBoolean(KEY_AMOLED_BLACK, false));
        this.amoledBlack = mutableAmoledBlack.hide().distinctUntilChanged();

        Disposable sessionState = tokenStore.getHasValidRefresh()
                .distinctUntilChanged()
                .subscribe(
                        hasSession -> {
                            if (hasSession) {
                                refreshForActiveSession();
                            } else {
                                resetAccountSettings();
                            }
                        },
                        ignored -> { });
        subscriptions.add(sessionState);
        subscriptions.add(sessionEvents.getEvents().subscribe(
                event -> {
                    if (event instanceof SessionEvents.Event.LoggedOut) {
                        resetAccountSettings();
                        // Explicit logout only: an account switch on a shared device must
                        // leave no cached private image behind for the next sign-in.
                        clearImageCaches();
                    } else if (event instanceof SessionEvents.Event.ReauthenticationRequired) {
                        resetAccountSettings();
                    } else if (event instanceof SessionEvents.Event.SessionAvailable) {
                        refreshForActiveSession();
                    }
                },
                ignored -> { }));
    }

    /**
     * Drops every cached image on logout: Glide's memory cache (main thread only),
     * Glide's disk cache and the extracted video frames (both off the main thread),
     * plus the decoded BlurHash placeholders.
     *
     * <p>Glide requires {@code clearMemory()} on the main thread and
     * {@code clearDiskCache()} off it, so neither half blocks the logout call. A
     * failure — Glide uninitialized in tests, an unwritable cache directory — is
     * ignored: the media cache cleaner still sweeps the directory at the next
     * session boundary.
     */
    private void clearImageCaches() {
        try {
            new Handler(Looper.getMainLooper()).post(() -> {
                try {
                    Glide.get(appContext).clearMemory();
                } catch (RuntimeException ignored) {
                    // Glide may be uninitialized in tests.
                }
            });
        } catch (RuntimeException ignored) {
            // Looper unavailable in pure JVM tests.
        }
        BlurHashCache.clear();
        try {
            IMAGE_CACHE_EXECUTOR.execute(() -> {
                VideoThumbnailLoader.clearCachedFrames(appContext);
                try {
                    Glide.get(appContext).clearDiskCache();
                } catch (RuntimeException ignored) {
                    // Glide may be uninitialized in tests.
                }
            });
        } catch (RuntimeException ignored) {
            // Executor rejected (shutdown): the startup sweep still runs.
        }
    }

    private void refreshForActiveSession() {
        if (!sessionOperations.isActive()) {
            return;
        }
        long boundary = sessionOperations.currentGeneration();
        synchronized (this) {
            if (automaticRefreshBoundary == boundary) {
                return;
            }
            automaticRefreshBoundary = boundary;
        }
        subscriptions.add(refreshSettings(boundary).subscribe(ignored -> { }, ignored -> { }));
    }

    @NonNull
    public Flowable<ThemeMode> getThemeMode() {
        return themeMode;
    }

    /** Current cached value for pre-inflation decisions without blocking the UI thread. */
    @NonNull
    public ThemeMode currentThemeMode() {
        ThemeMode value = mutableThemeMode.getValue();
        return value == null ? ThemeMode.SYSTEM : value;
    }

    @NonNull
    public Flowable<ChatColor> getChatColor() {
        return chatColor;
    }

    /** Pure-black dark theme; device-level like the theme mode. */
    @NonNull
    public Flowable<Boolean> getAmoledBlack() {
        return amoledBlack;
    }

    /** Current value for synchronous reads before the first frame is inflated. */
    public boolean isAmoledBlack() {
        Boolean value = mutableAmoledBlack.getValue();
        return value != null && value;
    }

    /**
     * Whether the inbox entry may politely prompt for {@code POST_NOTIFICATIONS}
     * on Android 13+. The OS permission is device-level, so the cooldown also
     * survives logout and account switches; a denial silences the prompt for
     * the cooldown window instead of nagging on every resume.
     */
    public boolean shouldPromptNotificationPermission() {
        return prefs.getLong(KEY_NOTIFICATION_PROMPT_AT, 0L) + NOTIFICATION_PROMPT_COOLDOWN_MS
                <= System.currentTimeMillis();
    }

    /** Records a prompt so the cooldown clock starts even when the user denies. */
    public void recordNotificationPermissionPrompt() {
        prefs.edit()
                .putLong(KEY_NOTIFICATION_PROMPT_AT, System.currentTimeMillis())
                .apply();
    }

    @NonNull
    public Flowable<Boolean> getShowPresence() {
        return presence.updates;
    }

    @NonNull
    public Flowable<Boolean> getShowSeen() {
        return seen.updates;
    }

    /** Daily streak reminder push opt-in; off until the server says otherwise. */
    @NonNull
    public Flowable<Boolean> getStreakReminders() {
        return streakReminders;
    }

    /**
     * Account-level translation target. Emits the server value after the
     * first settings refresh; an empty string means "use the app language"
     * (RxJava streams cannot carry null).
     */
    @NonNull
    public Flowable<String> getTranslateTargetLang() {
        return translateTargetLang;
    }

    @NonNull
    public Single<Result<Unit>> setTranslateTargetLang(@androidx.annotation.Nullable String value) {
        long boundary = sessionOperations.currentGeneration();
        UpdateUserSettingsRequest request = new UpdateUserSettingsRequest(null, null, value == null ? "" : value);
        return settingsCall(boundary, session -> userApi.updateSettings(request, session))
                .map(result -> {
                    if (result instanceof ApiResult.Success<?> success
                            && success.getBody() instanceof UserSettingsDto settings) {
                        mutableTranslateTargetLang.onNext(
                                langOrEmpty(settings.getTranslateTargetLang()));
                        return new Result.Success<Unit>(Unit.INSTANCE);
                    }
                    return Result.<Unit>cast(settingsFailure(result));
                });
    }

    @NonNull
    private static String langOrEmpty(@androidx.annotation.Nullable String lang) {
        return lang == null ? "" : lang;
    }

    public void setThemeMode(@NonNull ThemeMode mode) {
        prefs.edit().putString(KEY_THEME, mode.name()).apply();
        mutableThemeMode.onNext(mode);
    }

    public void setChatColor(@NonNull ChatColor color) {
        prefs.edit().putString(KEY_CHAT_COLOR, color.name()).apply();
        mutableChatColor.onNext(color);
    }

    public void setAmoledBlack(boolean enabled) {
        prefs.edit().putBoolean(KEY_AMOLED_BLACK, enabled).apply();
        mutableAmoledBlack.onNext(enabled);
    }

    @NonNull
    public Single<Result<Unit>> refreshSettings() {
        return refreshSettings(sessionOperations.currentGeneration());
    }

    private Single<Result<Unit>> refreshSettings(long boundary) {
        return Single.defer(() -> {
            RefreshSnapshot snapshot;
            synchronized (this) {
                snapshot = new RefreshSnapshot(sessionGeneration, ++nextRefresh,
                        presence.revision, seen.revision);
            }
            return settingsCall(boundary, userApi::getSettings)
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success
                                && success.getBody() instanceof UserSettingsDto settings) {
                            applyRefresh(snapshot, settings);
                            return new Result.Success<Unit>(Unit.INSTANCE);
                        }
                        return Result.<Unit>cast(settingsFailure(result));
                    });
        });
    }

    @NonNull
    public Single<Result<Unit>> setShowPresence(boolean value) {
        return setPrivacyFlag(presence, value, new UpdateUserSettingsRequest(value), UserSettingsDto::getShowPresence);
    }

    @NonNull
    public Single<Result<Unit>> setShowSeen(boolean value) {
        return setPrivacyFlag(seen, value, new UpdateUserSettingsRequest(null, value), UserSettingsDto::getShowSeen);
    }

    private Single<Result<Unit>> setPrivacyFlag(
            PrivacyFlag flag, boolean value, UpdateUserSettingsRequest request,
            Function<UserSettingsDto, Boolean> readSavedValue) {
        long boundary = sessionOperations.currentGeneration();
        return Single.defer(() -> {
            if (boundary != sessionOperations.currentGeneration()) {
                return Single.just(Result.failure(ApiError.SessionExpired.INSTANCE));
            }
            boolean previous;
            long revision;
            synchronized (this) {
                if (flag.saving) {
                    return Single.just(Result.failure(new ApiError.Unknown()));
                }
                previous = Boolean.TRUE.equals(flag.value.getValue());
                if (previous == value) {
                    return Single.just(new Result.Success<>(Unit.INSTANCE));
                }
                revision = ++flag.revision;
                flag.saving = true;
                flag.value.onNext(value);
            }
            return settingsCall(boundary, session -> userApi.updateSettings(request, session))
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            Boolean saved = success.getBody() instanceof UserSettingsDto settings
                                    ? readSavedValue.apply(settings) : null;
                            if (saved != null) {
                                settlePrivacyFlag(flag, revision, saved);
                                return new Result.Success<Unit>(Unit.INSTANCE);
                            }
                        }
                        settlePrivacyFlag(flag, revision, previous);
                        return Result.<Unit>cast(settingsFailure(result));
                    })
                    .onErrorReturn(error -> {
                        settlePrivacyFlag(flag, revision, previous);
                        return Result.failure(new ApiError.Network(error.getMessage()));
                    })
                    .doFinally(() -> settlePrivacyFlag(flag, revision, previous));
        });
    }

    private synchronized void settlePrivacyFlag(PrivacyFlag flag, long revision, boolean value) {
        if (flag.revision == revision) {
            flag.saving = false;
            flag.revision++;
            flag.value.onNext(value);
        }
    }

    private synchronized void applyRefresh(RefreshSnapshot snapshot, UserSettingsDto settings) {
        if (snapshot.session() != sessionGeneration || snapshot.sequence() <= appliedRefresh) {
            return;
        }
        appliedRefresh = snapshot.sequence();
        presence.refresh(snapshot.presence(), settings.getShowPresence());
        seen.refresh(snapshot.seen(), settings.getShowSeen());
        if (settings.getStreakReminders() != null) {
            mutableStreakReminders.onNext(settings.getStreakReminders());
        }
        mutableTranslateTargetLang.onNext(langOrEmpty(settings.getTranslateTargetLang()));
    }

    private synchronized void resetAccountSettings() {
        sessionGeneration++;
        automaticRefreshBoundary = -1;
        presence.reset();
        seen.reset();
        mutableStreakReminders.onNext(Boolean.FALSE);
        mutableTranslateTargetLang.onNext("");
    }

    private record RefreshSnapshot(long session, long sequence, long presence, long seen) { }

    private static final class PrivacyFlag {
        private final BehaviorProcessor<Boolean> value = BehaviorProcessor.createDefault(Boolean.TRUE);
        private final Flowable<Boolean> updates = value.hide().distinctUntilChanged();
        private boolean saving;
        private long revision;

        private void refresh(long revisionAtRequest, @Nullable Boolean savedValue) {
            if (!saving && revision == revisionAtRequest && savedValue != null) {
                value.onNext(savedValue);
            }
        }

        private void reset() {
            saving = false;
            revision++;
            value.onNext(Boolean.TRUE);
        }
    }

    /** Optimistic: the stream flips at once and rolls back when the server rejects the change. */
    @NonNull
    public Single<Result<Unit>> setStreakReminders(boolean value) {
        long boundary = sessionOperations.currentGeneration();
        return Single.defer(() -> {
            if (boundary != sessionOperations.currentGeneration()) {
                return Single.just(Result.failure(ApiError.SessionExpired.INSTANCE));
            }
            boolean previous = Boolean.TRUE.equals(mutableStreakReminders.getValue());
            if (previous == value) {
                return Single.<Result<Unit>>just(new Result.Success<>(Unit.INSTANCE));
            }

            mutableStreakReminders.onNext(value);
            return settingsCall(boundary, session ->
                            userApi.updateSettings(UpdateUserSettingsRequest.streakReminders(value), session))
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            UserSettingsDto settings = (UserSettingsDto) success.getBody();
                            if (settings != null && settings.getStreakReminders() != null) {
                                mutableStreakReminders.onNext(settings.getStreakReminders());
                            }
                            return new Result.Success<Unit>(Unit.INSTANCE);
                        }
                        mutableStreakReminders.onNext(previous);
                        return Result.<Unit>cast(settingsFailure(result));
                    });
        });
    }

    /** Bind credentials to the originating session even if request execution is deferred. */
    private Single<ApiResult<UserSettingsDto>> settingsCall(
            long boundary, Function<SessionBoundRequest, Call<UserSettingsDto>> call) {
        return sessionOperations.track(Single.defer(() -> {
            long epoch = tokenRefresher.sessionEpoch();
            if (boundary != sessionOperations.currentGeneration()) {
                return Single.error(new CancellationException("Settings session changed"));
            }
            return ApiResult.safeApiCall(call.apply(new SessionBoundRequest(epoch)));
        })).subscribeOn(Schedulers.io()).onErrorReturn(error -> new ApiResult.NetworkError<>(
                new java.io.IOException(error.getMessage(), error)));
    }

    private static Result.Failure<Unit> settingsFailure(@NonNull ApiResult<?> result) {
        if (result instanceof ApiResult.HttpError<?> httpError) {
            return new Result.Failure<>(ApiError.from(
                    httpError.getStatus(), httpError.getErrorCode()));
        }
        if (result instanceof ApiResult.NetworkError<?> networkError) {
            return new Result.Failure<>(new ApiError.Network(networkError.getCause().getMessage()));
        }
        return new Result.Failure<>(new ApiError.Unknown());
    }

    /** Releases the app-lifetime state subscriptions; primarily useful to scoped tests. */
    @Override
    public void close() {
        subscriptions.clear();
    }
}
