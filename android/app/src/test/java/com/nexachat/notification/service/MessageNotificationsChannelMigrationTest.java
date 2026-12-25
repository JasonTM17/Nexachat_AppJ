package com.nexachat.notification.service;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioAttributes;
import android.net.Uri;
import androidx.core.app.NotificationManagerCompat;
import com.nexachat.core.config.HardeningFlags;
import com.nexachat.notification.policy.NotificationChannelLabels;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

public final class MessageNotificationsChannelMigrationTest {

    @After
    public void tearDown() {
        HardeningFlags.resetForTest();
    }

    @Test
    public void legacySettingsAreCopiedIntoNewMessagesV2Channel() {
        Fixture fixture = new Fixture();
        NotificationChannel legacy = mock(NotificationChannel.class);
        Uri sound = mock(Uri.class);
        AudioAttributes attributes = mock(AudioAttributes.class);
        long[] pattern = new long[] {0L, 250L, 500L};
        when(legacy.getImportance()).thenReturn(NotificationManager.IMPORTANCE_LOW);
        when(legacy.getSound()).thenReturn(sound);
        when(legacy.getAudioAttributes()).thenReturn(attributes);
        when(legacy.shouldVibrate()).thenReturn(true);
        when(legacy.getVibrationPattern()).thenReturn(pattern);
        when(legacy.getLockscreenVisibility()).thenReturn(Notification.VISIBILITY_PRIVATE);
        when(legacy.canShowBadge()).thenReturn(false);
        when(fixture.manager.getNotificationChannel(MessageNotifications.CHANNEL_MESSAGES_V2))
                .thenReturn(null);
        when(fixture.manager.getNotificationChannel(MessageNotifications.LEGACY_CHANNEL_ID))
                .thenReturn(legacy);
        List<List<?>> constructorArgs = new ArrayList<>();

        try (MockedStatic<NotificationChannelLabels> labels = fixture.mockLocalization();
             MockedStatic<NotificationManagerCompat> compat = fixture.mockCompat();
             MockedConstruction<NotificationChannel> channels = mockConstruction(
                     NotificationChannel.class,
                     (mockChannel, context) -> constructorArgs.add(context.arguments()))) {
            new MessageNotifications(fixture.base).isEnabled();

            assertEquals(1, channels.constructed().size());
            NotificationChannel created = channels.constructed().get(0);
            assertEquals(List.of(MessageNotifications.CHANNEL_MESSAGES_V2, "Messages",
                    NotificationManager.IMPORTANCE_LOW), constructorArgs.get(0));
            verify(created).setDescription("Messages description");
            verify(created).setSound(sound, attributes);
            verify(created).enableVibration(true);
            verify(created).setVibrationPattern(pattern);
            verify(created).setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
            verify(created).setShowBadge(false);
            verify(fixture.manager).createNotificationChannel(created);
            verify(fixture.manager).deleteNotificationChannel(MessageNotifications.LEGACY_CHANNEL_ID);
        }
    }

    @Test
    public void mutedLegacyChannelStaysMutedAfterMigration() {
        Fixture fixture = new Fixture();
        NotificationChannel legacy = mock(NotificationChannel.class);
        when(legacy.getImportance()).thenReturn(NotificationManager.IMPORTANCE_NONE);
        when(legacy.getSound()).thenReturn(null);
        when(legacy.shouldVibrate()).thenReturn(false);
        when(fixture.manager.getNotificationChannel(MessageNotifications.CHANNEL_MESSAGES_V2))
                .thenReturn(null);
        when(fixture.manager.getNotificationChannel(MessageNotifications.LEGACY_CHANNEL_ID))
                .thenReturn(legacy);
        List<List<?>> constructorArgs = new ArrayList<>();

        try (MockedStatic<NotificationChannelLabels> labels = fixture.mockLocalization();
             MockedStatic<NotificationManagerCompat> compat = fixture.mockCompat();
             MockedConstruction<NotificationChannel> channels = mockConstruction(
                     NotificationChannel.class,
                     (mockChannel, context) -> constructorArgs.add(context.arguments()))) {
            new MessageNotifications(fixture.base).isEnabled();

            assertEquals(1, channels.constructed().size());
            assertEquals(NotificationManager.IMPORTANCE_NONE,
                    constructorArgs.get(0).get(2));
            NotificationChannel created = channels.constructed().get(0);
            verify(created).setSound(null, null);
            verify(created).enableVibration(false);
            verify(fixture.manager).createNotificationChannel(created);
        }
    }

    @Test
    public void existingV2ChannelIsNotRewrittenAndLegacyIsRemoved() {
        Fixture fixture = new Fixture();
        NotificationChannel existing = mock(NotificationChannel.class);
        when(existing.getImportance()).thenReturn(NotificationManager.IMPORTANCE_HIGH);
        when(fixture.manager.getNotificationChannel(MessageNotifications.CHANNEL_MESSAGES_V2))
                .thenReturn(existing);
        when(fixture.manager.getNotificationChannel(MessageNotifications.LEGACY_CHANNEL_ID))
                .thenReturn(mock(NotificationChannel.class));

        try (MockedStatic<NotificationChannelLabels> labels = fixture.mockLocalization();
             MockedStatic<NotificationManagerCompat> compat = fixture.mockCompat();
             MockedConstruction<NotificationChannel> channels = mockConstruction(
                     NotificationChannel.class)) {
            new MessageNotifications(fixture.base).isEnabled();

            assertEquals(0, channels.constructed().size());
            verify(fixture.manager, never()).createNotificationChannel(any());
            verify(fixture.manager).deleteNotificationChannel(MessageNotifications.LEGACY_CHANNEL_ID);
        }
    }

    private static final class Fixture {
        private final Context base = mock(Context.class);
        private final Context localized = mock(Context.class);
        private final NotificationManager manager = mock(NotificationManager.class);
        private final NotificationManagerCompat compat = mock(NotificationManagerCompat.class);

        private Fixture() {
            when(base.getApplicationContext()).thenReturn(base);
            when(localized.getString(anyInt())).thenReturn("Messages");
            when(localized.getString(com.nexachat.R.string.message_notification_channel_description))
                    .thenReturn("Messages description");
            when(base.getSystemService(NotificationManager.class)).thenReturn(manager);
            when(localized.getSystemService(NotificationManager.class)).thenReturn(manager);
            when(compat.areNotificationsEnabled()).thenReturn(true);
        }

        private MockedStatic<NotificationChannelLabels> mockLocalization() {
            MockedStatic<NotificationChannelLabels> labels =
                    mockStatic(NotificationChannelLabels.class);
            labels.when(() -> NotificationChannelLabels.localizedContext(base))
                    .thenReturn(localized);
            return labels;
        }

        private MockedStatic<NotificationManagerCompat> mockCompat() {
            MockedStatic<NotificationManagerCompat> compatStatic =
                    mockStatic(NotificationManagerCompat.class);
            compatStatic.when(() -> NotificationManagerCompat.from(localized)).thenReturn(compat);
            return compatStatic;
        }
    }
}
