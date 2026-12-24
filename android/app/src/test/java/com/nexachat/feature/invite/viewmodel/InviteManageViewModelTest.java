package com.nexachat.feature.invite.viewmodel;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.feature.invite.FakeInviteRepository;
import com.nexachat.feature.invite.dto.InviteLinkResponse;
import com.nexachat.feature.invite.dto.JoinRequestResponse;
import com.nexachat.feature.invite.model.InviteApiException;
import com.nexachat.feature.invite.model.InviteFailure;
public final class InviteManageViewModelTest {
    @Rule public final InstantTaskExecutorRule instantExecutor = new InstantTaskExecutorRule();
    private FakeInviteRepository repository;
    private InviteManageViewModel viewModel;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        repository = new FakeInviteRepository();
        viewModel = new InviteManageViewModel(repository);
        viewModel.load("group-1");
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test
    public void emptyLinkAndRequestQueueRenderAsReady() {
        assertFalse(state().isLoading());
        assertNull(state().getLink());
        assertTrue(state().getRequests().isEmpty());
    }

    @Test
    public void createOptionsProduceOneTimeShareUrl() {
        repository.createdLink = Single.just(
                FakeInviteRepository.link("A".repeat(43), true));

        viewModel.createOrRotate("2026-11-16T00:00:00Z", 10, true);

        assertEquals("2026-11-16T00:00:00Z", repository.lastCreateRequest.expiresAt);
        assertEquals(Integer.valueOf(10), repository.lastCreateRequest.maxUses);
        assertTrue(repository.lastCreateRequest.requiresApproval);
        assertEquals("nexachat://join/" + "A".repeat(43), state().getShareUrl());
        assertTrue(state().canShare());
    }

    @Test
    public void togglingApprovalAndRevokingLinkUpdateAdminState() {
        repository.createdLink = Single.just(
                FakeInviteRepository.link("A".repeat(43), false));
        viewModel.createOrRotate(null, null, false);
        repository.updatedLink = Single.just(FakeInviteRepository.link(null, true));

        viewModel.setRequiresApproval(true);

        assertTrue(repository.lastApprovalValue);
        assertTrue(state().getLink().requiresApproval);
        assertTrue(state().canShare());

        viewModel.revoke();
        assertNull(state().getLink());
        assertNull(state().getShareUrl());
        assertEquals(1, repository.revokeCalls);
    }

    @Test
    public void pendingRequestsCanBeApprovedAndRejectedThenRemoved() {
        JoinRequestResponse approved = FakeInviteRepository.request("PENDING");
        approved.id = "approve-1";
        JoinRequestResponse rejected = FakeInviteRepository.request("PENDING");
        rejected.id = "reject-1";
        repository.requests = new java.util.ArrayList<>(List.of(approved, rejected));
        viewModel.refreshRequests();
        assertEquals(2, state().getRequests().size());

        viewModel.approve("approve-1");
        assertEquals(1, state().getRequests().size());
        assertEquals(1, repository.approveCalls);

        viewModel.reject("reject-1");
        assertTrue(state().getRequests().isEmpty());
        assertEquals(1, repository.rejectCalls);
    }

    @Test
    public void approvalRefreshesUsageAndQueueWithoutReopening() {
        InviteLinkResponse link = FakeInviteRepository.link("A".repeat(43), true);
        link.useCount = 0;
        link.maxUses = 5;
        repository.createdLink = Single.just(link);
        viewModel.createOrRotate(null, 5, true);
        repository.requests.add(FakeInviteRepository.request("PENDING"));
        repository.activeLink = Single.just(Optional.of(link));
        viewModel.refreshRequests();
        assertEquals(0, state().getLink().useCount);
        assertEquals(1, state().getRequests().size());

        InviteLinkResponse refreshed = FakeInviteRepository.link(null, true);
        refreshed.useCount = 1;
        refreshed.maxUses = 5;
        repository.activeLink = Single.just(Optional.of(refreshed));
        viewModel.approve("request-1");

        assertEquals(1, state().getLink().useCount);
        assertEquals(Integer.valueOf(5), state().getLink().maxUses);
        assertTrue(state().getRequests().isEmpty());
        assertEquals("nexachat://join/" + "A".repeat(43), state().getShareUrl());
        assertFalse(state().isBusy());
    }

    @Test
    public void approvalUsesServerCountAndDropsShareUrlWhenLinkChanged() {
        repository.createdLink = Single.just(FakeInviteRepository.link("A".repeat(43), true));
        viewModel.createOrRotate(null, 5, true);
        InviteLinkResponse replacement = FakeInviteRepository.link(null, true);
        replacement.id = "replacement";
        replacement.useCount = 0;
        repository.activeLink = Single.just(Optional.of(replacement));

        viewModel.approve("request-1");

        assertEquals("replacement", state().getLink().id);
        assertEquals(0, state().getLink().useCount);
        assertFalse(state().canShare());
    }

