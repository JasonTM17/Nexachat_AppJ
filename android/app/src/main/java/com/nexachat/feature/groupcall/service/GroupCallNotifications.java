package com.nexachat.feature.groupcall.service;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.notification.ui.NotificationOpenActivity;
import com.nexachat.notification.policy.NotificationWorkRequest;
import com.nexachat.feature.groupcall.ui.GroupCallActivity;
/** Ongoing and incoming notifications for group calls. */
public final class GroupCallNotifications {
    public static final String CHANNEL_ID = "group_calls_ongoing";
    public static final String INCOMING_CHANNEL_ID = "group_calls_incoming";
    public static final int NOTIFICATION_ID = 4710;
    public static final String EXTRA_JOIN_GROUP_CALL = "com.nexachat.extra.JOIN_GROUP_CALL";
    public static final String EXTRA_GROUP_CALL_CONVERSATION_ID =
            "com.nexachat.extra.GROUP_CALL_CONVERSATION_ID";
    public static final String EXTRA_GROUP_CALL_VIDEO = "com.nexachat.extra.GROUP_CALL_VIDEO";
    public static final String EXTRA_GROUP_CALL_RECIPIENT_ID =
            "com.nexachat.extra.GROUP_CALL_RECIPIENT_ID";
    public static final String EXTRA_GROUP_CALL_SESSION_EPOCH =
            "com.nexachat.extra.GROUP_CALL_SESSION_EPOCH";
    private static final long INCOMING_TIMEOUT_MS = 60_000L;

    private GroupCallNotifications() {
    }

