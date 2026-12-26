package com.nexachat.feature.contacts.viewmodel;


import com.nexachat.feature.contacts.model.AddContactInputDetector;
import com.nexachat.feature.contacts.model.SelfContactGuard;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.RefreshThrottle;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.data.support.Contact;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.feature.people.repository.FriendsRepository;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import javax.inject.Inject;

/**
 * Backs ContactsScreen and UserSearchScreen. Each nav destination owns a
 * separate instance; contact rows are combined from the repository's shared
 * cache so changes from either screen appear in both.
 */
@HiltViewModel
public final class ContactsViewModel extends ViewModel {

    /** Viewer relationship for a non-contact detail, loaded from the friends overview. */
    public enum DetailFriendState { NONE, OUTGOING, INCOMING, FRIENDS }

    private static final String KEY_SEARCH_QUERY = "search_query";
    /** Minimum spacing for resume/foreground refreshes; rapid tab switches coalesce. */
    public static final long RESUME_REFRESH_MIN_INTERVAL_MS = 15_000L;
    /** Cadence of the lightweight periodic refresh while the screen is resumed. */
    public static final long PERIODIC_REFRESH_INTERVAL_MS = 30_000L;

    private final SavedStateHandle savedStateHandle;
    private final ContactsRepository contactsRepository;
    @Nullable private final ConversationRepository conversationRepository;
    @Nullable private final FriendsRepository friendsRepository;
    /** Null under the test constructors; no STOMP state is observed then. */
    @Nullable private final RealtimeSession realtimeSession;
    /** Shared STOMP connection state; seeded synchronously so the screen primes its cadence. */
    private final MutableLiveData<Boolean> realtimeConnected;
    private final RefreshThrottle refreshThrottle;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<UiState> mutableUiState;
    private final MutableLiveData<List<ConversationSummary>> matchedConversations =
            new MutableLiveData<>(List.of());
    private final OneShotLiveData<Event> events = new OneShotLiveData<>();
    private final SerialDisposable activeSearch = new SerialDisposable();
    private long searchGeneration;
    private long addLookupGeneration;
    private long addFlowGeneration;
    private long detailFriendGeneration;
    private UiState currentState;
    private List<Contact> currentContacts = Collections.emptyList();
    private List<ConversationSummary> currentInboxConversations = Collections.emptyList();

    /** Compatibility constructor without STOMP; test seams default to no realtime stream. */
    public ContactsViewModel(
            SavedStateHandle savedStateHandle,
            ContactsRepository contactsRepository,
            ConversationRepository conversationRepository,
            FriendsRepository friendsRepository) {
        this(savedStateHandle, contactsRepository, conversationRepository,
                friendsRepository, System::currentTimeMillis, null);
    }

    @Inject
    public ContactsViewModel(
            SavedStateHandle savedStateHandle,
            ContactsRepository contactsRepository,
            ConversationRepository conversationRepository,
            FriendsRepository friendsRepository,
            RealtimeSession realtimeSession) {
        this(savedStateHandle, contactsRepository, conversationRepository,
                friendsRepository, System::currentTimeMillis, realtimeSession);
    }

    /** Test seam without conversation repository. */
    public ContactsViewModel(
            SavedStateHandle savedStateHandle,
            ContactsRepository contactsRepository) {
        this(savedStateHandle, contactsRepository, null, null, System::currentTimeMillis, null);
    }

    /** Test seam with friend requests and no conversation repository. */
    public ContactsViewModel(
            SavedStateHandle savedStateHandle,
            ContactsRepository contactsRepository,
            FriendsRepository friendsRepository) {
        this(savedStateHandle, contactsRepository, null,
                friendsRepository, System::currentTimeMillis, null);
    }

    /** Test seam with the conversation repository for unified search tests. */
    public ContactsViewModel(
            SavedStateHandle savedStateHandle,
            ContactsRepository contactsRepository,
            @Nullable ConversationRepository conversationRepository) {
        this(savedStateHandle, contactsRepository, conversationRepository,
                null, System::currentTimeMillis, null);
    }

    /** Test seam with an injectable clock for resume-refresh throttling. */
    public ContactsViewModel(
            SavedStateHandle savedStateHandle,
            ContactsRepository contactsRepository,
            java.util.function.LongSupplier clock) {
        this(savedStateHandle, contactsRepository, null, null, clock, null);
    }

    /** Test seam with an injectable STOMP session for polling-gate tests. */
    @androidx.annotation.VisibleForTesting
    public ContactsViewModel(
            SavedStateHandle savedStateHandle,
            ContactsRepository contactsRepository,
            RealtimeSession realtimeSession) {
        this(savedStateHandle, contactsRepository, null, null,
                System::currentTimeMillis, realtimeSession);
    }

