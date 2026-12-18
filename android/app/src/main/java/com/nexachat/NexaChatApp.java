package com.nexachat;

import android.app.Application;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ProcessLifecycleOwner;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.service.CallNotificationObserver;
import com.nexachat.core.media.MediaCacheCleaner;
import com.nexachat.core.network.TokenRefresher;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.realtime.ephemeral.EphemeralStateRouter;
import com.nexachat.core.telemetry.CrashReporter;
import com.nexachat.core.ui.ThemeMapper;
import com.nexachat.data.SettingsRepository;
import com.nexachat.feature.streak.StreakCheckInCoordinator;
import com.nexachat.notification.NotificationAppVisibility;
import com.nexachat.notification.NotificationChannelLabels;
import dagger.hilt.android.HiltAndroidApp;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.inject.Inject;
import org.osmdroid.config.Configuration;

/**
 * Application entry point; Hilt-generated component attaches here; modules under {@code core/} and {@code data/} supply bindings.
 */
@HiltAndroidApp
public final class NexaChatApp extends Application {

    private static final Logger LOGGER = Logger.getLogger("NexaChatApp");
    private final CompositeDisposable startupTasks = new CompositeDisposable();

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

    @Inject
    StreakCheckInCoordinator streakCheckIn;

    @Inject
    MediaCacheCleaner mediaCacheCleaner;

    @Inject
    NotificationAppVisibility notificationVisibility;

    @Override
    public void onCreate() {
        super.onCreate();
        // Resolve before the first activity attaches, including notification and bubble launches.
        AppCompatDelegate.setDefaultNightMode(ThemeMapper.nightMode(settings.currentThemeMode()));
        registerActivityLifecycleCallbacks(notificationVisibility);
        NotificationChannelLabels.refreshAll(this);
        CrashReporter.install(this);
        configureMapTiles();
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
        new CallNotificationObserver(this, callManager).start();
        ExecutorService lifecycleExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "nexachat-lifecycle");
            t.setDaemon(true);
            return t;
        });
        ProcessLifecycleOwner.get().getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override
            public void onStart(@NonNull LifecycleOwner owner) {
                lifecycleExecutor.execute(() -> {
                    realtimeSession.onAppForeground();
                    ephemeralStateRouter.onAppForeground();
                    streakCheckIn.onAppForeground();
                });
            }

            @Override
            public void onStop(@NonNull LifecycleOwner owner) {
                lifecycleExecutor.execute(() -> ephemeralStateRouter.onAppBackground());
            }
        });
    }

    @Override
    public void onConfigurationChanged(@NonNull android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // API 33+ applies the app language through the platform; refresh the
        // names/descriptions of channels that were created in an older locale.
        NotificationChannelLabels.refreshAll(this);
    }

    /**
     * osmdroid reads this before any {@code MapView} is inflated. Android draws
     * tiles straight from OpenStreetMap instead of through the web proxy, so the
     * identifying user-agent is the abuse signal OSM's usage policy asks for, and
     * the tile cache stays bounded inside the app's own cache directory.
     */
    private void configureMapTiles() {
        var config = Configuration.getInstance();
        config.load(getApplicationContext(), getSharedPreferences("osmdroid", MODE_PRIVATE));
        config.setOsmdroidBasePath(getCacheDir());
        config.setOsmdroidTileCache(new File(getCacheDir(),
                com.nexachat.core.media.MediaCacheConfig.OSM_TILE_DIRECTORY_NAME));
        config.setTileFileSystemCacheMaxBytes(48L * 1024 * 1024);
        config.setTileFileSystemCacheTrimBytes(40L * 1024 * 1024);
        config.setUserAgentValue(BuildConfig.APPLICATION_ID + "/" + BuildConfig.VERSION_NAME
                + " (https://nexachat.io.vn)");
    }
}
