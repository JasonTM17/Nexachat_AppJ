package com.nexachat.feature.people.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.feature.people.repository.FriendsRepository.Action;
import com.nexachat.feature.people.repository.FriendsRepository.Overview;
import com.nexachat.feature.people.repository.FriendsRepository.Person;
import com.nexachat.feature.people.viewmodel.PeopleViewModel.Event;
import com.nexachat.feature.people.viewmodel.PeopleViewModel.LoadFailure;
import com.nexachat.feature.people.viewmodel.PeopleViewModel.UiState;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import com.nexachat.feature.people.model.PeopleTab;
import com.nexachat.feature.people.repository.FriendsRepository;
public final class PeopleViewModelTest {

    @Rule public final InstantTaskExecutorRule taskExecutorRule = new InstantTaskExecutorRule();

    private FriendsRepository friends;
    private ContactsRepository contacts;
    private SavedStateHandle handle;

    private static final Person ME = new Person("me", "Me", null);
    private static final Person LAN = new Person("lan", "Lan", "https://example.test/lan.png");
    private static final Person MINH = new Person("minh", "Minh", null);
    private static final Person AN = new Person("an", "An", null);
    private static final Person BINH = new Person("binh", "Bình", null);

    @Before
    public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(scheduler -> Schedulers.trampoline());
        friends = mock(FriendsRepository.class);
        contacts = mock(ContactsRepository.class);
        handle = new SavedStateHandle();
        when(friends.overview()).thenReturn(Single.just(success(overview(
                List.of(LAN), List.of(AN), List.of(MINH), List.of(BINH)))));
        when(contacts.contacts()).thenReturn(Single.just(
                new Result.Success<>(List.of())));
        when(contacts.openDirectConversation(anyString(), eq(null)))
                .thenReturn(Single.just(new Result.Success<>("conv-1")));
    }

    @After
    public void tearDown() {
        RxJavaPlugins.reset();
    }

    private PeopleViewModel model() {
        return new PeopleViewModel(handle, friends, contacts, "me");
    }

    private PeopleViewModel modelWithOverview(Result<Overview> result) {
        when(friends.overview()).thenReturn(Single.just(result));
        return model();
    }

    private static Result<Overview> success(Overview overview) {
        return new Result.Success<>(overview);
    }

    private static Overview overview(
            List<Person> suggestions,
            List<Person> incoming,
            List<Person> outgoing,
            List<Person> friendsList) {
        return new Overview(suggestions, incoming, outgoing, friendsList);
    }

    private UiState state(PeopleViewModel vm) {
        return vm.getUiState().getValue();
    }

    @Test
    public void startLoadsOverviewFiltersSelfAndDefaultsToSuggestions() {
        when(friends.overview()).thenReturn(Single.just(success(overview(
                List.of(ME, LAN, MINH), List.of(AN), List.of(BINH), List.of(LAN)))));
        PeopleViewModel vm = model();

        vm.start(PeopleTab.SUGGESTIONS, null);

        UiState state = state(vm);
        assertTrue(state.isLoaded());
        assertFalse(state.isLoading());
        assertFalse(state.isActing());
        assertEquals(PeopleTab.SUGGESTIONS, state.getTab());
        assertEquals(List.of(LAN, MINH), state.getSuggestions());
        assertEquals(List.of(AN), state.getIncoming());
        assertEquals(List.of(BINH), state.getOutgoing());
        assertEquals(List.of(LAN), state.getFriends());
        assertFalse(state.showsInitialLoading());
        assertFalse(state.showsError());
        verify(friends, times(1)).overview();

        vm.start(PeopleTab.FRIENDS, null);
        verify(friends, times(1)).overview();
    }

    @Test
    public void friendsLandingRedirectsOnlyWhenEmptyAndKeepsOtherRequestedTabs() {
        PeopleViewModel emptyFriends = modelWithOverview(success(overview(
                List.of(LAN), List.of(), List.of(), List.of())));
        emptyFriends.start(PeopleTab.FRIENDS, null);
        assertEquals(PeopleTab.SUGGESTIONS, state(emptyFriends).getTab());

        PeopleViewModel nonEmpty = modelWithOverview(success(overview(
                List.of(LAN), List.of(), List.of(), List.of(BINH))));
        nonEmpty.start(PeopleTab.FRIENDS, null);
        assertEquals(PeopleTab.FRIENDS, state(nonEmpty).getTab());

        PeopleViewModel emptyIncoming = modelWithOverview(success(overview(
                List.of(LAN), List.of(), List.of(), List.of())));
        emptyIncoming.start(PeopleTab.INCOMING, null);
        assertEquals(PeopleTab.INCOMING, state(emptyIncoming).getTab());
    }

    @Test
    public void savedTabAndQuerySurviveProcessDeathAndOverviewReloads() {
        PeopleViewModel first = model();
        first.start(PeopleTab.SUGGESTIONS, null);
        first.selectTab(PeopleTab.OUTGOING);
        first.setQuery("an");
        assertEquals(PeopleTab.OUTGOING, state(first).getTab());
        assertEquals("an", state(first).getQuery());

        PeopleViewModel restored = new PeopleViewModel(handle, friends, contacts, "me");
        restored.start(PeopleTab.SUGGESTIONS, null);

        assertEquals(PeopleTab.OUTGOING, state(restored).getTab());
        assertEquals("an", state(restored).getQuery());
        verify(friends, times(2)).overview();
    }

    @Test
    public void selectTabClearsQueryAndIgnoresBusyOrUnloadedState() {
        PeopleViewModel unloaded = model();
        unloaded.selectTab(PeopleTab.FRIENDS);
        assertEquals(PeopleTab.SUGGESTIONS, state(unloaded).getTab());

        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);
        vm.setQuery("la");
        vm.selectTab(PeopleTab.INCOMING);
        assertEquals(PeopleTab.INCOMING, state(vm).getTab());
        assertEquals("", state(vm).getQuery());
        assertEquals("incoming", handle.get(PeopleViewModel.KEY_TAB));
        assertEquals("", handle.get(PeopleViewModel.KEY_QUERY));

        SingleSubject<Result<Overview>> pending = SingleSubject.create();
        when(friends.overview()).thenReturn(pending);
        PeopleViewModel busyVm = new PeopleViewModel(
                new SavedStateHandle(), friends, contacts, "me");
        busyVm.start(PeopleTab.SUGGESTIONS, null);
        busyVm.selectTab(PeopleTab.FRIENDS);
        assertEquals(PeopleTab.SUGGESTIONS, state(busyVm).getTab());
        pending.onSuccess(success(overview(List.of(LAN), List.of(), List.of(), List.of())));
    }

    @Test
    public void localSearchFiltersFoldedNamesAndMovesHighlightToFirstWithoutReload() {
        Person dang = new Person("dang", "Đặng Văn A", null);
        Person dangB = new Person("dangb", "Dang B", null);
        when(friends.overview()).thenReturn(Single.just(success(overview(
                List.of(dang, LAN, dangB), List.of(), List.of(), List.of()))));
        PeopleViewModel vm = model();

        vm.start(PeopleTab.SUGGESTIONS, "dangb");
        assertEquals(List.of(dangB, dang, LAN), state(vm).visiblePeople());

        vm.setQuery("dang");
        List<Person> visible = state(vm).visiblePeople();
        assertEquals(2, visible.size());
        assertEquals(dangB, visible.get(0));
        assertEquals(dang, visible.get(1));

        vm.setQuery("khong-co");
        assertTrue(state(vm).visiblePeople().isEmpty());
        verify(friends, times(1)).overview();
    }

    @Test
    public void queryIsClampedToMaximumLength() {
        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);

        vm.setQuery("x".repeat(150));

        assertEquals(PeopleViewModel.MAX_QUERY_LENGTH, state(vm).getQuery().length());
    }

    @Test
    public void requestSuccessReloadsKeepsCurrentTabQueryAndEmitsDoneNotice() {
        Overview first = overview(List.of(LAN), List.of(), List.of(), List.of());
        Overview second = overview(List.of(), List.of(), List.of(LAN), List.of());
        when(friends.overview()).thenReturn(
                Single.just(success(first)), Single.just(success(second)));
        when(friends.act(Action.REQUEST, LAN.userId())).thenReturn(
                Single.just(new Result.Success<>(null)));
        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);
        vm.setQuery("La");

        vm.performAction(LAN, Action.REQUEST);

        verify(friends).act(Action.REQUEST, LAN.userId());
        UiState state = state(vm);
        assertFalse(state.isActing());
        assertFalse(state.isLoading());
        assertEquals(PeopleTab.SUGGESTIONS, state.getTab());
        assertEquals("La", state.getQuery());
        assertEquals(List.of(LAN), state.getOutgoing());
        assertTrue(state.getSuggestions().isEmpty());
        assertEquals(new Event.Feedback(R.string.people_done_request), vm.consumeEvent());
        assertNull(vm.consumeEvent());
        verify(contacts, never()).contacts();
    }

    @Test
    public void hideDeclineAndCancelStayOnTheirTabWithTheirDoneNotices() {
        Overview one = overview(List.of(LAN), List.of(AN), List.of(MINH), List.of());
        Overview empty = overview(List.of(), List.of(), List.of(), List.of());
        when(friends.overview()).thenReturn(
                Single.just(success(one)), Single.just(success(empty)),
                Single.just(success(one)), Single.just(success(empty)),
                Single.just(success(one)), Single.just(success(empty)));
        when(friends.act(Action.HIDE, LAN.userId())).thenReturn(
                Single.just(new Result.Success<>(null)));
        when(friends.act(Action.DECLINE, AN.userId())).thenReturn(
                Single.just(new Result.Success<>(null)));
        when(friends.act(Action.CANCEL, MINH.userId())).thenReturn(
                Single.just(new Result.Success<>(null)));

        PeopleViewModel suggestions = model();
        suggestions.start(PeopleTab.SUGGESTIONS, null);
        suggestions.performAction(LAN, Action.HIDE);
        assertEquals(PeopleTab.SUGGESTIONS, state(suggestions).getTab());
        assertEquals(new Event.Feedback(R.string.people_done_hide),
                suggestions.consumeEvent());

        PeopleViewModel incoming = model();
        incoming.start(PeopleTab.INCOMING, null);
        incoming.performAction(AN, Action.DECLINE);
        assertEquals(PeopleTab.INCOMING, state(incoming).getTab());
        assertTrue(state(incoming).getIncoming().isEmpty());
        assertEquals(new Event.Feedback(R.string.people_done_decline),
                incoming.consumeEvent());

        PeopleViewModel outgoing = model();
        outgoing.start(PeopleTab.OUTGOING, null);
        outgoing.performAction(MINH, Action.CANCEL);
        assertEquals(PeopleTab.OUTGOING, state(outgoing).getTab());
        assertTrue(state(outgoing).getOutgoing().isEmpty());
        assertEquals(new Event.Feedback(R.string.people_done_cancel),
                outgoing.consumeEvent());
        verify(friends, times(6)).overview();
    }

    @Test
    public void acceptSwitchesToFriendsClearsQueryRefreshesContactsAndHighlightsFirst() {
        Overview first = overview(List.of(LAN), List.of(AN), List.of(), List.of(BINH));
        Overview second = overview(List.of(LAN), List.of(), List.of(), List.of(BINH, AN));
        when(friends.overview()).thenReturn(
                Single.just(success(first)), Single.just(success(second)));
        when(friends.act(Action.ACCEPT, AN.userId())).thenReturn(
                Single.just(new Result.Success<>(null)));
        PeopleViewModel vm = model();
        vm.start(PeopleTab.INCOMING, null);
        vm.setQuery("An");

        vm.performAction(AN, Action.ACCEPT);

        UiState state = state(vm);
        assertEquals(PeopleTab.FRIENDS, state.getTab());
        assertEquals("", state.getQuery());
        assertEquals("friends", handle.get(PeopleViewModel.KEY_TAB));
        assertEquals("", handle.get(PeopleViewModel.KEY_QUERY));
        assertEquals(List.of(BINH, AN), state.getFriends());
        assertEquals(AN, state.visiblePeople().get(0));
        assertEquals(AN.userId(), state.getHighlightedUserId());
        assertEquals(new Event.Feedback(R.string.people_done_accept), vm.consumeEvent());
        verify(contacts).contacts();
    }

    @Test
    public void duplicateActionTapsAndWrongTabActionsAreRejected() {
        Overview first = overview(List.of(LAN), List.of(), List.of(), List.of());
        Overview second = overview(List.of(), List.of(), List.of(LAN), List.of());
        when(friends.overview()).thenReturn(
                Single.just(success(first)), Single.just(success(second)));
        SingleSubject<Result<Void>> action = SingleSubject.create();
        when(friends.act(Action.REQUEST, LAN.userId())).thenReturn(action);
        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);

        vm.performAction(LAN, Action.ACCEPT);
        verify(friends, never()).act(Action.ACCEPT, LAN.userId());

        vm.performAction(LAN, Action.REQUEST);
        vm.performAction(LAN, Action.REQUEST);
        verify(friends, times(1)).act(Action.REQUEST, LAN.userId());
        assertTrue(state(vm).isActing());

        action.onSuccess(new Result.Success<>(null));
        assertFalse(state(vm).isActing());
        assertEquals(new Event.Feedback(R.string.people_done_request), vm.consumeEvent());
    }

    @Test
    public void rateLimitedActionKeepsListAndEmitsCooldownNotice() {
        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);
        when(friends.act(Action.REQUEST, LAN.userId())).thenReturn(
                Single.just(Result.failure(ApiError.RateLimited.INSTANCE)));

        vm.performAction(LAN, Action.REQUEST);

        UiState state = state(vm);
        assertFalse(state.isActing());
        assertTrue(state.isLoaded());
        assertNull(state.getLoadFailure());
        assertEquals(List.of(LAN), state.getSuggestions());
        assertEquals(new Event.Feedback(R.string.people_action_cooldown), vm.consumeEvent());
        verify(friends, times(1)).overview();
    }

    @Test
    public void staleMutationShowsRetryStateAndTabSwitchRecoversExistingData() {
        when(friends.overview()).thenReturn(Single.just(success(overview(
                List.of(LAN), List.of(AN), List.of(), List.of()))));
        when(friends.act(Action.REQUEST, LAN.userId())).thenReturn(Single.just(
                Result.failure(new ApiError.Unknown("FRIEND_REQUEST_PENDING", 409))));
        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);

        vm.performAction(LAN, Action.REQUEST);

        UiState stale = state(vm);
        assertFalse(stale.isActing());
        assertTrue(stale.isLoaded());
        assertEquals(LoadFailure.STALE, stale.getLoadFailure());
        assertTrue(stale.showsError());
        assertNull(vm.consumeEvent());

        vm.selectTab(PeopleTab.INCOMING);

        UiState recovered = state(vm);
        assertNull(recovered.getLoadFailure());
        assertFalse(recovered.showsError());
        assertEquals(PeopleTab.INCOMING, recovered.getTab());
        assertEquals(List.of(AN), recovered.visiblePeople());
    }

    @Test
    public void notFoundMutationAlsoMapsToStaleRetryState() {
        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);
        when(friends.act(Action.HIDE, LAN.userId())).thenReturn(Single.just(
                Result.failure(new ApiError.Unknown("USER_NOT_FOUND", 404))));

        vm.performAction(LAN, Action.HIDE);

        assertEquals(LoadFailure.STALE, state(vm).getLoadFailure());
        assertNull(vm.consumeEvent());
    }

    @Test
    public void genericFailureKeepsListAndEmitsFailedNotice() {
        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);
        when(friends.act(Action.REQUEST, LAN.userId())).thenReturn(
                Single.just(Result.failure(new ApiError.Network("offline"))));

        vm.performAction(LAN, Action.REQUEST);

        UiState state = state(vm);
        assertFalse(state.isActing());
        assertEquals(List.of(LAN), state.getSuggestions());
        assertNull(state.getLoadFailure());
        assertEquals(new Event.Feedback(R.string.people_action_failed), vm.consumeEvent());
    }

    @Test
    public void sessionExpiredOnActionIsSilentlyCleared() {
        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);
        when(friends.act(Action.REQUEST, LAN.userId())).thenReturn(
                Single.just(Result.failure(ApiError.SessionExpired.INSTANCE)));

        vm.performAction(LAN, Action.REQUEST);

        assertFalse(state(vm).isActing());
        assertNull(state(vm).getLoadFailure());
        assertNull(vm.consumeEvent());
    }

    @Test
    public void initialLoadFailureShowsErrorThenRetryLoadsData() {
        Overview loaded = overview(List.of(LAN), List.of(), List.of(), List.of());
        when(friends.overview()).thenReturn(
                Single.just(Result.failure(new ApiError.Network("offline"))),
                Single.just(success(loaded)));
        PeopleViewModel vm = model();

        vm.start(PeopleTab.SUGGESTIONS, null);

        UiState failed = state(vm);
        assertFalse(failed.isLoaded());
        assertFalse(failed.isLoading());
        assertTrue(failed.showsError());
        assertEquals(LoadFailure.FAILED, failed.getLoadFailure());
        assertNull(vm.consumeEvent());

        vm.retry();

        UiState recovered = state(vm);
        assertTrue(recovered.isLoaded());
        assertFalse(recovered.showsError());
        assertNull(recovered.getLoadFailure());
        assertEquals(List.of(LAN), recovered.getSuggestions());
        verify(friends, times(2)).overview();
    }

    @Test
    public void sessionExpiredOnInitialLoadDoesNotShowErrorState() {
        PeopleViewModel vm = modelWithOverview(
                Result.failure(ApiError.SessionExpired.INSTANCE));

        vm.start(PeopleTab.SUGGESTIONS, null);

        UiState state = state(vm);
        assertFalse(state.isLoading());
        assertNull(state.getLoadFailure());
        assertFalse(state.showsError());
        assertNull(vm.consumeEvent());
    }

    @Test
    public void pullRefreshFailureKeepsLoadedListAndEmitsLoadErrorNotice() {
        when(friends.overview()).thenReturn(
                Single.just(success(overview(List.of(LAN), List.of(), List.of(), List.of()))),
                Single.just(Result.failure(new ApiError.Network("offline"))));
        PeopleViewModel vm = model();
        vm.start(PeopleTab.SUGGESTIONS, null);

        vm.refresh();

        UiState state = state(vm);
        assertTrue(state.isLoaded());
        assertFalse(state.isRefreshing());
        assertFalse(state.isLoading());
        assertNull(state.getLoadFailure());
        assertEquals(List.of(LAN), state.getSuggestions());
        assertEquals(new Event.Feedback(R.string.people_error_load), vm.consumeEvent());
    }

    @Test
    public void messageFriendOpensChatOnlyOnFriendsTabAndReportsFailure() {
        Overview withFriend = overview(List.of(LAN), List.of(), List.of(), List.of(BINH));
        Overview suggestionsOnly = overview(List.of(LAN), List.of(), List.of(), List.of());
        when(friends.overview()).thenReturn(
                Single.just(success(withFriend)),
                Single.just(success(suggestionsOnly)),
                Single.just(success(withFriend)));

        PeopleViewModel vm = model();
        vm.start(PeopleTab.FRIENDS, null);
        vm.messageFriend(BINH);
        verify(contacts).openDirectConversation(BINH.userId(), null);
        assertFalse(state(vm).isActing());
        assertEquals(new Event.OpenConversation("conv-1"), vm.consumeEvent());

        PeopleViewModel suggestions = model();
        suggestions.start(PeopleTab.SUGGESTIONS, null);
        suggestions.messageFriend(LAN);
        verify(contacts, never()).openDirectConversation(LAN.userId(), null);

        PeopleViewModel failing = model();
        failing.start(PeopleTab.FRIENDS, null);
        when(contacts.openDirectConversation(anyString(), eq(null)))
                .thenReturn(Single.just(Result.failure(ApiError.RateLimited.INSTANCE)));
        failing.messageFriend(BINH);
        assertFalse(state(failing).isActing());
        assertEquals(new Event.Feedback(R.string.people_action_cooldown),
                failing.consumeEvent());
    }

    @Test
    public void restoredTabFromSavedStateOverridesInitialArgumentWhenNotYetStarted() {
        SavedStateHandle restoredHandle = new SavedStateHandle(Map.of(
                PeopleViewModel.KEY_TAB, "incoming",
                PeopleViewModel.KEY_QUERY, "an"));
        PeopleViewModel vm = new PeopleViewModel(restoredHandle, friends, contacts, "me");

        vm.start(PeopleTab.SUGGESTIONS, "ignored-highlight");

        assertEquals(PeopleTab.INCOMING, state(vm).getTab());
        assertEquals("an", state(vm).getQuery());
    }
}
