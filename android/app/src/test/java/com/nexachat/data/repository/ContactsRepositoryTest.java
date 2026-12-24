package com.nexachat.data.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.media.ImageCompressor;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.api.UserApi;
import com.nexachat.core.network.dto.ContactDto;
import com.nexachat.core.network.dto.ContactEnvelopeDto;
import io.reactivex.rxjava3.subscribers.TestSubscriber;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import io.reactivex.rxjava3.observers.TestObserver;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.data.support.Contact;
import com.nexachat.data.support.SessionOperationTracker;
public final class ContactsRepositoryTest {

    private final UserApi userApi = mock(UserApi.class);
    private final Context context = mock(Context.class);
    private final TokenRefresher tokenRefresher = mock(TokenRefresher.class);
    private final ImageCompressor imageCompressor = mock(ImageCompressor.class);

    @Test
    public void searchByPhoneNormalizesToE164BeforeCallingTheApi() {
        ContactsRepository repository = new ContactsRepository(
                userApi, context, new SessionEvents(), new SessionOperationTracker(), tokenRefresher, imageCompressor);
        when(userApi.searchUsers(eq("+84901234567"), eq(null), eq(null)))
                .thenReturn(successCall(List.of()));

        Result<List<com.nexachat.core.network.dto.UserDto>> result =
                repository.searchByPhone("0901234567").blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        verify(userApi, times(1)).searchUsers("+84901234567", null, null);
    }

    @Test
    public void contactsUpdatesSharedFlowOnSuccessfulFetch() {
        ContactsRepository repository = new ContactsRepository(
                userApi, context, new SessionEvents(), new SessionOperationTracker(), tokenRefresher, imageCompressor);
        ContactDto dto = new ContactDto(
                null, "u-2", "+84901111111", "Lan Nguyen", null, null, null);
        when(userApi.getContacts(any(SessionBoundRequest.class))).thenReturn(successCall(List.of(dto)));

        TestSubscriber<Optional<List<Contact>>> observer =
                repository.getContactsFlow().take(2).test();

        Result<List<Contact>> loaded = repository.contacts().blockingGet();
        assertTrue(loaded instanceof Result.Success<?>);
        assertEquals(1, ((Result.Success<List<Contact>>) loaded).getValue().size());
        assertEquals("u-2", ((Result.Success<List<Contact>>) loaded).getValue().get(0).getUserId());

        observer.awaitDone(5, TimeUnit.SECONDS);
        observer.assertValueAt(1, optional -> optional.isPresent() && optional.get().size() == 1);
    }

    @Test
    public void closingAndReplacingAccountClearsTheReplayCache() {
        SessionEvents events = new SessionEvents();
        SessionOperationTracker tracker = new SessionOperationTracker();
        ContactsRepository repository = new ContactsRepository(userApi, context, events, tracker, tokenRefresher, imageCompressor);
        when(userApi.getContacts(any(SessionBoundRequest.class))).thenReturn(successCall(List.of(contact("old"))));
        events.emitSessionAvailable();
        when(tokenRefresher.sessionEpoch()).thenReturn(12L);
        assertTrue(repository.contacts().blockingGet() instanceof Result.Success<?>);
        verify(userApi).getContacts(new SessionBoundRequest(12L));
        repository.getContactsFlow().firstOrError().test().assertValue(Optional::isPresent);

        events.emitSessionClosing();
        repository.getContactsFlow().firstOrError().test().assertValue(Optional::isEmpty);
        Result<List<Contact>> denied = repository.contacts().blockingGet();
        assertEquals(ApiError.SessionExpired.INSTANCE, ((Result.Failure<?>) denied).getError());
        verify(userApi, times(1)).getContacts(any(SessionBoundRequest.class));

        events.emitSessionAvailable();
        when(userApi.getContacts(any(SessionBoundRequest.class))).thenReturn(successCall(List.of(contact("new"))));
        assertTrue(repository.contacts().blockingGet() instanceof Result.Success<?>);
        repository.getContactsFlow().firstOrError().test()
                .assertValue(list -> list.get().get(0).getUserId().equals("new"));
        // A replacement event without a preceding logout must also drop the cache.
        events.emitSessionAvailable();
        repository.getContactsFlow().firstOrError().test().assertValue(Optional::isEmpty);
    }

    @Test
    public void explicitAccountCleanupRetiresPreviouslyCreatedRequests() {
        SessionEvents events = new SessionEvents();
        SessionOperationTracker tracker = new SessionOperationTracker();
        ContactsRepository repository = new ContactsRepository(
                userApi, context, events, tracker, tokenRefresher, imageCompressor);
        events.emitSessionAvailable();
        when(userApi.getContacts(any(SessionBoundRequest.class)))
                .thenReturn(successCall(List.of(contact("old"))));
        assertTrue(repository.contacts().blockingGet() instanceof Result.Success<?>);
        var deferred = repository.contacts();

        repository.clearCache();
        repository.getContactsFlow().firstOrError().test().assertValue(Optional::isEmpty);
        Result<List<Contact>> denied = deferred.blockingGet();
        assertEquals(ApiError.SessionExpired.INSTANCE, ((Result.Failure<?>) denied).getError());
        verify(userApi, times(1)).getContacts(any(SessionBoundRequest.class));

        events.emitSessionAvailable();
        when(userApi.getContacts(any(SessionBoundRequest.class)))
                .thenReturn(successCall(List.of(contact("new"))));
        assertTrue(repository.contacts().blockingGet() instanceof Result.Success<?>);
        repository.getContactsFlow().firstOrError().test()
                .assertValue(list -> list.get().get(0).getUserId().equals("new"));
    }

