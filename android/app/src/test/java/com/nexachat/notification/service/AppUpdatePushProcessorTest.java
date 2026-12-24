package com.nexachat.notification.service;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import com.nexachat.call.core.CallManager;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.feature.reminder.model.ReminderPushEvents;
import com.nexachat.feature.update.service.AppUpdateCoordinator;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import com.nexachat.notification.policy.ForegroundConversationTracker;
import com.nexachat.notification.policy.NotificationAdmission;
import com.nexachat.notification.policy.NotificationAppVisibility;
public final class AppUpdatePushProcessorTest {

    private AppUpdateCoordinator coordinator;
    private AppUpdateNotifications notifications;
    private FcmMessageProcessor processor;

    @Before
    public void setUp() {
        CallManager callManager = mock(CallManager.class);
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        TokenRefresher tokenRefresher = mock(TokenRefresher.class);
        when(tokenRefresher.sessionSignals()).thenReturn(Flowable.never());
        coordinator = mock(AppUpdateCoordinator.class);
        when(coordinator.onRemoteUpdateAvailable()).thenReturn(Completable.complete());
        notifications = mock(AppUpdateNotifications.class);
        processor = new FcmMessageProcessor(
                callManager,
                context,
                (a, b, c, d, e, f, g, h, i) -> { },
                mock(ReminderPushEvents.class),
                tokenRefresher,
                mock(TokenStore.class),
                new Moshi.Builder().build(),
                mock(NotificationAdmission.class),
                mock(NotificationWorkScheduler.class),
                mock(ForegroundConversationTracker.class),
                new NotificationAppVisibility(),
                mock(StreakNotifications.class),
                null,
                null,
                null,
                coordinator,
                notifications,
                1002099,
                Schedulers.trampoline(),
                () -> 1000L);
    }

    @Test
    public void newerReleaseNotifiesRefreshesAndMarksVersion() {
        when(coordinator.shouldNotifyPush(1002100)).thenReturn(true);
        when(notifications.show(1002100, "1.2.100", false)).thenReturn(true);

        processor.processDataPayloadCompletable(Map.of(
                "type", FcmMessageProcessor.TYPE_APP_UPDATE_AVAILABLE,
                "latestVersionCode", "1002100",
                "latestVersionName", "1.2.100",
                "minSupportedVersionCode", "0")).blockingAwait();

        verify(notifications).show(1002100, "1.2.100", false);
        verify(coordinator).markPushNotified(1002100);
        verify(coordinator).onRemoteUpdateAvailable();
    }

    @Test
    public void requiredReleasePassesRequiredFlagAndDoesNotMarkWhenBlocked() {
        when(coordinator.shouldNotifyPush(1002100)).thenReturn(true);
        when(notifications.show(1002100, "1002100", true)).thenReturn(false);

        processor.processDataPayloadCompletable(Map.of(
                "type", FcmMessageProcessor.TYPE_APP_UPDATE_AVAILABLE,
                "latestVersionCode", "1002100",
                "latestVersionName", "<script>bad</script>",
                "minSupportedVersionCode", "1002100")).blockingAwait();

        verify(notifications).show(1002100, "1002100", true);
        verify(coordinator, never()).markPushNotified(anyInt());
        verify(coordinator).onRemoteUpdateAvailable();
    }

    @Test
    public void ignoresCurrentOrOlderOrMalformedReleases() {
        processor.processDataPayloadCompletable(Map.of(
                "type", FcmMessageProcessor.TYPE_APP_UPDATE_AVAILABLE,
                "latestVersionCode", "1002099",
                "latestVersionName", "1.2.99")).blockingAwait();
        processor.processDataPayloadCompletable(Map.of(
                "type", FcmMessageProcessor.TYPE_APP_UPDATE_AVAILABLE,
                "latestVersionCode", "not-a-number")).blockingAwait();

        verify(notifications, never()).show(anyInt(), anyString(), anyBoolean());
        verify(coordinator, never()).onRemoteUpdateAvailable();
    }
}
