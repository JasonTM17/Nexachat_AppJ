package com.nexachat.feature.groupcall.service;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import com.nexachat.feature.groupcall.model.GroupCallLog;
/**
 * Keeps an active group-call room alive while the user backgrounds the app,
 * switches apps, or locks the screen. It is started only after the room opened
 * with microphone permission and is stopped whenever the room is disposed.
 */
public class GroupCallForegroundService extends Service {
    public static final String ACTION_START = "com.nexachat.groupcall.action.START";
    public static final String ACTION_UPDATE = "com.nexachat.groupcall.action.UPDATE";
    public static final String ACTION_LEAVE = "com.nexachat.groupcall.action.LEAVE";
    public static final String ACTION_LEAVE_REQUEST = "com.nexachat.groupcall.action.LEAVE_REQUEST";
    public static final String EXTRA_CONVERSATION_ID = "com.nexachat.groupcall.extra.CONVERSATION_ID";
    public static final String EXTRA_VIDEO = "com.nexachat.groupcall.extra.VIDEO";

    private boolean foregroundStarted;
    @Nullable private String conversationId;
    private boolean video;

    /** Starts the microphone (and camera for video) foreground service for an opened room. */
    public static void start(Context context, @Nullable String conversationId, boolean video) {
        if (context == null || conversationId == null || conversationId.isBlank()) return;
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        Context app = application(context);
        Intent intent = new Intent(app, GroupCallForegroundService.class)
                .setAction(ACTION_START)
                .putExtra(EXTRA_CONVERSATION_ID, conversationId)
                .putExtra(EXTRA_VIDEO, video);
        try {
            ContextCompat.startForegroundService(app, intent);
        } catch (RuntimeException failure) {
            GroupCallLog.w("foreground service start rejected");
        }
    }

    /**
     * Rebuilds the ongoing notification for the running room when the effective
     * media flag changes (for example a camera fallback to voice). Safe no-op
     * when the service is not running in the foreground: it never starts a new
     * foreground service and never changes the notification id.
     */
    public static void update(Context context, @Nullable String conversationId, boolean video) {
        if (context == null || conversationId == null || conversationId.isBlank()) return;
        Context app = application(context);
        Intent intent = new Intent(app, GroupCallForegroundService.class)
                .setAction(ACTION_UPDATE)
                .putExtra(EXTRA_CONVERSATION_ID, conversationId)
                .putExtra(EXTRA_VIDEO, video);
        try {
            app.startService(intent);
        } catch (RuntimeException failure) {
            GroupCallLog.w("foreground service update rejected");
        }
    }

    /** Stops the service and removes its ongoing notification. */
    public static void stop(Context context) {
        if (context == null) return;
        Context app = application(context);
        try {
            app.stopService(new Intent(app, GroupCallForegroundService.class));
        } catch (RuntimeException ignored) {
            // Service may already be gone.
        }
        GroupCallNotifications.clear(app);
    }

    private static Context application(Context context) {
        Context app = context.getApplicationContext();
        return app == null ? context : app;
    }

    /** Foreground-service type bit mask for the given platform level and grants. */
    @SuppressLint("InlinedApi")
    public static int foregroundType(int sdkInt, boolean video, boolean cameraGranted) {
        if (sdkInt < Build.VERSION_CODES.R) {
            return 0;
        }
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        if (video && cameraGranted) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
        return type;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_LEAVE.equals(action)) {
            String requested = intent.getStringExtra(EXTRA_CONVERSATION_ID);
            String current = conversationId;
            if (current == null || requested == null || requested.equals(current)) {
                GroupCallLog.d("leave action");
                if (current != null) {
                    Intent broadcast = new Intent(ACTION_LEAVE_REQUEST)
                            .setPackage(getPackageName())
                            .putExtra(EXTRA_CONVERSATION_ID, current);
                    try {
                        sendBroadcast(broadcast);
                    } catch (RuntimeException ignored) {
                        // Receiver unavailable; the service still tears itself down.
                    }
                }
                stopForegroundCompat();
                GroupCallNotifications.clear(this);
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        if (ACTION_UPDATE.equals(action)) {
            String requested = intent.getStringExtra(EXTRA_CONVERSATION_ID);
            String current = conversationId;
            if (!foregroundStarted || current == null) {
                // An update intent without a running foreground room must never
                // post a standalone ongoing notification.
                stopSelf(startId);
                return START_NOT_STICKY;
            }
            if (requested == null || !requested.equals(current)) {
                // Stale update for another room: leave the running call untouched.
                return START_NOT_STICKY;
            }
            video = intent.getBooleanExtra(EXTRA_VIDEO, false);
            repostOngoingNotification();
            return START_NOT_STICKY;
        }
        if (!ACTION_START.equals(action)) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        String requested = intent.getStringExtra(EXTRA_CONVERSATION_ID);
        if (requested == null || requested.isBlank()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        conversationId = requested;
        video = intent.getBooleanExtra(EXTRA_VIDEO, false);
        if (!foregroundStarted) startForegroundSafely();
        if (!foregroundStarted) stopSelf(startId);
        return START_NOT_STICKY;
    }

    private void startForegroundSafely() {
        String id = conversationId;
        if (id == null || id.isBlank()) return;
        boolean hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        if (!hasMic) {
            // Satisfy startForegroundService()'s timing contract, then leave immediately.
            try {
                Notification notification = GroupCallNotifications.buildOngoing(this, id, video);
                startForeground(GroupCallNotifications.NOTIFICATION_ID, notification);
                stopForegroundCompat();
            } catch (RuntimeException ignored) {
            }
            stopSelf();
            return;
        }
        boolean cameraGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED;
        Notification notification;
        try {
            notification = GroupCallNotifications.buildOngoing(this, id, video);
        } catch (RuntimeException failure) {
            GroupCallLog.w("notification build failed");
            stopSelf();
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                startForeground(GroupCallNotifications.NOTIFICATION_ID, notification,
                        foregroundType(Build.VERSION.SDK_INT, video, cameraGranted));
            } else {
                startForeground(GroupCallNotifications.NOTIFICATION_ID, notification);
            }
            foregroundStarted = true;
        } catch (RuntimeException failure) {
            GroupCallLog.w("foreground start failed");
            // Android 14+ can reject the camera type; fall back to microphone-only.
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    startForeground(GroupCallNotifications.NOTIFICATION_ID, notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
                } else {
                    startForeground(GroupCallNotifications.NOTIFICATION_ID, notification);
                }
                foregroundStarted = true;
            } catch (RuntimeException ignored) {
                foregroundStarted = false;
                stopSelf();
            }
        }
    }

    private void repostOngoingNotification() {
        String id = conversationId;
        if (!foregroundStarted || id == null || id.isBlank()) return;
        if (!GroupCallNotifications.canPost(this)) return;
        try {
            Notification notification = GroupCallNotifications.buildOngoing(this, id, video);
            // Same id as startForeground(): replaces the existing foreground
            // notification in place without another startForeground() call.
            NotificationManagerCompat.from(this)
                    .notify(GroupCallNotifications.NOTIFICATION_ID, notification);
        } catch (SecurityException ignored) {
            // POST_NOTIFICATIONS revoked between check and post; keep the call alive.
        } catch (RuntimeException failure) {
            GroupCallLog.w("notification update failed");
        }
    }

    private void stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE);
        foregroundStarted = false;
    }

    @Override
    public void onDestroy() {
        if (foregroundStarted) stopForegroundCompat();
        GroupCallNotifications.clear(this);
        super.onDestroy();
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
