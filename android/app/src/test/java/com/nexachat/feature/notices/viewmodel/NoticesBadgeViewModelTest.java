package com.nexachat.feature.notices.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import com.nexachat.feature.notices.repository.NoticesRepository;
public final class NoticesBadgeViewModelTest {

    @Rule public final InstantTaskExecutorRule instantExecutor = new InstantTaskExecutorRule();

    private FakeRepository repository;
    private NoticesBadgeViewModel viewModel;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        repository = new FakeRepository();
        viewModel = new NoticesBadgeViewModel(repository);
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test
    public void refreshPublishesUnreadCount() {
        assertNull(viewModel.getUnreadCount().getValue());
        viewModel.refresh();
        assertEquals(Integer.valueOf(1), viewModel.getUnreadCount().getValue());
    }

    @Test
    public void allReadNoticesPublishZero() {
        repository.items = List.of(
                new NoticesRepository.StaffNotice("n1", "WARNING", "Body", null,
                        "2026-12-18T10:00:00Z", "2026-12-18T11:00:00Z"));
        viewModel.refresh();
        assertEquals(Integer.valueOf(0), viewModel.getUnreadCount().getValue());
    }

    @Test
    public void failureKeepsLastKnownCount() {
        viewModel.refresh();
        assertEquals(Integer.valueOf(1), viewModel.getUnreadCount().getValue());

        repository.failure = new IOException("offline");
        viewModel.refresh();

        assertEquals(Integer.valueOf(1), viewModel.getUnreadCount().getValue());
    }

    private static final class FakeRepository implements NoticesRepository {
        public List<StaffNotice> items = List.of(
                new StaffNotice("n1", "WARNING", "Unread body", null, "2026-12-18T10:00:00Z", null),
                new StaffNotice("n2", "WARNING", "Read body", null,
                        "2026-12-17T10:00:00Z", "2026-12-17T11:00:00Z"));
        public Throwable failure;

        @Override
        public Single<List<StaffNotice>> listNotices() {
            if (failure != null) {
                return Single.error(failure);
            }
            return Single.just(items);
        }

        @Override
        public Completable markRead(String noticeId) {
            return Completable.complete();
        }
    }
}
