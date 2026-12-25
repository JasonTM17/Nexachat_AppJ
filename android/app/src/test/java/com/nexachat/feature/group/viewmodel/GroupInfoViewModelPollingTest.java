package com.nexachat.feature.group.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.core.network.stomp.ChatEvent;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import com.nexachat.feature.groupcall.model.GroupCallEvents;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import com.nexachat.feature.group.dto.GroupInfoDto;
import com.nexachat.feature.group.repository.GroupInfoRepository;
/** Verifies active-call polling cadence, cancellation, and error retention in group info. */
public final class GroupInfoViewModelPollingTest {
    private static final String CONVERSATION = "conv-1";

    @Rule public final InstantTaskExecutorRule instantExecutor = new InstantTaskExecutorRule();

    private final TestScheduler timer = new TestScheduler();
    private GroupInfoRepository groups;
    private GroupInfoViewModel model;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxJavaPlugins.setComputationSchedulerHandler(ignored -> timer);
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        groups = mock(GroupInfoRepository.class);
        ConversationRepository conversations = mock(ConversationRepository.class);
        MessageRepository messages = mock(MessageRepository.class);
        when(messages.pinsFlow(CONVERSATION)).thenReturn(Flowable.never());
        when(conversations.conversationFlow(CONVERSATION)).thenReturn(Flowable.never());
        model = new GroupInfoViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION)),
                groups, conversations, messages);
    }

    @After
    public void tearDown() {
        if (model != null) model.stopActiveCallPolling();
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test
    public void pollingRefreshesImmediatelyThenEveryThreeSeconds() {
        when(groups.activeCall(CONVERSATION)).thenReturn(
                Single.just(new GroupCallActiveDto(true, 2, true)),
                Single.just(new GroupCallActiveDto(true, 3, false)),
                Single.just(GroupCallActiveDto.inactive()));

        model.startActiveCallPolling();

        verify(groups, times(1)).activeCall(CONVERSATION);
        assertEquals(2, model.activeCall().getValue().getParticipants());
        assertTrue(model.activeCall().getValue().isVideo());

        advance(3000L);
        verify(groups, times(2)).activeCall(CONVERSATION);
        assertEquals(3, model.activeCall().getValue().getParticipants());
        assertFalse(model.activeCall().getValue().isVideo());

        advance(3000L);
        verify(groups, times(3)).activeCall(CONVERSATION);
        assertFalse(model.activeCall().getValue().isActive());
    }

    @Test
    public void stopCancelsTickerAndIgnoresInFlightResult() {
        SingleSubject<GroupCallActiveDto> pending = SingleSubject.create();
        when(groups.activeCall(CONVERSATION)).thenReturn(pending);

        model.startActiveCallPolling();
        verify(groups, times(1)).activeCall(CONVERSATION);
        model.stopActiveCallPolling();

        pending.onSuccess(new GroupCallActiveDto(true, 1, false));
        assertNull(model.activeCall().getValue());

        advance(9000L);
        verify(groups, times(1)).activeCall(CONVERSATION);
    }

    @Test
    public void completedPollsDoNotAccumulateInTheSubscriptionBag() {
        when(groups.activeCall(CONVERSATION))
                .thenReturn(Single.just(new GroupCallActiveDto(true, 2, false)));

        model.startActiveCallPolling();
        for (int i = 0; i < 5; i++) {
            advance(3000L);
        }

        verify(groups, times(6)).activeCall(CONVERSATION);
        assertEquals("settled active-call polls must not accumulate while polling runs",
                0, model.pollingDisposableCount());
    }

    @Test
    public void stopDisposesTheInFlightPollRequest() {
        SingleSubject<GroupCallActiveDto> pending = SingleSubject.create();
        when(groups.activeCall(CONVERSATION)).thenReturn(pending);

        model.startActiveCallPolling();
        assertTrue(pending.hasObservers());

        model.stopActiveCallPolling();
        assertFalse("stopping polling must dispose the in-flight active-call request",
                pending.hasObservers());
        assertEquals(0, model.pollingDisposableCount());
    }

    @Test
    public void restartPollingRefreshesImmediatelyAgain() {
        when(groups.activeCall(CONVERSATION)).thenReturn(
                Single.just(new GroupCallActiveDto(true, 1, false)),
                Single.just(new GroupCallActiveDto(true, 4, true)));

        model.startActiveCallPolling();
        model.stopActiveCallPolling();
        model.startActiveCallPolling();

        verify(groups, times(2)).activeCall(CONVERSATION);
        assertEquals(4, model.activeCall().getValue().getParticipants());
        assertTrue(model.activeCall().getValue().isVideo());
    }

    @Test
    public void pollErrorKeepsLastKnownStatusUntilNextSuccess() {
        when(groups.activeCall(CONVERSATION)).thenReturn(
                Single.just(new GroupCallActiveDto(true, 2, true)),
                Single.<GroupCallActiveDto>error(new IOException("offline")),
                Single.just(GroupCallActiveDto.inactive()));

        model.startActiveCallPolling();
        assertTrue(model.activeCall().getValue().isActive());

        advance(3000L);
        assertTrue("transient poll errors must not hide an active room",
                model.activeCall().getValue().isActive());
        assertEquals(2, model.activeCall().getValue().getParticipants());

        advance(3000L);
        assertFalse(model.activeCall().getValue().isActive());
    }

    @Test
    public void inFlightPollSkipsOverlappingTick() {
        SingleSubject<GroupCallActiveDto> pending = SingleSubject.create();
        when(groups.activeCall(CONVERSATION)).thenReturn(
                pending, Single.just(new GroupCallActiveDto(true, 5, false)));

        model.startActiveCallPolling();
        advance(3000L);
        verify(groups, times(1)).activeCall(CONVERSATION);

        pending.onSuccess(new GroupCallActiveDto(true, 2, true));
        advance(3000L);
        verify(groups, times(2)).activeCall(CONVERSATION);
        assertEquals(5, model.activeCall().getValue().getParticipants());
    }

    @Test
    public void missingConversationNeverPolls() {
        GroupInfoRepository unused = mock(GroupInfoRepository.class);
        GroupInfoViewModel empty = new GroupInfoViewModel(
                new SavedStateHandle(), unused, mock(ConversationRepository.class),
                mock(MessageRepository.class));

        empty.startActiveCallPolling();

        verify(unused, never()).activeCall(anyString());
        empty.stopActiveCallPolling();
    }

    @Test
    public void connectedStompReconcilesEveryThirtySecondsInsteadOfThree() {
        BehaviorProcessor<Boolean> realtime = BehaviorProcessor.createDefault(true);
        when(groups.activeCall(CONVERSATION))
                .thenReturn(Single.just(new GroupCallActiveDto(true, 2, false)));
        model = modelWithRealtime(realtime, null);

        model.startActiveCallPolling();
        verify(groups, times(1)).activeCall(CONVERSATION);

        advance(3000L);
        verify(groups, times(1)).activeCall(CONVERSATION);
        advance(26_999L);
        verify(groups, times(1)).activeCall(CONVERSATION);
        advance(1L);
        verify(groups, times(2)).activeCall(CONVERSATION);
        advance(30_000L);
        verify(groups, times(3)).activeCall(CONVERSATION);
    }

    @Test
    public void disconnectedStompKeepsThreeSecondFallback() {
        BehaviorProcessor<Boolean> realtime = BehaviorProcessor.createDefault(false);
        when(groups.activeCall(CONVERSATION))
                .thenReturn(Single.just(GroupCallActiveDto.inactive()));
        model = modelWithRealtime(realtime, null);

        model.startActiveCallPolling();
        verify(groups, times(1)).activeCall(CONVERSATION);
        advance(3000L);
        verify(groups, times(2)).activeCall(CONVERSATION);
        advance(3000L);
        verify(groups, times(3)).activeCall(CONVERSATION);
    }

    @Test
    public void reconnectReconcilesImmediatelyThenResumesThirtySecondCadence() {
        BehaviorProcessor<Boolean> realtime = BehaviorProcessor.createDefault(false);
        when(groups.activeCall(CONVERSATION))
                .thenReturn(Single.just(new GroupCallActiveDto(true, 1, false)));
        model = modelWithRealtime(realtime, null);

        model.startActiveCallPolling();
        advance(3000L);
        verify(groups, times(2)).activeCall(CONVERSATION);

        realtime.onNext(true);
        verify(groups, times(3)).activeCall(CONVERSATION);

        advance(3000L);
        verify(groups, times(3)).activeCall(CONVERSATION);
        advance(26_999L);
        verify(groups, times(3)).activeCall(CONVERSATION);
        advance(1L);
        verify(groups, times(4)).activeCall(CONVERSATION);

        // Repeated connected notifications never add duplicate timers or polls.
        realtime.onNext(true);
        advance(30_000L);
        verify(groups, times(5)).activeCall(CONVERSATION);
    }

    @Test
    public void disconnectSwitchesBackToThreeSecondFallback() {
        BehaviorProcessor<Boolean> realtime = BehaviorProcessor.createDefault(true);
        when(groups.activeCall(CONVERSATION))
                .thenReturn(Single.just(new GroupCallActiveDto(true, 2, true)));
        model = modelWithRealtime(realtime, null);

        model.startActiveCallPolling();
        advance(30_000L);
        verify(groups, times(2)).activeCall(CONVERSATION);

        realtime.onNext(false);
        // Disconnect switches to the 3 s fallback without an immediate request.
        verify(groups, times(2)).activeCall(CONVERSATION);
        advance(3000L);
        verify(groups, times(3)).activeCall(CONVERSATION);
        advance(3000L);
        verify(groups, times(4)).activeCall(CONVERSATION);
    }

    @Test
    public void realtimeGroupCallEventUpdatesStatusImmediatelyWithoutPolling() {
        PublishProcessor<ChatEvent> realtimeEvents = PublishProcessor.create();
        when(groups.activeCall(CONVERSATION)).thenReturn(Single.just(GroupCallActiveDto.inactive()));
        model = modelWithRealtime(BehaviorProcessor.createDefault(true), null, realtimeEvents);

        model.startActiveCallPolling();
        verify(groups, times(1)).activeCall(CONVERSATION);
        assertFalse(model.activeCall().getValue().isActive());

        realtimeEvents.onNext(groupCallEvent(CONVERSATION, true, 4, true, false));
        assertTrue(model.activeCall().getValue().isActive());
        assertEquals(4, model.activeCall().getValue().getParticipants());
        assertTrue(model.activeCall().getValue().isVideo());
        // The realtime event must not trigger an HTTP reconcile.
        verify(groups, times(1)).activeCall(CONVERSATION);

        realtimeEvents.onNext(groupCallEvent("another-conversation", true, 9, true, false));
        assertEquals("events for other conversations are ignored",
                4, model.activeCall().getValue().getParticipants());

        realtimeEvents.onNext(groupCallEvent(CONVERSATION, false, 0, false, true));
        assertFalse(model.activeCall().getValue().isActive());
        verify(groups, times(1)).activeCall(CONVERSATION);

        // The event update leaves the single 30 s reconciliation timer untouched.
        advance(29_999L);
        verify(groups, times(1)).activeCall(CONVERSATION);
        advance(1L);
        verify(groups, times(2)).activeCall(CONVERSATION);
    }

    @Test
    public void realtimeEventBeforeStartIsIgnoredAfterStop() {
        PublishProcessor<ChatEvent> realtimeEvents = PublishProcessor.create();
        when(groups.activeCall(CONVERSATION)).thenReturn(Single.just(GroupCallActiveDto.inactive()));
        model = modelWithRealtime(BehaviorProcessor.createDefault(true), null, realtimeEvents);
        model.startActiveCallPolling();
        model.stopActiveCallPolling();

        realtimeEvents.onNext(groupCallEvent(CONVERSATION, true, 4, true, false));
        assertFalse(model.activeCall().getValue().isActive());
        advance(60_000L);
        verify(groups, times(1)).activeCall(CONVERSATION);
    }

    @Test
    public void knownRealtimeCallAppliesBeforeFirstPollCompletes() {
        GroupCallEvents events = new GroupCallEvents();
        events.updateCall(CONVERSATION, true, 3, false);
        SingleSubject<GroupCallActiveDto> pending = SingleSubject.create();
        when(groups.activeCall(CONVERSATION)).thenReturn(pending);
        model = modelWithRealtime(BehaviorProcessor.createDefault(true), events);

        model.startActiveCallPolling();

        assertTrue(model.activeCall().getValue().isActive());
        assertEquals(3, model.activeCall().getValue().getParticipants());
        pending.onSuccess(new GroupCallActiveDto(true, 5, true));
        assertEquals(5, model.activeCall().getValue().getParticipants());
    }

    @Test
    public void repeatedStartDoesNotDuplicateTimersOrRealtimeSubscriptions() {
        BehaviorProcessor<Boolean> realtime = BehaviorProcessor.createDefault(true);
        when(groups.activeCall(CONVERSATION))
                .thenReturn(Single.just(new GroupCallActiveDto(true, 2, false)));
        model = modelWithRealtime(realtime, new GroupCallEvents());

        model.startActiveCallPolling();
        model.startActiveCallPolling();
        verify(groups, times(1)).activeCall(CONVERSATION);

        advance(30_000L);
        verify(groups, times(2)).activeCall(CONVERSATION);
        realtime.onNext(false);
        advance(3000L);
        verify(groups, times(3)).activeCall(CONVERSATION);
        advance(3000L);
        verify(groups, times(4)).activeCall(CONVERSATION);
    }

    @Test
    public void refreshWhileVisibleReconcilesActiveCallOnce() {
        when(groups.load(CONVERSATION)).thenReturn(Single.just(new GroupInfoDto()));
        when(groups.activeCall(CONVERSATION))
                .thenReturn(Single.just(new GroupCallActiveDto(true, 2, false)));
        MessageRepository messages = mock(MessageRepository.class);
        when(messages.pinsFlow(CONVERSATION)).thenReturn(Flowable.never());
        when(messages.refreshPins(CONVERSATION))
                .thenReturn(Single.just(new com.nexachat.core.common.Result.Success<>(
                        com.nexachat.core.common.Unit.INSTANCE)));
        ConversationRepository conversations = mock(ConversationRepository.class);
        when(conversations.conversationFlow(CONVERSATION)).thenReturn(Flowable.never());
        model = new GroupInfoViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION)),
                groups, conversations, messages,
                null, BehaviorProcessor.createDefault(true));

        model.startActiveCallPolling();
        verify(groups, times(1)).activeCall(CONVERSATION);
        model.refresh();
        verify(groups, times(2)).activeCall(CONVERSATION);
    }

    @Test
    public void clearingViewModelStopsTickerAndRealtimeUpdates() {
        BehaviorProcessor<Boolean> realtime = BehaviorProcessor.createDefault(false);
        when(groups.activeCall(CONVERSATION))
                .thenReturn(Single.just(new GroupCallActiveDto(true, 2, false)));
        model = modelWithRealtime(realtime, new GroupCallEvents());

        model.startActiveCallPolling();
        verify(groups, times(1)).activeCall(CONVERSATION);
        model.onCleared();

        advance(60_000L);
        verify(groups, times(1)).activeCall(CONVERSATION);
        realtime.onNext(true);
        advance(60_000L);
        verify(groups, times(1)).activeCall(CONVERSATION);
    }

    private GroupInfoViewModel modelWithRealtime(
            Flowable<Boolean> realtimeOpen, GroupCallEvents events) {
        return modelWithRealtime(realtimeOpen, events, null);
    }

    private GroupInfoViewModel modelWithRealtime(
            Flowable<Boolean> realtimeOpen,
            GroupCallEvents events,
            Flowable<ChatEvent> realtimeEvents) {
        ConversationRepository conversations = mock(ConversationRepository.class);
        MessageRepository messages = mock(MessageRepository.class);
        when(messages.pinsFlow(CONVERSATION)).thenReturn(Flowable.never());
        when(conversations.conversationFlow(CONVERSATION)).thenReturn(Flowable.never());
        return new GroupInfoViewModel(
                new SavedStateHandle(Map.of("conversationId", CONVERSATION)),
                groups, conversations, messages, events, realtimeOpen, realtimeEvents);
    }

    private static ChatEvent.GroupCallUpdated groupCallEvent(
            String conversationId, boolean active, int participants, boolean video,
            boolean ended) {
        return new ChatEvent.GroupCallUpdated(
                conversationId, active, participants, video, false, ended,
                null, null, null, 0L, null);
    }

    private void advance(long millis) {
        timer.advanceTimeBy(millis, TimeUnit.MILLISECONDS);
        timer.triggerActions();
    }
}
