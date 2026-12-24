package com.nexachat.feature.activity.viewmodel;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.ViewModelStore;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.CompletableSubject;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.io.IOException;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import com.nexachat.feature.activity.model.ActivityNotificationTarget;
import com.nexachat.feature.activity.model.ActivityRow;
import com.nexachat.feature.activity.repository.ActivityRepository;
public final class ActivityViewModelTest {
    @Rule public final InstantTaskExecutorRule instant = new InstantTaskExecutorRule();
    private final ActivityRepository repository = mock(ActivityRepository.class);
    private final ViewModelStore store = new ViewModelStore();
    private ActivityViewModel model;

    @Before public void setUp() {
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
    }

    @After public void tearDown() {
        store.clear();
        RxAndroidPlugins.reset();
    }

    private void start() {
        model = new ActivityViewModel(repository);
        store.put("activity", model);
    }

    private ActivityUiState state() { return model.state().getValue(); }

    private static ActivityRow row(String id) {
        return new ActivityRow(id, "FRIEND_REQUEST", "peer", "An", null, null, null, null, false, null);
    }

    private static ActivityRepository.Page page(String cursor, ActivityRow... rows) {
        return new ActivityRepository.Page(List.of(rows), cursor, rows.length);
    }

    @Test public void initialErrorCanRetryToEmptyAndDoesNotPageBlankCursor() {
        when(repository.page(null)).thenReturn(Single.error(new IOException()))
                .thenReturn(Single.just(page(" ")));
        start();
        assertTrue(state().showError());
        assertFalse(state().showEmpty());
        model.refresh();
        assertTrue(state().showEmpty());
        model.loadNextPage();
        verify(repository, times(2)).page(null);
        verifyNoMoreInteractions(repository);
    }

    @Test public void overlappingPagesAreDeduplicatedAndRepeatedCursorStops() {
        SingleSubject<ActivityRepository.Page> next = SingleSubject.create();
        when(repository.page(null)).thenReturn(Single.just(page("more", row("a"))));
        when(repository.page("more")).thenReturn(next);
        start();
        ActivityUiState first = state();
        model.loadNextPage();
        model.loadNextPage();
        next.onSuccess(page("more", row("a"), row("b")));
        model.loadNextPage();
        verify(repository).page("more");
        assertEquals(1, first.rows().size());
        assertEquals(2, state().rows().size());
        assertThrows(UnsupportedOperationException.class, () -> first.rows().clear());
    }

    @Test public void refreshSupersedesOldPageAndFinalClearDisposesNewRequest() {
        SingleSubject<ActivityRepository.Page> old = SingleSubject.create();
        SingleSubject<ActivityRepository.Page> fresh = SingleSubject.create();
        when(repository.page(null)).thenReturn(Single.just(page("cursor", row("a")))).thenReturn(fresh);
        when(repository.page("cursor")).thenReturn(old);
        start();
        model.loadNextPage();
        assertTrue(old.hasObservers());
        model.refresh();
        assertFalse(old.hasObservers());
        old.onSuccess(page(null, row("old")));
        assertEquals(List.of(row("a")), state().rows());
        assertTrue(fresh.hasObservers());
        store.clear();
        assertFalse(fresh.hasObservers());
    }

    @Test public void failedPageKeepsRowsAndSameCursorCanRetry() {
        when(repository.page(null)).thenReturn(Single.just(page("cursor", row("a"))));
        when(repository.page("cursor")).thenReturn(Single.error(new IOException()))
                .thenReturn(Single.just(page(null, row("b"))));
        start();
        model.loadNextPage();
        assertFalse(state().showError());
        assertEquals(1, state().rows().size());
        assertEquals(ActivityViewModel.Feedback.LOAD_FAILED, model.feedback().getValue());
        model.loadNextPage();
        assertEquals(2, state().rows().size());
    }

    @Test public void readSurvivesStaleRefreshAndCannotWriteTwice() {
        CompletableSubject receipt = CompletableSubject.create();
        SingleSubject<ActivityRepository.Page> refresh = SingleSubject.create();
        when(repository.page(null)).thenReturn(Single.just(page(null, row("a")))).thenReturn(refresh);
        when(repository.markRead("a")).thenReturn(receipt);
        start();
        ActivityUiState original = state();
        model.refresh();
        model.markRead(row("a"));
        model.markRead(row("a"));
        receipt.onComplete();
        refresh.onSuccess(page(null, row("a")));
        assertTrue(state().rows().get(0).read());
        assertFalse(original.rows().get(0).read());
        assertEquals(0, state().unreadCount());
        verify(repository).markRead("a");
    }

    @Test public void failedReceiptRollsBackEvenWhenRefreshFails() {
        when(repository.page(null)).thenReturn(Single.just(page(null, row("a"))))
                .thenReturn(Single.error(new IOException()));
        when(repository.markRead("a")).thenReturn(Completable.error(new IOException()));
        start();
        model.markRead(row("a"));
        assertFalse(state().rows().get(0).read());
        assertEquals(1, state().unreadCount());
        assertFalse(state().markingAll());
    }

    @Test public void markAllIsSingleFlightAndCanRetryAfterFailure() {
        CompletableSubject action = CompletableSubject.create();
        when(repository.page(null)).thenReturn(Single.just(page(null, row("a"))))
                .thenReturn(Single.just(new ActivityRepository.Page(List.of(row("a").asRead()), null, 0)));
        when(repository.markAllRead()).thenReturn(action).thenReturn(Completable.complete());
        start();
        model.markAllRead();
        model.markAllRead();
        verify(repository).markAllRead();
        action.onError(new IOException());
        assertFalse(state().markingAll());
        assertEquals(ActivityViewModel.Feedback.READ_FAILED, model.feedback().getValue());
        model.markAllRead();
        assertTrue(state().rows().get(0).read());
        assertEquals(0, state().unreadCount());
    }

