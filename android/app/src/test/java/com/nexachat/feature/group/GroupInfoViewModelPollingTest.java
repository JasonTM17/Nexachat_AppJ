package com.nexachat.feature.group;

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
import com.nexachat.data.ConversationRepository;
import com.nexachat.data.MessageRepository;
import com.nexachat.feature.groupcall.GroupCallActiveDto;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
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

    private void advance(long millis) {
        timer.advanceTimeBy(millis, TimeUnit.MILLISECONDS);
        timer.triggerActions();
    }
}
