package com.nexachat.feature.group;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import com.squareup.moshi.Moshi;
import java.io.IOException;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.nexachat.feature.group.repository.GroupInfoRepository;
/** Wire contract for the active-call endpoint and its old-server group-info fallback. */
public final class GroupInfoRepositoryActiveCallTest {
    private MockWebServer server;
    private GroupInfoRepository repository;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        Retrofit retrofit = new Retrofit.Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(MoshiConverterFactory.create(new Moshi.Builder().build()))
                .build();
        repository = new GroupInfoRepository(retrofit, new SessionOperationTracker());
    }

    @After
    public void tearDown() throws Exception {
        server.shutdown();
    }

    @Test
    public void activeCallReadsLightweightEndpoint() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"participants\":3,\"video\":true}"));

        GroupCallActiveDto status = repository.activeCall("conv-1").blockingGet();

        assertTrue(status.isActive());
        assertEquals(3, status.getParticipants());
        assertTrue(status.isVideo());
        RecordedRequest request = server.takeRequest();
        assertEquals("GET", request.getMethod());
        assertEquals("/api/v1/conversations/conv-1/group-call/active", request.getPath());
        assertEquals(1, server.getRequestCount());
    }

    @Test
    public void activeCallFallsBackToGroupInfoWhenEndpointIsMissing() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        server.enqueue(new MockResponse().setBody(
                "{\"callParticipants\":2,\"callVideo\":true}"));

        GroupCallActiveDto status = repository.activeCall("conv-1").blockingGet();

        assertTrue(status.isActive());
        assertEquals(2, status.getParticipants());
        assertTrue(status.isVideo());
        assertEquals("/api/v1/conversations/conv-1/group-call/active",
                server.takeRequest().getPath());
        assertEquals("/api/v1/conversations/conv-1/group-info",
                server.takeRequest().getPath());
    }

    @Test
    public void legacyGroupInfoFallbackDefaultsToVoice() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(405));
        server.enqueue(new MockResponse().setBody("{\"callParticipants\":1}"));

        GroupCallActiveDto status = repository.activeCall("conv-1").blockingGet();

        assertTrue(status.isActive());
        assertEquals(1, status.getParticipants());
        assertFalse(status.isVideo());
    }

    @Test
    public void empty200ResponseFallsBackToGroupInfo() throws Exception {
        server.enqueue(new MockResponse().setBody("{}"));
        server.enqueue(new MockResponse().setBody(
                "{\"callParticipants\":2,\"callVideo\":true}"));

        GroupCallActiveDto status = repository.activeCall("conv-1").blockingGet();

        assertTrue(status.isActive());
        assertEquals(2, status.getParticipants());
        assertTrue(status.isVideo());
        assertEquals("/api/v1/conversations/conv-1/group-call/active",
                server.takeRequest().getPath());
        assertEquals("/api/v1/conversations/conv-1/group-info",
                server.takeRequest().getPath());
    }

    @Test
    public void missingOrNullActiveFlagFallsBackToLegacyGroupInfo() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"active\":null,\"participants\":3,\"video\":true}"));
        server.enqueue(new MockResponse().setBody("{\"callParticipants\":1}"));

        GroupCallActiveDto status = repository.activeCall("conv-1").blockingGet();

        assertTrue(status.isActive());
        assertEquals(1, status.getParticipants());
        assertFalse(status.isVideo());
        assertEquals("/api/v1/conversations/conv-1/group-call/active",
                server.takeRequest().getPath());
        assertEquals("/api/v1/conversations/conv-1/group-info",
                server.takeRequest().getPath());
    }

    @Test
    public void validNewShapeInactiveDoesNotFallBack() throws Exception {
        server.enqueue(new MockResponse().setBody(
                "{\"active\":false,\"participants\":0,\"video\":false}"));

        GroupCallActiveDto status = repository.activeCall("conv-1").blockingGet();

        assertFalse(status.isActive());
        assertTrue(status.hasActiveFlag());
        assertEquals(0, status.getParticipants());
        assertEquals(1, server.getRequestCount());
        assertEquals("/api/v1/conversations/conv-1/group-call/active",
                server.takeRequest().getPath());
    }

    @Test
    public void inactivePayloadParsesToInactive() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"active\":false,\"participants\":0,\"video\":false}"));

        GroupCallActiveDto status = repository.activeCall("conv-1").blockingGet();

        assertFalse(status.isActive());
        assertEquals(0, status.getParticipants());
        assertEquals(1, server.getRequestCount());
    }

    @Test
    public void serverErrorPropagatesWithoutLegacyFallback() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500));

        repository.activeCall("conv-1").test().await()
                .assertError(error -> error instanceof IOException);

        assertEquals(1, server.getRequestCount());
    }
}
