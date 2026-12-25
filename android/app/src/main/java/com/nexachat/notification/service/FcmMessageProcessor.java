package com.nexachat.notification.service;

import android.content.Context;
import android.content.Intent;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.BuildConfig;
import com.nexachat.call.model.CallEndReason;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallState;
import com.nexachat.call.core.IncomingCallPushData;
import com.nexachat.call.service.CallNotifications;
import com.nexachat.call.ui.CallNotificationActionRouter;
import com.nexachat.call.ui.IncomingCallIntentCodec;
import com.nexachat.call.ui.IncomingCallActivity;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.data.support.TimeAndJwt;
import com.nexachat.feature.groupcall.model.GroupCallAlertLedger;
import com.nexachat.feature.groupcall.service.GroupCallNotifications;
import com.nexachat.feature.groupcall.model.GroupCallEvents;
import com.nexachat.feature.reminder.model.ReminderPushEvents;
import com.nexachat.feature.update.service.AppUpdateCoordinator;
import com.squareup.moshi.Moshi;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Scheduler;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import java.util.Map.Entry;
import java.util.Map;
import javax.inject.Inject;
import javax.inject.Singleton;
import com.nexachat.notification.policy.ForegroundConversationTracker;
import com.nexachat.notification.policy.NotificationAdmission;
import com.nexachat.notification.policy.NotificationAppVisibility;
import com.nexachat.notification.policy.NotificationWorkRequest;
import com.nexachat.notification.policy.SocialActivityAlertPolicy;
/**
 * Decoupled push notification processor handling lightweight (&lt;500B) notification pointers.
 * Pure Java logic separate from Google Play Services FirebaseMessagingService for unit testing.
 */
@Singleton
public final class FcmMessageProcessor {

    private static final int MAX_PAYLOAD_BYTES = 512;
    private static final Logger LOGGER = Logger.getLogger("NexaChatFcm");
    /**
     * A reminder title alone may be 200 Vietnamese characters (up to 600 UTF-8
     * bytes), so the pointer-sized 512-byte guard would drop valid reminders.
     * The FCM data limit is 4 KiB; 2 KiB leaves headroom without accepting
     * arbitrary content.
     */
    private static final int MAX_REMINDER_PAYLOAD_BYTES = 2048;
    public static final String TYPE_CALL_INVITE = "CALL_INVITE";
    public static final String TYPE_CALL_ENDED = "CALL_ENDED";
    public static final String TYPE_CALL_CANCELLED = "CALL_CANCELLED";
    public static final String TYPE_NEW_MESSAGE = "NEW_MESSAGE";
    private static final long INLINE_MESSAGE_TIMEOUT_SECONDS = 6L;
    public static final String TYPE_REMINDER = "REMINDER";
    public static final String TYPE_STREAK_REMINDER = "STREAK_REMINDER";
    public static final String TYPE_SOCIAL_ACTIVITY = "SOCIAL_ACTIVITY";
    public static final String TYPE_GROUP_CALL_STARTED = "GROUP_CALL_STARTED";
    public static final String TYPE_GROUP_CALL_ENDED = "GROUP_CALL_ENDED";
    public static final String TYPE_APP_UPDATE_AVAILABLE = "APP_UPDATE_AVAILABLE";
    public static final String TYPE_ADMIN_TEST_PUSH = "ADMIN_TEST_PUSH";
    private static final int MAX_VERSION_NAME_LENGTH = 32;

    @FunctionalInterface
    public interface IncomingCallLauncher {
        void launch(
                String callId,
                String conversationId,
                String callerId,
                String callerName,
                long serverTs,
                String recipientId,
                long ringExpiresAtMs,
                long sessionEpoch,
                CallMediaType callType);
    }

    private final CallManager callManager;
    private final Context context;
    private final IncomingCallLauncher callLauncher;
    private final ReminderPushEvents reminderPushEvents;
    private final TokenRefresher tokenRefresher;
    private final TokenStore tokenStore;
    private final Moshi moshi;
    private final NotificationAdmission notificationAdmission;
    private final NotificationWorkScheduler notificationWorkScheduler;
    private final ForegroundConversationTracker foregroundConversationTracker;
    private final NotificationAppVisibility appVisibility;
    private final StreakNotifications streakNotifications;
    @Nullable private final SocialActivityNotifications socialActivityNotifications;
    @Nullable private final GroupCallEvents groupCallEvents;
    @Nullable private final GroupCallAlertLedger groupCallAlertLedger;
    @Nullable private final AppUpdateCoordinator appUpdateCoordinator;
    @Nullable private final AppUpdateNotifications appUpdateNotifications;
    @Nullable private final NotificationWorkExecutor notificationWorkExecutor;
    private final int currentVersionCode;
    private final Scheduler ioScheduler;
    private final LongSupplier clock;
    private final CompositeDisposable subscriptions = new CompositeDisposable();

