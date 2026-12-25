package com.nexachat.call.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;
import android.os.Bundle;
import android.service.notification.StatusBarNotification;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.Person;
import androidx.navigation.NavDeepLinkBuilder;
import com.nexachat.MainActivity;
import com.nexachat.R;
import com.nexachat.call.CallLauncher;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallState;
import com.nexachat.call.core.IncomingCallPushData;
import com.nexachat.call.ui.CallActivity;
import com.nexachat.call.ui.CallNotificationActionRouter;
import com.nexachat.call.ui.CallNotificationPrivacyPolicy;
import com.nexachat.call.ui.IncomingCallIntentCodec;
import com.nexachat.call.ui.IncomingCallActivity;
import com.nexachat.core.common.AppLocaleManager;
/** Builds incoming and ongoing call notifications on the user-visible calls channel. */
public final class CallNotifications {
    public static final String CHANNEL_ID = "calls";
    public static final String ONGOING_CHANNEL_ID = "ongoing_calls";
    public static final String MISSED_CHANNEL_ID = "missed_calls";
    public static final int INCOMING_NOTIFICATION_ID = 4701;
    public static final int ONGOING_NOTIFICATION_ID = 4702;
    public static final int MISSED_NOTIFICATION_ID = 4703;
    /** Marks the launch that came from the missed-call alert's Call Back action. */
    public static final String EXTRA_FROM_MISSED_CALLBACK = "com.nexachat.call.FROM_MISSED_CALLBACK";
    /** Identity persisted on the posted notification so a fresh process can tell whose ring it is. */
    static final String EXTRA_INCOMING_CALL_ID = "com.nexachat.call.INCOMING_CALL_ID";

    private static final long[] VIBRATION_PATTERN = {0L, 700L, 500L, 700L, 1800L};

    /** Call id behind the shared incoming notification, so stale actions cannot clear a newer ring. */
    private static volatile String postedIncomingCallId;

    private CallNotifications() { }

    public static boolean showIncoming(Context context, CallSession session) {
        return showIncoming(context, session, null);
    }

    /**
     * Posts the incoming-call notification even while the app is in the foreground. Used when
     * the ringing activity bails out through a gate and would otherwise leave no visible UI;
     * the normal foreground suppression in {@code CallNotificationObserver} is unchanged.
     */
    public static boolean showIncomingFromGate(
            Context context,
            CallSession session,
            @Nullable IncomingCallPushData pushData) {
        return showIncoming(context, session, pushData);
    }

    public static boolean showIncoming(
            Context context,
            CallSession session,
            @Nullable IncomingCallPushData pushData) {
        if (context == null || !isIncomingRinging(session)) {
            return false;
        }
        Context appContext = localizedAppContext(context);
        if (pushData != null && (!pushData.matches(session)
                || !pushData.isValidAt(System.currentTimeMillis()))) {
            clearIncoming(appContext);
            return false;
        }
        ensureChannel(appContext);
        if (!canPost(appContext, CHANNEL_ID)) return false;
        // The FCM processor and the process-wide observer both request the
        // incoming notification for a push-woken call; re-posting the same
        // notification would re-alert/re-launch it, so keep the first post.
        if (shouldSkipDuplicateIncoming(postedIncomingCallId, session.getCallId())) {
            return true;
        }
        Intent openIntent = incomingActivityIntent(
                appContext, session, CallNotificationActionRouter.ACTION_OPEN, pushData);
        Intent acceptIntent = incomingActivityIntent(
                appContext, session, CallNotificationActionRouter.ACTION_ACCEPT, pushData);
        PendingIntent open = PendingIntent.getActivity(
                appContext, requestCode(session, CallNotificationActionRouter.ACTION_OPEN), openIntent,
                pendingIntentFlags());
        PendingIntent accept = PendingIntent.getActivity(
                appContext, requestCode(session, CallNotificationActionRouter.ACTION_ACCEPT), acceptIntent,
                pendingIntentFlags());
        PendingIntent decline = PendingIntent.getService(
                appContext, requestCode(session, CallNotificationActionRouter.ACTION_DECLINE),
                serviceIntent(appContext, CallNotificationActionRouter.ACTION_DECLINE, session, pushData),
                pendingIntentFlags());

        boolean canUseFullScreen = true;
        if (Build.VERSION.SDK_INT >= 34) {
            NotificationManager nm = (NotificationManager) appContext.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                canUseFullScreen = nm.canUseFullScreenIntent();
            }
        }

