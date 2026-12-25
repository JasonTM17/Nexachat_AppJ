package com.nexachat.notification.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import androidx.work.ListenableWorker;
import androidx.work.WorkerParameters;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.data.support.MessageMentionCodec;
import com.nexachat.data.sync.SyncEngine;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.observers.TestObserver;
import io.reactivex.rxjava3.subjects.CompletableSubject;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.Before;
import org.junit.Test;
import com.nexachat.notification.policy.ForegroundConversationTracker;
import com.nexachat.notification.policy.NotificationAdmission;
import com.nexachat.notification.policy.NotificationOccurrenceLedger;
import com.nexachat.notification.policy.NotificationWorkRequest;
public final class NotificationWorkExecutorTest {
    private static final String ACCOUNT = "account-a";
    private static final String CONVERSATION = "conversation-1";
    private static final String MESSAGE = "message-9";
    private static final long EPOCH = 4L;

    private final NotificationAdmission admission = mock(NotificationAdmission.class);
    private final SyncEngine syncEngine = mock(SyncEngine.class);
    private final MessageDao messageDao = mock(MessageDao.class);
    private final ConversationEntity conversation = mock(ConversationEntity.class);
    private final ForegroundConversationTracker foreground =
            new ForegroundConversationTracker(fakePresenceApi(), directScheduler());
    private final FakeOccurrenceLedger occurrenceLedger = new FakeOccurrenceLedger();
    private final MessageNotifications messageNotifications = mock(MessageNotifications.class);
    private final ReminderNotifications reminderNotifications = mock(ReminderNotifications.class);
    private NotificationWorkExecutor executor;
    private MessageEntity messageEntity;

    private static com.nexachat.core.network.api.PresenceApi fakePresenceApi() {
        com.nexachat.core.network.api.PresenceApi api =
                mock(com.nexachat.core.network.api.PresenceApi.class);
        lenient().when(api.report(any())).thenReturn(noopCall());
        lenient().when(api.clear()).thenReturn(noopCall());
        return api;
    }

    @SuppressWarnings("unchecked")
    private static retrofit2.Call<Void> noopCall() {
        return mock(retrofit2.Call.class);
    }

    private static java.util.concurrent.ScheduledExecutorService directScheduler() {
        return java.util.concurrent.Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "tracker-test-scheduler");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Before
    public void setUp() {
        when(admission.ensureCurrent(ACCOUNT, EPOCH, CONVERSATION)).thenReturn(Single.just(true));
        when(admission.isCurrent(ACCOUNT, EPOCH, CONVERSATION)).thenReturn(Single.just(true));
        when(admission.runIfCurrent(eq(ACCOUNT), eq(EPOCH), eq(CONVERSATION), any(Consumer.class)))
                .thenAnswer(invocation -> {
                    Consumer<ConversationEntity> publish = invocation.getArgument(3);
                    publish.accept(conversation);
                    return true;
                });
        when(syncEngine.sync()).thenReturn(Completable.complete());
        messageEntity = mock(MessageEntity.class);
        when(messageEntity.getId()).thenReturn(MESSAGE);
        when(messageEntity.getConversationId()).thenReturn(CONVERSATION);
        when(messageEntity.getSeq()).thenReturn(9L);
        when(messageEntity.getType()).thenReturn("TEXT");
        when(messageEntity.getMentionsJson()).thenReturn("[]");
        when(messageDao.byId(MESSAGE)).thenReturn(Maybe.just(messageEntity));
        when(messageDao.byIdInTransaction(MESSAGE)).thenReturn(messageEntity);
        when(messageNotifications.isEnabled()).thenReturn(true);
        when(messageNotifications.show(any())).thenReturn(true);
        when(reminderNotifications.isEnabled()).thenReturn(true);
        when(reminderNotifications.show(any())).thenReturn(true);
        executor = newExecutor();
    }

    @Test
    public void shortcutPayloadNeverTouchesTheNotificationPipeline() {
        NotificationWorkRequest request =
                NotificationWorkRequest.shortcut(ACCOUNT, EPOCH, CONVERSATION);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(request).blockingGet());

