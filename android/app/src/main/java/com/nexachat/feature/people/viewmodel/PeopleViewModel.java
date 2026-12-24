package com.nexachat.feature.people.viewmodel;


import com.nexachat.feature.people.repository.FriendsRepository;
import com.nexachat.feature.people.model.PeopleSearch;
import com.nexachat.feature.people.model.PeopleTab;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.support.Contact;
import com.nexachat.data.support.ContactDirectory;
import com.nexachat.data.support.TimeAndJwt;
import com.nexachat.feature.people.repository.FriendsRepository.Action;
import com.nexachat.feature.people.repository.FriendsRepository.Overview;
import com.nexachat.feature.people.repository.FriendsRepository.Person;
import com.squareup.moshi.Moshi;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import javax.inject.Inject;

/** State and actions for the web-parity People/Friends overview screen. */
@HiltViewModel
public final class PeopleViewModel extends ViewModel {

    public static final String KEY_TAB = "people_tab";
    public static final String KEY_QUERY = "people_query";
    public static final int MAX_QUERY_LENGTH = 100;

    public enum LoadFailure {
        FAILED,
        STALE
    }

    public sealed interface Event permits Event.Feedback, Event.OpenConversation {

        record Feedback(@StringRes int messageRes) implements Event { }

        record OpenConversation(@NonNull String conversationId) implements Event { }
    }

    private final SavedStateHandle savedStateHandle;
    private final FriendsRepository friendsRepository;
    private final ContactsRepository contactsRepository;
    private final Supplier<String> viewerId;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<UiState> mutableUiState;
    private final MutableLiveData<Event> events = new MutableLiveData<>();
    private UiState currentState;
    private long loadGeneration;
    private boolean started;
    private ContactDirectory directory = ContactDirectory.empty();
    private List<Person> rawSuggestions = List.of();
    private List<Person> rawIncoming = List.of();
    private List<Person> rawOutgoing = List.of();
    private List<Person> rawFriends = List.of();
    private boolean contactsLoadInFlight;

    @Inject
    public PeopleViewModel(
            SavedStateHandle savedStateHandle,
            FriendsRepository friendsRepository,
            ContactsRepository contactsRepository,
            TokenStore tokenStore,
            Moshi moshi) {
        this(savedStateHandle, friendsRepository, contactsRepository, () -> currentViewerId(tokenStore, moshi));
    }