    private ContactsViewModel(
            SavedStateHandle savedStateHandle,
            ContactsRepository contactsRepository,
            @Nullable ConversationRepository conversationRepository,
            @Nullable FriendsRepository friendsRepository,
            @NonNull java.util.function.LongSupplier clock,
            @Nullable RealtimeSession realtimeSession) {
        this.savedStateHandle =
                Objects.requireNonNull(savedStateHandle, "savedStateHandle");
        this.contactsRepository =
                Objects.requireNonNull(contactsRepository, "contactsRepository");
        this.conversationRepository = conversationRepository;
        this.friendsRepository = friendsRepository;
        this.realtimeSession = realtimeSession;
        this.realtimeConnected = new MutableLiveData<>(
                realtimeSession != null && realtimeSession.isCurrentlyOpen());
        this.refreshThrottle = new RefreshThrottle(clock);
        String restoredQuery = savedStateHandle.get(KEY_SEARCH_QUERY);
        UiState initialState = new UiState().withQuery(restoredQuery == null ? "" : restoredQuery);
        mutableUiState = new MutableLiveData<>(initialState);
        currentState = initialState;
        if (realtimeSession != null) {
            disposables.add(realtimeSession.getIsOpen()
                    .subscribeOn(Schedulers.io())
                    .subscribe(open -> realtimeConnected.postValue(Boolean.TRUE.equals(open)),
                            ignored -> { }));
        }
        disposables.add(contactsRepository.getContactsFlow()
                .subscribeOn(Schedulers.io())
                .subscribe(
                        contactsOpt -> {
                            List<Contact> snapshot = contactsOpt.map(List::copyOf).orElseGet(List::of);
                            synchronized (this) {
                                currentContacts = snapshot;
                                updateState(state -> contactsOpt.isPresent()
                                        ? state.withContacts(snapshot)
                                        : state.withContacts(snapshot).withContactsLoaded(false));
                            }
                        },
                        error -> updateState(state -> state.withContactsError(
                                new ApiError.Network(error.getMessage())))));
        if (conversationRepository != null) {
            disposables.add(conversationRepository.inboxFlow()
                    .subscribeOn(Schedulers.io())
                    .subscribe(
                            rows -> {
                                List<ConversationSummary> snapshot =
                                        rows == null ? List.of() : List.copyOf(rows);
                                synchronized (this) {
                                    currentInboxConversations = snapshot;
                                    updateConversationMatches(currentState.getQuery());
                                }
                            },
                            ignored -> { }));
        }
        loadContacts();
    }

    public LiveData<UiState> getUiState() {
        return mutableUiState;
    }

    /** Shared STOMP connection state; the screen slows periodic REST polling while open. */
    public LiveData<Boolean> getRealtimeConnected() {
        return realtimeConnected;
    }

    /** Synchronous STOMP state so the screen can prime fallback-polling cadence before observing. */
    public boolean isRealtimeOpen() {
        return realtimeSession != null && realtimeSession.isCurrentlyOpen();
    }

    /** Only explicitly selected chats receive a message query. Never fan it out to all rooms. */
    public synchronized boolean canSearchMessages() {
        return currentInboxConversations.stream().anyMatch(row -> !row.isE2eeEnabled());
    }

    public synchronized List<ConversationSummary> messageSearchScopes() {
        return currentInboxConversations.stream()
                .filter(row -> !row.isE2eeEnabled())
                .sorted(ConversationSummary.INBOX_COMPARATOR)
                .toList();
    }

    public LiveData<List<ConversationSummary>> getMatchedConversations() {
        return matchedConversations;
    }

    public LiveData<Event> getEvents() {
        return events;
    }

