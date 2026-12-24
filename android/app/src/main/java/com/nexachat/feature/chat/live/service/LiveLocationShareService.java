package com.nexachat.feature.chat.live.service;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import java.util.List;
import javax.inject.Inject;
import com.nexachat.feature.chat.live.model.LiveLocationRules;
import com.nexachat.feature.chat.live.model.LiveLocationSender;
/**
 * Keeps publishing the sharer's position for as long as one live-location
 * session is open, including with the app in the background, and tears itself
 * down the moment {@link LiveLocationSender} reports the session is over. The
 * session state lives in the sender, so a process restart never resurrects
 * sharing and the notification countdown cannot outlive the server deadline.
 */
@AndroidEntryPoint
public class LiveLocationShareService extends Service {

    public static final String ACTION_STOP = "com.nexachat.location.live.STOP";
    /** Countdown refresh; the sender owns the real expiry check. */
    private static final long TICK_MS = 1000L;
    /** A stationary sharer should not burn radio on identical fixes. */
    private static final float MIN_DISTANCE_METERS = 1.0f;

    @Inject public LiveLocationSender sender;

    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!hasLocationPermission()) {
                sender.stopSharing();
                return;
            }
            sender.expireIfDue();
            LiveLocationSender.Share share = sender.current();
            if (share.isSharing()) {
                LiveLocationNotifications.showOngoing(LiveLocationShareService.this, share);
                handler.postDelayed(this, TICK_MS);
            }
        }
    };

    @Nullable private LocationManager locationManager;
    @Nullable private LocationListener listener;
    private boolean foregroundStarted;
    private boolean observing;

    /**
     * Called by the UI once the sender reports an open session. On Android 8+
     * a foreground service must call {@code startForeground} within a few
     * seconds, but starting one without the location runtime permission is a
     * fatal background-start crash, so the start is skipped entirely and the
     * sender simply runs (and expires) in-process.
     */
    public static void start(@NonNull Context context) {
        if (!hasLocationPermission(context)) {
            return;
        }
        ContextCompat.startForegroundService(context,
                new Intent(context, LiveLocationShareService.class));
    }

    /**
     * Ends sharing from anywhere, including the notification action. A plain
     * {@code stopService} never starts the service from the background, which
     * is what used to throw on Android 8+ when the process was not foreground.
     */
    public static void stop(@NonNull Context context) {
        context.stopService(new Intent(context, LiveLocationShareService.class)
                .setAction(ACTION_STOP));
    }

    @Override
    public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            sender.stopSharing();
            // Started via startForegroundService: the foreground promise must be
            // kept even on the way out, otherwise the process dies with
            // ForegroundServiceDidNotStartInTimeException.
            enterForegroundIfNeeded();
            teardown();
            return START_NOT_STICKY;
        }
        LiveLocationSender.Share share = sender.current();
        if (!hasLocationPermission() || (!share.isSharing() && !share.isInFlight())) {
            enterForegroundIfNeeded();
            teardown();
            return START_NOT_STICKY;
        }
        if (!enterForeground(share)) {
            teardown();
            return START_NOT_STICKY;
        }
        observeSender();
        beginFixes();
        handler.removeCallbacks(tick);
        handler.post(tick);
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(@Nullable Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        subscriptions.clear();
        handler.removeCallbacks(tick);
        removeFixes();
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foregroundStarted = false;
        }
        LiveLocationNotifications.clear(this);
        super.onDestroy();
    }

    private void observeSender() {
        if (observing) {
            return;
        }
        observing = true;
        subscriptions.add(sender.shares()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onShareChanged, ignored -> teardown()));
    }

    private void onShareChanged(LiveLocationSender.Share share) {
        if (share.isSharing() || share.isInFlight()) {
            if (foregroundStarted) {
                LiveLocationNotifications.showOngoing(this, share);
            }
            return;
        }
        teardown();
    }

    private boolean enterForeground(LiveLocationSender.Share share) {
        if (foregroundStarted) {
            LiveLocationNotifications.showOngoing(this, share);
            return true;
        }
        Notification notification = LiveLocationNotifications.buildOngoing(this, share);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(LiveLocationNotifications.NOTIFICATION_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else {
                startForeground(LiveLocationNotifications.NOTIFICATION_ID, notification);
            }
            foregroundStarted = true;
            return true;
        } catch (RuntimeException rejected) {
            // API 34+ refuses a location foreground service without the runtime
            // permission or when the app is not allowed one; stay out of the
            // foreground and let the sender's session expire on its own.
            return false;
        }
    }

    /**
     * Keeps the {@code startForegroundService} promise when the command that
     * started the service cannot proceed (no permission, no session, or an
     * explicit stop): a minimal stopping notification is posted first so the
     * service is never torn down while still owed a foreground call.
     */
    private void enterForegroundIfNeeded() {
        if (foregroundStarted) {
            return;
        }
        enterForeground(LiveLocationSender.Share.idle());
    }

    @SuppressLint("MissingPermission")
    private void beginFixes() {
        if (listener != null) {
            return;
        }
        LocationManager manager = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        String provider = manager == null ? null : enabledProvider(manager);
        if (manager == null || provider == null) {
            return;
        }
        LocationListener fixes = location -> {
            if (location != null) {
                sender.onFix(location.getLatitude(), location.getLongitude());
            }
        };
        try {
            manager.requestLocationUpdates(provider, LiveLocationRules.UPDATE_CADENCE_MILLIS,
                    MIN_DISTANCE_METERS, fixes, Looper.getMainLooper());
        } catch (RuntimeException ignored) {
            return;
        }
        locationManager = manager;
        listener = fixes;
    }

    private void removeFixes() {
        LocationManager manager = locationManager;
        LocationListener fixes = listener;
        listener = null;
        locationManager = null;
        if (manager != null && fixes != null) {
            try {
                manager.removeUpdates(fixes);
            } catch (RuntimeException ignored) {
                // Provider gone; nothing left to unregister.
            }
        }
    }

    private void teardown() {
        handler.removeCallbacks(tick);
        removeFixes();
        if (foregroundStarted) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foregroundStarted = false;
        }
        LiveLocationNotifications.clear(this);
        stopSelf();
    }

    private boolean hasLocationPermission() {
        return hasLocationPermission(this);
    }

    private static boolean hasLocationPermission(@NonNull Context context) {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** GPS outdoors, network indoors, otherwise whatever the device offers. */
    @Nullable
    private static String enabledProvider(@NonNull LocationManager manager) {
        try {
            if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                return LocationManager.GPS_PROVIDER;
            }
            if (manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                return LocationManager.NETWORK_PROVIDER;
            }
            List<String> providers = manager.getProviders(true);
            return providers == null || providers.isEmpty() ? null : providers.get(0);
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