    @Test
    public void requestCreatedBeforeReplacementNeverCallsTheApi() {
        SessionEvents events = new SessionEvents();
        ContactsRepository repository = new ContactsRepository(
                userApi, context, events, new SessionOperationTracker(), tokenRefresher, imageCompressor);
        events.emitSessionAvailable();
        var deferred = repository.contacts();
        events.emitSessionAvailable();

        Result<List<Contact>> denied = deferred.blockingGet();
        assertEquals(ApiError.SessionExpired.INSTANCE, ((Result.Failure<?>) denied).getError());
        verify(userApi, never()).getContacts(any(SessionBoundRequest.class));
    }

    @Test
    public void lateFetchFromPreviousAccountCannotSeedNewCache() throws Exception {
        SessionEvents events = new SessionEvents();
        ContactsRepository repository = new ContactsRepository(
                userApi, context, events, new SessionOperationTracker(), tokenRefresher, imageCompressor);
        events.emitSessionAvailable();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        @SuppressWarnings("unchecked")
        Call<List<ContactDto>> oldCall = mock(Call.class);
        when(oldCall.execute()).thenAnswer(ignored -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("test timed out");
            return Response.success(List.of(contact("old")));
        });
        when(userApi.getContacts(any(SessionBoundRequest.class))).thenReturn(oldCall, successCall(List.of(contact("new"))));
        TestObserver<Result<List<Contact>>> old = repository.contacts().test();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            events.emitSessionAvailable();
            assertTrue(repository.contacts().blockingGet() instanceof Result.Success<?>);
        } finally {
            release.countDown();
        }
        old.awaitDone(5, TimeUnit.SECONDS).assertValue(result ->
                result instanceof Result.Failure<?> failure
                        && failure.getError().equals(ApiError.SessionExpired.INSTANCE));
        repository.getContactsFlow().firstOrError().test().assertValue(
                list -> list.get().size() == 1 && list.get().get(0).getUserId().equals("new"));
    }

    @Test
    public void lateAddFromPreviousAccountCannotPolluteNewCache() throws Exception {
        SessionEvents events = new SessionEvents();
        ContactsRepository repository = new ContactsRepository(
                userApi, context, events, new SessionOperationTracker(), tokenRefresher, imageCompressor);
        events.emitSessionAvailable();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        @SuppressWarnings("unchecked")
        Call<ContactEnvelopeDto> oldCall = mock(Call.class);
        when(oldCall.execute()).thenAnswer(ignored -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("test timed out");
            return Response.success(new ContactEnvelopeDto(
                    contact("old"), null, null, null, null, null, null));
        });
        when(userApi.addContact(any(), any(SessionBoundRequest.class))).thenReturn(oldCall);
        when(userApi.getContacts(any(SessionBoundRequest.class)))
                .thenReturn(successCall(List.of(contact("new"))));

        TestObserver<Result<Contact>> old = repository.addContact("0901234567").test();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            events.emitSessionAvailable();
            assertTrue(repository.contacts().blockingGet() instanceof Result.Success<?>);
        } finally {
            release.countDown();
        }

        old.awaitDone(5, TimeUnit.SECONDS).assertValue(result ->
                result instanceof Result.Failure<?> failure
                        && failure.getError().equals(ApiError.SessionExpired.INSTANCE));
        repository.getContactsFlow().firstOrError().test().assertValue(
                list -> list.get().size() == 1 && list.get().get(0).getUserId().equals("new"));
    }

    @Test
    public void trackedFetchIsCancelledOnAccountCleanerBoundary() throws Exception {
        SessionEvents events = new SessionEvents();
        SessionOperationTracker tracker = new SessionOperationTracker();
        ContactsRepository repository = new ContactsRepository(userApi, context, events, tracker, tokenRefresher, imageCompressor);
        events.emitSessionAvailable();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        @SuppressWarnings("unchecked")
        Call<List<ContactDto>> pending = mock(Call.class);
        when(pending.execute()).thenAnswer(ignored -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return Response.success(List.of(contact("old")));
        });
        when(userApi.getContacts(any(SessionBoundRequest.class))).thenReturn(pending);
        TestObserver<Result<List<Contact>>> result = repository.contacts().test();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            tracker.invalidate();
            result.awaitDone(5, TimeUnit.SECONDS).assertValue(value ->
                    value instanceof Result.Failure<?> failure
                            && failure.getError().equals(ApiError.SessionExpired.INSTANCE));
            verify(pending, timeout(5_000)).cancel();
            repository.getContactsFlow().firstOrError().test().assertValue(Optional::isEmpty);
        } finally {
            release.countDown();
        }
    }

    private static ContactDto contact(String id) {
        return new ContactDto(null, id, "+84901111111", id, null, null, null);
    }

    private static <T> Call<T> successCall(T body) {
        return immediate(Response.success(body));
    }

    private static <T> Call<T> immediate(Response<T> response) {
        return new Call<>() {
            private boolean executed;

            @Override public Response<T> execute() {
                executed = true;
                return response;
            }

            @Override public void enqueue(retrofit2.Callback<T> callback) {
                executed = true;
                callback.onResponse(this, response);
            }

            @Override public boolean isExecuted() { return executed; }
            @Override public void cancel() { }
            @Override public boolean isCanceled() { return false; }
            @Override public Call<T> clone() { return this; }
            @Override public okhttp3.Request request() {
                return new okhttp3.Request.Builder().url("https://example.invalid/").build();
            }
            @Override public okio.Timeout timeout() { return okio.Timeout.NONE; }
        };
    }
}
