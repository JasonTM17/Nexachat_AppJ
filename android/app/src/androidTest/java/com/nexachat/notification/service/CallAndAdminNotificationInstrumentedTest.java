package com.nexachat.notification.service;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.model.CallState;
import com.nexachat.call.service.CallNotifications;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class CallAndAdminNotificationInstrumentedTest {

    @Test
    public void incomingCallPostsPlainHighPriorityFallbackWhenFullScreenIsDenied() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        grantNotificationPermission(context);
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        CallNotifications.clearIncoming(context);
        CallSession session = new CallSession(
                "call-instr-" + System.nanoTime(), "conv-instr", "peer-instr", "Peer",
                CallSession.Direction.INCOMING, CallState.PENDING_INCOMING, null,
                System.currentTimeMillis(), null, false, false, CallMediaType.AUDIO, false);
        try {
            boolean posted = CallNotifications.showIncoming(context, session, null);
            assertTrue("incoming call notification must post without crashing", posted);
            StatusBarNotification active = findById(manager, CallNotifications.INCOMING_NOTIFICATION_ID);
            assertNotNull("incoming call notification must be active", active);
            Notification notification = active.getNotification();
            assertNotNull(notification.actions);
            assertTrue(notification.actions.length >= 2);
            boolean fullScreenAllowed = Build.VERSION.SDK_INT < 34
                    || manager.canUseFullScreenIntent();
            if (!fullScreenAllowed) {
                String template = notification.extras == null ? null
                        : notification.extras.getString(Notification.EXTRA_TEMPLATE);
                assertTrue("Android 14+ without full-screen access must use plain fallback, not CallStyle",
                        template == null || !template.contains("CallStyle"));
            }
        } finally {
            CallNotifications.clearIncoming(context);
        }
    }

    @Test
    public void adminTestPushPostsVisibleStatusNotification() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        grantNotificationPermission(context);
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        String title = "Admin instrumented test";
        boolean posted = AdminTestNotifications.show(
                context, title, "Notification pipeline check", "instr-" + System.nanoTime());
        try {
            assertTrue(posted);
            StatusBarNotification found = null;
            for (StatusBarNotification sbn : manager.getActiveNotifications()) {
                if (title.contentEquals(sbn.getNotification().extras
                        .getCharSequence(Notification.EXTRA_TITLE))) {
                    found = sbn;
                    break;
                }
            }
            assertNotNull("admin test notification must be active", found);
        } finally {
            for (StatusBarNotification sbn : manager.getActiveNotifications()) {
                CharSequence foundTitle = sbn.getNotification().extras == null ? null
                        : sbn.getNotification().extras.getCharSequence(Notification.EXTRA_TITLE);
                if (title.contentEquals(foundTitle)) {
                    manager.cancel(sbn.getId());
                }
            }
        }
    }

    private static void grantNotificationPermission(Context context) {
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().getUiAutomation()
                    .grantRuntimePermission(context.getPackageName(),
                            Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private static StatusBarNotification findById(NotificationManager manager, int id) {
        for (StatusBarNotification sbn : manager.getActiveNotifications()) {
            if (sbn.getId() == id) return sbn;
        }
        return null;
    }
}
