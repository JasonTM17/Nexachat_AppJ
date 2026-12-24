package com.nexachat.perf;

import com.nexachat.testutil.ItPhoneRanges;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.service.JwtService;
import com.nexachat.testing.SqlStatementCounter;
import com.nexachat.testing.SqlStatementCounter.Measurement;
import com.nexachat.testing.SqlStatementCounterTestConfiguration;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * Postgres-backed perf and correctness guards: statement budgets on multi-
 * conversation sync, inbox keyset stability at tied activity timestamps, and
 * unread counts that ignore soft-deleted messages.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("it")
@Import(SqlStatementCounterTestConfiguration.class)
class ServerHotPathPerfIT {

  @DynamicPropertySource
  static void datasourceProps(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url",
        () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test"));
    registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
    registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
    registry.add("spring.datasource.hikari.maximum-pool-size", () -> "4");
  }

  private static String env(String name, String fallback) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : value;
  }

  @Autowired
  private MockMvc mockMvc;
  @Autowired
  private ObjectMapper objectMapper;
  @Autowired
  private UserRepository userRepository;
  @Autowired
  private JwtService jwtService;
  @Autowired
  private JdbcTemplate jdbcTemplate;
  @Autowired
  private SqlStatementCounter sqlCounter;

  @Test
  void syncDeltaDoesNotRequeryMembershipPerWatermark() throws Exception {
    TestUser owner = createUser("Perf sync owner");
    List<UUID> conversationIds = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      TestUser peer = createUser("Perf peer " + i);
      conversationIds.add(openDirect(owner, peer));
      postJson("/api/v1/conversations/" + conversationIds.get(i) + "/messages", owner,
          Map.of("clientMessageId", UUID.randomUUID().toString(), "type", "TEXT", "content", "Hi " + i))
          .andExpect(status().isCreated());
    }

    List<Map<String, Object>> watermarks = conversationIds.stream()
        .map(id -> Map.<String, Object>of("conversationId", id.toString(), "lastSeq", 0))
        .toList();
    mockMvc.perform(get("/api/v1/users/me").header("Authorization", bearer(owner.token())))
        .andExpect(status().isOk());

    Measurement<MvcResult> measurement = sqlCounter.measure(
        () -> postJson("/api/v1/sync", owner, Map.of("watermarks", watermarks))
            .andExpect(status().isOk())
            .andReturn());

    // Eight conversations: batched flags (1) + per-conv reads — not 2× exists checks.
    assertThat(measurement.sqlExecutions())
        .as("sync with 8 watermarks should not issue per-conversation membership probes")
        .isLessThanOrEqualTo(130);
  }

  @Test
  void inboxPagingDoesNotSkipOrDuplicateWhenActivityTimestampsTie() throws Exception {
    TestUser owner = createUser("Perf inbox tie");
    Instant tiedCreatedAt = Instant.parse("2026-08-01T12:00:00Z");
    List<UUID> conversationIds = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      TestUser peer = createUser("Tie peer " + i);
      UUID conversationId = openDirect(owner, peer);
      postJson("/api/v1/conversations/" + conversationId + "/messages", owner,
          Map.of("clientMessageId", UUID.randomUUID().toString(), "type", "TEXT", "content", "m"))
          .andExpect(status().isCreated());
      conversationIds.add(conversationId);
    }
    Timestamp ts = Timestamp.from(tiedCreatedAt);
    for (UUID conversationId : conversationIds) {
      jdbcTemplate.update("""
          UPDATE conversations
          SET created_at = ?, last_message_seq = 1
          WHERE id = ?
          """, ts, conversationId);
    }

    Set<UUID> seen = new HashSet<>();
    String cursor = null;
    for (int page = 0; page < 5; page++) {
      String url = cursor == null
          ? "/api/v1/conversations?limit=1"
          : "/api/v1/conversations?limit=1&cursor=" + cursor;
      MvcResult result = mockMvc.perform(get(url).header("Authorization", bearer(owner.token())))
          .andExpect(status().isOk())
          .andReturn();
      JsonNode items = objectMapper.readTree(result.getResponse().getContentAsString());
      if (items.isEmpty()) {
        break;
      }
      UUID id = UUID.fromString(items.get(0).get("id").asText());
      assertThat(seen.add(id)).as("duplicate inbox row on tied timestamps").isTrue();
      cursor = result.getResponse().getHeader("X-Next-Cursor");
      if (cursor == null || cursor.isBlank()) {
        break;
      }
    }
    assertThat(seen).containsExactlyInAnyOrderElementsOf(conversationIds);
  }

  @Test
  void unreadCountIgnoresSoftDeletedMessages() throws Exception {
    TestUser alice = createUser("Perf unread alice");
    TestUser bob = createUser("Perf unread bob");
    UUID conversationId = openDirect(alice, bob);

    String firstId = sendText(conversationId, bob, "first");
    String secondId = sendText(conversationId, bob, "second");
    deleteMessage(conversationId, bob, firstId);

    MvcResult inbox = mockMvc.perform(get("/api/v1/conversations")
            .header("Authorization", bearer(alice.token())))
        .andExpect(status().isOk())
        .andReturn();
    JsonNode items = objectMapper.readTree(inbox.getResponse().getContentAsString());
    JsonNode entry = null;
    for (JsonNode node : items) {
      if (conversationId.toString().equals(node.get("id").asText())) {
        entry = node;
        break;
      }
    }
    assertThat(entry).isNotNull();
    assertThat(entry.get("unreadCount").asLong())
        .as("deleted rows after the read watermark must not inflate unread badges")
        .isEqualTo(1);
    assertThat(secondId).isNotBlank();
  }

  @Test
  void inboxPageUsesBoundedStatementsAndKeepsProjections() throws Exception {
    TestUser owner = createUser("Perf inbox owner");
    TestUser peer = createUser("Perf inbox peer");
    TestUser third = createUser("Perf inbox third");
    UUID direct = openDirect(owner, peer);
    UUID group = createGroup(owner, "Perf inbox group", peer, third);
    sendText(direct, peer, "direct preview");
    sendText(group, peer, "group preview");

    mockMvc.perform(get("/api/v1/users/me").header("Authorization", bearer(owner.token())))
        .andExpect(status().isOk());
    Measurement<MvcResult> measurement = sqlCounter.measure(
        () -> mockMvc.perform(get("/api/v1/conversations")
                .header("Authorization", bearer(owner.token())))
            .andExpect(status().isOk())
            .andReturn());
    // page rows + hydration (members/unread/labels/opt-outs/blocks/presence) +
    // last-message previews + group-call snapshot + direct streaks = 5 max.
    assertThat(measurement.sqlExecutions())
        .as("inbox page should collapse the 12 serial queries to at most 5")
        .isLessThanOrEqualTo(5);
    JsonNode items = objectMapper.readTree(measurement.result().getResponse().getContentAsString());
    JsonNode directEntry = null;
    JsonNode groupEntry = null;
    for (JsonNode item : items) {
      if (direct.toString().equals(item.path("id").asText())) directEntry = item;
      if (group.toString().equals(item.path("id").asText())) groupEntry = item;
    }
    assertThat(directEntry).isNotNull();
    assertThat(groupEntry).isNotNull();
    assertThat(directEntry.path("members").size()).isEqualTo(2);
    assertThat(groupEntry.path("members").size()).isEqualTo(3);
    assertThat(directEntry.path("lastMessage").path("contentSnippet").asText()).isEqualTo("direct preview");
    assertThat(groupEntry.path("lastMessage").path("contentSnippet").asText()).isEqualTo("group preview");
    assertThat(directEntry.path("unreadCount").asLong()).isEqualTo(1);
    assertThat(groupEntry.path("unreadCount").asLong()).isEqualTo(1);
    assertThat(directEntry.path("peerPresence").isObject()).isTrue();
  }

  @Test
  void inboxAdmissionScopeAndEncryptedPreviewStayCorrect() throws Exception {
    TestUser owner = createUser("Perf admission owner");
    TestUser reader = createUser("Perf admission reader");
    TestUser extra = createUser("Perf admission extra");
    TestUser peer = createUser("Perf admission peer");
    UUID group = createGroup(owner, "Perf admission group", reader, extra);
    sendText(group, owner, "pre-admission preview");
    Instant joined = Instant.now();
    Timestamp joinedTs = Timestamp.from(joined);
    jdbcTemplate.update("UPDATE messages SET created_at=? WHERE conversation_id=?",
        Timestamp.from(joined.minusSeconds(1)), group);
    jdbcTemplate.update("UPDATE conversation_members SET joined_at=? WHERE conversation_id=? AND user_id=?",
        joinedTs, group, reader.userId());
    jdbcTemplate.update("UPDATE conversation_members SET joined_at=? WHERE conversation_id=? AND user_id=?",
        Timestamp.from(joined.minusSeconds(60)), group, owner.userId());
    jdbcTemplate.update("UPDATE conversation_members SET joined_at=? WHERE conversation_id=? AND user_id=?",
        Timestamp.from(joined.minusSeconds(60)), group, extra.userId());

    JsonNode preAdmission = findEntry(getInbox(reader), group);
    assertThat(preAdmission).isNotNull();
    assertThat(preAdmission.path("lastMessage").isMissingNode()
        || preAdmission.path("lastMessage").isNull()).isTrue();
    assertThat(preAdmission.path("unreadCount").asLong()).isZero();

    String admittedId = sendText(group, owner, "admitted latest");
    jdbcTemplate.update("UPDATE messages SET created_at=? WHERE id=?",
        Timestamp.from(joined.plusSeconds(1)), UUID.fromString(admittedId));
    JsonNode admitted = findEntry(getInbox(reader), group);
    assertThat(admitted.path("lastMessage").path("contentSnippet").asText()).isEqualTo("admitted latest");
    assertThat(admitted.path("lastMessage").path("senderId").asText()).isEqualTo(owner.userId().toString());
    assertThat(admitted.path("unreadCount").asLong()).isOne();

    UUID plainDirect = openDirect(owner, peer);
    UUID encryptedDirect = openDirect(owner, extra);
    sendText(plainDirect, peer, "plain preview");
    String encryptedId = sendText(encryptedDirect, extra, "opaque fixture content");
    assertThat(jdbcTemplate.update(
        "UPDATE messages SET encryption='E2EE_V1', e2ee_envelopes=CAST(? AS jsonb) WHERE id=?",
        "[]", UUID.fromString(encryptedId))).isOne();

    JsonNode ownerInbox = getInbox(owner);
    JsonNode encryptedEntry = findEntry(ownerInbox, encryptedDirect);
    assertThat(encryptedEntry.path("lastMessageEncrypted").asBoolean()).isTrue();
    assertThat(encryptedEntry.path("lastMessage").path("contentSnippet").isNull()).isTrue();
    JsonNode plainEntry = findEntry(ownerInbox, plainDirect);
    assertThat(plainEntry.path("lastMessageEncrypted").asBoolean()).isFalse();
    assertThat(plainEntry.path("lastMessage").path("contentSnippet").asText()).isEqualTo("plain preview");
  }

  private JsonNode getInbox(TestUser user) throws Exception {
    MvcResult result = mockMvc.perform(get("/api/v1/conversations")
            .header("Authorization", bearer(user.token())))
        .andExpect(status().isOk())
        .andReturn();
    return objectMapper.readTree(result.getResponse().getContentAsString());
  }

  private static JsonNode findEntry(JsonNode items, UUID conversationId) {
    for (JsonNode item : items) {
      if (conversationId.toString().equals(item.path("id").asText())) {
        return item;
      }
    }
    return null;
  }

  @Test
  void groupCallPollAndActiveUseOneStatementWithConditionalLease() throws Exception {
    TestUser owner = createUser("Perf call owner");
    TestUser peer = createUser("Perf call peer");
    TestUser third = createUser("Perf call third");
    TestUser outsider = createUser("Perf call outsider");
    UUID group = createGroup(owner, "Perf call group", peer, third);
    String root = "/api/v1/conversations/" + group + "/group-call/";
    String ownerSession = joinCall(owner, root, true);
    String peerSession = joinCall(peer, root, false);
    UUID ownerSessionId = UUID.fromString(ownerSession);
    UUID peerSessionId = UUID.fromString(peerSession);

    for (TestUser user : List.of(owner, peer, third, outsider)) {
      mockMvc.perform(get("/api/v1/users/me").header("Authorization", bearer(user.token())))
          .andExpect(status().isOk());
    }

    OffsetDateTime lease = jdbcTemplate.queryForObject(
        "SELECT expires_at FROM group_call_sessions WHERE id=?", OffsetDateTime.class, ownerSessionId);
    Measurement<MvcResult> immediatePoll = sqlCounter.measure(
        () -> postJson(root + "poll", owner, Map.of("sessionId", ownerSession, "after", 0))
            .andExpect(status().isOk()).andReturn());
    assertThat(immediatePoll.sqlExecutions()).isEqualTo(1);
    assertThat(jdbcTemplate.queryForObject(
        "SELECT expires_at FROM group_call_sessions WHERE id=?", OffsetDateTime.class, ownerSessionId))
        .as("a poll far from expiry skips the lease UPDATE")
        .isEqualTo(lease);

    jdbcTemplate.update(
        "UPDATE group_call_sessions SET expires_at = now() + interval '5 seconds' WHERE id=?",
        ownerSessionId);
    Measurement<MvcResult> renewingPoll = sqlCounter.measure(
        () -> postJson(root + "poll", owner, Map.of("sessionId", ownerSession, "after", 0))
            .andExpect(status().isOk()).andReturn());
    assertThat(renewingPoll.sqlExecutions()).isEqualTo(1);
    assertThat(jdbcTemplate.queryForObject(
        "SELECT expires_at FROM group_call_sessions WHERE id=?", OffsetDateTime.class, ownerSessionId))
        .as("a poll near expiry renews the 25-second lease")
        .isAfter(OffsetDateTime.now().plusSeconds(18));

    Measurement<MvcResult> active = sqlCounter.measure(
        () -> mockMvc.perform(get(root + "active").header("Authorization", bearer(peer.token())))
            .andExpect(status().isOk()).andReturn());
    assertThat(active.sqlExecutions()).isEqualTo(1);
    JsonNode activeBody = objectMapper.readTree(active.result().getResponse().getContentAsString());
    assertThat(activeBody.path("active").asBoolean()).isTrue();
    assertThat(activeBody.path("participants").asInt()).isEqualTo(2);
    assertThat(activeBody.path("video").asBoolean()).isTrue();

    postJson(root + "signal", owner, Map.of("sessionId", ownerSession, "to", peerSession, "payload", "{\"x\":1}"))
        .andExpect(status().isNoContent());
    Measurement<MvcResult> readPoll = sqlCounter.measure(
        () -> postJson(root + "poll", peer, Map.of("sessionId", peerSession, "after", 0))
            .andExpect(status().isOk()).andReturn());
    assertThat(readPoll.sqlExecutions()).isEqualTo(1);
    JsonNode updates = objectMapper.readTree(readPoll.result().getResponse().getContentAsString());
    assertThat(updates.path("signals").size()).isEqualTo(1);
    assertThat(updates.path("peers").size()).isEqualTo(1);
    long seq = updates.path("signals").get(0).path("seq").asLong();
    assertThat(countRows("SELECT count(*) FROM group_call_signals WHERE recipient=?", peerSessionId)).isOne();

    Measurement<MvcResult> ackPoll = sqlCounter.measure(
        () -> postJson(root + "poll", peer, Map.of("sessionId", peerSession, "after", seq))
            .andExpect(status().isOk()).andReturn());
    assertThat(ackPoll.sqlExecutions()).isEqualTo(1);
    assertThat(countRows("SELECT count(*) FROM group_call_signals WHERE recipient=?", peerSessionId))
        .as("advancing the cursor acknowledges and deletes consumed signals")
        .isZero();

    // A group member presenting another participant's session id must neither read
    // nor acknowledge/delete that mailbox; a non-member gets NOT_MEMBER. Both fail
    // inside the single statement, leaving the queued signal intact.
    postJson(root + "signal", owner, Map.of("sessionId", ownerSession, "to", peerSession, "payload", "{\"x\":2}"))
        .andExpect(status().isNoContent());
    Measurement<MvcResult> foreignSessionPoll = sqlCounter.measure(
        () -> postJson(root + "poll", third, Map.of("sessionId", peerSession, "after", 999_999))
            .andReturn());
    assertThat(foreignSessionPoll.sqlExecutions()).isEqualTo(1);
    assertThat(foreignSessionPoll.result().getResponse().getStatus()).isEqualTo(404);
    assertThat(countRows("SELECT count(*) FROM group_call_signals WHERE recipient=?", peerSessionId)).isOne();
    Measurement<MvcResult> outsiderPoll = sqlCounter.measure(
        () -> postJson(root + "poll", outsider, Map.of("sessionId", peerSession, "after", 999_999))
            .andReturn());
    assertThat(outsiderPoll.sqlExecutions()).isEqualTo(1);
    assertThat(outsiderPoll.result().getResponse().getStatus()).isEqualTo(403);
    assertThat(countRows("SELECT count(*) FROM group_call_signals WHERE recipient=?", peerSessionId)).isOne();

    jdbcTemplate.update(
        "UPDATE group_call_sessions SET expires_at = now() - interval '1 second' WHERE id=?", ownerSessionId);
    Measurement<MvcResult> expiredPoll = sqlCounter.measure(
        () -> postJson(root + "poll", owner, Map.of("sessionId", ownerSession, "after", 0))
            .andReturn());
    assertThat(expiredPoll.sqlExecutions()).isEqualTo(1);
    assertThat(expiredPoll.result().getResponse().getStatus()).isEqualTo(404);
  }

  private String sendText(UUID conversationId, TestUser sender, String content) throws Exception {
    MvcResult created = postJson("/api/v1/conversations/" + conversationId + "/messages", sender,
        Map.of("clientMessageId", UUID.randomUUID().toString(), "type", "TEXT", "content", content))
        .andExpect(status().isCreated())
        .andReturn();
    return objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText();
  }

  private UUID createGroup(TestUser owner, String title, TestUser... members) throws Exception {
    List<String> ids = java.util.Arrays.stream(members).map(m -> m.userId().toString()).toList();
    MvcResult result = postJson("/api/v1/conversations/group", owner,
        Map.of("title", title, "memberIds", ids))
        .andExpect(status().isCreated())
        .andReturn();
    return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).path("id").asText());
  }

  private String joinCall(TestUser user, String root, boolean video) throws Exception {
    MvcResult result = postJson(root + "join", user, Map.of("video", video))
        .andExpect(status().isOk())
        .andReturn();
    return objectMapper.readTree(result.getResponse().getContentAsString()).get("sessionId").asText();
  }

  private long countRows(String sql, Object... args) {
    Long count = jdbcTemplate.queryForObject(sql, Long.class, args);
    return count == null ? 0 : count;
  }

  private void deleteMessage(UUID conversationId, TestUser sender, String messageId) throws Exception {
    mockMvc.perform(delete("/api/v1/conversations/" + conversationId + "/messages/" + messageId)
            .header("Authorization", bearer(sender.token())))
        .andExpect(status().isNoContent());
  }

  private TestUser createUser(String displayName) {
    String phone = ItPhoneRanges.nextPhone(ServerHotPathPerfIT.class);
    User user = userRepository.saveAndFlush(User.create(phone, "x".repeat(60), displayName));
    return new TestUser(user.getId(), jwtService.generateAccessToken(user));
  }

  private UUID openDirect(TestUser owner, TestUser peer) throws Exception {
    MvcResult result = postJson("/api/v1/conversations/direct", owner,
        Map.of("userId", peer.userId().toString()))
        .andExpect(status().isCreated())
        .andReturn();
    return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).path("id").asText());
  }

  private org.springframework.test.web.servlet.ResultActions postJson(String path, TestUser user, Object body)
      throws Exception {
    return mockMvc.perform(post(path)
        .header("Authorization", bearer(user.token()))
        .contentType(MediaType.APPLICATION_JSON)
        .content(objectMapper.writeValueAsString(body)));
  }

  private static String bearer(String token) {
    return "Bearer " + token;
  }

  private record TestUser(UUID userId, String token) {}
}
