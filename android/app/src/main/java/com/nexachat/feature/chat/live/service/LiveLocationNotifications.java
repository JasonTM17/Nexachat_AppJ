package com.nexachat.feature.chat.live.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.navigation.NavDeepLinkBuilder;
import com.nexachat.MainActivity;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.feature.chat.live.model.LiveLocationRules;
import com.nexachat.feature.chat.live.model.LiveLocationSender;
/**
 * Ongoing notification for the sharer's own live-location session. The lock
 * screen gets a neutral public version: neither the countdown nor the fact that
 * a position is being broadcast belongs on an unauthenticated display.
 */
public final class LiveLocationNotifications {

    public static final String CHANNEL_ID = "live_location";
    /**
     * Distinct from the call ids (4701/4702/4703): the missed-call id 4703 must
     * never be reused here or the two alerts would replace each other.
     */
    public static final int NOTIFICATION_ID = 6101;

    private LiveLocationNotifications() {
    }

    @NonNull
    public static Notification buildOngoing(
            @NonNull Context context, @NonNull LiveLocationSender.Share share) {
        Context localized = localized(context);
        ensureChannel(localized);
        String remaining = LiveLocationRules.formatRemaining(
                share.remainingSeconds(System.currentTimeMillis()));
        return new NotificationCompat.Builder(localized, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(localized.getString(R.string.live_location_notification_title))
                .setContentText(localized.getString(
                        R.string.live_location_notification_text, remaining))
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(buildPublicVersion(localized))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(contentIntent(localized, share.conversationId()))
                .addAction(android.R.drawable.ic_media_pause,
                        localized.getString(R.string.live_location_notification_stop),
                        stopIntent(localized))
                .build();
    }

    public static void showOngoing(
            @NonNull Context context, @NonNull LiveLocationSender.Share share) {
        Context localized = localized(context);
        try {
            NotificationManagerCompat.from(localized)
                    .notify(NOTIFICATION_ID, buildOngoing(localized, share));
        } catch (SecurityException permissionRevoked) {
            // POST_NOTIFICATIONS withdrawn while sharing; the session continues.
        }
    }

    public static void clear(@NonNull Context context) {
        try {
            NotificationManagerCompat.from(localized(context)).cancel(NOTIFICATION_ID);
        } catch (SecurityException ignored) {
        }
    }

    public static void ensureChannel(@NonNull Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, context.getString(R.string.live_location_channel),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(context.getString(R.string.live_location_channel_description));
        channel.enableVibration(false);
        channel.setSound(null, null);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        manager.createNotificationChannel(channel);
    }

    @NonNull
    private static Notification buildPublicVersion(@NonNull Context context) {
        return new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(context.getString(R.string.live_location_notification_public_text))
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build();
    }

    @NonNull
    private static PendingIntent contentIntent(
            @NonNull Context context, @Nullable String conversationId) {
        if (conversationId != null && !conversationId.isBlank()) {
            Bundle arguments = new Bundle();
            arguments.putString("conversationId", conversationId);
            return new NavDeepLinkBuilder(context)
                    .setComponentName(MainActivity.class)
                    .setGraph(R.navigation.nav_main)
                    .setDestination(R.id.chatFragment)
                    .setArguments(arguments)
                    .createPendingIntent();
        }
        return PendingIntent.getActivity(context, NOTIFICATION_ID,
                new Intent(context, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                pendingIntentFlags());
    }

    @NonNull
    public static Intent stopServiceIntent(@NonNull Context context) {
        return new Intent(context, LiveLocationShareService.class)
                .setAction(LiveLocationShareService.ACTION_STOP);
    }

    @NonNull
    public static PendingIntent stopIntent(@NonNull Context context) {
        return PendingIntent.getService(context, NOTIFICATION_ID + 1,
                stopServiceIntent(context),
                pendingIntentFlags());
    }

    private static int pendingIntentFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    }

    @NonNull
    private static Context localized(@NonNull Context context) {
        return AppLocaleManager.wrapContext(context.getApplicationContext());
    }
}