    @Inject
    public FcmMessageProcessor(
            @NonNull CallManager callManager,
            @NonNull @ApplicationContext Context context,
            @NonNull ReminderPushEvents reminderPushEvents,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @NonNull NotificationAdmission notificationAdmission,
            @NonNull NotificationWorkScheduler notificationWorkScheduler,
            @NonNull ForegroundConversationTracker foregroundConversationTracker,
            @NonNull NotificationAppVisibility appVisibility,
            @NonNull StreakNotifications streakNotifications,
            @NonNull SocialActivityNotifications socialActivityNotifications,
            @NonNull GroupCallEvents groupCallEvents,
            @NonNull GroupCallAlertLedger groupCallAlertLedger,
            @NonNull AppUpdateCoordinator appUpdateCoordinator,
            @NonNull AppUpdateNotifications appUpdateNotifications,
            @NonNull NotificationWorkExecutor notificationWorkExecutor) {
        this(callManager, context, defaultLauncher(context), reminderPushEvents,
                tokenRefresher, tokenStore, moshi, notificationAdmission,
                notificationWorkScheduler, foregroundConversationTracker, appVisibility,
                streakNotifications, socialActivityNotifications, groupCallEvents,
                groupCallAlertLedger, appUpdateCoordinator, appUpdateNotifications,
                notificationWorkExecutor, BuildConfig.VERSION_CODE, Schedulers.io(),
                System::currentTimeMillis);
    }

    @VisibleForTesting
    public FcmMessageProcessor(
            @NonNull CallManager callManager,
            @NonNull Context context,
            @NonNull IncomingCallLauncher callLauncher,
            @NonNull ReminderPushEvents reminderPushEvents,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @NonNull NotificationAdmission notificationAdmission,
            @NonNull NotificationWorkScheduler notificationWorkScheduler,
            @NonNull ForegroundConversationTracker foregroundConversationTracker,
            @NonNull StreakNotifications streakNotifications,
            @NonNull Scheduler ioScheduler,
            @NonNull LongSupplier clock) {
        this(callManager, context, callLauncher, reminderPushEvents, tokenRefresher, tokenStore,
                moshi, notificationAdmission, notificationWorkScheduler, foregroundConversationTracker,
                new NotificationAppVisibility(), streakNotifications, null, null, null,
                ioScheduler, clock);
    }

    public FcmMessageProcessor(
            @NonNull CallManager callManager,
            @NonNull Context context,
            @NonNull IncomingCallLauncher callLauncher,
            @NonNull ReminderPushEvents reminderPushEvents,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @NonNull NotificationAdmission notificationAdmission,
            @NonNull NotificationWorkScheduler notificationWorkScheduler,
            @NonNull ForegroundConversationTracker foregroundConversationTracker,
            @NonNull NotificationAppVisibility appVisibility,
            @NonNull StreakNotifications streakNotifications,
            @Nullable SocialActivityNotifications socialActivityNotifications,
            @NonNull Scheduler ioScheduler,
            @NonNull LongSupplier clock) {
        this(callManager, context, callLauncher, reminderPushEvents, tokenRefresher, tokenStore,
                moshi, notificationAdmission, notificationWorkScheduler, foregroundConversationTracker,
                appVisibility, streakNotifications, socialActivityNotifications, null, null,
                ioScheduler, clock);
    }

    public FcmMessageProcessor(
            @NonNull CallManager callManager,
            @NonNull Context context,
            @NonNull IncomingCallLauncher callLauncher,
            @NonNull ReminderPushEvents reminderPushEvents,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @NonNull NotificationAdmission notificationAdmission,
            @NonNull NotificationWorkScheduler notificationWorkScheduler,
            @NonNull ForegroundConversationTracker foregroundConversationTracker,
            @NonNull NotificationAppVisibility appVisibility,
            @NonNull StreakNotifications streakNotifications,
            @Nullable SocialActivityNotifications socialActivityNotifications,
            @Nullable GroupCallEvents groupCallEvents,
            @Nullable GroupCallAlertLedger groupCallAlertLedger,
            @NonNull Scheduler ioScheduler,
            @NonNull LongSupplier clock) {
        this(callManager, context, callLauncher, reminderPushEvents, tokenRefresher, tokenStore,
                moshi, notificationAdmission, notificationWorkScheduler, foregroundConversationTracker,
                appVisibility, streakNotifications, socialActivityNotifications, groupCallEvents,
                groupCallAlertLedger, null, null, null, BuildConfig.VERSION_CODE, ioScheduler, clock);
    }

    FcmMessageProcessor(
            @NonNull CallManager callManager,
            @NonNull Context context,
            @NonNull IncomingCallLauncher callLauncher,
            @NonNull ReminderPushEvents reminderPushEvents,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @NonNull NotificationAdmission notificationAdmission,
            @NonNull NotificationWorkScheduler notificationWorkScheduler,
            @NonNull ForegroundConversationTracker foregroundConversationTracker,
            @NonNull NotificationAppVisibility appVisibility,
            @NonNull StreakNotifications streakNotifications,
            @Nullable SocialActivityNotifications socialActivityNotifications,
            @Nullable GroupCallEvents groupCallEvents,
            @Nullable GroupCallAlertLedger groupCallAlertLedger,
            @Nullable AppUpdateCoordinator appUpdateCoordinator,
            @Nullable AppUpdateNotifications appUpdateNotifications,
            int currentVersionCode,
            @NonNull Scheduler ioScheduler,
            @NonNull LongSupplier clock) {
        this(callManager, context, callLauncher, reminderPushEvents, tokenRefresher, tokenStore,
                moshi, notificationAdmission, notificationWorkScheduler, foregroundConversationTracker,
                appVisibility, streakNotifications, socialActivityNotifications, groupCallEvents,
                groupCallAlertLedger, appUpdateCoordinator, appUpdateNotifications, null,
                currentVersionCode, ioScheduler, clock);
    }

