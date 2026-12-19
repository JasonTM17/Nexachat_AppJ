package com.nexachat.feature.groupcall;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;

/** Ongoing notification and channel for a live group-call room. */
public final class GroupCallNotifications {
    public static final String CHANNEL_ID = "group_calls_ongoing";
    public static final int NOTIFICATION_ID = 4710;

    private GroupCallNotifications() {
    }

    /** Builds the low-importance ongoing notification with Return and Leave actions. */
    public static Notification buildOngoing(Context context, String conversationId, boolean video) {
        Context appContext = AppLocaleManager.wrapContext(context.getApplicationContext());
        ensureChannel(appContext);
        PendingIntent open = PendingIntent.getActivity(appContext, openRequestCode(conversationId),
                GroupCallActivity.roomIntent(appContext, conversationId, video), pendingIntentFlags());
        PendingIntent leave = PendingIntent.getService(appContext, leaveRequestCode(conversationId),
                leaveIntent(appContext, conversationId), pendingIntentFlags());
        return new NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(appContext.getString(video
                        ? R.string.group_call_notification_title_video
                        : R.string.group_call_notification_title_audio))
                .setContentText(appContext.getString(R.string.group_call_notification_text))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setSilent(true)
                .setContentIntent(open)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        appContext.getString(R.string.group_call_notification_leave), leave)
                .build();
    }

    static Intent leaveIntent(Context context, String conversationId) {
        return new Intent(context, GroupCallForegroundService.class)
                .setAction(GroupCallForegroundService.ACTION_LEAVE)
                .putExtra(GroupCallForegroundService.EXTRA_CONVERSATION_ID, conversationId);
    }

    public static void clear(Context context) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            NotificationManagerCompat.from(app == null ? context : app).cancel(NOTIFICATION_ID);
        } catch (RuntimeException ignored) {
            // Notification manager unavailable in stripped test runtimes.
        }
    }

    static void ensureChannel(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        try {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, context.getString(R.string.group_call_notification_channel),
                    NotificationManager.IMPORTANCE_LOW);
            channel.setDescription(context.getString(
                    R.string.group_call_notification_channel_description));
            channel.setShowBadge(false);
            channel.enableVibration(false);
            channel.setSound(null, null);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
            manager.createNotificationChannel(channel);
        } catch (RuntimeException ignored) {
            // The foreground notification still posts when channel setup is unavailable.
        }
    }

    private static int openRequestCode(String conversationId) {
        return 0x47500000 | (conversationId.hashCode() & 0x0000ffff);
    }

    private static int leaveRequestCode(String conversationId) {
        return 0x47510000 | (conversationId.hashCode() & 0x0000ffff);
    }

    private static int pendingIntentFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    }
}
