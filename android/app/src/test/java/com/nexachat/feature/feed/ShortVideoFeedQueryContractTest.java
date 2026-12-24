package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import com.nexachat.core.media.ImageCompressor;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.feature.feed.dto.FeedPostPageDto;
import com.squareup.moshi.Moshi;
import java.io.IOException;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.nexachat.feature.feed.api.FeedApi;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.repository.RetrofitFeedRepository;
/** Wire contract for the Shorts feed tabs: For You omits `following`, Following sends true. */
public final class ShortVideoFeedQueryContractTest {
    private static final String PAGE_JSON = "{\"items\":[],\"nextCursor\":null}";

    private static FeedApi api(MockWebServer server) {
        return new Retrofit.Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(MoshiConverterFactory.create(new Moshi.Builder().build()))
                .build()
                .create(FeedApi.class);
    }

    @Test
    public void forYouSendsMediaShortVideoLimitAndOmitsFollowing() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody(PAGE_JSON));
            api(server).listShortVideos(12, null, null).execute();
            RecordedRequest request = server.takeRequest();
            assertEquals("/api/v1/feed/posts", request.getRequestUrl().encodedPath());
            assertEquals("SHORT_VIDEO", request.getRequestUrl().queryParameter("media"));
            assertEquals("12", request.getRequestUrl().queryParameter("limit"));
            assertNull("For You keeps the pre-tabs request shape without a following param",
                    request.getRequestUrl().queryParameter("following"));
            assertNull(request.getRequestUrl().queryParameter("cursor"));
        }
    }

    @Test
    public void followingSendsFollowingTrueWithCursor() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody(PAGE_JSON));
            api(server).listShortVideos(12, "cursor-2", Boolean.TRUE).execute();
            RecordedRequest request = server.takeRequest();
            assertEquals("/api/v1/feed/posts", request.getRequestUrl().encodedPath());
            assertEquals("SHORT_VIDEO", request.getRequestUrl().queryParameter("media"));
            assertEquals("12", request.getRequestUrl().queryParameter("limit"));
            assertEquals("true", request.getRequestUrl().queryParameter("following"));
            assertEquals("cursor-2", request.getRequestUrl().queryParameter("cursor"));
        }
    }

    @Test
    public void explicitFalseFollowingIsSerializedForTheBooleanContract() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody(PAGE_JSON));
            api(server).listShortVideos(12, null, Boolean.FALSE).execute();
            RecordedRequest request = server.takeRequest();
            assertEquals("false", request.getRequestUrl().queryParameter("following"));
            assertEquals("SHORT_VIDEO", request.getRequestUrl().queryParameter("media"));
        }
    }

    @Test
    public void repositoryDefaultOmitsFollowingAndFollowingModeSendsTrue() throws Exception {
        FeedApi api = mock(FeedApi.class);
        Context context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        TokenRefresher sessions = mock(TokenRefresher.class);
        when(sessions.sessionEpoch()).thenReturn(1L);
        when(sessions.isSessionCurrent(1L)).thenReturn(true);
        RetrofitFeedRepository repository = new RetrofitFeedRepository(
                api, context, mock(ImageCompressor.class), new SessionOperationTracker(), sessions);

        Call<FeedPostPageDto> forYouCall = success(new FeedPostPageDto(List.of(), null));
        when(api.listShortVideos(12, null, null)).thenReturn(forYouCall);
        FeedRepository.PostPage forYou = repository.listShortVideos(12, null).blockingGet();
        verify(api).listShortVideos(12, null, null);
        assertTrue(forYou.items().isEmpty());
        assertNull(forYou.nextCursor());

        Call<FeedPostPageDto> followingCall = success(new FeedPostPageDto(List.of(), "c3"));
        when(api.listShortVideos(12, "c2", Boolean.TRUE)).thenReturn(followingCall);
        FeedRepository.PostPage following = repository.listShortVideos(12, "c2", true).blockingGet();
        verify(api).listShortVideos(12, "c2", Boolean.TRUE);
        assertEquals("c3", following.nextCursor());
    }

    @SuppressWarnings("unchecked")
    private static Call<FeedPostPageDto> success(FeedPostPageDto body) {
        Call<FeedPostPageDto> call = mock(Call.class);
        try {
            when(call.execute()).thenReturn(Response.success(body));
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return call;
    }
}
