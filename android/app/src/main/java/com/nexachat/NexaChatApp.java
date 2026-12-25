package com.nexachat;

import android.app.Application;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;
import androidx.work.Configuration;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.service.CallNotificationObserver;
import com.nexachat.core.media.MediaCacheCleaner;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.realtime.ephemeral.EphemeralStateRouter;
import com.nexachat.core.telemetry.CrashReporter;
import com.nexachat.core.ui.support.ThemeMapper;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.feature.groupcall.model.GroupCallWebViewWarmup;
import com.nexachat.feature.streak.service.StreakCheckInCoordinator;
import com.nexachat.notification.service.AppUpdateNotifications;
import com.nexachat.notification.service.DeviceTokenWorkScheduler;
import com.nexachat.notification.service.LocalMessageNotificationBridge;
import com.nexachat.notification.policy.NotificationAppVisibility;
import com.nexachat.notification.policy.NotificationChannelLabels;
import dagger.hilt.android.HiltAndroidApp;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.inject.Inject;
import javax.inject.Provider;
/**
 * Application entry point; Hilt-generated component attaches here; modules under {@code core/} and {@code data/} supply bindings.
 */
@HiltAndroidApp
public final class NexaChatApp extends Application implements Configuration.Provider {

    private static final Logger LOGGER = Logger.getLogger("NexaChatApp");
    private final CompositeDisposable startupTasks = new CompositeDisposable();
    /** Single daemon lane for deferrable startup work such as channel-label binder calls. */
    private final ExecutorService startupExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "nexachat-startup");
        thread.setDaemon(true);
        return thread;
    });

    @Inject
    SettingsRepository settings;

    @Inject
    RealtimeSession realtimeSession;

    @Inject
    TokenRefresher tokenRefresher;

    @Inject
    EphemeralStateRouter ephemeralStateRouter;

    @Inject
    CallManager callManager;

    /** Resolved on the lifecycle/background lanes so InboxFragment/DB chains stay lazy. */
    @Inject
    Provider<StreakCheckInCoordinator> streakCheckIn;

    @Inject
    MediaCacheCleaner mediaCacheCleaner;

    @Inject
    NotificationAppVisibility notificationVisibility;

    @Inject
    DeviceTokenWorkScheduler deviceTokenSyncScheduler;

    @Inject
    Provider<LocalMessageNotificationBridge> localMessageNotificationBridge;

    private CallNotificationObserver notificationObserver;

    @Override
    public void onCreate() {
        super.onCreate();
        // Resolve before the first activity attaches, including notification and bubble launches.
        AppCompatDelegate.setDefaultNightMode(ThemeMapper.nightMode(settings.currentThemeMode()));
        registerActivityLifecycleCallbacks(notificationVisibility);
        // Channel labels inspect PackageManager/NotificationManager binder state; channels
        // themselves are still created lazily before any notification is posted.
        startupExecutor.execute(() -> NotificationChannelLabels.refreshAll(this));
        // Cheap handler swap that must stay early so startup crashes are captured.
        CrashReporter.install(this);
        Schedulers.io().scheduleDirect(() -> {
            try {
                tokenRefresher.warmSessionAdmission();
            } catch (Throwable warmFailure) {
                LOGGER.log(Level.WARNING,
                        "session admission warm-up failed; fenced paths will bootstrap lazily",
                        warmFailure);
            }
        });
        Schedulers.io().scheduleDirect(() -> {
            // Decrypted attachment working copies are transient: wipe whatever
            // a previous process left in cacheDir/attachments-open asynchronously.
            mediaCacheCleaner.clearTransientAttachmentCopies()
                    .subscribe(() -> { }, ignored -> { }, startupTasks);
        });
        Schedulers.io().scheduleDirect(() -> {
            try {
                localMessageNotificationBridge.get().start();
            } catch (RuntimeException unavailable) {
                // Best-effort fallback for no-FCM/no-GMS devices.
            }
        });
        notificationObserver = new CallNotificationObserver(this, callManager).start();
        ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "nexachat-lifecycle");
            t.setDaemon(true);
            return t;
        });
        ProcessLifecycleOwner.get().getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onStart(@NonNull LifecycleOwner owner) {
                if (notificationObserver != null) notificationObserver.onAppForeground();
                callManager.startSignaling();
                lifecycleExecutor.execute(() -> {
                    realtimeSession.onAppForeground();
                    ephemeralStateRouter.onAppForeground();
                    streakCheckIn.get().onAppForeground();
                    AppUpdateNotifications.ensureSubscribedToTopicAsync(NexaChatApp.this);
                    // Re-register the FCM token when possible: a login-time
                    // registration that exhausted its retries must not leave
                    // closed-app pushes silent.
                    deviceTokenSyncScheduler.enqueueSync();
                });
            }

            @Override
            public void onStop(@NonNull LifecycleOwner owner) {
                // The app has no focused window in the background, so paying the
                // one-shot group-call WebView warmup now cannot delay user input.
                GroupCallWebViewWarmup.warmInBackground(NexaChatApp.this);
                lifecycleExecutor.execute(() -> ephemeralStateRouter.onAppBackground());
            }
        });
    }

    @Override
    public void onConfigurationChanged(@NonNull android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // API 33+ applies the app language through the platform; refresh the
        // names/descriptions of channels that were created in an older locale.
        startupExecutor.execute(() -> NotificationChannelLabels.refreshAll(this));
    }

    @NonNull
    @Override
    public Configuration getWorkManagerConfiguration() {
        // WorkManager initializes on first use instead of during process start (manifest
        // strips WorkManagerInitializer); workers resolve Hilt lazily via EntryPoints.
        return new Configuration.Builder().build();
    }
}