    /**
     * Builds the silent ongoing call notification with Return (content intent)
     * and Leave actions. The low-importance silent channel is kept so call start
     * never rings or heads-up; Android 12+ shows the foreground notification
     * immediately, and Android 16+ may promote it as a Live Update when the app
     * holds POST_PROMOTED_NOTIFICATIONS and the user allows promotion.
     */
    public static Notification buildOngoing(Context context, String conversationId, boolean video) {
        Context appContext = AppLocaleManager.wrapContext(context.getApplicationContext());
        ensureChannel(appContext);
        PendingIntent open = PendingIntent.getActivity(appContext, openRequestCode(conversationId),
                GroupCallActivity.roomIntent(appContext, conversationId, video), pendingIntentFlags());
        PendingIntent leave = PendingIntent.getService(appContext, leaveRequestCode(conversationId),
                leaveIntent(appContext, conversationId), pendingIntentFlags());
        return new NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(appContext.getString(ongoingTitleRes(video)))
                .setContentText(appContext.getString(R.string.group_call_notification_text))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setSilent(true)
                // AndroidX applies this only on API 31+; older releases ignore it.
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                // AndroidX keeps these as compat extras below API 36 and only invokes
                // the platform setters (Live Updates) when the OS supports them.
                .setRequestPromotedOngoing(true)
                .setShortCriticalText(appContext.getString(
                        R.string.group_call_notification_short_critical))
                .setContentIntent(open)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        appContext.getString(R.string.group_call_notification_leave), leave)
                .build();
    }

    public static int ongoingTitleRes(boolean video) {
        return video ? R.string.group_call_notification_title_video
                : R.string.group_call_notification_title_audio;
    }

    /** Posts a high-priority incoming group-call notification with Join voice and Join video actions. */
    public static boolean showIncoming(
            @NonNull Context context,
            @NonNull String conversationId,
            @Nullable String groupName,
            @Nullable String starterName,
            boolean video,
            int participants,
            long sessionEpoch,
            @NonNull String recipientId) {
        Context appContext = AppLocaleManager.wrapContext(context.getApplicationContext());
        ensureIncomingChannel(appContext);
        if (!canPost(appContext)) {
            return false;
        }
        Notification notification = buildIncoming(
                appContext, conversationId, groupName, starterName, video, participants,
                sessionEpoch, recipientId);
        try {
            NotificationManagerCompat.from(appContext)
                    .notify(incomingNotificationId(conversationId), notification);
            return true;
        } catch (SecurityException ignored) {
            return false;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static Notification buildIncoming(
            @NonNull Context appContext,
            @NonNull String conversationId,
            @Nullable String groupName,
            @Nullable String starterName,
            boolean video,
            int participants,
            long sessionEpoch,
            @NonNull String recipientId) {
        String safeGroup = (groupName == null || groupName.isBlank())
                ? appContext.getString(R.string.group_call_incoming_default_group)
                : groupName.trim();
        String safeStarter = (starterName == null || starterName.isBlank())
                ? appContext.getString(R.string.group_call_incoming_default_starter)
                : starterName.trim();
        String title = appContext.getString(video
                ? R.string.group_call_incoming_title_video
                : R.string.group_call_incoming_title_audio, safeGroup);
        String body = appContext.getString(video
                ? R.string.group_call_incoming_body_video
                : R.string.group_call_incoming_body_audio, safeStarter);

        Intent openChatIntent = new Intent(appContext, NotificationOpenActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        NotificationWorkRequest.message(recipientId, sessionEpoch, conversationId, "group-call", 1L)
                .putInIntent(openChatIntent);
        PendingIntent openChat = PendingIntent.getActivity(
                appContext,
                incomingOpenRequestCode(conversationId),
                openChatIntent,
                pendingIntentFlags());
        PendingIntent joinVoice = PendingIntent.getActivity(
                appContext,
                incomingJoinVoiceRequestCode(conversationId),
                joinIntent(appContext, conversationId, false, recipientId, sessionEpoch),
                pendingIntentFlags());
        PendingIntent joinVideo = PendingIntent.getActivity(
                appContext,
                incomingJoinVideoRequestCode(conversationId),
                joinIntent(appContext, conversationId, true, recipientId, sessionEpoch),
                pendingIntentFlags());

        return new NotificationCompat.Builder(appContext, INCOMING_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(body)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setTimeoutAfter(INCOMING_TIMEOUT_MS)
                .setContentIntent(openChat)
                .addAction(0, appContext.getString(R.string.group_call_join_audio), joinVoice)
                .addAction(0, appContext.getString(R.string.group_call_join_video), joinVideo)
                .build();
    }

    public static Intent joinIntent(
            @NonNull Context context,
            @NonNull String conversationId,
            boolean video,
            @NonNull String recipientId,
            long sessionEpoch) {
        return new Intent(context, NotificationOpenActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_JOIN_GROUP_CALL, true)
                .putExtra(EXTRA_GROUP_CALL_CONVERSATION_ID, conversationId)
                .putExtra(EXTRA_GROUP_CALL_VIDEO, video)
                .putExtra(EXTRA_GROUP_CALL_RECIPIENT_ID, recipientId)
                .putExtra(EXTRA_GROUP_CALL_SESSION_EPOCH, sessionEpoch);
    }

    public static void cancelIncoming(@Nullable Context context, @Nullable String conversationId) {
        if (context == null || conversationId == null || conversationId.isBlank()) return;
        try {
            Context app = context.getApplicationContext();
            NotificationManagerCompat.from(app == null ? context : app)
                    .cancel(incomingNotificationId(conversationId));
        } catch (RuntimeException ignored) {
            // Unavailable in stripped unit-test runtimes.
        }
    }

    public static void clearAllIncoming(@Nullable Context context) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            NotificationManager manager = (app == null ? context : app)
                    .getSystemService(NotificationManager.class);
            if (manager == null) return;
            StatusBarNotification[] active = manager.getActiveNotifications();
            if (active == null) return;
            for (StatusBarNotification sbn : active) {
                if (INCOMING_CHANNEL_ID.equals(sbn.getNotification().getChannelId())) {
                    manager.cancel(sbn.getTag(), sbn.getId());
                }
            }
        } catch (RuntimeException ignored) {
            // Unavailable in stripped unit-test runtimes.
        }
    }

    public static Intent leaveIntent(Context context, String conversationId) {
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

    public static void ensureChannel(Context context) {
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

    public static void ensureIncomingChannel(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || manager.getNotificationChannel(INCOMING_CHANNEL_ID) != null) return;
        try {
            NotificationChannel channel = new NotificationChannel(
                    INCOMING_CHANNEL_ID,
                    context.getString(R.string.group_call_incoming_channel),
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setDescription(context.getString(
                    R.string.group_call_incoming_channel_description));
            channel.setShowBadge(true);
            channel.enableVibration(true);
            channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
            manager.createNotificationChannel(channel);
        } catch (RuntimeException ignored) {
            // Ignored in stripped runtimes.
        }
    }

    public static boolean canPost(@NonNull Context context) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return false;
        }
        return Build.VERSION.SDK_INT < 33
                || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static int incomingNotificationId(@NonNull String conversationId) {
        return 0x47600000 | (conversationId.hashCode() & 0x0000ffff);
    }

    private static int openRequestCode(String conversationId) {
        return 0x47500000 | (conversationId.hashCode() & 0x0000ffff);
    }

    private static int leaveRequestCode(String conversationId) {
        return 0x47510000 | (conversationId.hashCode() & 0x0000ffff);
    }

    private static int incomingOpenRequestCode(String conversationId) {
        return 0x47610000 | (conversationId.hashCode() & 0x0000ffff);
    }

    private static int incomingJoinVoiceRequestCode(String conversationId) {
        return 0x47620000 | (conversationId.hashCode() & 0x0000ffff);
    }

    private static int incomingJoinVideoRequestCode(String conversationId) {
        return 0x47630000 | (conversationId.hashCode() & 0x0000ffff);
    }

    private static int pendingIntentFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    }
}
