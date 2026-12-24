package com.nexachat.feature.notices.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.CompletableSubject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import com.nexachat.feature.notices.repository.NoticesRepository;
public final class NoticesViewModelTest {

    @Rule public final InstantTaskExecutorRule instantExecutor = new InstantTaskExecutorRule();

    private FakeRepository repository;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        repository = new FakeRepository();
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test
    public void initialLoadPublishesNotices() {
        NoticesViewModel viewModel = new NoticesViewModel(repository);

        NoticesViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(2, state.getItems().size());
        assertFalse(state.isLoading());
        assertFalse(state.isError());
        assertEquals("n1", state.getItems().get(0).id());
        assertTrue(state.getItems().get(0).unread());
        assertFalse(state.getItems().get(1).unread());
    }

    @Test
    public void initialFailureShowsErrorAndRetryReloads() {
        repository.listFailure = new IOException("offline");
        NoticesViewModel viewModel = new NoticesViewModel(repository);

        NoticesViewModel.UiState failed = viewModel.getUiState().getValue();
        assertTrue(failed.isError());
        assertTrue(failed.getItems().isEmpty());
        assertFalse(failed.isLoading());

        repository.listFailure = null;
        viewModel.refresh();

        NoticesViewModel.UiState loaded = viewModel.getUiState().getValue();
        assertFalse(loaded.isError());
        assertFalse(loaded.isLoading());
        assertEquals(2, loaded.getItems().size());
        assertEquals(2, repository.listCalls);
    }

    @Test
    public void markReadMarksRowOptimisticallyAndAcknowledgesServer() {
        CompletableSubject acknowledgement = CompletableSubject.create();
        repository.nextMark = acknowledgement;
        NoticesViewModel viewModel = new NoticesViewModel(repository);

        viewModel.markRead("n1");

        assertEquals(List.of("n1"), repository.markedIds);
        NoticesViewModel.UiState optimistic = viewModel.getUiState().getValue();
        assertFalse(optimistic.getItems().get(0).unread());
        assertNotNull(optimistic.getItems().get(0).readAt());
        assertFalse(optimistic.getItems().get(1).unread());

        acknowledgement.onComplete();
        assertFalse(viewModel.getUiState().getValue().getItems().get(0).unread());
    }

    @Test
    public void markReadFailureRevertsRowAndEmitsErrorEvent() {
        CompletableSubject acknowledgement = CompletableSubject.create();
        repository.nextMark = acknowledgement;
        NoticesViewModel viewModel = new NoticesViewModel(repository);

        viewModel.markRead("n1");
        assertFalse(viewModel.getUiState().getValue().getItems().get(0).unread());

        acknowledgement.onError(new IOException("offline"));

        NoticesRepository.StaffNotice reverted = viewModel.getUiState().getValue().getItems().get(0);
        assertTrue(reverted.unread());
        assertNull(reverted.readAt());
        assertEquals("n1", viewModel.getReadErrorEvent().getValue());
        viewModel.consumeReadErrorEvent();
        assertNull(viewModel.getReadErrorEvent().getValue());
    }

    @Test
    public void markReadIgnoresReadAndInFlightNotices() {
        CompletableSubject acknowledgement = CompletableSubject.create();
        repository.nextMark = acknowledgement;
        NoticesViewModel viewModel = new NoticesViewModel(repository);

        viewModel.markRead("n2");
        assertTrue("already-read notice must not call the API", repository.markedIds.isEmpty());

        viewModel.markRead("n1");
        viewModel.markRead("n1");
        assertEquals(List.of("n1"), repository.markedIds);
        viewModel.markRead("unknown");
        assertEquals(List.of("n1"), repository.markedIds);
        acknowledgement.onComplete();
    }

    @Test
    public void refreshKeepsPendingReadApplied() {
        CompletableSubject acknowledgement = CompletableSubject.create();
        repository.nextMark = acknowledgement;
        NoticesViewModel viewModel = new NoticesViewModel(repository);

        viewModel.markRead("n1");
        viewModel.refresh();

        NoticesViewModel.UiState state = viewModel.getUiState().getValue();
        assertFalse(state.isError());
        assertFalse(state.getItems().get(0).unread());
        assertFalse(state.getItems().get(1).unread());
        acknowledgement.onComplete();
    }

    private static final class FakeRepository implements NoticesRepository {
        public List<StaffNotice> items = new ArrayList<>(List.of(
                new StaffNotice("n1", "WARNING", "First body", null,
                        "2026-12-18T10:00:00Z", null),
                new StaffNotice("n2", "WARNING", "Second body", null,
                        "2026-12-17T10:00:00Z", "2026-12-17T11:00:00Z")));
        public Throwable listFailure;
        public int listCalls;
        public CompletableSubject nextMark;
        public final List<String> markedIds = new ArrayList<>();

        @Override
        public Single<List<StaffNotice>> listNotices() {
            listCalls++;
            if (listFailure != null) {
                return Single.error(listFailure);
            }
            return Single.just(List.copyOf(items));
        }

        @Override
        public Completable markRead(String noticeId) {
            markedIds.add(noticeId);
            if (nextMark != null) {
                CompletableSubject pending = nextMark;
                nextMark = null;
                return pending;
            }
            return Completable.complete();
        }
    }
}
