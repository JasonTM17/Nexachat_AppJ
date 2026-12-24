package com.nexachat.data.repository;


import com.nexachat.data.support.AvatarUploadSanitizer;
import com.nexachat.data.support.Contact;
import com.nexachat.data.support.SessionOperationTracker;
import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.PhoneNormalizer;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.api.UserApi;
import com.nexachat.core.network.dto.AddContactRequest;
import com.nexachat.core.network.dto.ContactDto;
import com.nexachat.core.network.dto.DirectConversationRequest;
import com.nexachat.core.network.dto.LinkPhoneRequest;
import com.nexachat.core.network.dto.UpdateContactRequest;
import com.nexachat.core.network.dto.UpdateProfileRequest;
import com.nexachat.core.network.dto.UserDto;
import dagger.hilt.android.qualifiers.ApplicationContext;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.processors.BehaviorProcessor;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import javax.inject.Inject;
import javax.inject.Singleton;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import retrofit2.Call;

/**
 * Contacts and user-discovery boundary: speaks Retrofit to {@code /users},
 * {@code /contacts}, and {@code /conversations/direct}, and translates the
 * server error envelope into {@link ApiError} values.
 *
 * <p>Phones are normalized to E.164 (region VN) best-effort before hitting the
 * wire. The server revalidates, so a parse failure still sends the raw input.
 */
@Singleton
public final class ContactsRepository {

    private static final int MAX_AVATAR_BYTES = 25 * 1024 * 1024;
    private static final String ERROR_UNEXPECTED_EMPTY_BODY = "UNEXPECTED_EMPTY_BODY";

    private final UserApi userApi;
    private final Context context;
    private final SessionOperationTracker sessionOperations;
    private final TokenRefresher tokenRefresher;
    private final com.nexachat.core.media.ImageCompressor imageCompressor;
    private final Object contactsLock = new Object();
    private final CompositeDisposable sessionSubscriptions = new CompositeDisposable();
    private volatile ContactScope contactScope = new ContactScope(true);
    private final BehaviorProcessor<Optional<List<Contact>>> contacts =
            BehaviorProcessor.createDefault(Optional.empty());

    @Inject
    public ContactsRepository(
            @NonNull UserApi userApi,
            @ApplicationContext @NonNull Context context,
            @NonNull SessionEvents sessionEvents,
            @NonNull SessionOperationTracker sessionOperations,
            @NonNull TokenRefresher tokenRefresher,
            @NonNull com.nexachat.core.media.ImageCompressor imageCompressor) {
        this.userApi = userApi;
        this.context = context;
        this.sessionOperations = sessionOperations;
        this.tokenRefresher = tokenRefresher;
        this.imageCompressor = imageCompressor;
        Flowable.merge(sessionEvents.getEvents(), sessionEvents.getLifecycleEvents())
                .subscribe(this::onSessionSignal, ignored -> { }, () -> { }, sessionSubscriptions);
    }

    /** Retires the scope even when cleanup precedes the session notification. */
    public void clearCache() {
        onSessionSignal(SessionEvents.Event.SessionClosing.INSTANCE);
    }

    private record ContactScope(boolean active) { }

    private void onSessionSignal(SessionEvents.Event event) {
        boolean available = event instanceof SessionEvents.Event.SessionAvailable;
        if (!available && !(event instanceof SessionEvents.Event.SessionClosing)
                && !(event instanceof SessionEvents.Event.LoggedOut)
                && !(event instanceof SessionEvents.Event.ReauthenticationRequired)) return;
        synchronized (contactsLock) {
            // Identity (rather than equality) also fences a direct account replacement.
            contactScope = new ContactScope(available);
            if (contacts.getValue() != null && contacts.getValue().isPresent()) {
                contacts.onNext(Optional.empty());
            }
        }
    }

    private boolean isCurrent(ContactScope scope) {
        return scope == contactScope && scope.active();
    }

