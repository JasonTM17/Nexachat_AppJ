package com.nexachat.location;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.testutil.TestWaits;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.converter.JacksonJsonMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.messaging.simp.user.SimpUserRegistry;
import org.springframework.scheduling.concurrent.ConcurrentTaskScheduler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
/**
 * Real-stack proof of the live-location delivery contract that unit tests can
 * only assert against mocks: frames fan out to conversation members over STOMP,
 * a block edge in either direction hides the sharer's position even inside a
 * shared group, a non-member subscribed to the topic receives nothing, an update
 * inside the minimum interval is refused without leaking a frame, stop
 * broadcasts a terminal frame, and nothing is persisted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("it")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class LiveLocationFlowIT {

    private static final String WS_URL_PATTERN = "ws://localhost:%d/ws";
    private static final long WS_TIMEOUT_SECONDS = 10;
    /** How long a "must not arrive" assertion waits before it is believed. */
    private static final long NEGATIVE_POLL_MS = 900;
    /** Must outlast nexachat.location-live.update-min-interval-ms in application-it.yml. */
    private static final long THROTTLE_WAIT_MS = 1500;
    private static final double HOME_LAT = 21.0285;
    private static final double HOME_LON = 105.8542;

    @DynamicPropertySource
    public static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "2");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : value;
    }

    @LocalServerPort
    private int port;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private SimpUserRegistry simpUserRegistry;

    private record TestUser(UUID id, String accessToken) {
    }

    private TestUser sharer;
    private TestUser peer;
    private TestUser filler;
    private TestUser blocker;
    private TestUser outsider;

    private final List<WebSocketStompClient> stompClients = new ArrayList<>();
    private final ScheduledExecutorService stompTaskScheduler =
            Executors.newSingleThreadScheduledExecutor();

    @BeforeAll
    public void registerUsers() throws Exception {
        ItPhoneRanges.clean(jdbcTemplate, LiveLocationFlowIT.class);
        sharer = registerUser("Live Sharer");
        peer = registerUser("Live Peer");
        // A group needs at least two members besides its creator.
        filler = registerUser("Live Filler");
        blocker = registerUser("Live Blocker");
        outsider = registerUser("Live Outsider");
    }

    @AfterAll
    public void closeStompClients() {
        stompClients.forEach(WebSocketStompClient::stop);
        stompTaskScheduler.shutdownNow();
    }

    @Test
    public void liveFramesReachMembersButNotBlockedPeersOrNonMembers() throws Exception {
        UUID group = createGroup(sharer, "Live location fan-out",
                List.of(peer.id(), blocker.id()));
        // The blocker blocks the sharer, so the outbound gate must drop the
        // sharer's position for that member only; a block edge in either
        // direction counts, and the group membership stays untouched.
        postJson("/api/v1/users/" + sharer.id() + "/block", blocker.accessToken(), null)
                .andExpect(status().isNoContent());

        BlockingQueue<JsonNode> peerFrames = subscribe(connect(peer), peer, topic(group));
        BlockingQueue<JsonNode> blockedFrames = subscribe(connect(blocker), blocker, topic(group));
        BlockingQueue<JsonNode> outsiderFrames = subscribeWithoutAwait(connect(outsider), topic(group));

        String sessionId = startSession(group, sharer);

        JsonNode active = awaitEvent(peerFrames, "ACTIVE");
        assertThat(active.path("payload").path("sessionId").asText()).isEqualTo(sessionId);
        assertThat(active.path("payload").path("userId").asText()).isEqualTo(sharer.id().toString());
        assertThat(active.path("payload").path("lat").asDouble()).isEqualTo(HOME_LAT);
        assertThat(active.path("payload").path("lon").asDouble()).isEqualTo(HOME_LON);
        assertThat(active.path("payload").path("expiresAt").asText()).isNotBlank();

        Thread.sleep(NEGATIVE_POLL_MS);
        assertThat(blockedFrames).as("blocked peer receives no live position").isEmpty();
        assertThat(outsiderFrames).as("non-member receives no live position").isEmpty();

        postJson(stopPath(group), sharer.accessToken(), Map.of("sessionId", sessionId))
                .andExpect(status().isOk());
        JsonNode stopped = awaitEvent(peerFrames, "STOPPED");
        assertThat(stopped.path("payload").path("sessionId").asText()).isEqualTo(sessionId);

        Thread.sleep(NEGATIVE_POLL_MS);
        assertThat(blockedFrames).as("the terminal frame is gated too").isEmpty();
        assertThat(outsiderFrames).isEmpty();
    }

    @Test
    public void updateInsideTheMinimumIntervalIsRefusedAndThenDeliversTheNewPosition() throws Exception {
        UUID group = createGroup(sharer, "Live location throttle", List.of(peer.id(), filler.id()));
        BlockingQueue<JsonNode> peerFrames = subscribe(connect(peer), peer, topic(group));
        String sessionId = startSession(group, sharer);
        awaitEvent(peerFrames, "ACTIVE");

        postJson(updatePath(group), sharer.accessToken(),
                Map.of("sessionId", sessionId, "lat", HOME_LAT + 0.01, "lon", HOME_LON + 0.01))
                .andExpect(status().isTooManyRequests());
        Thread.sleep(NEGATIVE_POLL_MS);
        assertThat(peerFrames).as("a refused update broadcasts nothing").isEmpty();

        Thread.sleep(THROTTLE_WAIT_MS);
        postJson(updatePath(group), sharer.accessToken(),
                Map.of("sessionId", sessionId, "lat", HOME_LAT + 0.01, "lon", HOME_LON + 0.01))
                .andExpect(status().isOk());
        JsonNode moved = awaitEvent(peerFrames, "ACTIVE");
        assertThat(moved.path("payload").path("lat").asDouble()).isEqualTo(HOME_LAT + 0.01);
        assertThat(moved.path("payload").path("sessionId").asText()).isEqualTo(sessionId);
    }

    @Test
    public void directStartIsRefusedWhenTheCallerBlockedThePeer() throws Exception {
        // Dedicated pair: the block edge must not leak into the other cases,
        // which assert that frames do reach an unblocked member.
        TestUser caller = registerUser("Live Direct Caller");
        TestUser target = registerUser("Live Direct Target");
        UUID direct = openDirect(caller, target);
        postJson("/api/v1/users/" + target.id() + "/block", caller.accessToken(), null)
                .andExpect(status().isNoContent());

        JsonNode body = errorBody(postJson(startPath(direct), caller.accessToken(),
                Map.of("durationSeconds", 900, "lat", HOME_LAT, "lon", HOME_LON))
                .andExpect(status().isForbidden()));
        assertThat(body.path("error").path("code").asText()).isEqualTo("BLOCKED");
    }

    @Test
    public void unknownConversationAndNonMemberAreRefusedWithoutCreatingASession() throws Exception {
        UUID group = createGroup(sharer, "Live location admission", List.of(peer.id(), filler.id()));

        JsonNode unknown = errorBody(postJson(startPath(UUID.randomUUID()), sharer.accessToken(),
                Map.of("durationSeconds", 900, "lat", HOME_LAT, "lon", HOME_LON))
                .andExpect(status().isNotFound()));
        assertThat(unknown.path("error").path("code").asText()).isEqualTo("CONVERSATION_NOT_FOUND");

        JsonNode notMember = errorBody(postJson(startPath(group), outsider.accessToken(),
                Map.of("durationSeconds", 900, "lat", HOME_LAT, "lon", HOME_LON))
                .andExpect(status().isForbidden()));
        assertThat(notMember.path("error").path("code").asText()).isEqualTo("NOT_MEMBER");

        // A duration outside the allow-list is refused before any session exists.
        assertThat(errorBody(postJson(startPath(group), sharer.accessToken(),
                Map.of("durationSeconds", 1234, "lat", HOME_LAT, "lon", HOME_LON))
                .andExpect(status().isBadRequest()))
                .path("error").path("code").asText()).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    public void liveLocationLeavesNoPersistentTrace() {
        Integer tables = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_schema = 'public' "
                        + "and (table_name like '%live%' or table_name like '%location%')",
                Integer.class);
        assertThat(tables).as("live location is in-memory only").isZero();
    }

    private String startSession(UUID conversationId, TestUser user) throws Exception {
        MvcResult result = postJson(startPath(conversationId), user.accessToken(),
                Map.of("durationSeconds", 900, "lat", HOME_LAT, "lon", HOME_LON))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("sessionId").asText();
    }

    private static String basePath(UUID conversationId) {
        return "/api/v1/conversations/" + conversationId + "/location-live";
    }

    private static String startPath(UUID conversationId) {
        return basePath(conversationId) + "/start";
    }

    private static String updatePath(UUID conversationId) {
        return basePath(conversationId) + "/update";
    }

    private static String stopPath(UUID conversationId) {
        return basePath(conversationId) + "/stop";
    }

    private static String topic(UUID conversationId) {
        return "/topic/conversations." + conversationId;
    }

    private JsonNode errorBody(ResultActions actions) throws Exception {
        return objectMapper.readTree(actions.andReturn().getResponse().getContentAsString());
    }

    private ResultActions postJson(String path, String accessToken, Object body) throws Exception {
        var request = post(path).header("Authorization", "Bearer " + accessToken);
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(body));
        }
        return mockMvc.perform(request);
    }

    private UUID createGroup(TestUser creator, String title, List<UUID> memberIds) throws Exception {
        MvcResult result = postJson("/api/v1/conversations/group", creator.accessToken(),
                Map.of("title", title, "memberIds", memberIds.stream().map(UUID::toString).toList()))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("id").asText());
    }

    private UUID openDirect(TestUser first, TestUser second) throws Exception {
        MvcResult result = postJson("/api/v1/conversations/direct", first.accessToken(),
                Map.of("userId", second.id().toString()))
                .andExpect(status().is2xxSuccessful())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString())
                .path("id").asText());
    }

    private TestUser registerUser(String displayName) throws Exception {
        String phone = ItPhoneRanges.nextPhone(LiveLocationFlowIT.class);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "phone", phone, "password", "secret123", "displayName", displayName))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        return new TestUser(UUID.fromString(body.path("user").path("id").asText()),
                body.path("accessToken").asText());
    }

    private WebSocketStompClient newStompClient() {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new JacksonJsonMessageConverter());
        client.setTaskScheduler(new ConcurrentTaskScheduler(stompTaskScheduler));
        client.setDefaultHeartbeat(new long[]{0, 0});
        stompClients.add(client);
        return client;
    }

    private StompSession connect(TestUser user) throws Exception {
        StompHeaders connectHeaders = new StompHeaders();
        connectHeaders.add("Authorization", "Bearer " + user.accessToken());
        return newStompClient()
                .connectAsync(String.format(WS_URL_PATTERN, port),
                        (WebSocketHttpHeaders) null, connectHeaders, new StompSessionHandlerAdapter() { })
                .get(WS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private BlockingQueue<JsonNode> subscribe(StompSession session, TestUser user, String destination)
            throws Exception {
        String subscriptionId = "live-" + UUID.randomUUID();
        BlockingQueue<JsonNode> frames = subscribe(session, destination, subscriptionId);
        TestWaits.until("subscription " + subscriptionId + " of " + user.id() + " to be registered",
                () -> isSubscribed(user.id(), subscriptionId, destination));
        return frames;
    }

    /** Subscribes without waiting: a non-member's subscription is never admitted. */
    private BlockingQueue<JsonNode> subscribeWithoutAwait(StompSession session, String destination) {
        return subscribe(session, destination, "live-unauthorized-" + UUID.randomUUID());
    }

    private BlockingQueue<JsonNode> subscribe(StompSession session, String destination,
                                              String subscriptionId) {
        BlockingQueue<JsonNode> frames = new LinkedBlockingQueue<>();
        StompHeaders headers = new StompHeaders();
        headers.setId(subscriptionId);
        headers.setDestination(destination);
        session.subscribe(headers, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders frameHeaders) {
                return byte[].class;
            }

            @Override
            public void handleFrame(StompHeaders frameHeaders, Object payload) {
                try {
                    frames.add(objectMapper.readTree(
                            new String((byte[]) payload, StandardCharsets.UTF_8)));
                } catch (java.io.IOException exception) {
                    throw new IllegalStateException("Live frame was not valid JSON", exception);
                }
            }
        });
        return frames;
    }

    private boolean isSubscribed(UUID userId, String subscriptionId, String destination) {
        var registeredUser = simpUserRegistry.getUser(userId.toString());
        return registeredUser != null && registeredUser.getSessions().stream()
                .flatMap(session -> session.getSubscriptions().stream())
                .filter(subscription -> subscriptionId.equals(subscription.getId()))
                .map(subscription -> subscription.getDestination())
                .anyMatch(destination::equals);
    }

    private static JsonNode awaitEvent(BlockingQueue<JsonNode> frames, String expectedStatus)
            throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WS_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            JsonNode frame = frames.poll(100, TimeUnit.MILLISECONDS);
            if (frame != null && "LOCATION_LIVE_UPDATED".equals(frame.path("eventType").asText())
                    && expectedStatus.equals(frame.path("payload").path("status").asText())) {
                return frame;
            }
        }
        throw new AssertionError("Timed out waiting for a LOCATION_LIVE_UPDATED frame with status "
                + expectedStatus);
    }
}