        String peerName = displayName(appContext, session);
        boolean isVideo = session.getMediaType() == CallMediaType.VIDEO;
        CallNotificationPrivacyPolicy.Content copy = CallNotificationPrivacyPolicy.incoming(
                peerName, appContext.getString(
                        isVideo
                                ? R.string.call_notification_incoming_video
                                : R.string.call_notification_incoming));
        Person callerPerson = new Person.Builder()
                .setKey(session.getPeerUserId() != null ? session.getPeerUserId() : "caller")
                .setName(copy.getPrivateTitle())
                .setImportant(true)
                .build();
        long timeoutMs = incomingTimeoutMs(pushData, System.currentTimeMillis());
        boolean useCallStyle = useCallStyle(Build.VERSION.SDK_INT, canUseFullScreen);
        Notification notification = buildIncomingNotification(
                appContext, session, copy, callerPerson, open, accept, decline,
                canUseFullScreen, useCallStyle, isVideo, timeoutMs);
        // Keep ringing like the system dialer when full-screen intent is suppressed.
        notification.flags |= Notification.FLAG_INSISTENT;
        boolean posted = notifySafely(appContext, INCOMING_NOTIFICATION_ID, notification);
        if (!posted && useCallStyle) {
            // Android 14+ can reject CallStyle when full-screen access was revoked
            // between the capability check and notify(); fall back to a plain
            // high-priority call notification with Accept/Decline actions.
            Notification fallback = buildIncomingNotification(
                    appContext, session, copy, callerPerson, open, accept, decline,
                    canUseFullScreen, false, isVideo, timeoutMs);
            fallback.flags |= Notification.FLAG_INSISTENT;
            posted = notifySafely(appContext, INCOMING_NOTIFICATION_ID, fallback);
        }
        if (posted) {
            postedIncomingCallId = session.getCallId();
        }
        return posted;
    }

    /** Android 14+ rejects CallStyle unless a full-screen intent is attached or FGS/UIJ backed. */
    static boolean useCallStyle(int sdkInt, boolean canUseFullScreen) {
        return sdkInt < 34 || canUseFullScreen;
    }

    private static Notification buildIncomingNotification(
            Context appContext,
            CallSession session,
            CallNotificationPrivacyPolicy.Content copy,
            Person callerPerson,
            PendingIntent open,
            PendingIntent accept,
            PendingIntent decline,
            boolean canUseFullScreen,
            boolean useCallStyle,
            boolean isVideo,
            long timeoutMs) {
        NotificationCompat.Builder builder = new NotificationCompat.Builder(appContext, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(copy.getPrivateTitle())
                .setContentText(copy.getPrivateText())
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion(appContext, CHANNEL_ID, copy))
                .setOngoing(true)
                .setAutoCancel(false)
                .setTimeoutAfter(timeoutMs)
                .setContentIntent(open);
        if (useCallStyle) {
            builder.setStyle(NotificationCompat.CallStyle.forIncomingCall(
                            callerPerson, decline, accept)
                    .setIsVideo(isVideo));
        } else {
            builder.addAction(android.R.drawable.sym_action_call,
                            appContext.getString(R.string.call_accept), accept)
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                            appContext.getString(R.string.call_decline), decline);
        }
        if (canUseFullScreen) {
            builder.setFullScreenIntent(open, true);
        }
        Bundle extras = new Bundle();
        extras.putString(EXTRA_INCOMING_CALL_ID, session.getCallId());
        builder.addExtras(extras);
        return builder.build();
    }

    /** Remaining server ring window for a push invite, clamped to a sane notification timeout. */
    static long incomingTimeoutMs(@Nullable IncomingCallPushData pushData, long nowMs) {
        if (pushData == null) {
            return 45_000L;
        }
        long remaining = pushData.getRingExpiresAtMs() - nowMs;
        return Math.max(5_000L, Math.min(60_000L, remaining));
    }

    /**
     * Resolves the same service {@link PendingIntent} record the incoming-call
     * notification wires to its Decline action (identical request code and
     * intent), so a caller can fire the real decline path — {@link
     * CallForegroundService} handles {@code ACTION_DECLINE} the same way it
     * would after the user's tap. Service pending intents are exempt from
     * background-activity-launch restrictions; the activity content intent is
     * not, which is why this accessor exists only for the decline action.
     */
    public static PendingIntent incomingDeclinePendingIntent(
            Context context, CallSession session, @Nullable IncomingCallPushData pushData) {
        Context appContext = context.getApplicationContext();
        return PendingIntent.getService(
                appContext, requestCode(session, CallNotificationActionRouter.ACTION_DECLINE),
                serviceIntent(appContext, CallNotificationActionRouter.ACTION_DECLINE, session, pushData),
                pendingIntentFlags());
    }

    public static void clearIncoming(Context context) {
        if (context == null) return;
        postedIncomingCallId = null;
        NotificationManagerCompat.from(context.getApplicationContext())
                .cancel(INCOMING_NOTIFICATION_ID);
    }

    /**
     * Clears the shared incoming notification only while it still belongs to the
     * identified call. A stale decline for a retired call must not cancel a ring
     * that a newer push has already posted.
     */
    public static boolean clearIncomingIfBelongsTo(Context context, @Nullable String callId) {
        if (context == null) return false;
        String activeCallId = postedIncomingCallId == null ? activeIncomingCallId(context) : null;
        if (!shouldClearIncoming(postedIncomingCallId, activeCallId, callId)) {
            return false;
        }
        clearIncoming(context);
        return true;
    }

    static boolean shouldClearIncoming(@Nullable String postedCallId, @Nullable String requestedCallId) {
        return postedCallId == null || requestedCallId == null
                || postedCallId.equals(requestedCallId);
    }

    /** Tracks the in-process ring id with the on-notification identity restored after process death. */
    static boolean shouldClearIncoming(
            @Nullable String trackedCallId,
            @Nullable String activeNotificationCallId,
            @Nullable String requestedCallId) {
        String ownerCallId = trackedCallId != null ? trackedCallId : activeNotificationCallId;
        return shouldClearIncoming(ownerCallId, requestedCallId);
    }

    /** Resolves the call id persisted on an active incoming notification after process death. */
    @Nullable
    private static String activeIncomingCallId(Context context) {
        try {
            Context appContext = context.getApplicationContext();
            NotificationManager manager = (appContext == null ? context : appContext)
                    .getSystemService(NotificationManager.class);
            if (manager == null) return null;
            StatusBarNotification[] active = manager.getActiveNotifications();
            if (active == null) return null;
            for (StatusBarNotification statusBarNotification : active) {
                if (statusBarNotification == null
                        || statusBarNotification.getId() != INCOMING_NOTIFICATION_ID) {
                    continue;
                }
                Notification posted = statusBarNotification.getNotification();
                if (posted == null || posted.extras == null) continue;
                String callId = posted.extras.getString(EXTRA_INCOMING_CALL_ID);
                if (callId != null && !callId.isBlank()) return callId;
            }
        } catch (RuntimeException ignored) {
            // Missing notification side channel: fall back to the legacy clear behavior.
        }
        return null;
    }

    /** True while an incoming direct call is still waiting to be answered. */
    public static boolean isIncomingRinging(@Nullable CallSession session) {
        return session != null
                && (session.getState() == CallState.INCOMING_RINGING
                || session.getState() == CallState.PENDING_INCOMING);
    }

    /** Avoids re-posting/re-alerting the same active incoming call notification. */
    static boolean shouldSkipDuplicateIncoming(@Nullable String postedCallId, @Nullable String callId) {
        return postedCallId != null && postedCallId.equals(callId);
    }

    /** Whether the session is the terminal state of an incoming call nobody answered. */
    public static boolean isMissedIncoming(@Nullable CallSession session) {
        return session != null
                && session.getState() == CallState.ENDED
                && session.getDirection() == CallSession.Direction.INCOMING
                && session.getEndReason() == CallEndReason.MISSED;
    }

    /**
     * Posts the persistent missed-call alert after an incoming call ends
     * unanswered. Tapping the notification - or its Call Back action - opens
     * the call screen as a fresh outgoing call to the same peer via the
     * {@link CallLauncher} extras contract, so the standard launch policy and
     * its permission handling apply unchanged.
     */
    public static boolean showMissed(Context context, CallSession session) {
        if (context == null
                || !isMissedIncoming(session)
                || session.getConversationId() == null
                || session.getPeerUserId() == null) {
            return false;
        }
        Context appContext = localizedAppContext(context);
        ensureMissedChannel(appContext);
        if (!canPost(appContext, MISSED_CHANNEL_ID)) return false;
        boolean video = session.getMediaType() == CallMediaType.VIDEO;
        String missedText = appContext.getString(video
                ? R.string.call_log_video_missed : R.string.call_log_missed);
        CallNotificationPrivacyPolicy.Content copy =
                CallNotificationPrivacyPolicy.missed(displayName(appContext, session), missedText);
        int missedId = missedNotificationId(session.getConversationId());
        Intent callbackIntent = new Intent(appContext, CallActivity.class)
                .putExtra(CallLauncher.EXTRA_CONVERSATION_ID, session.getConversationId())
                .putExtra(CallLauncher.EXTRA_PEER_USER_ID, session.getPeerUserId())
                .putExtra(CallLauncher.EXTRA_PEER_NAME, session.getPeerDisplayName())
                .putExtra(CallLauncher.EXTRA_MEDIA_TYPE, session.getMediaType().name())
                .putExtra(EXTRA_FROM_MISSED_CALLBACK, true);
        PendingIntent callBack = PendingIntent.getActivity(
                appContext, missedId, callbackIntent, pendingIntentFlags());
        Bundle navArgs = new Bundle();
        navArgs.putString("conversationId", session.getConversationId());
        PendingIntent openConversation = new NavDeepLinkBuilder(appContext)
                .setComponentName(MainActivity.class)
                .setGraph(R.navigation.nav_main)
                .setDestination(R.id.chatFragment)
                .setArguments(navArgs)
                .createPendingIntent();
        NotificationCompat.Builder builder =
                new NotificationCompat.Builder(appContext, MISSED_CHANNEL_ID)
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle(copy.getPrivateTitle())
                        .setContentText(copy.getPrivateText())
                        .setCategory(NotificationCompat.CATEGORY_CALL)
                        .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                        .setPublicVersion(publicVersion(appContext, MISSED_CHANNEL_ID, copy))
                        .setWhen(session.getStartedAtMs())
                        .setShowWhen(true)
                        // The alert stays in the tray until the user calls back,
                        // opens the chat, or dismisses it; a re-post for the same
                        // call must not re-sound.
                        .setOnlyAlertOnce(true)
                        .setAutoCancel(true)
                        .setContentIntent(openConversation)
                        .addAction(android.R.drawable.sym_action_call,
                                appContext.getString(R.string.call_notification_callback), callBack);
        return notifySafely(appContext, missedId, builder.build());
    }

    /** Stable per-conversation missed-call notification ID so distinct callers never overwrite each other. */
    public static int missedNotificationId(@Nullable String conversationId) {
        if (conversationId == null || conversationId.isBlank()) {
            return MISSED_NOTIFICATION_ID;
        }
        return MISSED_NOTIFICATION_ID + Math.abs(conversationId.hashCode() % 1000);
    }

    /** Clears all missed-call alerts on the device (used when accepting or placing a callback). */
    public static void clearMissed(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        NotificationManagerCompat.from(app).cancel(MISSED_NOTIFICATION_ID);
        cancelMissedChannel(app);
    }

    /**
     * Session end (logout, account switch, reauthentication): every missed-call
     * alert of the closing account is dismissed so the next account never
     * inherits them. Resilient to a missing notification side channel.
     */
    public static void clearMissedForSessionEnd(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        cancelMissedChannel(app);
        try {
            NotificationManagerCompat.from(app).cancel(MISSED_NOTIFICATION_ID);
        } catch (RuntimeException sideChannelUnavailable) {
            // The channel scan above already removed every visible alert.
        }
    }

    /** Cancels every currently posted alert of the missed-call channel. */
    private static void cancelMissedChannel(Context app) {
        NotificationManager manager = app.getSystemService(NotificationManager.class);
        if (manager == null) return;
        try {
            StatusBarNotification[] alerts = manager.getActiveNotifications();
            if (alerts == null) return;
            for (StatusBarNotification alert : alerts) {
                if (MISSED_CHANNEL_ID.equals(alert.getNotification().getChannelId())) {
                    manager.cancel(alert.getTag(), alert.getId());
                }
            }
        } catch (SecurityException ignored) {
            // Permission unavailable — no-op.
        }
    }

    /** Clears the missed-call alert for one specific conversation when that chat opens. */
    public static void clearMissed(Context context, @Nullable String conversationId) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        NotificationManagerCompat compat = NotificationManagerCompat.from(app);
        compat.cancel(missedNotificationId(conversationId));
        compat.cancel(MISSED_NOTIFICATION_ID);
    }

    public static android.app.Notification buildOngoing(Context context, CallSession session) {
        Context appContext = localizedAppContext(context);
        ensureOngoingChannel(appContext);
        String peerName = session == null ? appContext.getString(R.string.call_peer_fallback)
                : displayName(appContext, session);
        String status = statusFor(appContext, session);
        boolean video = session != null
                && session.getMediaType() == CallMediaType.VIDEO;
        CallNotificationPrivacyPolicy.Content copy = CallNotificationPrivacyPolicy.ongoing(
                peerName, status, appContext.getString(
                        video ? R.string.call_notification_ongoing_video
                                : R.string.call_notification_ongoing));
        Intent openIntent = new Intent(appContext, CallActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(CallLauncher.EXTRA_CONVERSATION_ID,
                        session == null ? null : session.getConversationId())
                .putExtra(CallLauncher.EXTRA_PEER_USER_ID,
                        session == null ? null : session.getPeerUserId())
                .putExtra(CallLauncher.EXTRA_PEER_NAME,
                        session == null ? peerName : session.getPeerDisplayName())
                .putExtra(CallLauncher.EXTRA_PEER_PHONE, (String) null)
                .putExtra(com.nexachat.call.ui.IncomingCallActivity.EXTRA_CALL_ID, callId(session))
                .setAction(CallNotificationActionRouter.ACTION_OPEN);
        PendingIntent open = PendingIntent.getActivity(
                appContext, ONGOING_NOTIFICATION_ID, openIntent, pendingIntentFlags());
        String callId = session == null ? null : session.getCallId();
        PendingIntent hangUp = PendingIntent.getService(
                appContext, requestCode(session, CallNotificationActionRouter.ACTION_HANG_UP),
                serviceIntent(appContext, CallNotificationActionRouter.ACTION_HANG_UP, callId),
                pendingIntentFlags());
        return new NotificationCompat.Builder(appContext, ONGOING_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(copy.getPrivateTitle())
                .setContentText(copy.getPrivateText())
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion(appContext, ONGOING_CHANNEL_ID, copy))
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                        appContext.getString(R.string.call_notification_hang_up), hangUp)
                .build();
    }

    public static void showOngoing(Context context, CallSession session) {
        if (context == null) return;
        notifySafely(localizedAppContext(context), ONGOING_NOTIFICATION_ID,
                buildOngoing(context, session));
    }

    public static void clearOngoing(Context context) {
        if (context == null) return;
        NotificationManagerCompat.from(context.getApplicationContext())
                .cancel(ONGOING_NOTIFICATION_ID);
    }

    public static Intent incomingActivityIntent(Context context, CallSession session, String action) {
        return incomingActivityIntent(context, session, action, null);
    }

    public static Intent incomingActivityIntent(
            Context context,
            CallSession session,
            String action,
            @Nullable IncomingCallPushData pushData) {
        Intent intent = new Intent(context, IncomingCallActivity.class)
                .setAction(action)
                .putExtra(IncomingCallActivity.EXTRA_CALL_ID, session.getCallId());
        if (pushData != null && pushData.matches(session)) {
            IncomingCallIntentCodec.putPushData(intent, pushData);
        }
        return intent;
    }

    private static Intent serviceIntent(
            Context context,
            String action,
            CallSession session,
            @Nullable IncomingCallPushData pushData) {
        Intent intent = serviceIntent(context, action, session.getCallId());
        if (pushData != null && pushData.matches(session)) {
            IncomingCallIntentCodec.putPushData(intent, pushData);
        }
        return intent;
    }

    private static Intent serviceIntent(Context context, String action, String callId) {
        return new Intent(context, CallForegroundService.class)
                .setAction(action)
                .putExtra(IncomingCallActivity.EXTRA_CALL_ID, callId);
    }

    private static int requestCode(CallSession session, String action) {
        int callCode = session == null || session.getCallId() == null ? 0 : session.getCallId().hashCode();
        return 31 * callCode + action.hashCode();
    }

    private static int pendingIntentFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
    }

    private static void ensureChannel(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, context.getString(R.string.call_notification_channel),
                NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription(context.getString(R.string.call_notification_incoming));
        channel.enableVibration(true);
        channel.setVibrationPattern(VIBRATION_PATTERN);
        channel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PRIVATE);
        AudioAttributes audioAttributes = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
        channel.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), audioAttributes);
        manager.createNotificationChannel(channel);
    }

    private static void ensureOngoingChannel(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(
                ONGOING_CHANNEL_ID, context.getString(R.string.call_notification_ongoing_channel),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(context.getString(R.string.call_notification_ongoing));
        channel.enableVibration(false);
        channel.setSound(null, null);
        channel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PRIVATE);
        manager.createNotificationChannel(channel);
    }

    private static void ensureMissedChannel(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        NotificationChannel channel = new NotificationChannel(
                MISSED_CHANNEL_ID, context.getString(R.string.call_notification_missed_channel),
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription(context.getString(R.string.call_notification_missed_channel));
        channel.enableVibration(false);
        channel.setSound(null, null);
        channel.setLockscreenVisibility(android.app.Notification.VISIBILITY_PRIVATE);
        manager.createNotificationChannel(channel);
    }

    private static Context localizedAppContext(Context context) {
        return AppLocaleManager.wrapContext(context.getApplicationContext());
    }

    private static String displayName(Context context, CallSession session) {
        String name = session.getPeerDisplayName();
        return name == null || name.trim().isEmpty()
                ? context.getString(R.string.call_peer_fallback) : name;
    }

    private static String statusFor(Context context, CallSession session) {
        if (session == null) return context.getString(R.string.call_notification_ongoing);
        boolean video = session.getMediaType() == CallMediaType.VIDEO;
        switch (session.getState()) {
            case OUTGOING_RINGING: return context.getString(video
                    ? R.string.call_state_calling_video : R.string.call_state_calling);
            case CONNECTING: return context.getString(R.string.call_state_connecting);
            case ACTIVE: return context.getString(video
                    ? R.string.call_state_connected_video
                    : R.string.call_state_connected);
            default: return context.getString(video
                    ? R.string.call_notification_ongoing_video
                    : R.string.call_notification_ongoing);
        }
    }

    private static android.app.Notification publicVersion(
            Context context,
            String channelId,
            CallNotificationPrivacyPolicy.Content copy) {
        return new NotificationCompat.Builder(context, channelId)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(copy.getPublicTitle())
                .setContentText(copy.getPublicText())
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .build();
    }

    private static boolean canPost(Context context, String channelId) {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false;
        NotificationManager manager = (NotificationManager)
                context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return false;
        NotificationChannel channel = manager.getNotificationChannel(channelId);
        return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    private static String callId(CallSession session) {
        return session == null ? null : session.getCallId();
    }

    private static boolean notifySafely(Context context, int id, android.app.Notification notification) {
        try {
            NotificationManagerCompat.from(context).notify(id, notification);
            return true;
        } catch (SecurityException | IllegalArgumentException ignored) {
            // Android 13+ may suppress notifications until permission is granted;
            // Android 14+ rejects CallStyle without full-screen/FGS backing.
            return false;
        }
    }
}