    private <T> Single<Result<T>> contactRequest(
            ContactScope scope,
            java.util.function.Function<SessionBoundRequest, Single<Result<T>>> source) {
        long generation = sessionOperations.currentGeneration();
        // Bind credentials to the originating session before Retrofit executes.
        // The account cleaner cancels in-flight work; the cache checks scope
        // again under its publication lock.
        return Single.<Result<T>>defer(() -> {
            if (!isCurrent(scope) || !sessionOperations.isCurrent(generation)) {
                return Single.just(changedContactSession());
            }
            return sessionOperations.track(Single.<Result<T>>defer(() -> {
                        long epoch = tokenRefresher.sessionEpoch();
                        return isCurrent(scope) && sessionOperations.isCurrent(generation)
                                ? source.apply(new SessionBoundRequest(epoch))
                                : Single.just(changedContactSession());
                    }))
                    // A cancellation can be emitted while the tracker holds its
                    // lock. Notify downstream view models on IO after that edge.
                    .observeOn(Schedulers.io())
                    .map(result -> isCurrent(scope) && sessionOperations.isCurrent(generation)
                            ? result : ContactsRepository.<T>changedContactSession())
                    .onErrorResumeNext(error ->
                            isCurrent(scope) && sessionOperations.isCurrent(generation)
                                    ? Single.error(error) : Single.just(changedContactSession()));
        }).subscribeOn(Schedulers.io());
    }

    private static <T> Result<T> changedContactSession() {
        return Result.failure(ApiError.SessionExpired.INSTANCE);
    }

    /**
     * Shared, mutation-aware contact cache. {@link Optional#empty()} means
     * the first contacts fetch has not completed for this account (or the
     * account session was reset); a present empty list means it completed
     * and the account has no contacts.
     */
    @NonNull
    public Flowable<Optional<List<Contact>>> getContactsFlow() {
        return contacts.hide();
    }

    /** Last published contact snapshot without starting a network read. */
    @NonNull
    public Optional<List<Contact>> currentContacts() {
        Optional<List<Contact>> value = contacts.getValue();
        return value == null ? Optional.empty() : value;
    }

    @NonNull
    /** Returns the current account profile. */
    public Single<Result<UserDto>> getMe() {
        return call(userApi.getMe());
    }

    /** Returns a public peer profile; the server redacts phone for non-contacts (V57/R4). */
    @NonNull
    public Single<Result<UserDto>> getUserById(@NonNull String userId) {
        return call(userApi.getUserById(userId.trim()));
    }

    /**
     * Avatar upload (FR-A5): streams the picked image as multipart {@code file},
     * then re-fetches the user record so callers see the persisted avatar URL.
     * Reads are capped at 25 MiB and run on IO.
     */
    @NonNull
    public Single<Result<UserDto>> uploadAvatar(@NonNull Uri uri) {
        return track(io.reactivex.rxjava3.core.Maybe.fromCallable(() ->
                        AvatarUploadSanitizer.prepare(
                                context, imageCompressor, uri, "avatar", MAX_AVATAR_BYTES))
                .map(java.util.Optional::of)
                .defaultIfEmpty(java.util.Optional.empty())
                .subscribeOn(Schedulers.io())
                .flatMap(payloadOpt -> {
                    if (payloadOpt.isEmpty()) {
                        return Single.<Result<UserDto>>just(
                                Result.failure(new ApiError.Network("avatar read failed")));
                    }
                    AvatarUploadSanitizer.Payload payload = payloadOpt.get();
                    MultipartBody.Part part = MultipartBody.Part.createFormData(
                            "file",
                            payload.fileName,
                            RequestBody.create(okhttp3.MediaType.parse(payload.mimeType), payload.bytes));
                    return call(userApi.uploadAvatar(part)).flatMap(uploaded -> {
                        if (uploaded instanceof Result.Success<?>) return call(userApi.getMe());
                        return Single.just(Result.cast(uploaded));
                    });
                }));
    }

    /** The preview creates the exact metadata-free JPEG that the user approved. */
    @NonNull
    public Single<Result<com.nexachat.core.network.dto.CoverResponse>> uploadCover(@NonNull byte[] jpeg) {
        if (jpeg.length == 0 || jpeg.length > 2 * 1024 * 1024) {
            return Single.just(Result.failure(new ApiError.Unknown("FILE_TOO_LARGE")));
        }
        MultipartBody.Part part = MultipartBody.Part.createFormData("file", "cover.jpg",
                RequestBody.create(okhttp3.MediaType.parse("image/jpeg"), jpeg));
        return contactRequest(contactScope, tag -> callUntracked(userApi.uploadCover(tag, part), ApiError::from));
    }