    @Test
    public void failedRefreshAfterApprovalCanRecoverWithoutApprovingAgain() {
        repository.requests.add(FakeInviteRepository.request("PENDING"));
        repository.activeLink = Single.just(Optional.of(FakeInviteRepository.link(null, true)));
        viewModel.refreshRequests();
        repository.activeLink = Single.error(new InviteApiException(InviteFailure.OFFLINE));

        viewModel.approve("request-1");

        assertEquals(InviteFailure.OFFLINE, state().getFailure());
        assertFalse(state().isBusy());
        assertTrue(state().getRequests().isEmpty());
        InviteLinkResponse refreshed = FakeInviteRepository.link(null, true);
        refreshed.useCount = 4;
        repository.activeLink = Single.just(Optional.of(refreshed));
        viewModel.refreshRequests();
        assertEquals(4, state().getLink().useCount);
        assertNull(state().getFailure());
        assertEquals(1, repository.approveCalls);
    }

    @Test
    public void lastUseClearsLinkAndBlocksRepeatedApprovalDuringRefresh() {
        InviteLinkResponse link = FakeInviteRepository.link("A".repeat(43), true);
        link.useCount = 0;
        link.maxUses = 1;
        repository.createdLink = Single.just(link);
        viewModel.createOrRotate(null, 1, true);
        SingleSubject<Optional<InviteLinkResponse>> refresh = SingleSubject.create();
        repository.activeLink = refresh;

        viewModel.approve("request-1");
        assertTrue(state().isBusy());
        viewModel.approve("request-1");
        assertEquals(1, repository.approveCalls);
        refresh.onSuccess(Optional.empty());

        assertFalse(state().isBusy());
        assertNull(state().getLink());
        assertFalse(state().canShare());
    }

    @Test
    public void exhaustedLinkStaysClearedWhenOnlyQueueRefreshFails() {
        repository.createdLink = Single.just(FakeInviteRepository.link("A".repeat(43), true));
        viewModel.createOrRotate(null, 3, true);
        repository.activeLink = Single.just(Optional.empty());
        repository.pendingRequests = Single.error(new InviteApiException(InviteFailure.OFFLINE));

        viewModel.approve("request-1");

        assertNull(state().getLink());
        assertFalse(state().canShare());
        assertEquals(InviteFailure.OFFLINE, state().getFailure());
        assertFalse(state().isBusy());
    }

    @Test
    public void rejectionDoesNotConsumeAUse() {
        repository.createdLink = Single.just(FakeInviteRepository.link("A".repeat(43), true));
        viewModel.createOrRotate(null, 5, true);
        int before = state().getLink().useCount;

        viewModel.reject("request-1");

        assertEquals(before, state().getLink().useCount);
        assertTrue(state().canShare());
    }

    @Test
    public void apiFailureRemainsTypedForLocalizedFeedback() {
        repository.pendingRequests = Single.error(
                new InviteApiException(InviteFailure.OFFLINE));
        viewModel = new InviteManageViewModel(repository);

        viewModel.load("group-1");

        assertEquals(InviteFailure.OFFLINE, state().getFailure());
    }

    @Test
    public void creationIsBlockedUntilInitialDataCompletes() {
        SingleSubject<Optional<InviteLinkResponse>> activeLink = SingleSubject.create();
        SingleSubject<List<JoinRequestResponse>> pendingRequests = SingleSubject.create();
        repository.activeLink = activeLink;
        repository.pendingRequests = pendingRequests;
        InviteManageViewModel deferred = new InviteManageViewModel(repository);

        deferred.load("group-deferred");
        deferred.createOrRotate("2026-11-16T00:00:00Z", 10, false);

        assertTrue(deferred.getState().getValue().isLoading());
        assertNull(repository.lastCreateRequest);
    }

    @Test
    public void requestReviewIsBlockedUntilInitialDataCompletes() {
        SingleSubject<Optional<InviteLinkResponse>> activeLink = SingleSubject.create();
        SingleSubject<List<JoinRequestResponse>> pendingRequests = SingleSubject.create();
        repository.activeLink = activeLink;
        repository.pendingRequests = pendingRequests;
        InviteManageViewModel deferred = new InviteManageViewModel(repository);

        deferred.load("group-deferred");
        deferred.approve("request-1");
        deferred.reject("request-1");

        assertEquals(0, repository.approveCalls);
        assertEquals(0, repository.rejectCalls);
    }

    @Test
    public void retryAfterInitialFailureReloadsLinkAndRequestsOnSameViewModel() {
        AtomicInteger activeLinkCalls = new AtomicInteger();
        AtomicInteger pendingRequestCalls = new AtomicInteger();
        repository.activeLink = Single.defer(() -> {
            activeLinkCalls.incrementAndGet();
            return Single.just(Optional.of(FakeInviteRepository.link("B".repeat(43), false)));
        });
        repository.pendingRequests = Single.defer(() -> {
            int call = pendingRequestCalls.incrementAndGet();
            return call == 1
                    ? Single.error(new InviteApiException(InviteFailure.OFFLINE))
                    : Single.just(List.of(FakeInviteRepository.request("PENDING")));
        });
        InviteManageViewModel retryable = new InviteManageViewModel(repository);

        retryable.load("group-retry");
        assertEquals(InviteFailure.OFFLINE, retryable.getState().getValue().getFailure());

        retryable.load("group-retry");

        assertEquals(2, activeLinkCalls.get());
        assertEquals(2, pendingRequestCalls.get());
        assertNull(retryable.getState().getValue().getFailure());
        assertEquals("link-1", retryable.getState().getValue().getLink().id);
        assertEquals(1, retryable.getState().getValue().getRequests().size());
    }

    private InviteManageUiState state() {
        return viewModel.getState().getValue();
    }
}
