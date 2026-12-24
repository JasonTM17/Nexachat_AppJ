package com.nexachat.bot;


import com.nexachat.bot.repository.BotDeliveryRepository;
import com.nexachat.bot.service.BotPollingService;
import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.bot.security.BotPrincipal;
import com.nexachat.user.service.UserBlockService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.request.async.DeferredResult;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL + HTTP evidence for plan 03-07 Task 2: Bot API snake_case
 * commands, raw UTF-8/escaped 512 KiB bounds, real header-authenticated source
 * / explicit offset ACK / restricted reply / history / inbox / fingerprint
 * protocol, exclusive poll leases including timeout 0 and expiry, current
 * credential/owner/block/E2EE/revision guards before dedup, genuine stored
 * WEBHOOK mode conflict, bounded waiters woken after commit with real rows,
 * poll rate limiting and 200-row TTL cleanup.
 */
class ExternalBotFlowIT extends BotTestSupport {

    private static final String OWNER_PATH = "/api/v1/bots/me";
    private static final String BOT_API = "/api/v1/bot-api";
    private static final String TOKEN_HEADER = "X-NexaChat-Bot-Token";
    private static final String IDEMPOTENCY = "Idempotency-Key";

    @Autowired
    private BotPollingService pollingService;
    @Autowired
    private BotDeliveryRepository deliveryRepository;
    @Autowired
    private UserBlockService blockService;

    private record Issued(UUID id, String username, String displayName, String token,
                          long generation) {
    }

    // --------------------------------------------------------------- helpers

