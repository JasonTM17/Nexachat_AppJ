package com.nexachat.notification.policy;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import androidx.annotation.NonNull;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import com.nexachat.call.service.CallNotifications;
import com.nexachat.feature.groupcall.service.GroupCallNotifications;
import com.nexachat.notification.service.MessageNotifications;
/** Checks and opens the OS settings that decide whether closed-app alerts and calls work. */
public final class NotificationReliability {
    private static final String[] CRITICAL_CHANNELS = {
            MessageNotifications.CHANNEL_MESSAGES_V2,
            CallNotifications.CHANNEL_ID,
            GroupCallNotifications.INCOMING_CHANNEL_ID,
            CallNotifications.MISSED_CHANNEL_ID
    };

    private NotificationReliability() { }

    public static boolean notificationsEnabled(@NonNull Context context) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return false;
        }
        return Build.VERSION.SDK_INT < 33
                || ContextCompat.checkSelfPermission(
                        context, Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** Android 14+ lets users revoke full-screen call alerts; older releases grant it. */
    public static boolean fullScreenIntentAllowed(@NonNull Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return true;
        }
        try {
            NotificationManager manager =
                    context.getSystemService(NotificationManager.class);
            return manager == null || manager.canUseFullScreenIntent();
        } catch (RuntimeException unavailable) {
            return true;
        }
    }

    public static boolean batteryOptimizationOff(@NonNull Context context) {
        try {
            PowerManager manager = context.getSystemService(PowerManager.class);
            return manager != null
                    && manager.isIgnoringBatteryOptimizations(context.getPackageName());
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** True unless one of the message/call channels the user already has is muted or too quiet for heads-up. */
    public static boolean channelsHealthy(@NonNull Context context) {
        try {
            NotificationManager manager =
                    context.getSystemService(NotificationManager.class);
            if (manager == null) return true;
            for (String channelId : CRITICAL_CHANNELS) {
                NotificationChannel channel = manager.getNotificationChannel(channelId);
                if (channel == null) {
                    if (MessageNotifications.CHANNEL_MESSAGES_V2.equals(channelId)) {
                        NotificationChannel legacy = manager.getNotificationChannel(
                                MessageNotifications.LEGACY_CHANNEL_ID);
                        if (legacy != null && legacy.getImportance() < NotificationManager.IMPORTANCE_HIGH) {
                            return false;
                        }
                    }
                    continue;
                }
                if (requiresHighImportance(channelId)) {
                    if (channel.getImportance() < NotificationManager.IMPORTANCE_HIGH) return false;
                } else if (channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException unavailable) {
            return true;
        }
    }

    /** Messages and ringing call channels need HIGH importance for heads-up/ring behavior. */
    private static boolean requiresHighImportance(String channelId) {
        return MessageNotifications.CHANNEL_MESSAGES_V2.equals(channelId)
                || CallNotifications.CHANNEL_ID.equals(channelId)
                || GroupCallNotifications.INCOMING_CHANNEL_ID.equals(channelId);
    }

    public static Intent appNotificationSettingsIntent(@NonNull Context context) {
        return new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.getPackageName());
    }

    public static Intent fullScreenIntentSettingsIntent(@NonNull Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                    .setData(Uri.parse("package:" + context.getPackageName()));
        }
        return appNotificationSettingsIntent(context);
    }

    public static Intent batteryOptimizationSettingsIntent() {
        return new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
    }

    public static Intent appDetailsSettingsIntent(@NonNull Context context) {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:" + context.getPackageName()));
    }

    /** Pure decision for the one-time Android 14+ prompt after notification permission is granted. */
    public static boolean shouldPromptFullScreenAfterGrant(
            int sdkInt, boolean fullScreenAllowed, boolean promptAllowed) {
        return sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                && !fullScreenAllowed
                && promptAllowed;
    }
}
