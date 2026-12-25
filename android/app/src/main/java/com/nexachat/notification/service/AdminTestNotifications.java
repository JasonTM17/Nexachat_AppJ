package com.nexachat.notification.service;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import com.nexachat.MainActivity;
import com.nexachat.R;
import com.nexachat.notification.policy.NotificationChannelLabels;
import java.util.Map;

/** Posts an administrator-requested test push on the active signed-in device. */
public final class AdminTestNotifications {
    public static final String CHANNEL_ID = "admin_alerts";
    private static final int MAX_TITLE = 80;
    private static final int MAX_BODY = 200;

    private AdminTestNotifications() { }

    /** Handles the validated FCM data payload. Fails closed on malformed fields. */
    public static boolean show(@NonNull Context context, @Nullable Map<String, String> data) {
        if (data == null) return false;
        String title = data.get("title");
        String body = data.get("body");
        String historyId = data.get("historyId");
        if (title == null || title.isBlank() || body == null || body.isBlank()
                || historyId == null || historyId.isBlank()) {
            return false;
        }
        return show(context, title, body, historyId);
    }

    /**
     * Posts the notification with an explicit context (called by the FCM
     * processor once recipient/session admission succeeds).
     */
    public static boolean show(
            @NonNull Context context,
            @NonNull String title,
            @NonNull String body,
            @NonNull String historyId) {
        if (title.isBlank() || body.isBlank() || historyId.isBlank()) return false;
        Context localized = NotificationChannelLabels.localizedContext(context);
        NotificationManager manager = localized.getSystemService(NotificationManager.class);
        if (manager == null) return false;
        ensureChannel(localized, manager);
        if (!NotificationManagerCompat.from(localized).areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(localized,
                        Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL_ID);
        if (channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            return false;
        }
        String safeTitle = truncate(title.trim(), MAX_TITLE);
        String safeBody = truncate(body.trim(), MAX_BODY);
        String idKey = historyId.trim();
        int notificationId = MessageNotifications.stableId("admin_test:" + idKey);
        Intent intent = new Intent(localized, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                localized, notificationId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder builder =
                new NotificationCompat.Builder(localized, CHANNEL_ID)
                        .setSmallIcon(R.drawable.ic_notifications)
                        .setContentTitle(safeTitle)
                        .setContentText(safeBody)
                        .setStyle(new NotificationCompat.BigTextStyle().bigText(safeBody))
                        .setCategory(NotificationCompat.CATEGORY_STATUS)
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                        .setAutoCancel(true)
                        .setContentIntent(contentIntent);
        try {
            NotificationManagerCompat.from(localized).notify(notificationId, builder.build());
            return true;
        } catch (SecurityException | IllegalArgumentException rejected) {
            return false;
        }
    }

    private static String truncate(String value, int maxChars) {
        return value.length() <= maxChars ? value : value.substring(0, maxChars);
    }

    private static void ensureChannel(
            @NonNull Context context, @NonNull NotificationManager manager) {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.admin_test_notification_channel),
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(context.getString(
                R.string.admin_test_notification_channel_description));
        manager.createNotificationChannel(channel);
    }
}
