package com.nexachat.feature.groupcall;

import android.Manifest;
import android.app.Notification;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

/**
 * Keeps an active group-call room alive while the user backgrounds the app,
 * switches apps, or locks the screen. It is started only after the room opened
 * with microphone permission and is stopped whenever the room is disposed.
 */
public class GroupCallForegroundService extends Service {
    public static final String ACTION_START = "com.nexachat.groupcall.action.START";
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
    static int foregroundType(int sdkInt, boolean video, boolean cameraGranted) {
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
