package com.nexachat.notification.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.app.Activity;
import android.content.Context;
import com.nexachat.call.core.CallManager;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.call.core.CallSession;
import com.nexachat.call.model.CallState;
import com.nexachat.call.core.IncomingCallPushData;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.feature.reminder.model.ReminderPushEvents;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.Before;
import org.junit.Test;
import com.nexachat.notification.policy.ForegroundConversationTracker;
import com.nexachat.notification.policy.NotificationAdmission;
import com.nexachat.notification.policy.NotificationAppVisibility;
import com.nexachat.notification.policy.NotificationWorkRequest;
public final class FcmMessageProcessorTest {

    private static final long SESSION_EPOCH = 7L;
    private static final String RECIPIENT_ID = "user-me";

    private CallManager callManager;
    private Context context;
    private FcmMessageProcessor.IncomingCallLauncher launcher;
    private ReminderPushEvents reminderPushEvents;
    private TokenRefresher tokenRefresher;
    private TokenStore tokenStore;
    private Moshi moshi;
    private NotificationAdmission notificationAdmission;
    private NotificationWorkScheduler notificationWorkScheduler;
    private ForegroundConversationTracker foregroundConversationTracker;
    private StreakNotifications streakNotifications;
    private final NotificationAppVisibility appVisibility = new NotificationAppVisibility();
    private final SocialActivityNotifications social = mock(SocialActivityNotifications.class);
    private AtomicLong clock;
    private AtomicReference<IncomingCallPushData> lastAdmittedPush;
    private FcmMessageProcessor processor;

    @Before
    public void setUp() {
        callManager = mock(CallManager.class);
        context = mock(Context.class);
        launcher = mock(FcmMessageProcessor.IncomingCallLauncher.class);
        reminderPushEvents = new ReminderPushEvents();
        tokenRefresher = mock(TokenRefresher.class);
        tokenStore = mock(TokenStore.class);
        moshi = new Moshi.Builder().build();
        notificationAdmission = mock(NotificationAdmission.class);
        notificationWorkScheduler = mock(NotificationWorkScheduler.class);
        foregroundConversationTracker = mock(ForegroundConversationTracker.class);
        streakNotifications = mock(StreakNotifications.class);
        clock = new AtomicLong(1_800_000_000_000L);
        lastAdmittedPush = new AtomicReference<>();
        when(context.getApplicationContext()).thenReturn(context);
        when(tokenRefresher.sessionSignals()).thenReturn(Flowable.empty());
        when(tokenRefresher.sessionEpoch()).thenReturn(SESSION_EPOCH);
        when(tokenRefresher.isSessionCurrent(SESSION_EPOCH)).thenReturn(true);
        when(tokenRefresher.runIfSessionCurrent(eq(SESSION_EPOCH), any(Runnable.class)))
                .thenAnswer(invocation -> {
                    ((Runnable) invocation.getArgument(1)).run();
                    return true;
                });
        when(tokenStore.readTokens()).thenReturn(Maybe.just(
                new Tokens(jwt(RECIPIENT_ID), clock.get() + 60_000L, "refresh")));
        when(notificationAdmission.admitPush(anyString(), anyString())).thenAnswer(invocation ->
                Maybe.just(new NotificationAdmission.NotificationSession(
                        invocation.getArgument(0), SESSION_EPOCH)));
        when(notificationAdmission.admitAudience(anyString())).thenAnswer(invocation ->
                Maybe.just(new NotificationAdmission.NotificationSession(
                        invocation.getArgument(0), SESSION_EPOCH)));
        when(notificationAdmission.admitCurrentSession(anyString())).thenAnswer(invocation ->
                Maybe.just(new NotificationAdmission.NotificationSession(
                        RECIPIENT_ID, SESSION_EPOCH)));
        when(callManager.admitIncomingPush(
                        anyString(), anyString(), anyString(), anyString(), anyLong(),
                        anyString(), anyLong(), anyLong(), any(CallMediaType.class), any(BooleanSupplier.class)))
                .thenAnswer(invocation -> {
                    lastAdmittedPush.set(new IncomingCallPushData(
                            invocation.getArgument(0),
                            invocation.getArgument(1),
                            invocation.getArgument(2),
                            invocation.getArgument(3),
                            invocation.getArgument(4),
                            invocation.getArgument(5),
                            invocation.getArgument(7),
                            invocation.getArgument(6)));
                    return Maybe.just(incomingSession(
                            invocation.getArgument(0), invocation.getArgument(1),
                            invocation.getArgument(2), invocation.getArgument(3),
                            invocation.getArgument(4)));
                });
        when(callManager.isIncomingPushAdmissionCurrent(anyString())).thenReturn(true);
        when(callManager.currentIncomingPushData(anyString())).thenAnswer(invocation -> {
            IncomingCallPushData data = lastAdmittedPush.get();
            return data != null && invocation.getArgument(0).equals(data.getCallId())
                    ? data : null;
        });

        processor = new FcmMessageProcessor(
                callManager,
                context,
                launcher,
                reminderPushEvents,
                tokenRefresher,
                tokenStore,
                moshi,
                notificationAdmission,
                notificationWorkScheduler,
                foregroundConversationTracker,
                appVisibility,
                streakNotifications,
                social,
                Schedulers.trampoline(),
                clock::get);
    }