    @NonNull
    public Single<Result<Void>> removeCover() {
        return contactRequest(contactScope, tag -> callVoid(userApi.removeCover(tag)));
    }

    @NonNull
    public Single<Result<UserDto>> updateDisplayName(@NonNull String displayName) {
        return call(userApi.updateMe(new UpdateProfileRequest(displayName.trim())));
    }

    /**
     * Sets or clears the account's public bio (V57): a blank value clears the
     * text server-side; the display name is left untouched.
     */
    @NonNull
    public Single<Result<UserDto>> updateBio(@Nullable String bio) {
        UpdateProfileRequest body = new UpdateProfileRequest();
        body.setBio(bio == null ? "" : bio.trim());
        return call(userApi.updateMe(body));
    }

    /**
     * Adds or replaces the account phone. {@code phone} arrives already
     * normalized to E.164; the server revalidates and answers
     * {@code PHONE_EXISTS} when another account owns it. {@code password} is
     * the current account password required to replace a linked phone
     * ({@code WRONG_PASSWORD} on mismatch); pass {@code null} for a first
     * link or an account without a password.
     */
    @NonNull
    public Single<Result<UserDto>> linkPhone(@NonNull String phone, @Nullable String password) {
        return call(userApi.linkPhone(new LinkPhoneRequest(phone, password)));
    }

    /**
     * Removes the account phone. Passworded accounts must confirm their current
     * password; the server refuses with {@code LAST_SIGN_IN_METHOD} when the phone
     * is the only sign-in method.
     */
    @NonNull
    public Single<Result<UserDto>> removePhone() {
        return removePhone(null);
    }

    @NonNull
    public Single<Result<UserDto>> removePhone(@Nullable String password) {
        String normalized = password == null || password.trim().isEmpty() ? null : password;
        return call(userApi.removePhone(new com.nexachat.core.network.dto.ConfirmPasswordRequest(normalized)));
    }

    @NonNull
    public Single<Result<List<UserDto>>> searchByPhone(@NonNull String rawPhone) {
        return call(userApi.searchUsers(PhoneNormalizer.toE164(rawPhone), null, null));
    }

    @NonNull
    public Single<Result<List<UserDto>>> searchByEmail(@NonNull String email) {
        return call(userApi.searchUsers(null, null, email.trim().toLowerCase(java.util.Locale.ROOT)));
    }

    @NonNull
    public Single<Result<List<UserDto>>> searchByName(@NonNull String prefix) {
        return call(userApi.searchUsers(null, prefix.trim(), null));
    }

    @NonNull
    /** Fetches the owner's contacts and updates the shared mutation-aware cache on success. */
    public Single<Result<List<Contact>>> contacts() {
        ContactScope scope = contactScope;
        return contactRequest(scope, session -> callUntracked(userApi.getContacts(session), ApiError::from).map(result -> {
            if (result instanceof Result.Success<?> success) {
                @SuppressWarnings("unchecked")
                List<ContactDto> response = (List<ContactDto>) success.getValue();
                List<Contact> mapped = new ArrayList<>();
                if (response != null) {
                    for (ContactDto dto : response) {
                        Contact contact = toContact(dto);
                        if (contact != null) mapped.add(contact);
                    }
                }
                List<Contact> immutable = List.copyOf(mapped);
                if (!setContacts(scope, immutable)) return changedContactSession();
                return new Result.Success<List<Contact>>(immutable);
            }
            return Result.cast(result);
        }));
    }

    /** Adds a contact by E.164 phone; server duplicate codes are mapped to {@link ApiError.PhoneExists}. */
    @NonNull
    public Single<Result<Contact>> addContact(@NonNull String rawPhone) {
        return addContact(AddContactRequest.byPhone(PhoneNormalizer.toE164(rawPhone)));
    }

    /** Adds a contact by verified-account email (lowercased). */
    @NonNull
    public Single<Result<Contact>> addContactByEmail(@NonNull String email) {
        return addContact(AddContactRequest.byEmail(email.trim().toLowerCase(java.util.Locale.ROOT)));
    }

    /**
     * Adds a contact by user id: the route for non-contact users discovered by
     * search, QR scan, or profile tap, whose private phone/email never reached
     * this client.
     */
    @NonNull
    public Single<Result<Contact>> addContactByUserId(@NonNull String userId) {
        return addContact(AddContactRequest.byUserId(userId.trim()));
    }

