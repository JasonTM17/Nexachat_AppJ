package com.nexachat.feature.activity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.client.ApiResult;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Test;
import retrofit2.Retrofit;
import com.nexachat.feature.activity.api.ActivityApi;
public final class FriendActivityApiTest {
    @Test
    public void respondsToSenderAndHandlesMissingRequest() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(204));
            server.enqueue(new MockResponse().setResponseCode(404));
            ActivityApi api = new Retrofit.Builder().baseUrl(server.url("/")).build().create(ActivityApi.class);
            assertTrue(ApiResult.safeApiCall(api.acceptFriend("sender")).blockingGet()
                    instanceof ApiResult.Success<?>);
            assertTrue(ApiResult.safeApiCall(api.declineFriend("sender")).blockingGet()
                    instanceof ApiResult.HttpError<?>);
            assertEquals("POST /api/v1/friends/sender/accept HTTP/1.1", server.takeRequest().getRequestLine());
            assertEquals("POST /api/v1/friends/sender/decline HTTP/1.1", server.takeRequest().getRequestLine());
        }
    }
}
