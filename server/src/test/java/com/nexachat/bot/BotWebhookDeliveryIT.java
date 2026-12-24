package com.nexachat.bot;


import com.nexachat.bot.repository.BotUpdateRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.bot.delivery.BotDeliveryProperties;
import com.nexachat.bot.delivery.BotWebhookWorker;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Synthetic HTTPS + real PostgreSQL evidence for plan 03-10 Task 2: durable
 * webhook worker success/failure/retry/429/redirect/DNS/TLS/timeout/restart
 * lease expiry/mode/secret/key/owner eligibility against real owner and Bot
 * API fixtures. Only the DNS lookup and trusted loopback TLS seam are
 * synthetic; destination validation, encryption, queue/claim/ACK SQL and
 * current admission rules are the production paths.
 */
@Import(BotTestSupport.SyntheticWebhookConfiguration.class)
class BotWebhookDeliveryIT extends BotTestSupport {

    private static final String SECRET = "secret_WORKER-abc_123";
    private static final String TEST_KEY = syntheticKey();

    @Autowired
    private BotWebhookWorker worker;
    @Autowired
    private BotDeliveryProperties deliveryProperties;
    @Autowired
    private BotUpdateRepository updates;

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
            key[i] = (byte) (i + 73);
        }
        return java.util.Base64.getEncoder().encodeToString(key);
    }

    @Test
    void successDeliversExactUpdateSecretHeaderAndCurrentStatusWithRetainedAckCapability()
            throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "deliver_bot", "Deliver Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "hello world");
        long updateId = updateIdFor(bot.id(), source);
        assertThat(updateId).isEqualTo(1L);

        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hook"), SECRET);
        assertThat(worker.runOnce()).isEqualTo(1);

        SyntheticWebhook.CapturedWebhook request = awaitRequest(1);
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.path()).isEqualTo("/hook");
        assertThat(request.secretHeader()).isEqualTo(SECRET);
        assertThat(request.contentType()).startsWith("application/json");
        assertThat(request.hostHeader()).startsWith(SyntheticWebhook.HOST);
        assertThat(request.sni()).isEqualTo(SyntheticWebhook.HOST);
        assertThat(request.eventHeader()).isEqualTo("update");
        assertThat(request.botIdHeader()).isEqualTo(bot.id().toString());
        assertThat(UUID.fromString(request.deliveryHeader())).isNotNull();
        assertThat(request.attemptHeader()).isEqualTo("1");
        assertThat(Long.parseLong(request.timestampHeader())).isPositive();
        assertThat(request.signatureHeader()).isEqualTo(
                com.nexachat.bot.delivery.PinnedWebhookTransport.computeSignature(
                        SECRET, request.timestampHeader(), request.body()));

        JsonNode body = objectMapper.readTree(request.bodyText());
        assertThat(body.get("update_id").asLong()).isEqualTo(updateId);
        JsonNode message = body.get("message");
        assertThat(message.get("message_id").asText()).isEqualTo(source.toString());
        assertThat(message.get("chat").get("id").asText()).isEqualTo(chat.toString());
        assertThat(message.get("chat").get("type").asText()).isEqualTo("direct");
        assertThat(message.get("from").get("id").asText()).isEqualTo(alice.id().toString());
        assertThat(message.get("from").get("display_name").asText()).isEqualTo("Alice");
        assertThat(message.get("text").asText())
                .isEqualTo("/ping@" + bot.username() + " hello world");
        long expectedDate = jdbcTemplate.queryForObject(
                "SELECT floor(extract(epoch from created_at)) FROM messages WHERE id = ?",
                Long.class, source);
        assertThat(message.get("date").asLong()).isEqualTo(expectedDate);
        assertThat(message.get("command").get("name").asText()).isEqualTo("ping");
        assertThat(message.get("command").get("target_username").asText())
                .isEqualTo(bot.username());
        assertThat(message.get("command").get("arguments").asText()).isEqualTo("hello world");

        awaitUpdateState(bot.id(), updateId, "ACKED");
        Map<String, Object> status = deliveryStatus(bot.id());
        assertThat(status.get("last_success_at")).isNotNull();
        assertThat(status.get("last_error_at")).isNull();
        assertThat(status.get("last_error_code")).isNull();
        assertThat(status.get("next_retry_at")).isNull();

        mockMvc.perform(get("/api/v1/bots/me/" + bot.id() + "/delivery")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.mode").value("WEBHOOK"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.pendingUpdateCount").value(0))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.inFlightCount").value(0))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.lastSuccessAt").isNotEmpty());

        // ACKed rows retain reply capability until TTL.
        Map<String, Object> reply = new java.util.LinkedHashMap<>();
        reply.put("chat_id", chat.toString());
        reply.put("text", "ack capability reply");
        reply.put("source_update_id", updateId);
        reply.put("reply_to_message_id", source.toString());
        reply.put("client_message_id", UUID.randomUUID().toString());
        mockMvc.perform(post("/api/v1/bot-api/sendMessage")
                        .header("X-NexaChat-Bot-Token", bot.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reply)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.ok").value(true));

        // Acknowledged rows are terminal and never re-delivered.
        assertThat(worker.runOnce()).isZero();
        assertThat(SyntheticWebhook.requests()).hasSize(1);
    }

    @Test
    void http500PersistsFencedAttemptBackoffThenSuccessClearsErrorAndKeepsUpdateIdentity()
            throws Exception {
        SyntheticWebhook.script("/retry500",
                SyntheticWebhook.ScriptedResponse.status(500),
                SyntheticWebhook.ScriptedResponse.status(200));
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "retry500_bot", "Retry500 Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "first try");
        long updateId = updateIdFor(bot.id(), source);
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/retry500"), SECRET);

        worker.runOnce();
        awaitRequest(1);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
            assertThat(deliveryStatus(bot.id()).get("last_error_code")).isEqualTo("HTTP_ERROR");
        });
        assertThat(updateAttempts(bot.id(), updateId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT claim_generation FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                Long.class, bot.id(), updateId)).isEqualTo(1L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT lease_id FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                UUID.class, bot.id(), updateId)).isNull();
        Double delay = jdbcTemplate.queryForObject("""
                SELECT EXTRACT(EPOCH FROM (next_retry_at - now())) FROM bot_dispatch_config
                WHERE bot_id = ?
                """, Double.class, bot.id());
        assertThat(delay).isNotNull().isBetween(1.0, 5.0);

        // Advance the durable due time in PostgreSQL; no arbitrary sleep.
        markDueNow(bot.id(), updateId);
        worker.runOnce();
        awaitRequest(2);
        awaitUpdateState(bot.id(), updateId, "ACKED");
        assertThat(updateAttempts(bot.id(), updateId)).isEqualTo(2);
        Map<String, Object> status = deliveryStatus(bot.id());
        assertThat(status.get("last_error_code")).isNull();
        assertThat(status.get("last_error_at")).isNull();
        assertThat(status.get("last_success_at")).isNotNull();
        assertThat(status.get("next_retry_at")).isNull();

        // At-least-once: the retried request carries the same (bot, update) identity.
        List<SyntheticWebhook.CapturedWebhook> requests = SyntheticWebhook.requests();
        assertThat(requests).hasSize(2);
        assertThat(requests.get(0).bodyText()).isEqualTo(requests.get(1).bodyText());
        assertThat(objectMapper.readTree(requests.get(1).bodyText())
                .get("update_id").asLong()).isEqualTo(updateId);
    }

    @Test
    void http429HonorsRetryAfterCappedAt300SecondsThenRetries() throws Exception {
        SyntheticWebhook.script("/retry429",
                SyntheticWebhook.ScriptedResponse.retryAfter(429, "9999"),
                SyntheticWebhook.ScriptedResponse.status(200));
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "retry429_bot", "Retry429 Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "rate limited");
        long updateId = updateIdFor(bot.id(), source);
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/retry429"), SECRET);

        java.time.Instant beforeRun = java.time.Instant.now();
        worker.runOnce();
        awaitRequest(1);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
            assertThat(deliveryStatus(bot.id()).get("last_error_code"))
                    .isEqualTo("RATE_LIMITED");
        });
        java.time.Instant afterRun = java.time.Instant.now();
        OffsetDateTime persisted = jdbcTemplate.queryForObject(
                "SELECT next_retry_at FROM bot_dispatch_config WHERE bot_id = ?",
                OffsetDateTime.class, bot.id());
        assertThat(persisted).isNotNull();
        java.time.Instant next = persisted.toInstant();
        assertThat(next).isAfterOrEqualTo(beforeRun.plusSeconds(299));
        assertThat(next).isBeforeOrEqualTo(afterRun.plusSeconds(301));
        assertThat(Duration.between(beforeRun, next).toSeconds()).isBetween(298L, 301L);

        markDueNow(bot.id(), updateId);
        worker.runOnce();
        awaitRequest(2);
        awaitUpdateState(bot.id(), updateId, "ACKED");
        assertThat(updateAttempts(bot.id(), updateId)).isEqualTo(2);
        assertThat(deliveryStatus(bot.id()).get("last_error_code")).isNull();
    }

    @Test
    void redirectIsNotFollowedAndFailsFencedWithSafeStatus() throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "redirect_bot", "Redirect Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "redirect me");
        long updateId = updateIdFor(bot.id(), source);
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/redirect"), SECRET);

        worker.runOnce();
        awaitRequest(1);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
            assertThat(deliveryStatus(bot.id()).get("last_error_code"))
                    .isEqualTo("REDIRECT_BLOCKED");
        });
        assertThat(SyntheticWebhook.requests()).hasSize(1);
        assertThat(SyntheticWebhook.requests().getFirst().path()).isEqualTo("/redirect");
        assertThat(SyntheticWebhook.requests())
                .noneMatch(request -> "/redirected".equals(request.path()));
        assertThat(deliveryStatus(bot.id()).get("last_success_at")).isNull();
    }

    @Test
    void dnsFailureBeforeAdmissionRetriesWithoutHttpAndRecovers() throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "dnsfail_bot", "DnsFail Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "dns prep");
        long updateId = updateIdFor(bot.id(), source);
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hook"), SECRET);

        SyntheticWebhook.failHost(SyntheticWebhook.HOST);
        worker.runOnce();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
            assertThat(deliveryStatus(bot.id()).get("last_error_code")).isEqualTo("DNS_FAILED");
        });
        assertThat(SyntheticWebhook.requests()).isEmpty();
        assertThat(updateAttempts(bot.id(), updateId)).isEqualTo(1);
        assertThat(deliveryStatus(bot.id()).get("last_success_at")).isNull();

        SyntheticWebhook.allowHost(SyntheticWebhook.HOST);
        markDueNow(bot.id(), updateId);
        worker.runOnce();
        awaitRequest(1);
        awaitUpdateState(bot.id(), updateId, "ACKED");
        assertThat(updateAttempts(bot.id(), updateId)).isEqualTo(2);
    }

    @Test
    void tlsFailureFailsClosedWithoutAckOrReceiverHttp() throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "tlsfail_bot", "TlsFail Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "tls check");
        long updateId = updateIdFor(bot.id(), source);
        setOwnerWebhook(owner, bot, SyntheticWebhook.mismatchUrl("/hook"), SECRET);

        worker.runOnce();
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
            assertThat(deliveryStatus(bot.id()).get("last_error_code")).isEqualTo("TLS_FAILED");
        });
        assertThat(SyntheticWebhook.requests()).isEmpty();
        assertThat(updateAttempts(bot.id(), updateId)).isEqualTo(1);
        assertThat(deliveryStatus(bot.id()).get("last_success_at")).isNull();
    }

    @Test
    void timeoutCancelsBoundedRequestAndRetries() throws Exception {
        deliveryProperties.getHttp().setReadTimeoutMs(250);
        deliveryProperties.getHttp().setTotalTimeoutMs(600);
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "timeout_bot", "Timeout Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "timeout me");
        long updateId = updateIdFor(bot.id(), source);
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hang"), SECRET);

        try {
            worker.runOnce();
            assertThat(SyntheticWebhook.awaitHttpHold(5)).isTrue();
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
                assertThat(deliveryStatus(bot.id()).get("last_error_code"))
                        .isEqualTo("TIMEOUT");
            });
            assertThat(updateAttempts(bot.id(), updateId)).isEqualTo(1);
            assertThat(deliveryStatus(bot.id()).get("last_success_at")).isNull();
        } finally {
            SyntheticWebhook.releaseHttpHold();
        }
    }

    @Test
    void restartHonorsActiveLeaseThenReclaimsExpiredLeaseAndOldLeaseIsStale() throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "restart_bot", "Restart Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "restart proof");
        long updateId = updateIdFor(bot.id(), source);
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hook"), SECRET);

        UUID oldLease = UUID.randomUUID();
        jdbcTemplate.update("""
                UPDATE bot_updates
                SET state = 'CLAIMED', lease_id = ?,
                    lease_until = now() + interval '30 seconds',
                    attempts = 1, claim_generation = 5
                WHERE bot_id = ? AND update_id = ?
                """, oldLease, bot.id(), updateId);
        long deliveryGeneration = jdbcTemplate.queryForObject(
                "SELECT delivery_generation FROM bots WHERE id = ?", Long.class, bot.id());

        // An active lease from a crashed/restarted worker is preserved, never skipped.
        assertThat(worker.runOnce()).isZero();
        assertThat(SyntheticWebhook.requests()).isEmpty();
        assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("CLAIMED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT lease_id FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                UUID.class, bot.id(), updateId)).isEqualTo(oldLease);

        // Once the lease expires, the live worker reclaims the same head.
        jdbcTemplate.update("""
                UPDATE bot_updates
                SET lease_until = now() - interval '1 second'
                WHERE bot_id = ? AND update_id = ?
                """, bot.id(), updateId);
        worker.runOnce();
        awaitRequest(1);
        awaitUpdateState(bot.id(), updateId, "ACKED");
        assertThat(updateAttempts(bot.id(), updateId)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT claim_generation FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                Long.class, bot.id(), updateId)).isEqualTo(6L);

        // A stale old lease/claim generation cannot ACK, retry or drop.
        assertThat(updates.ack(bot.id(), updateId, oldLease, 5, deliveryGeneration)).isZero();
        assertThat(updates.retry(bot.id(), updateId, oldLease, 5, deliveryGeneration,
                java.time.Instant.now())).isZero();
        assertThat(updates.dropClaimed(bot.id(), updateId, oldLease, 5, deliveryGeneration,
                "stale")).isZero();
    }

    @Test
    void pollingModeMissingSecretMissingKeyAndSuspendedOwnerNeverClaimOrDeliver()
            throws Exception {
        Actor owner = newUser("Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        IssuedBot bot = createOwnedExternalBot(owner, "eligibility_bot", "Eligibility Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "eligibility");
        long updateId = updateIdFor(bot.id(), source);

        // POLLING mode: the webhook worker never claims the row.
        assertThat(worker.runOnce()).isZero();
        assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
        assertThat(updateAttempts(bot.id(), updateId)).isZero();
        assertThat(SyntheticWebhook.requests()).isEmpty();

        // WEBHOOK mode without a secret fails closed and preserves pending.
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hook"), SECRET);
        mockMvc.perform(put("/api/v1/bots/me/" + bot.id() + "/webhook")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"" + SyntheticWebhook.url("/hook")
                                + "\",\"secretAction\":\"CLEAR\"}"))
                .andExpect(status().isOk());
        assertThat(worker.runOnce()).isZero();
        assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
        assertThat(updateAttempts(bot.id(), updateId)).isZero();
        assertThat(SyntheticWebhook.requests()).isEmpty();

        // Secret restored, but deployment key missing: worker fails closed.
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hook"), SECRET);
        String savedKey = deliveryProperties.getEncryption().getKey();
        deliveryProperties.getEncryption().setKey("");
        try {
            assertThat(worker.runOnce()).isZero();
        } finally {
            deliveryProperties.getEncryption().setKey(savedKey);
        }
        assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
        assertThat(updateAttempts(bot.id(), updateId)).isZero();
        assertThat(SyntheticWebhook.requests()).isEmpty();

        // Suspended owner is not eligible; pending stays durable.
        jdbcTemplate.update("UPDATE users SET suspended_at = now() WHERE id = ?", owner.id());
        try {
            assertThat(worker.runOnce()).isZero();
        } finally {
            jdbcTemplate.update(
                    "UPDATE users SET suspended_at = NULL, suspended_reason = NULL WHERE id = ?",
                    owner.id());
        }
        assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
        assertThat(updateAttempts(bot.id(), updateId)).isZero();
        assertThat(SyntheticWebhook.requests()).isEmpty();

        // Restored eligibility delivers the preserved pending update.
        worker.runOnce();
        awaitRequest(1);
        awaitUpdateState(bot.id(), updateId, "ACKED");
    }

    @Test
    void testWebhookEndpointSendsSignedPingWithoutMutatingQueueOrStatus() throws Exception {
        Actor owner = newUser("PingOwner");
        Actor alice = newUser("PingAlice");
        Actor bob = newUser("PingBob");
        IssuedBot bot = createOwnedExternalBot(owner, "ping_test_bot", "Ping Test Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "keep-pending");
        long updateId = updateIdFor(bot.id(), source);

        // Polling mode cannot be tested and does not consume the 10/min test quota.
        for (int i = 0; i < 11; i++) {
            mockMvc.perform(post("/api/v1/bots/me/" + bot.id() + "/webhook/test")
                            .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                    .andExpect(status().isBadRequest())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                            .jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }

        // Configure webhook with secret and script 200 OK ping.
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/ping"), SECRET);
        SyntheticWebhook.script("/ping",
                SyntheticWebhook.ScriptedResponse.status(200),
                SyntheticWebhook.ScriptedResponse.status(500));

        mockMvc.perform(post("/api/v1/bots/me/" + bot.id() + "/webhook/test")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.reachable").value(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.statusCode").value(200))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.errorCode").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.testedAt").isNotEmpty());

        SyntheticWebhook.CapturedWebhook ping = awaitRequest(1);
        assertThat(ping.path()).isEqualTo("/ping");
        assertThat(ping.secretHeader()).isEqualTo(SECRET);
        assertThat(ping.eventHeader()).isEqualTo("ping");
        assertThat(ping.botIdHeader()).isEqualTo(bot.id().toString());
        assertThat(ping.attemptHeader()).isEqualTo("1");
        assertThat(ping.signatureHeader()).isEqualTo(
                com.nexachat.bot.delivery.PinnedWebhookTransport.computeSignature(
                        SECRET, ping.timestampHeader(), ping.body()));
        JsonNode pingJson = objectMapper.readTree(ping.bodyText());
        assertThat(pingJson.get("event").asText()).isEqualTo("ping");
        assertThat(pingJson.get("bot_id").asText()).isEqualTo(bot.id().toString());
        assertThat(pingJson.get("timestamp").asLong()).isPositive();

        // Failing test returns reachable=false without mutating queue or delivery status.
        mockMvc.perform(post("/api/v1/bots/me/" + bot.id() + "/webhook/test")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.reachable").value(false))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.statusCode").value(500))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.errorCode").value("HTTP_ERROR"));

        assertThat(botUpdateState(bot.id(), updateId)).isEqualTo("READY");
        Map<String, Object> status = deliveryStatus(bot.id());
        assertThat(status.get("last_success_at")).isNull();
        assertThat(status.get("last_error_at")).isNull();
        assertThat(status.get("last_error_code")).isNull();

        // Missing encryption key fails closed with 503.
        String savedKey = deliveryProperties.getEncryption().getKey();
        deliveryProperties.getEncryption().setKey("");
        try {
            mockMvc.perform(post("/api/v1/bots/me/" + bot.id() + "/webhook/test")
                            .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                            .jsonPath("$.error.code").value("BOT_WEBHOOK_KEY_MISSING"));
        } finally {
            deliveryProperties.getEncryption().setKey(savedKey);
        }

        // Admin-disabled bot is rejected with 403 and exposed on OwnerBotDto.
        Actor admin = newUser("PingAdmin");
        jdbcTemplate.update("""
                UPDATE bots SET enabled = FALSE, admin_disabled_at = now(),
                    admin_disabled_by = ?, admin_disabled_reason = 'policy violation'
                WHERE id = ?
                """, admin.id(), bot.id());
        mockMvc.perform(get("/api/v1/bots/me/" + bot.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.adminDisabled").value(true))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.adminDisabledReason").value("policy violation"));
        mockMvc.perform(post("/api/v1/bots/me/" + bot.id() + "/webhook/test")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isForbidden())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.error.code").value("BOT_UNAVAILABLE"));
    }

    @Test
    void configChangeResetsBackoffAndSwitchToPollingClearsStaleStatus() throws Exception {
        Actor owner = newUser("ResetOwner");
        Actor alice = newUser("ResetAlice");
        Actor bob = newUser("ResetBob");
        IssuedBot bot = createOwnedExternalBot(owner, "reset_hook_bot", "Reset Hook Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        installExternalBot(alice, chat, bot.username());
        UUID source = sendPingCommand(chat, alice, bot.username(), "retry-me");
        long updateId = updateIdFor(bot.id(), source);

        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hook"), SECRET);
        jdbcTemplate.update("""
                UPDATE bot_updates SET next_attempt_at = now() + interval '300 seconds'
                WHERE bot_id = ? AND update_id = ?
                """, bot.id(), updateId);
        jdbcTemplate.update("""
                UPDATE bot_dispatch_config
                SET last_error_at = now(), last_error_code = 'HTTP_ERROR',
                    next_retry_at = now() + interval '300 seconds'
                WHERE bot_id = ?
                """, bot.id());

        // Replacing webhook clears stale error columns and resets backoff immediately.
        setOwnerWebhook(owner, bot, SyntheticWebhook.url("/hook"), SECRET);
        Map<String, Object> afterRepair = deliveryStatus(bot.id());
        assertThat(afterRepair.get("last_error_at")).isNull();
        assertThat(afterRepair.get("last_error_code")).isNull();
        assertThat(afterRepair.get("next_retry_at")).isNull();
        assertThat(worker.runOnce()).isEqualTo(1);
        awaitUpdateState(bot.id(), updateId, "ACKED");

        // Deleting webhook clears stale last_success_at / error status on POLLING switch.
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/bots/me/" + bot.id() + "/webhook")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.mode").value("POLLING"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.lastSuccessAt").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.lastErrorAt").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .jsonPath("$.lastErrorCode").doesNotExist());
    }

    // ------------------------------------------------------------------ helpers

    private long updateIdFor(UUID botId, UUID sourceMessageId) {
        return jdbcTemplate.queryForObject("""
                SELECT update_id FROM bot_updates WHERE bot_id = ? AND source_message_id = ?
                """, Long.class, botId, sourceMessageId);
    }

    private void markDueNow(UUID botId, long updateId) {
        jdbcTemplate.update("""
                UPDATE bot_updates SET next_attempt_at = now() - interval '1 second'
                WHERE bot_id = ? AND update_id = ?
                """, botId, updateId);
    }

    private SyntheticWebhook.CapturedWebhook awaitRequest(int count) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(SyntheticWebhook.requests()).hasSizeGreaterThanOrEqualTo(count));
        return SyntheticWebhook.requests().get(count - 1);
    }

    private void awaitUpdateState(UUID botId, long updateId, String expected) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(botUpdateState(botId, updateId)).isEqualTo(expected));
    }

    private Map<String, Object> deliveryStatus(UUID botId) {
        return jdbcTemplate.queryForMap("""
                SELECT last_success_at, last_error_at, last_error_code, next_retry_at
                FROM bot_dispatch_config WHERE bot_id = ?
                """, botId);
    }
}