    /** Loads the shared contact list once for this ViewModel instance. */
    public void loadContacts() {
        refreshThrottle.markRefreshed();
        updateState(state -> state.withLoading(true).withContactsError(null));
        disposables.add(contactsRepository.contacts()
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> updateState(state -> result instanceof Result.Success<?>
                                ? state.withLoading(false).withContactsLoaded(true)
                                : state.withLoading(false)
                                        .withContactsError(((Result.Failure<?>) result).getError())
                                        .withContactsLoaded(true)),
                        error -> updateState(state -> state.withLoading(false)
                                .withContactsError(new ApiError.Network(error.getMessage()))
                                .withContactsLoaded(true))));
    }

    /**
     * Resume/foreground entry point: reloads contacts through the shared cache
     * only when the throttle interval elapsed, so changed peer avatars reach
     * contact rows without a request per tab switch. Loading/error behaviour
     * matches {@link #loadContacts()}.
     */
    public synchronized void refreshIfStale(long minIntervalMs) {
        if (!refreshThrottle.shouldRefresh(minIntervalMs)) {
            return;
        }
        loadContacts();
    }

    public synchronized void onQueryChange(String value) {
        Objects.requireNonNull(value, "value");
        if (value.equals(currentState.getQuery())) {
            return;
        }
        savedStateHandle.set(KEY_SEARCH_QUERY, value);
        searchGeneration++;
        activeSearch.set(null);
        updateState(state -> state.withQuery(value)
                .withError(null)
                .withSearchLoading(false)
                .withSearchResults(Collections.emptyList())
                .withSearched(false));
        updateConversationMatches(value);
    }

    private void updateConversationMatches(@NonNull String rawQuery) {
        if (currentInboxConversations.isEmpty()) {
            matchedConversations.postValue(List.of());
            return;
        }
        String q = trimWhitespace(rawQuery).toLowerCase(java.util.Locale.ROOT);
        List<ConversationSummary> out = new java.util.ArrayList<>();
        for (ConversationSummary row : currentInboxConversations) {
            if (row.isArchived() && q.isEmpty()) {
                continue;
            }
            if (q.isEmpty() || matchesConversation(row, q)) {
                out.add(row);
            }
        }
        out.sort(ConversationSummary.INBOX_COMPARATOR);
        if (q.isEmpty() && out.size() > 5) {
            out = List.copyOf(out.subList(0, 5));
        } else {
            out = List.copyOf(out);
        }
        matchedConversations.postValue(out);
    }

    private static boolean matchesConversation(
            @NonNull ConversationSummary row, @NonNull String lowerQuery) {
        return containsLower(row.getDisplayName(), lowerQuery)
                || containsLower(row.getTitle(), lowerQuery)
                || containsLower(row.getOtherUserName(), lowerQuery)
                || (!row.isLastMessageEncrypted()
                        && !row.getLastMessageDeleted()
                        && containsLower(row.getLastMessageContent(), lowerQuery))
                || containsLower(row.getLastMessageSenderName(), lowerQuery);
    }

    private static boolean containsLower(@Nullable String value, @NonNull String lowerQuery) {
        return value != null && value.toLowerCase(java.util.Locale.ROOT).contains(lowerQuery);
    }

    /** True when a query begins with '+' or a Unicode digit. */
    private static boolean isPhoneQuery(String query) {
        if (query.isEmpty()) {
            return false;
        }
        char first = query.charAt(0);
        return first == '+' || Character.isDigit(first);
    }

    /**
     * Explicit submit only: phone input uses exact lookup and other input uses
     * name-prefix search because the endpoint is rate-limited.
     */
    public synchronized void search() {
        UiState state = currentState();
        String query = trimWhitespace(state.getQuery());
        if (query.isEmpty() || state.searchLoading) {
            return;
        }
        updateState(current -> current.withSearchLoading(true).withError(null).withSearched(true));
        Single<Result<List<UserDto>>> request;
        if (isPhoneQuery(query)) {
            request = contactsRepository.searchByPhone(query);
        } else if (AddContactInputDetector.containsEmailHint(query)) {
            request = contactsRepository.searchByEmail(
                    AddContactInputDetector.normalizeEmail(query));
        } else {
            request = contactsRepository.searchByName(query);
        }
        long generation = ++searchGeneration;
        activeSearch.set(request.subscribeOn(Schedulers.io())
                .subscribe(
                        result -> updateState(current -> {
                            if (generation != searchGeneration) return current;
                            UiState base = current.withSearchLoading(false);
                            return result instanceof Result.Success<List<UserDto>> success
                                    ? base.withSearchResults(success.getValue())
                                    : base.withError(((Result.Failure<?>) result).getError())
                                            .withSearchResults(Collections.emptyList());
                        }),
                        error -> updateState(current -> {
                            if (generation != searchGeneration) return current;
                            UiState base = current.withSearchLoading(false);
                            return base.withError(new ApiError.Network(error.getMessage()))
                                    .withSearchResults(Collections.emptyList());
                        })));
    }

    public synchronized void onAddPhoneChange(String value) {
        Objects.requireNonNull(value, "value");
        UiState state = currentState();
        if (state.isAdding() || state.isAddDone() || value.equals(state.getAddPhone())) {
            return;
        }
        addLookupGeneration++;
        updateState(current -> current
                .withAddPhone(value)
                .withAddSearching(false)
                .withAddError(null)
                .withAddResult(null)
                .withAddDone(false));
    }

    /** Finds a user for confirmation before adding by phone or email. */
    public synchronized void findUserForAdd() {
        UiState state = currentState();
        String raw = trimWhitespace(state.getAddPhone());
        if (raw.isEmpty() || state.isAddSearching() || state.isAdding()) {
            return;
        }
        AddContactInputDetector.Kind kind = AddContactInputDetector.classify(raw);
        if (kind == AddContactInputDetector.Kind.INVALID) {
            updateState(current -> current.withAddError(invalidInputError(raw)));
            return;
        }
        long generation = ++addLookupGeneration;
        updateState(current -> current.withAddSearching(true).withAddError(null).withAddResult(null));
        Single<Result<List<UserDto>>> lookup = kind == AddContactInputDetector.Kind.EMAIL
                ? contactsRepository.searchByEmail(AddContactInputDetector.normalizeEmail(raw))
                : contactsRepository.searchByPhone(raw);
        disposables.add(lookup
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> finishAddLookup(generation, current -> {
                            if (result instanceof Result.Success<List<UserDto>> success) {
                                List<UserDto> matches = success.getValue();
                                UserDto match = matches.isEmpty() ? null : matches.get(0);
                                return current.withAddSearching(false)
                                        .withAddResult(match)
                                        .withAddError(match == null
                                                ? new ApiError.Unknown("USER_NOT_FOUND")
                                                : null);
                            }
                            return current.withAddSearching(false)
                                    .withAddError(((Result.Failure<?>) result).getError());
                        }),
                        error -> finishAddLookup(generation, current -> current.withAddSearching(false)
                                .withAddError(new ApiError.Network(error.getMessage())))));
    }

    private synchronized void finishAddLookup(long generation, UnaryOperator<UiState> reducer) {
        if (generation == addLookupGeneration) {
            updateState(reducer);
        }
    }

    /** The dialog can confirm only the result that was visible when the user tapped Add. */
    public synchronized void confirmDisplayedAdd(@NonNull UserDto displayed) {
        if (displayed == currentState().getAddResult()) {
            confirmAdd();
        }
    }

    /** Adds the confirmed user, or retries from the entered phone or email. */
    public synchronized void confirmAdd() {
        UiState state = currentState();
        if (state.isAdding() || state.isAddSearching()) {
            return;
        }
        if (state.getAddResult() != null) {
            updateState(current -> current.withAdding(true).withAddError(null));
            submitAddForUser(state.getAddResult(), false);
            return;
        }
        String raw = trimWhitespace(state.getAddPhone());
        if (raw.isEmpty()) {
            return;
        }
        AddContactInputDetector.Kind kind = AddContactInputDetector.classify(raw);
        if (kind == AddContactInputDetector.Kind.INVALID) {
            updateState(current -> current.withAddError(invalidInputError(raw)));
            return;
        }
        updateState(current -> current.withAdding(true).withAddError(null));
        if (kind == AddContactInputDetector.Kind.EMAIL) {
            submitAddContactByEmail(AddContactInputDetector.normalizeEmail(raw), false);
        } else {
            submitAddContact(raw, false);
        }
    }

    /** Resets the add-by-phone flow when its sheet is dismissed. */
    public synchronized void resetAddFlow() {
        addLookupGeneration++;
        addFlowGeneration++;
        updateState(state -> state
                .withAddPhone("")
                .withAddSearching(false)
                .withAddResult(null)
                .withAdding(false)
                .withAddDone(false)
                .withAddError(null));
    }

    public void openUserDetail(UserDto user) {
        Objects.requireNonNull(user, "user");
        Contact known = null;
        for (Contact contact : currentContacts()) {
            if (contact.getUserId().equals(user.getId())) {
                known = contact;
                break;
            }
        }
        Contact selected = known;
        long generation = ++detailFriendGeneration;
        updateState(state -> state
                .withDetailUser(user)
                .withDetailContact(selected)
                .withAliasInput(selected == null || selected.getAliasName() == null
                        ? ""
                        : selected.getAliasName())
                .withDetailError(null)
                .withDetailFriendState(DetailFriendState.NONE)
                .withDetailFriendErrorRes(0));
        if (selected == null && friendsRepository != null) {
            loadDetailFriendState(user.getId(), generation);
        }
    }

    /** Resolves pending/mutual friendship so the detail never offers a request that cannot be sent. */
    private void loadDetailFriendState(@Nullable String userId, long generation) {
        if (friendsRepository == null || userId == null || userId.isBlank()) {
            return;
        }
        disposables.add(friendsRepository.overview()
                .subscribeOn(Schedulers.io())
                .subscribe(result -> {
                    if (!(result instanceof Result.Success<?> success)
                            || !(success.getValue() instanceof FriendsRepository.Overview overview)) {
                        return;
                    }
                    DetailFriendState derived = detailFriendState(overview, userId);
                    updateState(current -> {
                        if (generation != detailFriendGeneration) {
                            return current;
                        }
                        UserDto currentUser = current.getDetailUser();
                        if (currentUser == null || current.getDetailContact() != null
                                || !userId.equals(currentUser.getId())) {
                            return current;
                        }
                        DetailFriendState existing = current.getDetailFriendState();
                        if (existing != DetailFriendState.NONE && derived == DetailFriendState.NONE) {
                            // Keep a just-sent local request over an overview snapshot read before it.
                            return current;
                        }
                        return current.withDetailFriendState(derived);
                    });
                }, ignored -> { }));
    }

    private static DetailFriendState detailFriendState(
            @NonNull FriendsRepository.Overview overview, @NonNull String userId) {
        for (FriendsRepository.Person person : overview.friends()) {
            if (userId.equals(person.userId())) {
                return DetailFriendState.FRIENDS;
            }
        }
        for (FriendsRepository.Person person : overview.outgoing()) {
            if (userId.equals(person.userId())) {
                return DetailFriendState.OUTGOING;
            }
        }
        for (FriendsRepository.Person person : overview.incoming()) {
            if (userId.equals(person.userId())) {
                return DetailFriendState.INCOMING;
            }
        }
        return DetailFriendState.NONE;
    }

    public void openContactDetail(Contact contact) {
        Objects.requireNonNull(contact, "contact");
        detailFriendGeneration++;
        UserDto user = new UserDto(
                contact.getUserId(),
                contact.getPhone(),
                contact.getDisplayName(),
                null,
                contact.getEmail(),
                contact.getEmailVerified());
        updateState(state -> state
                .withDetailUser(user)
                .withDetailContact(contact)
                .withAliasInput(contact.getAliasName() == null ? "" : contact.getAliasName())
                .withDetailError(null)
                .withDetailFriendState(DetailFriendState.NONE)
                .withDetailFriendErrorRes(0));
    }

    public void closeDetail() {
        detailFriendGeneration++;
        updateState(state -> state
                .withDetailUser(null)
                .withDetailContact(null)
                .withAliasInput("")
                .withDetailBusy(false)
                .withDetailError(null)
                .withDetailFriendState(DetailFriendState.NONE)
                .withDetailFriendErrorRes(0));
    }

    public void onAliasChange(String value) {
        Objects.requireNonNull(value, "value");
        updateState(state -> state
                .withAliasInput(value)
                .withDetailError(null));
    }

    /** Persists the selected contact's alias; blank input clears it. */
    public void saveAlias() {
        UiState state = currentState();
        Contact contact = state.getDetailContact();
        if (contact == null || state.isDetailBusy()) {
            return;
        }
        String alias = trimWhitespace(state.getAliasInput());
        if (!hasNonWhitespace(alias)) {
            alias = null;
        }
        String requestedAlias = alias;
        updateState(current -> current.withDetailBusy(true).withDetailError(null));
        disposables.add(contactsRepository.setAlias(contact.getUserId(), requestedAlias)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> updateState(current -> {
                            if (!(result instanceof Result.Success<?> success)) {
                                return current.withDetailBusy(false).withDetailError(
                                        ((Result.Failure<?>) result).getError());
                            }
                            Contact updated = (Contact) success.getValue();
                            String savedAlias = updated.getAliasName() == null
                                    ? "" : updated.getAliasName();
                            refreshInboxAfterAliasChange();
                            return current.withDetailBusy(false)
                                    .withDetailContact(updated)
                                    .withAliasInput(savedAlias);
                        }),
                        error -> updateState(current -> current.withDetailBusy(false)
                                .withDetailError(new ApiError.Network(error.getMessage())))));
    }

    /**
     * The inbox/title is computed server-side with the caller's alias override,
     * so a saved alias must refresh the cached conversation rows immediately.
     */
    private void refreshInboxAfterAliasChange() {
        if (conversationRepository == null) {
            return;
        }
        Single<Result<Void>> refresh;
        try {
            refresh = conversationRepository.refreshInbox();
        } catch (RuntimeException ignored) {
            return;
        }
        if (refresh == null) {
            return;
        }
        disposables.add(refresh
                .subscribeOn(Schedulers.io())
                .subscribe(ignored -> { }, ignored -> { }));
    }

    public void removeSelectedContact() {
        UiState state = currentState();
        Contact contact = state.getDetailContact();
        if (contact == null || state.isDetailBusy()) {
            return;
        }
        updateState(current -> current.withDetailBusy(true).withDetailError(null));
        disposables.add(contactsRepository.removeContact(contact.getUserId())
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> updateState(current -> result instanceof Result.Success<?>
                                ? current.withDetailBusy(false)
                                        .withDetailUser(null).withDetailContact(null)
                                : current.withDetailBusy(false).withDetailError(
                                        ((Result.Failure<?>) result).getError())),
                        error -> updateState(current -> current.withDetailBusy(false)
                                .withDetailError(new ApiError.Network(error.getMessage())))));
    }

    /** Adds the selected search result as a contact. */
    public void addDetailContact() {
        UiState state = currentState();
        UserDto user = state.getDetailUser();
        if (user == null || state.isDetailBusy()) {
            return;
        }
        updateState(current -> current.withDetailBusy(true).withDetailError(null));
        submitAddForUser(user, true);
    }

    /** Sends a friend request from a non-contact detail; add-contact remains separate. */
    public void requestSelectedFriend() {
        UiState state = currentState();
        UserDto user = state.getDetailUser();
        if (user == null || state.getDetailContact() != null || state.isDetailBusy()
                || state.getDetailFriendState() != DetailFriendState.NONE
                || friendsRepository == null) {
            return;
        }
        String userId = user.getId();
        if (userId == null || userId.isBlank()) {
            return;
        }
        long generation = detailFriendGeneration;
        updateState(current -> current.withDetailBusy(true).withDetailError(null)
                .withDetailFriendErrorRes(0));
        disposables.add(friendsRepository.act(FriendsRepository.Action.REQUEST, userId)
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> updateState(current -> {
                            if (!isCurrentDetailFriendRequest(current, userId, generation)) {
                                return current;
                            }
                            if (result instanceof Result.Success<?>) {
                                return current.withDetailBusy(false)
                                        .withDetailFriendState(DetailFriendState.OUTGOING)
                                        .withDetailFriendErrorRes(0);
                            }
                            ApiError error = ((Result.Failure<?>) result).getError();
                            if (error instanceof ApiError.SessionExpired) {
                                return current.withDetailBusy(false);
                            }
                            if (error instanceof ApiError.Unknown unknown) {
                                if ("FRIEND_REQUEST_PENDING".equals(unknown.getCode())) {
                                    return current.withDetailBusy(false)
                                            .withDetailFriendState(DetailFriendState.INCOMING)
                                            .withDetailFriendErrorRes(0);
                                }
                                if ("ALREADY_CONTACT".equals(unknown.getCode())) {
                                    return current.withDetailBusy(false)
                                            .withDetailFriendState(DetailFriendState.FRIENDS)
                                            .withDetailFriendErrorRes(0);
                                }
                            }
                            return current.withDetailBusy(false)
                                    .withDetailFriendErrorRes(friendErrorRes(error));
                        }),
                        error -> updateState(current -> {
                            if (!isCurrentDetailFriendRequest(current, userId, generation)) {
                                return current;
                            }
                            return current.withDetailBusy(false)
                                    .withDetailFriendErrorRes(R.string.people_action_failed);
                        })));
    }

    private boolean isCurrentDetailFriendRequest(
            @NonNull UiState state, @NonNull String userId, long generation) {
        UserDto currentUser = state.getDetailUser();
        return generation == detailFriendGeneration
                && currentUser != null
                && userId.equals(currentUser.getId());
    }

    private static ApiError invalidInputError(String raw) {
        return AddContactInputDetector.containsEmailHint(raw)
                ? ApiError.RecoveryEmailInvalid.INSTANCE
                : new ApiError.Unknown("INVALID_CONTACT_INPUT");
    }

    @StringRes
    private static int friendErrorRes(ApiError error) {
        if (error instanceof ApiError.RateLimited) {
            return R.string.people_action_cooldown;
        }
        if (error instanceof ApiError.Unknown unknown) {
            int status = unknown.getHttpStatus();
            if (status == 404 || status == 409) {
                return R.string.people_stale;
            }
        }
        return R.string.people_action_failed;
    }

    /** Opens the selected user's direct conversation and emits navigation. */
    public void messageSelected() {
        UiState state = currentState();
        UserDto user = state.getDetailUser();
        if (user == null || state.isDetailBusy()) {
            return;
        }
        updateState(current -> current.withDetailBusy(true).withDetailError(null));
        disposables.add(contactsRepository.openDirectConversation(user.getId(), user.getPhone())
                .subscribeOn(Schedulers.io())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?> success) {
                                String conversationId = (String) success.getValue();
                                updateState(current -> current.withDetailBusy(false));
                                events.postValue(new Event.OpenConversation(conversationId));
                            } else {
                                updateState(current -> current.withDetailBusy(false)
                                        .withDetailError(
                                                ((Result.Failure<?>) result).getError()));
                            }
                        },
                        error -> updateState(current -> current.withDetailBusy(false)
                                .withDetailError(new ApiError.Network(error.getMessage())))));
    }

    private void submitAddForUser(UserDto user, boolean detail) {
        // userId is the authoritative route: non-contact users surface with a
        // redacted phone and no verified email, so the legacy fields below are
        // the fallback only for manual entry forms.
        if (user.getId() != null && !user.getId().isBlank()) {
            submitAddContactByUserId(user.getId(), detail);
            return;
        }
        if (user.getPhone() != null && !user.getPhone().isBlank()) {
            submitAddContact(user.getPhone(), detail);
            return;
        }
        if (user.hasVerifiedRecoveryEmail()) {
            submitAddContactByEmail(user.getEmail(), detail);
            return;
        }
        updateState(current -> detail
                ? current.withDetailBusy(false).withDetailError(new ApiError.Unknown("USER_NOT_FOUND"))
                : current.withAdding(false).withAddError(new ApiError.Unknown("USER_NOT_FOUND")));
    }

    private void submitAddContactByUserId(String userId, boolean detail) {
        Single<Result<Contact>> request = contactsRepository.getMe()
                .subscribeOn(Schedulers.io())
                .flatMap(meResult -> {
                    if (meResult instanceof Result.Success<?> success) {
                        UserDto me = (UserDto) success.getValue();
                        if (SelfContactGuard.isOwnId(userId, me.getId())) {
                            return Single.just(Result.<Contact>failure(
                                    new ApiError.Unknown(SelfContactGuard.ERROR_CODE)));
                        }
                    }
                    return contactsRepository.addContactByUserId(userId);
                });
        observeAddResult(request, detail);
    }

    private void submitAddContactByEmail(String email, boolean detail) {
        Single<Result<Contact>> request = contactsRepository.getMe()
                .subscribeOn(Schedulers.io())
                .flatMap(meResult -> {
                    if (meResult instanceof Result.Success<?> success) {
                        UserDto me = (UserDto) success.getValue();
                        if (SelfContactGuard.isOwnEmail(email, me.getEmail())) {
                            return Single.just(Result.<Contact>failure(
                                    new ApiError.Unknown(SelfContactGuard.ERROR_CODE)));
                        }
                    }
                    return contactsRepository.addContactByEmail(email);
                });
        observeAddResult(request, detail);
    }

    private void submitAddContact(String phone, boolean detail) {
        Single<Result<Contact>> request = contactsRepository.getMe()
                .subscribeOn(Schedulers.io())
                .flatMap(meResult -> {
                    if (meResult instanceof Result.Success<?> success) {
                        UserDto me = (UserDto) success.getValue();
                        if (SelfContactGuard.isOwnPhone(phone, me.getPhone())) {
                            return Single.just(Result.<Contact>failure(
                                    new ApiError.Unknown(SelfContactGuard.ERROR_CODE)));
                        }
                    }
                    return contactsRepository.addContact(phone);
                });
        observeAddResult(request, detail);
    }

    private synchronized void observeAddResult(Single<Result<Contact>> request, boolean detail) {
        long generation = addFlowGeneration;
        disposables.add(request.subscribe(
                result -> updateAddResult(detail, generation, current -> {
                    if (detail) {
                        return result instanceof Result.Success<?> success
                                ? current.withDetailBusy(false).withDetailContact((Contact) success.getValue())
                                : current.withDetailBusy(false).withDetailError(
                                        ((Result.Failure<?>) result).getError());
                    }
                    return result instanceof Result.Success<?>
                            ? current.withAdding(false).withAddDone(true)
                            : current.withAdding(false).withAddError(((Result.Failure<?>) result).getError());
                }),
                error -> updateAddResult(detail, generation, current -> detail
                        ? current.withDetailBusy(false).withDetailError(new ApiError.Network(error.getMessage()))
                        : current.withAdding(false).withAddError(new ApiError.Network(error.getMessage())))));
    }

    private synchronized void updateAddResult(boolean detail, long generation, UnaryOperator<UiState> reducer) {
        // A confirmed write still updates the shared contact list after its dialog has closed.
        if (detail || generation == addFlowGeneration) {
            updateState(reducer);
        }
    }

    public synchronized UiState currentState() {
        return currentState;
    }

    private synchronized List<Contact> currentContacts() {
        return currentContacts;
    }

    private synchronized void updateState(UnaryOperator<UiState> reducer) {
        currentState = Objects.requireNonNull(reducer.apply(currentState), "state");
        mutableUiState.postValue(currentState);
    }

    @Override
    protected void onCleared() {
        activeSearch.dispose();
        disposables.clear();
    }

    private static boolean hasNonWhitespace(String value) {
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (!Character.isWhitespace(current) && !Character.isSpaceChar(current)) {
                return true;
            }
        }
        return false;
    }

    private static String trimWhitespace(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isWhitespace(value.charAt(start))) {
            start++;
        }
        while (start < end && isWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isWhitespace(char value) {
        return Character.isWhitespace(value) || Character.isSpaceChar(value);
    }

    /** Immutable render state shared by the contacts and user-search screens. */
    public static final class UiState {

        private final String query;
        private final List<UserDto> searchResults;
        private final boolean searched;
        private final List<Contact> contacts;
        private final boolean contactsLoaded;
        private final boolean loading;
        private final boolean searchLoading;
        @Nullable private final ApiError error;
        private final String addPhone;
        private final boolean addSearching;
        @Nullable private final UserDto addResult;
        private final boolean adding;
        private final boolean addDone;
        @Nullable private final ApiError addError;
        @Nullable private final UserDto detailUser;
        @Nullable private final Contact detailContact;
        private final String aliasInput;
        private final boolean detailBusy;
        @Nullable private final ApiError detailError;
        private final DetailFriendState detailFriendState;
        @StringRes private final int detailFriendErrorRes;

        public UiState() {
            this(new Builder());
        }

        private UiState(Builder builder) {
            query = Objects.requireNonNull(builder.query, "query");
            searchResults = Objects.requireNonNull(builder.searchResults, "searchResults");
            searched = builder.searched;
            contacts = Objects.requireNonNull(builder.contacts, "contacts");
            contactsLoaded = builder.contactsLoaded;
            loading = builder.loading;
            searchLoading = builder.searchLoading;
            error = builder.error;
            addPhone = Objects.requireNonNull(builder.addPhone, "addPhone");
            addSearching = builder.addSearching;
            addResult = builder.addResult;
            adding = builder.adding;
            addDone = builder.addDone;
            addError = builder.addError;
            detailUser = builder.detailUser;
            detailContact = builder.detailContact;
            aliasInput = Objects.requireNonNull(builder.aliasInput, "aliasInput");
            detailBusy = builder.detailBusy;
            detailError = builder.detailError;
            detailFriendState = Objects.requireNonNull(builder.detailFriendState);
            detailFriendErrorRes = builder.detailFriendErrorRes;
        }

        private UiState change(Consumer<Builder> update) {
            Builder builder = new Builder(this);
            update.accept(builder);
            return new UiState(builder);
        }

        public String getQuery() { return query; }
        public List<UserDto> getSearchResults() { return searchResults; }
        public boolean isSearched() { return searched; }
        public boolean getSearched() { return searched; }
        public List<Contact> getContacts() { return contacts; }
        public boolean isContactsLoaded() { return contactsLoaded; }
        public boolean getContactsLoaded() { return contactsLoaded; }
        public boolean isLoading() { return searchLoading || (!searched && loading); }
        public boolean getLoading() { return isLoading(); }
        @Nullable public ApiError getError() { return error; }
        public String getAddPhone() { return addPhone; }
        public boolean isAddSearching() { return addSearching; }
        public boolean getAddSearching() { return addSearching; }
        @Nullable public UserDto getAddResult() { return addResult; }
        public boolean isAdding() { return adding; }
        public boolean getAdding() { return adding; }
        public boolean isAddDone() { return addDone; }
        public boolean getAddDone() { return addDone; }
        @Nullable public ApiError getAddError() { return addError; }
        @Nullable public UserDto getDetailUser() { return detailUser; }
        @Nullable public Contact getDetailContact() { return detailContact; }
        public String getAliasInput() { return aliasInput; }
        public boolean isDetailBusy() { return detailBusy; }
        public boolean getDetailBusy() { return detailBusy; }
        @Nullable public ApiError getDetailError() { return detailError; }
        public DetailFriendState getDetailFriendState() { return detailFriendState; }
        public boolean isDetailFriendSent() {
            return detailFriendState == DetailFriendState.OUTGOING;
        }
        @StringRes public int getDetailFriendErrorRes() { return detailFriendErrorRes; }

        public UiState withQuery(String value) {
            return change(builder -> builder.query = value);
        }

        public UiState withSearchResults(List<UserDto> value) {
            return change(builder -> builder.searchResults = value);
        }

        public UiState withSearched(boolean value) {
            return change(builder -> builder.searched = value);
        }

        public UiState withContacts(List<Contact> value) {
            return change(builder -> builder.contacts = value);
        }

        public UiState withContactsLoaded(boolean value) {
            return change(builder -> builder.contactsLoaded = value);
        }

        // A background contacts refresh must not replace the submitted query's status.
        private UiState withContactsError(@Nullable ApiError error) {
            return searched ? this : withError(error);
        }

        private UiState withSearchLoading(boolean value) {
            return change(builder -> builder.searchLoading = value);
        }

        public UiState withLoading(boolean value) {
            return change(builder -> builder.loading = value);
        }

        public UiState withError(@Nullable ApiError value) {
            return change(builder -> builder.error = value);
        }

        public UiState withAddPhone(String value) {
            return change(builder -> builder.addPhone = value);
        }

        public UiState withAddSearching(boolean value) {
            return change(builder -> builder.addSearching = value);
        }

        public UiState withAddResult(@Nullable UserDto value) {
            return change(builder -> builder.addResult = value);
        }

        public UiState withAdding(boolean value) {
            return change(builder -> builder.adding = value);
        }

        public UiState withAddDone(boolean value) {
            return change(builder -> builder.addDone = value);
        }

        public UiState withAddError(@Nullable ApiError value) {
            return change(builder -> builder.addError = value);
        }

        public UiState withDetailUser(@Nullable UserDto value) {
            return change(builder -> builder.detailUser = value);
        }

        public UiState withDetailContact(@Nullable Contact value) {
            return change(builder -> builder.detailContact = value);
        }

        public UiState withAliasInput(String value) {
            return change(builder -> builder.aliasInput = value);
        }

        public UiState withDetailBusy(boolean value) {
            return change(builder -> builder.detailBusy = value);
        }

        public UiState withDetailError(@Nullable ApiError value) {
            return change(builder -> builder.detailError = value);
        }

        public UiState withDetailFriendState(DetailFriendState value) {
            return change(builder -> builder.detailFriendState =
                    Objects.requireNonNull(value, "detailFriendState"));
        }

        public UiState withDetailFriendSent(boolean value) {
            return change(builder -> {
                if (value) {
                    builder.detailFriendState = DetailFriendState.OUTGOING;
                } else if (builder.detailFriendState == DetailFriendState.OUTGOING) {
                    builder.detailFriendState = DetailFriendState.NONE;
                }
            });
        }

        public UiState withDetailFriendErrorRes(@StringRes int value) {
            return change(builder -> builder.detailFriendErrorRes = value);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof UiState that)) {
                return false;
            }
            return searched == that.searched
                    && contactsLoaded == that.contactsLoaded
                    && loading == that.loading
                    && searchLoading == that.searchLoading
                    && addSearching == that.addSearching
                    && adding == that.adding
                    && addDone == that.addDone
                    && detailBusy == that.detailBusy
                    && detailFriendState == that.detailFriendState
                    && detailFriendErrorRes == that.detailFriendErrorRes
                    && query.equals(that.query)
                    && searchResults.equals(that.searchResults)
                    && contacts.equals(that.contacts)
                    && Objects.equals(error, that.error)
                    && addPhone.equals(that.addPhone)
                    && Objects.equals(addResult, that.addResult)
                    && Objects.equals(addError, that.addError)
                    && Objects.equals(detailUser, that.detailUser)
                    && Objects.equals(detailContact, that.detailContact)
                    && aliasInput.equals(that.aliasInput)
                    && Objects.equals(detailError, that.detailError);
        }

        @Override
        public int hashCode() {
            return Objects.hash(
                    query,
                    searchResults,
                    searched,
                    contacts,
                    contactsLoaded,
                    loading,
                    searchLoading,
                    error,
                    addPhone,
                    addSearching,
                    addResult,
                    adding,
                    addDone,
                    addError,
                    detailUser,
                    detailContact,
                    aliasInput,
                    detailBusy,
                    detailError,
                    detailFriendState,
                    detailFriendErrorRes);
        }

        @Override
        public String toString() {
            return "UiState(query=" + query
                    + ", searchResults=" + searchResults
                    + ", searched=" + searched
                    + ", contacts=" + contacts
                    + ", contactsLoaded=" + contactsLoaded
                    + ", loading=" + loading
                    + ", searchLoading=" + searchLoading
                    + ", error=" + error
                    + ", addPhone=" + addPhone
                    + ", addSearching=" + addSearching
                    + ", addResult=" + addResult
                    + ", adding=" + adding
                    + ", addDone=" + addDone
                    + ", addError=" + addError
                    + ", detailUser=" + detailUser
                    + ", detailContact=" + detailContact
                    + ", aliasInput=" + aliasInput
                    + ", detailBusy=" + detailBusy
                    + ", detailError=" + detailError
                    + ", detailFriendState=" + detailFriendState
                    + ", detailFriendErrorRes=" + detailFriendErrorRes + ")";
        }

        private static final class Builder {
            private String query = "";
            private List<UserDto> searchResults = Collections.emptyList();
            private boolean searched;
            private List<Contact> contacts = Collections.emptyList();
            private boolean contactsLoaded;
            private boolean loading;
            private boolean searchLoading;
            private ApiError error;
            private String addPhone = "";
            private boolean addSearching;
            private UserDto addResult;
            private boolean adding;
            private boolean addDone;
            private ApiError addError;
            private UserDto detailUser;
            private Contact detailContact;
            private String aliasInput = "";
            private boolean detailBusy;
            private ApiError detailError;
            private DetailFriendState detailFriendState = DetailFriendState.NONE;
            private int detailFriendErrorRes;

            private Builder() {}

            private Builder(UiState source) {
                query = source.query;
                searchResults = source.searchResults;
                searched = source.searched;
                contacts = source.contacts;
                contactsLoaded = source.contactsLoaded;
                loading = source.loading;
                searchLoading = source.searchLoading;
                error = source.error;
                addPhone = source.addPhone;
                addSearching = source.addSearching;
                addResult = source.addResult;
                adding = source.adding;
                addDone = source.addDone;
                addError = source.addError;
                detailUser = source.detailUser;
                detailContact = source.detailContact;
                aliasInput = source.aliasInput;
                detailBusy = source.detailBusy;
                detailError = source.detailError;
                detailFriendState = source.detailFriendState;
                detailFriendErrorRes = source.detailFriendErrorRes;
            }
        }
    }

    public sealed interface Event permits Event.OpenConversation {

        final class OpenConversation implements Event {
            private final String conversationId;

            public OpenConversation(String conversationId) {
                this.conversationId =
                        Objects.requireNonNull(conversationId, "conversationId");
            }

            public String getConversationId() {
                return conversationId;
            }

            @Override
            public boolean equals(Object other) {
                return other instanceof OpenConversation event
                        && conversationId.equals(event.conversationId);
            }

            @Override
            public int hashCode() {
                return conversationId.hashCode();
            }

            @Override
            public String toString() {
                return "OpenConversation(conversationId=" + conversationId + ")";
            }
        }
    }
}
