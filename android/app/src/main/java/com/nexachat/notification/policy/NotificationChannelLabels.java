package com.nexachat.notification.policy;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.feature.groupcall.service.GroupCallNotifications;
import com.nexachat.notification.service.AdminTestNotifications;
import com.nexachat.notification.service.AppUpdateNotifications;
import com.nexachat.notification.service.MessageNotifications;
/**
 * Refreshes the localized names/descriptions of notification channels that
 * already exist. Channel importance, sound, vibration and other user-visible
 * settings are preserved: Android only lets apps change a channel's name and
 * description after it has been created.
 */
public final class NotificationChannelLabels {

    private static final Entry[] CHANNELS = {
            new Entry("messages", R.string.message_notification_channel,
                    R.string.message_notification_channel_description),
            new Entry(MessageNotifications.CHANNEL_MESSAGES_V2,
                    R.string.message_notification_channel,
                    R.string.message_notification_channel_description),
            new Entry("reminders", R.string.reminder_notification_channel,
                    R.string.reminder_notification_channel_description),
            new Entry("social_activity", R.string.activity_notification_channel, 0),
            new Entry("friend_requests", R.string.friend_request_notification_channel, 0),
            new Entry("push_sync", R.string.push_sync_notification_channel, 0),
            new Entry("calls", R.string.call_notification_channel,
                    R.string.call_notification_incoming),
            new Entry("ongoing_calls", R.string.call_notification_ongoing_channel,
                    R.string.call_notification_ongoing),
            new Entry("missed_calls", R.string.call_notification_missed_channel,
                    R.string.call_notification_missed_channel),
            new Entry(GroupCallNotifications.CHANNEL_ID,
                    R.string.group_call_notification_channel,
                    R.string.group_call_notification_channel_description),
            new Entry(GroupCallNotifications.INCOMING_CHANNEL_ID,
                    R.string.group_call_incoming_channel,
                    R.string.group_call_incoming_channel_description),
            new Entry("live_location", R.string.live_location_channel,
                    R.string.live_location_channel_description),
            new Entry(AppUpdateNotifications.CHANNEL_ID,
                    R.string.app_update_notification_channel,
                    R.string.app_update_notification_channel_description),
            new Entry(AdminTestNotifications.CHANNEL_ID,
                    R.string.admin_test_notification_channel,
                    R.string.admin_test_notification_channel_description)
    };

    private NotificationChannelLabels() {
    }

    /**
     * Re-applies localized labels to every channel this package owns that is
     * already registered. Safe to call on language changes and app startup.
     */
    public static void refreshAll(@NonNull Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        Context localized = localizedContext(context);
        for (Entry entry : CHANNELS) {
            NotificationChannel channel = manager.getNotificationChannel(entry.channelId);
            if (channel == null) {
                continue;
            }
            String name = localized.getString(entry.nameRes);
            boolean changed = !charsEqual(channel.getName(), name);
            if (changed) {
                channel.setName(name);
            }
            if (entry.descriptionRes != 0) {
                String description = localized.getString(entry.descriptionRes);
                if (!charsEqual(channel.getDescription(), description)) {
                    channel.setDescription(description);
                    changed = true;
                }
            }
            if (changed) {
                manager.createNotificationChannel(channel);
            }
        }
    }

    @NonNull
    public static Context localizedContext(@NonNull Context context) {
        Context appContext = context.getApplicationContext();
        Context base = appContext == null ? context : appContext;
        Context localized = AppLocaleManager.wrapContext(base);
        return localized == null ? base : localized;
    }

    private static boolean charsEqual(@Nullable CharSequence left, @Nullable CharSequence right) {
        if (left == null || right == null) {
            return left == right;
        }
        return left.toString().contentEquals(right);
    }

    @StringRes
    public static int nameResFor(@NonNull String channelId) {
        for (Entry entry : CHANNELS) {
            if (entry.channelId.equals(channelId)) {
                return entry.nameRes;
            }
        }
        return 0;
    }

    @StringRes
    public static int descriptionResFor(@NonNull String channelId) {
        for (Entry entry : CHANNELS) {
            if (entry.channelId.equals(channelId)) {
                return entry.descriptionRes;
            }
        }
        return 0;
    }

    private static final class Entry {
        public final String channelId;
        @StringRes public final int nameRes;
        @StringRes public final int descriptionRes;

        public Entry(String channelId, @StringRes int nameRes, @StringRes int descriptionRes) {
            this.channelId = channelId;
            this.nameRes = nameRes;
            this.descriptionRes = descriptionRes;
        }
    }
}