    @Nullable
    private static String currentViewerId(TokenStore tokenStore, Moshi moshi) {
        try {
            Tokens tokens = tokenStore.readTokens().blockingGet();
            return tokens == null ? null : TimeAndJwt.userIdFromJwt(tokens.getAccessToken(), moshi);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Test seam with an explicit viewer id. */
    public PeopleViewModel(
            SavedStateHandle savedStateHandle,
            FriendsRepository friendsRepository,
            ContactsRepository contactsRepository,
            @Nullable String viewerId) {
        this(savedStateHandle, friendsRepository, contactsRepository, () -> viewerId);
    }

    public PeopleViewModel(
            SavedStateHandle savedStateHandle,
            FriendsRepository friendsRepository,
            ContactsRepository contactsRepository,
            Supplier<String> viewerId) {
        this.savedStateHandle = Objects.requireNonNull(savedStateHandle, "savedStateHandle");
        this.friendsRepository = Objects.requireNonNull(friendsRepository, "friendsRepository");
        this.contactsRepository = Objects.requireNonNull(contactsRepository, "contactsRepository");
        this.viewerId = Objects.requireNonNull(viewerId, "viewerId");
        String restoredTab = savedStateHandle.get(KEY_TAB);
        String restoredQuery = savedStateHandle.get(KEY_QUERY);
        UiState initial = new UiState()
                .withTab(PeopleTab.fromKey(restoredTab))
                .withQuery(restoredQuery == null ? "" : clampQuery(restoredQuery));
        currentState = initial;
        mutableUiState = new MutableLiveData<>(initial);
        Flowable<Optional<List<Contact>>> flow = contactsRepository.getContactsFlow();
        if (flow != null) {
            disposables.add(flow.subscribe(this::onContacts, ignored -> { }));
        }
    }

    /** Overlays the private owner alias over the raw friendship rows. */
    private void onContacts(@Nullable Optional<List<Contact>> optional) {
        if (optional == null || optional.isEmpty()) {
            loadContactsIfNeeded();
            return;
        }
        ContactDirectory next = ContactDirectory.from(optional.get());
        boolean changed;
        synchronized (this) {
            changed = !next.equals(directory);
            directory = next;
        }
        if (changed) {
            reapplyAliases();
        }
    }

    private void loadContactsIfNeeded() {
        synchronized (this) {
            if (contactsLoadInFlight) {
                return;
            }
            contactsLoadInFlight = true;
        }
        disposables.add(contactsRepository.contacts()
                .subscribeOn(Schedulers.io())
                .doFinally(() -> {
                    synchronized (PeopleViewModel.this) {
                        contactsLoadInFlight = false;
                    }
                })
                .subscribe(ignored -> { }, ignored -> { }));
    }

    private void reapplyAliases() {
        synchronized (this) {
            UiState current = currentState;
            if (!current.isLoaded() && rawSuggestions.isEmpty() && rawIncoming.isEmpty()
                    && rawOutgoing.isEmpty() && rawFriends.isEmpty()) {
                return;
            }
            currentState = current
                    .withSuggestions(withAliases(rawSuggestions))
                    .withIncoming(withAliases(rawIncoming))
                    .withOutgoing(withAliases(rawOutgoing))
                    .withFriends(withAliases(rawFriends));
            publish();
        }
    }

    private List<Person> withAliases(@NonNull List<Person> people) {
        if (directory.isEmpty()) {
            return people;
        }
        List<Person> next = new ArrayList<>(people.size());
        for (Person person : people) {
            next.add(person.withAlias(directory.aliasOf(person.userId())));
        }
        return List.copyOf(next);
    }

    public LiveData<UiState> getUiState() {
        return mutableUiState;
    }

    public LiveData<Event> getEvents() {
        return events;
    }

    /** Starts the initial load once; rotation reuses the existing ViewModel state. */
    public synchronized void start(@NonNull PeopleTab initialTab, @Nullable String highlightUserId) {
        if (started) {
            return;
        }
        started = true;
        String restoredTab = savedStateHandle.get(KEY_TAB);
        PeopleTab tab = restoredTab == null ? initialTab : PeopleTab.fromKey(restoredTab);
        String highlight = highlightUserId == null || highlightUserId.isBlank()
                ? null : highlightUserId.trim();
        currentState = currentState.withTab(tab).withHighlightedUserId(highlight);
        loadOverview(false, null, highlight, null);
    }

    public void refresh() {
        UiState state = currentStateSnapshot();
        if (state.isLoading() || state.isActing()) {
            return;
        }
        loadOverview(true, null, null, null);
    }

    public void retry() {
        UiState state = currentStateSnapshot();
        if (state.isLoading() || state.isActing()) {
            return;
        }
        synchronized (this) {
            currentState = currentState.withLoaded(false).withLoading(true).withActing(false)
                    .withRefreshing(false).withLoadFailure(null);
            publish();
        }
        loadOverview(false, null, null, null, true);
    }

    public void selectTab(@NonNull PeopleTab tab) {
        Objects.requireNonNull(tab, "tab");
        synchronized (this) {
            UiState current = currentState;
            if (!current.isLoaded() || current.isLoading() || current.isActing()
                    || current.getTab() == tab) {
                return;
            }
            savedStateHandle.set(KEY_TAB, tab.key());
            savedStateHandle.set(KEY_QUERY, "");
            currentState = current.withTab(tab).withQuery("").withHighlightedUserId(null)
                    .withLoadFailure(null);
            publish();
        }
    }

    public void setQuery(@Nullable String value) {
        String next = clampQuery(value == null ? "" : value);
        synchronized (this) {
            if (next.equals(currentState.getQuery())) {
                return;
            }
            savedStateHandle.set(KEY_QUERY, next);
            currentState = currentState.withQuery(next);
            publish();
        }
    }

    public void performAction(@NonNull Person person, @NonNull Action action) {
        Objects.requireNonNull(person, "person");
        Objects.requireNonNull(action, "action");
        synchronized (this) {
            UiState state = currentState;
            if (state.isLoading() || state.isActing()) {
                return;
            }
            if (!actionAllowedOnTab(action, state.getTab())) {
                return;
            }
            currentState = state.withActing(true).withLoadFailure(null);
            publish();
        }
        disposables.add(friendsRepository.act(action, person.userId())
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> onActionResult(person, action, result),
                        error -> onActionFailure(new ApiError.Network(error.getMessage()))));
    }

    public void messageFriend(@NonNull Person person) {
        Objects.requireNonNull(person, "person");
        synchronized (this) {
            UiState state = currentState;
            if (state.isLoading() || state.isActing() || state.getTab() != PeopleTab.FRIENDS) {
                return;
            }
            currentState = state.withActing(true);
            publish();
        }
        disposables.add(contactsRepository.openDirectConversation(person.userId(), null)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?> success) {
                                String conversationId = (String) success.getValue();
                                synchronized (this) {
                                    currentState = currentState.withActing(false);
                                    publish();
                                    events.postValue(new Event.OpenConversation(conversationId));
                                }
                            } else {
                                ApiError error = ((Result.Failure<?>) result).getError();
                                finishMessageFailure(error);
                            }
                        },
                        error -> finishMessageFailure(new ApiError.Network(error.getMessage()))));
    }

    @Nullable
    public Event consumeEvent() {
        Event event = events.getValue();
        if (event != null) {
            events.setValue(null);
        }
        return event;
    }

    private void onActionResult(@NonNull Person person, @NonNull Action action, @NonNull Result<Void> result) {
        if (!(result instanceof Result.Success<?>)) {
            onActionFailure(((Result.Failure<?>) result).getError());
            return;
        }
        Integer success = doneMessage(action);
        if (action == Action.ACCEPT) {
            // Accept creates reciprocal server contacts; refresh the shared cache so
            // returning to Contacts shows the new friend immediately.
            disposables.add(contactsRepository.contacts()
                    .subscribeOn(Schedulers.io())
                    .subscribe(ignored -> { }, ignored -> { }));
        }
        PeopleTab nextTab = action == Action.ACCEPT ? PeopleTab.FRIENDS : null;
        synchronized (this) {
            if (nextTab != null) {
                savedStateHandle.set(KEY_TAB, nextTab.key());
                savedStateHandle.set(KEY_QUERY, "");
                currentState = currentState.withTab(nextTab).withQuery("");
            }
        }
        // Keep acting=true across the overview reload, matching the web's busy lock.
        loadOverview(false, nextTab, person.userId(), success);
    }

    private void onActionFailure(@NonNull ApiError error) {
        if (error instanceof ApiError.SessionExpired) {
            synchronized (this) {
                currentState = currentState.withActing(false).withLoading(false)
                        .withRefreshing(false);
                publish();
            }
            return;
        }
        synchronized (this) {
            UiState state = currentState;
            if (isStale(error)) {
                // 404/409: keep the loaded snapshot and tabs available, but replace
                // the list with a Retry state just like the web dialog.
                currentState = state.withActing(false).withLoading(false)
                        .withRefreshing(false).withLoadFailure(LoadFailure.STALE);
                publish();
                return;
            }
            currentState = state.withActing(false).withLoading(false).withRefreshing(false);
            publish();
        }
        events.postValue(new Event.Feedback(failureMessage(error)));
    }

    private void finishMessageFailure(@NonNull ApiError error) {
        synchronized (this) {
            currentState = currentState.withActing(false).withLoading(false)
                    .withRefreshing(false);
            publish();
        }
        if (error instanceof ApiError.SessionExpired) {
            return;
        }
        events.postValue(new Event.Feedback(failureMessage(error)));
    }

    private void loadOverview(
            boolean pullRefresh,
            @Nullable PeopleTab tabAfter,
            @Nullable String highlightUserId,
            @Nullable Integer successMessageRes) {
        loadOverview(pullRefresh, tabAfter, highlightUserId, successMessageRes, false);
    }

    private void loadOverview(
            boolean pullRefresh,
            @Nullable PeopleTab tabAfter,
            @Nullable String highlightUserId,
            @Nullable Integer successMessageRes,
            boolean alreadyPrepared) {
        final long generation;
        synchronized (this) {
            generation = ++loadGeneration;
            UiState state = currentState;
            if (!alreadyPrepared) {
                currentState = state.withLoading(true).withRefreshing(pullRefresh)
                        .withLoadFailure(null);
                publish();
            }
        }
        disposables.add(friendsRepository.overview()
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> onOverviewResult(
                                generation, pullRefresh, tabAfter, highlightUserId,
                                successMessageRes, result),
                        error -> onOverviewError(generation, pullRefresh,
                                successMessageRes, new ApiError.Network(error.getMessage()))));
    }

    private void onOverviewResult(
            long generation,
            boolean pullRefresh,
            @Nullable PeopleTab tabAfter,
            @Nullable String highlightUserId,
            @Nullable Integer successMessageRes,
            @NonNull Result<Overview> result) {
        if (!(result instanceof Result.Success<Overview> success) || success.getValue() == null) {
            ApiError error = result instanceof Result.Failure<?> failure
                    ? failure.getError() : new ApiError.Unknown("UNEXPECTED_SHAPE");
            onOverviewError(generation, pullRefresh, successMessageRes, error);
            return;
        }
        Overview filtered = withoutViewer(success.getValue(), viewerId.get());
        boolean acceptedReload = successMessageRes != null;
        synchronized (this) {
            if (generation != loadGeneration) {
                return;
            }
            UiState current = currentState;
            PeopleTab tab = tabAfter == null ? current.getTab() : tabAfter;
            if (!current.isLoaded() && tab == PeopleTab.FRIENDS && filtered.friends().isEmpty()) {
                tab = PeopleTab.SUGGESTIONS;
            }
            String query = tabAfter == null ? current.getQuery() : "";
            if (tabAfter != null) {
                savedStateHandle.set(KEY_TAB, tab.key());
                savedStateHandle.set(KEY_QUERY, "");
            }
            rawSuggestions = filtered.suggestions();
            rawIncoming = filtered.incoming();
            rawOutgoing = filtered.outgoing();
            rawFriends = filtered.friends();
            currentState = current
                    .withSuggestions(withAliases(rawSuggestions))
                    .withIncoming(withAliases(rawIncoming))
                    .withOutgoing(withAliases(rawOutgoing))
                    .withFriends(withAliases(rawFriends))
                    .withTab(tab)
                    .withQuery(query)
                    .withLoaded(true)
                    .withLoading(false)
                    .withActing(false)
                    .withRefreshing(false)
                    .withLoadFailure(null)
                    .withHighlightedUserId(highlightUserId);
            publish();
            if (acceptedReload && successMessageRes != null) {
                events.postValue(new Event.Feedback(successMessageRes));
            }
        }
    }

    private void onOverviewError(
            long generation,
            boolean pullRefresh,
            @Nullable Integer successMessageRes,
            @NonNull ApiError error) {
        synchronized (this) {
            if (generation != loadGeneration) {
                return;
            }
            UiState current = currentState;
            if (error instanceof ApiError.SessionExpired) {
                currentState = current.withLoading(false).withRefreshing(false).withActing(false);
                publish();
                return;
            }
            if (pullRefresh && current.isLoaded()) {
                // Keep the visible snapshot on a pull-to-refresh failure and report it.
                currentState = current.withLoading(false).withRefreshing(false)
                        .withActing(false);
                publish();
                events.postValue(new Event.Feedback(R.string.people_error_load));
                return;
            }
            boolean stale = isStale(error);
            currentState = current.withLoading(false).withRefreshing(false).withActing(false)
                    .withLoaded(stale && current.isLoaded())
                    .withLoadFailure(stale && current.isLoaded()
                            ? LoadFailure.STALE : LoadFailure.FAILED);
            publish();
        }
    }

    private Overview withoutViewer(@NonNull Overview overview, @Nullable String viewerId) {
        String viewer = viewerId == null ? null : viewerId.trim();
        if (viewer == null || viewer.isEmpty()) {
            return overview;
        }
        return new Overview(
                withoutPerson(overview.suggestions(), viewer),
                withoutPerson(overview.incoming(), viewer),
                withoutPerson(overview.outgoing(), viewer),
                withoutPerson(overview.friends(), viewer));
    }

    private static List<Person> withoutPerson(List<Person> people, String viewerId) {
        List<Person> filtered = new ArrayList<>(people.size());
        for (Person person : people) {
            if (!viewerId.equals(person.userId())) {
                filtered.add(person);
            }
        }
        return filtered;
    }

    private static boolean actionAllowedOnTab(Action action, PeopleTab tab) {
        return switch (tab) {
            case SUGGESTIONS -> action == Action.REQUEST || action == Action.HIDE;
            case INCOMING -> action == Action.ACCEPT || action == Action.DECLINE;
            case OUTGOING -> action == Action.CANCEL;
            case FRIENDS -> false;
        };
    }

    private static boolean isStale(@NonNull ApiError error) {
        if (error instanceof ApiError.RateLimited) {
            return false;
        }
        if (error instanceof ApiError.Unknown unknown) {
            int status = unknown.getHttpStatus();
            return status == 404 || status == 409;
        }
        return false;
    }

    @StringRes
    private static int failureMessage(@NonNull ApiError error) {
        return error instanceof ApiError.RateLimited
                ? R.string.people_action_cooldown : R.string.people_action_failed;
    }

    @StringRes
    private static int doneMessage(@NonNull Action action) {
        return switch (action) {
            case REQUEST -> R.string.people_done_request;
            case ACCEPT -> R.string.people_done_accept;
            case DECLINE -> R.string.people_done_decline;
            case CANCEL -> R.string.people_done_cancel;
            case HIDE -> R.string.people_done_hide;
        };
    }

    private synchronized UiState currentStateSnapshot() {
        return currentState;
    }

    private synchronized void publish() {
        mutableUiState.postValue(currentState);
    }

    private static String clampQuery(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        return raw.length() <= MAX_QUERY_LENGTH ? raw : raw.substring(0, MAX_QUERY_LENGTH);
    }

    @Override
    protected void onCleared() {
        synchronized (this) {
            loadGeneration++;
        }
        disposables.clear();
    }

    /** Immutable render state. */
    public static final class UiState {
        private final PeopleTab tab;
        private final String query;
        private final List<Person> suggestions;
        private final List<Person> incoming;
        private final List<Person> outgoing;
        private final List<Person> friends;
        private final boolean loaded;
        private final boolean loading;
        private final boolean acting;
        private final boolean refreshing;
        @Nullable private final LoadFailure loadFailure;
        @Nullable private final String highlightedUserId;

        public UiState() {
            this(new Builder());
        }

        private UiState(Builder builder) {
            tab = Objects.requireNonNull(builder.tab, "tab");
            query = Objects.requireNonNull(builder.query, "query");
            suggestions = List.copyOf(Objects.requireNonNull(builder.suggestions, "suggestions"));
            incoming = List.copyOf(Objects.requireNonNull(builder.incoming, "incoming"));
            outgoing = List.copyOf(Objects.requireNonNull(builder.outgoing, "outgoing"));
            friends = List.copyOf(Objects.requireNonNull(builder.friends, "friends"));
            loaded = builder.loaded;
            loading = builder.loading;
            acting = builder.acting;
            refreshing = builder.refreshing;
            loadFailure = builder.loadFailure;
            highlightedUserId = builder.highlightedUserId;
        }

        public PeopleTab getTab() { return tab; }
        public String getQuery() { return query; }
        public List<Person> getSuggestions() { return suggestions; }
        public List<Person> getIncoming() { return incoming; }
        public List<Person> getOutgoing() { return outgoing; }
        public List<Person> getFriends() { return friends; }
        public boolean isLoaded() { return loaded; }
        public boolean isLoading() { return loading; }
        public boolean isActing() { return acting; }
        public boolean isRefreshing() { return refreshing; }
        @Nullable public LoadFailure getLoadFailure() { return loadFailure; }
        @Nullable public String getHighlightedUserId() { return highlightedUserId; }

        public boolean isBusy() {
            return loading || acting;
        }

        public boolean showsInitialLoading() {
            return loading && loadFailure == null && !loaded;
        }

        public boolean showsError() {
            return loadFailure != null && !loading;
        }

        public List<Person> peopleFor(@NonNull PeopleTab target) {
            return switch (target) {
                case SUGGESTIONS -> suggestions;
                case INCOMING -> incoming;
                case OUTGOING -> outgoing;
                case FRIENDS -> friends;
            };
        }

        public List<Person> peopleForCurrentTab() {
            return peopleFor(tab);
        }

        /** Filtered rows in display order with the highlighted person moved first. */
        public List<Person> visiblePeople() {
            List<Person> source = peopleForCurrentTab();
            List<Person> filtered = new ArrayList<>(source.size());
            for (Person person : source) {
                if (PeopleSearch.matches(person.label(), query)
                        || PeopleSearch.matches(person.displayName(), query)) {
                    filtered.add(person);
                }
            }
            if (highlightedUserId != null) {
                for (int index = 0; index < filtered.size(); index++) {
                    if (highlightedUserId.equals(filtered.get(index).userId())) {
                        Person first = filtered.remove(index);
                        filtered.add(0, first);
                        break;
                    }
                }
            }
            return List.copyOf(filtered);
        }

        public boolean hasSearchableRows() {
            return loaded && !peopleForCurrentTab().isEmpty();
        }

        public UiState withTab(PeopleTab value) {
            return change(builder -> builder.tab = value);
        }

        public UiState withQuery(String value) {
            return change(builder -> builder.query = value);
        }

        public UiState withSuggestions(List<Person> value) {
            return change(builder -> builder.suggestions = value);
        }

        public UiState withIncoming(List<Person> value) {
            return change(builder -> builder.incoming = value);
        }

        public UiState withOutgoing(List<Person> value) {
            return change(builder -> builder.outgoing = value);
        }

        public UiState withFriends(List<Person> value) {
            return change(builder -> builder.friends = value);
        }

        public UiState withLoaded(boolean value) {
            return change(builder -> builder.loaded = value);
        }

        public UiState withLoading(boolean value) {
            return change(builder -> builder.loading = value);
        }

        public UiState withActing(boolean value) {
            return change(builder -> builder.acting = value);
        }

        public UiState withRefreshing(boolean value) {
            return change(builder -> builder.refreshing = value);
        }

        public UiState withLoadFailure(@Nullable LoadFailure value) {
            return change(builder -> builder.loadFailure = value);
        }

        public UiState withHighlightedUserId(@Nullable String value) {
            return change(builder -> builder.highlightedUserId = value);
        }

        private UiState change(java.util.function.Consumer<Builder> update) {
            Builder builder = new Builder(this);
            update.accept(builder);
            return new UiState(builder);
        }

        private static final class Builder {
            private PeopleTab tab = PeopleTab.SUGGESTIONS;
            private String query = "";
            private List<Person> suggestions = List.of();
            private List<Person> incoming = List.of();
            private List<Person> outgoing = List.of();
            private List<Person> friends = List.of();
            private boolean loaded;
            private boolean loading;
            private boolean acting;
            private boolean refreshing;
            private LoadFailure loadFailure;
            private String highlightedUserId;

            private Builder() { }

            private Builder(UiState source) {
                tab = source.tab;
                query = source.query;
                suggestions = source.suggestions;
                incoming = source.incoming;
                outgoing = source.outgoing;
                friends = source.friends;
                loaded = source.loaded;
                loading = source.loading;
                acting = source.acting;
                refreshing = source.refreshing;
                loadFailure = source.loadFailure;
                highlightedUserId = source.highlightedUserId;
            }
        }
    }
}
