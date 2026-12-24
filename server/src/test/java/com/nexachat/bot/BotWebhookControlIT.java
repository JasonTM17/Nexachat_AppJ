package com.nexachat.bot;


import com.nexachat.bot.repository.BotDeliveryRepository;
import com.nexachat.bot.repository.BotUpdateRepository;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.bot.delivery.BotDeliveryProperties;
import com.nexachat.bot.delivery.WebhookDestinationPolicy;
import com.nexachat.bot.delivery.WebhookSecretCipher;
import com.nexachat.bot.dto.BotApiDtos;
import com.nexachat.bot.dto.BotOwnerDtos;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.lang.reflect.Constructor;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real PostgreSQL + HTTP evidence for plan 03-09 Task 2: owner PUT/DELETE
 * webhook and GET delivery routes plus Bot API setWebhook/deleteWebhook/
 * getWebhookInfo with exact frozen fields, encrypted secret actions, current
 * owner/token/generation fences, exclusive poll invalidation, retain/drop
 * semantics, safe status projection, 64 KiB webhook body bound distinct from
 * the 512 KiB command bound, and missing-key 503 while poll/send stay usable.
 *
 * <p>The destination policy still runs the production URL/HTTPS/IDN/address
 * validation; only its DNS lookup is replaced with a synthetic public-answer
 * map through the package-private test seam. No HTTP receiver or worker is
 * stubbed or contacted: configuration must not perform any HTTP side effect.</p>
 */
@Import(BotWebhookControlIT.SyntheticDnsPolicyConfiguration.class)
class BotWebhookControlIT extends BotTestSupport {

    private static final String OWNER_PATH = "/api/v1/bots/me";
    private static final String BOT_API = "/api/v1/bot-api";
    private static final String TOKEN_HEADER = "X-NexaChat-Bot-Token";
    private static final String IDEMPOTENCY = "Idempotency-Key";

    private static final String HOST_ONE = "webhook.receiver-nexachat.com";
    private static final String HOST_TWO = "second.receiver-nexachat.com";
    private static final String HOST_MISSING = "missing.receiver-nexachat.com";
    private static final String URL_ONE = "https://" + HOST_ONE + "/hook";
    private static final String URL_TWO = "https://" + HOST_TWO + "/hook";

    private static final String SECRET_ONE = "secret_ONE-abc_123";
    private static final String SECRET_TWO = "secret_TWO-xyz_987";
    private static final String SECRET_THREE = "secret_THREE-qwe_456";
    private static final String TEST_KEY = syntheticKey();
    private static final String BUILTIN_BOT_ID = "00000000-0000-4000-8000-000000000001";

    private static final InetAddress PUBLIC_IPV4 = publicAddress("93.184.216.34");
    private static final Map<String, List<InetAddress>> SYNTHETIC_ANSWERS = Map.of(
            HOST_ONE, List.of(PUBLIC_IPV4),
            HOST_TWO, List.of(PUBLIC_IPV4));
    private static final AtomicInteger DNS_LOOKUPS = new AtomicInteger();

    @Autowired
    private BotDeliveryProperties deliveryProperties;
    @Autowired
    private WebhookSecretCipher cipher;
    @Autowired
    private BotDeliveryRepository deliveryRepository;
    @Autowired
    private BotUpdateRepository updateRepository;

    private record Issued(UUID id, String username, String token) {
    }

    private record StoredDelivery(String mode, String url, byte[] ciphertext, byte[] nonce,
                                  Integer keyVersion, UUID pollLeaseId, OffsetDateTime lastSuccessAt,
                                  OffsetDateTime lastErrorAt, String lastErrorCode,
                                  OffsetDateTime nextRetryAt) {
    }

    /** Synthetic DNS policy bean replacing only the resolver; validation stays production. */
    @TestConfiguration(proxyBeanMethods = false)
    static class SyntheticDnsPolicyConfiguration {
        @Bean
        @Primary
        WebhookDestinationPolicy syntheticWebhookDestinationPolicy() {
            WebhookDestinationPolicy.DnsLookup lookup = host -> {
                DNS_LOOKUPS.incrementAndGet();
                List<InetAddress> answers = SYNTHETIC_ANSWERS.get(host);
                if (answers == null) {
                    throw new UnknownHostException(host);
                }
                return answers;
            };
            try {
                Constructor<WebhookDestinationPolicy> constructor = WebhookDestinationPolicy.class
                        .getDeclaredConstructor(WebhookDestinationPolicy.DnsLookup.class, int.class);
                constructor.setAccessible(true);
                return constructor.newInstance(lookup, WebhookDestinationPolicy.MAX_DNS_ANSWERS);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("synthetic DNS policy seam unavailable", failure);
            }
        }
    }

    @BeforeEach
    void configureDeliveryTestKey() {
        deliveryProperties.getEncryption().setKey(TEST_KEY);
        deliveryProperties.getEncryption().setKeyVersion(1);
        DNS_LOOKUPS.set(0);
    }

    // --------------------------------------------------------------- helpers

