package com.nexachat.data;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.ApiResult;
import com.nexachat.core.network.SessionEvents;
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
import java.util.Objects;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.core.common.Unit;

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

    private final UserApi userApi;
    private final SharedPreferences prefs;
    private final BehaviorProcessor<ThemeMode> mutableThemeMode;
    private final Flowable<ThemeMode> themeMode;
    private final BehaviorProcessor<ChatColor> mutableChatColor;
    private final Flowable<ChatColor> chatColor;
    private final BehaviorProcessor<Boolean> mutableAmoledBlack;
    private final Flowable<Boolean> amoledBlack;
    private final BehaviorProcessor<Boolean> mutableShowPresence =
            BehaviorProcessor.createDefault(Boolean.TRUE);
    private final Flowable<Boolean> showPresence = mutableShowPresence.hide().distinctUntilChanged();
    private final BehaviorProcessor<Boolean> mutableShowSeen =
            BehaviorProcessor.createDefault(Boolean.TRUE);
    private final Flowable<Boolean> showSeen = mutableShowSeen.hide().distinctUntilChanged();
    private final BehaviorProcessor<Boolean> mutableStreakReminders =
            BehaviorProcessor.createDefault(Boolean.FALSE);
    private final Flowable<Boolean> streakReminders =
            mutableStreakReminders.hide().distinctUntilChanged();
    private final BehaviorProcessor<String> mutableTranslateTargetLang =
            BehaviorProcessor.create();
    private final Flowable<String> translateTargetLang =
            mutableTranslateTargetLang.hide().distinctUntilChanged();
    private final CompositeDisposable subscriptions = new CompositeDisposable();

    @Inject
    public SettingsRepository(
            @ApplicationContext @NonNull Context context,
            @NonNull UserApi userApi,
            @NonNull TokenStore tokenStore,
            @NonNull SessionEvents sessionEvents) {
        this.userApi = Objects.requireNonNull(userApi, "userApi");
        this.prefs = Objects.requireNonNull(context, "context")
                .getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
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
                                subscriptions.add(refreshSettings().subscribe(
                                        ignored -> { },
                                        ignored -> { }));
                            } else {
                                mutableShowPresence.onNext(Boolean.TRUE);
                                mutableShowSeen.onNext(Boolean.TRUE);
                                mutableStreakReminders.onNext(Boolean.FALSE);
                                mutableTranslateTargetLang.onNext("");
                            }
                        },
                        ignored -> { });
        subscriptions.add(sessionState);
        subscriptions.add(sessionEvents.getEvents().subscribe(
                event -> {
                    if (event instanceof SessionEvents.Event.LoggedOut) {
                        mutableShowPresence.onNext(Boolean.TRUE);
                        mutableShowSeen.onNext(Boolean.TRUE);
                        mutableStreakReminders.onNext(Boolean.FALSE);
                        mutableTranslateTargetLang.onNext("");
                    }
                },
                ignored -> { }));
    }

    @NonNull
    public Flowable<ThemeMode> getThemeMode() {
        return themeMode;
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

    @NonNull
    public Flowable<Boolean> getShowPresence() {
        return showPresence;
    }

    @NonNull
    public Flowable<Boolean> getShowSeen() {
        return showSeen;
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
        return Single.defer(() -> ApiResult.safeApiCall(
                        userApi.updateSettings(new UpdateUserSettingsRequest(
                                null, null, value == null ? "" : value)))
                .map(result -> {
                    if (result instanceof ApiResult.Success<?> success) {
                        UserSettingsDto settings = (UserSettingsDto) success.getBody();
                        mutableTranslateTargetLang.onNext(
                                langOrEmpty(settings.getTranslateTargetLang()));
                        return new Result.Success<Unit>(Unit.INSTANCE);
                    }
                    return Result.<Unit>cast(settingsFailure(result));
                }));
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
        return Single.defer(() -> ApiResult.safeApiCall(userApi.getSettings())
                .map(result -> {
                    if (result instanceof ApiResult.Success<?> success) {
                        UserSettingsDto settings = (UserSettingsDto) success.getBody();
                        if (settings.getShowPresence() != null) {
                            mutableShowPresence.onNext(settings.getShowPresence());
                        }
                        if (settings.getShowSeen() != null) {
                            mutableShowSeen.onNext(settings.getShowSeen());
                        }
                        if (settings.getStreakReminders() != null) {
                            mutableStreakReminders.onNext(settings.getStreakReminders());
                        }
                        mutableTranslateTargetLang.onNext(
                                langOrEmpty(settings.getTranslateTargetLang()));
                        return new Result.Success<Unit>(Unit.INSTANCE);
                    }
                    return Result.<Unit>cast(settingsFailure(result));
                }));
    }

    @NonNull
    public Single<Result<Unit>> setShowPresence(boolean value) {
        return Single.defer(() -> {
            boolean previous = mutableShowPresence.getValue();
            if (previous == value) {
                return Single.<Result<Unit>>just(new Result.Success<>(Unit.INSTANCE));
            }

            mutableShowPresence.onNext(value);
            return ApiResult.safeApiCall(
                            userApi.updateSettings(new UpdateUserSettingsRequest(value)))
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            UserSettingsDto settings = (UserSettingsDto) success.getBody();
                            if (settings.getShowPresence() != null) {
                                mutableShowPresence.onNext(settings.getShowPresence());
                            }
                            return new Result.Success<Unit>(Unit.INSTANCE);
                        }
                        mutableShowPresence.onNext(previous);
                        return Result.<Unit>cast(settingsFailure(result));
                    });
        });
    }

    @NonNull
    public Single<Result<Unit>> setShowSeen(boolean value) {
        return Single.defer(() -> {
            boolean previous = mutableShowSeen.getValue();
            if (previous == value) {
                return Single.<Result<Unit>>just(new Result.Success<>(Unit.INSTANCE));
            }

            mutableShowSeen.onNext(value);
            return ApiResult.safeApiCall(
                            userApi.updateSettings(new UpdateUserSettingsRequest(null, value)))
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            UserSettingsDto settings = (UserSettingsDto) success.getBody();
                            if (settings.getShowSeen() != null) {
                                mutableShowSeen.onNext(settings.getShowSeen());
                            }
                            return new Result.Success<Unit>(Unit.INSTANCE);
                        }
                        mutableShowSeen.onNext(previous);
                        return Result.<Unit>cast(settingsFailure(result));
                    });
        });
    }

    /** Optimistic: the stream flips at once and rolls back when the server rejects the change. */
    @NonNull
    public Single<Result<Unit>> setStreakReminders(boolean value) {
        return Single.defer(() -> {
            boolean previous = Boolean.TRUE.equals(mutableStreakReminders.getValue());
            if (previous == value) {
                return Single.<Result<Unit>>just(new Result.Success<>(Unit.INSTANCE));
            }

            mutableStreakReminders.onNext(value);
            return ApiResult.safeApiCall(
                            userApi.updateSettings(UpdateUserSettingsRequest.streakReminders(value)))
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

    private static Result.Failure<Unit> settingsFailure(@NonNull ApiResult<?> result) {
        if (result instanceof ApiResult.HttpError<?> httpError) {
            return new Result.Failure<>(ApiError.from(
                    httpError.getStatus(), httpError.getErrorCode()));
        }
        ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
        return new Result.Failure<>(new ApiError.Network(networkError.getCause().getMessage()));
    }

    /** Releases the app-lifetime state subscriptions; primarily useful to scoped tests. */
    @Override
    public void close() {
        subscriptions.clear();
    }
}
