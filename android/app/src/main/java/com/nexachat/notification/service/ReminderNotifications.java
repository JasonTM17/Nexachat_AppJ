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
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import com.nexachat.R;
import dagger.hilt.android.qualifiers.ApplicationContext;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.notification.policy.NotificationChannelLabels;
import com.nexachat.notification.policy.NotificationWorkRequest;
import com.nexachat.notification.ui.NotificationOpenActivity;
/** Posts a generic alert for one account-bound reminder occurrence. */
@Singleton
public final class ReminderNotifications {
    private static final String CHANNEL_ID = "reminders";
    private final Context context;

    @Inject
    public ReminderNotifications(@ApplicationContext @NonNull Context context) {
        this.context = context.getApplicationContext();
    }

    public boolean isEnabled() {
        Context localized = localized();
        ensureChannel(localized);
        if (!NotificationManagerCompat.from(localized).areNotificationsEnabled()) return false;
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(localized, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager manager = localized.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager == null ? null : manager.getNotificationChannel(CHANNEL_ID);
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    public boolean show(@NonNull NotificationWorkRequest request) {
        if (!isEnabled()) return false;
        Context localized = localized();
        int notificationId = notificationIdFor(request);
        Intent intent = new Intent(localized, NotificationOpenActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        request.putInIntent(intent);
        PendingIntent contentIntent = PendingIntent.getActivity(localized, notificationId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(localized, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_hourglass_top)
                .setContentTitle(localized.getString(R.string.reminder_notification_title))
                .setContentText(localized.getString(R.string.reminder_notification_generic))
                .setCategory(NotificationCompat.CATEGORY_EVENT)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(contentIntent);
        try {
            NotificationManagerCompat.from(localized).notify(notificationId, builder.build());
            return true;
        } catch (SecurityException permissionRevoked) {
            return false;
        }
    }

    /** Stable per-reminder tag so a later occurrence replaces its previous alert. */
    static int notificationIdFor(@NonNull NotificationWorkRequest request) {
        return MessageNotifications.stableId("reminder:" + request.getReminderId());
    }

    public void dismissForSessionEnd() {
        MessageNotifications.dismissChannel(context, CHANNEL_ID);
    }

    private void ensureChannel(@NonNull Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.reminder_notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription(context.getString(R.string.reminder_notification_channel_description));
        manager.createNotificationChannel(channel);
    }

    @NonNull
    private Context localized() {
        return NotificationChannelLabels.localizedContext(context);
    }
}
