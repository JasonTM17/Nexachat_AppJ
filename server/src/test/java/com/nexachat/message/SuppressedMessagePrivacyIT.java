package com.nexachat.message;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.testutil.ItPhoneRanges;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.message.event.MessageDeliveredEvent;
import com.nexachat.message.event.MessageReadEvent;
import com.nexachat.message.service.MessageService;
/** V38 regression: suppressed rows must not advance peer-visible seq/receipt bounds. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("it")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@RecordApplicationEvents
public class SuppressedMessagePrivacyIT {

    @DynamicPropertySource
    public static void datasourceProps(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private MessageService messageService;
    @Autowired private ApplicationEvents events;

    private record TestUser(UUID id, String accessToken) {}
    private record MessageFixture(UUID conversationId, long seq, long changeVersion) {}

    private TestUser blocker;
    private TestUser blocked;
    private TestUser other;

    @BeforeAll
    public void registerUsers() throws Exception {
        ItPhoneRanges.clean(jdbcTemplate, SuppressedMessagePrivacyIT.class);
        blocker = registerUser("Privacy Blocker");
        blocked = registerUser("Privacy Blocked");
        other = registerUser("Privacy Other");
    }

    @BeforeEach
    public void resetFixture() {
        jdbcTemplate.update("DELETE FROM conversations WHERE created_by = ?", blocker.id());
        jdbcTemplate.update("DELETE FROM user_blocks WHERE blocker_id = ? OR blocked_id = ?",
                blocker.id(), blocker.id());
    }

    @Test
    public void v1SingleSyncHidesSuppressedMaxSeqButSenderKeepsOwnRow() throws Exception {
        MessageFixture hidden = suppressedFixture();

        JsonNode history = objectMapper.readTree(mockMvc.perform(get(
                        "/api/v1/conversations/{id}/messages", hidden.conversationId())
                        .header("Authorization", bearer(blocker)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(history.path("items")).noneMatch(item -> item.path("seq").asLong() == hidden.seq());

        JsonNode blockerDelta = delta(syncV1(blocker, List.of(hidden.conversationId())), hidden.conversationId());
        assertThat(blockerDelta.path("newMessages").size()).isZero();
        assertThat(blockerDelta.path("maxSeq").asLong()).isZero();

        JsonNode senderDelta = delta(syncV1(blocked, List.of(hidden.conversationId())), hidden.conversationId());
        assertThat(senderDelta.path("maxSeq").asLong()).isEqualTo(hidden.seq());
        assertThat(senderDelta.path("newMessages")).anyMatch(item -> item.path("seq").asLong() == hidden.seq());
    }

    @Test
    public void v1BatchSyncUsesViewerVisibleMaxSeq() throws Exception {
        MessageFixture hidden = suppressedFixture();
        MessageFixture visible = visibleFixture();

        JsonNode response = syncV1(blocker, List.of(hidden.conversationId(), visible.conversationId()));

        assertThat(delta(response, hidden.conversationId()).path("maxSeq").asLong()).isZero();
        assertThat(delta(response, visible.conversationId()).path("maxSeq").asLong())
                .isEqualTo(visible.seq());
    }

    @Test
    public void visibleRowBeforeSuppressedRowKeepsVisibleBound() throws Exception {
        UUID conversationId = openDirect(blocker, blocked);
        send(blocker, conversationId, "visible-before-block");
        MessageFixture visible = latestMessage(conversationId);
        jdbcTemplate.update("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)",
                blocker.id(), blocked.id());
        send(blocked, conversationId, "hidden-after-block");
        MessageFixture hidden = latestMessage(conversationId);
        assertThat(hidden.seq()).isGreaterThan(visible.seq());

        JsonNode delta = delta(syncV1(blocker, List.of(conversationId)), conversationId);
        assertThat(delta.path("maxSeq").asLong()).isEqualTo(visible.seq());
        assertThat(delta.path("newMessages")).anyMatch(item -> item.path("seq").asLong() == visible.seq());
        assertThat(delta.path("newMessages")).noneMatch(item -> item.path("seq").asLong() == hidden.seq());
        assertThat(receipt("read", blocker, conversationId, visible.seq())).isEqualTo(204);
        assertThat(receipt("read", blocker, conversationId, visible.seq() + 1)).isEqualTo(400);
    }

    @Test
    public void v2FencesScopeMaxSeqButKeepGlobalChangeHighWater() throws Exception {
        MessageFixture hidden = suppressedFixture();
        MessageFixture visible = visibleFixture();

        JsonNode single = delta(syncV2(blocker, List.of(hidden.conversationId())), hidden.conversationId());
        assertThat(single.path("maxSeq").asLong()).isZero();
        assertThat(single.path("changes").size()).isZero();
        assertThat(single.path("changeUpperBound").asLong()).isEqualTo(hidden.changeVersion());
        assertThat(single.path("changeCursor").asLong()).isEqualTo(hidden.changeVersion());

        JsonNode batch = syncV2(blocker, List.of(hidden.conversationId(), visible.conversationId()));
        JsonNode hiddenDelta = delta(batch, hidden.conversationId());
        assertThat(hiddenDelta.path("maxSeq").asLong()).isZero();
        assertThat(hiddenDelta.path("changeUpperBound").asLong()).isEqualTo(hidden.changeVersion());
        JsonNode visibleDelta = delta(batch, visible.conversationId());
        assertThat(visibleDelta.path("maxSeq").asLong()).isEqualTo(visible.seq());
        assertThat(visibleDelta.path("changeUpperBound").asLong()).isEqualTo(visible.changeVersion());

        JsonNode sender = delta(syncV2(blocked, List.of(hidden.conversationId())), hidden.conversationId());
        assertThat(sender.path("maxSeq").asLong()).isEqualTo(hidden.seq());
        assertThat(sender.path("changes")).anyMatch(item -> item.path("seq").asLong() == hidden.seq());
        assertThat(sender.path("changeUpperBound").asLong()).isEqualTo(hidden.changeVersion());
    }

    @Test
    public void readRejectsHiddenSeqWithoutAdvancingReceipt() throws Exception {
        MessageFixture hidden = suppressedFixture();

        assertThat(receipt("read", blocker, hidden.conversationId(), 0L)).isEqualTo(204);
        assertThat(receipt("read", blocker, hidden.conversationId(), hidden.seq())).isEqualTo(400);
        assertThat(receipt("read", blocker, hidden.conversationId(), hidden.seq() + 1)).isEqualTo(400);

        assertThat(watermark(hidden.conversationId(), blocker, "last_read_seq")).isZero();
        assertThat(watermark(hidden.conversationId(), blocker, "last_delivered_seq")).isZero();
        List<MessageReadEvent> published = events.stream(MessageReadEvent.class)
                .filter(event -> event.conversationId().equals(hidden.conversationId()))
                .toList();
        assertThat(published).isNotEmpty();
        assertThat(published).allMatch(event -> event.upToSeq() < hidden.seq());
    }

    @Test
    public void deliveredRejectsHiddenSeqWithoutAdvancingReceipt() throws Exception {
        MessageFixture hidden = suppressedFixture();

        assertThat(receipt("delivered", blocker, hidden.conversationId(), 0L)).isEqualTo(204);
        assertThat(receipt("delivered", blocker, hidden.conversationId(), hidden.seq())).isEqualTo(400);
        assertThat(receipt("delivered", blocker, hidden.conversationId(), hidden.seq() + 1)).isEqualTo(400);

        assertThat(watermark(hidden.conversationId(), blocker, "last_delivered_seq")).isZero();
        List<MessageDeliveredEvent> published = events.stream(MessageDeliveredEvent.class)
                .filter(event -> event.conversationId().equals(hidden.conversationId()))
                .toList();
        assertThat(published).isNotEmpty();
        assertThat(published).allMatch(event -> event.upToSeq() < hidden.seq());
    }

    @Test
    public void senderCanDeliverOwnSuppressedSeq() throws Exception {
        MessageFixture hidden = suppressedFixture();

        assertThat(receipt("delivered", blocked, hidden.conversationId(), hidden.seq())).isEqualTo(204);
        assertThat(receipt("delivered", blocked, hidden.conversationId(), hidden.seq() + 1)).isEqualTo(400);
    }

    @Test
    public void legacyWatermarkCanBeReplayedButNotExceeded() throws Exception {
        MessageFixture hidden = suppressedFixture();
        jdbcTemplate.update(
                "UPDATE conversation_members SET last_read_seq = ?, last_delivered_seq = ? "
                        + "WHERE conversation_id = ? AND user_id = ?",
                hidden.seq(), hidden.seq(), hidden.conversationId(), blocker.id());

        assertThat(receipt("read", blocker, hidden.conversationId(), hidden.seq())).isEqualTo(204);
        assertThat(receipt("delivered", blocker, hidden.conversationId(), hidden.seq())).isEqualTo(204);
        assertThat(receipt("read", blocker, hidden.conversationId(), hidden.seq() + 1)).isEqualTo(400);
        assertThat(receipt("delivered", blocker, hidden.conversationId(), hidden.seq() + 1)).isEqualTo(400);
    }

    private MessageFixture suppressedFixture() throws Exception {
        UUID conversationId = openDirect(blocker, blocked);
        jdbcTemplate.update("INSERT INTO user_blocks (blocker_id, blocked_id) VALUES (?, ?)",
                blocker.id(), blocked.id());
        send(blocked, conversationId, "hidden");
        boolean suppressed = jdbcTemplate.queryForObject(
                "SELECT peer_suppressed FROM messages WHERE conversation_id = ? ORDER BY seq DESC LIMIT 1",
                Boolean.class, conversationId);
        assertThat(suppressed).as("fixture must exercise the V38 suppressed path").isTrue();
        return latestMessage(conversationId);
    }

    private MessageFixture visibleFixture() throws Exception {
        UUID conversationId = openDirect(blocker, other);
        send(other, conversationId, "visible");
        return latestMessage(conversationId);
    }

    private MessageFixture latestMessage(UUID conversationId) {
        long seq = jdbcTemplate.queryForObject(
                "SELECT seq FROM messages WHERE conversation_id = ? ORDER BY seq DESC LIMIT 1",
                Long.class, conversationId);
        long changeVersion = jdbcTemplate.queryForObject(
                "SELECT change_version FROM messages WHERE conversation_id = ? ORDER BY seq DESC LIMIT 1",
                Long.class, conversationId);
        return new MessageFixture(conversationId, seq, changeVersion);
    }

    private void send(TestUser sender, UUID conversationId, String content) {
        assertThat(messageService.send(sender.id(), conversationId,
                new SendMessageRequest(UUID.randomUUID(), "TEXT", content, null, List.of())).created())
                .isTrue();
    }

    private JsonNode syncV1(TestUser user, List<UUID> conversationIds) throws Exception {
        List<Map<String, Object>> watermarks = new ArrayList<>();
        for (UUID conversationId : conversationIds) {
            watermarks.add(Map.of(
                    "conversationId", conversationId.toString(),
                    "lastSeq", 0));
        }
        return sync(user, Map.of(
                "watermarks", watermarks,
                "since", Instant.now().minusSeconds(60).toString(),
                "limitPerConv", 50));
    }

    private JsonNode syncV2(TestUser user, List<UUID> conversationIds) throws Exception {
        List<Map<String, Object>> watermarks = new ArrayList<>();
        for (UUID conversationId : conversationIds) {
            Map<String, Object> watermark = new HashMap<>();
            watermark.put("conversationId", conversationId.toString());
            watermark.put("lastSeq", 0);
            watermark.put("changeCursor", 0);
            watermarks.add(watermark);
        }
        return sync(user, Map.of(
                "watermarks", watermarks,
                "since", Instant.now().minusSeconds(60).toString(),
                "limitPerConv", 50,
                "syncVersion", 2));
    }

    private JsonNode sync(TestUser user, Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/sync")
                        .header("Authorization", bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private static JsonNode delta(JsonNode response, UUID conversationId) {
        for (JsonNode delta : response.path("deltas")) {
            if (delta.path("conversationId").asText().equals(conversationId.toString())) {
                return delta;
            }
        }
        throw new AssertionError("Missing sync delta for " + conversationId);
    }

    private int receipt(String kind, TestUser user, UUID conversationId, long upToSeq) throws Exception {
        return mockMvc.perform(post("/api/v1/conversations/{id}/{kind}", conversationId, kind)
                        .header("Authorization", bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("upToSeq", upToSeq))))
                .andReturn().getResponse().getStatus();
    }

    private long watermark(UUID conversationId, TestUser user, String column) {
        if (!column.equals("last_read_seq") && !column.equals("last_delivered_seq")) {
            throw new IllegalArgumentException("Unsupported watermark column");
        }
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                Long.class, conversationId, user.id());
    }

    private TestUser registerUser(String displayName) throws Exception {
        String phone = ItPhoneRanges.nextPhone(SuppressedMessagePrivacyIT.class);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "phone", phone, "password", "secret123", "displayName", displayName))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
        return new TestUser(UUID.fromString(body.get("user").get("id").asText()),
                body.get("accessToken").asText());
    }

    private UUID openDirect(TestUser first, TestUser second) throws Exception {
        JsonNode body = objectMapper.readTree(mockMvc.perform(post("/api/v1/conversations/direct")
                        .header("Authorization", bearer(first))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userId", second.id().toString()))))
                .andExpect(status().is2xxSuccessful())
                .andReturn().getResponse().getContentAsString());
        return UUID.fromString(body.get("id").asText());
    }

    private static String bearer(TestUser user) {
        return "Bearer " + user.accessToken();
    }
}
