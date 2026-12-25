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
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import com.nexachat.R;
import com.nexachat.core.ui.activity.NexaHostActivity;
import dagger.hilt.android.qualifiers.ApplicationContext;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.notification.policy.NotificationAppVisibility;
import com.nexachat.notification.policy.NotificationChannelLabels;
import com.nexachat.notification.policy.SocialActivityAlertLedger;
import com.nexachat.notification.policy.SocialActivityAlertPolicy;
import com.nexachat.notification.ui.NotificationOpenActivity;
/** Posts opt-in pointer-only social activity notifications for the active account. */
@Singleton
public final class SocialActivityNotifications {
    private static final String CHANNEL_ID = SocialActivityAlertPolicy.CHANNEL_SOCIAL_ACTIVITY;
    private static final String FRIEND_REQUEST_CHANNEL_ID =
            SocialActivityAlertPolicy.CHANNEL_FRIEND_REQUESTS;

    private final Context context;
    private final NotificationAppVisibility appVisibility;
    private final SocialActivityAlertLedger alertLedger;

    @VisibleForTesting
    public SocialActivityNotifications(@NonNull Context context) {
        this(context, new NotificationAppVisibility(),
                new SocialActivityAlertLedger(System::currentTimeMillis));
    }

    @Inject
    public SocialActivityNotifications(
            @ApplicationContext @NonNull Context context,
            @NonNull NotificationAppVisibility appVisibility,
            @NonNull SocialActivityAlertLedger alertLedger) {
        this.context = context.getApplicationContext();
        this.appVisibility = appVisibility;
        this.alertLedger = alertLedger;
    }

