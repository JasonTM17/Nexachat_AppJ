package com.nexachat.call.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import android.content.Intent;
import androidx.lifecycle.LiveData;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallState;
import org.junit.Test;
import org.mockito.MockedStatic;
/** Regression coverage for closed-app incoming call notification lifecycle. */
public final class CallNotificationObserverTest {

    private static CallSession session(CallState state, CallEndReason reason) {
        return new CallSession("call-1", "conv-1", "peer-1", "Binh",
                CallSession.Direction.INCOMING, state, reason, 1_000L, null, false, false,
                CallMediaType.AUDIO, false);
    }

    @Test
    public void pendingIncomingPushShowsNotificationAndDoesNotClearIt() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        CallManager manager = mock(CallManager.class);
        CallSession pending = session(CallState.PENDING_INCOMING, null);
        CallNotificationObserver observer = new CallNotificationObserver(
                context, manager, () -> false);

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            notifications.when(() -> CallNotifications.isIncomingRinging(pending)).thenReturn(true);
            notifications.when(() -> CallNotifications.showIncoming(context, pending, null))
                    .thenReturn(true);

            observer.onCallChanged(pending);

            notifications.verify(() -> CallNotifications.showIncoming(context, pending, null));
            notifications.verify(() -> CallNotifications.clearIncoming(context), never());
            notifications.verify(() -> CallNotifications.showMissed(any(), any()), never());
            verify(context, never()).startActivity(any());
        }
    }

    @Test
    public void rejectedCallNotificationNeverCrashesObserver() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        CallManager manager = mock(CallManager.class);
        CallSession pending = session(CallState.PENDING_INCOMING, null);
        CallNotificationObserver observer = new CallNotificationObserver(
                context, manager, () -> true);

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            notifications.when(() -> CallNotifications.isIncomingRinging(pending)).thenReturn(true);
            notifications.when(() -> CallNotifications.showIncoming(context, pending, null))
                    .thenThrow(new IllegalArgumentException("CallStyle rejected"));
            Intent intent = mock(Intent.class);
            when(intent.addFlags(anyInt())).thenReturn(intent);
            notifications.when(() -> CallNotifications.incomingActivityIntent(
                            eq(context), eq(pending), anyString(), any()))
                    .thenReturn(intent);

            observer.onCallChanged(pending);

            notifications.verify(() -> CallNotifications.showIncoming(context, pending, null));
            verify(context).startActivity(intent);
        }
    }

    @Test
    public void foregroundPendingIncomingStillOpensTheRingingScreen() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        CallManager manager = mock(CallManager.class);
        CallSession pending = session(CallState.PENDING_INCOMING, null);
        CallNotificationObserver observer = new CallNotificationObserver(
                context, manager, () -> true);

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            Intent intent = mock(Intent.class);
            notifications.when(() -> CallNotifications.isIncomingRinging(pending)).thenReturn(true);
            notifications.when(() -> CallNotifications.showIncoming(context, pending, null))
                    .thenReturn(true);
            notifications.when(() -> CallNotifications.incomingActivityIntent(
                            eq(context), eq(pending), anyString(), any()))
                    .thenReturn(intent);
            when(intent.addFlags(anyInt())).thenReturn(intent);
            when(manager.currentIncomingPushData("call-1")).thenReturn(null);

            observer.onCallChanged(pending);

            verify(context).startActivity(intent);
        }
    }

    @Test
    public void missedTerminalSessionClearsRingAndShowsMissedAlert() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        CallManager manager = mock(CallManager.class);
        CallSession missed = session(CallState.ENDED, CallEndReason.MISSED);
        CallNotificationObserver observer = new CallNotificationObserver(
                context, manager, () -> false);

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            notifications.when(() -> CallNotifications.isIncomingRinging(missed)).thenReturn(false);
            notifications.when(() -> CallNotifications.isMissedIncoming(missed)).thenReturn(true);

            observer.onCallChanged(missed);

            notifications.verify(() -> CallNotifications.clearIncoming(context));
            notifications.verify(() -> CallNotifications.showMissed(context, missed));
        }
    }

    @Test
    public void foregroundEntryWithIdleSessionClearsALeftoverRingingNotification() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        @SuppressWarnings("unchecked")
        LiveData<CallSession> live = mock(LiveData.class);
        when(live.getValue()).thenReturn(CallSession.idle());
        CallManager manager = mock(CallManager.class);
        when(manager.session()).thenReturn(live);
        CallNotificationObserver observer = new CallNotificationObserver(
                context, manager, () -> true);

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            notifications.when(() -> CallNotifications.isIncomingRinging(CallSession.idle()))
                    .thenReturn(false);

            observer.onAppForeground();

            notifications.verify(() -> CallNotifications.clearIncoming(context));
            notifications.verify(() -> CallNotifications.showMissed(any(), any()), never());
        }
    }

    @Test
    public void coldStartWithIdleSessionDoesNotWipeExistingIncomingNotification() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        @SuppressWarnings("unchecked")
        LiveData<CallSession> live = mock(LiveData.class);
        when(live.getValue()).thenReturn(CallSession.idle());
        CallManager manager = mock(CallManager.class);
        when(manager.session()).thenReturn(live);
        CallNotificationObserver observer = new CallNotificationObserver(
                context, manager, () -> false);

        try (MockedStatic<CallNotifications> notifications = mockStatic(CallNotifications.class)) {
            notifications.when(() -> CallNotifications.isIncomingRinging(CallSession.idle()))
                    .thenReturn(false);

            observer.start();

            verify(manager).addListener(observer);
            notifications.verify(() -> CallNotifications.clearIncoming(context), never());
            verify(manager, never()).currentIncomingPushData(anyString());
        }
    }
}
