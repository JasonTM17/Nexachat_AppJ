package com.nexachat.call.service;

import android.content.Context;
import android.content.Intent;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ProcessLifecycleOwner;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.core.IncomingCallPushData;
import com.nexachat.call.ui.CallNotificationActionRouter;
import com.nexachat.call.ui.CallNotificationFallbackPolicy;
import java.util.function.BooleanSupplier;
/** Bridges the process-wide call manager to a foreground screen or an incoming call notification. */
public final class CallNotificationObserver implements CallManager.CallListener {
    private final Context appContext;
    private final CallManager callManager;
    private final BooleanSupplier foreground;
    private boolean started;
    private String activityFallbackCallId;

    public CallNotificationObserver(Context context, CallManager callManager) {
        this(context, callManager, CallNotificationObserver::isAppForeground);
    }

    @VisibleForTesting
    public CallNotificationObserver(
            Context context,
            CallManager callManager,
            @NonNull BooleanSupplier foreground) {
        appContext = context.getApplicationContext();
        this.callManager = callManager;
        this.foreground = foreground;
    }

    public synchronized CallNotificationObserver start() {
        if (started) return this;
        started = true;
        callManager.addListener(this);
        CallSession current = callManager.session().getValue();
        // Never wipe an incoming-call notification left by a previous process
        // just because a different cold-start entry (e.g. a message push) booted
        // the app. Only an actual live ringing session is rendered on start.
        if (CallNotifications.isIncomingRinging(current)) {
            onCallChanged(current);
        }
        return this;
    }

    /**
     * A real foreground entry reconciles any call notification left by a dead
     * process; push-only cold starts never call this until an activity starts.
     */
    public void onAppForeground() {
        onCallChanged(callManager.session().getValue());
    }

    public synchronized void stop() {
        if (!started) return;
        started = false;
        callManager.removeListener(this);
        CallNotifications.clearIncoming(appContext);
    }

    @Override
    public void onCallChanged(CallSession session) {
        if (CallNotifications.isIncomingRinging(session)) {
            IncomingCallPushData pushData = callManager.currentIncomingPushData(session.getCallId());
            boolean posted = false;
            try {
                posted = CallNotifications.showIncoming(appContext, session, pushData);
            } catch (RuntimeException rejectedByOs) {
                // A rejected call notification must never crash the process; the
                // fallback path still tries to surface the incoming-call activity.
            }
            if (posted) {
                activityFallbackCallId = null;
            }
            if (foreground.getAsBoolean()
                    || CallNotificationFallbackPolicy.shouldAttemptActivityFallback(posted)) {
                openIncomingActivityOnce(session);
            }
        } else {
            activityFallbackCallId = null;
            CallNotifications.clearIncoming(appContext);
            // A ring that died unanswered becomes a persistent missed-call
            // alert with a one-tap Call Back, instead of vanishing silently.
            if (CallNotifications.isMissedIncoming(session)) {
                CallNotifications.showMissed(appContext, session);
            }
        }
    }

    @Override
    public void onCallError(com.nexachat.call.model.CallError error) { }

    private static boolean isAppForeground() {
        return ProcessLifecycleOwner.get().getLifecycle().getCurrentState()
                .isAtLeast(Lifecycle.State.STARTED);
    }

    private void openIncomingActivityOnce(CallSession session) {
        String callId = session.getCallId();
        if (callId != null && callId.equals(activityFallbackCallId)) return;
        activityFallbackCallId = callId;
        Intent intent = CallNotifications.incomingActivityIntent(
                appContext,
                session,
                CallNotificationActionRouter.ACTION_OPEN,
                callManager.currentIncomingPushData(callId))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            appContext.startActivity(intent);
        } catch (RuntimeException ignored) {
            // Android may block background activity launches; notification permission is user-controlled.
        }
    }
}