    @Test
    public void processDataPayloadNullOrEmptyDoesNothing() {
        processor.processDataPayload(null);
        processor.processDataPayload(Map.of());

        verifyNoIncomingAdmission();
        verify(notificationWorkScheduler, never()).enqueue(any());
    }

    @Test
    public void visibleInboxStillSchedulesMessageAlertForAnotherConversation() {
        Activity inbox = mock(Activity.class);
        appVisibility.onActivityStarted(inbox);
        when(notificationAdmission.admitAudience(RECIPIENT_ID)).thenReturn(
                Maybe.just(new NotificationAdmission.NotificationSession(
                        RECIPIENT_ID, SESSION_EPOCH)));

        processor.processDataPayload(message());

        verify(notificationWorkScheduler).enqueue(any());
        verify(notificationAdmission, never()).admitPush(anyString(), anyString());
    }

    @Test
    public void movingBetweenScreensKeepsSocialQuietButMessagesStillAlert() {
        Activity inbox = mock(Activity.class);
        Activity profile = mock(Activity.class);
        appVisibility.onActivityStarted(inbox);
        appVisibility.onActivityStarted(profile);
        appVisibility.onActivityStopped(inbox);
        when(notificationAdmission.admitAudience(RECIPIENT_ID)).thenReturn(
                Maybe.just(new NotificationAdmission.NotificationSession(
                        RECIPIENT_ID, SESSION_EPOCH)));

        processor.processDataPayload(message());
        processor.processDataPayload(socialActivity("USER_FOLLOWED", "notification-follow-1"));
        verify(notificationWorkScheduler).enqueue(any());
        verify(social, never()).show(any(), any(), any(), any(), any(), anyLong());

        appVisibility.onActivityStopped(profile);
        processor.processDataPayload(message());
        processor.processDataPayload(socialActivity("USER_FOLLOWED", "notification-follow-1"));
        verify(notificationWorkScheduler, org.mockito.Mockito.times(2)).enqueue(any());
        verify(social).show("notification-follow-1", "USER_FOLLOWED", "An",
                "post-123", "actor-1", SESSION_EPOCH);
    }

    @Test
    public void friendRequestPushStillShowsHeadsUpWhileAppIsVisible() {
        Activity inbox = mock(Activity.class);
        appVisibility.onActivityStarted(inbox);

        processor.processDataPayload(socialActivity());

        verify(social).show("notification-1", "FRIEND_REQUEST", "An",
                "post-123", "actor-1", SESSION_EPOCH);
    }

    @Test
    public void friendAcceptedPushStillShowsHeadsUpWhileAppIsVisible() {
        Activity inbox = mock(Activity.class);
        appVisibility.onActivityStarted(inbox);

        processor.processDataPayload(socialActivity("FRIEND_ACCEPTED", "notification-acc-1"));

        verify(social).show("notification-acc-1", "FRIEND_ACCEPTED", "An",
                "post-123", "actor-1", SESSION_EPOCH);
    }

    @Test
    public void userFollowedSocialPushMapsDedicatedCopyAndRoutes() {
        Map<String, String> followed = Map.of("type", FcmMessageProcessor.TYPE_SOCIAL_ACTIVITY,
                "recipientId", RECIPIENT_ID, "notificationId", "notification-follow-1",
                "kind", "USER_FOLLOWED", "actorName", "Lan",
                "targetId", "post-follow-1", "actorId", "user-lan");
        processor.processDataPayload(followed);
        verify(social).show("notification-follow-1", "USER_FOLLOWED", "Lan",
                "post-follow-1", "user-lan", SESSION_EPOCH);
        org.junit.Assert.assertEquals(
                com.nexachat.R.string.activity_user_followed,
                SocialActivityNotifications.bodyStringRes("USER_FOLLOWED"));
    }

    @Test
    public void socialPushRechecksVisibilityAfterColdStartAndAccountAdmission() {
        var pending = processor.processDataPayloadCompletable(
                socialActivity("USER_FOLLOWED", "notification-1"));
        appVisibility.onActivityStarted(mock(Activity.class));
        pending.test().assertComplete();
        verify(social, never()).show(any(), any(), any(), any(), any(), anyLong());
    }

    @Test
    public void coldProcessWithoutActivitiesAdmitsSocialOnlyForItsCurrentAccount() {
        processor.processDataPayload(socialActivity());
        verify(social).show("notification-1", "FRIEND_REQUEST", "An",
                "post-123", "actor-1", SESSION_EPOCH);
        when(tokenStore.readTokens()).thenReturn(Maybe.just(
                new Tokens(jwt("another"), clock.get() + 60_000L, "refresh")));
        processor.processDataPayload(socialActivity());
        verify(social).show(any(), any(), any(), any(), any(), anyLong());
    }

    private static Map<String, String> socialActivity() {
        return socialActivity("FRIEND_REQUEST", "notification-1");
    }

