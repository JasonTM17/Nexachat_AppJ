package com.nexachat.notification;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import android.Manifest;
import android.app.Notification;
import android.content.Context;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.graphics.drawable.IconCompat;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.core.database.entity.MessageEntity;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import com.nexachat.notification.policy.NotificationWorkRequest;
import com.nexachat.notification.service.MessageNotifications;
@RunWith(AndroidJUnit4.class)
public final class MessageNotificationPrivacyInstrumentedTest {
    @Test
    public void conversationPreviewIsPrivateAndPublicVersionIsGeneric() {
        Context context = ApplicationProvider.getApplicationContext();
        String body = "Synthetic private text";
        MessageEntity turn = new MessageEntity("m", "c", 1, "peer", "Peer", "TEXT", body,
                null, null, null, null, 1000, null, null, null);
        Notification notification = new MessageNotifications(context).buildMessageNotification(
                NotificationWorkRequest.message("me", 1, "c", "m", 1), null, List.of(turn),
                IconCompat.createWithResource(context, R.drawable.ic_person_outline), 123, null,
                Build.VERSION.SDK_INT, false);
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility);
        var style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification);
        assertNotNull(style);
        assertEquals(body, style.getMessages().get(0).getText().toString());
        Notification generic = notification.publicVersion;
        assertNotNull(generic);
        Context localized = AppLocaleManager.wrapContext(context);
        assertEquals(localized.getString(R.string.message_notification_title),
                generic.extras.getCharSequence(Notification.EXTRA_TITLE));
        assertEquals(localized.getString(R.string.message_notification_generic),
                generic.extras.getCharSequence(Notification.EXTRA_TEXT));
        assertNull(generic.extras.getParcelableArray(Notification.EXTRA_MESSAGES));
        assertNull(generic.extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        assertNull(generic.actions);
    }

    @Test
    public void bubbleEnabledMessageNotificationPostsToSystemOnCurrentApi() {
        Context context = ApplicationProvider.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().getUiAutomation()
                    .grantRuntimePermission(context.getPackageName(),
                            Manifest.permission.POST_NOTIFICATIONS);
        }
        android.app.NotificationManager nm = context.getSystemService(android.app.NotificationManager.class);
        if (nm.getNotificationChannel(MessageNotifications.CHANNEL_MESSAGES_V2) == null) {
            android.app.NotificationChannel ch = new android.app.NotificationChannel(
                    MessageNotifications.CHANNEL_MESSAGES_V2, "Messages",
                    android.app.NotificationManager.IMPORTANCE_HIGH);
            ch.setAllowBubbles(true);
            nm.createNotificationChannel(ch);
        }
        String convId = "00000000-0000-0000-0000-000000000099";
        int notifId = 990011;
        MessageEntity turn = new MessageEntity("m99", convId, 1, "peer", "Peer", "TEXT", "hello",
                null, null, null, null, System.currentTimeMillis(), null, null, null);
        IconCompat icon = IconCompat.createWithResource(context, R.drawable.ic_person_outline);
        Notification notification = new MessageNotifications(context).buildMessageNotification(
                NotificationWorkRequest.message("me", 1, convId, "m99", 1), null, List.of(turn),
                icon, notifId, null, Build.VERSION.SDK_INT, true);
        nm.notify(notifId, notification);
        try {
            boolean found = false;
            long deadline = android.os.SystemClock.uptimeMillis() + 3_000L;
            while (!found && android.os.SystemClock.uptimeMillis() < deadline) {
                for (android.service.notification.StatusBarNotification sbn : nm.getActiveNotifications()) {
                    if (sbn.getId() == notifId) { found = true; break; }
                }
                if (!found) android.os.SystemClock.sleep(50L);
            }
            org.junit.Assert.assertTrue("Notification must be accepted and active", found);
        } finally {
            nm.cancel(notifId);
        }
    }
}