    public boolean show(
            @NonNull String notificationIdKey,
            @Nullable String kind,
            @Nullable String actorName,
            @Nullable String targetId,
            @Nullable String actorId,
            long sessionEpoch) {
        Context localized = localized();
        ensureChannel(localized, kind);
        if (channelMuted(localized, SocialActivityAlertPolicy.channelIdFor(kind))) {
            // The OS silently drops notify() for a muted channel, so return
            // false before claiming the friend-request ledger; the STOMP
            // in-app alert can then still announce the request.
            return false;
        }
        boolean notificationsEnabled =
                NotificationManagerCompat.from(localized).areNotificationsEnabled();
        boolean permissionGranted = Build.VERSION.SDK_INT < 33
                || ContextCompat.checkSelfPermission(localized, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
        if (!SocialActivityAlertPolicy.shouldPostSystemNotification(
                kind, appVisibility.isVisible(), notificationsEnabled, permissionGranted)) {
            return false;
        }
        boolean friendAlert = SocialActivityAlertPolicy.isFriendRequestKind(kind);
        if (friendAlert && !alertLedger.tryClaim(
                notificationIdKey, sessionEpoch, SocialActivityAlertLedger.Surface.SYSTEM)) {
            // The STOMP in-app alert (or a previous FCM copy) already announced this activity.
            return false;
        }
        String safeActor = (actorName == null || actorName.isBlank()) ? "NexaChat" : actorName.trim();
        String body = localized.getString(bodyStringRes(kind), safeActor);
        int id = MessageNotifications.stableId("activity:" + notificationIdKey);
        // Non-exported trampoline: mints the one-shot launch nonce at tap time so the
        // exported MainActivity never accepts these target extras from external intents.
        Intent intent = new Intent(localized, NotificationOpenActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(NexaHostActivity.EXTRA_OPEN_ACTIVITY_CENTER, true)
                .putExtra(NexaHostActivity.EXTRA_ACTIVITY_NOTIFICATION_ID, bound(notificationIdKey))
                .putExtra(NexaHostActivity.EXTRA_ACTIVITY_KIND, bound(kind))
                .putExtra(NexaHostActivity.EXTRA_ACTIVITY_TARGET_ID, bound(targetId))
                .putExtra(NexaHostActivity.EXTRA_ACTIVITY_ACTOR_ID, bound(actorId))
                .putExtra(NexaHostActivity.EXTRA_ACTIVITY_ACTOR_NAME, bound(safeActor))
                .putExtra(NexaHostActivity.EXTRA_ACTIVITY_SESSION_EPOCH, sessionEpoch);
        PendingIntent pending = PendingIntent.getActivity(
                localized, id, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        NotificationCompat.Builder builder = new NotificationCompat.Builder(
                        localized, SocialActivityAlertPolicy.channelIdFor(kind))
                .setSmallIcon(R.drawable.ic_notifications)
                .setContentTitle(localized.getString(R.string.activity_push_title))
                .setContentText(body)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(pending);
        if (friendAlert) {
            builder.setPriority(NotificationCompat.PRIORITY_HIGH);
        }
        try {
            NotificationManagerCompat.from(localized).notify(id, builder.build());
            return true;
        } catch (SecurityException ignored) {
            if (friendAlert) {
                alertLedger.release(notificationIdKey, sessionEpoch,
                        SocialActivityAlertLedger.Surface.SYSTEM);
            }
            return false;
        }
    }

    @Nullable
    private static String bound(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > 160 ? trimmed.substring(0, 160) : trimmed;
    }

    @VisibleForTesting
    @StringRes
    public static int bodyStringRes(@Nullable String kind) {
        if (kind == null) return R.string.activity_push_body_generic;
        return switch (kind) {
            case "POST_REACTION" -> R.string.activity_post_reaction_default;
            case "POST_COMMENT" -> R.string.activity_post_comment_default;
            case "NOTE_REPLY" -> R.string.activity_note_reply_default;
            case "FRIEND_REQUEST" -> R.string.activity_friend_request;
            case "FRIEND_ACCEPTED" -> R.string.activity_friend_accepted;
            case "CONTACT_ADDED" -> R.string.activity_contact_added;
            case "USER_FOLLOWED" -> R.string.activity_user_followed;
            default -> R.string.activity_push_body_generic;
        };
    }

    /**
     * Session end (logout, account switch, reauthentication): every social
     * activity alert of the closing account is dismissed, because its ids are
     * derived per account and would otherwise linger after the session ended.
     */
    public void dismissForSessionEnd() {
        alertLedger.clear();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        try {
            android.service.notification.StatusBarNotification[] alerts =
                    manager.getActiveNotifications();
            if (alerts == null) return;
            for (android.service.notification.StatusBarNotification alert : alerts) {
                String channelId = alert.getNotification().getChannelId();
                if (CHANNEL_ID.equals(channelId) || FRIEND_REQUEST_CHANNEL_ID.equals(channelId)) {
                    manager.cancel(alert.getTag(), alert.getId());
                }
            }
        } catch (SecurityException ignored) {
            // Permission unavailable — no-op.
        }
    }

    private static boolean channelMuted(@NonNull Context context, @NonNull String channelId) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return false;
        NotificationChannel channel = manager.getNotificationChannel(channelId);
        return channel != null && channel.getImportance() == NotificationManager.IMPORTANCE_NONE;
    }

    private void ensureChannel(@NonNull Context context, @Nullable String kind) {
        String channelId = SocialActivityAlertPolicy.channelIdFor(kind);
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || manager.getNotificationChannel(channelId) != null) return;
        boolean friendAlert = SocialActivityAlertPolicy.isFriendRequestKind(kind);
        NotificationChannel channel = new NotificationChannel(
                channelId,
                context.getString(friendAlert
                        ? R.string.friend_request_notification_channel
                        : R.string.activity_notification_channel),
                friendAlert
                        ? NotificationManager.IMPORTANCE_HIGH
                        : NotificationManager.IMPORTANCE_DEFAULT);
        manager.createNotificationChannel(channel);
    }

    @NonNull
    private Context localized() {
        return NotificationChannelLabels.localizedContext(context);
    }
}