        verify(admission, never()).ensureCurrent(any(), anyLong(), any());
        verify(admission, never()).isCurrent(any(), anyLong(), any());
        verify(messageNotifications, never()).show(any());
        verify(reminderNotifications, never()).show(any());
        assertTrue(occurrenceLedger.seen.isEmpty());
    }

    @Test
    public void delayedPointerAfterReadingInForegroundDoesNotAlertWhenBackgrounded() {
        when(conversation.getLastMessageSeq()).thenReturn(9L);
        when(conversation.getUnreadCount()).thenReturn(0);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS, executor.execute(messageRequest()).blockingGet());

        verify(messageNotifications, never()).show(any());
        assertTrue(occurrenceLedger.seen.isEmpty());
    }

    @Test
    public void delayedUnreadPointerDoesAlertEvenIfThePeerHasReadIt() {
        when(conversation.getLastMessageSeq()).thenReturn(9L);
        when(conversation.getUnreadCount()).thenReturn(1);
        when(conversation.getPeerReadSeq()).thenReturn(9L);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS, executor.execute(messageRequest()).blockingGet());

        verify(messageNotifications).show(any());
    }

    @Test
    public void duplicateDeliveryProducesOneNotification() {
        NotificationWorkRequest request = messageRequest();

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS, executor.execute(request).blockingGet());
        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS, executor.execute(request).blockingGet());

        verify(messageNotifications, times(1)).show(request);
    }

    @Test
    public void failedFetchRetriesThenPublishesAfterRecovery() {
        when(syncEngine.sync()).thenReturn(
                Completable.error(new IOException("offline")), Completable.complete());

        assertEquals(NotificationWorkExecutor.Outcome.RETRY,
                executor.execute(messageRequest()).blockingGet());
        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());

        verify(messageNotifications, times(1)).show(any());
    }

    @Test
    public void recreatedWorkerKeepsTheCompletedOccurrenceDeduplicated() {
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        NotificationWorkRequest request = messageRequest();

        ListenableWorker.Result first = worker(context, request, executor).createWork().blockingGet();
        ListenableWorker.Result recreated = worker(context, request, newExecutor()).createWork().blockingGet();

        assertEquals(ListenableWorker.Result.success(), first);
        assertEquals(ListenableWorker.Result.success(), recreated);
        verify(messageNotifications, times(1)).show(any());
    }

    @Test
    public void permissionDeniedDoesNotPostOrMarkAnAlert() {
        when(messageNotifications.isEnabled()).thenReturn(false);
        when(reminderNotifications.isEnabled()).thenReturn(false);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());
        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(reminderRequest("0123456789abcdef0123456789abcdef")).blockingGet());

        verify(messageNotifications, never()).show(any());
        verify(reminderNotifications, never()).show(any());
        assertTrue(occurrenceLedger.seen.isEmpty());
    }

    @Test
    public void ordinaryMessageQueuedBeforeConfirmedMuteDoesNotPostOrMarkAnAlert()
            throws InterruptedException {
        NotificationWorkRequest request = messageRequest();
        CountDownLatch syncStarted = new CountDownLatch(1);
        CompletableSubject syncFinished = CompletableSubject.create();
        when(syncEngine.sync()).thenReturn(
                syncFinished.doOnSubscribe(ignored -> syncStarted.countDown()));

        ConversationEntity unmuted = mock(ConversationEntity.class);
        ConversationEntity muted = mock(ConversationEntity.class);
        when(muted.isMuted()).thenReturn(true);
        when(muted.getMutedUntilEpochMs()).thenReturn(null);
        AtomicReference<ConversationEntity> committedRow = new AtomicReference<>(unmuted);
        when(admission.runIfCurrent(eq(ACCOUNT), eq(EPOCH), eq(CONVERSATION), any(Consumer.class)))
                .thenAnswer(invocation -> {
                    Consumer<ConversationEntity> publish = invocation.getArgument(3);
                    publish.accept(committedRow.get());
                    return true;
                });

        TestObserver<NotificationWorkExecutor.Outcome> outcome = executor.execute(request).test();
        try {
            assertTrue("worker reached sync after initial admission",
                    syncStarted.await(5, TimeUnit.SECONDS));
            verify(admission, never()).runIfCurrent(
                    eq(ACCOUNT), eq(EPOCH), eq(CONVERSATION), any(Consumer.class));

            // The final transaction sees the committed mute after sync settles.
            committedRow.set(muted);
            syncFinished.onComplete();

            outcome.awaitDone(5, TimeUnit.SECONDS).assertResult(NotificationWorkExecutor.Outcome.SUCCESS);
            verify(admission).runIfCurrent(
                    eq(ACCOUNT), eq(EPOCH), eq(CONVERSATION), any(Consumer.class));
            verify(messageDao).byIdInTransaction(MESSAGE);
            verify(messageNotifications, never()).show(any());
            assertTrue(occurrenceLedger.seen.isEmpty());
        } finally {
            outcome.dispose();
        }
    }

    @Test
    public void exactRecipientMentionStillNotifiesAfterMute() {
        when(conversation.isMuted()).thenReturn(true);
        when(conversation.getMutedUntilEpochMs()).thenReturn(null);
        when(messageEntity.getMentionsJson()).thenReturn(MessageMentionCodec.encode(
                List.of(new MessageMention(ACCOUNT, 0, 8))));

        expectMessageAlert();
        verify(messageDao).byIdInTransaction(MESSAGE);
    }

    @Test
    public void mentionOfDifferentRecipientDoesNotBypassActiveMute() {
        when(conversation.isMuted()).thenReturn(true);
        when(conversation.getMutedUntilEpochMs()).thenReturn(Long.MAX_VALUE);
        when(messageEntity.getMentionsJson()).thenReturn(MessageMentionCodec.encode(
                List.of(new MessageMention(ACCOUNT + "-other", 0, 8))));

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());

        verify(messageNotifications, never()).show(any());
        assertTrue(occurrenceLedger.seen.isEmpty());
    }

    @Test
    public void mentionAllStillNotifiesAfterMute() {
        when(conversation.isMuted()).thenReturn(true);
        when(conversation.getMutedUntilEpochMs()).thenReturn(null);
        when(messageEntity.isMentionAll()).thenReturn(true);

        expectMessageAlert();
        verify(messageDao).byIdInTransaction(MESSAGE);
    }

    @Test
    public void expiredMuteAllowsAnOrdinaryNotification() {
        when(conversation.isMuted()).thenReturn(true);
        when(conversation.getMutedUntilEpochMs()).thenReturn(1L);

        expectMessageAlert();
        verify(messageDao, never()).byIdInTransaction(any());
    }

    @Test
    public void systemNotificationKeepsExistingDeliveryAfterMute() {
        when(conversation.isMuted()).thenReturn(true);
        when(conversation.getMutedUntilEpochMs()).thenReturn(null);
        when(messageEntity.getType()).thenReturn("SYSTEM");

        expectMessageAlert();
        verify(messageDao).byIdInTransaction(MESSAGE);
    }

    @Test
    public void reminderKeepsExistingDeliveryAfterMute() {
        when(conversation.isMuted()).thenReturn(true);
        when(conversation.getMutedUntilEpochMs()).thenReturn(null);
        NotificationWorkRequest request = reminderRequest("0123456789abcdef0123456789abcdef");

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS, executor.execute(request).blockingGet());

        verify(reminderNotifications).show(request);
        verify(messageDao, never()).byIdInTransaction(any());
        assertTrue(occurrenceLedger.seen.contains(request.occurrenceKey()));
    }

    @Test
    public void removedMembershipBetweenPushAndFetchSuppressesTheAlert() {
        when(admission.isCurrent(ACCOUNT, EPOCH, CONVERSATION))
                .thenReturn(Single.just(false));

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());

        verify(syncEngine).sync();
        verify(messageDao, never()).byId(MESSAGE);
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void finalMembershipFenceSuppressesAlertWhenAccessWasRevokedDuringPreflight() {
        when(admission.runIfCurrent(
                eq(ACCOUNT), eq(EPOCH), eq(CONVERSATION), any(java.util.function.Consumer.class)))
                .thenReturn(false);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());

        verify(messageNotifications).isEnabled();
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void accountSwitchToBRejectsTheQueuedAWork() {
        when(admission.ensureCurrent(ACCOUNT, EPOCH, CONVERSATION)).thenReturn(Single.just(false));

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());

        verify(syncEngine, never()).sync();
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void logoutThenReloginToARejectsThePriorEpochWork() {
        // The user id is unchanged; only the persisted session epoch changed.
        when(admission.ensureCurrent(ACCOUNT, EPOCH, CONVERSATION)).thenReturn(Single.just(false));

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());

        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void missingConversationHydrationFailureRetriesInsteadOfDroppingPush() {
        when(admission.ensureCurrent(ACCOUNT, EPOCH, CONVERSATION)).thenReturn(
                Single.error(new IOException("offline")), Single.just(true));

        assertEquals(NotificationWorkExecutor.Outcome.RETRY,
                executor.execute(messageRequest()).blockingGet());
        verify(syncEngine, never()).sync();
        verify(messageNotifications, never()).show(any());

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());
        verify(messageNotifications).show(any());
    }

    @Test
    public void newConversationHydratedFromInboxFetchesMissingMessageAndNotifies() {
        when(messageDao.byId(MESSAGE)).thenReturn(Maybe.empty(), Maybe.just(messageEntity));
        when(syncEngine.hydrateMessageForNotification(CONVERSATION, 9L))
                .thenReturn(Single.just(true));

        expectMessageAlert();

        verify(syncEngine).hydrateMessageForNotification(CONVERSATION, 9L);
    }

    @Test
    public void messageHydrationNetworkFailureRetriesInsteadOfDroppingTheAlert() {
        when(messageDao.byId(MESSAGE)).thenReturn(Maybe.empty());
        when(syncEngine.hydrateMessageForNotification(CONVERSATION, 9L))
                .thenReturn(Single.error(new IOException("offline")));

        assertEquals(NotificationWorkExecutor.Outcome.RETRY,
                executor.execute(messageRequest()).blockingGet());

        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void rescheduledReminderOccurrenceNotifiesAgain() {
        NotificationWorkRequest first = reminderRequest("0123456789abcdef0123456789abcdef");
        NotificationWorkRequest rescheduled = reminderRequest("fedcba9876543210fedcba9876543210");

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS, executor.execute(first).blockingGet());
        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(rescheduled).blockingGet());

        verify(reminderNotifications, times(2)).show(any());
        assertEquals(2, occurrenceLedger.seen.size());
    }

    @Test
    public void foregroundConversationSetDuringSyncSuppressesOnlyThatConversation() {
        when(syncEngine.sync()).thenReturn(Completable.fromAction(() ->
                foreground.onConversationResumed(CONVERSATION)), Completable.complete());

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());
        verify(messageNotifications, never()).show(any());
        assertTrue(occurrenceLedger.seen.isEmpty());
    }

    @Test
    public void anotherForegroundConversationDoesNotSuppressThisAlert() {
        foreground.onConversationResumed("another-conversation");

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());
        verify(messageNotifications).show(any());
        assertTrue(occurrenceLedger.seen.contains(messageRequest().occurrenceKey()));
    }

    @Test
    public void failedShowRetriesWithoutRecordingOccurrenceThenSucceeds() {
        when(messageNotifications.show(any())).thenReturn(false, true);
        NotificationWorkRequest request = messageRequest();

        assertEquals(NotificationWorkExecutor.Outcome.RETRY,
                executor.execute(request).blockingGet());
        assertTrue(occurrenceLedger.seen.isEmpty());

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(request).blockingGet());
        verify(messageNotifications, times(2)).show(request);
        assertTrue(occurrenceLedger.seen.contains(request.occurrenceKey()));
    }

    @Test
    public void failedShowForReminderRetriesWithoutRecordingOccurrence() {
        when(reminderNotifications.show(any())).thenReturn(false);
        NotificationWorkRequest request = reminderRequest("0123456789abcdef0123456789abcdef");

        assertEquals(NotificationWorkExecutor.Outcome.RETRY,
                executor.execute(request).blockingGet());
        verify(reminderNotifications).show(request);
        assertTrue(occurrenceLedger.seen.isEmpty());
    }

    @Test
    public void foregroundConversationDoesNotTriggerFetchOrAlert() {
        foreground.onConversationResumed(CONVERSATION);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());

        verify(syncEngine, never()).sync();
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void staleOlderMessageDoesNotOverwriteNewerNotification() {
        MessageEntity newer = mock(MessageEntity.class);
        when(newer.getId()).thenReturn("message-11");
        when(newer.getConversationId()).thenReturn(CONVERSATION);
        when(newer.getSeq()).thenReturn(11L);
        when(newer.getType()).thenReturn("TEXT");
        when(newer.getMentionsJson()).thenReturn("[]");
        MessageEntity older = mock(MessageEntity.class);
        when(older.getId()).thenReturn("message-10");
        when(older.getConversationId()).thenReturn(CONVERSATION);
        when(older.getSeq()).thenReturn(10L);
        when(older.getType()).thenReturn("TEXT");
        when(older.getMentionsJson()).thenReturn("[]");
        when(messageDao.byId("message-11")).thenReturn(Maybe.just(newer));
        when(messageDao.byId("message-10")).thenReturn(Maybe.just(older));
        when(messageDao.byIdInTransaction("message-11")).thenReturn(newer);
        when(messageDao.byIdInTransaction("message-10")).thenReturn(older);
        NotificationWorkRequest newerRequest = NotificationWorkRequest.message(
                ACCOUNT, EPOCH, CONVERSATION, "message-11", 11L);
        NotificationWorkRequest olderRequest = NotificationWorkRequest.message(
                ACCOUNT, EPOCH, CONVERSATION, "message-10", 10L);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(newerRequest).blockingGet());
        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(olderRequest).blockingGet());
        verify(messageNotifications, times(1)).show(any());
    }

    @Test
    public void hydrationWithoutStoredMessageRetriesInsteadOfDropping() {
        when(messageDao.byId(MESSAGE)).thenReturn(Maybe.empty());
        when(syncEngine.hydrateMessageForNotification(CONVERSATION, 9L))
                .thenReturn(Single.just(true));

        assertEquals(NotificationWorkExecutor.Outcome.RETRY,
                executor.execute(messageRequest()).blockingGet());
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void deferredMessageResolvesAudienceAndPublishes() {
        when(admission.admitAudience(ACCOUNT)).thenReturn(
                Maybe.just(new NotificationAdmission.NotificationSession(ACCOUNT, EPOCH)));
        NotificationWorkRequest deferred = NotificationWorkRequest.deferredMessage(
                ACCOUNT, CONVERSATION, MESSAGE, 9L);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(deferred).blockingGet());
        verify(messageNotifications).show(any());
        NotificationWorkRequest resolved = NotificationWorkRequest.message(
                ACCOUNT, EPOCH, CONVERSATION, MESSAGE, 9L);
        assertTrue(occurrenceLedger.seen.contains(resolved.occurrenceKey()));
    }

    @Test
    public void deferredMessageRetriesWhileAudienceIsEmpty() {
        when(admission.admitAudience(ACCOUNT)).thenReturn(Maybe.empty());
        NotificationWorkRequest deferred = NotificationWorkRequest.deferredMessage(
                ACCOUNT, CONVERSATION, MESSAGE, 9L);

        assertEquals(NotificationWorkExecutor.Outcome.RETRY,
                executor.execute(deferred).blockingGet());
        verify(messageNotifications, never()).show(any());
        assertTrue(occurrenceLedger.seen.isEmpty());
    }

    @Test
    public void deferredMessageRetriesOnAudienceReadError() {
        when(admission.admitAudience(ACCOUNT)).thenReturn(
                Maybe.error(new IOException("keystore unavailable")));
        NotificationWorkRequest deferred = NotificationWorkRequest.deferredMessage(
                ACCOUNT, CONVERSATION, MESSAGE, 9L);

        assertEquals(NotificationWorkExecutor.Outcome.RETRY,
                executor.execute(deferred).blockingGet());
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void deferredMessageStaysSilentForTheOpenConversation() {
        foreground.onConversationResumed(CONVERSATION);
        NotificationWorkRequest deferred = NotificationWorkRequest.deferredMessage(
                ACCOUNT, CONVERSATION, MESSAGE, 9L);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(deferred).blockingGet());
        verify(admission, never()).admitAudience(any());
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void alreadyDeliveredMessageSkipsSyncHydrationAndPublish() {
        NotificationWorkRequest request = messageRequest();
        occurrenceLedger.seen.add(request.occurrenceKey());

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(request).blockingGet());

        verify(admission, never()).ensureCurrent(any(), anyLong(), any());
        verify(syncEngine, never()).sync();
        verify(syncEngine, never()).hydrateMessageForNotification(any(), anyLong());
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void staleOlderMessageSkipsSyncAndPublishBeforeHydration() {
        occurrenceLedger.highestSeq.put(ACCOUNT + "\n" + CONVERSATION, 12L);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(messageRequest()).blockingGet());

        verify(admission, never()).ensureCurrent(any(), anyLong(), any());
        verify(syncEngine, never()).sync();
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void staleDeferredMessageSkipsAudienceLookupAndSync() {
        occurrenceLedger.highestSeq.put(ACCOUNT + "\n" + CONVERSATION, 12L);
        NotificationWorkRequest deferred = NotificationWorkRequest.deferredMessage(
                ACCOUNT, CONVERSATION, MESSAGE, 9L);

        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS,
                executor.execute(deferred).blockingGet());

        verify(admission, never()).admitAudience(any());
        verify(syncEngine, never()).sync();
        verify(messageNotifications, never()).show(any());
    }

    @Test
    public void workerRetriesUntilAttemptCapThenFailsForRetryAndErrors() {
        NotificationWorkRequest request = messageRequest();
        NotificationWorkExecutor retrying = mock(NotificationWorkExecutor.class);
        when(retrying.execute(any())).thenReturn(Single.just(NotificationWorkExecutor.Outcome.RETRY));
        Context context = mock(Context.class);

        assertEquals(ListenableWorker.Result.retry(),
                worker(context, request, retrying, 0).createWork().blockingGet());
        assertEquals(ListenableWorker.Result.retry(),
                worker(context, request, retrying, 11).createWork().blockingGet());
        assertEquals(ListenableWorker.Result.failure(),
                worker(context, request, retrying, 12).createWork().blockingGet());

        NotificationWorkExecutor failing = mock(NotificationWorkExecutor.class);
        when(failing.execute(any())).thenReturn(Single.error(new IOException("boom")));
        assertEquals(ListenableWorker.Result.retry(),
                worker(context, request, failing, 11).createWork().blockingGet());
        assertEquals(ListenableWorker.Result.failure(),
                worker(context, request, failing, 12).createWork().blockingGet());
        assertEquals(ListenableWorker.Result.retry(),
                worker(context, request, null, 0).createWork().blockingGet());
        assertEquals(ListenableWorker.Result.failure(),
                worker(context, request, null, 12).createWork().blockingGet());
    }

    private void expectMessageAlert() {
        NotificationWorkRequest request = messageRequest();
        assertEquals(NotificationWorkExecutor.Outcome.SUCCESS, executor.execute(request).blockingGet());
        verify(messageNotifications).show(request);
        assertTrue(occurrenceLedger.seen.contains(request.occurrenceKey()));
    }

    private NotificationWorkExecutor newExecutor() {
        return new NotificationWorkExecutor(admission, syncEngine, messageDao, foreground,
                occurrenceLedger, messageNotifications, reminderNotifications);
    }

    private static MessageNotificationWorker worker(
            Context context, NotificationWorkRequest request, NotificationWorkExecutor executor) {
        return worker(context, request, executor, 0);
    }

    private static MessageNotificationWorker worker(
            Context context, NotificationWorkRequest request, NotificationWorkExecutor executor,
            int runAttemptCount) {
        WorkerParameters parameters = mock(WorkerParameters.class);
        when(parameters.getInputData()).thenReturn(request.toData());
        when(parameters.getRunAttemptCount()).thenReturn(runAttemptCount);
        return new MessageNotificationWorker(context, parameters, executor);
    }

    private static NotificationWorkRequest messageRequest() {
        return NotificationWorkRequest.message(ACCOUNT, EPOCH, CONVERSATION, MESSAGE, 9L);
    }

    private static NotificationWorkRequest reminderRequest(String occurrence) {
        return NotificationWorkRequest.reminder(
                ACCOUNT, EPOCH, CONVERSATION, "reminder-2", occurrence);
    }

    private static final class FakeOccurrenceLedger implements NotificationOccurrenceLedger {
        private final Set<String> seen = new HashSet<>();
        private final java.util.Map<String, Long> highestSeq = new java.util.HashMap<>();

        @Override
        public synchronized boolean deliverOnce(String key, java.util.function.BooleanSupplier publish) {
            if (seen.contains(key)) return true;
            if (!publish.getAsBoolean()) return false;
            seen.add(key);
            return true;
        }

        @Override
        public synchronized boolean isDelivered(String key) {
            return seen.contains(key);
        }

        @Override
        public synchronized boolean isMessageDelivered(
                String recipientId, String conversationId, long sequence) {
            Long highest = highestSeq.get(recipientId + "\n" + conversationId);
            return highest != null && highest >= sequence;
        }

        @Override
        public synchronized boolean deliverMessageOnce(
                String recipientId, String conversationId, long sequence, String occurrenceKey,
                java.util.function.BooleanSupplier publish) {
            String scope = recipientId + "\n" + conversationId;
            Long highest = highestSeq.get(scope);
            if (highest != null && highest >= sequence) return true;
            boolean delivered = deliverOnce(occurrenceKey, publish);
            if (delivered && (highest == null || sequence > highest)) {
                highestSeq.put(scope, sequence);
            }
            return delivered;
        }
    }
}
