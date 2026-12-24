package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import com.nexachat.feature.bot.owner.api.MyBotsApi;
import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos;
import com.nexachat.feature.bot.owner.repository.RetrofitMyBotsRepository;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.Nullable;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CreateBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotPageDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.PatchBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;
import com.squareup.moshi.Moshi;
import com.squareup.moshi.Types;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;

public final class MyBotsRepositoryTest {
    private static final String BOT_ID = "11111111-1111-4111-8111-111111111111";
    private static final String OP_ID = "22222222-2222-4222-8222-222222222222";
    private static final String BOT_JSON = "{"
            + "\"id\":\"" + BOT_ID + "\","
            + "\"username\":\"my_test_bot\","
            + "\"displayName\":\"My Bot\","
            + "\"description\":\"Desc\","
            + "\"enabled\":true,"
            + "\"commands\":[{\"command\":\"help\",\"description\":\"Help\","
            + "\"usage\":\"/help@my_test_bot\"}],"
            + "\"metadataVersion\":3,"
            + "\"credentialActive\":true,"
            + "\"credentialGeneration\":2,"
            + "\"createdAt\":\"2026-12-23T00:00:00Z\","
            + "\"delivery\":{\"mode\":\"POLLING\",\"url\":null,\"secretConfigured\":false,"
            + "\"pendingUpdateCount\":0,\"inFlightCount\":0,\"lastSuccessAt\":null,"
            + "\"lastErrorAt\":null,\"lastErrorCode\":null,\"nextRetryAt\":null,"
            + "\"generation\":0}}";
    private static final String DELIVERY_POLLING_JSON = "{"
            + "\"mode\":\"POLLING\",\"url\":null,\"secretConfigured\":false,"
            + "\"pendingUpdateCount\":0,\"inFlightCount\":0,\"lastSuccessAt\":null,"
            + "\"lastErrorAt\":null,\"lastErrorCode\":null,\"nextRetryAt\":null,"
            + "\"generation\":0}";
    private static final String DELIVERY_WEBHOOK_JSON = "{"
            + "\"mode\":\"WEBHOOK\",\"url\":\"https://bot.example.com/hook\","
            + "\"secretConfigured\":true,\"pendingUpdateCount\":2,\"inFlightCount\":1,"
            + "\"lastSuccessAt\":\"2026-12-22T10:00:00Z\","
            + "\"lastErrorAt\":\"2026-12-22T11:00:00Z\","
            + "\"lastErrorCode\":\"WEBHOOK_TIMEOUT\","
            + "\"nextRetryAt\":\"2026-12-22T11:00:05Z\",\"generation\":5}";

    private MockWebServer server;
    private Moshi moshi;
    private RetrofitMyBotsRepository repository;

