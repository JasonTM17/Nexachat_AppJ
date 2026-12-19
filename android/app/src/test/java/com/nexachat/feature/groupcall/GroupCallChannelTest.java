package com.nexachat.feature.groupcall;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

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

    private MockWebServer server;
    private OkHttpClient http;
    private FakePort port;
    private GroupCallChannel channel;
    private int closeRequests;
    private int readyRequests;

    @Before
    public void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        http = new OkHttpClient();
        port = new FakePort();
        channel = new GroupCallChannel(http, CONVERSATION, 7L, true, server.url("/"),
                command -> command.run());
        channel.connect(port, () -> readyRequests++, () -> closeRequests++);
    }

    @After
    public void tearDown() throws Exception {
        channel.close();
        server.shutdown();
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
    public void leaveBeforeJoinOrWithWrongSessionIsRejectedWithoutHttp() throws Exception {
        port.receive("{\"id\":1,\"operation\":\"leave\",\"body\":{\"sessionId\":\"" + SESSION + "\"}}");
        assertEquals(1, closeRequests);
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
        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
        assertNotNull("expected an HTTP request", request);
        return request;
    }

    private Map<String, Object> awaitReply(int count) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000L;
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