    @Test public void requestResponseSurvivesReobservationAndFeedbackIsConsumedOnce() {
        CompletableSubject action = CompletableSubject.create();
        when(repository.page(null)).thenReturn(Single.just(page(null, row("invite"))))
                .thenReturn(Single.just(page(null)));
        when(repository.respond("peer", true)).thenReturn(action);
        start();
        model.respond("peer", true);
        model.respond("peer", false);
        verify(repository, never()).respond("peer", false);
        assertTrue(state().responding());
        action.onComplete();
        assertFalse(state().responding());
        assertTrue(state().showEmpty());
        assertEquals(ActivityViewModel.Feedback.ACCEPTED, model.feedback().getValue());
        model.consumeFeedback();
        assertNull(model.feedback().getValue());
    }

    @Test public void declineFailureReleasesLockForRetry() {
        when(repository.page(null)).thenReturn(Single.just(page(null, row("invite"))));
        when(repository.respond("peer", false)).thenReturn(Completable.error(new IOException()))
                .thenReturn(Completable.complete());
        start();
        model.respond("peer", false);
        assertEquals(ActivityViewModel.Feedback.RESPONSE_FAILED, model.feedback().getValue());
        model.respond("peer", false);
        assertEquals(ActivityViewModel.Feedback.DECLINED, model.feedback().getValue());
    }

    @Test public void staleSecondPageCannotRestoreFirstPageUnreadCount() {
        SingleSubject<ActivityRepository.Page> pageTwo = SingleSubject.create();
        when(repository.page(null)).thenReturn(Single.just(page("cursor", row("a"))));
        when(repository.page("cursor")).thenReturn(pageTwo);
        when(repository.markRead("a")).thenReturn(Completable.complete());
        start();
        model.loadNextPage();
        model.markRead(row("a"));
        pageTwo.onSuccess(new ActivityRepository.Page(List.of(row("b").asRead()), null, 1));
        assertEquals(2, state().rows().size());
        assertEquals(0, state().unreadCount());
    }

    @Test public void resolvedInvitationCannotBeSubmittedAgainWhileOffline() {
        SingleSubject<ActivityRepository.Page> refresh = SingleSubject.create();
        when(repository.page(null)).thenReturn(Single.just(page(null, row("invite")))).thenReturn(refresh);
        when(repository.respond("peer", true)).thenReturn(Completable.complete());
        start();
        model.respond("peer", true);
        assertFalse(model.canRespond("peer"));
        assertTrue(state().rows().isEmpty());
        model.respond("peer", true);
        refresh.onError(new IOException());
        model.respond("peer", true);
        assertFalse(model.canRespond("peer"));
        verify(repository).respond("peer", true);
    }

    private static ActivityNotificationTarget target(String notificationId) {
        return new ActivityNotificationTarget(notificationId, null, null, null, null, -1L);
    }

    @Test public void deepLinkTargetAutoLoadsLaterPagesUntilFound() {
        ActivityRow hit = new ActivityRow("target-row", "USER_FOLLOWED", "actor",
                "An", null, null, null, null, false, null);
        when(repository.page(null)).thenReturn(Single.just(page("p2", row("a"))));
        when(repository.page("p2")).thenReturn(Single.just(page("p3", row("b"))));
        when(repository.page("p3")).thenReturn(Single.just(page(null, hit)));

        start();
        model.seekTarget(target("target-row"));

        assertEquals(List.of("a", "b", "target-row"),
                state().rows().stream().map(ActivityRow::id).toList());
        assertFalse(state().loading());
        verify(repository).page(null);
        verify(repository).page("p2");
        verify(repository).page("p3");
        verifyNoMoreInteractions(repository);
    }

    @Test public void deepLinkTargetStopsOnErrorAndResumesOnManualRetry() {
        ActivityRow hit = new ActivityRow("target-row", "USER_FOLLOWED", "actor",
                "An", null, null, null, null, false, null);
        when(repository.page(null)).thenReturn(Single.just(page("p2", row("a"))));
        when(repository.page("p2")).thenReturn(Single.error(new IOException()))
                .thenReturn(Single.just(page(null, hit)));

        start();
        model.seekTarget(target("target-row"));

        assertEquals(1, state().rows().size());
        assertTrue(state().loadFailed());
        verify(repository, times(1)).page("p2");

        model.loadNextPage();

        assertEquals(2, state().rows().size());
        assertEquals("target-row", state().rows().get(1).id());
        verify(repository, times(2)).page("p2");
    }

    @Test public void deepLinkTargetAutoPagingIsBoundedWhenCursorNeverEnds() {
        when(repository.page(any())).thenAnswer(invocation -> {
            String cursor = invocation.getArgument(0);
            if (cursor == null) {
                return Single.just(page("cursor-0", row("initial")));
            }
            return Single.just(page(cursor + "-next", row(cursor)));
        });

        start();
        model.seekTarget(target("missing-row"));

        verify(repository, times(1 + ActivityViewModel.TARGET_PAGE_LIMIT)).page(any());
        assertEquals(1 + ActivityViewModel.TARGET_PAGE_LIMIT, state().rows().size());
        assertFalse(state().loading());
        assertFalse(state().loadFailed());
    }
}
