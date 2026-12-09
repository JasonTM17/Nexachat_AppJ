package com.nexachat.call.service;

import android.content.Context;
import android.content.Intent;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ProcessLifecycleOwner;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.core.CallState;
import com.nexachat.call.core.IncomingCallPushData;
import com.nexachat.call.ui.CallNotificationActionRouter;
import com.nexachat.call.ui.CallNotificationFallbackPolicy;
/** Bridges the process-wide call manager to a foreground screen or an incoming call notification. */
public final class CallNotificationObserver implements CallManager.CallListener {
    private final Context appContext;
    private final CallManager callManager;
    private boolean started;
    private String activityFallbackCallId;

    public CallNotificationObserver(Context context, CallManager callManager) {
        appContext = context.getApplicationContext();
        this.callManager = callManager;
    }

    public synchronized void start() {
        if (started) return;
        started = true;
        callManager.addListener(this);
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
        if (session != null && session.getState() == CallState.INCOMING_RINGING) {
            IncomingCallPushData pushData = callManager.currentIncomingPushData(session.getCallId());
            boolean posted = CallNotifications.showIncoming(appContext, session, pushData);
            if (posted) {
                activityFallbackCallId = null;
            }
            if (isAppForeground()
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
    public void onCallError(com.nexachat.call.core.CallError error) { }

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
