package com.nexachat.activity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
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
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * Real STOMP flow: friend-request lifecycle events reach the recipient's
 * {@code /user/queue/activity} subscription as {@code ACTIVITY_CREATED}
 * envelopes and never leak to another user's queue or the sender's own queue
 * for the request event.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class ActivityFlowIT {

    private static final String WS_URL_PATTERN = "ws://localhost:%d/ws";
    private static final long WS_TIMEOUT_SECONDS = 10;

    @DynamicPropertySource
    public static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @LocalServerPort private int port;
    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private SimpUserRegistry simpUserRegistry;

    private record TestUser(UUID id, String displayName, String accessToken) {
    }

    private TestUser sender;
    private TestUser recipient;
    private TestUser bystander;
    private final List<WebSocketStompClient> clients = new ArrayList<>();
    private final List<StompSession> sessions = new ArrayList<>();
    private final ScheduledExecutorService stompTaskScheduler = Executors.newSingleThreadScheduledExecutor();

    @BeforeAll
    public void registerUsers() throws Exception {
        ItPhoneRanges.clean(jdbcTemplate, ActivityFlowIT.class);
        String tag = "ITA" + System.nanoTime();
        sender = registerUser(tag + " Sender");
        recipient = registerUser(tag + " Recipient");
        bystander = registerUser(tag + " Bystander");
    }

    @AfterAll
    public void closeSessions() {
        sessions.forEach(session -> {
            if (session.isConnected()) {
                session.disconnect();
            }
        });
        clients.forEach(WebSocketStompClient::stop);
        stompTaskScheduler.shutdownNow();
    }

    @Test
    public void friendRequestLifecycleDeliversActivityEnvelopeOnlyToItsRecipient() throws Exception {
        String avatarUrl = "/api/v1/files/avatars/" + sender.id() + "/avatar.png";
        jdbcTemplate.update("UPDATE users SET avatar_url = ? WHERE id = ?", avatarUrl, sender.id());

        StompSession recipientSession = connect(recipient);
        StompSession senderSession = connect(sender);
        StompSession bystanderSession = connect(bystander);
        BlockingQueue<String> recipientActivity =
                subscribe(recipientSession, recipient, "/user/queue/activity");
        BlockingQueue<String> senderActivity =
                subscribe(senderSession, sender, "/user/queue/activity");
        BlockingQueue<String> bystanderActivity =
                subscribe(bystanderSession, bystander, "/user/queue/activity");

        Instant beforeRequest = Instant.now().minusSeconds(1);
        mockMvc.perform(post("/api/v1/friends/" + recipient.id() + "/request")
                        .header("Authorization", "Bearer " + sender.accessToken()))
                .andExpect(status().isNoContent());

        JsonNode requestEnvelope = readFrame(recipientActivity);
        assertThat(requestEnvelope.get("eventType").asText()).isEqualTo("ACTIVITY_CREATED");
        assertThat(requestEnvelope.get("conversationId").isNull()).isTrue();
        assertThat(requestEnvelope.get("serverTs").isTextual()).isTrue();
        JsonNode requestPayload = requestEnvelope.get("payload");
        UUID requestRowId = jdbcTemplate.queryForObject("""
                SELECT id FROM activity_notifications
                WHERE recipient_id = ? AND actor_id = ? AND kind = 'FRIEND_REQUEST'
                """, UUID.class, recipient.id(), sender.id());
        assertThat(requestPayload.size()).isEqualTo(7);
        assertThat(requestPayload.get("id").asText()).isEqualTo(requestRowId.toString());
        assertThat(requestPayload.get("kind").asText()).isEqualTo("FRIEND_REQUEST");
        assertThat(requestPayload.get("actorId").asText()).isEqualTo(sender.id().toString());
        assertThat(requestPayload.get("actorName").asText()).isEqualTo(sender.displayName());
        assertThat(requestPayload.get("actorAvatarUrl").asText()).isEqualTo(avatarUrl);
        assertThat(requestPayload.get("targetId").asText()).isEqualTo(sender.id().toString());
        Instant createdAt = Instant.parse(requestPayload.get("createdAt").asText());
        assertThat(createdAt).isAfter(beforeRequest).isBefore(Instant.now().plusSeconds(1));
        assertThat(requestPayload.has("phone")).isFalse();
        assertThat(requestPayload.has("email")).isFalse();
        assertThat(requestPayload.has("snippet")).isFalse();
        assertThat(requestPayload.has("secondaryId")).isFalse();
        assertThat(requestPayload.has("read")).isFalse();
        assertThat(senderActivity.poll(300, TimeUnit.MILLISECONDS)).isNull();
        assertThat(bystanderActivity.poll(300, TimeUnit.MILLISECONDS)).isNull();

        mockMvc.perform(post("/api/v1/friends/" + sender.id() + "/accept")
                        .header("Authorization", "Bearer " + recipient.accessToken()))
                .andExpect(status().isNoContent());

        JsonNode acceptedEnvelope = readFrame(senderActivity);
        assertThat(acceptedEnvelope.get("eventType").asText()).isEqualTo("ACTIVITY_CREATED");
        assertThat(acceptedEnvelope.get("conversationId").isNull()).isTrue();
        JsonNode acceptedPayload = acceptedEnvelope.get("payload");
        UUID acceptedRowId = jdbcTemplate.queryForObject("""
                SELECT id FROM activity_notifications
                WHERE recipient_id = ? AND actor_id = ? AND kind = 'FRIEND_ACCEPTED'
                """, UUID.class, sender.id(), recipient.id());
        assertThat(acceptedPayload.get("id").asText()).isEqualTo(acceptedRowId.toString());
        assertThat(acceptedPayload.get("kind").asText()).isEqualTo("FRIEND_ACCEPTED");
        assertThat(acceptedPayload.get("actorId").asText()).isEqualTo(recipient.id().toString());
        assertThat(acceptedPayload.get("actorName").asText()).isEqualTo(recipient.displayName());
        assertThat(acceptedPayload.has("actorAvatarUrl")).isFalse();
        assertThat(acceptedPayload.get("targetId").asText()).isEqualTo(recipient.id().toString());
        assertThat(Instant.parse(acceptedPayload.get("createdAt").asText())).isNotNull();
        assertThat(recipientActivity.poll(300, TimeUnit.MILLISECONDS)).isNull();
        assertThat(bystanderActivity.poll(300, TimeUnit.MILLISECONDS)).isNull();
    }

    private TestUser registerUser(String displayName) throws Exception {
        String phone = ItPhoneRanges.nextPhone(ActivityFlowIT.class);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "phone", phone, "password", "secret123", "displayName", displayName))))
                .andExpect(status().isCreated()).andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        return new TestUser(UUID.fromString(body.get("user").get("id").asText()), displayName,
                body.get("accessToken").asText());
    }

    private StompSession connect(TestUser user) throws Exception {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new JacksonJsonMessageConverter());
        client.setTaskScheduler(new ConcurrentTaskScheduler(stompTaskScheduler));
        client.setDefaultHeartbeat(new long[]{0, 0});
        clients.add(client);
        StompHeaders headers = new StompHeaders();
        headers.add("Authorization", "Bearer " + user.accessToken());
        StompSession session = client.connectAsync(String.format(WS_URL_PATTERN, port),
                        (WebSocketHttpHeaders) null, headers, new StompSessionHandlerAdapter() { })
                .get(WS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        sessions.add(session);
        return session;
    }

    private BlockingQueue<String> subscribe(StompSession session, TestUser user, String destination)
            throws Exception {
        BlockingQueue<String> frames = new LinkedBlockingQueue<>();
        String subscriptionId = "activity-" + UUID.randomUUID();
        StompHeaders headers = new StompHeaders();
        headers.setId(subscriptionId);
        headers.setDestination(destination);
        session.subscribe(headers, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return byte[].class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                frames.add(new String((byte[]) payload, StandardCharsets.UTF_8));
            }
        });
        await().atMost(Duration.ofSeconds(WS_TIMEOUT_SECONDS)).untilAsserted(() -> {
            assertThat(isSubscribed(user.id(), subscriptionId, destination)).isTrue();
        });
        return frames;
    }

    private boolean isSubscribed(UUID userId, String subscriptionId, String destination) {
        String brokerDestination = destination.startsWith("/user/")
                ? destination.substring("/user".length())
                : destination;
        var registeredUser = simpUserRegistry.getUser(userId.toString());
        return registeredUser != null && registeredUser.getSessions().stream()
                .flatMap(session -> session.getSubscriptions().stream())
                .filter(subscription -> subscriptionId.equals(subscription.getId()))
                .map(subscription -> subscription.getDestination())
                .anyMatch(actual -> actual != null
                        && (actual.equals(destination) || actual.equals(brokerDestination)
                        || actual.startsWith(brokerDestination + "-user")));
    }

    private JsonNode readFrame(BlockingQueue<String> frames) throws Exception {
        String frame = frames.poll(WS_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertThat(frame).isNotNull();
        return objectMapper.readTree(frame);
    }
}