    private static String syntheticKey() {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (i + 41);
        }
        return Base64.getEncoder().encodeToString(key);
    }

    private static InetAddress publicAddress(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (UnknownHostException failure) {
            throw new IllegalStateException("invalid public test address", failure);
        }
    }

    private Issued createBot(Actor owner, String username, String displayName) throws Exception {
        Map<String, Object> body = Map.of(
                "username", username,
                "displayName", displayName,
                "description", "Webhook control test bot");
        MvcResult result = mockMvc.perform(post(OWNER_PATH)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .header(IDEMPOTENCY, UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode node = json(result);
        return new Issued(UUID.fromString(node.get("bot").get("id").asText()), username,
                node.get("token").asText());
    }

    private String rotateToken(Actor owner, UUID botId) throws Exception {
        MvcResult result = mockMvc.perform(post(OWNER_PATH + "/" + botId + "/token/rotate")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .header(IDEMPOTENCY, UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andReturn();
        return json(result).get("token").asText();
    }

    private ResultActions ownerPutWebhook(Actor owner, UUID botId, String json) throws Exception {
        return mockMvc.perform(put(OWNER_PATH + "/" + botId + "/webhook")
                .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private ResultActions ownerDeleteWebhook(Actor owner, UUID botId, String query)
            throws Exception {
        return mockMvc.perform(delete(OWNER_PATH + "/" + botId + "/webhook" + query)
                .header(HttpHeaders.AUTHORIZATION, bearer(owner)));
    }

    private ResultActions ownerDelivery(Actor owner, UUID botId) throws Exception {
        return mockMvc.perform(get(OWNER_PATH + "/" + botId + "/delivery")
                .header(HttpHeaders.AUTHORIZATION, bearer(owner)));
    }

    private ResultActions botPost(String token, String method, String json) throws Exception {
        return mockMvc.perform(post(BOT_API + "/" + method)
                .header(TOKEN_HEADER, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private static String replaceBody(String url, String secret) {
        return "{\"url\":\"" + url + "\",\"secretAction\":\"REPLACE\",\"secretToken\":\""
                + secret + "\"}";
    }

    private static String keepBody(String url) {
        return "{\"url\":\"" + url + "\",\"secretAction\":\"KEEP\"}";
    }

    private static String clearBody(String url) {
        return "{\"url\":\"" + url + "\",\"secretAction\":\"CLEAR\"}";
    }

    private static String botSetWebhookBody(String url, String secret) {
        if (secret == null) {
            return "{\"url\":\"" + url + "\"}";
        }
        return "{\"url\":\"" + url + "\",\"secret_token\":\"" + secret + "\"}";
    }

    private void setPingCommand(Issued bot) throws Exception {
        botPost(bot.token(), "setMyCommands",
                "{\"commands\":[{\"command\":\"ping\",\"description\":\"Ping command\","
                        + "\"usage_suffix\":\" <text>\"}]}")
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
        String text = "/ping@" + username
                + (arguments == null || arguments.isEmpty() ? "" : " " + arguments);
        MvcResult result = sendText(chat, sender, UUID.randomUUID(), text)
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(json(result).get("id").asText());
    }

    private ResultActions sendBotReply(String token, UUID chatId, String text, long updateId,
                                       UUID sourceId, UUID clientId) throws Exception {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("chat_id", chatId);
        body.put("text", text);
        body.put("source_update_id", updateId);
        body.put("reply_to_message_id", sourceId);
        body.put("client_message_id", clientId);
        return botPost(token, "sendMessage", objectMapper.writeValueAsString(body));
    }

    private StoredDelivery deliveryRow(UUID botId) {
        List<StoredDelivery> rows = jdbcTemplate.query("""
                SELECT mode, webhook_url, webhook_secret_ciphertext, webhook_secret_nonce,
                       webhook_key_version, poll_lease_id, last_success_at, last_error_at,
                       last_error_code, next_retry_at
                FROM bot_dispatch_config
                WHERE bot_id = ?
                """, (rs, rowNum) -> new StoredDelivery(
                rs.getString("mode"),
                rs.getString("webhook_url"),
                rs.getBytes("webhook_secret_ciphertext"),
                rs.getBytes("webhook_secret_nonce"),
                rs.getObject("webhook_key_version") == null
                        ? null : rs.getInt("webhook_key_version"),
                rs.getObject("poll_lease_id", UUID.class),
                rs.getObject("last_success_at", OffsetDateTime.class),
                rs.getObject("last_error_at", OffsetDateTime.class),
                rs.getString("last_error_code"),
                rs.getObject("next_retry_at", OffsetDateTime.class)), botId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private long botGeneration(UUID botId) {
        Long generation = jdbcTemplate.queryForObject(
                "SELECT delivery_generation FROM bots WHERE id = ?", Long.class, botId);
        return generation == null ? 0L : generation;
    }

    private long credentialGeneration(UUID botId) {
        Long generation = jdbcTemplate.queryForObject(
                "SELECT credential_generation FROM bots WHERE id = ?", Long.class, botId);
        return generation == null ? 0L : generation;
    }

    private String updateState(UUID botId, long updateId) {
        return jdbcTemplate.queryForObject(
                "SELECT state FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                String.class, botId, updateId);
    }

    private String dropReason(UUID botId, long updateId) {
        return jdbcTemplate.queryForObject(
                "SELECT drop_reason FROM bot_updates WHERE bot_id = ? AND update_id = ?",
                String.class, botId, updateId);
    }

    private static String paddedTo(String json, int totalBytes) {
        int base = json.getBytes(StandardCharsets.UTF_8).length;
        assertThat(base).isLessThanOrEqualTo(totalBytes);
        return json + " ".repeat(totalBytes - base);
    }

    // ---------------------------------------------- owner control/encryption

    @Test
    void ownerConfiguresEncryptsKeepsReplacesClearsAndDeletesCurrentMode() throws Exception {
        Actor owner = newUser("Hook Owner");
        Issued bot = createBot(owner, "hook_ctrl_bot", "Hook Ctrl Bot");

        ownerDelivery(owner, bot.id())
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(jsonPath("$.mode").value("POLLING"))
                .andExpect(jsonPath("$.url").value(nullValue()))
                .andExpect(jsonPath("$.secretConfigured").value(false))
                .andExpect(jsonPath("$.pendingUpdateCount").value(0))
                .andExpect(jsonPath("$.inFlightCount").value(0))
                .andExpect(jsonPath("$.lastSuccessAt").value(nullValue()))
                .andExpect(jsonPath("$.lastErrorAt").value(nullValue()))
                .andExpect(jsonPath("$.lastErrorCode").value(nullValue()))
                .andExpect(jsonPath("$.nextRetryAt").value(nullValue()))
                .andExpect(jsonPath("$.generation").value(0));

        // First configuration needs a secret; bot API omitted secret also fails.
        ownerPutWebhook(owner, bot.id(), "{\"url\":\"" + URL_ONE + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        ownerPutWebhook(owner, bot.id(), keepBody(URL_ONE))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        botPost(bot.token(), "setWebhook", botSetWebhookBody(URL_ONE, null))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        MvcResult badSecret = ownerPutWebhook(owner, bot.id(),
                replaceBody(URL_ONE, "bad secret!"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andReturn();
        assertThat(badSecret.getResponse().getContentAsString()).doesNotContain("bad secret!");
        assertThat(deliveryRow(bot.id()).mode()).isEqualTo("POLLING");
        assertThat(botGeneration(bot.id())).isZero();

        Logger nexachatLog = (Logger) LoggerFactory.getLogger("com.nexachat");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        nexachatLog.addAppender(appender);
        MvcResult configured;
        try {
            configured = ownerPutWebhook(owner, bot.id(), replaceBody(URL_ONE, SECRET_ONE))
                    .andExpect(status().isOk())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.mode").value("WEBHOOK"))
                    .andExpect(jsonPath("$.url").value(URL_ONE))
                    .andExpect(jsonPath("$.secretConfigured").value(true))
                    .andExpect(jsonPath("$.pendingUpdateCount").value(0))
                    .andExpect(jsonPath("$.inFlightCount").value(0))
                    .andExpect(jsonPath("$.generation").value(1))
                    .andReturn();
        } finally {
            nexachatLog.detachAppender(appender);
        }
        assertThat(configured.getResponse().getContentAsString()).doesNotContain(SECRET_ONE);
        assertThat(appender.list).allSatisfy(event ->
                assertThat(event.getFormattedMessage()).doesNotContain(SECRET_ONE));

        StoredDelivery first = deliveryRow(bot.id());
        assertThat(first.mode()).isEqualTo("WEBHOOK");
        assertThat(first.url()).isEqualTo(URL_ONE);
        assertThat(first.ciphertext()).isNotNull();
        assertThat(first.nonce()).hasSize(WebhookSecretCipher.NONCE_BYTES);
        assertThat(first.keyVersion()).isEqualTo(1);
        assertThat(first.ciphertext()).hasSize(SECRET_ONE.getBytes(StandardCharsets.UTF_8).length
                + WebhookSecretCipher.TAG_BITS / 8);
        assertThat(new String(first.ciphertext(), StandardCharsets.UTF_8)).doesNotContain(SECRET_ONE);
        assertThat(cipher.decrypt(bot.id(), first.keyVersion(), first.ciphertext(), first.nonce()))
                .contains(SECRET_ONE);
        // No HTTP side effect at configuration: no delivery attempt/status was written.
        assertThat(first.lastSuccessAt()).isNull();
        assertThat(first.lastErrorAt()).isNull();
        assertThat(first.lastErrorCode()).isNull();
        assertThat(first.nextRetryAt()).isNull();
        assertThat(first.pollLeaseId()).isNull();
        assertThat(DNS_LOOKUPS.get()).isGreaterThanOrEqualTo(1);
        String rawRow = jdbcTemplate.queryForObject(
                "SELECT row_to_json(d)::text FROM bot_dispatch_config d WHERE d.bot_id = ?",
                String.class, bot.id());
        assertThat(rawRow).doesNotContain(SECRET_ONE);

        botPost(bot.token(), "getWebhookInfo", "{}")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result.url").value(URL_ONE))
                .andExpect(jsonPath("$.result.pending_update_count").value(0))
                .andExpect(jsonPath("$.result.max_connections").value(1))
                .andExpect(jsonPath("$.result.secret_configured").value(true))
                .andExpect(jsonPath("$.result.generation").value(1))
                .andExpect(jsonPath("$.result.last_error_date").doesNotExist())
                .andExpect(jsonPath("$.result.last_error_message").doesNotExist());

        // Owner KEEP keeps the encrypted secret bytes and bumps generation.
        int lookupsBeforeKeep = DNS_LOOKUPS.get();
        ownerPutWebhook(owner, bot.id(), keepBody(URL_TWO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"))
                .andExpect(jsonPath("$.url").value(URL_TWO))
                .andExpect(jsonPath("$.secretConfigured").value(true))
                .andExpect(jsonPath("$.generation").value(2));
        assertThat(DNS_LOOKUPS.get()).isGreaterThan(lookupsBeforeKeep);
        StoredDelivery kept = deliveryRow(bot.id());
        assertThat(kept.ciphertext()).isEqualTo(first.ciphertext());
        assertThat(kept.nonce()).isEqualTo(first.nonce());
        assertThat(kept.keyVersion()).isEqualTo(1);

        // KEEP with a supplied secret is rejected and leaves generation untouched.
        ownerPutWebhook(owner, bot.id(),
                "{\"url\":\"" + URL_TWO + "\",\"secretAction\":\"KEEP\",\"secretToken\":\""
                        + SECRET_THREE + "\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        assertThat(botGeneration(bot.id())).isEqualTo(2);

        ownerPutWebhook(owner, bot.id(), replaceBody(URL_TWO, SECRET_TWO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"))
                .andExpect(jsonPath("$.secretConfigured").value(true))
                .andExpect(jsonPath("$.generation").value(3));
        StoredDelivery replaced = deliveryRow(bot.id());
        assertThat(replaced.ciphertext()).isNotEqualTo(first.ciphertext());
        assertThat(replaced.nonce()).isNotEqualTo(first.nonce());
        assertThat(cipher.decrypt(bot.id(), replaced.keyVersion(), replaced.ciphertext(),
                replaced.nonce())).contains(SECRET_TWO);

        ownerPutWebhook(owner, bot.id(), clearBody(URL_TWO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"))
                .andExpect(jsonPath("$.url").value(URL_TWO))
                .andExpect(jsonPath("$.secretConfigured").value(false))
                .andExpect(jsonPath("$.generation").value(4));
        StoredDelivery cleared = deliveryRow(bot.id());
        assertThat(cleared.ciphertext()).isNull();
        assertThat(cleared.nonce()).isNull();
        assertThat(cleared.keyVersion()).isNull();
        botPost(bot.token(), "getWebhookInfo", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.secret_configured").value(false))
                .andExpect(jsonPath("$.result.url").value(URL_TWO));

        // Bot API provided secret replaces, omitted secret keeps, empty url deletes.
        MvcResult botConfigured = botPost(bot.token(), "setWebhook",
                botSetWebhookBody(URL_ONE, SECRET_THREE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result").value(true))
                .andReturn();
        assertThat(botConfigured.getResponse().getContentAsString()).doesNotContain(SECRET_THREE);
        StoredDelivery botSet = deliveryRow(bot.id());
        assertThat(botSet.mode()).isEqualTo("WEBHOOK");
        assertThat(botSet.url()).isEqualTo(URL_ONE);
        assertThat(botSet.keyVersion()).isEqualTo(1);
        assertThat(cipher.decrypt(bot.id(), botSet.keyVersion(), botSet.ciphertext(),
                botSet.nonce())).contains(SECRET_THREE);
        assertThat(botGeneration(bot.id())).isEqualTo(5);

        botPost(bot.token(), "setWebhook", botSetWebhookBody(URL_TWO, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        StoredDelivery botKept = deliveryRow(bot.id());
        assertThat(botKept.url()).isEqualTo(URL_TWO);
        assertThat(botKept.ciphertext()).isEqualTo(botSet.ciphertext());
        assertThat(botKept.nonce()).isEqualTo(botSet.nonce());
        assertThat(botGeneration(bot.id())).isEqualTo(6);

        MvcResult botBadSecret = botPost(bot.token(), "setWebhook",
                botSetWebhookBody(URL_ONE, "white space!"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andReturn();
        assertThat(botBadSecret.getResponse().getContentAsString()).doesNotContain("white space!");
        botPost(bot.token(), "setWebhook",
                "{\"url\":\"" + URL_ONE + "\",\"secretToken\":\"x\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FIELD"));
        assertThat(botGeneration(bot.id())).isEqualTo(6);

        botPost(bot.token(), "setWebhook", "{\"url\":\"\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result").value(true));
        StoredDelivery deleted = deliveryRow(bot.id());
        assertThat(deleted.mode()).isEqualTo("POLLING");
        assertThat(deleted.url()).isNull();
        assertThat(deleted.ciphertext()).isNull();
        assertThat(deleted.nonce()).isNull();
        assertThat(deleted.keyVersion()).isNull();
        assertThat(botGeneration(bot.id())).isEqualTo(7);
        botPost(bot.token(), "getWebhookInfo", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.url").value(""))
                .andExpect(jsonPath("$.result.secret_configured").value(false))
                .andExpect(jsonPath("$.result.generation").value(7));

        // Bot API deleteWebhook returns to POLLING and bumps generation.
        ownerPutWebhook(owner, bot.id(), replaceBody(URL_ONE, SECRET_ONE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generation").value(8));
        botPost(bot.token(), "deleteWebhook", "{}")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result").value(true));
        assertThat(deliveryRow(bot.id()).mode()).isEqualTo("POLLING");
        assertThat(deliveryRow(bot.id()).url()).isNull();
        assertThat(botGeneration(bot.id())).isEqualTo(9);

        // Owner DELETE webhook returns POLLING with a fresh generation too.
        ownerPutWebhook(owner, bot.id(), replaceBody(URL_ONE, SECRET_ONE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.generation").value(10));
        ownerDeleteWebhook(owner, bot.id(), "")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.mode").value("POLLING"))
                .andExpect(jsonPath("$.url").value(nullValue()))
                .andExpect(jsonPath("$.secretConfigured").value(false))
                .andExpect(jsonPath("$.generation").value(11));
        assertThat(deliveryRow(bot.id()).mode()).isEqualTo("POLLING");
        assertThat(deliveryRow(bot.id()).pollLeaseId()).isNull();
    }

    // ------------------------------------ isolation/current token/delete bot

    @Test
    void ownerIsolationCurrentTokenRevokeRetainsConfigAndDeleteClearsSecret()
            throws Exception {
        Actor ownerA = newUser("Owner A");
        Actor ownerB = newUser("Owner B");
        Issued bot = createBot(ownerA, "isolated_bot", "Isolated Bot");

        // Another owner cannot configure, delete or read the bot; no DNS side effect.
        ownerPutWebhook(ownerB, bot.id(), replaceBody(URL_ONE, SECRET_ONE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        ownerDeleteWebhook(ownerB, bot.id(), "")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        ownerDelivery(ownerB, bot.id())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        ownerPutWebhook(ownerA, UUID.fromString(BUILTIN_BOT_ID),
                replaceBody(URL_ONE, SECRET_ONE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        ownerPutWebhook(ownerA, UUID.randomUUID(), replaceBody(URL_ONE, SECRET_ONE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        assertThat(DNS_LOOKUPS.get()).isZero();
        assertThat(deliveryRow(bot.id()).mode()).isEqualTo("POLLING");
        assertThat(deliveryRow(UUID.fromString(BUILTIN_BOT_ID)).mode()).isEqualTo("POLLING");

        // Human JWT and bot token never cross the security chains.
        mockMvc.perform(post(BOT_API + "/setWebhook")
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(botSetWebhookBody(URL_ONE, SECRET_ONE)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        mockMvc.perform(post(BOT_API + "/setWebhook")
                        .header(TOKEN_HEADER, ownerA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(botSetWebhookBody(URL_ONE, SECRET_ONE)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        mockMvc.perform(post(BOT_API + "/setWebhook")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bot.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(botSetWebhookBody(URL_ONE, SECRET_ONE)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        mockMvc.perform(get(OWNER_PATH + "/" + bot.id() + "/delivery")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bot.token()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("TOKEN_INVALID"));

        ownerPutWebhook(ownerA, bot.id(), replaceBody(URL_ONE, SECRET_ONE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"))
                .andExpect(jsonPath("$.generation").value(1));

        // Rotation invalidates the old token and fences the delivery generation.
        String rotatedToken = rotateToken(ownerA, bot.id());
        assertThat(botGeneration(bot.id())).isEqualTo(2);
        botPost(bot.token(), "setWebhook", botSetWebhookBody(URL_TWO, SECRET_TWO))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        botPost(bot.token(), "getWebhookInfo", "{}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        botPost(rotatedToken, "getWebhookInfo", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.url").value(URL_ONE))
                .andExpect(jsonPath("$.result.secret_configured").value(true))
                .andExpect(jsonPath("$.result.generation").value(2));

        // Revoking the token retains encrypted config while blocking Bot API.
        mockMvc.perform(delete(OWNER_PATH + "/" + bot.id() + "/token")
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delivery.mode").value("WEBHOOK"))
                .andExpect(jsonPath("$.delivery.secretConfigured").value(true))
                .andExpect(jsonPath("$.delivery.generation").value(3));
        botPost(rotatedToken, "setWebhook", botSetWebhookBody(URL_TWO, SECRET_TWO))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        botPost(rotatedToken, "getWebhookInfo", "{}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
        ownerDelivery(ownerA, bot.id())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"))
                .andExpect(jsonPath("$.url").value(URL_ONE))
                .andExpect(jsonPath("$.secretConfigured").value(true))
                .andExpect(jsonPath("$.generation").value(3));
        assertThat(deliveryRow(bot.id()).ciphertext()).isNotNull();

        // Deleting a bot clears delivery config/secret and invalidates its token.
        Issued doomed = createBot(ownerA, "doomed_hook_bot", "Doomed Hook Bot");
        ownerPutWebhook(ownerA, doomed.id(), replaceBody(URL_ONE, SECRET_TWO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"));
        assertThat(deliveryRow(doomed.id()).ciphertext()).isNotNull();
        mockMvc.perform(delete(OWNER_PATH + "/" + doomed.id())
                        .header(HttpHeaders.AUTHORIZATION, bearer(ownerA)))
                .andExpect(status().isNoContent());
        assertThat(deliveryRow(doomed.id())).isNull();
        ownerDelivery(ownerA, doomed.id())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BOT_NOT_FOUND"));
        botPost(doomed.token(), "getWebhookInfo", "{}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BOT_TOKEN_INVALID"));
    }

    // -------------------------- exclusive poll/mode/retain/drop/fences

    @Test
    void exclusivePollGenerationFenceModeChangeAndRetainDropSemantics() throws Exception {
        Actor owner = newUser("Mode Owner");
        Actor alice = newUser("Alice");
        Actor bob = newUser("Bob");
        Issued bot = createBot(owner, "mode_ctrl_bot", "Mode Ctrl Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        install(alice, chat, "mode_ctrl_bot");
        UUID sourceOne = sendCommand(chat, alice, "mode_ctrl_bot", "first");
        UUID sourceTwo = sendCommand(chat, alice, "mode_ctrl_bot", "second");
        assertThat(updateState(bot.id(), 1L)).isEqualTo("READY");
        assertThat(updateState(bot.id(), 2L)).isEqualTo("READY");

        // Offset ACK keeps ACKED capability and leaves update 2 READY.
        botPost(bot.token(), "getUpdates", "{\"offset\":2}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].update_id").value(2));
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(updateState(bot.id(), 2L)).isEqualTo("READY");

        // Real claim makes update 2 in-flight; status reflects both counts.
        UUID claimLease = UUID.randomUUID();
        Optional<BotUpdateRepository.ClaimedUpdate> claimed = updateRepository.claimNext(
                bot.id(), claimLease, Instant.now().plusSeconds(30));
        assertThat(claimed).isPresent();
        assertThat(claimed.get().updateId()).isEqualTo(2L);
        assertThat(updateState(bot.id(), 2L)).isEqualTo("CLAIMED");
        ownerDelivery(owner, bot.id())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("POLLING"))
                .andExpect(jsonPath("$.pendingUpdateCount").value(1))
                .andExpect(jsonPath("$.inFlightCount").value(1))
                .andExpect(jsonPath("$.generation").value(0));

        long credGen = credentialGeneration(bot.id());
        BotDeliveryRepository.PollLease staleLease = deliveryRepository.acquirePollLease(
                bot.id(), credGen, null, 0);
        assertThat(deliveryRow(bot.id()).pollLeaseId()).isEqualTo(staleLease.leaseId());

        // Configuring webhook clears the poll lease, bumps generation, resets
        // unacked CLAIMED to READY and retains ACKED/pending rows.
        ownerPutWebhook(owner, bot.id(), replaceBody(URL_ONE, SECRET_ONE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"))
                .andExpect(jsonPath("$.url").value(URL_ONE))
                .andExpect(jsonPath("$.secretConfigured").value(true))
                .andExpect(jsonPath("$.pendingUpdateCount").value(1))
                .andExpect(jsonPath("$.inFlightCount").value(0))
                .andExpect(jsonPath("$.generation").value(1));
        assertThat(deliveryRow(bot.id()).pollLeaseId()).isNull();
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(updateState(bot.id(), 2L)).isEqualTo("READY");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT lease_id FROM bot_updates WHERE bot_id = ? AND update_id = 2",
                UUID.class, bot.id())).isNull();
        assertThat(deliveryRow(bot.id()).lastErrorAt()).isNull();
        assertThat(deliveryRow(bot.id()).lastSuccessAt()).isNull();

        // Stale in-flight poll cannot publish: webhook mode wins first.
        ApiException staleInWebhook = catchThrowableOfType(() -> deliveryRepository.finalCheck(
                bot.id(), credGen, staleLease.deliveryGeneration(),
                staleLease.leaseId()), ApiException.class);
        assertThat(staleInWebhook.getCode()).isEqualTo(ApiErrorCode.BOT_WEBHOOK_ACTIVE);
        botPost(bot.token(), "getUpdates", "{\"timeout\":0}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.error_code").value(409))
                .andExpect(jsonPath("$.code").value("BOT_WEBHOOK_ACTIVE"));

        // Returning to polling with retention still invalidates the stale generation.
        ownerDeleteWebhook(owner, bot.id(), "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("POLLING"))
                .andExpect(jsonPath("$.url").value(nullValue()))
                .andExpect(jsonPath("$.secretConfigured").value(false))
                .andExpect(jsonPath("$.pendingUpdateCount").value(1))
                .andExpect(jsonPath("$.generation").value(2));
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(updateState(bot.id(), 2L)).isEqualTo("READY");
        ApiException staleInPolling = catchThrowableOfType(() -> deliveryRepository.finalCheck(
                bot.id(), credGen, staleLease.deliveryGeneration(),
                staleLease.leaseId()), ApiException.class);
        assertThat(staleInPolling.getCode()).isEqualTo(ApiErrorCode.BOT_DELIVERY_CHANGED);

        botPost(bot.token(), "getUpdates", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result.length()").value(1))
                .andExpect(jsonPath("$.result[0].update_id").value(2));
        assertThat(updateState(bot.id(), 2L)).isEqualTo("READY");

        // Bot API configured webhook retains pending by default; delete retains too.
        botPost(bot.token(), "setWebhook", botSetWebhookBody(URL_TWO, SECRET_TWO))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertThat(deliveryRow(bot.id()).mode()).isEqualTo("WEBHOOK");
        assertThat(botGeneration(bot.id())).isEqualTo(3);
        assertThat(updateState(bot.id(), 2L)).isEqualTo("READY");
        botPost(bot.token(), "getWebhookInfo", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.pending_update_count").value(1))
                .andExpect(jsonPath("$.result.url").value(URL_TWO));
        botPost(bot.token(), "deleteWebhook", "{\"drop_pending_updates\":false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertThat(deliveryRow(bot.id()).mode()).isEqualTo("POLLING");
        assertThat(updateState(bot.id(), 2L)).isEqualTo("READY");
        assertThat(botGeneration(bot.id())).isEqualTo(4);

        // Explicit owner drop clears pending/claimed but preserves ACKED rows.
        sendCommand(chat, alice, "mode_ctrl_bot", "third");
        assertThat(updateState(bot.id(), 3L)).isEqualTo("READY");
        ownerPutWebhook(owner, bot.id(),
                "{\"url\":\"" + URL_ONE + "\",\"secretAction\":\"REPLACE\",\"secretToken\":\""
                        + SECRET_THREE + "\",\"dropPendingUpdates\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"))
                .andExpect(jsonPath("$.pendingUpdateCount").value(0))
                .andExpect(jsonPath("$.inFlightCount").value(0))
                .andExpect(jsonPath("$.generation").value(5));
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(updateState(bot.id(), 2L)).isEqualTo("DROPPED");
        assertThat(dropReason(bot.id(), 2L)).isEqualTo("webhook_config");
        assertThat(updateState(bot.id(), 3L)).isEqualTo("DROPPED");
        assertThat(dropReason(bot.id(), 3L)).isEqualTo("webhook_config");

        // Explicit Bot API delete drop clears pending with its own reason.
        sendCommand(chat, alice, "mode_ctrl_bot", "fourth");
        assertThat(updateState(bot.id(), 4L)).isEqualTo("READY");
        botPost(bot.token(), "deleteWebhook", "{\"drop_pending_updates\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        assertThat(deliveryRow(bot.id()).mode()).isEqualTo("POLLING");
        assertThat(updateState(bot.id(), 4L)).isEqualTo("DROPPED");
        assertThat(dropReason(bot.id(), 4L)).isEqualTo("webhook_deleted");
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");

        // Explicit owner DELETE drop clears retained pending with its own reason.
        sendCommand(chat, alice, "mode_ctrl_bot", "fifth");
        assertThat(updateState(bot.id(), 5L)).isEqualTo("READY");
        ownerPutWebhook(owner, bot.id(), replaceBody(URL_TWO, SECRET_ONE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingUpdateCount").value(1));
        sendCommand(chat, alice, "mode_ctrl_bot", "sixth");
        assertThat(updateState(bot.id(), 6L)).isEqualTo("READY");
        ownerDeleteWebhook(owner, bot.id(), "?dropPendingUpdates=true")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("POLLING"))
                .andExpect(jsonPath("$.pendingUpdateCount").value(0))
                .andExpect(jsonPath("$.inFlightCount").value(0));
        assertThat(updateState(bot.id(), 5L)).isEqualTo("DROPPED");
        assertThat(dropReason(bot.id(), 5L)).isEqualTo("webhook_deleted");
        assertThat(updateState(bot.id(), 6L)).isEqualTo("DROPPED");
        assertThat(dropReason(bot.id(), 6L)).isEqualTo("webhook_deleted");
        assertThat(updateState(bot.id(), 1L)).isEqualTo("ACKED");
        assertThat(deliveryRow(bot.id()).lastErrorAt()).isNull();
        assertThat(deliveryRow(bot.id()).lastSuccessAt()).isNull();
        // No source message was ever deleted by configuration.
        assertThat(countRows("SELECT count(*) FROM messages WHERE id IN (?, ?)",
                sourceOne, sourceTwo)).isEqualTo(2);
    }

    // --------------------------- bounds, safe errors, status and redaction

    @Test
    void webhookGeneralBoundDistinctFromCommandBoundAndSafeStatusErrors() throws Exception {
        Actor owner = newUser("Bounds Owner");
        Issued bot = createBot(owner, "bounds_hook_bot", "Bounds Hook Bot");
        ownerPutWebhook(owner, bot.id(), replaceBody(URL_ONE, SECRET_ONE))
                .andExpect(status().isOk());

        String keep = keepBody(URL_ONE);
        ownerPutWebhook(owner, bot.id(),
                paddedTo(keep, BotOwnerDtos.MAX_GENERAL_BODY_BYTES))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"));
        ownerPutWebhook(owner, bot.id(),
                paddedTo(keep, BotOwnerDtos.MAX_GENERAL_BODY_BYTES + 1))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.error.code").value("PAYLOAD_TOO_LARGE"));

        String botKeep = botSetWebhookBody(URL_ONE, null);
        botPost(bot.token(), "setWebhook",
                paddedTo(botKeep, BotOwnerDtos.MAX_GENERAL_BODY_BYTES))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
        botPost(bot.token(), "setWebhook",
                paddedTo(botKeep, BotOwnerDtos.MAX_GENERAL_BODY_BYTES + 1))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("PAYLOAD_TOO_LARGE"));

        // Command-only route keeps its distinct 512 KiB raw JSON budget.
        String commands = "{\"commands\":[{\"command\":\"ping\",\"description\":\"Ping\","
                + "\"usage_suffix\":\" arg\"}]}";
        botPost(bot.token(), "setMyCommands", paddedTo(commands, 100_000))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true))
                .andExpect(jsonPath("$.result").value(true));

        // Strict field names on both surfaces.
        ownerPutWebhook(owner, bot.id(),
                "{\"url\":\"" + URL_ONE + "\",\"secret_action\":\"KEEP\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("UNSUPPORTED_FIELD"));
        botPost(bot.token(), "setWebhook",
                "{\"url\":\"" + URL_ONE + "\",\"secretToken\":\"x\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_FIELD"));

        // Invalid destinations fail safely with a bounded reason and no echo.
        MvcResult scheme = ownerPutWebhook(owner, bot.id(),
                keepBody("http://" + HOST_ONE + "/hook"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.details.field").value("url"))
                .andExpect(jsonPath("$.error.details.reason").value("INVALID_SCHEME"))
                .andReturn();
        assertThat(scheme.getResponse().getContentAsString()).doesNotContain("http://");
        ownerPutWebhook(owner, bot.id(), keepBody("https://localhost/hook"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        ownerPutWebhook(owner, bot.id(), keepBody("https://" + HOST_MISSING + "/hook"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.error.details.reason").value("DNS_FAILED"));
        botPost(bot.token(), "setWebhook",
                botSetWebhookBody("http://" + HOST_ONE + "/hook", SECRET_THREE))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(deliveryRow(bot.id()).mode()).isEqualTo("WEBHOOK");

        // Real safe error status projection, never ciphertext or receiver body.
        StoredDelivery configured = deliveryRow(bot.id());
        String ciphertextBase64 = Base64.getEncoder().encodeToString(configured.ciphertext());
        jdbcTemplate.update("""
                UPDATE bot_dispatch_config
                SET last_error_at = now() - interval '5 seconds',
                    last_error_code = 'HTTP_502',
                    next_retry_at = now() + interval '30 seconds'
                WHERE bot_id = ?
                """, bot.id());
        MvcResult info = botPost(bot.token(), "getWebhookInfo", "{}")
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.result.url").value(URL_ONE))
                .andExpect(jsonPath("$.result.secret_configured").value(true))
                .andExpect(jsonPath("$.result.last_error_message").value("HTTP_502"))
                .andExpect(jsonPath("$.result.last_error_date").isNumber())
                .andExpect(jsonPath("$.result.next_retry_at").doesNotExist())
                .andReturn();
        String infoBody = info.getResponse().getContentAsString();
        assertThat(infoBody).doesNotContain(SECRET_ONE).doesNotContain(ciphertextBase64);
        MvcResult ownerDelivery = ownerDelivery(owner, bot.id())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastErrorCode").value("HTTP_502"))
                .andExpect(jsonPath("$.lastErrorAt").isNotEmpty())
                .andExpect(jsonPath("$.nextRetryAt").isNotEmpty())
                .andExpect(jsonPath("$.lastSuccessAt").value(nullValue()))
                .andReturn();
        String ownerBody = ownerDelivery.getResponse().getContentAsString();
        assertThat(ownerBody).doesNotContain(SECRET_ONE).doesNotContain(ciphertextBase64);

        // Request DTO string forms never expose secret material.
        assertThat(new BotOwnerDtos.WebhookRequest(URL_ONE, "REPLACE", SECRET_ONE, false)
                .toString()).contains("<redacted>").doesNotContain(SECRET_ONE);
        assertThat(new BotApiDtos.SetWebhookRequest(URL_ONE, SECRET_ONE, null)
                .toString()).contains("<redacted>").doesNotContain(SECRET_ONE);
    }

    // ------------------------------ missing encryption key keeps poll/send usable

    @Test
    void missingKeyReturns503WhilePollAndSendRemainUsable() throws Exception {
        Actor owner = newUser("Keyless Owner");
        Actor alice = newUser("Keyless Alice");
        Actor bob = newUser("Keyless Bob");
        Issued bot = createBot(owner, "keyless_hook_bot", "Keyless Hook Bot");
        setPingCommand(bot);
        UUID chat = openDirect(alice, bob);
        install(alice, chat, "keyless_hook_bot");
        UUID sourceId = sendCommand(chat, alice, "keyless_hook_bot", "hello");
        assertThat(updateState(bot.id(), 1L)).isEqualTo("READY");

        String previousKey = deliveryProperties.getEncryption().getKey();
        deliveryProperties.getEncryption().setKey("");
        try {
            assertThat(cipher.isKeyAvailable()).isFalse();

            ownerPutWebhook(owner, bot.id(), replaceBody(URL_ONE, SECRET_ONE))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.error.code").value("BOT_WEBHOOK_KEY_MISSING"));
            botPost(bot.token(), "setWebhook", botSetWebhookBody(URL_ONE, SECRET_ONE))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                    .andExpect(jsonPath("$.ok").value(false))
                    .andExpect(jsonPath("$.error_code").value(503))
                    .andExpect(jsonPath("$.code").value("BOT_WEBHOOK_KEY_MISSING"));
            assertThat(deliveryRow(bot.id()).mode()).isEqualTo("POLLING");
            assertThat(deliveryRow(bot.id()).ciphertext()).isNull();
            assertThat(botGeneration(bot.id())).isZero();

            // Status stays readable, polling and replies stay fully usable.
            botPost(bot.token(), "getWebhookInfo", "{}")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ok").value(true))
                    .andExpect(jsonPath("$.result.url").value(""))
                    .andExpect(jsonPath("$.result.secret_configured").value(false))
                    .andExpect(jsonPath("$.result.generation").value(0));
            botPost(bot.token(), "getUpdates", "{}")
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ok").value(true))
                    .andExpect(jsonPath("$.result.length()").value(1))
                    .andExpect(jsonPath("$.result[0].update_id").value(1));
            assertThat(updateState(bot.id(), 1L)).isEqualTo("READY");
            sendBotReply(bot.token(), chat, "reply while key missing", 1L, sourceId,
                    UUID.randomUUID())
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ok").value(true))
                    .andExpect(jsonPath("$.result.from.username").value("keyless_hook_bot"));
            assertThat(countRows("""
                    SELECT count(*) FROM messages WHERE conversation_id = ? AND sender_id = ?
                    """, chat, bot.id())).isEqualTo(1);
        } finally {
            deliveryProperties.getEncryption().setKey(previousKey);
        }

        ownerPutWebhook(owner, bot.id(), replaceBody(URL_ONE, SECRET_ONE))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("WEBHOOK"))
                .andExpect(jsonPath("$.secretConfigured").value(true));
        StoredDelivery row = deliveryRow(bot.id());
        assertThat(cipher.decrypt(bot.id(), row.keyVersion(), row.ciphertext(), row.nonce()))
                .contains(SECRET_ONE);
    }
}