    FcmMessageProcessor(
            @NonNull CallManager callManager,
            @NonNull Context context,
            @NonNull IncomingCallLauncher callLauncher,
            @NonNull ReminderPushEvents reminderPushEvents,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull TokenStore tokenStore,
            @NonNull Moshi moshi,
            @NonNull NotificationAdmission notificationAdmission,
            @NonNull NotificationWorkScheduler notificationWorkScheduler,
            @NonNull ForegroundConversationTracker foregroundConversationTracker,
            @NonNull NotificationAppVisibility appVisibility,
            @NonNull StreakNotifications streakNotifications,
            @Nullable SocialActivityNotifications socialActivityNotifications,
            @Nullable GroupCallEvents groupCallEvents,
            @Nullable GroupCallAlertLedger groupCallAlertLedger,
            @Nullable AppUpdateCoordinator appUpdateCoordinator,
            @Nullable AppUpdateNotifications appUpdateNotifications,
            @Nullable NotificationWorkExecutor notificationWorkExecutor,
            int currentVersionCode,
            @NonNull Scheduler ioScheduler,
            @NonNull LongSupplier clock) {
        this.callManager = callManager;
        this.context = context.getApplicationContext();
        this.callLauncher = callLauncher;
        this.reminderPushEvents = reminderPushEvents;
        this.tokenRefresher = tokenRefresher;
        this.tokenStore = tokenStore;
        this.moshi = moshi;
        this.notificationAdmission = notificationAdmission;
        this.notificationWorkScheduler = notificationWorkScheduler;
        this.foregroundConversationTracker = foregroundConversationTracker;
        this.appVisibility = appVisibility;
        this.streakNotifications = streakNotifications;
        this.socialActivityNotifications = socialActivityNotifications;
        this.groupCallEvents = groupCallEvents;
        this.groupCallAlertLedger = groupCallAlertLedger;
        this.appUpdateCoordinator = appUpdateCoordinator;
        this.appUpdateNotifications = appUpdateNotifications;
        this.notificationWorkExecutor = notificationWorkExecutor;
        this.currentVersionCode = currentVersionCode;
        this.ioScheduler = ioScheduler;
        this.clock = clock;
        subscriptions.add(this.tokenRefresher.sessionSignals().subscribe(signal -> {
            if (signal instanceof TokenRefresher.SessionSignal.EpochChanged
                    || signal instanceof TokenRefresher.SessionSignal.AdmissionChanged) {
                if (signal instanceof TokenRefresher.SessionSignal.AdmissionChanged changed
                        && !changed.admitted()) {
                    CallNotifications.clearIncoming(this.context);
                }
                this.callManager.onSessionStateChanged();
            }
        }, ignored -> { }));
    }

    private static IncomingCallLauncher defaultLauncher(Context appContext) {
        return (callId, conversationId, callerId, callerName, serverTs,
                recipientId, ringExpiresAtMs, sessionEpoch, callType) -> {
            try {
                IncomingCallPushData pushData = new IncomingCallPushData(
                        callId,
                        conversationId,
                        callerId,
                        callerName,
                        serverTs,
                        recipientId,
                        ringExpiresAtMs,
                        sessionEpoch,
                        callType);
                Intent intent = new Intent(appContext, IncomingCallActivity.class);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                intent.setAction(CallNotificationActionRouter.ACTION_OPEN);
                IncomingCallIntentCodec.putPushData(intent, pushData);
                appContext.startActivity(intent);
            } catch (Throwable ignored) {
            }
        };
    }

    public void processDataPayload(@Nullable Map<String, String> data) {
        Disposable d = processDataPayloadCompletable(data).subscribe(() -> { }, ignored -> { });
        subscriptions.add(d);
    }