    private Issued createBot(Actor owner, String username, String displayName) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("displayName", displayName);
        body.put("description", "Flow test bot");
        MvcResult result = mockMvc.perform(post(OWNER_PATH)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .header(IDEMPOTENCY, UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode node = json(result);
        return new Issued(UUID.fromString(node.get("bot").get("id").asText()), username,
                displayName, node.get("token").asText(), node.get("credentialGeneration").asLong());
    }

    private String rotateToken(Actor owner, UUID botId) throws Exception {
        MvcResult result = mockMvc.perform(post(OWNER_PATH + "/" + botId + "/token/rotate")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .header(IDEMPOTENCY, UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andReturn();
        return json(result).get("token").asText();
    }

    private ResultActions botPost(String token, String method, String json) throws Exception {
        MockHttpServletRequestBuilder request = post(BOT_API + "/" + method)
                .header(TOKEN_HEADER, token);
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mockMvc.perform(request);
    }

    private void setPingCommand(Issued bot) throws Exception {
        botPost(bot.token(), "setMyCommands",
                "{\"commands\":[{\"command\":\"ping\",\"description\":\"Ping command\",\"usage_suffix\":\" <text>\"}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result").value(true));
    }

    private void install(Actor actor, UUID chat, String username) throws Exception {
        mockMvc.perform(put(botsPath(chat) + "/" + username)
                        .header(HttpHeaders.AUTHORIZATION, bearer(actor)))
                .andExpect(status().isOk());
    }

    private UUID sendCommand(UUID chat, Actor sender, String username, String arguments)
            throws Exception {
        UUID client = UUID.randomUUID();
        String text = "/ping@" + username
                + (arguments == null || arguments.isEmpty() ? "" : " " + arguments);
        MvcResult result = sendText(chat, sender, client, text)
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    private ResultActions sendBotReply(String token, UUID chatId, String text, long updateId,
                                       UUID sourceId, UUID clientId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("chat_id", chatId);
        body.put("text", text);
        body.put("source_update_id", updateId);
        body.put("reply_to_message_id", sourceId);
        body.put("client_message_id", clientId);
        return mockMvc.perform(post(BOT_API + "/sendMessage")
                .header(TOKEN_HEADER, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private long updateIdFor(UUID botId, UUID sourceId) {
        return jdbcTemplate.queryForObject("""
                SELECT update_id FROM bot_updates WHERE bot_id = ? AND source_message_id = ?
                """, Long.class, botId, sourceId);
    }

    private String updateState(UUID botId, long updateId) {
        return jdbcTemplate.queryForObject(
                "SELECT state FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                String.class, botId, updateId);
    }

    private UUID pollLeaseId(UUID botId) {
        List<UUID> rows = jdbcTemplate.query(
                "SELECT poll_lease_id FROM bot_dispatch_config WHERE bot_id = ?",
                (rs, rowNum) -> rs.getObject("poll_lease_id", UUID.class), botId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static BotPollingService.PollResponse.Pending pending(
            BotPollingService.PollResponse response) {
        assertThat(response).isInstanceOf(BotPollingService.PollResponse.Pending.class);
        return (BotPollingService.PollResponse.Pending) response;
    }

    @SuppressWarnings("unchecked")
    private ResponseEntity<Map<String, Object>> awaitDeferred(
            DeferredResult<ResponseEntity<Map<String, Object>>> deferred) {
        await().atMost(Duration.ofSeconds(10)).until(deferred::hasResult);
        return (ResponseEntity<Map<String, Object>>) deferred.getResult();
    }

    private static String commandsLiteralBody() throws Exception {
        List<Map<String, String>> commands = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            Map<String, String> command = new LinkedHashMap<>();
            command.put("command", "c" + i);
            command.put("description", "😀".repeat(256));
            command.put("usage_suffix", "🚀".repeat(128));
            commands.add(command);
        }
        return new com.fasterxml.jackson.databind.ObjectMapper()
                .writeValueAsString(Map.of("commands", commands));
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
                    .append("\",\"usage_suffix\":\"").append(suffix).append("\"}");
        }
        return json.append("]}").toString();
    }

    // -------------------------------------------- full protocol flow test

    @Test
    void realProtocolFlowCoversDiscoverySourceAckReplyHistoryInboxAndFingerprint()
            throws Exception {
        Actor owner = newUser("Owner"), alice = newUser("Alice"), bob = newUser("Bob");
        Issued bot = createBot(owner, "flow_bot", "Flow Bot");
        setPingCommand(bot);
        assertThat(countRows("SELECT count(*) FROM bot_commands WHERE bot_id = ?", bot.id()))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(2L);

        botPost(bot.token(), "getMyCommands", "{}")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result[0].command").value("ping"))
                .andExpect(jsonPath("$.result[0].description").value("Ping command"))
                .andExpect(jsonPath("$.result[0].usage_suffix").value(" <text>"));

        MvcResult discover = mockMvc.perform(get("/api/v1/bots/discover?q=flow_bot")
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode discovered = json(discover).get("items").get(0);
        assertThat(discovered.get("id").asText()).isEqualTo(bot.id().toString());
        assertThat(discovered.get("username").asText()).isEqualTo("flow_bot");
        assertThat(discovered.get("kind").asText()).isEqualTo("EXTERNAL");
        assertThat(discovered.get("enabled").asBoolean()).isTrue();
        assertThat(discovered.get("metadataVersion").asLong()).isEqualTo(2L);
        assertThat(discovered.get("commands").get(0).get("command").asText()).isEqualTo("ping");
        assertThat(discovered.get("commands").get(0).get("usage").asText())
                .isEqualTo("/ping@flow_bot <text>");

        UUID chat = openDirect(alice, bob);
        MvcResult installed = mockMvc.perform(put(botsPath(chat) + "/flow_bot")
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode installedBot = null;
        for (JsonNode item : json(installed).get("bots")) {
            if ("flow_bot".equals(item.get("username").asText())) {
                installedBot = item;
            }
        }
        assertThat(installedBot).isNotNull();
        assertThat(installedBot.get("installed").asBoolean()).isTrue();
        assertThat(installedBot.get("kind").asText()).isEqualTo("EXTERNAL");
        assertThat(installedBot.get("metadataVersion").asLong()).isEqualTo(2L);
        assertThat(installedBot.get("commands").get(0).get("command").asText()).isEqualTo("ping");

        UUID sourceId = sendCommand(chat, alice, "flow_bot", "hello world");
        assertThat(updateIdFor(bot.id(), sourceId)).isEqualTo(1L);
        assertThat(updateState(bot.id(), 1L)).isEqualTo("READY");
        assertThat(jdbcTemplate.queryForObject("SELECT poll_ack_offset FROM bots WHERE id = ?",
                Long.class, bot.id())).isZero();

        MvcResult firstPoll = botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ok").value(true))
                .andReturn();
        JsonNode updates = json(firstPoll).get("result");
        assertThat(updates.size()).isEqualTo(1);
        JsonNode update = updates.get(0);
        assertThat(update.get("update_id").asLong()).isEqualTo(1L);
        JsonNode message = update.get("message");
        assertThat(message.get("message_id").asText()).isEqualTo(sourceId.toString());
        assertThat(message.get("chat").get("id").asText()).isEqualTo(chat.toString());
        assertThat(message.get("chat").get("type").asText()).isEqualTo("direct");
        assertThat(message.get("from").get("id").asText()).isEqualTo(alice.id().toString());
        assertThat(message.get("from").get("display_name").asText()).isEqualTo("Alice");
        assertThat(message.get("date").asLong()).isGreaterThan(0L);
        assertThat(message.get("text").asText()).isEqualTo("/ping@flow_bot hello world");
        assertThat(message.get("command").get("name").asText()).isEqualTo("ping");
        assertThat(message.get("command").get("target_username").asText()).isEqualTo("flow_bot");
        assertThat(message.get("command").get("arguments").asText()).isEqualTo("hello world");
        assertThat(firstPoll.getResponse().getContentAsString()).doesNotContain(bot.token());

        // Returned data is never ACKed implicitly.
        assertThat(updateState(bot.id(), 1L)).isEqualTo("READY");
        assertThat(jdbcTemplate.queryForObject("SELECT poll_ack_offset FROM bots WHERE id = ?",
                Long.class, bot.id())).isZero();
        assertThat(pollLeaseId(bot.id())).isNull();

        // A lost response is safely redelivered until an explicit offset ACKs it.
        botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result[0].update_id").value(1));

        UUID replyClient = UUID.randomUUID();
        MvcResult firstReply = sendBotReply(bot.token(), chat, "hello reply", 1L, sourceId,
                replyClient)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ok").value(true))
                .andReturn();
        JsonNode reply = json(firstReply).get("result");
        UUID replyId = UUID.fromString(reply.get("message_id").asText());
        assertThat(reply.get("chat").get("id").asText()).isEqualTo(chat.toString());
        assertThat(reply.get("chat").get("type").asText()).isEqualTo("direct");
        assertThat(reply.get("from").get("id").asText()).isEqualTo(bot.id().toString());
        assertThat(reply.get("from").get("is_bot").asBoolean()).isTrue();
        assertThat(reply.get("from").get("username").asText()).isEqualTo("flow_bot");
        assertThat(reply.get("from").get("display_name").asText()).isEqualTo("Flow Bot");
        assertThat(reply.get("date").asLong()).isGreaterThan(0L);
        assertThat(reply.get("text").asText()).isEqualTo("Flow Bot (@flow_bot)\nhello reply");
        assertThat(reply.get("reply_to_message_id").asText()).isEqualTo(sourceId.toString());
        long sourceSeq = jdbcTemplate.queryForObject("SELECT seq FROM messages WHERE id = ?",
                Long.class, sourceId);
        long replySeq = reply.get("seq").asLong();
        assertThat(replySeq).isGreaterThan(sourceSeq);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT content FROM messages WHERE id = ?", String.class, replyId))
                .isEqualTo("Flow Bot (@flow_bot)\nhello reply");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT sender_id FROM messages WHERE id = ?", UUID.class, replyId))
                .isEqualTo(bot.id());
        assertThat(countRows("SELECT count(*) FROM conversation_members WHERE conversation_id = ?",
                chat)).isEqualTo(2);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", bot.id()))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT last_message_id FROM conversations WHERE id = ?",
                UUID.class, chat)).isEqualTo(replyId);
        assertThat(jdbcTemplate.queryForObject("SELECT last_message_seq FROM conversations WHERE id = ?",
                Long.class, chat)).isEqualTo(replySeq);

        MvcResult history = mockMvc.perform(get("/api/v1/conversations/" + chat + "/messages")
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode historyReply = null;
        boolean historySource = false;
        for (JsonNode item : json(history).get("items")) {
            if (replyId.toString().equals(item.get("id").asText())) {
                historyReply = item;
            }
            if (sourceId.toString().equals(item.get("id").asText())) {
                historySource = true;
            }
        }
        assertThat(historySource).isTrue();
        assertThat(historyReply).isNotNull();
        assertThat(historyReply.get("senderId").asText()).isEqualTo(bot.id().toString());
        assertThat(historyReply.get("content").asText())
                .isEqualTo("Flow Bot (@flow_bot)\nhello reply");
        assertThat(historyReply.get("replyToId").asText()).isEqualTo(sourceId.toString());
        assertThat(historyReply.get("seq").asLong()).isEqualTo(replySeq);
        assertThat(historyReply.get("changeVersion").asLong()).isEqualTo(2L);

        MvcResult inbox = mockMvc.perform(get("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode inboxEntry = null;
        for (JsonNode entry : json(inbox)) {
            if (chat.toString().equals(entry.get("id").asText())) {
                inboxEntry = entry;
            }
        }
        assertThat(inboxEntry).isNotNull();
        assertThat(inboxEntry.get("lastMessage").get("seq").asLong()).isEqualTo(replySeq);
        assertThat(inboxEntry.get("lastMessage").get("senderId").asText())
                .isEqualTo(bot.id().toString());
        assertThat(inboxEntry.get("lastMessage").get("contentSnippet").asText())
                .contains("hello reply");

        // Exact idempotent replay returns the stored message; a changed payload conflicts.
        MvcResult replayed = sendBotReply(bot.token(), chat, "hello reply", 1L, sourceId,
                replyClient)
                .andExpect(status().isOk())
                .andReturn();
        assertThat(json(replayed).get("result").get("message_id").asText())
                .isEqualTo(replyId.toString());
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND sender_id = ?",
                chat, bot.id())).isEqualTo(1);
        sendBotReply(bot.token(), chat, "changed payload", 1L, sourceId, replyClient)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error_code").value(409))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        // Explicit offset ACKs ids < offset monotonically and keeps ACKED capability.
        botPost(bot.token(), "getUpdates", "{\"offset\":2}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(0));
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(jdbcTemplate.queryForObject("SELECT poll_ack_offset FROM bots WHERE id = ?",
                Long.class, bot.id())).isEqualTo(2L);
        sendBotReply(bot.token(), chat, "after ack", 1L, sourceId, UUID.randomUUID())
                .andExpect(status().isOk());

        // Lower offsets never resurrect terminal rows.
        botPost(bot.token(), "getUpdates", "{\"offset\":1}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(0));
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(jdbcTemplate.queryForObject("SELECT poll_ack_offset FROM bots WHERE id = ?",
                Long.class, bot.id())).isEqualTo(2L);

        botPost(bot.token(), "getUpdates", "{\"offset\":-1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOT_OFFSET_INVALID"));
        botPost(bot.token(), "getUpdates", "{\"offset\":3}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOT_OFFSET_INVALID"));

        // Current guards run before dedup replay: recalling the source invalidates
        // both an exact replay of an existing client id and a fresh reply.
        mockMvc.perform(delete("/api/v1/conversations/" + chat + "/messages/" + sourceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(status().isNoContent());
        sendBotReply(bot.token(), chat, "hello reply", 1L, sourceId, replyClient)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error_code").value(404))
                .andExpect(jsonPath("$.code").value("BOT_SOURCE_NOT_FOUND"));
        sendBotReply(bot.token(), chat, "post recall", 1L, sourceId, UUID.randomUUID())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOT_SOURCE_NOT_FOUND"));
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND sender_id = ?",
                chat, bot.id())).isEqualTo(2);
    }

    // ------------------------------------- poll offsets/gaps/exclusive/mode

    @Test
    void pollOffsetsGapsExclusiveLeaseWebhookModeWaitersAndBodyBounds() throws Exception {
        Actor owner = newUser("Owner"), alice = newUser("Alice"), bob = newUser("Bob");
        Issued bot = createBot(owner, "poll_bot", "Poll Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        install(alice, chat, "poll_bot");
        for (int i = 0; i < 4; i++) {
            sendCommand(chat, alice, "poll_bot", "msg" + i);
        }
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", bot.id()))
                .isEqualTo(4);

        botPost(bot.token(), "getUpdates", "{\"limit\":1}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].update_id").value(1));
        MvcResult all = botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(4))
                .andReturn();
        assertThat(json(all).get("result").get(0).get("update_id").asLong()).isEqualTo(1L);
        assertThat(json(all).get("result").get(3).get("update_id").asLong()).isEqualTo(4L);
        assertThat(updateState(bot.id(), 1L)).isEqualTo("READY");

        // Missing terminal rows (dropped) create numeric gaps that never stall offsets.
        jdbcTemplate.update("""
                UPDATE bot_updates SET state = 'DROPPED', drop_reason = 'gap'
                WHERE bot_id = ? AND update_id IN (2, 4)
                """, bot.id());
        botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(2))
                .andExpect(jsonPath("$.result[0].update_id").value(1))
                .andExpect(jsonPath("$.result[1].update_id").value(3));

        botPost(bot.token(), "getUpdates", "{\"offset\":2}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].update_id").value(3));
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(updateState(bot.id(), 2L)).isEqualTo("DROPPED");
        assertThat(updateState(bot.id(), 3L)).isEqualTo("READY");
        assertThat(updateState(bot.id(), 4L)).isEqualTo("DROPPED");

        botPost(bot.token(), "getUpdates", "{\"offset\":5}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(0));
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(updateState(bot.id(), 2L)).isEqualTo("DROPPED");
        assertThat(updateState(bot.id(), 3L)).isEqualTo("ACKED");
        assertThat(updateState(bot.id(), 4L)).isEqualTo("DROPPED");
        assertThat(jdbcTemplate.queryForObject("SELECT poll_ack_offset FROM bots WHERE id = ?",
                Long.class, bot.id())).isEqualTo(5L);

        botPost(bot.token(), "getUpdates", "{\"offset\":1}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(0));
        assertThat(updateState(bot.id(), 2L)).isEqualTo("DROPPED");
        assertThat(updateState(bot.id(), 4L)).isEqualTo("DROPPED");
        assertThat(jdbcTemplate.queryForObject("SELECT poll_ack_offset FROM bots WHERE id = ?",
                Long.class, bot.id())).isEqualTo(5L);
        botPost(bot.token(), "getUpdates", "{\"offset\":6}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOT_OFFSET_INVALID"));

        botPost(bot.token(), "getUpdates", "{\"limit\":0}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        botPost(bot.token(), "getUpdates", "{\"limit\":101}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        botPost(bot.token(), "getUpdates", "{\"timeout\":31}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        botPost(bot.token(), "getUpdates", "{\"timeout\":-1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        // Exact envelope/unsupported rejection, method/content-type and 64 KiB bound.
        botPost(bot.token(), "getUpdates", "{\"parse_mode\":\"HTML\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error_code").value(400))
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FIELD"));
        mockMvc.perform(post(BOT_API + "/getUpdates")
                        .header(TOKEN_HEADER, bot.token())
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .content("offset=1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get(BOT_API + "/getUpdates").header(TOKEN_HEADER, bot.token()))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error_code").value(405))
                .andExpect(jsonPath("$.code").value("METHOD_NOT_ALLOWED"));
        String oversized = "{\"pad\":\"" + "x".repeat(BotOwnerDtos.MAX_GENERAL_BODY_BYTES) + "\"}";
        botPost(bot.token(), "getUpdates", oversized)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // Exclusive lease includes timeout 0; conditional release and crash expiry.
        UUID activeLease = UUID.randomUUID();
        jdbcTemplate.update("""
                UPDATE bot_dispatch_config SET poll_lease_id = ?,
                    poll_lease_until = now() + interval '30 seconds'
                WHERE bot_id = ?
                """, activeLease, bot.id());
        botPost(bot.token(), "getUpdates", "{\"timeout\":0}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error_code").value(409))
                .andExpect(jsonPath("$.code").value("BOT_POLL_CONFLICT"));
        assertThat(deliveryRepository.releasePollLease(bot.id(), UUID.randomUUID())).isFalse();
        assertThat(pollLeaseId(bot.id())).isEqualTo(activeLease);
        jdbcTemplate.update("""
                UPDATE bot_dispatch_config SET poll_lease_until = now() - interval '1 second'
                WHERE bot_id = ?
                """, bot.id());
        botPost(bot.token(), "getUpdates", "{\"timeout\":0}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertThat(pollLeaseId(bot.id())).isNull();

        // Genuine stored WEBHOOK mode conflicts before plan 03-09 control exists.
        Issued hookBot = createBot(owner, "hook_fixture_bot", "Hook Fixture Bot");
        storeWebhookModeFixture(hookBot.id());
        botPost(hookBot.token(), "getUpdates", "{\"timeout\":0}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("BOT_WEBHOOK_ACTIVE"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT mode FROM bot_dispatch_config WHERE bot_id = ?", String.class, hookBot.id()))
                .isEqualTo("WEBHOOK");
        assertThat(pollLeaseId(hookBot.id())).isNull();

        // Real waiting poll: exclusive while pending, wakes after committed source,
        // returns the new row without auto-ACK, then releases its lease.
        Issued waitBot = createBot(owner, "wait_bot", "Wait Bot");
        setPingCommand(waitBot);
        UUID waitChat = openDirect(alice, bob);
        install(alice, waitChat, "wait_bot");
        BotPollingService.PollResponse.Pending waitPending = pending(
                pollingService.startPoll(new BotPrincipal(waitBot.id(), waitBot.generation()),
                        null, null, 5));
        assertThat(pollLeaseId(waitBot.id())).isNotNull();
        botPost(waitBot.token(), "getUpdates", "{\"timeout\":0}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOT_POLL_CONFLICT"));
        UUID waitSource = sendCommand(waitChat, alice, "wait_bot", "wake");
        ResponseEntity<Map<String, Object>> wakeResponse =
                awaitDeferred(waitPending.deferred());
        assertThat(wakeResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(wakeResponse.getBody()).containsEntry("ok", true);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> wakeResult =
                (List<Map<String, Object>>) wakeResponse.getBody().get("result");
        assertThat(wakeResult).hasSize(1);
        assertThat(wakeResult.getFirst()).containsEntry("update_id", 1L);
        assertThat(pollLeaseId(waitBot.id())).isNull();
        assertThat(updateState(waitBot.id(), 1L)).isEqualTo("READY");
        botPost(waitBot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result[0].update_id").value(1))
                .andExpect(jsonPath("$.result[0].message.message_id")
                        .value(waitSource.toString()));

        // Mid-wait credential rotation -> 401; mid-wait mode change -> 409.
        Issued rotateBot = createBot(owner, "rotate_wait_bot", "Rotate Wait Bot");
        BotPollingService.PollResponse.Pending rotatePending = pending(
                pollingService.startPoll(new BotPrincipal(rotateBot.id(), rotateBot.generation()),
                        null, null, 5));
        rotateToken(owner, rotateBot.id());
        ResponseEntity<Map<String, Object>> rotated =
                awaitDeferred(rotatePending.deferred());
        assertThat(rotated.getStatusCode().value()).isEqualTo(401);
        assertThat(rotated.getBody()).containsEntry("code", "BOT_TOKEN_INVALID");
        botPost(rotateBot.token(), "getUpdates", "{}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));

        Issued midHookBot = createBot(owner, "midhook_bot", "Mid Hook Bot");
        BotPollingService.PollResponse.Pending midHookPending = pending(
                pollingService.startPoll(new BotPrincipal(midHookBot.id(), midHookBot.generation()),
                        null, null, 5));
        storeWebhookModeFixture(midHookBot.id());
        ResponseEntity<Map<String, Object>> midHook =
                awaitDeferred(midHookPending.deferred());
        assertThat(midHook.getStatusCode().value()).isEqualTo(409);
        assertThat(midHook.getBody()).containsEntry("code", "BOT_WEBHOOK_ACTIVE");
    }

    // ----------------------------------------------- commands exact bounds

    @Test
    void commandApiExactBoundsAtomicReplacementAndCurrentOwner() throws Exception {
        Actor owner = newUser("Owner");
        Issued bot = createBot(owner, "cmd_bot", "Cmd Bot");

        String literalBody = commandsLiteralBody();
        assertThat(literalBody.getBytes(StandardCharsets.UTF_8).length)
                .isLessThanOrEqualTo(BotOwnerDtos.MAX_COMMAND_BODY_BYTES);
        botPost(bot.token(), "setMyCommands", literalBody)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result").value(true));
        assertThat(countRows("SELECT count(*) FROM bot_commands WHERE bot_id = ?", bot.id()))
                .isEqualTo(100);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT char_length(description) || ':' || char_length(usage_suffix) || ':' || position "
                        + "FROM bot_commands WHERE bot_id = ? AND command = 'c0'",
                String.class, bot.id())).isEqualTo("256:128:0");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(2L);

        MvcResult listLiteral = botPost(bot.token(), "getMyCommands", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result.length()").value(100))
                .andExpect(jsonPath("$.result[0].command").value("c0"))
                .andReturn();
        assertThat(json(listLiteral).get("result").get(0).get("description").asText())
                .isEqualTo("😀".repeat(256));
        assertThat(json(listLiteral).get("result").get(0).get("usage_suffix").asText())
                .isEqualTo("🚀".repeat(128));

        String escapedBody = commandsEscapedBody();
        byte[] escapedBytes = escapedBody.getBytes(StandardCharsets.UTF_8);
        assertThat(escapedBytes.length).isGreaterThan(400_000)
                .isLessThanOrEqualTo(BotOwnerDtos.MAX_COMMAND_BODY_BYTES);
        botPost(bot.token(), "setMyCommands", escapedBody)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT description FROM bot_commands WHERE bot_id = ? AND command = 'c99'",
                String.class, bot.id())).isEqualTo("😀".repeat(256));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(3L);

        // Invalid replacements reject atomically with no partial mutation.
        String[] invalidBodies = {
                "{\"commands\":[{\"command\":\"ok\",\"description\":\"one\"},"
                        + "{\"command\":\"ok\",\"description\":\"two\"}]}",
                "{\"commands\":[{\"command\":\"ok\",\"description\":\"" + "x".repeat(257) + "\"}]}",
                "{\"commands\":[{\"command\":\"ok\",\"description\":\"d\",\"usage_suffix\":\""
                        + "y".repeat(129) + "\"}]}",
                "{\"commands\":[{\"command\":\"Upper\",\"description\":\"d\"}]}",
                "{\"commands\":[{\"command\":\"ok\",\"description\":\"d\",\"usageSuffix\":\" x\"}]}",
                "{\"commands\":[{\"command\":\"ok\",\"description\":\"d\",\"scope\":\"all\"}]}",
                "{\"commands\":[{\"command\":\"ok\",\"description\":\"d\",\"language_code\":\"en\"}]}"
        };
        for (String invalid : invalidBodies) {
            String expectedCode = invalid.contains("usageSuffix")
                    || invalid.contains("\"scope\"") || invalid.contains("language_code")
                    ? "UNSUPPORTED_FIELD" : "VALIDATION_FAILED";
            botPost(bot.token(), "setMyCommands", invalid)
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.ok").value(false))
                    .andExpect(jsonPath("$.code").value(expectedCode));
        }
        StringBuilder tooMany = new StringBuilder("{\"commands\":[");
        for (int i = 0; i < 101; i++) {
            if (i > 0) {
                tooMany.append(',');
            }
            tooMany.append("{\"command\":\"c").append(i)
                    .append("\",\"description\":\"d\"}");
        }
        tooMany.append("]}");
        botPost(bot.token(), "setMyCommands", tooMany.toString())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(countRows("SELECT count(*) FROM bot_commands WHERE bot_id = ?", bot.id()))
                .isEqualTo(100);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT description FROM bot_commands WHERE bot_id = ? AND command = 'c0'",
                String.class, bot.id())).isEqualTo("😀".repeat(256));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(3L);

        String oversized = "{\"commands\":[]" + " ".repeat(BotOwnerDtos.MAX_COMMAND_BODY_BYTES + 1) + "}";
        botPost(bot.token(), "setMyCommands", oversized)
                .andExpect(status().isPayloadTooLarge())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));
        assertThat(countRows("SELECT count(*) FROM bot_commands WHERE bot_id = ?", bot.id()))
                .isEqualTo(100);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(3L);

        botPost(bot.token(), "deleteMyCommands", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result").value(true));
        assertThat(countRows("SELECT count(*) FROM bot_commands WHERE bot_id = ?", bot.id()))
                .isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(4L);
        botPost(bot.token(), "getMyCommands", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(0));
        botPost(bot.token(), "deleteMyCommands", "{\"scope\":\"all\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FIELD"));

        // Current owner/token is rechecked under lock on every command call.
        setPingCommand(bot);
        jdbcTemplate.update(
                "UPDATE users SET suspended_at = now(), suspended_reason = 'cmd owner check' WHERE id = ?",
                owner.id());
        botPost(bot.token(), "getMyCommands", "{}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        botPost(bot.token(), "setMyCommands", "{\"commands\":[]}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        botPost(bot.token(), "deleteMyCommands", "{}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        jdbcTemplate.update(
                "UPDATE users SET suspended_at = NULL, suspended_reason = NULL WHERE id = ?", owner.id());
        botPost(bot.token(), "getMyCommands", "{}").andExpect(status().isOk());

        mockMvc.perform(patch(OWNER_PATH + "/" + bot.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        botPost(bot.token(), "setMyCommands", "{\"commands\":[]}")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        mockMvc.perform(patch(OWNER_PATH + "/" + bot.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk());

        String rotated = rotateToken(owner, bot.id());
        botPost(bot.token(), "getMyCommands", "{}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        botPost(rotated, "getMyCommands", "{}").andExpect(status().isOk());
        botPost(rotated, "setMyCommands", "{\"commands\":[{\"command\":\"pong\",\"description\":\"Pong\"}]}")
                .andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT metadata_version FROM bots WHERE id = ?", Long.class, bot.id()))
                .isGreaterThan(5L);
        mockMvc.perform(delete(OWNER_PATH + "/" + bot.id() + "/token")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
        botPost(rotated, "getMyCommands", "{}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
    }

    // ------------------------------- reply current guards / token / block / E2EE

    @Test
    void replyCurrentGuardsFollowOwnerTokenBlockE2eeAndRevisionBeforeDedup()
            throws Exception {
        Actor owner = newUser("Owner"), alice = newUser("Alice"), bob = newUser("Bob");
        Issued bot = createBot(owner, "guard_bot", "Guard Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        install(alice, chat, "guard_bot");
        UUID sourceId = sendCommand(chat, alice, "guard_bot", "first");
        assertThat(pollUpdatesFor(bot, 1)).isEqualTo(1);
        long updateId = updateIdFor(bot.id(), sourceId);

        UUID originalClient = UUID.randomUUID();
        MvcResult created = sendBotReply(bot.token(), chat, "guard reply", updateId, sourceId,
                originalClient)
                .andExpect(status().isOk())
                .andReturn();
        String createdId = json(created).get("result").get("message_id").asText();

        UUID blockedClient = UUID.randomUUID();
        blockService.block(alice.id(), bob.id());
        sendBotReply(bot.token(), chat, "blocked", updateId, sourceId, blockedClient)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_CHAT_UNAVAILABLE"));
        blockService.unblock(alice.id(), bob.id());
        sendBotReply(bot.token(), chat, "blocked", updateId, sourceId, blockedClient)
                .andExpect(status().isOk());

        UUID e2eeClient = UUID.randomUUID();
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", chat);
        sendBotReply(bot.token(), chat, "e2ee", updateId, sourceId, e2eeClient)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_CHAT_UNAVAILABLE"));
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = FALSE WHERE id = ?", chat);
        sendBotReply(bot.token(), chat, "e2ee", updateId, sourceId, e2eeClient)
                .andExpect(status().isOk());

        // Rotation: old token rejected, new token replays dedup and replies under current generation.
        String rotated = rotateToken(owner, bot.id());
        botPost(bot.token(), "getMe", "{}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        botPost(rotated, "getMe", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.username").value("guard_bot"));
        MvcResult replayAfterRotate = sendBotReply(rotated, chat, "guard reply", updateId, sourceId,
                originalClient)
                .andExpect(status().isOk())
                .andReturn();
        assertThat(json(replayAfterRotate).get("result").get("message_id").asText())
                .isEqualTo(createdId);

        // Disabled bot and suspended owner are current-unavailable 403 on Bot API calls.
        mockMvc.perform(patch(OWNER_PATH + "/" + bot.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk());
        sendBotReply(rotated, chat, "disabled", updateId, sourceId, UUID.randomUUID())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        mockMvc.perform(patch(OWNER_PATH + "/" + bot.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk());
        jdbcTemplate.update(
                "UPDATE users SET suspended_at = now(), suspended_reason = 'guard owner check' WHERE id = ?",
                owner.id());
        sendBotReply(rotated, chat, "suspended", updateId, sourceId, UUID.randomUUID())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_UNAVAILABLE"));
        jdbcTemplate.update(
                "UPDATE users SET suspended_at = NULL, suspended_reason = NULL WHERE id = ?", owner.id());

        // Source revision guard runs before dedup: edited source fails even exact replay.
        mockMvc.perform(patch("/api/v1/conversations/" + chat + "/messages/" + sourceId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"/ping@guard_bot edited\"}"))
                .andExpect(status().isOk());
        sendBotReply(rotated, chat, "guard reply", updateId, sourceId, originalClient)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("BOT_SOURCE_NOT_FOUND"));
        sendBotReply(rotated, chat, "fresh after edit", updateId, sourceId, UUID.randomUUID())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOT_SOURCE_NOT_FOUND"));

        // sendMessage exact five fields and text bounds.
        botPost(rotated, "sendMessage", "{\"chat_id\":\"" + chat + "\",\"text\":\"hi\","
                + "\"source_update_id\":" + updateId + ",\"client_message_id\":\""
                + UUID.randomUUID() + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        sendBotReply(rotated, chat, "", updateId, sourceId, UUID.randomUUID())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        sendBotReply(rotated, chat, "x".repeat(4097), updateId, sourceId, UUID.randomUUID())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        Map<String, Object> extraField = new LinkedHashMap<>();
        extraField.put("chat_id", chat);
        extraField.put("text", "hi");
        extraField.put("source_update_id", updateId);
        extraField.put("reply_to_message_id", sourceId);
        extraField.put("client_message_id", UUID.randomUUID());
        extraField.put("parse_mode", "Markdown");
        botPost(rotated, "sendMessage", objectMapper.writeValueAsString(extraField))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FIELD"));

        mockMvc.perform(delete(OWNER_PATH + "/" + bot.id() + "/token")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
        sendBotReply(rotated, chat, "revoked", updateId, sourceId, UUID.randomUUID())
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
    }

    private long pollUpdatesFor(Issued bot, int expectedCount) throws Exception {
        MvcResult result = botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andReturn();
        assertThat(json(result).get("result").size()).isEqualTo(expectedCount);
        return json(result).get("result").get(0).get("update_id").asLong();
    }

    // ------------------------------------------- rate limit and cleanup cap

    @Test
    void pollAdmissionRateLimitReturns429RetryAfterAndCleanupIsBounded() throws Exception {
        Actor owner = newUser("Owner"), alice = newUser("Alice"), bob = newUser("Bob");
        Issued rateBot = createBot(owner, "rate_bot", "Rate Bot");
        int accepted = 0;
        MvcResult limited = null;
        // Greedy bucket refill can allow a few extra admissions while the burst
        // runs; the 120/min budget still enforces a bounded first 429.
        for (int i = 0; i < 160 && limited == null; i++) {
            MvcResult attempt = botPost(rateBot.token(), "getUpdates", "{\"timeout\":0}")
                    .andReturn();
            if (attempt.getResponse().getStatus() == 200) {
                accepted++;
            } else {
                limited = attempt;
            }
        }
        assertThat(limited).isNotNull();
        assertThat(limited.getResponse().getStatus()).isEqualTo(429);
        assertThat(accepted).isBetween(120, 150);
        assertThat(limited.getResponse().getHeader(HttpHeaders.CACHE_CONTROL))
                .isEqualTo("no-store");
        assertThat(limited.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isNotBlank();
        JsonNode limitedBody = json(limited);
        assertThat(limitedBody.get("ok").asBoolean()).isFalse();
        assertThat(limitedBody.get("error_code").asInt()).isEqualTo(429);
        assertThat(limitedBody.get("code").asText()).isEqualTo("RATE_LIMITED");
        assertThat(limitedBody.get("parameters").get("retry_after").asLong()).isPositive();

        // Real TTL cleanup removes at most 200 expired updates per tick.
        Issued cleanupBot = createBot(owner, "cleanup_bot", "Cleanup Bot");
        UUID chat = openDirect(alice, bob);
        jdbcTemplate.update("""
                INSERT INTO messages
                    (conversation_id, sender_id, client_message_id, type, content,
                     change_version, created_at, expires_at)
                SELECT ?, ?, gen_random_uuid(), 'TEXT', 'cleanup-expired',
                       0, now() - interval '2 days', now() - interval '1 day'
                FROM generate_series(1, 205)
                """, chat, alice.id());
        jdbcTemplate.update("""
                INSERT INTO bot_updates
                    (bot_id, update_id, source_message_id, conversation_id, source_sender_id,
                     source_revision, installation_epoch, requester_membership_epoch, state,
                     attempts, next_attempt_at, claim_generation, created_at, expires_at)
                SELECT ?, row_number() OVER (ORDER BY m.id), m.id, ?, ?, 0,
                       gen_random_uuid(), gen_random_uuid(), 'READY', 0,
                       now() - interval '2 days', 0,
                       now() - interval '2 days', now() - interval '1 day'
                FROM messages m
                WHERE m.conversation_id = ? AND m.content = 'cleanup-expired'
                """, cleanupBot.id(), chat, alice.id(), chat);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", cleanupBot.id()))
                .isEqualTo(205);
        int removed = pollingService.cleanupExpiredUpdates();
        assertThat(removed).isEqualTo(200);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ?", cleanupBot.id()))
                .isEqualTo(5);
    }
}
