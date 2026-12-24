package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.client.ApiResult;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Test;
import retrofit2.Retrofit;
import com.nexachat.feature.feed.api.FeedApi;
public final class FriendRequestApiTest {
    @Test public void postsTheDocumentedFriendRequestRoute() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(204));
            server.enqueue(new MockResponse().setResponseCode(409)
                    .setHeader("Content-Type", "application/json")
                    .setBody("{\"error\":{\"code\":\"FRIEND_REQUEST_PENDING\"}}"));
            FeedApi api = new Retrofit.Builder().baseUrl(server.url("/")).build().create(FeedApi.class);

            assertTrue(ApiResult.safeApiCall(api.requestFriend("peer-1")).blockingGet()
                    instanceof ApiResult.Success<?>);
            ApiResult<Void> conflict = ApiResult.safeApiCall(api.requestFriend("peer-1")).blockingGet();
            assertTrue(conflict instanceof ApiResult.HttpError<?>);
            assertEquals("FRIEND_REQUEST_PENDING",
                    ((ApiResult.HttpError<?>) conflict).getErrorCode());
            assertEquals("POST /api/v1/friends/peer-1/request HTTP/1.1",
                    server.takeRequest().getRequestLine());
            assertEquals("POST /api/v1/friends/peer-1/request HTTP/1.1",
                    server.takeRequest().getRequestLine());
        }
    }
}
