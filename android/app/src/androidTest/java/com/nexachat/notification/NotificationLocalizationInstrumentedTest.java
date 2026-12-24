package com.nexachat.notification;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.graphics.drawable.IconCompat;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.core.common.LanguageOption;
import com.nexachat.core.database.entity.MessageEntity;
import java.util.List;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.notification.policy.NotificationChannelLabels;
import com.nexachat.notification.policy.NotificationWorkRequest;
import com.nexachat.notification.service.MessageNotifications;
/**
 * Device regression for the pre-API-33 app-language path: activity contexts are
 * wrapped in AppLocaleManager, notification builders and channels must use the
 * same locale instead of the system locale.
 */
@RunWith(AndroidJUnit4.class)
public final class NotificationLocalizationInstrumentedTest {

    @Test
    public void notificationTextUsesTheSelectedAppLanguageBelowApi33() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O);
        Assume.assumeTrue(Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU);
        Context application = ApplicationProvider.getApplicationContext();
        LanguageOption original = AppLocaleManager.current(application);
        AppLocaleManager.apply(application, LanguageOption.VIETNAMESE);
        try {
            Context localized = AppLocaleManager.wrapContext(application);
            MessageEntity turn = new MessageEntity(
                    "m", "c", 1, "peer", "Peer", "IMAGE", "photo.jpg",
                    null, null, null, null, 1000, null, null, null);
            Notification notification = new MessageNotifications(application)
                    .buildMessageNotification(
                            NotificationWorkRequest.message("me", 1, "c", "m", 1),
                            null,
                            List.of(turn),
                            IconCompat.createWithResource(
                                    application, R.drawable.ic_person_outline),
                            123,
                            null,
                            Build.VERSION.SDK_INT,
                            false);

            var style = NotificationCompat.MessagingStyle
                    .extractMessagingStyleFromNotification(notification);
            assertNotNull(style);
            assertEquals(
                    localized.getString(R.string.notification_snippet_photo),
                    style.getMessages().get(0).getText().toString());
            assertNotNull(notification.publicVersion);
            assertEquals(
                    localized.getString(R.string.message_notification_title),
                    notification.publicVersion.extras
                            .getCharSequence(Notification.EXTRA_TITLE).toString());
        } finally {
            AppLocaleManager.apply(application, original);
        }
    }

    @Test
    public void existingChannelLabelsRefreshAfterALanguageChange() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.O);
        Assume.assumeTrue(Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU);
        Context application = ApplicationProvider.getApplicationContext();
        NotificationManager manager = application.getSystemService(NotificationManager.class);
        Assume.assumeNotNull(manager);
        String channelId = "reminders";
        Assume.assumeTrue("keep tests from mutating a real channel",
                manager.getNotificationChannel(channelId) == null);

        LanguageOption original = AppLocaleManager.current(application);
        manager.createNotificationChannel(new NotificationChannel(
                channelId, "Old label", NotificationManager.IMPORTANCE_MIN));
        AppLocaleManager.apply(application, LanguageOption.VIETNAMESE);
        try {
            NotificationChannelLabels.refreshAll(application);
            NotificationChannel refreshed = manager.getNotificationChannel(channelId);
            assertNotNull(refreshed);
            assertEquals(
                    AppLocaleManager.wrapContext(application)
                            .getString(R.string.reminder_notification_channel),
                    refreshed.getName().toString());
            assertEquals(
                    AppLocaleManager.wrapContext(application)
                            .getString(R.string.reminder_notification_channel_description),
                    refreshed.getDescription().toString());
            assertEquals(NotificationManager.IMPORTANCE_MIN, refreshed.getImportance());
        } finally {
            manager.deleteNotificationChannel(channelId);
            AppLocaleManager.apply(application, original);
        }
    }
}
