package com.nexachat.feature.inbox.viewmodel;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.repository.SettingsRepository;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.processors.PublishProcessor;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.subjects.SingleSubject;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.feature.inbox.model.InboxFilter;
public final class InboxViewModelTest {

    @Rule public final InstantTaskExecutorRule taskExecutorRule = new InstantTaskExecutorRule();

    private ConversationRepository repository;
    private BehaviorProcessor<List<ConversationSummary>> inboxFlow;
    private SavedStateHandle savedStateHandle;
    private InboxViewModel viewModel;

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(scheduler -> Schedulers.trampoline());
        repository = mock(ConversationRepository.class);
        inboxFlow = BehaviorProcessor.createDefault(Collections.emptyList());
        when(repository.inboxFlow()).thenReturn(inboxFlow);
        when(repository.refreshInboxPage(false)).thenReturn(Single.just(
                new Result.Success<Boolean>(Boolean.TRUE)));
        when(repository.refreshInboxPage(true)).thenReturn(Single.just(
                new Result.Success<Boolean>(Boolean.TRUE)));
        when(repository.loadNextInboxPage()).thenReturn(Single.just(
                new Result.Success<Boolean>(Boolean.FALSE)));
        when(repository.selfRemovals()).thenReturn(Flowable.never());
        savedStateHandle = new SavedStateHandle();
        viewModel = new InboxViewModel(repository, savedStateHandle);
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
    }

    @Test
    public void refreshIfStaleThrottlesResumeRefreshesAgainstInjectedClock() {
        java.util.concurrent.atomic.AtomicLong clock =
                new java.util.concurrent.atomic.AtomicLong(2_000_000L);
        ConversationRepository throttledRepository = mock(ConversationRepository.class);
        when(throttledRepository.inboxFlow()).thenReturn(BehaviorProcessor.createDefault(List.of()));
        when(throttledRepository.selfRemovals()).thenReturn(Flowable.never());
        when(throttledRepository.refreshInboxPage(false)).thenReturn(Single.just(
                new Result.Success<Boolean>(Boolean.TRUE)));
        InboxViewModel throttled = new InboxViewModel(
                throttledRepository, new SavedStateHandle(), clock::get);
        // The constructor's startup refresh counts as the last refresh.
        verify(throttledRepository, times(1)).refreshInboxPage(false);

        throttled.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(1)).refreshInboxPage(false);

        clock.addAndGet(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS - 1L);
        throttled.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(1)).refreshInboxPage(false);

        clock.addAndGet(1L);
        throttled.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(2)).refreshInboxPage(false);

        // Immediate repeat (e.g. fragment resume right after) is throttled again.
        throttled.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(2)).refreshInboxPage(false);

        clock.addAndGet(InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS);
        throttled.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(3)).refreshInboxPage(false);
    }

    @Test
    public void refreshIfStaleUsesSelectedArchivedVariantAfterInterval() {
        java.util.concurrent.atomic.AtomicLong clock =
                new java.util.concurrent.atomic.AtomicLong(3_000_000L);
        ConversationRepository throttledRepository = mock(ConversationRepository.class);
        when(throttledRepository.inboxFlow()).thenReturn(BehaviorProcessor.createDefault(List.of()));
        when(throttledRepository.selfRemovals()).thenReturn(Flowable.never());
        when(throttledRepository.refreshInboxPage(false)).thenReturn(Single.just(
                new Result.Success<Boolean>(Boolean.TRUE)));
        when(throttledRepository.refreshInboxPage(true)).thenReturn(Single.just(
                new Result.Success<Boolean>(Boolean.TRUE)));
        InboxViewModel throttled = new InboxViewModel(
                throttledRepository, new SavedStateHandle(), clock::get);
        throttled.selectFilter(InboxFilter.ARCHIVED);
        verify(throttledRepository, times(1)).refreshInboxPage(true);

        clock.addAndGet(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        throttled.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(2)).refreshInboxPage(true);
    }

    @Test
    public void firstViewAttachmentReusesCompletedStartupRefresh() {
        viewModel.refreshOnViewAttachment();

        verify(repository, times(1)).refreshInboxPage(false);

        viewModel.refreshOnViewAttachment();

        verify(repository, times(2)).refreshInboxPage(false);
    }

    @Test
    public void firstViewAttachmentDoesNotQueueAnotherRefreshWhileStartupIsRunning() {
        SingleSubject<Result<Boolean>> startup = SingleSubject.create();
        when(repository.refreshInboxPage(false)).thenReturn(startup);
        clearInvocations(repository);
        InboxViewModel opening = new InboxViewModel(repository, new SavedStateHandle());

        opening.refreshOnViewAttachment();
        startup.onSuccess(new Result.Success<>(true));

        verify(repository, times(1)).refreshInboxPage(false);
    }

    // --- #337: cold restart must not wipe the Room-cached inbox rows -------

    @Test
    public void frozenIdentityDecisionKeepsRowsOnColdStart() {
        // In-process account switch with both ids known always drops.
        assertTrue(InboxViewModel.mustDropRowsForIdentity("u-1", "u-2", "u-1"));
        // Same-id refresh keeps the list.
        assertFalse(InboxViewModel.mustDropRowsForIdentity("u-1", "u-1", null));
        // Cold start with a matching persisted owner claim keeps the on-disk
        // rows (#337): the token read resolves after the cached emission.
        assertFalse(InboxViewModel.mustDropRowsForIdentity(null, "u-1", "u-1"));
        assertFalse(InboxViewModel.mustDropRowsForIdentity(null, "u-1", null));
        // Cold start with a different persisted claim drops the stale rows.
        assertTrue(InboxViewModel.mustDropRowsForIdentity(null, "u-2", "u-1"));
        // An unresolved identity must never wipe.
        assertFalse(InboxViewModel.mustDropRowsForIdentity(null, null, "u-1"));
    }

    @Test
    public void identityResolutionKeepsCachedRowsWhenRoomEmitsFirst() {
        com.squareup.moshi.Moshi moshi = new com.squareup.moshi.Moshi.Builder().build();
        com.nexachat.core.storage.TokenStore tokenStore =
                mock(com.nexachat.core.storage.TokenStore.class);
        when(tokenStore.readTokens()).thenReturn(io.reactivex.rxjava3.core.Maybe
                .just(accessTokenFor("u-1")));
        // The previous session claimed the on-disk cache for the same user.
        when(tokenStore.readInboxOwnerUserId()).thenReturn(io.reactivex.rxjava3.core.Maybe
                .just("u-1"));
        when(tokenStore.writeInboxOwnerUserId("u-1"))
                .thenReturn(io.reactivex.rxjava3.core.Completable.complete());

        // The room cache emits the stored row BEFORE the token read resolves,
        // exactly like the device-verified #337 trace (emission then wipe).
        inboxFlow.onNext(List.of(conversation("c-1", 2)));

        InboxViewModel coldViewModel = new InboxViewModel(
                savedStateHandle, repository, tokenStore, moshi, null, null);

        InboxUiState state = coldViewModel.getUiState().getValue();
        assertEquals("u-1", state.getCurrentUserId());
        assertEquals("the cached row must survive the identity resolution (issue #337)",
                1, state.getConversations().size());
        assertFalse(state.isLoading());
        verify(tokenStore).writeInboxOwnerUserId("u-1");
    }

    @Test
    public void accountSwitchStillDropsThePreviousUsersRows() {
        String firstUser = "u-1";
        com.squareup.moshi.Moshi moshi = new com.squareup.moshi.Moshi.Builder().build();
        io.reactivex.rxjava3.subjects.MaybeSubject<com.nexachat.core.storage.Tokens> tokens =
                io.reactivex.rxjava3.subjects.MaybeSubject.create();
        com.nexachat.core.storage.TokenStore tokenStore =
                mock(com.nexachat.core.storage.TokenStore.class);
        when(tokenStore.readTokens()).thenReturn(tokens);
        when(tokenStore.readInboxOwnerUserId()).thenReturn(
                io.reactivex.rxjava3.core.Maybe.just(firstUser));
        when(tokenStore.writeInboxOwnerUserId(any()))
                .thenReturn(io.reactivex.rxjava3.core.Completable.complete());

        InboxViewModel viewModel = new InboxViewModel(
                savedStateHandle, repository, tokenStore, moshi, null, null);
        tokens.onSuccess(accessTokenFor(firstUser));
        inboxFlow.onNext(List.of(conversation("c-1", 2)));
        assertEquals(1, viewModel.getUiState().getValue().getConversations().size());

        // A genuine in-process switch to another user id must drop the rows.
        io.reactivex.rxjava3.subjects.MaybeSubject<com.nexachat.core.storage.Tokens> switchTokens =
                io.reactivex.rxjava3.subjects.MaybeSubject.create();
        when(tokenStore.readTokens()).thenReturn(switchTokens);
        viewModel.startUnderTest();
        switchTokens.onSuccess(accessTokenFor("u-2"));

        InboxUiState state = viewModel.getUiState().getValue();
        assertEquals("u-2", state.getCurrentUserId());
        assertEquals("a real account switch must still drop the previous user rows",
                0, state.getConversations().size());
        verify(tokenStore).writeInboxOwnerUserId("u-2");
    }

    private static com.nexachat.core.storage.Tokens accessTokenFor(String userId) {
        String payload = "{\"sub\":\"" + userId + "\"}";
        String accessToken = "e30." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                + ".sig";
        return new com.nexachat.core.storage.Tokens(accessToken,
                System.currentTimeMillis() + 60_000L, "refresh");
    }

    @Test
    public void roomStreamMapsConversationsAndClearsLoading() {
        inboxFlow.onNext(List.of(conversation("c-1", 2)));

        InboxUiState state = viewModel.getUiState().getValue();
        assertEquals(1, state.getConversations().size());
        assertEquals("c-1", state.getConversations().get(0).getId());
        assertFalse(state.isLoading());
    }

    @Test
    public void roomEmissionDoesNotEndAnInFlightRefresh() {
        SingleSubject<Result<Boolean>> pending = SingleSubject.create();
        when(repository.refreshInboxPage(false)).thenReturn(pending);
        viewModel.refresh();
        inboxFlow.onNext(List.of(conversation("cached", 0)));

        assertTrue(viewModel.getUiState().getValue().isLoading());
        assertEquals(1, viewModel.getUiState().getValue().getConversations().size());

        pending.onSuccess(Result.failure(new ApiError.Network("down")));
        assertFalse(viewModel.getUiState().getValue().isLoading());
        assertNotNull(viewModel.getUiState().getValue().getError());
    }

    @Test
    public void roomEmissionDuringRefreshCompletionDoesNotRestartLoading() {
        SingleSubject<Result<Boolean>> pending = SingleSubject.create();
        when(repository.refreshInboxPage(false)).thenReturn(pending);
        viewModel.refresh();
        java.util.concurrent.atomic.AtomicBoolean emitted = new java.util.concurrent.atomic.AtomicBoolean();
        androidx.lifecycle.Observer<InboxUiState> observer = state -> {
            if (!state.isLoading() && emitted.compareAndSet(false, true)) {
                inboxFlow.onNext(List.of(conversation("updated", 0)));
            }
        };
        viewModel.getUiState().observeForever(observer);
        try {
            pending.onSuccess(new Result.Success<Boolean>(Boolean.TRUE));
            assertTrue(emitted.get());
            assertFalse(viewModel.getUiState().getValue().isLoading());
            assertEquals("updated", viewModel.getUiState().getValue().getConversations().get(0).getId());
        } finally {
            viewModel.getUiState().removeObserver(observer);
        }
    }

    @Test
    public void unreadCountsMapIntoRowsAndSumToTotalBadge() {
        inboxFlow.onNext(List.of(
                conversation("c-1", 2),
                conversation("c-2", 3),
                conversation("c-3", 0)));

        InboxUiState state = viewModel.getUiState().getValue();
        assertEquals(List.of(2, 3, 0), List.of(
                state.getConversations().get(0).getUnreadCount(),
                state.getConversations().get(1).getUnreadCount(),
                state.getConversations().get(2).getUnreadCount()));
        assertEquals(5, state.getTotalUnread());
    }

    @Test
    public void displayNamePrefersGroupTitleThenPeerName() {
        inboxFlow.onNext(List.of(
                conversation("g-1", 0, "Team", "Team Chat"),
                conversation("c-1", 0, "Peer c-1", null)));

        InboxUiState state = viewModel.getUiState().getValue();
        assertEquals("Team Chat", state.getConversations().get(0).getDisplayName());
        assertEquals("Peer c-1", state.getConversations().get(1).getDisplayName());
    }

    @Test
    public void refreshFailureSurfacesErrorButKeepsList() {
        inboxFlow.onNext(List.of(conversation("c-1", 1)));
        when(repository.refreshInboxPage(false)).thenReturn(Single.just(
                Result.failure(new ApiError.Network("down"))));

        viewModel.refresh();

        InboxUiState state = viewModel.getUiState().getValue();
        assertEquals(new ApiError.Network("down"), state.getError());
        assertEquals(1, state.getConversations().size());
    }

    @Test
    public void successfulRefreshClearsPreviousError() {
        when(repository.refreshInboxPage(false)).thenReturn(Single.just(
                Result.failure(ApiError.RateLimited.INSTANCE)));
        viewModel.refresh();
        assertEquals(ApiError.RateLimited.INSTANCE, viewModel.getUiState().getValue().getError());

        when(repository.refreshInboxPage(false)).thenReturn(Single.just(
                new Result.Success<Boolean>(Boolean.TRUE)));
        viewModel.refresh();

        assertNull(viewModel.getUiState().getValue().getError());
    }

    @Test
    public void concurrentNearEndTriggersShareOnePageRequest() {
        SingleSubject<Result<Boolean>> pending = SingleSubject.create();
        when(repository.loadNextInboxPage()).thenReturn(pending);

        viewModel.loadNextPage();
        viewModel.loadNextPage();

        verify(repository, times(1)).loadNextInboxPage();
        assertTrue(viewModel.getUiState().getValue().isLoadingMore());
        pending.onSuccess(new Result.Success<Boolean>(Boolean.FALSE));
        assertFalse(viewModel.getUiState().getValue().isLoadingMore());
        assertFalse(viewModel.getUiState().getValue().hasMore());
    }

    @Test
    public void failedNextPageKeepsCursorAvailableForRetry() {
        ApiError failure = new ApiError.Network("down");
        when(repository.loadNextInboxPage()).thenReturn(
                Single.just(Result.failure(failure)),
                Single.just(new Result.Success<Boolean>(Boolean.FALSE)));

        viewModel.loadNextPage();

        assertEquals(failure, viewModel.getUiState().getValue().getNextPageError());
        assertTrue(viewModel.getUiState().getValue().hasMore());
        viewModel.loadNextPage();

        assertNull(viewModel.getUiState().getValue().getNextPageError());
        assertFalse(viewModel.getUiState().getValue().hasMore());
        verify(repository, times(2)).loadNextInboxPage();
    }

    @Test
    public void exhaustedInboxDoesNotRequestAnotherPage() {
        when(repository.refreshInboxPage(false)).thenReturn(Single.just(
                new Result.Success<Boolean>(Boolean.FALSE)));

        viewModel.refresh();
        viewModel.loadNextPage();

        assertFalse(viewModel.getUiState().getValue().hasMore());
        verify(repository, never()).loadNextInboxPage();
    }

    @Test
    public void supersededRefreshResultDoesNotLatchHasMore() {
        // A push-triggered refresh can supersede the ViewModel's page-one
        // request; the repository reports INBOX_PAGE_STALE instead of a real
        // hasMore value and the stale result must not freeze paging.
        SingleSubject<Result<Boolean>> pending = SingleSubject.create();
        when(repository.refreshInboxPage(false)).thenReturn(pending);

        viewModel.refresh();
        pending.onSuccess(Result.failure(new ApiError.Unknown(
                ConversationRepository.ERROR_INBOX_PAGE_STALE)));

        InboxUiState state = viewModel.getUiState().getValue();
        assertFalse(state.isLoading());
        assertNull(state.getError());
        assertTrue(state.hasMore());

        // The next page is still requestable after the dropped result.
        viewModel.loadNextPage();
        verify(repository, times(1)).loadNextInboxPage();
    }

    @Test
    public void resetWindowNextPageResultDoesNotLatchHasMore() {
        // loadNextInboxPage() during a refresh's reset window reports
        // INBOX_PAGE_STALE; it must clear the spinner without touching
        // hasMore or the manual-retry nextPageError surface.
        when(repository.loadNextInboxPage()).thenReturn(Single.just(
                Result.failure(new ApiError.Unknown(
                        ConversationRepository.ERROR_INBOX_PAGE_STALE))));

        viewModel.loadNextPage();

        InboxUiState state = viewModel.getUiState().getValue();
        assertFalse(state.isLoadingMore());
        assertNull(state.getNextPageError());
        assertTrue(state.hasMore());

        viewModel.loadNextPage();
        verify(repository, times(2)).loadNextInboxPage();
        assertTrue(viewModel.getUiState().getValue().hasMore());
    }

    @Test
    public void selectedFilterIsPersistedAndRestoredWithVisibleRows() {
        inboxFlow.onNext(List.of(
                conversation("direct-unread", 2),
                conversation("direct-read", 0),
                conversation("group-unread", 1, "Team", "Team Chat")));

        viewModel.selectFilter(InboxFilter.UNREAD);

        InboxUiState selected = viewModel.getUiState().getValue();
        assertEquals(InboxFilter.UNREAD, selected.getSelectedFilter());
        assertEquals(List.of("direct-unread", "group-unread"),
                selected.getVisibleConversations().stream()
                        .map(ConversationSummary::getId).toList());

        InboxViewModel restored = new InboxViewModel(repository, savedStateHandle);

        assertEquals(InboxFilter.UNREAD,
                restored.getUiState().getValue().getSelectedFilter());
        assertEquals(List.of("direct-unread", "group-unread"),
                restored.getUiState().getValue().getVisibleConversations().stream()
                        .map(ConversationSummary::getId).toList());
    }

    @Test
    public void togglePinCallsPinWhenUnpinned() {
        ConversationSummary unpinned = conversation("c-1", 0);
        when(repository.setConversationPinned("c-1", true))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.togglePin(unpinned);

        verify(repository, times(1)).setConversationPinned("c-1", true);
        assertNull(viewModel.getPinError().getValue());
    }

    @Test
    public void setConversationAiOptOutDelegatesToRepository() {
        when(repository.setAiOptOut("c-1", true))
                .thenReturn(Single.just(new Result.Success<>(Boolean.TRUE)));

        viewModel.setConversationAiOptOut("c-1", true);

        verify(repository).setAiOptOut("c-1", true);
    }

    @Test
    public void togglePinCallsUnpinWhenPinned() {
        ConversationSummary pinned = pinnedConversation("c-1");
        when(repository.setConversationPinned("c-1", false))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.togglePin(pinned);

        verify(repository, times(1)).setConversationPinned("c-1", false);
        assertNull(viewModel.getPinError().getValue());
    }

    @Test
    public void togglePinSurfacesCapErrorAndAllowsClearing() {
        ConversationSummary unpinned = conversation("c-1", 0);
        ApiError capError = new ApiError.Unknown("CONVERSATION_PIN_LIMIT");
        when(repository.setConversationPinned("c-1", true))
                .thenReturn(Single.just(Result.failure(capError)));

        viewModel.togglePin(unpinned);

        assertEquals(capError, viewModel.getPinError().getValue());

        viewModel.clearPinError();
        assertNull(viewModel.getPinError().getValue());
    }

    @Test
    public void archivedFilterPreservesPinnedOrderingInsideArchivedVariant() {
        ConversationSummary unpinnedArchived = new ConversationSummary(
                "c-arch-1", "DIRECT", null, "last 1", "Peer 1", 1_700_000_000_100L,
                42L, 0, "Peer 1", null, null, 0L, 0L, null, null, false, null,
                false, null, true, false, false, null);
        ConversationSummary pinnedArchived = new ConversationSummary(
                "c-arch-2", "DIRECT", null, "last 2", "Peer 2", 1_700_000_000_050L,
                42L, 0, "Peer 2", null, null, 0L, 0L, null, null, false, null,
                false, null, true, false, true, 1_700_000_000_500L);
        ConversationSummary activeUnpinned = conversation("c-active", 0);

        // In Room/repository order, pinnedArchived precedes unpinnedArchived
        inboxFlow.onNext(List.of(activeUnpinned, pinnedArchived, unpinnedArchived));

        viewModel.selectFilter(InboxFilter.ARCHIVED);

        List<String> visibleIds = viewModel.getUiState().getValue()
                .getVisibleConversations().stream().map(ConversationSummary::getId).toList();
        assertEquals(List.of("c-arch-2", "c-arch-1"), visibleIds);
    }

    private static ConversationSummary pinnedConversation(String id) {
        return new ConversationSummary(
                id, "DIRECT", null, "last " + id, "Peer " + id, 1_700_000_000_000L,
                42L, 0, "Peer " + id, null, null, 0L, 0L, null, null, false, null,
                false, null, false, false, true, 1_700_000_000_000L);
    }

    @Test
    public void filterSwitchedDuringRefreshRunsAfterTheInFlightRequest() {
        SingleSubject<Result<Boolean>> pending = SingleSubject.create();
        when(repository.refreshInboxPage(false)).thenReturn(pending);
        InboxViewModel switching = new InboxViewModel(repository, new SavedStateHandle());

        switching.selectFilter(InboxFilter.ARCHIVED);

        verify(repository, never()).refreshInboxPage(true);
        pending.onSuccess(new Result.Success<>(Boolean.TRUE));
        verify(repository).refreshInboxPage(true);
    }

    @Test
    public void archivedFilterRequestsArchivedPageAndShowsOnlyArchivedRows() {
        inboxFlow.onNext(List.of(
                conversation("active", 1),
                archived("c-arch", 3)));

        viewModel.selectFilter(InboxFilter.ARCHIVED);

        verify(repository).refreshInboxPage(true);
        assertEquals(List.of("c-arch"), viewModel.getUiState().getValue()
                .getVisibleConversations().stream().map(ConversationSummary::getId).toList());
    }

    @Test
    public void leavingArchivedFilterRefreshesTheDefaultInbox() {
        viewModel.selectFilter(InboxFilter.ARCHIVED);
        clearInvocations(repository);

        viewModel.selectFilter(InboxFilter.ALL);

        verify(repository).refreshInboxPage(false);
    }

    @Test
    public void archivedUnreadRowsDoNotCountTowardTheBadge() {
        inboxFlow.onNext(List.of(
                conversation("active", 2),
                archived("c-arch", 5)));

        assertEquals(2, viewModel.getUiState().getValue().getTotalUnread());
    }

    @Test
    public void selfRemovalNoticeSurfacesAGroupRemovalEvent() {
        PublishProcessor<ConversationRepository.SelfRemovalNotice> removals =
                PublishProcessor.create();
        when(repository.selfRemovals()).thenReturn(removals);
        viewModel = new InboxViewModel(repository, savedStateHandle);

        removals.onNext(new ConversationRepository.SelfRemovalNotice("c-1", "NexaChat Team"));

        InboxSingleLiveEvent.Event<InboxEvent> raw = viewModel.getEvents().getValue();
        assertNotNull(raw);
        InboxEvent event = raw.consume();
        assertNotNull(event);
        assertTrue(event instanceof InboxGroupRemovalEvent);
        assertEquals("NexaChat Team", ((InboxGroupRemovalEvent) event).getGroupTitle());
    }

    @Test
    public void selfRemovalNoticeHeldBeforeAttachSurfacesAnEvent() {
        // The repository delivers a pending notice as soon as a subscriber
        // attaches; the view model must turn it into the same one-shot event.
        when(repository.selfRemovals()).thenReturn(Flowable.just(
                new ConversationRepository.SelfRemovalNotice("c-9", "Late Group")));
        viewModel = new InboxViewModel(repository, savedStateHandle);

        InboxSingleLiveEvent.Event<InboxEvent> raw = viewModel.getEvents().getValue();
        assertNotNull(raw);
        InboxEvent event = raw.consume();
        assertNotNull(event);
        assertTrue(event instanceof InboxGroupRemovalEvent);
        assertEquals("Late Group", ((InboxGroupRemovalEvent) event).getGroupTitle());
    }

    @Test
    public void resolvingNewIdentityDropsStaleConversationsFromPriorAccount() {
        // After a partial wipe, Room can still emit the previous account's rows
        // before the token Maybe resolves; the launcher publish must never pair
        // them with the new user id.
        com.nexachat.core.storage.TokenStore tokenStore =
                org.mockito.Mockito.mock(com.nexachat.core.storage.TokenStore.class);
        com.nexachat.feature.shortcut.ConversationShortcuts shortcuts =
                org.mockito.Mockito.mock(com.nexachat.feature.shortcut.ConversationShortcuts.class);
        com.squareup.moshi.Moshi moshi = new com.squareup.moshi.Moshi.Builder().build();
        io.reactivex.rxjava3.subjects.MaybeSubject<com.nexachat.core.storage.Tokens> tokens =
                io.reactivex.rxjava3.subjects.MaybeSubject.create();
        when(tokenStore.readTokens()).thenReturn(tokens);
        // The stale rows still on disk were claimed by the prior account, so
        // the incoming identity must not adopt them.
        when(tokenStore.readInboxOwnerUserId()).thenReturn(
                io.reactivex.rxjava3.core.Maybe.just("user-a"));
        when(tokenStore.writeInboxOwnerUserId(any()))
                .thenReturn(io.reactivex.rxjava3.core.Completable.complete());

        viewModel = new InboxViewModel(savedStateHandle, repository,
                tokenStore, moshi, null, shortcuts, org.mockito.Mockito.mock(SettingsRepository.class));
        inboxFlow.onNext(List.of(conversation("stale-a", 4)));

        tokens.onSuccess(new com.nexachat.core.storage.Tokens(
                jwt("user-b"), System.currentTimeMillis() + 60_000L, "refresh"));

        assertTrue(viewModel.getUiState().getValue().getConversations().isEmpty());
        org.mockito.Mockito.verify(shortcuts).publish(
                eq("user-b"), eq(java.util.List.of()));

        // Same-id re-resolution must not clear the repopulated list.
        inboxFlow.onNext(List.of(conversation("b-row", 1)));
        assertEquals(1, viewModel.getUiState().getValue().getConversations().size());
    }

    @Test
    public void localInboxHidingIsAppliedInStateAndHideUpdatesRenderedRows() {
        SettingsRepository settings = mock(SettingsRepository.class);
        com.nexachat.core.storage.TokenStore tokenStore =
                mock(com.nexachat.core.storage.TokenStore.class);
        com.nexachat.feature.shortcut.ConversationShortcuts shortcuts =
                mock(com.nexachat.feature.shortcut.ConversationShortcuts.class);
        com.squareup.moshi.Moshi moshi = new com.squareup.moshi.Moshi.Builder().build();
        io.reactivex.rxjava3.subjects.MaybeSubject<com.nexachat.core.storage.Tokens> tokens =
                io.reactivex.rxjava3.subjects.MaybeSubject.create();
        when(tokenStore.readTokens()).thenReturn(tokens);
        when(tokenStore.readInboxOwnerUserId()).thenReturn(
                io.reactivex.rxjava3.core.Maybe.just("user-a"));
        when(tokenStore.writeInboxOwnerUserId(any())).thenReturn(Completable.complete());
        when(settings.hiddenFromLocalInbox(eq("user-a"), eq("hidden"),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        when(settings.hiddenFromLocalInbox(eq("user-a"), eq("visible"),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(false);

        InboxViewModel hiding = new InboxViewModel(savedStateHandle, repository,
                tokenStore, moshi, null, shortcuts, settings);
        tokens.onSuccess(new com.nexachat.core.storage.Tokens(
                jwt("user-a"), System.currentTimeMillis() + 60_000L, "refresh"));
        inboxFlow.onNext(List.of(conversation("hidden", 1), conversation("visible", 2)));

        assertEquals(List.of("visible"),
                hiding.getUiState().getValue().getConversations().stream()
                        .map(ConversationSummary::getId).toList());

        when(settings.hiddenFromLocalInbox(eq("user-a"), eq("visible"),
                org.mockito.ArgumentMatchers.anyLong())).thenReturn(true);
        hiding.hideConversationFromLocalInbox("visible", 42L);

        verify(settings).removeFromLocalInbox("user-a", "visible", 42L);
        assertTrue(hiding.getUiState().getValue().getConversations().isEmpty());
    }

    private static String jwt(String userId) {
        String payload = "{\"sub\":\"" + userId + "\"}";
        return "e30." + java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                + ".signature";
    }

    @Test
    public void muteFailureSurfacesThroughTheOneShotEvent() {
        ApiError failure = new ApiError.Network("down");
        when(repository.muteConversation(eq("c-1"), any(Instant.class)))
                .thenReturn(Single.just(Result.failure(failure)));

        viewModel.muteConversation("c-1", Instant.parse("2026-11-09T01:00:00Z"));

        InboxEvent event = viewModel.getEvents().getValue().consume();
        assertTrue(event instanceof InboxErrorEvent);
        assertEquals(failure, ((InboxErrorEvent) event).getError());
    }

    @Test
    public void successfulMuteSurfacesUndoSnackbarEvent() {
        when(repository.muteConversation(eq("c-1"), any(Instant.class)))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.muteConversation("c-1", Instant.parse("2026-11-09T01:00:00Z"));

        InboxSingleLiveEvent.Event<InboxEvent> raw = viewModel.getEvents().getValue();
        assertNotNull(raw);
        InboxEvent event = raw.consume();
        assertTrue(event instanceof InboxPreferenceSuccess);
        assertNotNull(((InboxPreferenceSuccess) event).getUndo());
    }

    @Test
    public void markUnreadSuccessSurfacesUndoThatMarksRead() {
        when(repository.markUnread("c-1"))
                .thenReturn(Single.just(new Result.Success<Void>(null)));
        when(repository.markReadUpToLatest("c-1"))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.markConversationUnread("c-1");

        InboxEvent event = viewModel.getEvents().getValue().consume();
        assertTrue(event instanceof InboxPreferenceSuccess);
        InboxPreferenceSuccess success = (InboxPreferenceSuccess) event;
        assertEquals(com.nexachat.R.string.conversation_marked_unread, success.getMessageId());
        assertNotNull(success.getUndo());
        success.getUndo().run();
        verify(repository).markReadUpToLatest("c-1");
    }

    @Test
    public void markReadSuccessSurfacesUndoThatMarksUnread() {
        when(repository.markReadUpToLatest("c-1"))
                .thenReturn(Single.just(new Result.Success<Void>(null)));
        when(repository.markUnread("c-1"))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.markConversationRead("c-1");

        InboxEvent event = viewModel.getEvents().getValue().consume();
        assertTrue(event instanceof InboxPreferenceSuccess);
        InboxPreferenceSuccess success = (InboxPreferenceSuccess) event;
        assertEquals(com.nexachat.R.string.conversation_marked_read, success.getMessageId());
        success.getUndo().run();
        verify(repository).markUnread("c-1");
    }

    @Test
    public void archiveActionDelegatesTheRequestedFlag() {
        when(repository.setConversationArchived("c-1", true))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.setConversationArchived("c-1", true);

        verify(repository).setConversationArchived("c-1", true);
    }

    @Test
    public void unarchiveSuccessEmitsTheMovedBackMessage() {
        when(repository.setConversationArchived(eq("c-1"), anyBoolean()))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.setConversationArchived("c-1", false);

        InboxSingleLiveEvent.Event<InboxEvent> raw = viewModel.getEvents().getValue();
        assertNotNull(raw);
        InboxEvent event = raw.consume();
        assertTrue(event instanceof InboxPreferenceSuccess);
        InboxPreferenceSuccess success = (InboxPreferenceSuccess) event;
        assertEquals(com.nexachat.R.string.conversation_unarchived, success.getMessageId());
        assertNotNull(success.getUndo());
        success.getUndo().run();
        verify(repository).setConversationArchived("c-1", true);
    }

    @Test
    public void unarchiveFailureEmitsAnErrorNotASuccessMessage() {
        ApiError failure = new ApiError.Network("down");
        when(repository.setConversationArchived(eq("c-1"), anyBoolean()))
                .thenReturn(Single.just(Result.failure(failure)));

        viewModel.setConversationArchived("c-1", false);

        InboxSingleLiveEvent.Event<InboxEvent> raw = viewModel.getEvents().getValue();
        assertNotNull(raw);
        InboxEvent event = raw.consume();
        assertTrue(event instanceof InboxErrorEvent);
        assertEquals(failure, ((InboxErrorEvent) event).getError());
    }

    @Test
    public void archiveSuccessSurfacesUndoSnackbarEvent() {
        when(repository.setConversationArchived(eq("c-1"), anyBoolean()))
                .thenReturn(Single.just(new Result.Success<Void>(null)));

        viewModel.setConversationArchived("c-1", true);

        InboxSingleLiveEvent.Event<InboxEvent> raw = viewModel.getEvents().getValue();
        assertNotNull(raw);
        InboxEvent event = raw.consume();
        assertNotNull(event);
        assertTrue(event instanceof InboxPreferenceSuccess);
        InboxPreferenceSuccess success = (InboxPreferenceSuccess) event;
        assertEquals(com.nexachat.R.string.conversation_archived, success.getMessageId());
        assertNotNull(success.getUndo());
        success.getUndo().run();
        verify(repository).setConversationArchived("c-1", false);
    }

    private static ConversationSummary conversation(String id, int unread) {
        return conversation(id, unread, "Peer " + id, null);
    }

    private static ConversationSummary archived(String id, int unread) {
        return new ConversationSummary(
                id,
                "DIRECT",
                null,
                "last " + id,
                "Peer " + id,
                1_700_000_000_000L,
                42L,
                unread,
                "Peer " + id,
                null,
                null,
                0L,
                0L,
                null,
                null,
                false,
                null,
                false,
                null,
                true,
                false);
    }

    private static ConversationSummary conversation(
            String id, int unread, String name, String title) {
        return new ConversationSummary(
                id,
                title == null ? "DIRECT" : "GROUP",
                title,
                "last " + id,
                name,
                1_700_000_000_000L,
                42L,
                unread,
                name,
                null,
                null,
                0L,
                null,
                null,
                false,
                null);
    }

    @Test
    public void onClearedDropsPendingVariantRefreshAndRejectsFutureRefreshes() {
        SingleSubject<Result<Boolean>> firstRefresh = SingleSubject.create();
        ConversationRepository clearedRepo = mock(ConversationRepository.class);
        when(clearedRepo.inboxFlow()).thenReturn(BehaviorProcessor.createDefault(List.of()));
        when(clearedRepo.selfRemovals()).thenReturn(Flowable.never());
        when(clearedRepo.refreshInboxPage(false)).thenReturn(firstRefresh);
        when(clearedRepo.refreshInboxPage(true))
                .thenReturn(Single.just(new Result.Success<>(Boolean.TRUE)));

        InboxViewModel vm = new InboxViewModel(clearedRepo, new SavedStateHandle());
        // Queue an archived variant refresh while the initial refresh is in flight.
        vm.selectFilter(InboxFilter.ARCHIVED);
        verify(clearedRepo, times(1)).refreshInboxPage(false);
        verify(clearedRepo, never()).refreshInboxPage(true);

        vm.onCleared();
        firstRefresh.onSuccess(new Result.Success<>(Boolean.TRUE));
        vm.refresh();

        verify(clearedRepo, times(1)).refreshInboxPage(false);
        verify(clearedRepo, never()).refreshInboxPage(true);
    }

    // --- STOMP-aware polling gate (A1/A4) ------------------------------------

    @Test
    public void stompConnectedStartupSkipsChatOpenInboxRestUntilResumeRefresh() {
        com.nexachat.core.network.stomp.RealtimeSession session =
                mock(com.nexachat.core.network.stomp.RealtimeSession.class);
        when(session.isCurrentlyOpen()).thenReturn(true);
        when(session.getIsOpen()).thenReturn(Flowable.just(true));
        clearInvocations(repository);

        InboxViewModel open = new InboxViewModel(repository, new SavedStateHandle(), session);

        // Opening a chat must not fire conversations?limit=30 while STOMP is open.
        verify(repository, never()).refreshInboxPage(false);
        assertTrue(open.isRealtimeOpen());
        assertEquals(Boolean.TRUE, open.getRealtimeConnected().getValue());

        // The standalone Inbox still refreshes once on its first resume because the
        // constructor left the resume throttle unmarked.
        open.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(repository, times(1)).refreshInboxPage(false);

        open.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(repository, times(1)).refreshInboxPage(false);
    }

    @Test
    public void stompDisconnectedStartupKeepsTheFallbackRefresh() {
        com.nexachat.core.network.stomp.RealtimeSession session =
                mock(com.nexachat.core.network.stomp.RealtimeSession.class);
        when(session.isCurrentlyOpen()).thenReturn(false);
        when(session.getIsOpen()).thenReturn(Flowable.just(false));
        clearInvocations(repository);

        InboxViewModel closed = new InboxViewModel(repository, new SavedStateHandle(), session);

        verify(repository, times(1)).refreshInboxPage(false);
        assertFalse(closed.isRealtimeOpen());
        assertEquals(Boolean.FALSE, closed.getRealtimeConnected().getValue());
        // The startup refresh marked the throttle so an immediate resume does not duplicate it.
        closed.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(repository, times(1)).refreshInboxPage(false);
    }

    @Test
    public void realtimeConnectionStateUpdatesLiveDataForThePollingCadence() {
        com.nexachat.core.network.stomp.RealtimeSession session =
                mock(com.nexachat.core.network.stomp.RealtimeSession.class);
        BehaviorProcessor<Boolean> open = BehaviorProcessor.createDefault(false);
        java.util.concurrent.atomic.AtomicBoolean openNow =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        when(session.isCurrentlyOpen()).thenAnswer(invocation -> openNow.get());
        when(session.getIsOpen()).thenReturn(open);
        InboxViewModel vm = new InboxViewModel(repository, new SavedStateHandle(), session);
        assertEquals(Boolean.FALSE, vm.getRealtimeConnected().getValue());

        openNow.set(true);
        open.onNext(true);
        assertEquals(Boolean.TRUE, vm.getRealtimeConnected().getValue());
        assertTrue(vm.isRealtimeOpen());

        openNow.set(false);
        open.onNext(false);
        assertEquals(Boolean.FALSE, vm.getRealtimeConnected().getValue());
        assertFalse(vm.isRealtimeOpen());
    }
}