    private static Map<String, String> socialActivity(String kind, String notificationId) {
        return Map.of("type", FcmMessageProcessor.TYPE_SOCIAL_ACTIVITY,
                "recipientId", RECIPIENT_ID, "notificationId", notificationId,
                "kind", kind, "actorName", "An",
                "targetId", "post-123", "actorId", "actor-1");
    }

    private static Map<String, String> message() {
        return Map.of("type", FcmMessageProcessor.TYPE_NEW_MESSAGE,
                "recipientId", RECIPIENT_ID, "conversationId", "other",
                "messageId", "msg", "seq", "1");
    }

    @Test
    public void launchesOnlyAfterCurrentAccountAdmissionSucceeds() {
        appVisibility.onActivityStarted(mock(Activity.class));
        long startedAt = clock.get();
        long deadline = startedAt + 45_000L;
        processor.processDataPayload(callInvite("call-100", RECIPIENT_ID, startedAt, deadline));

        verify(callManager).admitIncomingPush(
                eq("call-100"), eq("conv-200"), eq("user-alice"), eq("Alice"),
                eq(startedAt), eq(RECIPIENT_ID), eq(SESSION_EPOCH), eq(deadline), any(CallMediaType.class), any(BooleanSupplier.class));
        verify(launcher).launch(
                "call-100", "conv-200", "user-alice", "Alice", startedAt,
                RECIPIENT_ID, deadline, SESSION_EPOCH, CallMediaType.AUDIO);
    }

    @Test
    public void coldProcessRestoresSessionBeforeCheckingPushAudience() {
        when(tokenRefresher.sessionEpoch()).thenReturn(0L, SESSION_EPOCH);
        when(tokenRefresher.isSessionCurrent(0L)).thenReturn(false);
        when(tokenRefresher.isSessionCurrent(SESSION_EPOCH)).thenReturn(true);
        when(tokenRefresher.refreshIfNeeded(null))
                .thenReturn(Single.just(java.util.Optional.of(jwt(RECIPIENT_ID))));
        long startedAt = clock.get();
        long deadline = startedAt + 45_000L;

        processor.processDataPayload(callInvite("call-cold-process", RECIPIENT_ID, startedAt, deadline));

        verify(tokenRefresher).refreshIfNeeded(null);
        verify(callManager).admitIncomingPush(
                eq("call-cold-process"), eq("conv-200"), eq("user-alice"), eq("Alice"),
                eq(startedAt), eq(RECIPIENT_ID), eq(SESSION_EPOCH), eq(deadline), any(CallMediaType.class), any(BooleanSupplier.class));
        verify(launcher).launch("call-cold-process", "conv-200", "user-alice", "Alice",
                startedAt, RECIPIENT_ID, deadline, SESSION_EPOCH, CallMediaType.AUDIO);
    }

    @Test
    public void managerRefusalDoesNotLaunchOrNotify() {
        long startedAt = clock.get();
        long deadline = startedAt + 45_000L;
        when(callManager.admitIncomingPush(
                        anyString(), anyString(), anyString(), anyString(), anyLong(),
                        anyString(), anyLong(), anyLong(), any(CallMediaType.class), any(BooleanSupplier.class)))
                .thenReturn(Maybe.empty());

        processor.processDataPayload(callInvite("call-busy", RECIPIENT_ID, startedAt, deadline));

        verifyNoLaunch();
    }

    @Test
    public void rejectsQueuedCallInviteWithoutAudience() {
        Map<String, String> data = callInvite("call-queued", RECIPIENT_ID,
                clock.get(), clock.get() + 45_000L);
        data.remove("recipientId");

        processor.processDataPayload(data);

        verifyNoIncomingAdmission();
    }