    @NonNull
    private Single<Result<Contact>> addContact(@NonNull AddContactRequest body) {
        ContactScope scope = contactScope;
        return contactRequest(scope, session -> callUntracked(
                userApi.addContact(body, session),
                this::contactWriteError)
                .map(result -> {
                    if (result instanceof Result.Success<?> success) {
                        ContactDto dto = ((com.nexachat.core.network.dto.ContactEnvelopeDto)
                                success.getValue()).unwrap();
                        Contact contact = toContact(dto);
                        if (contact == null) {
                            return Result.<Contact>failure(new ApiError.Unknown("UNEXPECTED_SHAPE"));
                        }
                        if (!updateContacts(scope, list -> {
                            List<Contact> next = new ArrayList<>();
                            next.add(contact);
                            next.addAll(list);
                            return distinctByUserId(next);
                        }, true)) return changedContactSession();
                        return new Result.Success<>(contact);
                    }
                    return Result.cast(result);
                }));
    }

    @NonNull
    /** Saves the owner-chosen contact alias and patches a loaded shared cache. */
    public Single<Result<Contact>> setAlias(@NonNull String userId, @Nullable String aliasName) {
        ContactScope scope = contactScope;
        return contactRequest(scope, session -> callUntracked(userApi.updateContact(userId, new UpdateContactRequest(aliasName), session), ApiError::from)
                .map(result -> {
                    if (result instanceof Result.Success<?> success) {
                        ContactDto dto = ((com.nexachat.core.network.dto.ContactEnvelopeDto)
                                success.getValue()).unwrap();
                        Contact updated = toContact(dto);
                        if (updated == null) {
                            return Result.<Contact>failure(new ApiError.Unknown("UNEXPECTED_SHAPE"));
                        }
                        if (!updateContacts(scope, list -> {
                            List<Contact> next = new ArrayList<>(list.size());
                            for (Contact item : list) {
                                next.add(item.getUserId().equals(updated.getUserId()) ? updated : item);
                            }
                            return next;
                        }, false)) return changedContactSession();
                        return new Result.Success<>(updated);
                    }
                    return Result.cast(result);
                }));
    }

    /** Removes a contact and patches the shared cache only after server success. */
    @NonNull
    public Single<Result<Void>> removeContact(@NonNull String userId) {
        ContactScope scope = contactScope;
        return contactRequest(scope, session -> callVoid(userApi.removeContact(userId, session)).map(result -> {
            if (result instanceof Result.Success<?>) {
                if (!updateContacts(scope, list -> {
                    List<Contact> next = new ArrayList<>();
                    for (Contact item : list) {
                        if (!item.getUserId().equals(userId)) next.add(item);
                    }
                    return next;
                }, false)) return changedContactSession();
                return successVoid();
            }
            return Result.cast(result);
        }));
    }

    /**
     * Opens or creates a direct conversation. The server enforces idempotency
     * through {@code direct_key}, so repeats return the same conversation id.
     *
     * <p>The request is XOR: a known user id wins and the phone is omitted;
     * sending both is a server-side 400.
     */
    @NonNull
    public Single<Result<String>> openDirectConversation(
            @Nullable String userId,
            @Nullable String phone) {
        String normalizedPhone = userId == null && phone != null
                ? PhoneNormalizer.toE164(phone)
                : null;
        return call(userApi.openDirectConversation(
                new DirectConversationRequest(userId, normalizedPhone)))
                .map(result -> {
                    if (result instanceof Result.Success<?> success) {
                        com.nexachat.core.network.dto.DirectConversationResponse response =
                                (com.nexachat.core.network.dto.DirectConversationResponse)
                                        success.getValue();
                        return new Result.Success<>(response.getId());
                    }
                    return Result.cast(result);
                });
    }

    @Nullable
    private Contact toContact(@Nullable ContactDto dto) {
        if (dto == null || dto.getResolvedUserId() == null) return null;
        String phone = dto.getPhone();
        String displayName = dto.getDisplayName() != null
                ? dto.getDisplayName()
                : phone != null ? phone : "?";
        return new Contact(
                dto.getResolvedUserId(),
                phone,
                displayName,
                dto.getAliasName(),
                dto.getAvatarUrl(),
                dto.getCreatedAt(),
                dto.getEmail(),
                dto.getEmailVerified());
    }

