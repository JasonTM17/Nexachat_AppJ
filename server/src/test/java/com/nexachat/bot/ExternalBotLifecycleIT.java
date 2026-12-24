package com.nexachat.bot;


import com.nexachat.bot.repository.BotUpdateRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.bot.delivery.BotDeliveryProperties;
import com.nexachat.bot.delivery.BotWebhookWorker;
import com.nexachat.conversation.service.GroupService;
import com.nexachat.conversation.dto.AddMemberRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL (+ synthetic HTTPS for webhook publication) evidence for plan
 * 03-18 Task 1 remaining lifecycle cases: ACKED reply capability retained until
 * update TTL then expired/cleaned, current replay guards before dedup across
 * reinstall/rejoin/owner revoke/source block/E2EE, and poll<->webhook
 * generation retain/drop with a stale in-flight 2xx unable to ACK a newer
 * generation. Schedules use real latches and committed state, never sleeps.
 */
@Import(BotTestSupport.SyntheticWebhookConfiguration.class)
class ExternalBotLifecycleIT extends BotTestSupport {

    private static final String BOT_API = "/api/v1/bot-api";
    private static final String TOKEN_HEADER = "X-NexaChat-Bot-Token";
    private static final String SECRET_ONE = "secret_ONE-lifecycle_1";
    private static final String TEST_KEY = syntheticKey();

    @Autowired BotUpdateRepository updateRepository;
    @Autowired BotDeliveryProperties deliveryProperties;
    @Autowired BotWebhookWorker worker;
    @Autowired GroupService groupService;
    @Autowired com.nexachat.user.service.UserBlockService blockHelper;

    @BeforeEach
    void resetWorkerFixture() {
        SyntheticWebhook.reset();
        SyntheticWebhook.start();
        BotDeliveryProperties defaults = new BotDeliveryProperties();
        deliveryProperties.setDns(defaults.getDns());
        deliveryProperties.setHttp(defaults.getHttp());
        deliveryProperties.setWorker(defaults.getWorker());
        deliveryProperties.getEncryption().setKey(TEST_KEY);
        deliveryProperties.getEncryption().setKeyVersion(1);
    }

    @AfterAll
    static void stopReceiver() {
        SyntheticWebhook.stop();
    }