    @Test
    public void rejectsLegacyTimestampOnlyPayloadWithoutAnAbsoluteExpiry() {
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_CALL_INVITE,
                "callId", "call-legacy",
                "conversationId", "conv-200",
                "callerId", "user-alice",
                "timestamp", String.valueOf(clock.get())));

        verifyNoIncomingAdmission();
    }

    @Test
    public void rejectsExpiredCallInviteBeforeAdmissionOrActivityLaunch() {
        long deadline = clock.get() - 1L;
        processor.processDataPayload(callInvite(
                "call-expired", RECIPIENT_ID, deadline - 45_000L, deadline));

        verifyNoIncomingAdmission();
    }

    @Test
    public void rejectsInviteTargetedAtAnotherAccount() {
        when(tokenStore.readTokens()).thenReturn(Maybe.just(
                new Tokens(jwt("user-other"), clock.get() + 60_000L, "refresh")));
        long startedAt = clock.get();

        processor.processDataPayload(callInvite(
                "call-wrong-account", RECIPIENT_ID, startedAt, startedAt + 45_000L));

        verifyNoIncomingAdmission();
    }

    @Test
    public void rejectsAdmissionCallbackAfterSessionEpochChanges() {
        when(tokenRefresher.runIfSessionCurrent(eq(SESSION_EPOCH), any(Runnable.class)))
                .thenReturn(false);
        long startedAt = clock.get();

        processor.processDataPayload(callInvite(
                "call-stale-session", RECIPIENT_ID, startedAt, startedAt + 45_000L));

        verify(callManager).admitIncomingPush(
                anyString(), anyString(), anyString(), anyString(), anyLong(),
                anyString(), anyLong(), anyLong(), any(CallMediaType.class), any(BooleanSupplier.class));
        verifyNoLaunch();
    }

    @Test
    public void legacyMessagePayloadWithoutRecipientFailsClosed() {
        Map<String, String> data = new HashMap<>();
        data.put("type", FcmMessageProcessor.TYPE_NEW_MESSAGE);
        data.put("conversationId", "conversation-1");
        data.put("messageId", "message-1");
        data.put("seq", "1");

        processor.processDataPayload(data);

        verify(notificationAdmission, never()).admitPush(anyString(), anyString());
        verify(notificationWorkScheduler, never()).enqueue(any());
    }

    @Test
    public void recipientBoundMessageQueuesDeferredDurableWorkForClosedApp() {
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_NEW_MESSAGE,
                "recipientId", RECIPIENT_ID,
                "conversationId", "conversation-1",
                "messageId", "message-1",
                "seq", "8"));

        org.mockito.ArgumentCaptor<NotificationWorkRequest> request =
                org.mockito.ArgumentCaptor.forClass(NotificationWorkRequest.class);
        verify(notificationWorkScheduler).enqueue(request.capture());
        org.junit.Assert.assertEquals(NotificationWorkRequest.TYPE_DEFERRED_MESSAGE,
                request.getValue().getType());
        org.junit.Assert.assertEquals(
                "dmsg:" + RECIPIENT_ID + ":message-1", request.getValue().uniqueWorkName());
        verify(notificationAdmission).admitAudience(RECIPIENT_ID);
    }

    @Test
    public void emptyAudienceStillQueuesDurableDeferredMessageWork() {
        when(notificationAdmission.admitAudience(RECIPIENT_ID)).thenReturn(Maybe.empty());

        processor.processDataPayload(message());

        org.mockito.ArgumentCaptor<NotificationWorkRequest> request =
                org.mockito.ArgumentCaptor.forClass(NotificationWorkRequest.class);
        verify(notificationWorkScheduler).enqueue(request.capture());
        org.junit.Assert.assertEquals(NotificationWorkRequest.TYPE_DEFERRED_MESSAGE,
                request.getValue().getType());
        org.junit.Assert.assertEquals("msg", request.getValue().getMessageId());
    }

    @Test
    public void audienceAdmissionErrorStillQueuesDurableDeferredMessageWork() {
        when(notificationAdmission.admitAudience(RECIPIENT_ID)).thenReturn(
                Maybe.error(new java.io.IOException("keystore unavailable")));

        processor.processDataPayload(message());

        verify(notificationWorkScheduler).enqueue(any(NotificationWorkRequest.class));
    }

    @Test
    public void durableEnqueueFailureDoesNotSkipInlineDelivery() {
        org.mockito.Mockito.doThrow(new IllegalStateException("workmanager unavailable"))
                .when(notificationWorkScheduler).enqueue(any());
        NotificationWorkExecutor inlineExecutor = mock(NotificationWorkExecutor.class);
        when(inlineExecutor.execute(any())).thenReturn(
                Single.just(NotificationWorkExecutor.Outcome.SUCCESS));
        FcmMessageProcessor inline = withInlineExecutor(inlineExecutor);

        inline.processDataPayloadCompletable(message()).blockingAwait(5, TimeUnit.SECONDS);

        verify(inlineExecutor).execute(any(NotificationWorkRequest.class));
    }

    @Test
    public void closedAppMessageSchedulesDurableWorkWithoutHydratingConversationInFcm() {
        when(notificationAdmission.admitPush(anyString(), anyString())).thenReturn(Maybe.empty());

        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_NEW_MESSAGE,
                "recipientId", RECIPIENT_ID,
                "conversationId", "new-conversation",
                "messageId", "message-new",
                "seq", "3"));

        verify(notificationAdmission).admitAudience(RECIPIENT_ID);
        verify(notificationAdmission, never()).admitPush(anyString(), anyString());
        verify(notificationWorkScheduler).enqueue(any());
    }

    @Test
    public void callEndedPushStopsRingingSessionForTheCurrentAccount() {
        CallSession ringing = incomingSession(
                "call-ended-1", "conv-200", "user-alice", "Alice", clock.get());
        when(callManager.currentSessionSnapshot()).thenReturn(ringing);

        try (org.mockito.MockedStatic<com.nexachat.call.service.CallNotifications> notifications =
                     mockStatic(com.nexachat.call.service.CallNotifications.class)) {
            Map<String, String> data = new HashMap<>();
            data.put("type", FcmMessageProcessor.TYPE_CALL_ENDED);
            data.put("callId", "call-ended-1");
            data.put("conversationId", "conv-200");
            data.put("recipientId", RECIPIENT_ID);
            data.put("callerId", "user-alice");
            data.put("callerName", "Alice");
            data.put("reason", "MISSED");
            data.put("callType", "AUDIO");
            data.put("timestamp", String.valueOf(clock.get() - 10_000L));
            data.put("expiresAt", String.valueOf(clock.get() + 110_000L));

            processor.processDataPayload(data);

            notifications.verify(() -> com.nexachat.call.service.CallNotifications
                    .clearIncomingIfBelongsTo(context, "call-ended-1"));
            verify(callManager).onPushCallEnded("call-ended-1", "MISSED");
            notifications.verify(() -> com.nexachat.call.service.CallNotifications
                    .showMissed(any(), any()), never());
        }
    }

    @Test
    public void missedCallPushShowsMissedAlertWhenProcessWasCold() {
        when(callManager.currentSessionSnapshot()).thenReturn(CallSession.idle());

        try (org.mockito.MockedStatic<com.nexachat.call.service.CallNotifications> notifications =
                     mockStatic(com.nexachat.call.service.CallNotifications.class)) {
            Map<String, String> data = new HashMap<>();
            data.put("type", FcmMessageProcessor.TYPE_CALL_ENDED);
            data.put("callId", "call-missed-cold");
            data.put("conversationId", "conv-200");
            data.put("recipientId", RECIPIENT_ID);
            data.put("callerId", "user-alice");
            data.put("callerName", "Alice");
            data.put("reason", "MISSED");
            data.put("callType", "VIDEO");
            data.put("timestamp", String.valueOf(clock.get() - 45_000L));
            data.put("expiresAt", String.valueOf(clock.get() + 60_000L));

            processor.processDataPayload(data);

            notifications.verify(() -> com.nexachat.call.service.CallNotifications
                    .clearIncomingIfBelongsTo(context, "call-missed-cold"));
            notifications.verify(() -> com.nexachat.call.service.CallNotifications
                    .showMissed(eq(context), any(CallSession.class)));
            verify(callManager, never()).onPushCallEnded(anyString(), anyString());
        }
    }

    @Test
    public void acceptedPushIgnoredByTheDeviceAlreadyHandlingTheCall() {
        CallSession connecting = new CallSession(
                "call-accepted-1", "conv-200", "user-alice", "Alice",
                CallSession.Direction.INCOMING, CallState.CONNECTING, null,
                clock.get() - 2_000L, clock.get() - 1_000L, false, false);
        when(callManager.currentSessionSnapshot()).thenReturn(connecting);

        try (org.mockito.MockedStatic<com.nexachat.call.service.CallNotifications> notifications =
                     mockStatic(com.nexachat.call.service.CallNotifications.class)) {
            Map<String, String> data = new HashMap<>();
            data.put("type", FcmMessageProcessor.TYPE_CALL_ENDED);
            data.put("callId", "call-accepted-1");
            data.put("conversationId", "conv-200");
            data.put("recipientId", RECIPIENT_ID);
            data.put("callerId", "user-alice");
            data.put("callerName", "Alice");
            data.put("reason", "ACCEPTED");
            data.put("callType", "AUDIO");
            data.put("timestamp", String.valueOf(clock.get()));
            data.put("expiresAt", String.valueOf(clock.get() + 60_000L));

            processor.processDataPayload(data);

            notifications.verify(() -> com.nexachat.call.service.CallNotifications
                    .clearIncomingIfBelongsTo(context, "call-accepted-1"));
            verify(callManager, never()).onPushCallEnded(anyString(), anyString());
        }
    }

    @Test
    public void expiredCallEndedPushIsIgnored() {
        Map<String, String> data = new HashMap<>();
        data.put("type", FcmMessageProcessor.TYPE_CALL_ENDED);
        data.put("callId", "call-expired-terminal");
        data.put("conversationId", "conv-200");
        data.put("recipientId", RECIPIENT_ID);
        data.put("reason", "MISSED");
        data.put("expiresAt", String.valueOf(clock.get() - 1L));

        processor.processDataPayload(data);

        verify(callManager, never()).onPushCallEnded(anyString(), anyString());
    }

    @Test
    public void inlineMessageDeliveryStillQueuesDurableBackup() {
        NotificationWorkExecutor inlineExecutor = mock(NotificationWorkExecutor.class);
        when(inlineExecutor.execute(any())).thenReturn(
                Single.just(NotificationWorkExecutor.Outcome.SUCCESS));
        FcmMessageProcessor inline = withInlineExecutor(inlineExecutor);

        inline.processDataPayloadCompletable(message()).blockingAwait(5, TimeUnit.SECONDS);

        verify(inlineExecutor).execute(any(NotificationWorkRequest.class));
        verify(notificationWorkScheduler).enqueue(any(NotificationWorkRequest.class));
    }

    @Test
    public void inlineMessageRetryKeepsSingleDurableBackupQueued() {
        NotificationWorkExecutor inlineExecutor = mock(NotificationWorkExecutor.class);
        when(inlineExecutor.execute(any())).thenReturn(
                Single.just(NotificationWorkExecutor.Outcome.RETRY));
        FcmMessageProcessor inline = withInlineExecutor(inlineExecutor);

        inline.processDataPayloadCompletable(message()).blockingAwait(5, TimeUnit.SECONDS);

        verify(inlineExecutor).execute(any(NotificationWorkRequest.class));
        verify(notificationWorkScheduler, org.mockito.Mockito.times(1))
                .enqueue(any(NotificationWorkRequest.class));
    }

    private FcmMessageProcessor withInlineExecutor(NotificationWorkExecutor executor) {
        return new FcmMessageProcessor(
                callManager, context, launcher, reminderPushEvents, tokenRefresher, tokenStore,
                moshi, notificationAdmission, notificationWorkScheduler,
                foregroundConversationTracker, appVisibility, streakNotifications, social,
                null, null, null, null, executor, com.nexachat.BuildConfig.VERSION_CODE,
                Schedulers.io(), clock::get);
    }

    @Test
    public void ignoresUnknownAndMalformedPayloads() {
        processor.processDataPayload(Map.of("type", "UNRECOGNIZED"));
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_CALL_INVITE,
                "callId", " ",
                "conversationId", "conversation-1",
                "callerId", "caller-1",
                "recipientId", RECIPIENT_ID,
                "timestamp", "not-a-timestamp",
                "ringExpiresAt", String.valueOf(clock.get() + 45_000L)));
        processor.processDataPayload(Map.of("type", FcmMessageProcessor.TYPE_NEW_MESSAGE));
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_NEW_MESSAGE,
                "conversationId", "conversation-1",
                "messageId", "message-1",
                "seq", "zero"));

        verifyNoIncomingAdmission();
        verify(notificationWorkScheduler, never()).enqueue(any());
    }

    @Test
    public void reminderWithoutRecipientFailsClosed() {
        java.util.List<String> refreshed = new java.util.ArrayList<>();
        io.reactivex.rxjava3.disposables.Disposable subscription =
                reminderPushEvents.conversationIds().subscribe(refreshed::add);
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_REMINDER,
                "reminderId", "reminder-1",
                "conversationId", "conversation-1",
                "occurrence", "0123456789abcdef0123456789abcdef",
                "repeat", "WEEKLY"));

        org.junit.Assert.assertEquals(java.util.List.of(), refreshed);
        subscription.dispose();
        verifyNoIncomingAdmission();
        verify(notificationWorkScheduler, never()).enqueue(any());
    }

    @Test
    public void reminderWithoutOccurrenceTimeFailsClosed() {
        java.util.List<String> refreshed = new java.util.ArrayList<>();
        io.reactivex.rxjava3.disposables.Disposable subscription =
                reminderPushEvents.conversationIds().subscribe(refreshed::add);
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_REMINDER,
                "recipientId", RECIPIENT_ID,
                "reminderId", "reminder-1",
                "conversationId", "conversation-1"));

        org.junit.Assert.assertTrue(refreshed.isEmpty());
        subscription.dispose();
        verify(notificationWorkScheduler, never()).enqueue(any());
    }

    @Test
    public void admittedReminderSchedulesItsSpecificOccurrence() {
        appVisibility.onActivityStarted(mock(Activity.class));
        java.util.List<String> refreshed = new java.util.ArrayList<>();
        io.reactivex.rxjava3.disposables.Disposable subscription =
                reminderPushEvents.conversationIds().subscribe(refreshed::add);
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_REMINDER,
                "reminderId", "reminder-1",
                "conversationId", "conversation-1",
                "recipientId", RECIPIENT_ID,
                "occurrence", "0123456789abcdef0123456789abcdef",
                "repeat", "WEEKLY"));
        org.junit.Assert.assertEquals(java.util.List.of("conversation-1"), refreshed);
        org.mockito.ArgumentCaptor<NotificationWorkRequest> request =
                org.mockito.ArgumentCaptor.forClass(NotificationWorkRequest.class);
        verify(notificationWorkScheduler).enqueue(request.capture());
        org.junit.Assert.assertEquals(
                "rem:" + RECIPIENT_ID + ":" + SESSION_EPOCH
                        + ":reminder-1:0123456789abcdef0123456789abcdef",
                request.getValue().uniqueWorkName());
        subscription.dispose();
    }

    @Test
    public void streakReminderPostsForTheSignedInAccount() {
        appVisibility.onActivityStarted(mock(Activity.class));
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_STREAK_REMINDER,
                "recipientId", RECIPIENT_ID,
                "conversationId", "conversation-1",
                "peerName", "An",
                "count", "5"));

        verify(streakNotifications).show(RECIPIENT_ID, SESSION_EPOCH, "conversation-1", "An", 5);
        verify(notificationAdmission).admitPush(RECIPIENT_ID, "conversation-1");
        verify(notificationWorkScheduler, never()).enqueue(any());
        verify(notificationAdmission, never()).admitCurrentSession(anyString());
    }

    @Test
    public void streakReminderIsSkippedWhileTheConversationIsOpen() {
        when(foregroundConversationTracker.isForegroundConversation("conversation-1"))
                .thenReturn(true);

        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_STREAK_REMINDER,
                "recipientId", RECIPIENT_ID,
                "conversationId", "conversation-1",
                "peerName", "An",
                "count", "5"));

        verify(streakNotifications, never()).show(
                anyString(), anyLong(), anyString(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    public void streakReminderWithOtherRecipientFailsClosed() {
        when(notificationAdmission.admitPush("other-account", "conversation-1"))
                .thenReturn(Maybe.empty());

        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_STREAK_REMINDER,
                "recipientId", "other-account",
                "conversationId", "conversation-1",
                "peerName", "An",
                "count", "5"));

        verify(streakNotifications, never()).show(
                anyString(), anyLong(), anyString(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    public void streakReminderWithoutRecipientFailsClosed() {
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_STREAK_REMINDER,
                "conversationId", "conversation-1",
                "peerName", "An",
                "count", "5"));

        verify(notificationAdmission, never()).admitPush(anyString(), anyString());
        verify(streakNotifications, never()).show(
                anyString(), anyLong(), anyString(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    public void streakReminderWithoutConversationFailsClosed() {
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_STREAK_REMINDER,
                "recipientId", RECIPIENT_ID,
                "peerName", "An",
                "count", "5"));

        verify(notificationAdmission, never()).admitPush(anyString(), anyString());
        verify(notificationAdmission, never()).admitCurrentSession(any());
        verify(streakNotifications, never()).show(
                anyString(), anyLong(), anyString(), any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    public void streakReminderAcceptsReminderSizedPayload() {
        String peerName = "A".repeat(300);

        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_STREAK_REMINDER,
                "recipientId", RECIPIENT_ID,
                "conversationId", "conversation-1",
                "peerName", peerName,
                "count", "12"));

        verify(streakNotifications).show(RECIPIENT_ID, SESSION_EPOCH, "conversation-1", peerName, 12);
    }

    @Test
    public void streakReminderWithMalformedCountStillPosts() {
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_STREAK_REMINDER,
                "recipientId", RECIPIENT_ID,
                "conversationId", "conversation-1",
                "peerName", "An",
                "count", "many"));

        verify(streakNotifications).show(RECIPIENT_ID, SESSION_EPOCH, "conversation-1", "An", 0);
    }

    @Test
    public void adminTestPushPostsOnlyAfterRecipientBoundAdmission() {
        Map<String, String> payload = Map.of(
                "type", FcmMessageProcessor.TYPE_ADMIN_TEST_PUSH,
                "recipientId", RECIPIENT_ID,
                "historyId", "history-1",
                "title", "Test notification",
                "body", "Hello from admin");
        try (org.mockito.MockedStatic<AdminTestNotifications> admin =
                     mockStatic(AdminTestNotifications.class)) {
            processor.processDataPayload(payload);

            verify(notificationAdmission).admitAudience(RECIPIENT_ID);
            admin.verify(() -> AdminTestNotifications.show(
                    org.mockito.ArgumentMatchers.eq(context),
                    org.mockito.ArgumentMatchers.eq(payload)));
        }
    }

    @Test
    public void adminTestPushWithoutRecipientFailsClosed() {
        try (org.mockito.MockedStatic<AdminTestNotifications> admin =
                     mockStatic(AdminTestNotifications.class)) {
            processor.processDataPayload(Map.of(
                    "type", FcmMessageProcessor.TYPE_ADMIN_TEST_PUSH,
                    "historyId", "history-1",
                    "title", "Test notification",
                    "body", "Hello from admin"));

            verify(notificationAdmission, never()).admitAudience(anyString());
            admin.verify(() -> AdminTestNotifications.show(
                    org.mockito.ArgumentMatchers.any(Context.class),
                    org.mockito.ArgumentMatchers.anyMap()), never());
        }
    }

    @Test
    public void ignoresPayloadsOver512Utf8Bytes() {
        processor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_CALL_INVITE,
                "callId", "call-id",
                "conversationId", "conversation-id",
                "callerId", "caller-id",
                "callerName", "x".repeat(600)));

        verifyNoIncomingAdmission();
        verify(notificationWorkScheduler, never()).enqueue(any());
    }

    @Test
    public void processDataPayloadCompletableWaitsUntilAsyncCallAdmissionCompletes() {
        io.reactivex.rxjava3.schedulers.TestScheduler testScheduler =
                new io.reactivex.rxjava3.schedulers.TestScheduler();
        FcmMessageProcessor asyncProcessor = new FcmMessageProcessor(
                callManager,
                context,
                launcher,
                reminderPushEvents,
                tokenRefresher,
                tokenStore,
                moshi,
                notificationAdmission,
                notificationWorkScheduler,
                foregroundConversationTracker,
                streakNotifications,
                testScheduler,
                clock::get);

        long startedAt = clock.get();
        long deadline = startedAt + 45_000L;
        io.reactivex.rxjava3.observers.TestObserver<Void> observer =
                asyncProcessor.processDataPayloadCompletable(
                        callInvite("call-async", RECIPIENT_ID, startedAt, deadline)).test();

        observer.assertNotComplete();
        verifyNoLaunch();

        testScheduler.triggerActions();
        observer.assertComplete();
        verify(launcher).launch(
                "call-async", "conv-200", "user-alice", "Alice", startedAt,
                RECIPIENT_ID, deadline, SESSION_EPOCH, CallMediaType.AUDIO);
    }

    @Test
    public void groupCallStartedUpdatesStoreAndEmitsInAppWhenVisibleAndEndedClearsIt() {
        var store = new com.nexachat.feature.groupcall.model.GroupCallEvents();
        var ledger = new com.nexachat.feature.groupcall.model.GroupCallAlertLedger(clock::get);
        var visibility = mock(NotificationAppVisibility.class);
        when(visibility.isVisible()).thenReturn(true);
        var gcProcessor = new FcmMessageProcessor(
                callManager, context, launcher, reminderPushEvents, tokenRefresher, tokenStore,
                moshi, notificationAdmission, notificationWorkScheduler,
                foregroundConversationTracker, visibility, streakNotifications, null,
                store, ledger, Schedulers.trampoline(), clock::get);
        var alerts = store.observeIncomingAlerts().test();

        long now = clock.get();
        gcProcessor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_GROUP_CALL_STARTED,
                "recipientId", RECIPIENT_ID,
                "conversationId", "conv-grp",
                "starterId", "user-alice",
                "starterName", "Alice",
                "groupName", "Design Team",
                "video", "true",
                "participants", "1",
                "timestamp", String.valueOf(now),
                "expiresAt", String.valueOf(now + 90_000L)));

        var active = store.get("conv-grp");
        org.junit.Assert.assertNotNull(active);
        org.junit.Assert.assertTrue(active.isActive());
        org.junit.Assert.assertTrue(active.isVideo());
        org.junit.Assert.assertEquals(1, active.getParticipants());
        alerts.assertValueCount(1);

        // Expired push is ignored
        gcProcessor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_GROUP_CALL_STARTED,
                "recipientId", RECIPIENT_ID,
                "conversationId", "conv-expired",
                "timestamp", String.valueOf(now - 120_000L),
                "expiresAt", String.valueOf(now - 1_000L)));
        org.junit.Assert.assertNull(store.get("conv-expired"));

        // Wrong recipient is ignored
        gcProcessor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_GROUP_CALL_STARTED,
                "recipientId", "other-user",
                "conversationId", "conv-other",
                "timestamp", String.valueOf(now),
                "expiresAt", String.valueOf(now + 90_000L)));
        org.junit.Assert.assertNull(store.get("conv-other"));

        // Viewing the group suppresses the in-app alert while still updating store
        when(foregroundConversationTracker.isForegroundConversation("conv-fg")).thenReturn(true);
        gcProcessor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_GROUP_CALL_STARTED,
                "recipientId", RECIPIENT_ID,
                "conversationId", "conv-fg",
                "timestamp", String.valueOf(now),
                "expiresAt", String.valueOf(now + 90_000L)));
        org.junit.Assert.assertNotNull(store.get("conv-fg"));
        alerts.assertValueCount(1);

        // Ended clears active state
        gcProcessor.processDataPayload(Map.of(
                "type", FcmMessageProcessor.TYPE_GROUP_CALL_ENDED,
                "recipientId", RECIPIENT_ID,
                "conversationId", "conv-grp",
                "timestamp", String.valueOf(now + 5_000L)));
        org.junit.Assert.assertNull(store.get("conv-grp"));
    }

    private Map<String, String> callInvite(
            String callId, String recipientId, long startedAtMs, long ringExpiresAtMs) {
        Map<String, String> data = new HashMap<>();
        data.put("type", FcmMessageProcessor.TYPE_CALL_INVITE);
        data.put("callId", callId);
        data.put("conversationId", "conv-200");
        data.put("callerId", "user-alice");
        data.put("callerName", "Alice");
        data.put("timestamp", String.valueOf(startedAtMs));
        data.put("recipientId", recipientId);
        data.put("ringExpiresAt", String.valueOf(ringExpiresAtMs));
        return data;
    }

    private static CallSession incomingSession(
            String callId,
            String conversationId,
            String callerId,
            String callerName,
            long startedAtMs) {
        return new CallSession(callId, conversationId, callerId, callerName,
                CallSession.Direction.INCOMING, CallState.PENDING_INCOMING, null,
                startedAtMs, null, false, false);
    }

    private void verifyNoIncomingAdmission() {
        verify(callManager, never()).admitIncomingPush(
                anyString(), anyString(), anyString(), anyString(), anyLong(),
                anyString(), anyLong(), anyLong(), any(CallMediaType.class), any(BooleanSupplier.class));
        verifyNoLaunch();
    }

    private void verifyNoLaunch() {
        verify(launcher, never()).launch(
                anyString(), anyString(), anyString(), anyString(), anyLong(),
                anyString(), anyLong(), anyLong(), any(CallMediaType.class));
    }

    private static String jwt(String userId) {
        String payload = "{\"sub\":\"" + userId + "\"}";
        return "e30." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8)) + ".signature";
    }
}