    /** Maps contact-write duplicate codes before the generic API error table. */
    private ApiError contactWriteError(int httpStatus, @Nullable String serverCode) {
        if ("ALREADY_CONTACT".equals(serverCode) || "PHONE_EXISTS".equals(serverCode)) {
            return ApiError.PhoneExists.INSTANCE;
        }
        return ApiError.from(httpStatus, serverCode);
    }

    private <T> Single<Result<T>> call(@NonNull Call<T> retrofitCall) {
        return track(callUntracked(retrofitCall, ApiError::from));
    }

    /**
     * Runs the shared Retrofit Call adapter and translates transport outcomes.
     * An erased empty-body cast is converted into a domain error rather than a crash.
     */
    private <T> Single<Result<T>> callUntracked(
            @NonNull Call<T> retrofitCall,
            @NonNull BiFunction<Integer, String, ApiError> mapError) {
        return ApiResult.safeApiCall(retrofitCall)
                .onErrorResumeNext(error -> {
                    if (error instanceof ClassCastException) {
                        return Single.just(new ApiResult.HttpError<T>(200, ERROR_UNEXPECTED_EMPTY_BODY));
                    }
                    return Single.error(error);
                })
                .subscribeOn(Schedulers.io())
                .map(result -> {
                    if (result instanceof ApiResult.Success<?> success) {
                        @SuppressWarnings("unchecked")
                        T body = (T) success.getBody();
                        if (body == null || body instanceof com.nexachat.core.common.Unit) {
                            return Result.<T>failure(
                                    new ApiError.Unknown(ERROR_UNEXPECTED_EMPTY_BODY));
                        }
                        return new Result.Success<>(body);
                    }
                    if (result instanceof ApiResult.HttpError<?> httpError) {
                        return Result.<T>failure(mapError.apply(
                                httpError.getStatus(), httpError.getErrorCode()));
                    }
                    ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
                    return Result.<T>failure(
                            new ApiError.Network(networkError.getCause().getMessage()));
                });
    }

    /** Empty successful response body is expected for DELETE contact. */
    private Single<Result<Void>> callVoid(@NonNull Call<?> retrofitCall) {
        return ApiResult.safeApiCall(retrofitCall)
                .subscribeOn(Schedulers.io())
                .map(result -> {
                    if (result instanceof ApiResult.Success<?>) return successVoid();
                    if (result instanceof ApiResult.HttpError<?> httpError) {
                        return Result.<Void>failure(ApiError.from(
                                httpError.getStatus(), httpError.getErrorCode()));
                    }
                    ApiResult.NetworkError<?> networkError = (ApiResult.NetworkError<?>) result;
                    return Result.<Void>failure(
                            new ApiError.Network(networkError.getCause().getMessage()));
                });
    }

    private <T> Single<T> track(@NonNull Single<T> source) {
        return sessionOperations.track(source);
    }

    /** Only an immutable snapshot belonging to the active session can be published. */
    private boolean setContacts(ContactScope scope, @NonNull List<Contact> next) {
        synchronized (contactsLock) {
            if (!isCurrent(scope)) return false;
            contacts.onNext(Optional.of(next));
            return true;
        }
    }

    private boolean updateContacts(
            ContactScope scope,
            @NonNull java.util.function.UnaryOperator<List<Contact>> update,
            boolean initializeIfAbsent) {
        synchronized (contactsLock) {
            if (!isCurrent(scope)) return false;
            Optional<List<Contact>> current = contacts.getValue();
            if (current == null || (current.isEmpty() && !initializeIfAbsent)) return true;
            List<Contact> currentList = current.orElseGet(List::of);
            contacts.onNext(Optional.of(List.copyOf(update.apply(currentList))));
            return true;
        }
    }

    private List<Contact> distinctByUserId(@NonNull List<Contact> input) {
        java.util.LinkedHashMap<String, Contact> unique = new java.util.LinkedHashMap<>();
        for (Contact contact : input) unique.putIfAbsent(contact.getUserId(), contact);
        return new ArrayList<>(unique.values());
    }

    private static Result<Void> successVoid() {
        return new Result.Success<>(null);
    }
}
