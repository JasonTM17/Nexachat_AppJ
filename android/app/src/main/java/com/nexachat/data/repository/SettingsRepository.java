package com.nexachat.data.repository;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.bumptech.glide.Glide;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.media.AndroidImageBackend;
import com.nexachat.core.media.BlurHashCache;
import com.nexachat.core.media.VideoThumbnailLoader;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.api.UserApi;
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
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Function;
import javax.inject.Inject;
import javax.inject.Singleton;
import retrofit2.Call;
import com.nexachat.data.model.ChatColor;
import com.nexachat.data.model.ThemeMode;
import com.nexachat.data.support.SessionOperationTracker;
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
    // New white baseline. Leave the old preference intact for older app versions.
    private static final String KEY_THEME = "theme_mode_v2";
    private static final String KEY_APP_COLOR = "app_color";
    private static final String KEY_CHAT_COLOR = "chat_color";
    private static final String KEY_AMOLED_BLACK = "amoled_black";
    private static final String KEY_NOTIFICATION_PROMPT_AT = "notification_permission_prompted_at";
    private static final String KEY_FULLSCREEN_PROMPT_AT = "full_screen_intent_prompted_at";
    private static final String KEY_LOCAL_WALLPAPER_DIM_PREFIX = "wallpaper_photo_dim_";
    private static final String LOCAL_WALLPAPER_DIR = "chat_wallpapers";
    private static final int LOCAL_WALLPAPER_MAX_EDGE = 1600;
    private static final int LOCAL_WALLPAPER_JPEG_QUALITY = 86;
    /**
     * Cooldown before the inbox re-prompts a user who denied
     * {@code POST_NOTIFICATIONS}: long enough to respect a denial, short enough
     * that a user who missed the dialog sees it again within days.
     */
    private static final long NOTIFICATION_PROMPT_COOLDOWN_MS = 3L * 24L * 60L * 60L * 1000L;
    /** Cooldown before asking again for Android 14+ full-screen call notification access. */
    private static final long FULLSCREEN_PROMPT_COOLDOWN_MS = 7L * 24L * 60L * 60L * 1000L;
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
    private final BehaviorProcessor<ChatColor> mutableAppColor;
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
    private final BehaviorProcessor<Boolean> mutableSocialNotifications =
            BehaviorProcessor.createDefault(Boolean.FALSE);
    private final Flowable<Boolean> socialNotifications =
            mutableSocialNotifications.hide().distinctUntilChanged();
    private final BehaviorProcessor<Boolean> mutableEmailNotifications =
            BehaviorProcessor.createDefault(Boolean.FALSE);
    private final Flowable<Boolean> emailNotifications =
            mutableEmailNotifications.hide().distinctUntilChanged();
    private final BehaviorProcessor<Boolean> mutableQuietHoursEnabled =
            BehaviorProcessor.createDefault(Boolean.FALSE);
    private final Flowable<Boolean> quietHoursEnabled =
            mutableQuietHoursEnabled.hide().distinctUntilChanged();
    private final BehaviorProcessor<Integer> mutableQuietHoursStartMinute =
            BehaviorProcessor.createDefault(1380);
    private final Flowable<Integer> quietHoursStartMinute =
            mutableQuietHoursStartMinute.hide().distinctUntilChanged();
    private final BehaviorProcessor<Integer> mutableQuietHoursEndMinute =
            BehaviorProcessor.createDefault(420);
    private final Flowable<Integer> quietHoursEndMinute =
            mutableQuietHoursEndMinute.hide().distinctUntilChanged();
    private final BehaviorProcessor<String> mutablePushMutedUntil =
            BehaviorProcessor.createDefault("");
    private final Flowable<String> pushMutedUntil =
            mutablePushMutedUntil.hide().distinctUntilChanged();
    private final BehaviorProcessor<String> mutableTranslateTargetLang =
            BehaviorProcessor.create();
    private final Flowable<String> translateTargetLang =
            mutableTranslateTargetLang.hide().distinctUntilChanged();
    private final BehaviorProcessor<Long> mutableLocalWallpaperRevision =
            BehaviorProcessor.createDefault(0L);
    private final Flowable<Long> localWallpaperRevision =
            mutableLocalWallpaperRevision.hide().distinctUntilChanged();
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
        this.mutableAppColor = BehaviorProcessor.createDefault(
                ChatColor.fromName(prefs.getString(KEY_APP_COLOR, null)));
        this.mutableChatColor = BehaviorProcessor.createDefault(
                ChatColor.fromName(prefs.getString(KEY_CHAT_COLOR, currentAppColor().name())));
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
                clearAllLocalWallpapers();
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
        return value == null ? ThemeMode.DEFAULT : value;
    }

    @NonNull
    public ChatColor currentAppColor() {
        ChatColor value = mutableAppColor.getValue();
        return value == null ? ChatColor.DEFAULT : value;
    }

    public Flowable<ChatColor> getAppColor() {
        return mutableAppColor.hide().distinctUntilChanged();
    }

    public void setAppColor(@NonNull ChatColor color) {
        prefs.edit().putString(KEY_APP_COLOR, color.name()).apply();
        if (prefs.getString(KEY_CHAT_COLOR, null) == null) mutableChatColor.onNext(color);
        mutableAppColor.onNext(color);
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

    /**
     * Whether the inbox may offer the Android 14+ full-screen call notification
     * special access after the user granted notification permission. The cooldown
     * also survives logout and account switches.
     */
    public boolean shouldPromptFullScreenIntent() {
        return prefs.getLong(KEY_FULLSCREEN_PROMPT_AT, 0L) + FULLSCREEN_PROMPT_COOLDOWN_MS
                <= System.currentTimeMillis();
    }

    /** Device-local custom chat wallpaper file plus its 0..100 contrast dim. */
    public record LocalConversationWallpaper(@NonNull File file, int dim) { }

    /** Emits a monotonic revision whenever a device-local custom chat wallpaper changes. */
    @NonNull
    public Flowable<Long> getLocalWallpaperRevision() {
        return localWallpaperRevision;
    }

    /** Returns the copied device-local wallpaper photo for a conversation, or null when unset. */
    @Nullable
    public LocalConversationWallpaper getLocalConversationWallpaper(@NonNull String conversationId) {
        if (conversationId.isBlank()) {
            return null;
        }
        File file = localWallpaperFile(conversationId);
        if (!file.isFile() || file.length() == 0L) {
            return null;
        }
        int dim = Math.max(0, Math.min(100,
                prefs.getInt(KEY_LOCAL_WALLPAPER_DIM_PREFIX + safeWallpaperKey(conversationId), 20)));
        return new LocalConversationWallpaper(file, dim);
    }

    /** Downsamples and stores a picked gallery photo locally for one conversation. */
    @NonNull
    public Single<Result<Unit>> saveLocalConversationWallpaper(
            @NonNull String conversationId, @NonNull Uri sourceUri, int dim) {
        return Single.fromCallable(() -> {
            File target = localWallpaperFile(conversationId);
            File parent = target.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                return Result.<Unit>failure(new ApiError.Unknown("STORAGE_ERROR"));
            }
            Bitmap decoded = decodeScaledBitmap(sourceUri);
            if (decoded == null) {
                return Result.<Unit>failure(new ApiError.Unknown("IMAGE_DECODE_FAILED"));
            }
            File temp = new File(parent, target.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(temp)) {
                if (!decoded.compress(Bitmap.CompressFormat.JPEG, LOCAL_WALLPAPER_JPEG_QUALITY, out)) {
                    temp.delete();
                    return Result.<Unit>failure(new ApiError.Unknown("IMAGE_ENCODE_FAILED"));
                }
            } finally {
                decoded.recycle();
            }
            if (!temp.renameTo(target)) {
                temp.delete();
                return Result.<Unit>failure(new ApiError.Unknown("STORAGE_ERROR"));
            }
            int clamped = Math.max(0, Math.min(100, dim));
            prefs.edit().putInt(
                    KEY_LOCAL_WALLPAPER_DIM_PREFIX + safeWallpaperKey(conversationId), clamped).apply();
            bumpLocalWallpaperRevision();
            return new Result.Success<>(Unit.INSTANCE);
        }).onErrorReturn(error -> Result.failure(new ApiError.Unknown("STORAGE_ERROR")))
                .subscribeOn(Schedulers.io());
    }

    /** Updates the dim overlay on an active device-local photo wallpaper. */
    public void setLocalConversationWallpaperDim(@NonNull String conversationId, int dim) {
        if (conversationId.isBlank()) {
            return;
        }
        int clamped = Math.max(0, Math.min(100, dim));
        prefs.edit().putInt(
                KEY_LOCAL_WALLPAPER_DIM_PREFIX + safeWallpaperKey(conversationId), clamped).apply();
        bumpLocalWallpaperRevision();
    }

    /** Deletes any device-local custom wallpaper photo for a conversation. */
    public void clearLocalConversationWallpaper(@NonNull String conversationId) {
        if (conversationId.isBlank()) {
            return;
        }
        File target = localWallpaperFile(conversationId);
        boolean removed = target.isFile() && target.delete();
        String prefKey = KEY_LOCAL_WALLPAPER_DIM_PREFIX + safeWallpaperKey(conversationId);
        boolean hadPref = prefs.contains(prefKey);
        if (hadPref) {
            prefs.edit().remove(prefKey).apply();
        }
        if (removed || hadPref) {
            bumpLocalWallpaperRevision();
        }
    }

    private void clearAllLocalWallpapers() {
        File dir = new File(appContext.getFilesDir(), LOCAL_WALLPAPER_DIR);
        if (dir.isDirectory()) {
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    f.delete();
                }
            }
        }
        SharedPreferences.Editor editor = prefs.edit();
        for (String key : prefs.getAll().keySet()) {
            if (key.startsWith(KEY_LOCAL_WALLPAPER_DIM_PREFIX)) {
                editor.remove(key);
            }
        }
        editor.apply();
        bumpLocalWallpaperRevision();
    }

    private void bumpLocalWallpaperRevision() {
        Long prev = mutableLocalWallpaperRevision.getValue();
        mutableLocalWallpaperRevision.onNext((prev == null ? 0L : prev) + 1L);
    }

    private File localWallpaperFile(@NonNull String conversationId) {
        File dir = new File(appContext.getFilesDir(), LOCAL_WALLPAPER_DIR);
        return new File(dir, safeWallpaperKey(conversationId) + ".jpg");
    }

    private static String safeWallpaperKey(@NonNull String conversationId) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(conversationId.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Exception ignored) {
            return Integer.toHexString(conversationId.hashCode());
        }
    }

    @Nullable
    private Bitmap decodeScaledBitmap(@NonNull Uri uri) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream probe = appContext.getContentResolver().openInputStream(uri)) {
            if (probe == null) {
                return null;
            }
            BitmapFactory.decodeStream(probe, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        int sample = 1;
        int maxEdge = Math.max(bounds.outWidth, bounds.outHeight);
        while ((maxEdge / sample) > LOCAL_WALLPAPER_MAX_EDGE * 2) {
            sample *= 2;
        }
        BitmapFactory.Options decode = new BitmapFactory.Options();
        decode.inSampleSize = sample;
        int orientation = AndroidImageBackend.readOrientation(appContext, uri);
        Bitmap raw;
        try (InputStream stream = appContext.getContentResolver().openInputStream(uri)) {
            if (stream == null) {
                return null;
            }
            raw = BitmapFactory.decodeStream(stream, null, decode);
        }
        if (raw == null) {
            return null;
        }
        Bitmap oriented = AndroidImageBackend.applyOrientation(raw, orientation);
        if (oriented != raw) {
            raw.recycle();
        }
        try {
            int width = oriented.getWidth();
            int height = oriented.getHeight();
            int longest = Math.max(width, height);
            if (longest <= LOCAL_WALLPAPER_MAX_EDGE) {
                return oriented;
            }
            float ratio = (float) LOCAL_WALLPAPER_MAX_EDGE / (float) longest;
            int targetW = Math.max(1, Math.round(width * ratio));
            int targetH = Math.max(1, Math.round(height * ratio));
            Bitmap scaled = Bitmap.createScaledBitmap(oriented, targetW, targetH, true);
            if (scaled != oriented) {
                oriented.recycle();
            }
            return scaled;
        } catch (RuntimeException | OutOfMemoryError failure) {
            if (!oriented.isRecycled()) {
                oriented.recycle();
            }
            throw failure;
        }
    }

    /** Records a prompt so the cooldown clock starts even when the user denies. */
    public void recordNotificationPermissionPrompt() {
        prefs.edit()
                .putLong(KEY_NOTIFICATION_PROMPT_AT, System.currentTimeMillis())
                .apply();
    }

    /** Records the Android 14+ full-screen call access offer so it is not shown on every resume. */
    public void recordFullScreenIntentPrompt() {
        prefs.edit()
                .putLong(KEY_FULLSCREEN_PROMPT_AT, System.currentTimeMillis())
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

    @NonNull
    public Flowable<Boolean> getSocialNotifications() {
        return socialNotifications;
    }

    @NonNull
    public Flowable<Boolean> getEmailNotifications() {
        return emailNotifications;
    }

    @NonNull
    public Flowable<Boolean> getQuietHoursEnabled() {
        return quietHoursEnabled;
    }

    @NonNull
    public Flowable<Integer> getQuietHoursStartMinute() {
        return quietHoursStartMinute;
    }

    @NonNull
    public Flowable<Integer> getQuietHoursEndMinute() {
        return quietHoursEndMinute;
    }

    /** ISO-8601 UTC expiry of an active quick push mute, or empty string when not muted. */
    @NonNull
    public Flowable<String> getPushMutedUntil() {
        return pushMutedUntil;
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

    /** Account and chat identify the preference. Length-prefixing prevents delimiter collisions. */
    private static String chatKey(String key, String accountId, String conversationId) {
        return key + ":" + accountId.length() + ":" + accountId + ":" + conversationId;
    }

    @Nullable
    public ChatColor conversationColor(@NonNull String accountId, @NonNull String conversationId) {
        String stored = prefs.getString(chatKey("bubble", accountId, conversationId), null);
        return stored == null ? null : ChatColor.fromName(stored);
    }

    public void setConversationColor(@NonNull String accountId, @NonNull String conversationId,
            @Nullable ChatColor color) {
        if (accountId.isBlank() || conversationId.isBlank()) return;
        prefs.edit().putString(chatKey("bubble", accountId, conversationId),
                color == null ? null : color.name()).apply();
    }

    /** Hide only the observed inbox history. Neither Room nor remote content is deleted. */
    public void removeFromLocalInbox(@NonNull String accountId, @NonNull String conversationId,
            long lastMessageSeq) {
        if (accountId.isBlank() || conversationId.isBlank()) return;
        prefs.edit().putLong(chatKey("hiddenThrough", accountId, conversationId),
                Math.max(0L, lastMessageSeq)).apply();
    }

    public void restoreToLocalInbox(@NonNull String accountId, @NonNull String conversationId) {
        prefs.edit().remove(chatKey("hiddenThrough", accountId, conversationId)).apply();
    }

    public boolean hiddenFromLocalInbox(@Nullable String accountId, @NonNull String conversationId,
            long lastMessageSeq) {
        if (accountId == null || accountId.isBlank()) return false;
        long cutoff = prefs.getLong(chatKey("hiddenThrough", accountId, conversationId), -1L);
        if (cutoff < 0L) return false;
        if (lastMessageSeq <= cutoff) return true;
        // Once restored by new activity, expiration of that message must not re-hide the chat.
        restoreToLocalInbox(accountId, conversationId);
        return false;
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
        if (settings.getSocialNotifications() != null) {
            mutableSocialNotifications.onNext(settings.getSocialNotifications());
        }
        if (settings.getEmailNotifications() != null) {
            mutableEmailNotifications.onNext(settings.getEmailNotifications());
        }
        if (settings.getQuietHoursEnabled() != null) {
            mutableQuietHoursEnabled.onNext(settings.getQuietHoursEnabled());
        }
        if (settings.getQuietHoursStartMinute() != null) {
            mutableQuietHoursStartMinute.onNext(settings.getQuietHoursStartMinute());
        }
        if (settings.getQuietHoursEndMinute() != null) {
            mutableQuietHoursEndMinute.onNext(settings.getQuietHoursEndMinute());
        }
        mutablePushMutedUntil.onNext(langOrEmpty(settings.getPushMutedUntil()));
        mutableTranslateTargetLang.onNext(langOrEmpty(settings.getTranslateTargetLang()));
    }

    private synchronized void resetAccountSettings() {
        sessionGeneration++;
        automaticRefreshBoundary = -1;
        presence.reset();
        seen.reset();
        mutableStreakReminders.onNext(Boolean.FALSE);
        mutableSocialNotifications.onNext(Boolean.FALSE);
        mutableEmailNotifications.onNext(Boolean.FALSE);
        mutableQuietHoursEnabled.onNext(Boolean.FALSE);
        mutableQuietHoursStartMinute.onNext(1380);
        mutableQuietHoursEndMinute.onNext(420);
        mutablePushMutedUntil.onNext("");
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

    /** Optimistic toggle for opt-in Social Activity push notifications. */
    @NonNull
    public Single<Result<Unit>> setSocialNotifications(boolean value) {
        long boundary = sessionOperations.currentGeneration();
        return Single.defer(() -> {
            if (boundary != sessionOperations.currentGeneration()) {
                return Single.just(Result.failure(ApiError.SessionExpired.INSTANCE));
            }
            boolean previous = Boolean.TRUE.equals(mutableSocialNotifications.getValue());
            if (previous == value) {
                return Single.<Result<Unit>>just(new Result.Success<>(Unit.INSTANCE));
            }
            mutableSocialNotifications.onNext(value);
            return settingsCall(boundary, session ->
                            userApi.updateSettings(UpdateUserSettingsRequest.socialNotifications(value), session))
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            UserSettingsDto settings = (UserSettingsDto) success.getBody();
                            if (settings != null && settings.getSocialNotifications() != null) {
                                mutableSocialNotifications.onNext(settings.getSocialNotifications());
                            }
                            return new Result.Success<Unit>(Unit.INSTANCE);
                        }
                        mutableSocialNotifications.onNext(previous);
                        return Result.<Unit>cast(settingsFailure(result));
                    });
        });
    }

    /** Optimistic: flips email notification opt-in and rolls back on failure. */
    @NonNull
    public Single<Result<Unit>> setEmailNotifications(boolean value) {
        long boundary = sessionOperations.currentGeneration();
        return Single.defer(() -> {
            if (boundary != sessionOperations.currentGeneration()) {
                return Single.just(Result.failure(ApiError.SessionExpired.INSTANCE));
            }
            boolean previous = Boolean.TRUE.equals(mutableEmailNotifications.getValue());
            if (previous == value) {
                return Single.<Result<Unit>>just(new Result.Success<>(Unit.INSTANCE));
            }
            mutableEmailNotifications.onNext(value);
            return settingsCall(boundary, session ->
                            userApi.updateSettings(UpdateUserSettingsRequest.emailNotifications(value), session))
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            UserSettingsDto settings = (UserSettingsDto) success.getBody();
                            if (settings != null && settings.getEmailNotifications() != null) {
                                mutableEmailNotifications.onNext(settings.getEmailNotifications());
                            }
                            return new Result.Success<Unit>(Unit.INSTANCE);
                        }
                        mutableEmailNotifications.onNext(previous);
                        return Result.<Unit>cast(settingsFailure(result));
                    });
        });
    }

    /** Updates scheduled quiet hours with rollback on error. */
    @NonNull
    public Single<Result<Unit>> setQuietHours(
            boolean enabled, int startMinute, int endMinute, @Nullable String timezone) {
        long boundary = sessionOperations.currentGeneration();
        return Single.defer(() -> {
            if (boundary != sessionOperations.currentGeneration()) {
                return Single.just(Result.failure(ApiError.SessionExpired.INSTANCE));
            }
            boolean prevEnabled = Boolean.TRUE.equals(mutableQuietHoursEnabled.getValue());
            int prevStart = mutableQuietHoursStartMinute.getValue() == null ? 1380 : mutableQuietHoursStartMinute.getValue();
            int prevEnd = mutableQuietHoursEndMinute.getValue() == null ? 420 : mutableQuietHoursEndMinute.getValue();
            mutableQuietHoursEnabled.onNext(enabled);
            mutableQuietHoursStartMinute.onNext(startMinute);
            mutableQuietHoursEndMinute.onNext(endMinute);
            return settingsCall(boundary, session -> userApi.updateSettings(
                            UpdateUserSettingsRequest.quietHours(enabled, startMinute, endMinute, timezone), session))
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            UserSettingsDto settings = (UserSettingsDto) success.getBody();
                            if (settings != null) {
                                if (settings.getQuietHoursEnabled() != null) {
                                    mutableQuietHoursEnabled.onNext(settings.getQuietHoursEnabled());
                                }
                                if (settings.getQuietHoursStartMinute() != null) {
                                    mutableQuietHoursStartMinute.onNext(settings.getQuietHoursStartMinute());
                                }
                                if (settings.getQuietHoursEndMinute() != null) {
                                    mutableQuietHoursEndMinute.onNext(settings.getQuietHoursEndMinute());
                                }
                            }
                            return new Result.Success<Unit>(Unit.INSTANCE);
                        }
                        mutableQuietHoursEnabled.onNext(prevEnabled);
                        mutableQuietHoursStartMinute.onNext(prevStart);
                        mutableQuietHoursEndMinute.onNext(prevEnd);
                        return Result.<Unit>cast(settingsFailure(result));
                    });
        });
    }

    /** Sets or clears a quick mute expiry (ISO-8601 UTC instant; null/blank clears). */
    @NonNull
    public Single<Result<Unit>> setPushMutedUntil(@Nullable String isoInstant) {
        long boundary = sessionOperations.currentGeneration();
        return Single.defer(() -> {
            if (boundary != sessionOperations.currentGeneration()) {
                return Single.just(Result.failure(ApiError.SessionExpired.INSTANCE));
            }
            String prev = langOrEmpty(mutablePushMutedUntil.getValue());
            UpdateUserSettingsRequest req = (isoInstant == null || isoInstant.isBlank())
                    ? UpdateUserSettingsRequest.clearPushMute()
                    : UpdateUserSettingsRequest.mutePushUntil(isoInstant.trim());
            mutablePushMutedUntil.onNext(isoInstant == null ? "" : isoInstant.trim());
            return settingsCall(boundary, session -> userApi.updateSettings(req, session))
                    .map(result -> {
                        if (result instanceof ApiResult.Success<?> success) {
                            UserSettingsDto settings = (UserSettingsDto) success.getBody();
                            mutablePushMutedUntil.onNext(
                                    settings == null ? "" : langOrEmpty(settings.getPushMutedUntil()));
                            return new Result.Success<Unit>(Unit.INSTANCE);
                        }
                        mutablePushMutedUntil.onNext(prev);
                        return Result.<Unit>cast(settingsFailure(result));
                    });
        });
    }

    /** Best-effort sync of the selected UI language so emails match the user's locale. */
    @NonNull
    public Single<Result<Unit>> setPreferredLanguage(@Nullable String lang) {
        long boundary = sessionOperations.currentGeneration();
        String value = lang == null ? "" : lang.trim();
        return settingsCall(boundary, session ->
                        userApi.updateSettings(UpdateUserSettingsRequest.preferredLanguage(value), session))
                .map(result -> result instanceof ApiResult.Success<?>
                        ? new Result.Success<Unit>(Unit.INSTANCE)
                        : Result.<Unit>cast(settingsFailure(result)));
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
