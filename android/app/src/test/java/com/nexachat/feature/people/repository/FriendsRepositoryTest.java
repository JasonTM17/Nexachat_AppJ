package com.nexachat.feature.people.repository;


import com.nexachat.feature.people.api.FriendsApi;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.dto.FriendOverviewDto;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.feature.people.repository.FriendsRepository.Action;
import com.nexachat.feature.people.repository.FriendsRepository.Overview;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.observers.TestObserver;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;

public final class FriendsRepositoryTest {

    private MockWebServer server;
    private FriendsApi api;
    private SessionOperationTracker operations;
    private TokenRefresher tokenRefresher;
    private FriendsRepository repository;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        api = new Retrofit.Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(MoshiConverterFactory.create(new Moshi.Builder().build()))
                .build()
                .create(FriendsApi.class);
        operations = new SessionOperationTracker();
        tokenRefresher = mock(TokenRefresher.class);
        when(tokenRefresher.sessionEpoch()).thenReturn(42L);
        when(tokenRefresher.isSessionCurrent(42L)).thenReturn(true);
        repository = new FriendsRepository(api, operations, tokenRefresher);
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    public void overviewParsesListsAndDropsBlankDuplicateRowsAndFallsBackName() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {
                  "suggestions": [
                    {"userId":"u-1","displayName":"Lan","avatarUrl":"https://example.test/a.png"},
                    {"userId":"u-1","displayName":"Duplicate"},
                    {"userId":"   ","displayName":"Bad"},
                    {"userId":"u-2","displayName":"   "},
                    {"userId":"u-3","displayName":"Minh","avatarUrl":"  "},
                    null
                  ],
                  "incoming": [{"userId":"u-4","displayName":"An"}],
                  "outgoing": null,
                  "friends": []
                }
                """));

        Result<Overview> result = repository.overview().blockingGet();

        assertTrue(result instanceof Result.Success<?>);
        Overview overview = ((Result.Success<Overview>) result).getValue();
        assertEquals(3, overview.suggestions().size());
        assertEquals(new FriendsRepository.Person("u-1", "Lan", "https://example.test/a.png"),
                overview.suggestions().get(0));
        assertEquals(new FriendsRepository.Person("u-2", "NexaChat", null),
                overview.suggestions().get(1));
        assertEquals(new FriendsRepository.Person("u-3", "Minh", null),
                overview.suggestions().get(2));
        assertEquals(1, overview.incoming().size());
        assertTrue(overview.outgoing().isEmpty());
        assertTrue(overview.friends().isEmpty());
        RecordedRequest request = server.takeRequest();
        assertEquals("GET /api/v1/friends/overview HTTP/1.1", request.getRequestLine());
    }

    @Test
    public void everyActionResultAcceptsEmpty204AndPostsExpectedRoute() throws Exception {
        for (Action action : Action.values()) {
            server.enqueue(new MockResponse().setResponseCode(204));
            Result<Void> result = repository.act(action, "user-9").blockingGet();
            assertTrue(action + " should succeed", result instanceof Result.Success<?>);
            RecordedRequest request = server.takeRequest();
            assertEquals("POST /api/v1/friends/user-9/" + action.route() + " HTTP/1.1",
                    request.getRequestLine());
            assertEquals(0, request.getBodySize());
        }
    }

    @Test
    public void mutationsMapConflictAndRateLimitAndNotFound() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(409)
                .setBody("{\"error\":{\"code\":\"FRIEND_REQUEST_PENDING\",\"message\":\"x\"}}"));
        Result<Void> conflict = repository.act(Action.REQUEST, "u-1").blockingGet();
        assertTrue(conflict instanceof Result.Failure<?>);
        ApiError error = ((Result.Failure<Void>) conflict).getError();
        assertTrue(error instanceof ApiError.Unknown);
        assertEquals("FRIEND_REQUEST_PENDING", ((ApiError.Unknown) error).getCode());
        assertEquals(409, ((ApiError.Unknown) error).getHttpStatus());

        server.enqueue(new MockResponse().setResponseCode(429)
                .setBody("{\"error\":{\"code\":\"RATE_LIMITED\",\"message\":\"limit\"}}"));
        Result<Void> limited = repository.act(Action.REQUEST, "u-1").blockingGet();
        assertEquals(ApiError.RateLimited.INSTANCE, ((Result.Failure<Void>) limited).getError());

        server.enqueue(new MockResponse().setResponseCode(404)
                .setBody("{\"error\":{\"code\":\"NOT_FOUND\",\"message\":\"missing\"}}"));
        Result<Void> missing = repository.act(Action.ACCEPT, "u-1").blockingGet();
        assertTrue(missing instanceof Result.Failure<?>);
        assertEquals(404, ((ApiError.Unknown) ((Result.Failure<Void>) missing).getError())
                .getHttpStatus());
    }

    @Test
    public void overviewReturnsFailureForEmptyBodyAndServerErrors() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(""));
        Result<Overview> empty = repository.overview().blockingGet();
        assertTrue(empty instanceof Result.Failure<?>);

        server.enqueue(new MockResponse().setResponseCode(503)
                .setBody("{\"error\":{\"code\":\"UNAVAILABLE\",\"message\":\"down\"}}"));
        Result<Overview> unavailable = repository.overview().blockingGet();
        assertTrue(unavailable instanceof Result.Failure<?>);
        assertEquals(503, ((ApiError.Unknown) ((Result.Failure<Overview>) unavailable).getError())
                .getHttpStatus());
    }

    @Test
    public void blankUserIdIsRejectedBeforeCallingTheApi() {
        Result<Void> result = repository.act(Action.HIDE, "   ").blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void invalidatedSessionRefusesRequestsWithoutCallingApi() {
        operations.invalidate();

        Result<Overview> result = repository.overview().blockingGet();

        assertTrue(result instanceof Result.Failure<?>);
        assertEquals(ApiError.SessionExpired.INSTANCE,
                ((Result.Failure<Overview>) result).getError());
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void bindsSessionEpochTagOnOverviewAndActions() throws Exception {
        FriendsApi mockApi = mock(FriendsApi.class);
        @SuppressWarnings("unchecked")
        Call<FriendOverviewDto> overviewCall = mock(Call.class);
        when(overviewCall.execute()).thenReturn(Response.success(
                new FriendOverviewDto(List.of(), List.of(), List.of(), List.of())));
        when(mockApi.overview(any(SessionBoundRequest.class))).thenReturn(overviewCall);
        FriendsRepository mocked = new FriendsRepository(mockApi, operations, tokenRefresher);

        assertTrue(mocked.overview().blockingGet() instanceof Result.Success<?>);
        verify(mockApi).overview(new SessionBoundRequest(42L));

        @SuppressWarnings("unchecked")
        Call<Void> actionCall = mock(Call.class);
        when(actionCall.execute()).thenReturn(Response.success(null));
        doReturn(actionCall).when(mockApi).request("u-1", new SessionBoundRequest(42L));
        assertTrue(mocked.act(Action.REQUEST, "u-1").blockingGet() instanceof Result.Success<?>);
        verify(mockApi).request("u-1", new SessionBoundRequest(42L));
    }

    @Test
    public void lateOverviewAfterSessionBoundaryReturnsSessionExpired() throws Exception {
        FriendsApi mockApi = mock(FriendsApi.class);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        @SuppressWarnings("unchecked")
        Call<FriendOverviewDto> pending = mock(Call.class);
        when(pending.execute()).thenAnswer(ignored -> {
            entered.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("test timed out");
            }
            return Response.success(new FriendOverviewDto(
                    List.of(), List.of(), List.of(), List.of()));
        });
        when(mockApi.overview(any(SessionBoundRequest.class))).thenReturn(pending);
        FriendsRepository mocked = new FriendsRepository(mockApi, operations, tokenRefresher);

        TestObserver<Result<Overview>> observer = mocked.overview().test();
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        operations.invalidate();
        release.countDown();

        observer.awaitDone(5, TimeUnit.SECONDS).assertValue(result ->
                result instanceof Result.Failure<?> failure
                        && failure.getError().equals(ApiError.SessionExpired.INSTANCE));
        // Disposal crosses the Rx IO scheduler, so cancellation may land just
        // after awaitDone observes the session-expired result.
        verify(pending, timeout(2000)).cancel();
        verify(mockApi).overview(any(SessionBoundRequest.class));
    }
}
