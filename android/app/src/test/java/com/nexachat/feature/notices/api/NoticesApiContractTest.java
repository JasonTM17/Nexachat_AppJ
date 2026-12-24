package com.nexachat.feature.notices.api;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.client.ApiResult;
import com.squareup.moshi.Moshi;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Test;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.nexachat.feature.notices.dto.NoticeDto;
/** Pins the notice routes and JSON field names used by the user-facing reader. */
public final class NoticesApiContractTest {

    private static NoticesApi api(MockWebServer server) {
        return new Retrofit.Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(MoshiConverterFactory.create(new Moshi.Builder().build()))
                .build()
                .create(NoticesApi.class);
    }

    @Test
    public void listParsesNoticeArrayFromMeNoticesRoute() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(200).setBody(
                    "[{\"id\":\"n1\",\"kind\":\"WARNING\",\"body\":\"Your messages violated"
                            + " the community rules (Spam)\",\"alertId\":\"a1\","
                            + "\"createdAt\":\"2026-12-18T10:00:00Z\",\"readAt\":null}]"));
            ApiResult<List<NoticeDto>> result =
                    ApiResult.safeApiCall(api(server).listNotices()).blockingGet();
            assertTrue(result instanceof ApiResult.Success<?>);
            @SuppressWarnings("unchecked")
            ApiResult.Success<List<NoticeDto>> success = (ApiResult.Success<List<NoticeDto>>) result;
            List<NoticeDto> rows = success.getBody();
            assertNotNull(rows);
            assertEquals(1, rows.size());
            NoticeDto row = rows.get(0);
            assertEquals("n1", row.getId());
            assertEquals("WARNING", row.getKind());
            assertEquals("Your messages violated the community rules (Spam)", row.getBody());
            assertEquals("a1", row.getAlertId());
            assertEquals("2026-12-18T10:00:00Z", row.getCreatedAt());
            assertNull(row.getReadAt());
            assertEquals("GET /api/v1/users/me/notices HTTP/1.1",
                    server.takeRequest().getRequestLine());
        }
    }

    @Test
    public void markReadPostsToNoticeReadRoute() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(204));
            ApiResult<?> result = ApiResult.safeApiCall(api(server).markRead("notice-7"))
                    .blockingGet();
            assertTrue(result instanceof ApiResult.Success<?>);
            assertEquals("POST /api/v1/users/me/notices/notice-7/read HTTP/1.1",
                    server.takeRequest().getRequestLine());
        }
    }

    @Test
    public void markReadSurfacesHttpFailure() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(404).setBody(
                    "{\"error\":{\"code\":\"NOTICE_NOT_FOUND\"}}"));
            ApiResult<?> result = ApiResult.safeApiCall(api(server).markRead("missing"))
                    .blockingGet();
            assertTrue(result instanceof ApiResult.HttpError<?>);
            assertEquals(404, ((ApiResult.HttpError<?>) result).getStatus());
        }
    }
}
