package com.nexachat.notification;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import android.app.Notification;
import android.content.Context;
import android.os.Build;
import androidx.core.app.NotificationCompat;
import androidx.core.graphics.drawable.IconCompat;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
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
}