    @Before public void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        moshi = new Moshi.Builder().build();
        MyBotsApi api = new Retrofit.Builder()
                .baseUrl(server.url("/"))
                .client(new OkHttpClient())
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build()
                .create(MyBotsApi.class);
        repository = new RetrofitMyBotsRepository(api, moshi);
    }

    @After public void tearDown() throws IOException {
        server.shutdown();
    }

    @Test public void listUsesExactOwnerRouteQueryAndVerifiesPage() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"items\":[" + BOT_JSON + "],\"nextCursor\":\"next-cursor\"}"));
        Captured<OwnerBotPageDto> callback = new Captured<>();
        repository.listBots(20, "next-cursor", callback);
        callback.await();

        assertNull(callback.failure);
        OwnerBotPageDto page = callback.value;
        assertNotNull(page);
        assertEquals(1, page.getItems().size());
        assertEquals("next-cursor", page.getNextCursor());
        OwnerBotDto bot = page.getItems().get(0);
        assertEquals("my_test_bot", bot.getUsername());
        assertTrue(bot.isEnabled());
        assertTrue(bot.isCredentialActive());
        assertEquals(Long.valueOf(3), bot.getMetadataVersion());
        assertEquals("POLLING", bot.getDelivery().getMode());

        RecordedRequest request = recorded();
        assertEquals("GET", request.getMethod());
        assertEquals("/api/v1/bots/me?limit=20&cursor=next-cursor", request.getPath());
        assertEquals(0, request.getBodySize());
    }

    @Test public void createPostsExactBodyHeaderAndConsumesFreshCredentialOnce() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(201)
                .setBody(freshJson("nxb_fresh-secret-token")));
        Captured<FreshBotCredentialDto> callback = new Captured<>();
        repository.createBot(OP_ID, new CreateBotRequest("my_test_bot", "My Bot", "Desc"),
                callback);
        callback.await();

        assertNull(callback.failure);
        FreshBotCredentialDto fresh = callback.value;
        assertNotNull(fresh);
        assertEquals("nxb_fresh-secret-token", fresh.takeToken());
        assertNull(fresh.takeToken());
        assertTrue(fresh.isConsumed());
        assertEquals(Long.valueOf(3), fresh.getCredentialGeneration());
        assertFalse(fresh.toString().contains("nxb_fresh-secret-token"));
        assertTrue(fresh.toString().contains("<redacted>"));

        RecordedRequest request = recorded();
        assertEquals("POST", request.getMethod());
        assertEquals("/api/v1/bots/me", request.getPath());
        assertEquals(OP_ID, request.getHeader("Idempotency-Key"));
        assertTrue(request.getHeader("Content-Type").startsWith("application/json"));
        Map<String, Object> body = bodyMap(request);
        assertEquals(3, body.size());
        assertEquals("my_test_bot", body.get("username"));
        assertEquals("My Bot", body.get("displayName"));
        assertEquals("Desc", body.get("description"));
    }

    @Test public void getPatchAndRevokeUseExactCamelCaseRoutes() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(BOT_JSON));
        Captured<OwnerBotDto> get = new Captured<>();
        repository.getBot(BOT_ID, get);
        get.await();
        assertNull(get.failure);
        assertEquals(BOT_ID, get.value.getId());
        RecordedRequest getRequest = recorded();
        assertEquals("GET", getRequest.getMethod());
        assertEquals("/api/v1/bots/me/" + BOT_ID, getRequest.getPath());

        server.enqueue(new MockResponse().setResponseCode(200).setBody(BOT_JSON));
        Captured<OwnerBotDto> patch = new Captured<>();
        repository.updateBot(BOT_ID, new PatchBotRequest("New Name", null, false), patch);
        patch.await();
        assertNull(patch.failure);
        RecordedRequest patchRequest = recorded();
        assertEquals("PATCH", patchRequest.getMethod());
        assertEquals("/api/v1/bots/me/" + BOT_ID, patchRequest.getPath());
        Map<String, Object> patchBody = bodyMap(patchRequest);
        assertEquals(2, patchBody.size());
        assertEquals("New Name", patchBody.get("displayName"));
        assertEquals(Boolean.FALSE, patchBody.get("enabled"));
        assertFalse(patchBody.containsKey("description"));

        String revokedJson = BOT_JSON.replace("\"credentialActive\":true",
                "\"credentialActive\":false");
        server.enqueue(new MockResponse().setResponseCode(200).setBody(revokedJson));
        Captured<OwnerBotDto> revoke = new Captured<>();
        repository.revokeToken(BOT_ID, revoke);
        revoke.await();
        assertNull(revoke.failure);
        assertFalse(revoke.value.isCredentialActive());
        assertEquals(Long.valueOf(2), revoke.value.getCredentialGeneration());
        RecordedRequest revokeRequest = recorded();
        assertEquals("DELETE", revokeRequest.getMethod());
        assertEquals("/api/v1/bots/me/" + BOT_ID + "/token", revokeRequest.getPath());
        assertEquals(0, revokeRequest.getBodySize());
    }

    @Test public void deleteExecutesCompletionForEmpty204() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(204));
        CompletionCaptured callback = new CompletionCaptured();
        repository.deleteBot(BOT_ID, callback);
        callback.await();
        assertTrue(callback.success);
        assertNull(callback.failure);
        RecordedRequest request = recorded();
        assertEquals("DELETE", request.getMethod());
        assertEquals("/api/v1/bots/me/" + BOT_ID, request.getPath());
    }

    @Test public void rotateUsesExactRouteHeaderAndNoBody() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody(freshJson("nxb_rotated-secret")));
        Captured<FreshBotCredentialDto> callback = new Captured<>();
        repository.rotateToken(BOT_ID, OP_ID, callback);
        callback.await();
        assertNull(callback.failure);
        assertEquals("nxb_rotated-secret", callback.value.takeToken());
        RecordedRequest request = recorded();
        assertEquals("POST", request.getMethod());
        assertEquals("/api/v1/bots/me/" + BOT_ID + "/token/rotate", request.getPath());
        assertEquals(OP_ID, request.getHeader("Idempotency-Key"));
        assertEquals(0, request.getBodySize());
    }

    @Test public void commandsAccept100MaxUnicodeCommandsWithin512KiB() throws Exception {
        List<CommandRequest> commands = new ArrayList<>();
        String emoji256 = repeatCodePoint(0x1F600, 256);
        String emoji128 = repeatCodePoint(0x1F600, 128);
        for (int i = 0; i < 100; i++) {
            commands.add(new CommandRequest(String.format(Locale.ROOT, "c%02d", i),
                    emoji256, emoji128));
        }
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"commands\":[],\"metadataVersion\":11}"));
        Captured<CommandsDto> callback = new Captured<>();
        repository.replaceCommands(BOT_ID, new CommandsRequest(commands), callback);
        callback.await();
        assertNull(callback.failure);
        assertEquals(Long.valueOf(11), callback.value.getMetadataVersion());

        RecordedRequest request = recorded();
        assertEquals("PUT", request.getMethod());
        assertEquals("/api/v1/bots/me/" + BOT_ID + "/commands", request.getPath());
        byte[] encoded = request.getBody().readByteArray();
        String json = new String(encoded, StandardCharsets.UTF_8);
        assertTrue("max literal UTF-8 commands must fit 512 KiB", encoded.length <= 512 * 1024);
        assertTrue("100 max commands must exceed the 64 KiB general body limit",
                encoded.length > 64 * 1024);
        assertTrue(json.contains(emoji256));
        assertEquals(100, countOccurrences(json, "\"command\":\"c"));
    }

    @Test public void commandsAcceptFullyEscaped100Commands() throws Exception {
        List<CommandRequest> commands = new ArrayList<>();
        String escapedDescription = repeat("\"\\\n\t", 64);
        String escapedSuffix = repeat("\"\\", 64);
        assertEquals(256, escapedDescription.codePointCount(0, escapedDescription.length()));
        assertEquals(128, escapedSuffix.codePointCount(0, escapedSuffix.length()));
        for (int i = 0; i < 100; i++) {
            commands.add(new CommandRequest(String.format(Locale.ROOT, "e%02d", i),
                    escapedDescription, escapedSuffix));
        }
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("{\"commands\":[],\"metadataVersion\":12}"));
        Captured<CommandsDto> callback = new Captured<>();
        repository.replaceCommands(BOT_ID, new CommandsRequest(commands), callback);
        callback.await();
        assertNull(callback.failure);

        String json = recorded().getBody().readUtf8();
        assertTrue(json.contains("\\\""));
        assertTrue(json.contains("\\\\"));
        assertTrue(json.contains("\\n"));
        assertTrue(json.contains("\\t"));
        assertFalse("JSON body must not contain raw newlines", json.contains("\n"));
        assertTrue(json.getBytes(StandardCharsets.UTF_8).length > 64 * 1024);
    }

    @Test public void invalidAndOversizedRequestsRejectBeforeNetwork() throws Exception {
        List<CommandRequest> tooMany = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            tooMany.add(new CommandRequest("c" + i, "Description", null));
        }
        Captured<CommandsDto> invalid = new Captured<>();
        repository.replaceCommands(BOT_ID, new CommandsRequest(tooMany), invalid);
        invalid.await();
        assertEquals(MyBotsRepository.Failure.Kind.VALIDATION, invalid.failure.getKind());
        assertEquals("VALIDATION_FAILED", invalid.failure.getCode());
        assertEquals("commands", invalid.failure.getField());

        List<CommandRequest> invalidField = List.of(
                new CommandRequest("/bad", "Description", null));
        Captured<CommandsDto> badName = new Captured<>();
        repository.replaceCommands(BOT_ID, new CommandsRequest(invalidField), badName);
        badName.await();
        assertEquals(MyBotsRepository.Failure.Kind.VALIDATION, badName.failure.getKind());

        List<CommandRequest> oversizedCommands = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            oversizedCommands.add(new CommandRequest(String.format(Locale.ROOT, "o%02d", i),
                    "a".repeat(256), "b".repeat(6000)));
        }
        Captured<CommandsDto> oversized = new Captured<>();
        repository.replaceCommands(BOT_ID, new CommandsRequest(oversizedCommands), oversized);
        oversized.await();
        assertEquals(MyBotsRepository.Failure.Kind.PAYLOAD_TOO_LARGE,
                oversized.failure.getKind());
        assertEquals(413, oversized.failure.getStatus());

        Captured<FreshBotCredentialDto> giantCreate = new Captured<>();
        repository.createBot(OP_ID,
                new CreateBotRequest("my_test_bot", "My Bot", "x".repeat(70_000)),
                giantCreate);
        giantCreate.await();
        assertEquals(MyBotsRepository.Failure.Kind.PAYLOAD_TOO_LARGE,
                giantCreate.failure.getKind());

        assertEquals(0, server.getRequestCount());
    }

    @Test public void webhookPutUsesExactBodyAndClearsSecretOnTerminal() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody(DELIVERY_WEBHOOK_JSON));
        WebhookRequest request = new WebhookRequest("https://bot.example.com/hook",
                OwnerBotDtos.SECRET_ACTION_REPLACE, "s3cr3t_A-1", false);
        assertFalse(request.toString().contains("s3cr3t_A-1"));
        assertTrue(request.toString().contains("<redacted>"));
        Captured<DeliveryDto> callback = new Captured<>();
        repository.putWebhook(BOT_ID, request, callback);
        callback.await();
        assertNull(callback.failure);
        assertEquals("WEBHOOK", callback.value.getMode());
        assertEquals("https://bot.example.com/hook", callback.value.getUrl());
        assertTrue(callback.value.isSecretConfigured());
        assertNull("secret reference must clear after completion", request.getSecretToken());

        RecordedRequest sent = recorded();
        assertEquals("PUT", sent.getMethod());
        assertEquals("/api/v1/bots/me/" + BOT_ID + "/webhook", sent.getPath());
        Map<String, Object> webhookBody = bodyMap(sent);
        assertEquals(4, webhookBody.size());
        assertEquals("https://bot.example.com/hook", webhookBody.get("url"));
        assertEquals("REPLACE", webhookBody.get("secretAction"));
        assertEquals("s3cr3t_A-1", webhookBody.get("secretToken"));
        assertEquals(Boolean.FALSE, webhookBody.get("dropPendingUpdates"));

        server.enqueue(new MockResponse().setResponseCode(503)
                .setBody("{\"error\":{\"code\":\"BOT_WEBHOOK_KEY_MISSING\","
                        + "\"message\":\"raw service secret text\"}}"));
        WebhookRequest failing = new WebhookRequest("https://bot.example.com/hook",
                OwnerBotDtos.SECRET_ACTION_REPLACE, "s3cr3t_B-2", false);
        Captured<DeliveryDto> failed = new Captured<>();
        repository.putWebhook(BOT_ID, failing, failed);
        failed.await();
        assertEquals("BOT_WEBHOOK_KEY_MISSING", failed.failure.getCode());
        assertEquals(MyBotsRepository.Failure.Kind.SERVICE_UNAVAILABLE,
                failed.failure.getKind());
        assertNull("secret reference must clear on failure", failing.getSecretToken());
        assertFalse(failed.failure.getDetails().toString().contains("raw service secret text"));
        assertEquals(2, server.getRequestCount());
    }

    @Test public void webhookDeleteAndDeliveryUseExactRoutes() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody(DELIVERY_POLLING_JSON));
        Captured<DeliveryDto> deleted = new Captured<>();
        repository.deleteWebhook(BOT_ID, true, deleted);
        deleted.await();
        assertNull(deleted.failure);
        assertEquals("POLLING", deleted.value.getMode());
        assertNull(deleted.value.getUrl());
        RecordedRequest deleteRequest = recorded();
        assertEquals("DELETE", deleteRequest.getMethod());
        assertEquals("/api/v1/bots/me/" + BOT_ID + "/webhook?dropPendingUpdates=true",
                deleteRequest.getPath());

        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody(DELIVERY_WEBHOOK_JSON));
        Captured<DeliveryDto> delivery = new Captured<>();
        repository.getDelivery(BOT_ID, delivery);
        delivery.await();
        assertNull(delivery.failure);
        assertEquals(Long.valueOf(2), delivery.value.getPendingUpdateCount());
        assertEquals(Long.valueOf(1), delivery.value.getInFlightCount());
        assertEquals("WEBHOOK_TIMEOUT", delivery.value.getLastErrorCode());
        RecordedRequest getRequest = recorded();
        assertEquals("GET", getRequest.getMethod());
        assertEquals("/api/v1/bots/me/" + BOT_ID + "/delivery", getRequest.getPath());
    }

    @Test public void conflict409DetailsAreTypedWithoutServerTextOrAutoRetry() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(409)
                .setBody("{\"error\":{\"code\":\"TOKEN_ALREADY_ISSUED\","
                        + "\"message\":\"raw server-text\",\"details\":{\"botId\":\"" + BOT_ID
                        + "\"}}}"));
        Captured<FreshBotCredentialDto> issued = new Captured<>();
        repository.createBot(OP_ID, new CreateBotRequest("my_test_bot", "My Bot", "Desc"),
                issued);
        issued.await();
        MyBotsRepository.Failure failure = issued.failure;
        assertNull(issued.value);
        assertEquals(MyBotsRepository.Failure.Kind.CONFLICT, failure.getKind());
        assertEquals(409, failure.getStatus());
        assertEquals("TOKEN_ALREADY_ISSUED", failure.getCode());
        assertEquals(BOT_ID, failure.getBotId());
        assertEquals(BOT_ID, failure.getDetails().get("botId"));
        assertFalse(failure.getDetails().containsKey("message"));
        assertFalse(failure.isUncertain());
        assertTrue(failure.requiresReconcile());
        assertEquals(1, server.getRequestCount());
        assertEquals("POST", recorded().getMethod());

        server.enqueue(new MockResponse().setResponseCode(409)
                .setBody("{\"error\":{\"code\":\"BOT_IDEMPOTENCY_CONFLICT\","
                        + "\"message\":\"raw conflict\"}}"));
        Captured<FreshBotCredentialDto> conflict = new Captured<>();
        repository.rotateToken(BOT_ID, OP_ID, conflict);
        conflict.await();
        assertEquals("BOT_IDEMPOTENCY_CONFLICT", conflict.failure.getCode());
        assertEquals(MyBotsRepository.Failure.Kind.CONFLICT, conflict.failure.getKind());
        assertTrue(conflict.failure.requiresReconcile());
        assertEquals(2, server.getRequestCount());
    }

    @Test public void failuresMapStatusFieldRetryAfterAndRates() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(400)
                .setBody("{\"error\":{\"code\":\"VALIDATION_FAILED\","
                        + "\"message\":\"raw validation\","
                        + "\"details\":{\"field\":\"username\"}}}"));
        Captured<FreshBotCredentialDto> validation = new Captured<>();
        repository.createBot(OP_ID, new CreateBotRequest("my_test_bot", "My Bot", "Desc"),
                validation);
        validation.await();
        assertEquals(MyBotsRepository.Failure.Kind.VALIDATION,
                validation.failure.getKind());
        assertEquals(400, validation.failure.getStatus());
        assertEquals("username", validation.failure.getField());
        assertFalse(validation.failure.getDetails().toString().contains("raw validation"));

        server.enqueue(new MockResponse().setResponseCode(429)
                .setHeader("Retry-After", "17")
                .setBody("{\"error\":{\"code\":\"RATE_LIMITED\",\"message\":\"slow\"}}"));
        Captured<OwnerBotDto> limited = new Captured<>();
        repository.getBot(BOT_ID, limited);
        limited.await();
        assertTrue(limited.failure.isRateLimited());
        assertEquals(17, limited.failure.getRetryAfterSeconds());

        server.enqueue(new MockResponse().setResponseCode(401)
                .setBody("{\"error\":{\"code\":\"UNAUTHORIZED\",\"message\":\"no\"}}"));
        Captured<OwnerBotDto> unauthorized = new Captured<>();
        repository.getBot(BOT_ID, unauthorized);
        unauthorized.await();
        assertEquals(MyBotsRepository.Failure.Kind.UNAUTHORIZED,
                unauthorized.failure.getKind());

        server.enqueue(new MockResponse().setResponseCode(404)
                .setBody("{\"error\":{\"code\":\"BOT_NOT_FOUND\",\"message\":\"missing\"}}"));
        Captured<DeliveryDto> missing = new Captured<>();
        repository.getDelivery(BOT_ID, missing);
        missing.await();
        assertEquals(MyBotsRepository.Failure.Kind.NOT_FOUND, missing.failure.getKind());
    }

    @Test public void uncertainCreateRotateAndOfflineReadAreTyped() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500)
                .setBody("{\"error\":{\"code\":\"INTERNAL_ERROR\",\"message\":\"boom\"}}"));
        Captured<FreshBotCredentialDto> create = new Captured<>();
        repository.createBot(OP_ID, new CreateBotRequest("my_test_bot", "My Bot", "Desc"),
                create);
        create.await();
        assertTrue(create.failure.isUncertain());
        assertTrue(create.failure.requiresReconcile());
        assertFalse(create.failure.isOffline());
        assertEquals(500, create.failure.getStatus());
        assertEquals(1, server.getRequestCount());
        recorded();

        server.enqueue(new MockResponse().setResponseCode(500)
                .setBody("{\"error\":{\"code\":\"INTERNAL_ERROR\",\"message\":\"boom\"}}"));
        Captured<FreshBotCredentialDto> rotate = new Captured<>();
        repository.rotateToken(BOT_ID, OP_ID, rotate);
        rotate.await();
        assertTrue(rotate.failure.isUncertain());
        assertTrue(rotate.failure.requiresReconcile());
        assertEquals(2, server.getRequestCount());
        recorded();

        server.enqueue(new MockResponse()
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_START));
        Captured<OwnerBotDto> offline = new Captured<>();
        repository.getBot(BOT_ID, offline);
        offline.await();
        assertEquals(MyBotsRepository.Failure.Kind.OFFLINE, offline.failure.getKind());
        assertTrue(offline.failure.isOffline());
        assertFalse(offline.failure.isUncertain());
    }

    @Test public void cancelledCallbacksCannotPublishAndWebhookSecretClears() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody(BOT_JSON)
                .setHeadersDelay(300, TimeUnit.MILLISECONDS));
        Captured<OwnerBotDto> read = new Captured<>();
        MyBotsRepository.Cancellable readCall = repository.getBot(BOT_ID, read);
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
        readCall.cancel();
        assertFalse(read.latch.await(600, TimeUnit.MILLISECONDS));
        assertNull(read.value);
        assertNull(read.failure);

        server.enqueue(new MockResponse().setResponseCode(200).setBody(DELIVERY_WEBHOOK_JSON)
                .setHeadersDelay(300, TimeUnit.MILLISECONDS));
        WebhookRequest webhook = new WebhookRequest("https://bot.example.com/hook",
                OwnerBotDtos.SECRET_ACTION_REPLACE, "s3cr3t_cancel", false);
        Captured<DeliveryDto> delivery = new Captured<>();
        MyBotsRepository.Cancellable webhookCall = repository.putWebhook(BOT_ID, webhook, delivery);
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
        webhookCall.cancel();
        assertNull("secret must clear on cancellation", webhook.getSecretToken());
        assertFalse(delivery.latch.await(600, TimeUnit.MILLISECONDS));
        assertNull(delivery.value);
        assertNull(delivery.failure);
    }

    @Test public void ordinaryDtosAndRepositoryCarryNoCredentialState() {
        for (Class<?> type : List.of(OwnerBotDto.class, OwnerBotPageDto.class,
                DeliveryDto.class, CommandsDto.class, CommandDto.class)) {
            for (Field field : type.getDeclaredFields()) {
                String name = field.getName().toLowerCase(Locale.ROOT);
                assertFalse(type.getSimpleName() + " leaks field " + field.getName(),
                        name.equals("token") || name.contains("tokenhash")
                                || name.contains("ciphertext") || name.contains("secrettoken")
                                || name.contains("secrethash"));
            }
        }
        for (Field field : RetrofitMyBotsRepository.class.getDeclaredFields()) {
            String name = field.getName().toLowerCase(Locale.ROOT);
            assertFalse("repository must not cache credentials",
                    name.contains("token") || name.contains("cache")
                            || name.contains("credential"));
        }
        for (Field field : FreshBotCredentialDto.class.getDeclaredFields()) {
            if (field.getName().equals("token")) {
                assertFalse(java.lang.reflect.Modifier.isStatic(field.getModifiers()));
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static String freshJson(String token) {
        return "{\"bot\":" + BOT_JSON + ",\"token\":\"" + token
                + "\",\"credentialGeneration\":3}";
    }

    private RecordedRequest recorded() throws InterruptedException {
        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
        assertNotNull("expected a recorded request", request);
        return request;
    }

    private Map<String, Object> bodyMap(RecordedRequest request) throws IOException {
        com.squareup.moshi.JsonAdapter<Map<String, Object>> adapter = moshi.adapter(
                Types.newParameterizedType(Map.class, String.class, Object.class));
        return adapter.fromJson(request.getBody().readUtf8());
    }

    private static String repeat(String value, int count) {
        StringBuilder out = new StringBuilder(value.length() * count);
        for (int i = 0; i < count; i++) out.append(value);
        return out.toString();
    }

    private static String repeatCodePoint(int codePoint, int count) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < count; i++) out.appendCodePoint(codePoint);
        return out.toString();
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private static final class Captured<T> implements MyBotsRepository.Callback<T> {
        final CountDownLatch latch = new CountDownLatch(1);
        @Nullable T value;
        @Nullable MyBotsRepository.Failure failure;

        @Override public void onSuccess(T value) {
            this.value = value;
            latch.countDown();
        }

        @Override public void onFailure(MyBotsRepository.Failure failure) {
            this.failure = failure;
            latch.countDown();
        }

        void await() throws InterruptedException {
            assertTrue("callback timed out", latch.await(10, TimeUnit.SECONDS));
        }
    }

    private static final class CompletionCaptured implements MyBotsRepository.CompletionCallback {
        final CountDownLatch latch = new CountDownLatch(1);
        boolean success;
        @Nullable MyBotsRepository.Failure failure;

        @Override public void onSuccess() {
            success = true;
            latch.countDown();
        }

        @Override public void onFailure(MyBotsRepository.Failure failure) {
            this.failure = failure;
            latch.countDown();
        }

        void await() throws InterruptedException {
            assertTrue("callback timed out", latch.await(10, TimeUnit.SECONDS));
        }
    }
}
