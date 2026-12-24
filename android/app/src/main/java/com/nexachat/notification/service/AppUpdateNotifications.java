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
import com.google.firebase.messaging.FirebaseMessaging;
import com.nexachat.MainActivity;
import com.nexachat.R;
import dagger.hilt.android.qualifiers.ApplicationContext;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.notification.policy.FirebaseConfigDetector;
import com.nexachat.notification.policy.NotificationChannelLabels;
/**
 * Posts system notifications when a new NexaChat release is announced via FCM
 * topic {@value #TOPIC_APP_UPDATES}, and manages idempotent topic subscription.
 */
@Singleton
public final class AppUpdateNotifications {

    public static final String CHANNEL_ID = "app_updates";
    public static final String TOPIC_APP_UPDATES = "app_updates";
    public static final String EXTRA_OPEN_APP_UPDATE = "com.nexachat.extra.OPEN_APP_UPDATE";

    private static final AtomicBoolean TOPIC_SUBSCRIBED = new AtomicBoolean(false);
    private static final AtomicBoolean TOPIC_SUBSCRIBE_IN_FLIGHT = new AtomicBoolean(false);

    private final Context context;

    @Inject
    public AppUpdateNotifications(@ApplicationContext @NonNull Context context) {
        this.context = context.getApplicationContext();
    }

    /**
     * Subscribes once to the public release-announcement topic when Firebase is
     * configured. Failures leave the flag unset so the next foreground retries.
     */
    public static void ensureSubscribedToTopicAsync(@NonNull Context context) {
        if (TOPIC_SUBSCRIBED.get() || !FirebaseConfigDetector.isDefaultAppConfigured(context)) {
            return;
        }
        if (!TOPIC_SUBSCRIBE_IN_FLIGHT.compareAndSet(false, true)) {
            return;
        }
        try {
            FirebaseMessaging.getInstance()
                    .subscribeToTopic(TOPIC_APP_UPDATES)
                    .addOnSuccessListener(unused -> {
                        TOPIC_SUBSCRIBED.set(true);
                        TOPIC_SUBSCRIBE_IN_FLIGHT.set(false);
                    })
                    .addOnFailureListener(ignored -> TOPIC_SUBSCRIBE_IN_FLIGHT.set(false));
        } catch (RuntimeException ignored) {
            TOPIC_SUBSCRIBE_IN_FLIGHT.set(false);
        }
    }

    public boolean isEnabled() {
        Context localized = localized();
        ensureChannel(localized);
        if (!NotificationManagerCompat.from(localized).areNotificationsEnabled()) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(localized, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        NotificationManager manager = localized.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager == null ? null : manager.getNotificationChannel(CHANNEL_ID);
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    public boolean show(int latestVersionCode, @Nullable String latestVersionName, boolean required) {
        if (latestVersionCode <= 0 || !isEnabled()) {
            return false;
        }
        Context localized = localized();
        String displayVersion = (latestVersionName == null || latestVersionName.isBlank())
                ? String.valueOf(latestVersionCode)
                : latestVersionName.trim();
        int notificationId = MessageNotifications.stableId("app_update");
        Intent intent = new Intent(localized, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_OPEN_APP_UPDATE, true);
        PendingIntent contentIntent = PendingIntent.getActivity(
                localized, notificationId, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(localized, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notifications)
                .setContentTitle(localized.getString(R.string.app_update_notification_title, displayVersion))
                .setContentText(localized.getString(required
                        ? R.string.app_update_notification_text_required
                        : R.string.app_update_notification_text))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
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

    private void ensureChannel(@NonNull Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.app_update_notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription(context.getString(R.string.app_update_notification_channel_description));
        manager.createNotificationChannel(channel);
    }

    @NonNull
    private Context localized() {
        return NotificationChannelLabels.localizedContext(context);
    }
}
