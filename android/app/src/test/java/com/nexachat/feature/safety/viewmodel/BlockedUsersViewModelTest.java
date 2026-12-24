package com.nexachat.feature.safety.viewmodel;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.feature.safety.repository.SafetyRepository.BlockedPage;
import com.nexachat.feature.safety.repository.SafetyRepository.BlockedUser;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.util.List;
import java.util.Set;
import java.io.IOException;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.feature.safety.model.ReportReason;
import com.nexachat.feature.safety.repository.SafetyRepository;
public final class BlockedUsersViewModelTest {

    @Rule public final InstantTaskExecutorRule instantExecutor = new InstantTaskExecutorRule();

    private FakeRepository repository;
    private BlockedUsersViewModel viewModel;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        repository = new FakeRepository();
        viewModel = new BlockedUsersViewModel(repository);
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test
    public void firstPageLoadsOnInit() {
        BlockedUsersViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(2, state.getItems().size());
        assertTrue(state.hasMore());
    }

    @Test
    public void unblockRemovesRowAndCallsRepository() {
        viewModel.unblock("u1");

        BlockedUsersViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(1, state.getItems().size());
        assertEquals("u2", state.getItems().get(0).userId());
        assertEquals("u1", repository.unblockedId);
    }

    @Test
    public void failedUnblockRestoresTheRowInPlaceAndSurfacesOneShotError() {
        repository.failUnblock = true;

        viewModel.unblock("u1");

        BlockedUsersViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals("failed unblock must restore the still-blocked row", 2, state.getItems().size());
        assertEquals("u1", state.getItems().get(0).userId());
        assertEquals("u2", state.getItems().get(1).userId());
        assertTrue("failure must surface the snackbar error flag", state.isError());
        assertFalse("no full-screen reload spinner may replace the list", state.isLoading());
        assertTrue("next cursor must survive the rollback", state.hasMore());

        viewModel.consumeError();
        assertFalse(viewModel.getUiState().getValue().isError());
        assertEquals(2, viewModel.getUiState().getValue().getItems().size());
    }

    @Test
    public void unblockingWhileAPageLoadsClearsTheInvalidatedLoadingFlag() {
        SingleSubject<BlockedPage> page2 = SingleSubject.create();
        repository.nextPage = page2;
        viewModel.loadMore();
        assertTrue(viewModel.getUiState().getValue().isLoading());

        viewModel.unblock("u1");

        BlockedUsersViewModel.UiState state = viewModel.getUiState().getValue();
        assertFalse("ignored page response must not leave loading stuck true", state.isLoading());
        assertEquals(1, state.getItems().size());
    }

    @Test
    public void loadMoreAppendsNextPage() {
        viewModel.loadMore();

        BlockedUsersViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(3, state.getItems().size());
        assertFalse(state.hasMore());
    }

    @Test
    public void anInFlightPageCannotResurrectARowUnblockedWhileItWasLoading() {
        SingleSubject<BlockedPage> page2 = SingleSubject.create();
        repository.nextPage = page2;
        viewModel.loadMore();
        viewModel.unblock("u1");
        assertEquals(1, viewModel.getUiState().getValue().getItems().size());

        page2.onSuccess(new BlockedPage(List.of(
                new BlockedUser("u3", "Three", null, null, null)), null));

        List<SafetyRepository.BlockedUser> items =
                viewModel.getUiState().getValue().getItems();
        assertEquals(1, items.size());
        assertEquals("u2", items.get(0).userId());
    }

    @Test
    public void aRefreshDuringAnInFlightPageDoesNotDropTheNewFirstPage() {
        SingleSubject<BlockedPage> page2 = SingleSubject.create();
        repository.nextPage = page2;
        viewModel.loadMore();

        SingleSubject<BlockedPage> freshPage1 = SingleSubject.create();
        repository.nextPage = freshPage1;
        viewModel.refresh();
        freshPage1.onSuccess(new BlockedPage(List.of(
                new BlockedUser("u9", "Fresh", null, null, null)), null));
        assertEquals(1, viewModel.getUiState().getValue().getItems().size());

        page2.onSuccess(new BlockedPage(List.of(
                new BlockedUser("u3", "Three", null, null, null)), null));

        List<SafetyRepository.BlockedUser> items =
                viewModel.getUiState().getValue().getItems();
        assertEquals(1, items.size());
        assertEquals("u9", items.get(0).userId());
    }

    private static final class FakeRepository implements SafetyRepository {
        public String unblockedId;
        boolean failUnblock;
        public Single<BlockedPage> nextPage;

        @Override public Completable blockUser(String userId) {
            return Completable.complete();
        }

        @Override public Completable unblockUser(String userId) {
            unblockedId = userId;
            return failUnblock
                    ? Completable.error(new IOException("offline"))
                    : Completable.complete();
        }

        @Override public Single<Boolean> blockStatus(String userId) {
            return Single.just(false);
        }

        @Override public Single<BlockedPage> listBlocked(int limit, String cursor) {
            if (nextPage != null) {
                Single<BlockedPage> result = nextPage;
                nextPage = null;
                return result;
            }
            if (cursor == null) {
                return Single.just(new BlockedPage(List.of(
                        new BlockedUser("u1", "One", null, null, null),
                        new BlockedUser("u2", "Two", null, null, null)), "next"));
            }
            return Single.just(new BlockedPage(List.of(
                    new BlockedUser("u3", "Three", null, null, null)), null));
        }

        @Override public Completable report(
                String targetType,
                String targetId,
                ReportReason reason,
                String details,
                String messageSnapshot) {
            return Completable.complete();
        }

        @Override public Completable starMessage(String messageId, String conversationId) {
            return Completable.complete();
        }

        @Override public Completable unstarMessage(String messageId, String conversationId) {
            return Completable.complete();
        }

        @Override public Single<StarredPage> listStarred(int limit, String cursor, String conversationId) {
            return Single.just(new StarredPage(List.of(), null));
        }

        @Override public Flowable<Set<String>> starredIds(String conversationId) {
            return Flowable.just(Set.of());
        }
    }
}