    /**
     * Reactive variant of {@link #processDataPayload(Map)} that completes only after the
     * asynchronous admission and notification/call dispatch finishes, allowing
     * {@link NexaFirebaseMessagingService} to retain its wake lock until work completes.
     */
    @NonNull
    public Completable processDataPayloadCompletable(@Nullable Map<String, String> data) {
        if (data == null || data.isEmpty()) {
            return Completable.complete();
        }
        String type = data.get("type");
        int maxPayloadBytes = TYPE_REMINDER.equalsIgnoreCase(type)
                        || TYPE_STREAK_REMINDER.equalsIgnoreCase(type)
                        || TYPE_CALL_INVITE.equalsIgnoreCase(type)
                        || TYPE_CALL_ENDED.equalsIgnoreCase(type)
                        || TYPE_CALL_CANCELLED.equalsIgnoreCase(type)
                        || TYPE_GROUP_CALL_STARTED.equalsIgnoreCase(type)
                        || TYPE_GROUP_CALL_ENDED.equalsIgnoreCase(type)
                        || TYPE_ADMIN_TEST_PUSH.equalsIgnoreCase(type)
                ? MAX_REMINDER_PAYLOAD_BYTES
                : MAX_PAYLOAD_BYTES;
        if (exceedsPayloadLimit(data, maxPayloadBytes)) {
            return Completable.complete();
        }
        if (TYPE_CALL_INVITE.equalsIgnoreCase(type)) {
            return handleCallInvite(data).onErrorComplete();
        } else if (TYPE_CALL_ENDED.equalsIgnoreCase(type)
                || TYPE_CALL_CANCELLED.equalsIgnoreCase(type)) {
            return handleCallEnded(data).onErrorComplete();
        } else if (TYPE_NEW_MESSAGE.equalsIgnoreCase(type)) {
            return handleNewMessage(data).onErrorComplete();
        } else if (TYPE_REMINDER.equalsIgnoreCase(type)) {
            return handleReminder(data).onErrorComplete();
        } else if (TYPE_STREAK_REMINDER.equalsIgnoreCase(type)) {
            return handleStreakReminder(data).onErrorComplete();
        } else if (TYPE_SOCIAL_ACTIVITY.equalsIgnoreCase(type)) {
            return handleSocialActivity(data).onErrorComplete();
        } else if (TYPE_GROUP_CALL_STARTED.equalsIgnoreCase(type)) {
            return handleGroupCallStarted(data).onErrorComplete();
        } else if (TYPE_GROUP_CALL_ENDED.equalsIgnoreCase(type)) {
            return handleGroupCallEnded(data).onErrorComplete();
        } else if (TYPE_APP_UPDATE_AVAILABLE.equalsIgnoreCase(type)) {
            return handleAppUpdateAvailable(data).onErrorComplete();
        } else if (TYPE_ADMIN_TEST_PUSH.equalsIgnoreCase(type)) {
            return handleAdminTestPush(data).onErrorComplete();
        }
        return Completable.complete();
    }

    private Completable handleAdminTestPush(@NonNull Map<String, String> data) {
        String recipientId = data.get("recipientId");
        if (!hasText(recipientId)
                || !hasText(data.get("title"))
                || !hasText(data.get("body"))
                || !hasText(data.get("historyId"))) {
            return Completable.complete();
        }
        return notificationAdmission.admitAudience(recipientId)
                .subscribeOn(ioScheduler)
                .doOnSuccess(session -> tokenRefresher.runIfSessionCurrent(
                        session.sessionEpoch(),
                        () -> AdminTestNotifications.show(context, data)))
                .ignoreElement();
    }

    private Completable handleAppUpdateAvailable(@NonNull Map<String, String> data) {
        if (appUpdateCoordinator == null && appUpdateNotifications == null) {
            return Completable.complete();
        }
        int latestVersionCode;
        try {
            latestVersionCode = Integer.parseInt(String.valueOf(data.get("latestVersionCode")).trim());
        } catch (RuntimeException malformed) {
            return Completable.complete();
        }
        if (latestVersionCode <= 0 || latestVersionCode <= currentVersionCode) {
            return Completable.complete();
        }
        int minSupportedVersionCode = 0;
        String rawMinSupported = data.get("minSupportedVersionCode");
        if (hasText(rawMinSupported)) {
            try {
                minSupportedVersionCode = Math.max(0, Integer.parseInt(rawMinSupported.trim()));
            } catch (NumberFormatException ignored) {
                minSupportedVersionCode = 0;
            }
        }
        String displayVersion = sanitizeVersionName(data.get("latestVersionName"), latestVersionCode);
        boolean required = minSupportedVersionCode > currentVersionCode;

        Completable refresh = appUpdateCoordinator != null
                ? appUpdateCoordinator.onRemoteUpdateAvailable()
                : Completable.complete();
        Completable notify = Completable.fromAction(() -> {
            if (appUpdateNotifications == null) {
                return;
            }
            if (appUpdateCoordinator == null || appUpdateCoordinator.shouldNotifyPush(latestVersionCode)) {
                boolean shown = appUpdateNotifications.show(latestVersionCode, displayVersion, required);
                if (shown && appUpdateCoordinator != null) {
                    appUpdateCoordinator.markPushNotified(latestVersionCode);
                }
            }
        });
        return notify.andThen(refresh);
    }

    private static String sanitizeVersionName(@Nullable String raw, int fallbackVersionCode) {
        if (raw == null) {
            return String.valueOf(fallbackVersionCode);
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_VERSION_NAME_LENGTH
                || !trimmed.matches("[A-Za-z0-9._+-]+")) {
            return String.valueOf(fallbackVersionCode);
        }
        return trimmed;
    }

