package com.nexachat.notification;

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
import com.nexachat.core.ui.NexaHostActivity;
import dagger.hilt.android.qualifiers.ApplicationContext;
import javax.inject.Inject;
import javax.inject.Singleton;

/** Posts opt-in pointer-only social activity notifications for the active account. */
@Singleton
public final class SocialActivityNotifications {
    private static final String CHANNEL_ID = "social_activity";

    private final Context context;
    private final NotificationAppVisibility appVisibility;

    @VisibleForTesting
    SocialActivityNotifications(@NonNull Context context) {
        this(context, new NotificationAppVisibility());
    }

    @Inject
    public SocialActivityNotifications(
            @ApplicationContext @NonNull Context context,
            @NonNull NotificationAppVisibility appVisibility) {
        this.context = context.getApplicationContext();
        this.appVisibility = appVisibility;
    }

    public boolean show(
            @NonNull String notificationIdKey,
            @Nullable String kind,
            @Nullable String actorName,
            @Nullable String targetId,
            @Nullable String actorId,
            long sessionEpoch) {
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
        NotificationCompat.Builder builder = new NotificationCompat.Builder(localized, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notifications)
                .setContentTitle(localized.getString(R.string.activity_push_title))
                .setContentText(body)
                .setCategory(NotificationCompat.CATEGORY_SOCIAL)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .setContentIntent(pending);
        if (appVisibility.isVisible()) return false;
        try {
            NotificationManagerCompat.from(localized).notify(id, builder.build());
            return true;
        } catch (SecurityException ignored) {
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
    static int bodyStringRes(@Nullable String kind) {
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
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        try {
            android.service.notification.StatusBarNotification[] alerts =
                    manager.getActiveNotifications();
            if (alerts == null) return;
            for (android.service.notification.StatusBarNotification alert : alerts) {
                if (CHANNEL_ID.equals(alert.getNotification().getChannelId())) {
                    manager.cancel(alert.getTag(), alert.getId());
                }
            }
        } catch (SecurityException ignored) {
            // Permission unavailable — no-op.
        }
    }

    private void ensureChannel(@NonNull Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || manager.getNotificationChannel(CHANNEL_ID) != null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.activity_notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT);
        manager.createNotificationChannel(channel);
    }

    @NonNull
    private Context localized() {
        return NotificationChannelLabels.localizedContext(context);
    }
}