    private static String syntheticKey() {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (i + 97);
        }
        return java.util.Base64.getEncoder().encodeToString(key);
    }

    private ResultActions botPost(String token, String method, String json) throws Exception {
        MockHttpServletRequestBuilder request = post(BOT_API + "/" + method)
                .header(TOKEN_HEADER, token);
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mockMvc.perform(request);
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

    private void awaitIdle() {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(worker.inFlightCount()).isZero());
    }

    // ------------------------------------------- ACKED until TTL / replay

    @Test
    void ackedCapabilityStaysReplayableUntilTtlThenExpiresAndCleansUp() throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "lifecycle_ttl_bot", "Lifecycle TTL Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID sourceId = sendPingCommand(chat, alice, bot.username(), "ttl");
        long updateId = updateIdFor(bot.id(), sourceId);

        // Returned data is never implicit ACK.
        botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].update_id").value(updateId));
        assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT poll_ack_offset FROM bots WHERE id = ?", Long.class, bot.id())).isZero();

        botPost(bot.token(), "getUpdates", "{\"offset\":2}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(0));
        assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("ACKED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT poll_ack_offset FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(2L);

        // ACKED capability remains replyable and exact replay is idempotent.
        UUID replyClient = UUID.randomUUID();
        MvcResult firstReply = sendBotReply(bot.token(), chat, "after ack", updateId, sourceId,
                replyClient)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.result.text").value("Lifecycle TTL Bot (@lifecycle_ttl_bot)\nafter ack"))
                .andReturn();
        String replyId = json(firstReply).get("result").get("message_id").asText();
        MvcResult replayed = sendBotReply(bot.token(), chat, "after ack", updateId, sourceId,
                replyClient)
                .andExpect(status().isOk())
                .andReturn();
        assertThat(json(replayed).get("result").get("message_id").asText()).isEqualTo(replyId);
        assertThat(countRows("SELECT count(*) FROM messages WHERE conversation_id = ? AND sender_id = ?",
                chat, bot.id())).isEqualTo(1);
        UUID changedClient = UUID.randomUUID();
        sendBotReply(bot.token(), chat, "changed", updateId, sourceId, replyClient)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        // Once the update TTL passes, the retained ACKED capability is ineligible
        // for both exact replay and fresh replies, and bounded cleanup removes it.
        jdbcTemplate.update("""
                UPDATE bot_updates
                SET created_at = now() - interval '2 days', expires_at = now() - interval '1 day'
                WHERE bot_id = ? AND update_id = ?
                """, bot.id(), updateId);
        sendBotReply(bot.token(), chat, "after ack", updateId, sourceId, replyClient)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("BOT_SOURCE_NOT_FOUND"));
        sendBotReply(bot.token(), chat, "fresh after ttl", updateId, sourceId, changedClient)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOT_SOURCE_NOT_FOUND"));
        assertThat(updateRepository.cleanupExpired(BotUpdateRepository.CLEANUP_LIMIT_MAX))
                .isGreaterThanOrEqualTo(1);
        assertThat(countRows("SELECT count(*) FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                bot.id(), updateId)).isZero();
        assertThat(countRows("""
                SELECT count(*) FROM messages WHERE id = ? OR id = ?
                """, sourceId, UUID.fromString(replyId))).isEqualTo(2);
    }

    // --------------------- replay guards across reinstall/rejoin/revoke/blocks

    @Test
    void reinstallRejoinOwnerRevokeAndSourceBlockE2eeFenceReplayBeforeDedup()
            throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "lifecycle_guard_bot", "Lifecycle Guard Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID sourceId = sendPingCommand(chat, alice, bot.username(), "guard");
        long updateId = updateIdFor(bot.id(), sourceId);
        botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result[0].update_id").value(updateId));
        UUID client = UUID.randomUUID();
        MvcResult created = sendBotReply(bot.token(), chat, "guard reply", updateId, sourceId,
                client)
                .andExpect(status().isOk())
                .andReturn();
        UUID messageId = UUID.fromString(json(created).get("result").get("message_id").asText());

        // E2EE / source block / unblock: replay and fresh sends fail before dedup,
        // and exact replay succeeds once the current guard is restored.
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", chat);
        sendBotReply(bot.token(), chat, "guard reply", updateId, sourceId, client)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_CHAT_UNAVAILABLE"));
        sendBotReply(bot.token(), chat, "fresh e2ee", updateId, sourceId, UUID.randomUUID())
                .andExpect(status().isForbidden());
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = FALSE WHERE id = ?", chat);
        sendBotReply(bot.token(), chat, "guard reply", updateId, sourceId, client)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.message_id").value(messageId.toString()));

        blockHelper.block(alice.id(), bob.id());
        sendBotReply(bot.token(), chat, "guard reply", updateId, sourceId, client)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_CHAT_UNAVAILABLE"));
        blockHelper.unblock(alice.id(), bob.id());
        sendBotReply(bot.token(), chat, "guard reply", updateId, sourceId, client)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.message_id").value(messageId.toString()));

        // Reinstall changes installation_epoch: old capability replay stays unavailable.
        mockMvc.perform(delete(botsPath(chat) + "/" + bot.username())
                        .header(HttpHeaders.AUTHORIZATION, bearer(alice)))
                .andExpect(status().isOk());
        installExternalBot(alice, chat, bot.username());
        sendBotReply(bot.token(), chat, "guard reply", updateId, sourceId, client)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("BOT_CHAT_UNAVAILABLE"));
        sendBotReply(bot.token(), chat, "fresh reinstall", updateId, sourceId, UUID.randomUUID())
                .andExpect(status().isForbidden());
        UUID newSource = sendPingCommand(chat, alice, bot.username(), "after reinstall");
        long newUpdateId = updateIdFor(bot.id(), newSource);
        assertThat(newUpdateId).isGreaterThan(updateId);
        sendBotReply(bot.token(), chat, "new install reply", newUpdateId, newSource,
                UUID.randomUUID())
                .andExpect(status().isOk());

        // Group leave/rejoin changes requester membership_epoch: old replay and fresh
        // replies fail, and a newly commanded update after rejoin is eligible.
        Actor admin = newUser("Admin");
        Actor member = newUser("Member");
        IssuedBot groupBot = createOwnedExternalBot(owner, "lifecycle_group_bot",
                "Lifecycle Group Bot");
        setPingCommand(groupBot);
        UUID group = createGroup(admin, "Lifecycle rejoin group", member);
        installExternalBot(admin, group, groupBot.username());
        UUID groupSource = sendPingCommand(group, member, groupBot.username(), "group");
        long groupUpdate = updateIdFor(groupBot.id(), groupSource);
        botPost(groupBot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result[0].update_id").value(groupUpdate));
        UUID groupClient = UUID.randomUUID();
        sendBotReply(groupBot.token(), group, "group reply", groupUpdate, groupSource,
                groupClient)
                .andExpect(status().isOk());
        groupService.leave(member.id(), group);
        sendBotReply(groupBot.token(), group, "group reply", groupUpdate, groupSource,
                groupClient)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOT_SOURCE_NOT_FOUND"));
        groupService.addMembers(admin.id(), group, new AddMemberRequest(List.of(member.id())));
        sendBotReply(groupBot.token(), group, "group reply", groupUpdate, groupSource,
                groupClient)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOT_SOURCE_NOT_FOUND"));
        sendBotReply(groupBot.token(), group, "fresh after rejoin", groupUpdate, groupSource,
                UUID.randomUUID())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOT_SOURCE_NOT_FOUND"));

        // Owner token revoke invalidates the old credential for replay and all Bot API calls.
        mockMvc.perform(delete("/api/v1/bots/me/" + bot.id() + "/token")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk());
        sendBotReply(bot.token(), chat, "guard reply", updateId, sourceId, client)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        botPost(bot.token(), "getMe", "{}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
    }

    // ------------------------------- poll<->webhook retain/drop/stale 2xx

    @Test
    void pollWebhookGenerationRetainsDropsAndRejectsStale2xx() throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "lifecycle_gen_bot", "Lifecycle Gen Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID sourceOne = sendPingCommand(chat, alice, bot.username(), "one");
        UUID sourceTwo = sendPingCommand(chat, alice, bot.username(), "two");
        UUID sourceThree = sendPingCommand(chat, alice, bot.username(), "three");
        assertThat(updateIdFor(bot.id(), sourceOne)).isEqualTo(1L);
        assertThat(updateIdFor(bot.id(), sourceTwo)).isEqualTo(2L);
        assertThat(updateIdFor(bot.id(), sourceThree)).isEqualTo(3L);

        // Poll offset ACK keeps update 1 ACKED and 2/3 pending.
        botPost(bot.token(), "getUpdates", "{\"offset\":2}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(2))
                .andExpect(jsonPath("$.result[0].update_id").value(2))
                .andExpect(jsonPath("$.result[1].update_id").value(3));
        assertThat(botUpdateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(botUpdateState(bot.id(), 2L)).isEqualTo("READY");
        assertThat(botUpdateState(bot.id(), 3L)).isEqualTo("READY");

        // Poll generation fence: switch to webhook retains ACKED and pending rows.
        String webhookUrl = SyntheticWebhook.url("/hold");
        setOwnerWebhook(owner, bot, webhookUrl, SECRET_ONE);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT delivery_generation FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(1L);
        assertThat(botUpdateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(botUpdateState(bot.id(), 2L)).isEqualTo("READY");
        assertThat(botUpdateState(bot.id(), 3L)).isEqualTo("READY");
        botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("BOT_WEBHOOK_ACTIVE"));

        // Worker admits update 2 with generation 1 and waits on the receiver.
        SyntheticWebhook.armHttpHold();
        worker.runOnce();
        assertThat(SyntheticWebhook.awaitHttpHold(10)).isTrue();
        assertThat(SyntheticWebhook.requests()).hasSize(1);
        SyntheticWebhook.CapturedWebhook held = SyntheticWebhook.requests().getFirst();
        assertThat(held.secretHeader()).isEqualTo(SECRET_ONE);
        assertThat(objectMapper.readTree(held.bodyText()).get("update_id").asLong())
                .isEqualTo(2L);
        Map<String, Object> inFlight = jdbcTemplate.queryForMap("""
                SELECT lease_id, claim_generation FROM bot_updates
                WHERE bot_id = ? AND update_id = ?
                """, bot.id(), 2L);
        UUID staleLeaseId = (UUID) inFlight.get("lease_id");
        long staleClaimGeneration = ((Number) inFlight.get("claim_generation")).longValue();

        // Switching back to polling bumps generation, fences the in-flight lease and
        // resets the CLAIMED row to READY while retaining pending and ACKED rows.
        deleteOwnerWebhook(owner, bot.id(), false);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT delivery_generation FROM bots WHERE id = ?", Long.class, bot.id()))
                .isEqualTo(2L);
        assertThat(botUpdateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(botUpdateState(bot.id(), 2L)).isEqualTo("READY");
        assertThat(botUpdateState(bot.id(), 3L)).isEqualTo("READY");

        // The already-admitted stale 2xx can neither ACK nor drop the new generation.
        SyntheticWebhook.releaseHttpHold();
        awaitIdle();
        assertThat(updateRepository.ack(bot.id(), 2L, staleLeaseId, staleClaimGeneration, 1L))
                .isZero();
        assertThat(updateRepository.dropClaimed(bot.id(), 2L, staleLeaseId,
                staleClaimGeneration, 1L, "stale")).isZero();
        assertThat(botUpdateState(bot.id(), 2L)).isEqualTo("READY");
        assertThat(botUpdateState(bot.id(), 3L)).isEqualTo("READY");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_success_at FROM bot_dispatch_config WHERE bot_id = ?",
                OffsetDateTime.class, bot.id())).isNull();
        assertThat(SyntheticWebhook.requests()).hasSize(1);

        // The new polling generation returns the retained pending rows; explicit
        // offset 3 ACKs update 2 and returns update 3.
        botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(2))
                .andExpect(jsonPath("$.result[0].update_id").value(2))
                .andExpect(jsonPath("$.result[1].update_id").value(3));
        assertThat(botUpdateState(bot.id(), 2L)).isEqualTo("READY");
        botPost(bot.token(), "getUpdates", "{\"offset\":3}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].update_id").value(3));
        assertThat(botUpdateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(botUpdateState(bot.id(), 2L)).isEqualTo("ACKED");
        assertThat(botUpdateState(bot.id(), 3L)).isEqualTo("READY");

        // Explicit drop on re-entering webhook drops the pending row but keeps ACKED.
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/v1/bots/me/" + bot.id() + "/webhook")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"" + webhookUrl
                                + "\",\"secretAction\":\"REPLACE\",\"secretToken\":\""
                                + SECRET_ONE + "\",\"dropPendingUpdates\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingUpdateCount").value(0))
                .andExpect(jsonPath("$.generation").value(3));
        assertThat(botUpdateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(botUpdateState(bot.id(), 2L)).isEqualTo("ACKED");
        assertThat(botUpdateState(bot.id(), 3L)).isEqualTo("DROPPED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT drop_reason FROM bot_updates WHERE bot_id = ? AND update_id = 3",
                String.class, bot.id())).isEqualTo("webhook_config");
        assertThat(worker.runOnce()).isZero();
        assertThat(SyntheticWebhook.requests()).hasSize(1);
    }
}