    private static boolean exceedsPayloadLimit(
            Map<String, String> data, int maxPayloadBytes) {
        int byteCount = 0;
        for (Entry<String, String> entry : data.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                return true;
            }
            byteCount = addUtf8Bytes(entry.getKey(), byteCount, maxPayloadBytes);
            if (byteCount > maxPayloadBytes) {
                return true;
            }
            byteCount = addUtf8Bytes(entry.getValue(), byteCount, maxPayloadBytes);
            if (byteCount > maxPayloadBytes) {
                return true;
            }
        }
        return false;
    }

    private static int addUtf8Bytes(String value, int currentCount, int maxPayloadBytes) {
        int count = currentCount;
        for (int i = 0; i < value.length() && count <= maxPayloadBytes; i++) {
            char current = value.charAt(i);
            if (current <= 0x7F) {
                count++;
            } else if (current <= 0x7FF) {
                count += 2;
            } else if (Character.isHighSurrogate(current)
                    && i + 1 < value.length()
                    && Character.isLowSurrogate(value.charAt(i + 1))) {
                count += 4;
                i++;
            } else {
                count += 3;
            }
        }
        return count;
    }

    private Completable handleCallInvite(@NonNull Map<String, String> data) {
        String callId = data.get("callId");
        String conversationId = data.get("conversationId");
        String callerId = data.get("callerId");
        if (callerId == null) {
            callerId = data.get("fromUserId");
        }
        String callerName = data.get("callerName");
        if (callerName == null) {
            callerName = data.get("fromUserName");
        }
        long serverTs = 0L;
        String rawTs = data.get("serverTs");
        if (rawTs == null) {
            rawTs = data.get("timestamp");
        }
        if (rawTs != null) {
            try {
                serverTs = Long.parseLong(rawTs);
                if (serverTs <= 0L) {
                    return Completable.complete();
                }
            } catch (NumberFormatException malformedTimestamp) {
                return Completable.complete();
            }
        }

        String recipientId = data.get("recipientId");
        long ringExpiresAtMs;
        try {
            ringExpiresAtMs = Long.parseLong(data.get("ringExpiresAt"));
        } catch (RuntimeException malformedExpiry) {
            return Completable.complete();
        }
        long now = clock.getAsLong();
        if (!hasText(callId)
                || !hasText(conversationId)
                || !hasText(callerId)
                || !hasText(recipientId)
                || serverTs <= 0L
                || ringExpiresAtMs <= serverTs
                || ringExpiresAtMs <= now) {
            return Completable.complete();
        }

        final long callStartedAtMs = serverTs;
        final String callCallerId = callerId;
        final String callCallerName = callerName;
        final CallMediaType callType = CallMediaType.parse(data.get("callType"));
        return Completable.defer(() -> currentSessionCredential()
                .subscribeOn(ioScheduler)
                .flatMapCompletable(credential -> {
                    String currentUserId = TimeAndJwt.userIdFromJwt(credential.accessToken, moshi);
                    if (!recipientId.equals(currentUserId)
                            || !tokenRefresher.isSessionCurrent(credential.sessionEpoch)) {
                        return Completable.complete();
                    }
                    return callManager.admitIncomingPush(
                                    callId,
                                    conversationId,
                                    callCallerId,
                                    callCallerName,
                                    callStartedAtMs,
                                    recipientId,
                                    credential.sessionEpoch,
                                    ringExpiresAtMs,
                                    callType,
                                    () -> tokenRefresher.isSessionCurrent(credential.sessionEpoch))
                            .subscribeOn(ioScheduler)
                            .doOnSuccess(session -> tokenRefresher.runIfSessionCurrent(
                                    credential.sessionEpoch,
                                    () -> {
                                        IncomingCallPushData pushData =
                                                callManager.currentIncomingPushData(callId);
                                        if (pushData == null || !pushData.isValidAt(clock.getAsLong())) return;
                                        callLauncher.launch(
                                                pushData.getCallId(),
                                                pushData.getConversationId(),
                                                pushData.getCallerId(),
                                                pushData.getCallerName(),
                                                pushData.getServerTs(),
                                                pushData.getRecipientId(),
                                                pushData.getRingExpiresAtMs(),
                                                pushData.getSessionEpoch(),
                                                pushData.getMediaType());
                                        try {
                                            CallNotifications.showIncoming(context, session, pushData);
                                        } catch (Throwable ignored) {
                                        }
                                    }))
                            .ignoreElement();
                }))
                .subscribeOn(ioScheduler);
    }

    private Maybe<SessionCredential> currentSessionCredential() {
        long observedEpoch = tokenRefresher.sessionEpoch();
        if (tokenRefresher.isSessionCurrent(observedEpoch)) {
            return tokenStore.readTokens()
                    .filter(ignored -> tokenRefresher.isSessionCurrent(observedEpoch))
                    .map(tokens -> new SessionCredential(tokens, observedEpoch));
        }
        return tokenRefresher.refreshIfNeeded(null).flatMapMaybe(accessToken -> {
            if (accessToken.isEmpty()) return Maybe.empty();
            long currentEpoch = tokenRefresher.sessionEpoch();
            return tokenRefresher.isSessionCurrent(currentEpoch)
                    ? Maybe.just(new SessionCredential(accessToken.get(), currentEpoch))
                    : Maybe.empty();
        });
    }

    private static final class SessionCredential {
        public final String accessToken;
        public final long sessionEpoch;

        public SessionCredential(Tokens tokens, long sessionEpoch) {
            this(tokens.getAccessToken(), sessionEpoch);
        }

        public SessionCredential(String accessToken, long sessionEpoch) {
            this.accessToken = accessToken;
            this.sessionEpoch = sessionEpoch;
        }
    }

    private Completable handleCallEnded(@NonNull Map<String, String> data) {
        String callId = data.get("callId");
        String conversationId = data.get("conversationId");
        String recipientId = data.get("recipientId");
        String reason = data.get("reason");
        if (!hasText(callId) || !hasText(conversationId) || !hasText(recipientId)
                || !hasText(reason)) {
            return Completable.complete();
        }
        String normalizedReason = reason.trim().toUpperCase(java.util.Locale.ROOT);
        String expandedReason = null;
        if ("MISSED".equals(normalizedReason)) expandedReason = CallEndReason.MISSED.name();
        else if ("CANCELLED".equals(normalizedReason)) expandedReason = CallEndReason.CANCELLED.name();
        else if ("REJECTED".equals(normalizedReason)) expandedReason = CallEndReason.REJECTED.name();
        else if ("BUSY".equals(normalizedReason)) expandedReason = CallEndReason.BUSY.name();
        else if ("FAILED".equals(normalizedReason)) expandedReason = CallEndReason.FAILED.name();
        else if ("COMPLETED".equals(normalizedReason)) expandedReason = CallEndReason.COMPLETED.name();
        else if ("ACCEPTED".equals(normalizedReason)) expandedReason = "ACCEPTED";
        if (expandedReason == null) {
            return Completable.complete();
        }
        long now = clock.getAsLong();
        long expiresAt = 0L;
        String rawExpiresAt = data.get("expiresAt");
        if (hasText(rawExpiresAt)) {
            try {
                expiresAt = Long.parseLong(rawExpiresAt.trim());
            } catch (NumberFormatException malformedExpiry) {
                return Completable.complete();
            }
            if (expiresAt <= now) {
                return Completable.complete();
            }
        }
        final String terminalReason = expandedReason;
        return currentSessionCredential()
                .subscribeOn(ioScheduler)
                .flatMapCompletable(credential -> {
                    String currentUserId = TimeAndJwt.userIdFromJwt(credential.accessToken, moshi);
                    if (!recipientId.equals(currentUserId)
                            || !tokenRefresher.isSessionCurrent(credential.sessionEpoch)) {
                        return Completable.complete();
                    }
                    tokenRefresher.runIfSessionCurrent(credential.sessionEpoch, () -> {
                        CallNotifications.clearIncomingIfBelongsTo(context, callId);
                        CallSession active = callManager.currentSessionSnapshot();
                        boolean sameCall = active != null && callId.equals(active.getCallId());
                        CallState state = active == null ? CallState.IDLE : active.getState();
                        boolean localRinging = sameCall && (state == CallState.PENDING_INCOMING
                                || state == CallState.INCOMING_RINGING);
                        boolean liveWithCall = sameCall && (state == CallState.CONNECTING
                                || state == CallState.ACTIVE
                                || state == CallState.RECONNECTING_NETWORK);
                        if ("ACCEPTED".equals(terminalReason)) {
                            // Another device answered; ignore while this device
                            // handles the connected call, otherwise stop ringing.
                            if (!liveWithCall && localRinging) {
                                callManager.onPushCallEnded(callId, terminalReason);
                            }
                            return;
                        }
                        if (localRinging || liveWithCall) {
                            callManager.onPushCallEnded(callId, terminalReason);
                            return;
                        }
                        if ("MISSED".equals(terminalReason) && !sameCall) {
                            CallSession missed = missedCallFromPush(data, callId, conversationId, now);
                            if (missed != null) {
                                CallNotifications.showMissed(context, missed);
                            }
                        }
                    });
                    return Completable.complete();
                });
    }

    private static CallSession missedCallFromPush(
            @NonNull Map<String, String> data,
            @NonNull String callId,
            @NonNull String conversationId,
            long now) {
        String callerId = data.get("callerId");
        if (!hasText(callerId)) {
            return null;
        }
        long startedAt = now;
        String rawTimestamp = data.get("timestamp");
        if (hasText(rawTimestamp)) {
            try {
                long parsed = Long.parseLong(rawTimestamp.trim());
                if (parsed > 0L) startedAt = parsed;
            } catch (NumberFormatException ignored) {
                // Use receipt time for an older server without timestamp.
            }
        }
        String callerName = data.get("callerName");
        CallMediaType mediaType = CallMediaType.parse(data.get("callType"));
        boolean video = mediaType == CallMediaType.VIDEO;
        return new CallSession(
                callId,
                conversationId,
                callerId,
                hasText(callerName) ? callerName : null,
                CallSession.Direction.INCOMING,
                CallState.ENDED,
                CallEndReason.MISSED,
                startedAt,
                null,
                false,
                false,
                mediaType,
                video);
    }

    private Completable handleReminder(@NonNull Map<String, String> data) {
        String reminderId = data.get("reminderId");
        String conversationId = data.get("conversationId");
        String recipientId = data.get("recipientId");
        String occurrence = data.get("occurrence");
        if (!hasText(reminderId) || !hasText(conversationId)
                || !hasText(recipientId) || !hasText(occurrence)) {
            return Completable.complete();
        }
        if (!NotificationWorkRequest.isOccurrenceKey(occurrence)) {
            return Completable.complete();
        }
        return notificationAdmission.admitPush(recipientId, conversationId)
                .subscribeOn(ioScheduler)
                .doOnSuccess(session -> {
                    if (!recipientId.equals(session.recipientId())) return;
                    tokenRefresher.runIfSessionCurrent(session.sessionEpoch(), () -> {
                        reminderPushEvents.onReminderPush(conversationId);
                        if (foregroundConversationTracker.isForegroundConversation(conversationId)) return;
                        notificationWorkScheduler.enqueue(NotificationWorkRequest.reminder(
                                recipientId, session.sessionEpoch(), conversationId,
                                reminderId, occurrence));
                    });
                })
                .ignoreElement();
    }

    private Completable handleStreakReminder(@NonNull Map<String, String> data) {
        String conversationId = data.get("conversationId");
        String recipientId = data.get("recipientId");
        if (!hasText(conversationId) || !hasText(recipientId)) {
            return Completable.complete();
        }
        String peerName = data.get("peerName");
        int count = parseStreakCount(data.get("count"));
        // Bound to the push's explicit audience; admitPush verifies the JWT
        // subject matches recipientId and that membership can be hydrated.
        return notificationAdmission.admitPush(recipientId, conversationId)
                .subscribeOn(ioScheduler)
                .doOnSuccess(session -> {
                    if (foregroundConversationTracker.isForegroundConversation(conversationId)) {
                        return;
                    }
                    tokenRefresher.runIfSessionCurrent(session.sessionEpoch(), () ->
                            streakNotifications.show(session.recipientId(), session.sessionEpoch(),
                                    conversationId, peerName, count));
                })
                .ignoreElement();
    }

    private static int parseStreakCount(@Nullable String raw) {
        if (!hasText(raw)) return 0;
        try {
            return Math.max(Integer.parseInt(raw), 0);
        } catch (NumberFormatException malformed) {
            return 0;
        }
    }

    private Completable handleSocialActivity(@NonNull Map<String, String> data) {
        if (socialActivityNotifications == null) {
            return Completable.complete();
        }
        String kind = data.get("kind");
        // Friend requests must reach the user even while the app is visible; other
        // social activity stays quiet when the app is in the foreground.
        boolean friendAlert = SocialActivityAlertPolicy.isFriendRequestKind(kind);
        if (!friendAlert && appVisibility.isVisible()) {
            return Completable.complete();
        }
        String recipientId = data.get("recipientId");
        String notificationId = data.get("notificationId");
        if (!hasText(recipientId) || !hasText(notificationId)) {
            return Completable.complete();
        }
        String actorName = data.get("actorName");
        String targetId = data.get("targetId");
        String actorId = data.get("actorId");
        return currentSessionCredential()
                .subscribeOn(ioScheduler)
                .flatMapCompletable(credential -> {
                    String currentUserId = TimeAndJwt.userIdFromJwt(credential.accessToken, moshi);
                    if (!recipientId.equals(currentUserId)
                            || !tokenRefresher.isSessionCurrent(credential.sessionEpoch)) {
                        return Completable.complete();
                    }
                    tokenRefresher.runIfSessionCurrent(credential.sessionEpoch, () -> {
                        if (friendAlert || !appVisibility.isVisible()) {
                            socialActivityNotifications.show(notificationId, kind, actorName,
                                    targetId, actorId, credential.sessionEpoch);
                        }
                    });
                    return Completable.complete();
                });
    }

    private Completable handleGroupCallStarted(@NonNull Map<String, String> data) {
        String conversationId = data.get("conversationId");
        String recipientId = data.get("recipientId");
        if (!hasText(conversationId) || !hasText(recipientId)) {
            return Completable.complete();
        }
        long timestampMs;
        long expiresAtMs;
        try {
            timestampMs = Long.parseLong(data.get("timestamp"));
            expiresAtMs = Long.parseLong(data.get("expiresAt"));
        } catch (RuntimeException malformed) {
            return Completable.complete();
        }
        if (timestampMs <= 0L || expiresAtMs <= clock.getAsLong()) {
            return Completable.complete();
        }
        boolean video = Boolean.parseBoolean(data.get("video"));
        int participants = Math.max(1, parseStreakCount(data.get("participants")));
        String groupName = data.get("groupName");
        String starterName = data.get("starterName");
        String starterId = data.get("starterId");
        return currentSessionCredential()
                .subscribeOn(ioScheduler)
                .flatMapCompletable(credential -> {
                    String currentUserId = TimeAndJwt.userIdFromJwt(credential.accessToken, moshi);
                    if (!recipientId.equals(currentUserId)
                            || !tokenRefresher.isSessionCurrent(credential.sessionEpoch)) {
                        return Completable.complete();
                    }
                    tokenRefresher.runIfSessionCurrent(credential.sessionEpoch, () -> {
                        if (groupCallEvents != null) {
                            groupCallEvents.updateCall(conversationId, true, participants, video);
                        }
                        if (groupCallEvents != null && groupCallEvents.isInRoom(conversationId)) {
                            return;
                        }
                        if (foregroundConversationTracker.isForegroundConversation(conversationId)) {
                            return;
                        }
                        if (appVisibility.isVisible()) {
                            if (groupCallEvents != null) {
                                groupCallEvents.emitIncoming(
                                        new GroupCallEvents.IncomingGroupCall(
                                                conversationId, groupName, starterId, starterName,
                                                video, participants, timestampMs, credential.sessionEpoch));
                            }
                            return;
                        }
                        if (groupCallAlertLedger != null && !groupCallAlertLedger.tryClaim(
                                conversationId, timestampMs, credential.sessionEpoch,
                                GroupCallAlertLedger.Surface.SYSTEM)) {
                            return;
                        }
                        boolean posted = GroupCallNotifications.showIncoming(
                                context, conversationId, groupName, starterName, video,
                                participants, credential.sessionEpoch, recipientId);
                        if (!posted && groupCallAlertLedger != null) {
                            groupCallAlertLedger.release(
                                    conversationId, timestampMs, credential.sessionEpoch,
                                    GroupCallAlertLedger.Surface.SYSTEM);
                        }
                    });
                    return Completable.complete();
                });
    }

    private Completable handleGroupCallEnded(@NonNull Map<String, String> data) {
        String conversationId = data.get("conversationId");
        String recipientId = data.get("recipientId");
        if (!hasText(conversationId) || !hasText(recipientId)) {
            return Completable.complete();
        }
        return currentSessionCredential()
                .subscribeOn(ioScheduler)
                .flatMapCompletable(credential -> {
                    String currentUserId = TimeAndJwt.userIdFromJwt(credential.accessToken, moshi);
                    if (!recipientId.equals(currentUserId)
                            || !tokenRefresher.isSessionCurrent(credential.sessionEpoch)) {
                        return Completable.complete();
                    }
                    tokenRefresher.runIfSessionCurrent(credential.sessionEpoch, () -> {
                        if (groupCallEvents != null) {
                            groupCallEvents.updateCall(conversationId, false, 0, false);
                        }
                        GroupCallNotifications.cancelIncoming(context, conversationId);
                    });
                    return Completable.complete();
                });
    }

    private Completable handleNewMessage(@NonNull Map<String, String> data) {
        String conversationId = data.get("conversationId");
        String messageId = data.get("messageId");
        String recipientId = data.get("recipientId");
        String rawSeq = data.get("seq");
        if (!hasText(conversationId) || !hasText(messageId)
                || !hasText(recipientId) || !hasText(rawSeq)) {
            return Completable.complete();
        }
        final long sequence;
        try {
            sequence = Long.parseLong(rawSeq);
            if (sequence <= 0L) {
                return Completable.complete();
            }
        } catch (NumberFormatException malformedSequence) {
            return Completable.complete();
        }
        if (foregroundConversationTracker.isForegroundConversation(conversationId)) {
            return Completable.complete();
        }
        // Queue durable fallback immediately, before any cold-start admission or
        // inline delivery work, so process death, Doze timeout, or a transient
        // session-read failure cannot lose a closed-app message alert. The
        // occurrence ledger dedupes inline and worker publication of the same push.
        NotificationWorkRequest deferred = NotificationWorkRequest.deferredMessage(
                recipientId, conversationId, messageId, sequence);
        try {
            notificationWorkScheduler.enqueue(deferred);
        } catch (RuntimeException unavailable) {
            LOGGER.warning("Durable notification enqueue failed: "
                    + unavailable.getClass().getSimpleName());
        }
        // Closed app, visible app on another screen, or background: capture the
        // current audience/epoch and attempt instant inline delivery inside FCM's
        // high-priority wake window; the already-queued deferred worker retries
        // audience capture and hydration when this fast path cannot complete.
        return notificationAdmission.admitAudience(recipientId)
                .subscribeOn(ioScheduler)
                .flatMapCompletable(session -> {
                    if (!recipientId.equals(session.recipientId())
                            || foregroundConversationTracker.isForegroundConversation(conversationId)) {
                        return Completable.complete();
                    }
                    if (notificationWorkExecutor == null) {
                        return Completable.complete();
                    }
                    NotificationWorkRequest request = NotificationWorkRequest.message(
                            recipientId, session.sessionEpoch(), conversationId,
                            messageId, sequence);
                    return notificationWorkExecutor.execute(request)
                            .timeout(INLINE_MESSAGE_TIMEOUT_SECONDS, TimeUnit.SECONDS, ioScheduler)
                            .onErrorReturnItem(NotificationWorkExecutor.Outcome.RETRY)
                            .ignoreElement();
                });
    }

    private static boolean hasText(@Nullable String value) {
        return value != null && !value.isBlank();
    }
}
