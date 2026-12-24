package com.nexachat.feature.groupcall.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nexachat.core.network.client.SessionBoundRequest;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;
import com.squareup.moshi.Types;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** MockWebServer contract for the native group-call bridge (join state machine, bodies, leave). */
public final class GroupCallChannelTest {
    private static final UUID CONVERSATION = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID PEER = UUID.fromString("22222222-3333-4444-5555-666666666666");
    private static final String SESSION = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
    private static final Moshi MOSHI = new Moshi.Builder().build();
    private static final JsonAdapter<Map<String, Object>> MAP =
            MOSHI.adapter(Types.newParameterizedType(Map.class, String.class, Object.class));

    private final List<SessionBoundRequest> sessionTags = new CopyOnWriteArrayList<>();
    private final List<Boolean> videoChanges = new CopyOnWriteArrayList<>();
    private MockWebServer server;
    private OkHttpClient http;
    private FakePort port;
    private GroupCallChannel channel;
    private int closeRequests;
    private int readyRequests;
    private boolean serverShutDown;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        http = new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    Request request = chain.request();
                    sessionTags.add(request.tag(SessionBoundRequest.class));
                    return chain.proceed(request);
                })
                .build();
        port = new FakePort();
        channel = new GroupCallChannel(http, CONVERSATION, 7L, true, server.url("/"),
                command -> command.run(), videoChanges::add);
        channel.connect(port, () -> readyRequests++, () -> closeRequests++);
    }

    @After
    public void tearDown() throws Exception {
        channel.close();
        if (!serverShutDown) server.shutdown();
    }

    @Test
    public void failedJoin500CanBeRetriedAndKeepsChannelOpen() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500).setBody("{}"));
        server.enqueue(new MockResponse().setBody(joinBody()));

        sendJoin(1);
        Map<String, Object> first = awaitReply(1);
        assertEquals(500, number(first.get("status")));
        assertNull(first.get("result"));
        assertEquals(GroupCallChannel.JoinState.FAILED, channel.joinState());
        assertNull(channel.roomSession());
        RecordedRequest firstRequest = takeRequest();
        assertEquals("POST", firstRequest.getMethod());
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                firstRequest.getPath());
        assertEquals(Boolean.TRUE, MAP.fromJson(firstRequest.getBody().readUtf8()).get("video"));

        sendJoin(2);
        Map<String, Object> second = awaitReply(2);
        assertEquals(200, number(second.get("status")));
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) second.get("result");
        assertEquals(SESSION, result.get("sessionId"));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(SESSION, channel.roomSession());
        RecordedRequest retry = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                retry.getPath());
        assertEquals(0, closeRequests);

        server.enqueue(new MockResponse().setResponseCode(204));
        channel.close();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                takeRequest().getPath());
    }

    @Test
    public void rateLimitedJoin429CanBeRetried() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(429)
                .setBody("{\"error\":{\"code\":\"RATE_LIMITED\"}}"));
        server.enqueue(new MockResponse().setBody(joinBody()));

        sendJoin(1);
        Map<String, Object> first = awaitReply(1);
        assertEquals(429, number(first.get("status")));
        assertNull(first.get("result"));
        assertEquals(GroupCallChannel.JoinState.FAILED, channel.joinState());
        assertNotNull(takeRequest());

        sendJoin(2);
        Map<String, Object> second = awaitReply(2);
        assertEquals(200, number(second.get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(SESSION, channel.roomSession());
        assertNotNull(takeRequest());
        assertEquals(0, closeRequests);

        server.enqueue(new MockResponse().setResponseCode(204));
        channel.close();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                takeRequest().getPath());
    }

    @Test
    public void join200WithoutSessionIdIsRejectedAndRetryable() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"peers\":[]}"));
        server.enqueue(new MockResponse().setBody("{\"sessionId\":\"  \"}"));
        server.enqueue(new MockResponse().setBody(joinBody()));

        sendJoin(1);
        Map<String, Object> missing = awaitReply(1);
        assertEquals(GroupCallChannel.STATUS_INVALID_RESPONSE, number(missing.get("status")));
        assertNull(missing.get("result"));
        assertEquals(GroupCallChannel.JoinState.FAILED, channel.joinState());
        assertNull(channel.roomSession());
        assertNotNull(takeRequest());

        sendJoin(2);
        Map<String, Object> blank = awaitReply(2);
        assertEquals(GroupCallChannel.STATUS_INVALID_RESPONSE, number(blank.get("status")));
        assertEquals(GroupCallChannel.JoinState.FAILED, channel.joinState());
        assertNotNull(takeRequest());

        sendJoin(3);
        Map<String, Object> ok = awaitReply(3);
        assertEquals(200, number(ok.get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertNotNull(takeRequest());

        server.enqueue(new MockResponse().setResponseCode(204));
        channel.close();
        assertNotNull(takeRequest());
    }

    @Test
    public void malformedJoin200JsonIsRejectedAndRetryable() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("not-json"));
        server.enqueue(new MockResponse().setBody(joinBody()));

        sendJoin(1);
        Map<String, Object> bad = awaitReply(1);
        assertTrue(number(bad.get("status")) < 200 || number(bad.get("status")) >= 300);
        assertEquals(GroupCallChannel.JoinState.FAILED, channel.joinState());
        assertNotNull(takeRequest());

        sendJoin(2);
        Map<String, Object> ok = awaitReply(2);
        assertEquals(200, number(ok.get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertNotNull(takeRequest());

        server.enqueue(new MockResponse().setResponseCode(204));
        channel.close();
        assertNotNull(takeRequest());
    }

    @Test
    public void duplicateJoinWhileJoinedIsRejectedWithoutClosingRoom() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));
        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        sendJoin(2);
        Map<String, Object> duplicate = awaitReply(2);
        assertEquals(409, number(duplicate.get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(1, server.getRequestCount());
        assertEquals(0, closeRequests);

        channel.close();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                takeRequest().getPath());
        assertEquals(2, server.getRequestCount());
    }

    @Test
    public void leaveSendsSessionOnceAndClearsState() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));
        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        port.receive("{\"id\":2,\"operation\":\"leave\",\"body\":{\"sessionId\":\"" + SESSION + "\"}}");
        Map<String, Object> reply = awaitReply(2);
        assertEquals(204, number(reply.get("status")));
        assertEquals(GroupCallChannel.JoinState.IDLE, channel.joinState());
        assertNull(channel.roomSession());
        RecordedRequest leave = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave", leave.getPath());
        assertEquals(SESSION, MAP.fromJson(leave.getBody().readUtf8()).get("sessionId"));

        channel.close();
        assertFalse(port.posted.isEmpty());
        assertTrue(port.closed);
        assertEquals(2, server.getRequestCount());
    }

    @Test
    public void leaveBeforeJoinIsBenignNoOpWithoutHttpOrClose() throws Exception {
        port.receive("{\"id\":1,\"operation\":\"leave\",\"body\":{\"sessionId\":\"" + SESSION + "\"}}");
        Map<String, Object> reply = awaitReply(1);
        assertEquals(204, number(reply.get("status")));
        assertNull(reply.get("result"));
        assertEquals(0, closeRequests);
        assertFalse(port.closed);
        assertEquals(GroupCallChannel.JoinState.IDLE, channel.joinState());
        assertNull(channel.roomSession());
        assertEquals(0, server.getRequestCount());

        channel.close();
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void leaveWithMismatchedSessionDoesNotSendLeave() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        port.receive("{\"id\":2,\"operation\":\"leave\",\"body\":{\"sessionId\":\"other-session\"}}");
        assertEquals(1, closeRequests);
        assertEquals(1, server.getRequestCount());
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());

        server.enqueue(new MockResponse().setResponseCode(204));
        channel.close();
        RecordedRequest leave = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave", leave.getPath());
        assertEquals(SESSION, MAP.fromJson(leave.getBody().readUtf8()).get("sessionId"));
    }

    @Test
    public void pollAndSignalCarrySessionAndNormalizedFields() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setBody("{\"peers\":[],\"signals\":[]}"));
        server.enqueue(new MockResponse().setResponseCode(204));
        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        port.receive("{\"id\":2,\"operation\":\"poll\",\"body\":{\"sessionId\":\"" + SESSION
                + "\",\"after\":7}}");
        Map<String, Object> pollReply = awaitReply(2);
        assertEquals(200, number(pollReply.get("status")));
        RecordedRequest poll = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/poll", poll.getPath());
        Map<String, Object> pollBody = MAP.fromJson(poll.getBody().readUtf8());
        assertEquals(SESSION, pollBody.get("sessionId"));
        assertEquals(7L, ((Number) pollBody.get("after")).longValue());

        String payload = "{\"candidate\":{\"candidate\":\"candidate:1 1 udp 1 127.0.0.1 9 typ host\"}}";
        port.receive("{\"id\":3,\"operation\":\"signal\",\"body\":{\"sessionId\":\"" + SESSION
                + "\",\"to\":\"" + PEER + "\",\"payload\":\"" + payload.replace("\"", "\\\"")
                + "\"}}");
        Map<String, Object> signalReply = awaitReply(3);
        assertEquals(204, number(signalReply.get("status")));
        RecordedRequest signal = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/signal",
                signal.getPath());
        Map<String, Object> signalBody = MAP.fromJson(signal.getBody().readUtf8());
        assertEquals(SESSION, signalBody.get("sessionId"));
        assertEquals(PEER.toString(), signalBody.get("to"));
        assertEquals(payload, signalBody.get("payload"));

        server.enqueue(new MockResponse().setResponseCode(204));
        channel.close();
        assertNotNull(takeRequest());
    }

    @Test
    public void signalWithInvalidRecipientIsRejected() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        port.receive("{\"id\":2,\"operation\":\"signal\",\"body\":{\"sessionId\":\"" + SESSION
                + "\",\"to\":\"not-a-uuid\",\"payload\":\"{}\"}}");
        assertEquals(1, closeRequests);
        assertEquals(1, server.getRequestCount());

        server.enqueue(new MockResponse().setResponseCode(204));
        channel.close();
        assertNotNull(takeRequest());
    }

    @Test
    public void oversizedMessageIsRejected() throws Exception {
        StringBuilder huge = new StringBuilder("{\"id\":1,\"operation\":\"poll\",\"body\":{\"x\":\"");
        while (huge.length() < 150_010) huge.append('a');
        huge.append("\"}}");
        port.receive(huge.toString());
        assertEquals(1, closeRequests);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void closedChannelLeavesLateJoinSessionAndDropsReply() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()).setBodyDelay(200, TimeUnit.MILLISECONDS));
        server.enqueue(new MockResponse().setResponseCode(204));
        sendJoin(1);
        channel.close();
        assertTrue(port.closed);

        RecordedRequest join = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join", join.getPath());
        RecordedRequest leave = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave", leave.getPath());
        assertEquals(SESSION, MAP.fromJson(leave.getBody().readUtf8()).get("sessionId"));
        assertTrue("closed channel must not post a late join reply", port.posted.isEmpty());
        channel.close();
        assertEquals(2, server.getRequestCount());
    }

    @Test
    public void readyAndClosePortMessagesRouteToCallbacks() {
        port.receive("ready");
        assertEquals(1, readyRequests);
        port.receive("close");
        assertEquals(1, closeRequests);
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void activeGetWithoutBodyReturnsNormalizedSnapshotAndSessionTag() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"participants\":3,\"video\":true,\"extra\":\"ignored\"}"));
        server.enqueue(new MockResponse().setResponseCode(204));
        sendJoin(1);
        awaitReply(1);
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                takeRequest().getPath());

        port.receive("{\"id\":2,\"operation\":\"active\"}");
        Map<String, Object> reply = awaitReply(2);
        assertEquals(2, number(reply.get("id")));
        assertEquals(200, number(reply.get("status")));
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) reply.get("result");
        assertEquals(Boolean.TRUE, result.get("active"));
        assertEquals(3, number(result.get("participants")));
        assertEquals(Boolean.TRUE, result.get("video"));
        assertEquals(3, result.size());
        assertFalse(result.containsKey("extra"));

        RecordedRequest active = takeRequest();
        assertEquals("GET", active.getMethod());
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/active",
                active.getPath());
        assertEquals(0, active.getBodySize());
        assertNull(active.getHeader("Content-Type"));
        assertEquals(new SessionBoundRequest(7L), sessionTags.get(sessionTags.size() - 1));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(SESSION, channel.roomSession());
        assertEquals(0, closeRequests);
        assertEquals("active probe must not send leave", 2, server.getRequestCount());

        channel.close();
        RecordedRequest leave = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                leave.getPath());
        assertEquals(SESSION, MAP.fromJson(leave.getBody().readUtf8()).get("sessionId"));
    }

    @Test
    public void activeBeforeJoinIsRejectedWithoutHttpOrReply() {
        port.receive("{\"id\":1,\"operation\":\"active\"}");
        assertEquals(1, closeRequests);
        assertEquals(0, server.getRequestCount());
        assertTrue("unjoined active probe must not post a bridge reply", port.posted.isEmpty());
        assertEquals(GroupCallChannel.JoinState.IDLE, channel.joinState());
        assertNull(channel.roomSession());
    }

    @Test
    public void activeAfterLeaveAndWithMismatchedSessionClaimIsRejected() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));
        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        port.receive("{\"id\":2,\"operation\":\"active\",\"body\":{\"sessionId\":\"other\"}}");
        assertEquals(1, closeRequests);
        assertEquals(1, server.getRequestCount());
        channel.close();
        // Drain the close() leave before the fresh channel shares this MockWebServer,
        // so its queued response cannot be consumed by the new channel's join.
        RecordedRequest closeLeave = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                closeLeave.getPath());

        // A fresh channel: leave clears the joined session, so a later probe is rejected.
        closeRequests = 0;
        port = new FakePort();
        channel = new GroupCallChannel(http, CONVERSATION, 7L, true, server.url("/"),
                command -> command.run());
        channel.connect(port, () -> readyRequests++, () -> closeRequests++);
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));
        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());
        port.receive("{\"id\":2,\"operation\":\"leave\",\"body\":{\"sessionId\":\"" + SESSION + "\"}}");
        awaitReply(2);
        assertNotNull(takeRequest());
        assertEquals(GroupCallChannel.JoinState.IDLE, channel.joinState());

        port.receive("{\"id\":3,\"operation\":\"active\"}");
        assertEquals(1, closeRequests);
        assertEquals(4, server.getRequestCount());
        assertEquals(2, port.posted.size());
    }

    @Test
    public void activeMalformedOrOversized2xxReplies502AndKeepsRoom() throws Exception {
        StringBuilder huge = new StringBuilder(
                "{\"active\":true,\"participants\":1,\"video\":false,\"pad\":\"");
        while (huge.length() <= 16_400) huge.append('a');
        huge.append("\"}");
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("not-json"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("[]"));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":\"yes\",\"participants\":1,\"video\":false}"));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"participants\":-1,\"video\":false}"));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"participants\":1.5,\"video\":false}"));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"video\":false}"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody(""));
        server.enqueue(new MockResponse().setBody(huge.toString()));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":false,\"participants\":0,\"video\":false}"));
        server.enqueue(new MockResponse().setResponseCode(204));

        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        int id = 2;
        int expectedReplies = 2;
        for (String label : new String[]{"non-json", "array", "active-string", "negative",
                "fractional", "missing-fields", "empty", "oversized"}) {
            port.receive("{\"id\":" + id + ",\"operation\":\"active\"}");
            Map<String, Object> reply = awaitReply(expectedReplies);
            assertEquals(label, GroupCallChannel.STATUS_INVALID_RESPONSE, number(reply.get("status")));
            assertNull(label, reply.get("result"));
            assertEquals(label, id, number(reply.get("id")));
            RecordedRequest request = takeRequest();
            assertEquals(label, "GET", request.getMethod());
            assertEquals(label, "/api/v1/conversations/" + CONVERSATION + "/group-call/active",
                    request.getPath());
            id++;
            expectedReplies++;
        }
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(SESSION, channel.roomSession());
        assertEquals(0, closeRequests);

        port.receive("{\"id\":" + id + ",\"operation\":\"active\"}");
        Map<String, Object> ok = awaitReply(expectedReplies);
        assertEquals(200, number(ok.get("status")));
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) ok.get("result");
        assertEquals(Boolean.FALSE, result.get("active"));
        assertEquals(0, number(result.get("participants")));
        assertEquals(Boolean.FALSE, result.get("video"));
        assertNotNull(takeRequest());

        channel.close();
        assertNotNull(takeRequest());
    }

    @Test
    public void activeForwardsHttpErrorStatusWithoutClosing() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(403)
                .setBody("{\"error\":{\"code\":\"NOT_MEMBER\"}}"));
        server.enqueue(new MockResponse().setResponseCode(429).setBody("rate limited"));
        server.enqueue(new MockResponse().setResponseCode(204));

        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        port.receive("{\"id\":2,\"operation\":\"active\"}");
        Map<String, Object> forbidden = awaitReply(2);
        assertEquals(403, number(forbidden.get("status")));
        @SuppressWarnings("unchecked")
        Map<String, Object> error = (Map<String, Object>) forbidden.get("result");
        assertEquals("NOT_MEMBER", ((Map<?, ?>) error.get("error")).get("code"));
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/active",
                takeRequest().getPath());

        port.receive("{\"id\":3,\"operation\":\"active\"}");
        Map<String, Object> limited = awaitReply(3);
        assertEquals(429, number(limited.get("status")));
        assertNull(limited.get("result"));
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/active",
                takeRequest().getPath());
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(SESSION, channel.roomSession());
        assertEquals(0, closeRequests);

        channel.close();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                takeRequest().getPath());
    }

    @Test
    public void activeNetworkFailureRepliesZeroWithoutClosing() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());
        server.shutdown();
        serverShutDown = true;

        port.receive("{\"id\":2,\"operation\":\"active\"}");
        Map<String, Object> offline = awaitReply(2);
        assertEquals(0, number(offline.get("status")));
        assertNull(offline.get("result"));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(SESSION, channel.roomSession());
        assertEquals(0, closeRequests);
    }

    @Test
    public void activeArmsSingleLeaseRecoveryRejoinWithoutLeave() throws Exception {
        String renewed = "bbbbbbbb-cccc-dddd-eeee-ffffffffffff";
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(404)
                .setBody("{\"error\":{\"code\":\"NOT_FOUND\"}}"));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"participants\":2,\"video\":true}"));
        server.enqueue(new MockResponse().setBody(
                "{\"sessionId\":\"" + renewed + "\",\"peers\":[],\"iceServers\":[]}"));
        server.enqueue(new MockResponse().setResponseCode(204));
        server.enqueue(new MockResponse().setResponseCode(204));

        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        port.receive("{\"id\":2,\"operation\":\"poll\",\"body\":{\"sessionId\":\"" + SESSION
                + "\",\"after\":11}}");
        Map<String, Object> pollReply = awaitReply(2);
        assertEquals(404, number(pollReply.get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/poll",
                takeRequest().getPath());

        port.receive("{\"id\":3,\"operation\":\"active\"}");
        Map<String, Object> activeReply = awaitReply(3);
        assertEquals(200, number(activeReply.get("status")));
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/active",
                takeRequest().getPath());

        sendJoin(4);
        Map<String, Object> rejoined = awaitReply(4);
        assertEquals(200, number(rejoined.get("status")));
        @SuppressWarnings("unchecked")
        Map<String, Object> joinResult = (Map<String, Object>) rejoined.get("result");
        assertEquals(renewed, joinResult.get("sessionId"));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(renewed, channel.roomSession());
        RecordedRequest secondJoin = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                secondJoin.getPath());
        assertEquals(Boolean.TRUE, MAP.fromJson(secondJoin.getBody().readUtf8()).get("video"));
        assertEquals("lease recovery must not send leave for the lost session",
                4, server.getRequestCount());
        assertEquals(0, closeRequests);

        sendJoin(5);
        Map<String, Object> duplicate = awaitReply(5);
        assertEquals(409, number(duplicate.get("status")));
        assertEquals(4, server.getRequestCount());
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());

        channel.close();
        RecordedRequest leave = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                leave.getPath());
        assertEquals(renewed, MAP.fromJson(leave.getBody().readUtf8()).get("sessionId"));
    }

    @Test
    public void failedRecoveryJoinClearsStaleSessionIgnoresStaleLeaveAndRetries() throws Exception {
        String renewed = "cccccccc-dddd-eeee-ffff-000000000000";
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"participants\":1,\"video\":true}"));
        server.enqueue(new MockResponse().setResponseCode(500)
                .setBody("{\"error\":{\"code\":\"INTERNAL\"}}"));
        server.enqueue(new MockResponse().setBody(
                "{\"sessionId\":\"" + renewed + "\",\"peers\":[],\"iceServers\":[]}"));
        server.enqueue(new MockResponse().setResponseCode(204));

        sendJoin(1);
        awaitReply(1);
        assertNotNull(takeRequest());

        port.receive("{\"id\":2,\"operation\":\"active\"}");
        assertEquals(200, number(awaitReply(2).get("status")));
        assertNotNull(takeRequest());

        sendJoin(3);
        Map<String, Object> failed = awaitReply(3);
        assertEquals(500, number(failed.get("status")));
        assertNull(failed.get("result"));
        assertEquals(GroupCallChannel.JoinState.FAILED, channel.joinState());
        assertNull(channel.roomSession());
        assertEquals(3, server.getRequestCount());
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                takeRequest().getPath());
        assertEquals(0, closeRequests);

        // A late cleanup leave carrying the replaced/lost session is acknowledged
        // without HTTP, state change, or closing the activity as a protocol error.
        port.receive("{\"id\":4,\"operation\":\"leave\",\"body\":{\"sessionId\":\"" + SESSION + "\"}}");
        Map<String, Object> staleLeave = awaitReply(4);
        assertEquals(204, number(staleLeave.get("status")));
        assertNull(staleLeave.get("result"));
        assertEquals(0, closeRequests);
        assertFalse(port.closed);
        assertEquals(3, server.getRequestCount());
        assertEquals(GroupCallChannel.JoinState.FAILED, channel.joinState());
        assertNull(channel.roomSession());

        // FAILED remains retryable: the next join is sent and installs the new session.
        sendJoin(5);
        Map<String, Object> retry = awaitReply(5);
        assertEquals(200, number(retry.get("status")));
        @SuppressWarnings("unchecked")
        Map<String, Object> retryResult = (Map<String, Object>) retry.get("result");
        assertEquals(renewed, retryResult.get("sessionId"));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(renewed, channel.roomSession());
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                takeRequest().getPath());
        assertEquals(4, server.getRequestCount());

        channel.close();
        RecordedRequest leave = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                leave.getPath());
        assertEquals(renewed, MAP.fromJson(leave.getBody().readUtf8()).get("sessionId"));
        assertEquals(5, server.getRequestCount());
    }

    @Test
    public void joinVideoFalseOverridesNativeVideoTrue() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));

        port.receive("{\"id\":1,\"operation\":\"join\",\"body\":{\"video\":false}}");
        Map<String, Object> reply = awaitReply(1);
        assertEquals(200, number(reply.get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        RecordedRequest join = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                join.getPath());
        assertEquals(Boolean.FALSE, MAP.fromJson(join.getBody().readUtf8()).get("video"));

        channel.close();
        assertNotNull(takeRequest());
        assertEquals(0, closeRequests);
    }

    @Test
    public void recoveryJoinHonorsIncomingVideoFalse() throws Exception {
        String renewed = "dddddddd-eeee-ffff-0000-111111111111";
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"participants\":2,\"video\":true}"));
        server.enqueue(new MockResponse().setBody(
                "{\"sessionId\":\"" + renewed + "\",\"peers\":[],\"iceServers\":[]}"));
        server.enqueue(new MockResponse().setResponseCode(204));

        sendJoin(1);
        awaitReply(1);
        RecordedRequest first = takeRequest();
        assertEquals(Boolean.TRUE, MAP.fromJson(first.getBody().readUtf8()).get("video"));

        port.receive("{\"id\":2,\"operation\":\"active\"}");
        assertEquals(200, number(awaitReply(2).get("status")));
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/active",
                takeRequest().getPath());

        port.receive("{\"id\":3,\"operation\":\"join\",\"body\":{\"video\":false}}");
        Map<String, Object> rejoined = awaitReply(3);
        assertEquals(200, number(rejoined.get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertEquals(renewed, channel.roomSession());
        RecordedRequest recovery = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                recovery.getPath());
        assertEquals(Boolean.FALSE, MAP.fromJson(recovery.getBody().readUtf8()).get("video"));
        assertEquals(0, closeRequests);

        channel.close();
        RecordedRequest leave = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                leave.getPath());
        assertEquals(renewed, MAP.fromJson(leave.getBody().readUtf8()).get("sessionId"));
    }

    @Test
    public void joinVideoTrueOverridesAudioOnlyChannel() throws Exception {
        channel.close();
        closeRequests = 0;
        port = new FakePort();
        channel = new GroupCallChannel(http, CONVERSATION, 7L, false, server.url("/"),
                command -> command.run());
        channel.connect(port, () -> readyRequests++, () -> closeRequests++);
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));

        port.receive("{\"id\":1,\"operation\":\"join\",\"body\":{\"video\":true}}");
        Map<String, Object> reply = awaitReply(1);
        assertEquals(200, number(reply.get("status")));
        RecordedRequest join = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                join.getPath());
        assertEquals(Boolean.TRUE, MAP.fromJson(join.getBody().readUtf8()).get("video"));

        channel.close();
        assertNotNull(takeRequest());
        assertEquals(0, closeRequests);
    }

    @Test
    public void joinWithoutVideoKeepsConstructorDefault() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));

        port.receive("{\"id\":1,\"operation\":\"join\",\"body\":{}}");
        Map<String, Object> reply = awaitReply(1);
        assertEquals(200, number(reply.get("status")));
        RecordedRequest missing = takeRequest();
        assertEquals(Boolean.TRUE, MAP.fromJson(missing.getBody().readUtf8()).get("video"));
        channel.close();
        assertNotNull(takeRequest());

        closeRequests = 0;
        port = new FakePort();
        channel = new GroupCallChannel(http, CONVERSATION, 7L, false, server.url("/"),
                command -> command.run());
        channel.connect(port, () -> readyRequests++, () -> closeRequests++);
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));

        port.receive("{\"id\":1,\"operation\":\"join\",\"body\":{\"video\":null}}");
        Map<String, Object> nullReply = awaitReply(1);
        assertEquals(200, number(nullReply.get("status")));
        RecordedRequest nullVideo = takeRequest();
        assertEquals(Boolean.FALSE, MAP.fromJson(nullVideo.getBody().readUtf8()).get("video"));
        channel.close();
        assertNotNull(takeRequest());
        assertEquals(0, closeRequests);
    }

    @Test
    public void joinWithNonBooleanVideoIsRejectedAsProtocolError() throws Exception {
        port.receive("{\"id\":1,\"operation\":\"join\",\"body\":{\"video\":\"false\"}}");
        port.receive("{\"id\":2,\"operation\":\"join\",\"body\":{\"video\":0}}");
        port.receive("{\"id\":3,\"operation\":\"join\",\"body\":{\"video\":[]}}");
        assertEquals(3, closeRequests);
        assertEquals(0, server.getRequestCount());
        assertTrue("rejected join must not post a bridge reply", port.posted.isEmpty());
        assertEquals(GroupCallChannel.JoinState.IDLE, channel.joinState());
        assertNull(channel.roomSession());

        channel.close();
        assertEquals(0, server.getRequestCount());
    }

    @Test
    public void joinVideoFalseNotifiesListenerAndOverridesNativeVideoTrue() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));

        port.receive("{\"id\":1,\"operation\":\"join\",\"body\":{\"video\":false}}");
        Map<String, Object> reply = awaitReply(1);
        assertEquals(200, number(reply.get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertFalse(channel.effectiveVideo());
        assertEquals(List.of(false), videoChanges);
        RecordedRequest join = takeRequest();
        assertEquals(Boolean.FALSE, MAP.fromJson(join.getBody().readUtf8()).get("video"));

        channel.close();
        assertNotNull(takeRequest());
        assertEquals(List.of(false), videoChanges);
    }

    @Test
    public void joinVideoMatchingNativeDefaultDoesNotNotifyListener() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));

        sendJoin(1);
        assertEquals(200, number(awaitReply(1).get("status")));
        assertTrue(channel.effectiveVideo());
        assertTrue(videoChanges.isEmpty());
        assertNotNull(takeRequest());

        channel.close();
        assertNotNull(takeRequest());
        assertTrue(videoChanges.isEmpty());
    }

    @Test
    public void joinVideoTrueOnAudioOnlyChannelNotifiesListener() throws Exception {
        channel.close();
        closeRequests = 0;
        port = new FakePort();
        channel = new GroupCallChannel(http, CONVERSATION, 7L, false, server.url("/"),
                command -> command.run(), videoChanges::add);
        channel.connect(port, () -> readyRequests++, () -> closeRequests++);
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));

        port.receive("{\"id\":1,\"operation\":\"join\",\"body\":{\"video\":true}}");
        assertEquals(200, number(awaitReply(1).get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertTrue(channel.effectiveVideo());
        assertEquals(List.of(true), videoChanges);
        RecordedRequest join = takeRequest();
        assertEquals(Boolean.TRUE, MAP.fromJson(join.getBody().readUtf8()).get("video"));

        channel.close();
        assertNotNull(takeRequest());
    }

    @Test
    public void recoveryJoinAfterVoiceFallbackNotifiesOnceAndKeepsAudio() throws Exception {
        String renewed = "eeeeeeee-ffff-0000-1111-222222222222";
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"participants\":2,\"video\":true}"));
        server.enqueue(new MockResponse().setBody(
                "{\"sessionId\":\"" + renewed + "\",\"peers\":[],\"iceServers\":[]}"));
        server.enqueue(new MockResponse().setBody(
                "{\"active\":true,\"participants\":2,\"video\":true}"));
        server.enqueue(new MockResponse().setBody(
                "{\"sessionId\":\"" + renewed + "\",\"peers\":[],\"iceServers\":[]}"));
        server.enqueue(new MockResponse().setResponseCode(204));

        port.receive("{\"id\":1,\"operation\":\"join\",\"body\":{\"video\":false}}");
        assertEquals(200, number(awaitReply(1).get("status")));
        assertEquals(Boolean.FALSE, MAP.fromJson(takeRequest().getBody().readUtf8()).get("video"));
        assertFalse(channel.effectiveVideo());
        assertEquals(List.of(false), videoChanges);

        port.receive("{\"id\":2,\"operation\":\"active\"}");
        assertEquals(200, number(awaitReply(2).get("status")));
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/active",
                takeRequest().getPath());

        port.receive("{\"id\":3,\"operation\":\"join\",\"body\":{\"video\":false}}");
        assertEquals(200, number(awaitReply(3).get("status")));
        RecordedRequest recovery = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                recovery.getPath());
        assertEquals(Boolean.FALSE, MAP.fromJson(recovery.getBody().readUtf8()).get("video"));
        assertEquals("unchanged effective video must not notify again",
                List.of(false), videoChanges);
        assertEquals(renewed, channel.roomSession());

        port.receive("{\"id\":4,\"operation\":\"active\"}");
        assertEquals(200, number(awaitReply(4).get("status")));
        takeRequest();
        port.receive("{\"id\":5,\"operation\":\"join\",\"body\":{}}");
        assertEquals(200, number(awaitReply(5).get("status")));
        RecordedRequest omitted = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/join",
                omitted.getPath());
        assertEquals("missing video keeps the current effective voice flag",
                Boolean.FALSE, MAP.fromJson(omitted.getBody().readUtf8()).get("video"));
        assertEquals(List.of(false), videoChanges);
        assertFalse(channel.effectiveVideo());

        channel.close();
        RecordedRequest leave = takeRequest();
        assertEquals("/api/v1/conversations/" + CONVERSATION + "/group-call/leave",
                leave.getPath());
        assertEquals(renewed, MAP.fromJson(leave.getBody().readUtf8()).get("sessionId"));
        assertEquals(0, closeRequests);
    }

    @Test
    public void duplicateJoinRejectionDoesNotChangeEffectiveVideoOrNotify() throws Exception {
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));

        sendJoin(1);
        assertEquals(200, number(awaitReply(1).get("status")));
        takeRequest();

        port.receive("{\"id\":2,\"operation\":\"join\",\"body\":{\"video\":false}}");
        Map<String, Object> duplicate = awaitReply(2);
        assertEquals(409, number(duplicate.get("status")));
        assertTrue(channel.effectiveVideo());
        assertTrue(videoChanges.isEmpty());
        assertEquals(1, server.getRequestCount());

        channel.close();
        assertNotNull(takeRequest());
    }

    @Test
    public void listenerFailureDoesNotBreakJoinOrCloseChannel() throws Exception {
        channel.close();
        closeRequests = 0;
        port = new FakePort();
        GroupCallChannel.VideoListener failing = changed -> {
            throw new IllegalStateException("listener failure");
        };
        channel = new GroupCallChannel(http, CONVERSATION, 7L, true, server.url("/"),
                command -> command.run(), failing);
        channel.connect(port, () -> readyRequests++, () -> closeRequests++);
        server.enqueue(new MockResponse().setBody(joinBody()));
        server.enqueue(new MockResponse().setResponseCode(204));

        port.receive("{\"id\":1,\"operation\":\"join\",\"body\":{\"video\":false}}");
        Map<String, Object> reply = awaitReply(1);
        assertEquals(200, number(reply.get("status")));
        assertEquals(GroupCallChannel.JoinState.JOINED, channel.joinState());
        assertFalse(channel.effectiveVideo());
        assertEquals(0, closeRequests);
        assertEquals(Boolean.FALSE, MAP.fromJson(takeRequest().getBody().readUtf8()).get("video"));

        channel.close();
        assertNotNull(takeRequest());
        assertEquals(0, closeRequests);
    }

    private void sendJoin(int id) {
        port.receive("{\"id\":" + id + ",\"operation\":\"join\",\"body\":{\"video\":true}}");
    }

    private static String joinBody() {
        return "{\"sessionId\":\"" + SESSION + "\",\"peers\":[],\"iceServers\":[]}";
    }

    private static int number(Object value) {
        return ((Number) value).intValue();
    }

    private RecordedRequest takeRequest() throws InterruptedException {
        // CI runners can delay MockWebServer/OkHttp callbacks under heavy load.
        RecordedRequest request = server.takeRequest(15, TimeUnit.SECONDS);
        assertNotNull("expected an HTTP request", request);
        return request;
    }

    private Map<String, Object> awaitReply(int count) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000L;
        while (port.posted.size() < count && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
        assertTrue("expected " + count + " replies, got " + port.posted, port.posted.size() >= count);
        return MAP.fromJson(port.posted.get(count - 1));
    }

    private static final class FakePort implements GroupCallChannel.Port {
        private final List<String> posted = new CopyOnWriteArrayList<>();
        private GroupCallChannel.MessageHandler handler;
        private volatile boolean closed;

        @Override public void setMessageHandler(GroupCallChannel.MessageHandler handler) {
            this.handler = handler;
        }

        @Override public void postMessage(String data) {
            posted.add(data);
        }

        @Override public void close() {
            closed = true;
        }

        void receive(String data) {
            handler.onMessage(data);
        }
    }
}
