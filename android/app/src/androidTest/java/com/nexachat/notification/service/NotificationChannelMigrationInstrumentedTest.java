package com.nexachat.notification.service;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;

/**
 * Exercises the real Android notification-channel store with unique channel
 * ids, so repeated runs never collide with tombstoned production channels.
 */
@RunWith(AndroidJUnit4.class)
public final class NotificationChannelMigrationInstrumentedTest {

    @Test
    public void legacyChannelSettingsSurviveV2Migration() {
        Context context = ApplicationProvider.getApplicationContext();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        String suffix = UUID.randomUUID().toString();
        String legacyId = "legacy_test_" + suffix;
        String channelId = "messages_test_" + suffix;
        try {
            NotificationChannel legacy = new NotificationChannel(
                    legacyId, "Messages", NotificationManager.IMPORTANCE_LOW);
            legacy.setSound(null, null);
            legacy.enableVibration(true);
            legacy.setVibrationPattern(new long[] {0L, 250L, 250L, 250L});
            legacy.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
            legacy.setShowBadge(false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                legacy.setAllowBubbles(false);
            }
            manager.createNotificationChannel(legacy);
            NotificationChannel storedLegacy = manager.getNotificationChannel(legacyId);
            assertNotNull("legacy channel must be stored", storedLegacy);
            assertNull("legacy channel must stay silent", storedLegacy.getSound());

            MessageNotifications.migrateLegacyChannel(context, manager, channelId, legacyId);

            NotificationChannel v2 = manager.getNotificationChannel(channelId);
            assertNotNull("new channel must be created during migration", v2);
            assertEquals("importance must be preserved",
                    storedLegacy.getImportance(), v2.getImportance());
            assertEquals(NotificationManager.IMPORTANCE_LOW, v2.getImportance());
            assertNull("silent legacy sound must not become the default loud sound", v2.getSound());
            assertEquals("vibration flag must be preserved",
                    storedLegacy.shouldVibrate(), v2.shouldVibrate());
            assertTrue(v2.shouldVibrate());
            assertArrayEquals("vibration pattern must be preserved",
                    storedLegacy.getVibrationPattern(), v2.getVibrationPattern());
            assertArrayEquals(new long[] {0L, 250L, 250L, 250L}, v2.getVibrationPattern());
            assertEquals("lockscreen visibility must copy the platform-stored legacy value",
                    storedLegacy.getLockscreenVisibility(), v2.getLockscreenVisibility());
            assertEquals("badge flag must be preserved",
                    storedLegacy.canShowBadge(), v2.canShowBadge());
            assertFalse(v2.canShowBadge());
        } finally {
            manager.deleteNotificationChannel(channelId);
            manager.deleteNotificationChannel(legacyId);
        }
    }

    @Test
    public void noLegacyChannelCreatesLoudDefaultMessagesChannel() {
        Context context = ApplicationProvider.getApplicationContext();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        String suffix = UUID.randomUUID().toString();
        String legacyId = "missing_legacy_" + suffix;
        String channelId = "messages_fresh_" + suffix;
        try {
            MessageNotifications.migrateLegacyChannel(context, manager, channelId, legacyId);

            NotificationChannel v2 = manager.getNotificationChannel(channelId);
            assertNotNull("fresh channel must be created", v2);
            assertEquals(NotificationManager.IMPORTANCE_HIGH, v2.getImportance());
            assertTrue(v2.shouldVibrate());
            assertNotNull("default fresh channel keeps its notification sound", v2.getSound());
        } finally {
            manager.deleteNotificationChannel(channelId);
            manager.deleteNotificationChannel(legacyId);
        }
    }
}
