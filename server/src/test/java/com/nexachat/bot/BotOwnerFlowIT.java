package com.nexachat.bot;


import com.nexachat.bot.service.BotTokenService;
import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.auth.support.AccessTokenValidityCache;
import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.ws.config.StompAuthChannelInterceptor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ExecutorSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL evidence for the owner API, one-time credential issuance,
 * owner isolation/quota, strict command wire bounds, lifecycle generation
 * fencing, header-only Bot API getMe and no-store/security boundaries.
 */
class BotOwnerFlowIT extends BotTestSupport {

    private static final String OWNER_PATH = "/api/v1/bots/me";
    private static final String BOT_API_GET_ME = "/api/v1/bot-api/getMe";
    private static final String IDEMPOTENCY = "Idempotency-Key";

    @Autowired
    private BotTokenService tokenService;

    @Autowired
    private StompAuthChannelInterceptor stompInterceptor;

    @Autowired
    private AccessTokenValidityCache validityCache;

    private final MessageChannel stompChannel = new ExecutorSubscribableChannel();

    private record Issued(UUID botId, String token, JsonNode body) {
    }

    // -------------------------------------------------------------- helpers

    private ResultActions createRaw(Actor owner, UUID key, String json) throws Exception {
        return mockMvc.perform(post(OWNER_PATH)
                .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                .header(IDEMPOTENCY, key.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private static String createBody(String username, String displayName, String description)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("displayName", displayName);
        if (description != null) {
            body.put("description", description);
        }
        return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(body);
    }

    private Issued createBot(Actor owner, String username, String displayName) throws Exception {
        return createBotWithKey(owner, UUID.randomUUID(), username, displayName);
    }

    private Issued createBotWithKey(Actor owner, UUID key, String username, String displayName)
            throws Exception {
        MvcResult result = createRaw(owner, key, createBody(username, displayName, "Test bot"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode body = json(result);
        String id = body.get("bot").get("id").asText();
        return new Issued(UUID.fromString(id), body.get("token").asText(), body);
    }

    private ResultActions patchBot(Actor owner, UUID botId, String json) throws Exception {
        return mockMvc.perform(patch(OWNER_PATH + "/" + botId)
                .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private ResultActions putCommands(Actor owner, UUID botId, String json) throws Exception {
        return mockMvc.perform(put(OWNER_PATH + "/" + botId + "/commands")
                .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private ResultActions getMe(String token, String json) throws Exception {
        return mockMvc.perform(post(BOT_API_GET_ME)
                .header("X-NexaChat-Bot-Token", token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private String commandsLiteralBody() throws Exception {
        List<Map<String, String>> commands = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            Map<String, String> command = new LinkedHashMap<>();
            command.put("command", "c" + i);
            command.put("description", "😀".repeat(256));
            command.put("usageSuffix", "🚀".repeat(128));
            commands.add(command);
        }
        return objectMapper.writeValueAsString(Map.of("commands", commands));
    }

    private static String commandsEscapedBody() {
        String description = "\\uD83D\\uDE00".repeat(256);
        String suffix = "\\uD83D\\uDE80".repeat(128);
        StringBuilder json = new StringBuilder("{\"commands\":[");
        for (int i = 0; i < 100; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append("{\"command\":\"c").append(i)
                    .append("\",\"description\":\"").append(description)
                    .append("\",\"usageSuffix\":\"").append(suffix).append("\"}");
        }
        return json.append("]}").toString();
    }

    private static String sha256Hex(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
        return java.util.HexFormat.of().formatHex(digest);
    }

    private static Message<?> stompMessage(StompHeaderAccessor accessor) {
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private void insertBotUpdate(UUID botId, long updateId, UUID sourceMessageId,
                                 UUID conversationId, UUID senderId, boolean claimed) {
        UUID installationEpoch = UUID.randomUUID();
        UUID membershipEpoch = UUID.randomUUID();
        if (claimed) {
            jdbcTemplate.update("""
                    INSERT INTO bot_updates
                        (bot_id, update_id, source_message_id, conversation_id, source_sender_id,
                         source_revision, installation_epoch, requester_membership_epoch,
                         state, lease_id, lease_until, expires_at)
                    VALUES (?, ?, ?, ?, ?, 0, ?, ?, 'CLAIMED', ?, now() + interval '10 minutes',
                            now() + interval '1 hour')
                    """, botId, updateId, sourceMessageId, conversationId, senderId,
                    installationEpoch, membershipEpoch, UUID.randomUUID());
        } else {
            jdbcTemplate.update("""
                    INSERT INTO bot_updates
                        (bot_id, update_id, source_message_id, conversation_id, source_sender_id,
                         source_revision, installation_epoch, requester_membership_epoch,
                         state, expires_at)
                    VALUES (?, ?, ?, ?, ?, 0, ?, ?, 'READY', now() + interval '1 hour')
                    """, botId, updateId, sourceMessageId, conversationId, senderId,
                    installationEpoch, membershipEpoch);
        }
    }

    // ------------------------------------------------------- create/replay

    @Test
    void createStoresDigestReturnsTokenOnceAndReplaysConflict() throws Exception {
        Actor owner = newUser("Owner");
        UUID key = UUID.randomUUID();
        String body = createBody("create_bot", "Create Bot", "Owner create");
        MvcResult result = createRaw(owner, key, body)
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andReturn();
        JsonNode created = json(result);
        String token = created.get("token").asText();
        JsonNode bot = created.get("bot");
        UUID botId = UUID.fromString(bot.get("id").asText());

        assertThat(token).startsWith("nxb_" + botId + ".");
        assertThat(created.get("credentialGeneration").asLong()).isEqualTo(1);
        assertThat(bot.get("username").asText()).isEqualTo("create_bot");
        assertThat(bot.get("displayName").asText()).isEqualTo("Create Bot");
        assertThat(bot.get("credentialActive").asBoolean()).isTrue();
        assertThat(bot.get("credentialGeneration").asLong()).isEqualTo(1);
        assertThat(bot.get("metadataVersion").asLong()).isEqualTo(1);
        assertThat(bot.get("commands").size()).isZero();
        assertThat(bot.get("delivery").get("mode").asText()).isEqualTo("POLLING");
        assertThat(bot.get("delivery").get("url").isNull()).isTrue();
        assertThat(bot.get("delivery").get("secretConfigured").asBoolean()).isFalse();
        assertThat(bot.get("delivery").get("pendingUpdateCount").asLong()).isZero();
        assertThat(bot.get("delivery").get("generation").asLong()).isZero();
        String rawBody = result.getResponse().getContentAsString();
        assertThat(rawBody).doesNotContain("tokenHash", "token_hash", "ciphertext", "password");

        byte[] storedHash = jdbcTemplate.queryForObject(
                "SELECT token_hash FROM bots WHERE id = ?", byte[].class, botId);
        assertThat(storedHash).isEqualTo(tokenService.digest(token));
        assertThat(storedHash).hasSize(32);
        assertThat(countRows("SELECT count(*) FROM bots WHERE token_hash = ?",
                token.getBytes(StandardCharsets.UTF_8))).isZero();
        Map<String, Object> operation = jdbcTemplate.queryForMap("""
                SELECT operation, fingerprint, bot_id, generation
                FROM bot_credential_operations WHERE owner_id = ? AND operation_id = ?
                """, owner.id(), key);
        assertThat(operation.get("operation")).isEqualTo("CREATE");
        assertThat((byte[]) operation.get("fingerprint")).hasSize(32);
        assertThat(operation.get("bot_id")).isEqualTo(botId);
        assertThat(((Number) operation.get("generation")).longValue()).isEqualTo(1);
        assertThat(operation.get("fingerprint")).isNotEqualTo(storedHash);

        // Same operation + body never reveals a token or creates a second bot.
        MvcResult replay = createRaw(owner, key, body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("TOKEN_ALREADY_ISSUED"))
                .andExpect(jsonPath("$.error.details.botId").value(botId.toString()))
                .andReturn();
        assertThat(replay.getResponse().getContentAsString()).doesNotContain(token, "nxb_");
        assertThat(countRows("SELECT count(*) FROM bots WHERE owner_id = ? AND deleted_at IS NULL", owner.id()))
                .isEqualTo(1);
        assertThat(countRows("SELECT count(*) FROM bot_credential_operations WHERE owner_id = ?", owner.id()))
                .isEqualTo(1);

        // Reusing the same operation key with a changed request conflicts.
        createRaw(owner, key, createBody("create_bot", "Different Name", "Owner create"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("BOT_IDEMPOTENCY_CONFLICT"));

        // Header/body validation rejects before any bot row is created.
        mockMvc.perform(post(OWNER_PATH)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody("second_bot", "Second", null)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        createRaw(owner, UUID.randomUUID(), createBody("second", "Second", null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        createRaw(owner, key, "{\"unknown\":true}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("UNSUPPORTED_FIELD"));
        assertThat(countRows("SELECT count(*) FROM bots WHERE owner_id = ?", owner.id())).isEqualTo(1);
    }

    // ------------------------------------------------ isolation/quota/unique

    @Test
    void ownerIsolationUniquenessValidationAndQuotaHold() throws Exception {
        Actor alice = newUser("Alice"), bob = newUser("Bob");
        Issued aliceBot = createBot(alice, "shared_bot", "Shared Bot");

        mockMvc.perform(get(OWNER_PATH + "/" + aliceBot.botId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(bob)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        patchBot(bob, aliceBot.botId(), "{\"displayName\":\"Stolen\"}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        putCommands(bob, aliceBot.botId(), "{\"commands\":[]}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        mockMvc.perform(post(OWNER_PATH + "/" + aliceBot.botId() + "/token/rotate")
                        .header(HttpHeaders.AUTHORIZATION, bearer(bob))
                        .header(IDEMPOTENCY, UUID.randomUUID().toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        mockMvc.perform(delete(OWNER_PATH + "/" + aliceBot.botId() + "/token")
                        .header(HttpHeaders.AUTHORIZATION, bearer(bob)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        mockMvc.perform(delete(OWNER_PATH + "/" + aliceBot.botId())
                        .header(HttpHeaders.AUTHORIZATION, bearer(bob)))
                .andExpect(status().isNotFound());
        getMe(aliceBot.token(), "{}").andExpect(status().isOk());
        assertThat(countRows("SELECT count(*) FROM users WHERE id = ? AND display_name = 'Shared Bot'",
                aliceBot.botId())).isEqualTo(1);

        // Another owner cannot take the username, including a built-in name.
        createRaw(bob, UUID.randomUUID(), createBody("shared_bot", "Other Shared", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("BOT_USERNAME_TAKEN"));
        createRaw(bob, UUID.randomUUID(), createBody("helper_bot", "Helper Copy", null))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("BOT_USERNAME_TAKEN"));

        // Input validation bounds.
        createRaw(bob, UUID.randomUUID(), createBody("ab", "Short", null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        createRaw(bob, UUID.randomUUID(), createBody("invalid-name-bot", "Bad", null))
                .andExpect(status().isBadRequest());
        createRaw(bob, UUID.randomUUID(), createBody("valid_bot", "😀".repeat(61), null))
                .andExpect(status().isBadRequest());
        String longDesc = "x".repeat(513);
        createRaw(bob, UUID.randomUUID(), createBody("valid_bot", "Valid", longDesc))
                .andExpect(status().isBadRequest());
        assertThat(countRows("SELECT count(*) FROM bots WHERE owner_id = ?", bob.id())).isZero();

        // Quota: exactly 20 active bots, then typed validation details.
        Actor quota = newUser("Quota");
        for (int i = 0; i < 20; i++) {
            createBot(quota, String.format("q%02dbot", i), "Quota " + i);
        }
        createRaw(quota, UUID.randomUUID(), createBody("q20bot", "Over Quota", null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.details.reason").value("quota"))
                .andExpect(jsonPath("$.error.details.limit").value(20));
        assertThat(countRows("SELECT count(*) FROM bots WHERE owner_id = ? AND deleted_at IS NULL",
                quota.id())).isEqualTo(20);
    }

    // ---------------------------------------------------------- concurrency

    @Test
    void concurrentDuplicateCreateAndUsernameOverlapStaySingle() throws Exception {
        Actor owner = newUser("Owner");
        UUID key = UUID.randomUUID();
        String body = createBody("race_bot", "Race Bot", null);
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<MvcResult> first = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return createRaw(owner, key, body).andReturn();
            });
            Future<MvcResult> second = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return createRaw(owner, key, body).andReturn();
            });
            start.countDown();
            List<MvcResult> results = List.of(first.get(30, TimeUnit.SECONDS),
                    second.get(30, TimeUnit.SECONDS));
            List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
            int issued = 0;
            for (MvcResult result : results) {
                JsonNode json = json(result);
                if (result.getResponse().getStatus() == 201) {
                    issued++;
                    assertThat(json.get("token").asText()).startsWith("nxb_");
                } else {
                    assertThat(json.get("error").get("code").asText())
                            .isEqualTo("TOKEN_ALREADY_ISSUED");
                    assertThat(json.get("error").get("details").get("botId").asText()).isNotBlank();
                    assertThat(result.getResponse().getContentAsString()).doesNotContain("nxb_");
                }
            }
            assertThat(issued).isEqualTo(1);
        }
        assertThat(countRows("SELECT count(*) FROM bots WHERE owner_id = ? AND deleted_at IS NULL",
                owner.id())).isEqualTo(1);
        assertThat(countRows("SELECT count(*) FROM bot_credential_operations WHERE owner_id = ?",
                owner.id())).isEqualTo(1);

        Actor left = newUser("Left"), right = newUser("Right");
        String collision = createBody("overlap_bot", "Overlap", null);
        CountDownLatch collisionStart = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<MvcResult> a = pool.submit(() -> {
                collisionStart.await(10, TimeUnit.SECONDS);
                return createRaw(left, UUID.randomUUID(), collision).andReturn();
            });
            Future<MvcResult> b = pool.submit(() -> {
                collisionStart.await(10, TimeUnit.SECONDS);
                return createRaw(right, UUID.randomUUID(), collision).andReturn();
            });
            collisionStart.countDown();
            List<MvcResult> results = List.of(a.get(30, TimeUnit.SECONDS),
                    b.get(30, TimeUnit.SECONDS));
            List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
            MvcResult conflict = results.stream()
                    .filter(r -> r.getResponse().getStatus() == 409).findFirst().orElseThrow();
            assertThat(json(conflict).get("error").get("code").asText())
                    .isEqualTo("BOT_USERNAME_TAKEN");
        }
        assertThat(countRows("SELECT count(*) FROM bots WHERE username = ?", "overlap_bot"))
                .isEqualTo(1);
    }

    // ------------------------------------------- profile/commands/pagination

    @Test
    void profileCommandsMetadataAndPaginationAreAtomicAndBounded() throws Exception {
        Actor owner = newUser("Owner");
        Issued bot = createBot(owner, "profile_bot", "Profile Bot");

        patchBot(owner, bot.botId(),
                "{\"displayName\":\"Renamed Bot\",\"description\":\"Updated\",\"enabled\":false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Renamed Bot"))
                .andExpect(jsonPath("$.description").value("Updated"))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.metadataVersion").value(2));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT display_name FROM users WHERE id = ?", String.class, bot.botId()))
                .isEqualTo("Renamed Bot");
        patchBot(owner, bot.botId(), "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadataVersion").value(2));
        patchBot(owner, bot.botId(), "{\"displayName\":\"" + "😀".repeat(61) + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        patchBot(owner, bot.botId(), "{\"enabled\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadataVersion").value(3));

        String literalBody = commandsLiteralBody();
        assertThat(literalBody.getBytes(StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(BotOwnerDtos.MAX_COMMAND_BODY_BYTES);
        MvcResult literal = putCommands(owner, bot.botId(), literalBody)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commands.length()").value(100))
                .andExpect(jsonPath("$.metadataVersion").value(4))
                .andExpect(jsonPath("$.commands[0].command").value("c0"))
                .andReturn();
        JsonNode literalJson = json(literal);
        assertThat(literalJson.get("commands").get(0).get("description").asText())
                .isEqualTo("😀".repeat(256));
        assertThat(literalJson.get("commands").get(0).get("usage").asText())
                .isEqualTo("/c0@profile_bot" + "🚀".repeat(128));
        assertThat(countRows("SELECT count(*) FROM bot_commands WHERE bot_id = ?", bot.botId()))
                .isEqualTo(100);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT char_length(description) || ':' || char_length(usage_suffix) || ':' || position
                FROM bot_commands WHERE bot_id = ? AND command = 'c0'
                """, String.class, bot.botId())).isEqualTo("256:128:0");

        String escapedBody = commandsEscapedBody();
        byte[] escapedBytes = escapedBody.getBytes(StandardCharsets.UTF_8);
        assertThat(escapedBytes.length)
                .isGreaterThan(400_000)
                .isLessThanOrEqualTo(BotOwnerDtos.MAX_COMMAND_BODY_BYTES);
        putCommands(owner, bot.botId(), escapedBody)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commands.length()").value(100))
                .andExpect(jsonPath("$.metadataVersion").value(5))
                .andExpect(jsonPath("$.commands[0].description").value("😀".repeat(256)));
        assertThat(jdbcTemplate.queryForObject("""
                SELECT description FROM bot_commands WHERE bot_id = ? AND command = 'c99'
                """, String.class, bot.botId())).isEqualTo("😀".repeat(256));

        // Invalid replacement never partially mutates the current commands.
        putCommands(owner, bot.botId(), "{\"commands\":[{\"command\":\"ok\",\"description\":\"one\"},{\"command\":\"ok\",\"description\":\"two\"}]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        putCommands(owner, bot.botId(), "{\"commands\":[{\"command\":\"ok\",\"description\":\"" + "x".repeat(257) + "\"}]}")
                .andExpect(status().isBadRequest());
        String whitespace = "{\"commands\":[]" + " ".repeat(BotOwnerDtos.MAX_COMMAND_BODY_BYTES + 1) + "}";
        putCommands(owner, bot.botId(), whitespace)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error.code").value("PAYLOAD_TOO_LARGE"));
        assertThat(countRows("SELECT count(*) FROM bot_commands WHERE bot_id = ?", bot.botId()))
                .isEqualTo(100);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT description FROM bot_commands WHERE bot_id = ? AND command = 'c0'",
                String.class, bot.botId())).isEqualTo("😀".repeat(256));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.botId()))
                .isEqualTo(5L);

        String largePatch = "{\"description\":\"" + "x".repeat(BotOwnerDtos.MAX_GENERAL_BODY_BYTES) + "\"}";
        patchBot(owner, bot.botId(), largePatch)
                .andExpect(status().isPayloadTooLarge());
        patchBot(owner, bot.botId(), "{\"unknown\":1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("UNSUPPORTED_FIELD"));

        // Owner keyset pagination.
        createBot(owner, "page_a_bot", "Page A");
        createBot(owner, "page_b_bot", "Page B");
        MvcResult page1 = mockMvc.perform(get(OWNER_PATH + "?limit=2")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.nextCursor").isString())
                .andReturn();
        String cursor = json(page1).get("nextCursor").asText();
        MvcResult page2 = mockMvc.perform(get(OWNER_PATH + "?limit=2&cursor=" + cursor)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.nextCursor").isEmpty())
                .andReturn();
        List<String> ids = new ArrayList<>();
        json(page1).get("items").forEach(item -> ids.add(item.get("id").asText()));
        json(page2).get("items").forEach(item -> ids.add(item.get("id").asText()));
        assertThat(ids).doesNotHaveDuplicates().hasSize(3).contains(bot.botId().toString());
        mockMvc.perform(get(OWNER_PATH + "?limit=0")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(OWNER_PATH + "?limit=51")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(OWNER_PATH + "?cursor=not-a-cursor")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isBadRequest());
    }

    // ----------------------------------------------------- lifecycle fencing

    @Test
    void rotateRevokeDeleteFenceLeasesAndInvalidateOldCredentials() throws Exception {
        Actor owner = newUser("Owner");
        Issued created = createBot(owner, "lifecycle_bot", "Lifecycle Bot");
        UUID botId = created.botId();
        String token1 = created.token;

        Actor alice = newUser("Life Alice"), bob = newUser("Life Bob");
        UUID chat = openDirect(alice, bob);
        UUID source1 = UUID.fromString(json(sendText(chat, alice, "pending one")
                .andExpect(status().isCreated())).get("id").asText());
        UUID source2 = UUID.fromString(json(sendText(chat, alice, "pending two")
                .andExpect(status().isCreated())).get("id").asText());
        insertBotUpdate(botId, 1, source1, chat, alice.id(), false);
        insertBotUpdate(botId, 2, source2, chat, alice.id(), true);
        UUID pollLease = UUID.randomUUID();
        jdbcTemplate.update("""
                UPDATE bot_dispatch_config SET poll_lease_id = ?, poll_lease_until = now() + interval '1 hour'
                WHERE bot_id = ?
                """, pollLease, botId);

        mockMvc.perform(get(OWNER_PATH + "/" + botId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialActive").value(true))
                .andExpect(jsonPath("$.delivery.pendingUpdateCount").value(2))
                .andExpect(jsonPath("$.delivery.inFlightCount").value(1))
                .andExpect(jsonPath("$.delivery.generation").value(0));

        UUID rotateKey = UUID.randomUUID();
        MvcResult rotated = mockMvc.perform(post(OWNER_PATH + "/" + botId + "/token/rotate")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .header(IDEMPOTENCY, rotateKey.toString()))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andReturn();
        JsonNode rotateJson = json(rotated);
        String token2 = rotateJson.get("token").asText();
        assertThat(token2).startsWith("nxb_" + botId + ".").isNotEqualTo(token1);
        assertThat(rotateJson.get("credentialGeneration").asLong()).isEqualTo(2);
        assertThat(rotateJson.get("bot").get("delivery").get("generation").asLong()).isEqualTo(1);
        assertThat(rotateJson.get("bot").get("delivery").get("pendingUpdateCount").asLong()).isEqualTo(2);
        assertThat(rotateJson.get("bot").get("delivery").get("inFlightCount").asLong()).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT poll_lease_id FROM bot_dispatch_config WHERE bot_id = ?", UUID.class, botId)).isNull();
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ? AND state = 'READY'", botId))
                .isEqualTo(2);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ? AND state = 'CLAIMED'", botId))
                .isZero();

        getMe(token1, "{}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        getMe(token2, "{}").andExpect(status().isOk());

        // Same rotate operation retry never rotates twice or reveals a token.
        MvcResult rotateReplay = mockMvc.perform(post(OWNER_PATH + "/" + botId + "/token/rotate")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .header(IDEMPOTENCY, rotateKey.toString()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("TOKEN_ALREADY_ISSUED"))
                .andExpect(jsonPath("$.error.details.botId").value(botId.toString()))
                .andReturn();
        assertThat(rotateReplay.getResponse().getContentAsString()).doesNotContain("nxb_");
        getMe(token2, "{}").andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT token_hash FROM bots WHERE id = ?", byte[].class, botId))
                .isEqualTo(tokenService.digest(token2));

        // Revoke keeps pending updates/config, fences leases and clears the token.
        mockMvc.perform(delete(OWNER_PATH + "/" + botId + "/token")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialActive").value(false))
                .andExpect(jsonPath("$.credentialGeneration").value(3))
                .andExpect(jsonPath("$.delivery.generation").value(2))
                .andExpect(jsonPath("$.delivery.pendingUpdateCount").value(2));
        getMe(token2, "{}").andExpect(status().isUnauthorized());
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", botId)).isEqualTo(2);
        assertThat(countRows("SELECT count(*) FROM bot_dispatch_config WHERE bot_id = ?", botId)).isEqualTo(1);

        // Tombstone delete drops queue/config, keeps history and username, and
        // never removes the source messages.
        mockMvc.perform(delete(OWNER_PATH + "/" + botId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT deleted_at IS NOT NULL AND token_hash IS NULL AND enabled = FALSE"
                        + " FROM bots WHERE id = ?", Boolean.class, botId)).isTrue();
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", botId)).isZero();
        assertThat(countRows("SELECT count(*) FROM bot_dispatch_config WHERE bot_id = ?", botId)).isZero();
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND sender_id = ?",
                chat, alice.id())).isEqualTo(2);
        assertThat(countRows("SELECT count(*) FROM bots WHERE username = 'lifecycle_bot'")).isEqualTo(1);
        getMe(token2, "{}").andExpect(status().isUnauthorized());
        mockMvc.perform(get(OWNER_PATH + "/" + botId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        mockMvc.perform(get(OWNER_PATH)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));
    }

    // ------------------------------------------- getMe/header/body/owner state

    @Test
    void getMeIsHeaderOnlyBodyBoundedAndTracksCurrentOwnerAndBotState() throws Exception {
        Actor owner = newUser("Owner");
        Issued bot = createBot(owner, "getme_bot", "GetMe Bot");
        putCommands(owner, bot.botId(),
                "{\"commands\":[{\"command\":\"help\",\"description\":\"Show help\",\"usageSuffix\":\" arg\"}]}")
                .andExpect(status().isOk());

        MvcResult ok = getMe(bot.token(), "{}")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result.id").value(bot.botId().toString()))
                .andExpect(jsonPath("$.result.username").value("getme_bot"))
                .andExpect(jsonPath("$.result.display_name").value("GetMe Bot"))
                .andExpect(jsonPath("$.result.is_bot").value(true))
                .andExpect(jsonPath("$.result.commands[0].command").value("help"))
                .andExpect(jsonPath("$.result.commands[0].description").value("Show help"))
                .andExpect(jsonPath("$.result.commands[0].usage_suffix").value(" arg"))
                .andReturn();
        assertThat(ok.getResponse().getContentAsString()).doesNotContain("token", "hash", "ciphertext");

        getMe(bot.token(), "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        getMe(bot.token(), "{\"unsupported\":true}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error_code").value(400))
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FIELD"));
        getMe(bot.token(), "{")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        getMe(bot.token(), "{\"data\":" + "[".repeat(20) + "0" + "]".repeat(20) + "}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        getMe(bot.token(), "[".repeat(20) + "]".repeat(20))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        String oversized = "{\"pad\":\"" + "x".repeat(BotOwnerDtos.MAX_GENERAL_BODY_BYTES) + "\"}";
        MvcResult tooLarge = getMe(bot.token(), oversized)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error_code").value(413))
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"))
                .andReturn();
        assertThat(tooLarge.getResponse().getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");

        // Human JWT and bot tokens never cross boundaries.
        mockMvc.perform(post(BOT_API_GET_ME)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        mockMvc.perform(post(BOT_API_GET_ME)
                        .header("X-NexaChat-Bot-Token", owner.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        mockMvc.perform(get("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bot.token()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
        mockMvc.perform(get("/api/v1/users/me")
                        .header("X-NexaChat-Bot-Token", bot.token()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(OWNER_PATH)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bot.token()))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post(BOT_API_GET_ME + "?token=" + bot.token())
                        .header("X-NexaChat-Bot-Token", bot.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));

        StompHeaderAccessor connect = StompHeaderAccessor.create(StompCommand.CONNECT);
        connect.setSessionId("bot-token-stomp-" + UUID.randomUUID());
        connect.setNativeHeader("Authorization", "Bearer " + bot.token());
        assertThat(stompInterceptor.preSend(stompMessage(connect), stompChannel)).isNull();

        // Current bot enabled and owner status are checked on every invocation.
        patchBot(owner, bot.botId(), "{\"enabled\":false}").andExpect(status().isOk());
        getMe(bot.token(), "{}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error_code").value(403))
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        patchBot(owner, bot.botId(), "{\"enabled\":true}").andExpect(status().isOk());
        getMe(bot.token(), "{}").andExpect(status().isOk());

        jdbcTemplate.update("UPDATE users SET suspended_at = now(), suspended_reason = 'Owner check' WHERE id = ?",
                owner.id());
        validityCache.evict(owner.id());
        getMe(bot.token(), "{}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        mockMvc.perform(get(OWNER_PATH)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("ACCOUNT_SUSPENDED"));

        jdbcTemplate.update("""
                UPDATE users SET suspended_at = NULL, suspended_reason = NULL, deleted_at = now()
                WHERE id = ?
                """, owner.id());
        validityCache.evict(owner.id());
        getMe(bot.token(), "{}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        mockMvc.perform(get(OWNER_PATH)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));
    }
}
