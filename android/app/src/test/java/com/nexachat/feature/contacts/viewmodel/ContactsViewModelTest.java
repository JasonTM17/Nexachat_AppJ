package com.nexachat.feature.contacts.viewmodel;


import com.nexachat.feature.contacts.model.SelfContactGuard;
import androidx.arch.core.executor.ArchTaskExecutor;
import androidx.arch.core.executor.TaskExecutor;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.Observer;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.data.support.Contact;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.feature.people.repository.FriendsRepository;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public final class ContactsViewModelTest {

    @Rule public final InstantTaskExecutorRule taskExecutorRule = new InstantTaskExecutorRule();

    private static final String PRIMARY_NAME = "Primary Contact";
    private static final String SECONDARY_NAME = "Secondary Contact";
    private static final String SECONDARY_EMAIL = "secondary@example.test";
    private static final String INITIAL_QUERY = "Pri";
    private static final String REPLACEMENT_QUERY = "Sec";

    private ContactsRepository repository;
    private BehaviorProcessor<List<Contact>> contactsFlow;
    private ContactsViewModel viewModel;
    private final UserDto secondaryUser = new UserDto(
            "u-2", null, SECONDARY_NAME, null, SECONDARY_EMAIL, true);
    private final Contact secondaryContact = new Contact(
            "u-2", null, SECONDARY_NAME, null, null, null, SECONDARY_EMAIL, true);
    private final UserDto user = new UserDto("u-1", "+84912345678", PRIMARY_NAME, null);
    private final Contact contact = new Contact(
            "u-1", "+84912345678", PRIMARY_NAME, null, null, null);

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(scheduler -> Schedulers.trampoline());
        repository = mock(ContactsRepository.class);
        contactsFlow = BehaviorProcessor.createDefault(Collections.emptyList());
        when(repository.getContactsFlow()).thenReturn(contactsFlow.map(java.util.Optional::of));
        when(repository.contacts()).thenReturn(Single.just(
                new Result.Success<>(Collections.emptyList())));
        when(repository.getMe()).thenReturn(Single.just(new Result.Success<>(
                new UserDto("me", "+84900000001", "Me", null))));
        viewModel = new ContactsViewModel(new SavedStateHandle(), repository);
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
    }

    @Test
    public void refreshIfStaleReloadsSharedContactsAfterIntervalOnly() {
        java.util.concurrent.atomic.AtomicLong clock =
                new java.util.concurrent.atomic.AtomicLong(4_000_000L);
        ContactsRepository throttledRepository = mock(ContactsRepository.class);
        when(throttledRepository.getContactsFlow())
                .thenReturn(BehaviorProcessor.createDefault(java.util.Optional.empty()));
        when(throttledRepository.contacts()).thenReturn(Single.just(
                new Result.Success<>(Collections.emptyList())));
        ContactsViewModel throttled = new ContactsViewModel(
                new SavedStateHandle(), throttledRepository, clock::get);
        // The constructor's initial load counts as the last refresh.
        verify(throttledRepository, times(1)).contacts();

        throttled.refreshIfStale(ContactsViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(1)).contacts();

        clock.addAndGet(ContactsViewModel.RESUME_REFRESH_MIN_INTERVAL_MS - 1L);
        throttled.refreshIfStale(ContactsViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(1)).contacts();

        clock.addAndGet(1L);
        throttled.refreshIfStale(ContactsViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(2)).contacts();

        // Immediate repeat is throttled; the periodic tick refreshes again after 30s.
        throttled.refreshIfStale(ContactsViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(2)).contacts();

        clock.addAndGet(ContactsViewModel.PERIODIC_REFRESH_INTERVAL_MS);
        throttled.refreshIfStale(ContactsViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        verify(throttledRepository, times(3)).contacts();
        assertFalse(throttled.getUiState().getValue().isLoading());
    }

    @Test
    public void searchQueryDraftRestoresFromSavedStateHandle() {
        ContactsViewModel restored = new ContactsViewModel(
                new SavedStateHandle(Map.of("search_query", "+849")), repository);

        assertEquals("+849", restored.getUiState().getValue().getQuery());
    }

    @Test
    public void phoneShapedQueryRunsPhoneSearchAndShowsResults() {
        when(repository.searchByPhone(anyString()))
                .thenReturn(Single.just(new Result.Success<>(List.of(user))));
        viewModel.onQueryChange("+84912345678");

        viewModel.search();

        ContactsViewModel.UiState state = viewModel.getUiState().getValue();
        assertEquals(List.of(user), state.getSearchResults());
        assertTrue(state.isSearched());
        assertFalse(state.isLoading());
        verify(repository, times(1)).searchByPhone("+84912345678");
        verify(repository, never()).searchByName(anyString());
    }

    @Test
    public void nameShapedQueryRunsPrefixSearch() {
        when(repository.searchByName(anyString()))
                .thenReturn(Single.just(new Result.Success<>(List.of(user))));
        viewModel.onQueryChange(INITIAL_QUERY);

        viewModel.search();

        assertEquals(List.of(user), viewModel.getUiState().getValue().getSearchResults());
        verify(repository, times(1)).searchByName(INITIAL_QUERY);
        verify(repository, never()).searchByPhone(anyString());
    }

    @Test
    public void blankQueryIsBlockedBeforeRepository() {
        viewModel.onQueryChange("   ");

        viewModel.search();

        assertFalse(viewModel.getUiState().getValue().isSearched());
        assertFalse(viewModel.getUiState().getValue().isLoading());
        verify(repository, never()).searchByPhone(anyString());
        verify(repository, never()).searchByName(anyString());
    }

    @Test
    public void searchWithNoMatchesKeepsSearchedEmptyState() {
        when(repository.searchByName(anyString()))
                .thenReturn(Single.just(new Result.Success<>(Collections.emptyList())));
        viewModel.onQueryChange("Nobody");

        viewModel.search();

        ContactsViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isSearched());
        assertTrue(state.getSearchResults().isEmpty());
        assertNull(state.getError());
    }

    @Test
    public void searchFailureSurfacesErrorAndClearsResults() {
        when(repository.searchByPhone(anyString()))
                .thenReturn(Single.just(Result.failure(ApiError.RateLimited.INSTANCE)));
        viewModel.onQueryChange("0912345678");

        viewModel.search();

        assertEquals(ApiError.RateLimited.INSTANCE, viewModel.getUiState().getValue().getError());
        assertTrue(viewModel.getUiState().getValue().getSearchResults().isEmpty());
    }

    @Test
    public void editingQueryAfterSubmitMarksItUnsubmitted() {
        when(repository.searchByName(anyString()))
                .thenReturn(Single.just(new Result.Success<>(List.of(user))));
        viewModel.onQueryChange(INITIAL_QUERY);
        viewModel.search();
        assertTrue(viewModel.getUiState().getValue().isSearched());

        viewModel.onQueryChange(INITIAL_QUERY + "m");

        assertFalse(viewModel.getUiState().getValue().isSearched());
        assertTrue(viewModel.getUiState().getValue().getSearchResults().isEmpty());
    }

    @Test
    public void searchWhileContactsLoadSurvivesLateRefreshFailure() {
        SingleSubject<Result<List<Contact>>> refresh = SingleSubject.create();
        when(repository.contacts()).thenReturn(refresh);
        when(repository.searchByName(INITIAL_QUERY))
                .thenReturn(Single.just(new Result.Success<>(List.of(user))));
        viewModel.loadContacts();
        viewModel.onQueryChange(INITIAL_QUERY);
        viewModel.search();
        assertFalse(viewModel.currentState().isLoading());
        refresh.onError(new IllegalStateException("offline"));
        assertNull(viewModel.currentState().getError());
        assertEquals(List.of(user), viewModel.currentState().getSearchResults());
    }

    @Test
    public void replacementSearchDoesNotWaitForPreviousQuery() {
        SingleSubject<Result<List<UserDto>>> first = SingleSubject.create();
        SingleSubject<Result<List<UserDto>>> second = SingleSubject.create();
        when(repository.searchByName(INITIAL_QUERY)).thenReturn(first);
        when(repository.searchByName(REPLACEMENT_QUERY)).thenReturn(second);
        viewModel.onQueryChange(INITIAL_QUERY);
        viewModel.search();
        viewModel.onQueryChange(INITIAL_QUERY);
        assertTrue(first.hasObservers());

        viewModel.onQueryChange(REPLACEMENT_QUERY);
        assertFalse(first.hasObservers());
        assertFalse(viewModel.currentState().isLoading());
        viewModel.search();
        first.onSuccess(new Result.Success<>(List.of(user)));
        assertTrue(viewModel.currentState().isLoading());
        assertTrue(viewModel.currentState().getSearchResults().isEmpty());
        second.onSuccess(new Result.Success<>(List.of()));
        assertFalse(viewModel.currentState().isLoading());
        assertTrue(viewModel.currentState().isSearched());
    }

    @Test
    public void typingWithoutSubmitNeverCallsServerSearch() {
        viewModel.onQueryChange("P");
        viewModel.onQueryChange("Pr");
        viewModel.onQueryChange(INITIAL_QUERY);

        verify(repository, never()).searchByName(anyString());
        verify(repository, never()).searchByPhone(anyString());
        verify(repository, never()).searchByEmail(anyString());
    }

    @Test
    public void findUserForAddWithNoMatchMapsToUserNotFound() {
        when(repository.searchByPhone(anyString()))
                .thenReturn(Single.just(new Result.Success<>(Collections.emptyList())));
        viewModel.onAddPhoneChange("0900000000");

        viewModel.findUserForAdd();

        assertEquals(new ApiError.Unknown("USER_NOT_FOUND"),
                viewModel.getUiState().getValue().getAddError());
        assertNull(viewModel.getUiState().getValue().getAddResult());
    }

    @Test
    public void changingAddQueryWhileLookingUpKeepsOnlyTheNewPersonsResult() {
        String firstPhone = "0912345678";
        SingleSubject<Result<List<UserDto>>> first = SingleSubject.create();
        SingleSubject<Result<List<UserDto>>> second = SingleSubject.create();
        when(repository.searchByPhone(firstPhone)).thenReturn(first);
        when(repository.searchByEmail(SECONDARY_EMAIL)).thenReturn(second);
        when(repository.addContactByUserId("u-2")).thenReturn(Single.just(new Result.Success<>(secondaryContact)));

        viewModel.onAddPhoneChange(firstPhone);
        viewModel.findUserForAdd();
        viewModel.onAddPhoneChange(SECONDARY_EMAIL);
        viewModel.findUserForAdd();
        first.onSuccess(new Result.Success<>(List.of(user)));

        assertEquals(SECONDARY_EMAIL, viewModel.getUiState().getValue().getAddPhone());
        assertNull(viewModel.getUiState().getValue().getAddResult());
        assertTrue(viewModel.getUiState().getValue().isAddSearching());
        verify(repository, never()).addContact(anyString());

        second.onSuccess(new Result.Success<>(List.of(secondaryUser)));
        assertEquals(secondaryUser, viewModel.getUiState().getValue().getAddResult());
        viewModel.confirmAdd();
        verify(repository).addContactByUserId("u-2");
        verify(repository, never()).addContact(anyString());
        assertTrue(viewModel.getUiState().getValue().isAddDone());
    }

    @Test
    public void reopeningAddFlowWithSameQueryDiscardsOldFailureAndKeepsNewLookup() {
        String phone = "0912345678";
        SingleSubject<Result<List<UserDto>>> first = SingleSubject.create();
        SingleSubject<Result<List<UserDto>>> second = SingleSubject.create();
        when(repository.searchByPhone(phone)).thenReturn(first, second);

        viewModel.onAddPhoneChange(phone);
        viewModel.findUserForAdd();
        viewModel.resetAddFlow();
        viewModel.onAddPhoneChange(phone);
        viewModel.findUserForAdd();
        viewModel.onAddPhoneChange(phone); // Rebinding the same input preserves the lookup.
        first.onError(new java.io.IOException("synthetic connection failure"));

        assertNull(viewModel.getUiState().getValue().getAddError());
        assertTrue(viewModel.getUiState().getValue().isAddSearching());
        second.onSuccess(new Result.Success<>(List.of(user)));
        assertEquals(user, viewModel.getUiState().getValue().getAddResult());
        assertFalse(viewModel.getUiState().getValue().isAddSearching());
    }

    @Test
    public void dialogConfirmsOnlyDisplayedCurrentResultAndLetsThatAddFinish() {
        String phone = "0912345678";
        SingleSubject<Result<Contact>> addition = SingleSubject.create();
        when(repository.searchByPhone(phone)).thenReturn(Single.just(new Result.Success<>(List.of(user))));
        when(repository.searchByEmail(SECONDARY_EMAIL)).thenReturn(Single.just(new Result.Success<>(List.of(secondaryUser))));
        when(repository.addContactByUserId("u-2")).thenReturn(addition);

        viewModel.onAddPhoneChange(phone);
        viewModel.findUserForAdd();
        UserDto displayed = viewModel.getUiState().getValue().getAddResult();
        viewModel.onAddPhoneChange(SECONDARY_EMAIL);
        viewModel.findUserForAdd();
        viewModel.confirmDisplayedAdd(displayed);
        verify(repository, never()).addContact(anyString());
        verify(repository, never()).addContactByUserId(anyString());

        viewModel.confirmDisplayedAdd(secondaryUser);
        verify(repository).addContactByUserId("u-2");
        assertTrue(viewModel.getUiState().getValue().isAdding());
        viewModel.onAddPhoneChange(phone);
        assertEquals(SECONDARY_EMAIL, viewModel.getUiState().getValue().getAddPhone());
        addition.onSuccess(new Result.Success<>(secondaryContact));
        assertTrue(viewModel.getUiState().getValue().isAddDone());
    }

    @Test
    public void completedAddFromDismissedDialogUpdatesContactsWithoutCompletingNewDialog() {
        String firstPhone = user.getPhone();
        SingleSubject<Result<Contact>> firstAdd = SingleSubject.create();
        SingleSubject<Result<Contact>> secondAdd = SingleSubject.create();
        when(repository.searchByPhone(firstPhone)).thenReturn(Single.just(new Result.Success<>(List.of(user))));
        when(repository.searchByEmail(SECONDARY_EMAIL)).thenReturn(Single.just(new Result.Success<>(List.of(secondaryUser))));
        when(repository.addContactByUserId("u-1")).thenReturn(firstAdd);
        when(repository.addContactByUserId("u-2")).thenReturn(secondAdd);

        viewModel.onAddPhoneChange(firstPhone);
        viewModel.findUserForAdd();
        viewModel.confirmDisplayedAdd(user);
        viewModel.resetAddFlow();
        viewModel.onAddPhoneChange(SECONDARY_EMAIL);
        viewModel.findUserForAdd();
        viewModel.confirmDisplayedAdd(secondaryUser);
        verify(repository).addContactByUserId("u-1");
        verify(repository).addContactByUserId("u-2");

        contactsFlow.onNext(List.of(contact));
        firstAdd.onSuccess(new Result.Success<>(contact));
        ContactsViewModel.UiState current = viewModel.getUiState().getValue();
        assertEquals(List.of(contact), current.getContacts());
        assertEquals(SECONDARY_EMAIL, current.getAddPhone());
        assertEquals(secondaryUser, current.getAddResult());
        assertTrue(current.isAdding());
        assertFalse(current.isAddDone());
        assertNull(current.getAddError());

        contactsFlow.onNext(List.of(contact, secondaryContact));
        secondAdd.onSuccess(new Result.Success<>(secondaryContact));
        assertFalse(viewModel.getUiState().getValue().isAdding());
        assertTrue(viewModel.getUiState().getValue().isAddDone());
        assertEquals(List.of(contact, secondaryContact), viewModel.getUiState().getValue().getContacts());
    }

    @Test
    public void reopeningDialogCanReadResetStateBeforeOldCompletionIsReplacedInLiveData() {
        String phone = user.getPhone();
        when(repository.searchByPhone(phone)).thenReturn(Single.just(new Result.Success<>(List.of(user))));
        when(repository.addContactByUserId("u-1")).thenReturn(Single.just(new Result.Success<>(contact)));
        viewModel.onAddPhoneChange(phone);
        viewModel.findUserForAdd();
        viewModel.confirmDisplayedAdd(user);
        assertTrue(viewModel.getUiState().getValue().isAddDone());

        ArrayDeque<Runnable> mainQueue = new ArrayDeque<>();
        ArchTaskExecutor.getInstance().setDelegate(new TaskExecutor() {
            @Override public void executeOnDiskIO(Runnable runnable) { runnable.run(); }
            @Override public void postToMainThread(Runnable runnable) { mainQueue.add(runnable); }
            @Override public boolean isMainThread() { return true; }
        });
        try {
            viewModel.resetAddFlow();
            viewModel.onAddPhoneChange(SECONDARY_EMAIL);

            assertTrue(viewModel.getUiState().getValue().isAddDone());
            assertFalse(viewModel.currentState().isAddDone());
            assertEquals(SECONDARY_EMAIL, viewModel.currentState().getAddPhone());
            assertNull(viewModel.currentState().getAddResult());
        } finally {
            while (!mainQueue.isEmpty()) {
                mainQueue.removeFirst().run();
            }
        }
        assertEquals(SECONDARY_EMAIL, viewModel.getUiState().getValue().getAddPhone());
        assertFalse(viewModel.getUiState().getValue().isAddDone());
    }

    @Test
    public void duplicateAddMapsToAlreadyContactState() {
        when(repository.addContact(anyString()))
                .thenReturn(Single.just(Result.failure(ApiError.PhoneExists.INSTANCE)));
        viewModel.onAddPhoneChange("0912345678");

        viewModel.confirmAdd();

        assertEquals(ApiError.PhoneExists.INSTANCE, viewModel.getUiState().getValue().getAddError());
        assertFalse(viewModel.getUiState().getValue().isAddDone());
        verify(repository, times(1)).addContact("0912345678");
    }

    @Test
    public void successfulAddSetsAddDoneAndSharedCacheEmitsContact() {
        when(repository.addContact(anyString())).thenAnswer(invocation -> {
            contactsFlow.onNext(List.of(contact));
            return Single.just(new Result.Success<>(contact));
        });
        viewModel.onAddPhoneChange("0912345678");

        viewModel.confirmAdd();

        ContactsViewModel.UiState state = viewModel.getUiState().getValue();
        assertTrue(state.isAddDone());
        assertNull(state.getAddError());
        assertEquals(List.of(contact), state.getContacts());
    }

    @Test
    public void contactAddedByAnotherViewModelAppearsInThisList() {
        new ContactsViewModel(new SavedStateHandle(), repository);

        contactsFlow.onNext(List.of(contact));

        assertEquals(List.of(contact), viewModel.getUiState().getValue().getContacts());
    }

    @Test
    public void contactRemovedByAnotherViewModelDisappearsFromThisList() {
        new ContactsViewModel(new SavedStateHandle(), repository);
        contactsFlow.onNext(List.of(contact));
        assertEquals(List.of(contact), viewModel.getUiState().getValue().getContacts());

        contactsFlow.onNext(Collections.emptyList());

        assertTrue(viewModel.getUiState().getValue().getContacts().isEmpty());
    }

    @Test
    public void absentCacheSnapshotClearsContactsFromThePreviousSession() {
        BehaviorProcessor<java.util.Optional<List<Contact>>> scoped =
                BehaviorProcessor.createDefault(java.util.Optional.of(List.of(contact)));
        when(repository.getContactsFlow()).thenReturn(scoped);
        ContactsViewModel scopedViewModel = new ContactsViewModel(new SavedStateHandle(), repository);
        assertEquals(List.of(contact), scopedViewModel.getUiState().getValue().getContacts());

        scoped.onNext(java.util.Optional.empty());

        assertTrue(scopedViewModel.getUiState().getValue().getContacts().isEmpty());
        assertFalse(scopedViewModel.getUiState().getValue().isContactsLoaded());
    }

    @Test
    public void searchResultForExistingContactOpensContactActions() {
        contactsFlow.onNext(List.of(contact));

        viewModel.openUserDetail(user);

        assertEquals(contact.getUserId(), viewModel.getUiState().getValue()
                .getDetailContact().getUserId());
        assertEquals(user.getId(), viewModel.getUiState().getValue().getDetailUser().getId());
    }

    private static FriendsRepository.Overview emptyOverview() {
        return new FriendsRepository.Overview(List.of(), List.of(), List.of(), List.of());
    }

    private static Result<FriendsRepository.Overview> overviewSuccess(FriendsRepository.Overview o) {
        return new Result.Success<>(o);
    }

    @Test
    public void requestSelectedFriendSendsRequestForNonContactAndShowsSentState() {
        FriendsRepository friends = mock(FriendsRepository.class);
        when(friends.overview()).thenReturn(Single.just(overviewSuccess(emptyOverview())));
        when(friends.act(FriendsRepository.Action.REQUEST, "u-1"))
                .thenReturn(Single.just(new Result.Success<>(null)));
        ContactsViewModel withFriends = new ContactsViewModel(
                new SavedStateHandle(), repository, friends);
        withFriends.openUserDetail(user);

        withFriends.requestSelectedFriend();

        verify(friends, times(1)).act(FriendsRepository.Action.REQUEST, "u-1");
        ContactsViewModel.UiState state = withFriends.getUiState().getValue();
        assertTrue(state.isDetailFriendSent());
        assertEquals(ContactsViewModel.DetailFriendState.OUTGOING, state.getDetailFriendState());
        assertFalse(state.isDetailBusy());
        assertEquals(0, state.getDetailFriendErrorRes());
        // A sent request cannot be fired again from the same detail session.
        withFriends.requestSelectedFriend();
        verify(friends, times(1)).act(FriendsRepository.Action.REQUEST, "u-1");
    }

    @Test
    public void openUserDetailLoadsIncomingOutgoingAndMutualStatesFromOverview() {
        FriendsRepository.Person outgoing = new FriendsRepository.Person("u-out", "Out", null);
        FriendsRepository.Person incoming = new FriendsRepository.Person("u-in", "In", null);
        FriendsRepository.Person mutual = new FriendsRepository.Person("u-friend", "Friend", null);
        FriendsRepository friends = mock(FriendsRepository.class);
        when(friends.overview()).thenReturn(Single.just(overviewSuccess(
                new FriendsRepository.Overview(List.of(), List.of(incoming), List.of(outgoing),
                        List.of(mutual)))));
        ContactsViewModel vm = new ContactsViewModel(new SavedStateHandle(), repository, friends);

        vm.openUserDetail(new UserDto("u-out", null, "Out", null));
        assertEquals(ContactsViewModel.DetailFriendState.OUTGOING,
                vm.getUiState().getValue().getDetailFriendState());
        vm.requestSelectedFriend();
        verify(friends, never()).act(any(), anyString());

        vm.openUserDetail(new UserDto("u-in", null, "In", null));
        assertEquals(ContactsViewModel.DetailFriendState.INCOMING,
                vm.getUiState().getValue().getDetailFriendState());

        vm.openUserDetail(new UserDto("u-friend", null, "Friend", null));
        assertEquals(ContactsViewModel.DetailFriendState.FRIENDS,
                vm.getUiState().getValue().getDetailFriendState());

        vm.openUserDetail(new UserDto("u-none", null, "None", null));
        assertEquals(ContactsViewModel.DetailFriendState.NONE,
                vm.getUiState().getValue().getDetailFriendState());
    }

    @Test
    public void requestSelectedFriendIgnoresContactsAndMapsCooldownStaleAndGeneric() {
        FriendsRepository friends = mock(FriendsRepository.class);
        when(friends.overview()).thenReturn(Single.just(overviewSuccess(emptyOverview())));
        ContactsViewModel withFriends = new ContactsViewModel(
                new SavedStateHandle(), repository, friends);
        withFriends.openContactDetail(contact);
        withFriends.requestSelectedFriend();
        verify(friends, never()).act(any(), anyString());

        when(friends.act(FriendsRepository.Action.REQUEST, "u-1")).thenReturn(
                Single.just(Result.failure(ApiError.RateLimited.INSTANCE)),
                Single.just(Result.failure(new ApiError.Unknown("FRIEND_REQUEST_PENDING", 409))),
                Single.just(Result.failure(new ApiError.Unknown("ALREADY_CONTACT", 409))),
                Single.just(Result.failure(new ApiError.Unknown("USER_NOT_FOUND", 404))),
                Single.just(Result.failure(new ApiError.Network("offline"))));

        withFriends.openUserDetail(user);
        withFriends.requestSelectedFriend();
        assertEquals(R.string.people_action_cooldown,
                withFriends.getUiState().getValue().getDetailFriendErrorRes());
        assertFalse(withFriends.getUiState().getValue().isDetailFriendSent());
        assertFalse(withFriends.getUiState().getValue().isDetailBusy());

        withFriends.openUserDetail(user);
        withFriends.requestSelectedFriend();
        assertEquals(ContactsViewModel.DetailFriendState.INCOMING,
                withFriends.getUiState().getValue().getDetailFriendState());
        assertEquals(0, withFriends.getUiState().getValue().getDetailFriendErrorRes());

        withFriends.openUserDetail(user);
        withFriends.requestSelectedFriend();
        assertEquals(ContactsViewModel.DetailFriendState.FRIENDS,
                withFriends.getUiState().getValue().getDetailFriendState());
        assertEquals(0, withFriends.getUiState().getValue().getDetailFriendErrorRes());

        withFriends.openUserDetail(user);
        withFriends.requestSelectedFriend();
        assertEquals(R.string.people_stale,
                withFriends.getUiState().getValue().getDetailFriendErrorRes());

        withFriends.openUserDetail(user);
        withFriends.requestSelectedFriend();
        assertEquals(R.string.people_action_failed,
                withFriends.getUiState().getValue().getDetailFriendErrorRes());
    }

    @Test
    public void delayedFriendRequestResultDoesNotLeakIntoNextDetail() {
        FriendsRepository friends = mock(FriendsRepository.class);
        when(friends.overview()).thenReturn(Single.just(overviewSuccess(emptyOverview())));
        SingleSubject<Result<Void>> pending = SingleSubject.create();
        when(friends.act(FriendsRepository.Action.REQUEST, "u-1")).thenReturn(pending);
        ContactsViewModel vm = new ContactsViewModel(new SavedStateHandle(), repository, friends);
        UserDto other = new UserDto("u-2", null, SECONDARY_NAME, null);

        vm.openUserDetail(user);
        vm.requestSelectedFriend();
        vm.closeDetail();
        vm.openUserDetail(other);
        pending.onSuccess(new Result.Success<>(null));

        ContactsViewModel.UiState state = vm.getUiState().getValue();
        assertEquals("u-2", state.getDetailUser().getId());
        assertEquals(ContactsViewModel.DetailFriendState.NONE, state.getDetailFriendState());
        assertFalse(state.isDetailFriendSent());
        assertFalse(state.isDetailBusy());
    }

    @Test
    public void requestSelectedFriendIgnoresSessionExpiredWithoutNotice() {
        FriendsRepository friends = mock(FriendsRepository.class);
        when(friends.overview()).thenReturn(Single.just(overviewSuccess(emptyOverview())));
        when(friends.act(FriendsRepository.Action.REQUEST, "u-1"))
                .thenReturn(Single.just(Result.failure(ApiError.SessionExpired.INSTANCE)));
        ContactsViewModel withFriends = new ContactsViewModel(
                new SavedStateHandle(), repository, friends);
        withFriends.openUserDetail(user);

        withFriends.requestSelectedFriend();

        ContactsViewModel.UiState state = withFriends.getUiState().getValue();
        assertFalse(state.isDetailBusy());
        assertFalse(state.isDetailFriendSent());
        assertEquals(0, state.getDetailFriendErrorRes());
    }

    @Test
    public void messageSelectedEmitsOpenConversationWithReturnedId() {
        when(repository.openDirectConversation(any(), any()))
                .thenReturn(Single.just(new Result.Success<>("conv-42")));
        List<ContactsViewModel.Event> events = observeEvents();
        viewModel.openContactDetail(contact);

        viewModel.messageSelected();

        assertEquals(List.of(new ContactsViewModel.Event.OpenConversation("conv-42")), events);
        verify(repository, times(1)).openDirectConversation("u-1", "+84912345678");
    }

    @Test
    public void messageFailureSurfacesErrorAndEmitsNoEvent() {
        when(repository.openDirectConversation(any(), any()))
                .thenReturn(Single.just(Result.failure(new ApiError.Network(null))));
        List<ContactsViewModel.Event> events = observeEvents();
        viewModel.openContactDetail(contact);

        viewModel.messageSelected();

        assertTrue(events.isEmpty());
        assertEquals(new ApiError.Network(null), viewModel.getUiState().getValue().getDetailError());
    }

    @Test
    public void invalidAddPhoneShowsSpecificFormatErrorInsteadOfGenericFailure() {
        viewModel.onAddPhoneChange("not-a-phone");

        viewModel.findUserForAdd();

        assertEquals(new ApiError.Unknown("INVALID_CONTACT_INPUT"),
                viewModel.getUiState().getValue().getAddError());
        verify(repository, never()).searchByPhone(anyString());
    }

    @Test
    public void emailLookupUsesSearchByEmailAndAddsConfirmedUserById() {
        when(repository.searchByEmail(anyString()))
                .thenReturn(Single.just(new Result.Success<>(List.of(secondaryUser))));
        when(repository.addContactByUserId("u-2"))
                .thenReturn(Single.just(new Result.Success<>(secondaryContact)));
        viewModel.onAddPhoneChange(SECONDARY_EMAIL);

        viewModel.findUserForAdd();
        viewModel.confirmAdd();

        verify(repository, times(1)).searchByEmail(SECONDARY_EMAIL);
        verify(repository, times(1)).addContactByUserId("u-2");
        assertTrue(viewModel.getUiState().getValue().isAddDone());
    }

    @Test
    public void addingSignedInPhoneUsesDedicatedErrorWithoutCallingServer() {
        when(repository.getMe()).thenReturn(Single.just(new Result.Success<>(
                new UserDto("me", "+84912345678", "Me", null))));
        viewModel.onAddPhoneChange("0912 345 678");

        viewModel.confirmAdd();

        assertEquals(new ApiError.Unknown(SelfContactGuard.ERROR_CODE),
                viewModel.getUiState().getValue().getAddError());
        assertFalse(viewModel.getUiState().getValue().isAdding());
        verify(repository, never()).addContact(anyString());
    }

    @Test
    public void unifiedSearchFiltersConversationsAndGroupsByNameOrSnippet() {
        ConversationRepository convRepo = mock(ConversationRepository.class);
        ConversationSummary direct = new ConversationSummary(
                "c-1", "DIRECT", null, "Meet at the library", PRIMARY_NAME,
                200L, 5L, 0, PRIMARY_NAME, null, null, 0L, 0L, null, "u-1", false, null);
        ConversationSummary group = new ConversationSummary(
                "c-2", "GROUP", "Weekend Hiking", "Trailhead 7am", SECONDARY_NAME,
                150L, 3L, 1, null, null, null, 0L, 0L, "MEMBER", null, false, null);
        when(convRepo.inboxFlow()).thenReturn(Flowable.just(List.of(direct, group)));

        ContactsViewModel unified = new ContactsViewModel(
                new SavedStateHandle(), repository, convRepo);

        assertEquals(2, unified.getMatchedConversations().getValue().size());

        unified.onQueryChange("hiking");
        List<ConversationSummary> groupMatch = unified.getMatchedConversations().getValue();
        assertEquals(1, groupMatch.size());
        assertEquals("c-2", groupMatch.get(0).getId());

        unified.onQueryChange("library");
        List<ConversationSummary> snippetMatch = unified.getMatchedConversations().getValue();
        assertEquals(1, snippetMatch.size());
        assertEquals("c-1", snippetMatch.get(0).getId());
    }

    @Test
    public void scopedMessageSearchIncludesUnmatchedNamesAndExcludesEncryptedChats() {
        ConversationRepository convRepo = mock(ConversationRepository.class);
        ConversationSummary visible = mock(ConversationSummary.class);
        ConversationSummary encrypted = mock(ConversationSummary.class);
        when(visible.getId()).thenReturn("room");
        when(encrypted.getId()).thenReturn("private");
        when(encrypted.isE2eeEnabled()).thenReturn(true);
        when(convRepo.inboxFlow()).thenReturn(Flowable.just(List.of(visible, encrypted)));
        ContactsViewModel unified = new ContactsViewModel(new SavedStateHandle(), repository, convRepo);
        unified.onQueryChange("older message");
        assertEquals(List.of(visible), unified.messageSearchScopes());
    }

    @Test
    public void savingAliasRefreshesInboxAndKeepsSavedValue() {
        ConversationRepository convRepo = mock(ConversationRepository.class);
        when(convRepo.inboxFlow()).thenReturn(Flowable.empty());
        when(convRepo.refreshInbox()).thenReturn(Single.just(new Result.Success<Void>(null)));
        Contact aliased = new Contact(
                "u-1", "+84912345678", PRIMARY_NAME, "Sếp", null, null);
        when(repository.setAlias("u-1", "Sếp")).thenReturn(Single.just(new Result.Success<>(aliased)));
        ContactsViewModel unified = new ContactsViewModel(
                new SavedStateHandle(), repository, convRepo);

        unified.openContactDetail(contact);
        unified.onAliasChange("  Sếp  ");
        unified.saveAlias();

        verify(repository).setAlias("u-1", "Sếp");
        verify(convRepo, times(1)).refreshInbox();
        ContactsViewModel.UiState state = unified.getUiState().getValue();
        assertEquals("Sếp", state.getDetailContact().getAliasName());
        assertEquals("Sếp", state.getAliasInput());
        assertFalse(state.isDetailBusy());
    }

    @Test
    public void realtimeConnectionStateIsExposedForTheContactsPollingGate() {
        com.nexachat.core.network.stomp.RealtimeSession session =
                mock(com.nexachat.core.network.stomp.RealtimeSession.class);
        BehaviorProcessor<Boolean> open = BehaviorProcessor.createDefault(true);
        java.util.concurrent.atomic.AtomicBoolean openNow =
                new java.util.concurrent.atomic.AtomicBoolean(true);
        when(session.isCurrentlyOpen()).thenAnswer(invocation -> openNow.get());
        when(session.getIsOpen()).thenReturn(open);
        org.mockito.Mockito.clearInvocations(repository);

        ContactsViewModel contacts =
                new ContactsViewModel(new SavedStateHandle(), repository, session);

        assertEquals(Boolean.TRUE, contacts.getRealtimeConnected().getValue());
        assertTrue(contacts.isRealtimeOpen());
        // The screen still loads its data once; only the periodic REST cadence is slowed.
        verify(repository, times(1)).contacts();

        openNow.set(false);
        open.onNext(false);
        assertEquals(Boolean.FALSE, contacts.getRealtimeConnected().getValue());
        assertFalse(contacts.isRealtimeOpen());

        openNow.set(true);
        open.onNext(true);
        assertEquals(Boolean.TRUE, contacts.getRealtimeConnected().getValue());
        assertTrue(contacts.isRealtimeOpen());
    }

    private List<ContactsViewModel.Event> observeEvents() {
        List<ContactsViewModel.Event> events = new ArrayList<>();
        Observer<ContactsViewModel.Event> observer = events::add;
        viewModel.getEvents().observeForever(observer);
        return events;
    }
}
