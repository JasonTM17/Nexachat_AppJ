package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import com.nexachat.feature.bot.owner.api.MyBotsApi;
import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos;
import com.nexachat.feature.bot.owner.repository.RetrofitMyBotsRepository;
import com.nexachat.feature.bot.owner.model.WebhookSecretDraft;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;
import com.squareup.moshi.Moshi;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import okhttp3.OkHttpClient;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.Test;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;

public final class WebhookSecretDraftTest {
    private static final String BOT_ID = "11111111-1111-4111-8111-111111111111";
    private static final String WEBHOOK_URL = "https://bot.example.com/hook";
    private static final String DELIVERY_JSON = "{"
            + "\"mode\":\"WEBHOOK\",\"url\":\"https://bot.example.com/hook\","
            + "\"secretConfigured\":true,\"pendingUpdateCount\":0,\"inFlightCount\":0,"
            + "\"lastSuccessAt\":null,\"lastErrorAt\":null,\"lastErrorCode\":null,"
            + "\"nextRetryAt\":null,\"generation\":1}";

    @Test public void firstWebhookRequiresReplaceAndKeepClearRules() {
        WebhookSecretDraft first = new WebhookSecretDraft(false);
        assertEquals(WebhookSecretDraft.Action.REPLACE, first.getAction());
        assertNull(first.buildRequest(WEBHOOK_URL, false));
        assertFalse(first.chooseKeep());
        assertFalse(first.chooseClear());
        assertFalse(first.setSecret("bad secret!"));
        assertFalse(first.setSecret(""));
        assertFalse(first.setSecret("x".repeat(257)));
        assertFalse(first.setSecret("secret.with.dot"));
        assertFalse(first.hasSecret());

        assertTrue(first.setSecret("valid_Secret-123"));
        assertTrue(first.hasSecret());
        assertEquals(16, first.secretLength());
        WebhookRequest request = first.buildRequest(WEBHOOK_URL, true);
        assertNotNull(request);
        assertEquals(OwnerBotDtos.SECRET_ACTION_REPLACE, request.getSecretAction());
        assertEquals("valid_Secret-123", request.getSecretToken());
        assertEquals(Boolean.TRUE, request.getDropPendingUpdates());
        assertFalse("owned buffer scrubbed after explicit build", first.hasSecret());
        assertEquals(WEBHOOK_URL, request.getUrl());

        WebhookSecretDraft invalidUrl = new WebhookSecretDraft(false);
        assertTrue(invalidUrl.setSecret("valid_secret"));
        assertNull(invalidUrl.buildRequest("http://insecure.example/hook", false));
        assertNull(invalidUrl.buildRequest("https://bot.example.com/hook\nx", false));
        assertNull(invalidUrl.buildRequest(null, false));
        assertTrue("local validation keeps buffer until a valid explicit build",
                invalidUrl.hasSecret());
        assertNotNull(invalidUrl.buildRequest(WEBHOOK_URL, false));
        assertFalse(invalidUrl.hasSecret());

        WebhookSecretDraft configured = new WebhookSecretDraft(true);
        assertEquals(WebhookSecretDraft.Action.KEEP, configured.getAction());
        WebhookRequest keep = configured.buildRequest(WEBHOOK_URL, false);
        assertNotNull(keep);
        assertEquals(OwnerBotDtos.SECRET_ACTION_KEEP, keep.getSecretAction());
        assertNull(keep.getSecretToken());

        assertTrue(configured.chooseReplace());
        assertFalse(configured.hasSecret());
        assertNull(configured.buildRequest(WEBHOOK_URL, false));
        assertTrue(configured.setSecret("replacement_1"));
        assertNotNull(configured.buildRequest(WEBHOOK_URL, false));

        assertTrue(configured.chooseClear());
        WebhookRequest clear = configured.buildRequest(WEBHOOK_URL, false);
        assertNotNull(clear);
        assertEquals(OwnerBotDtos.SECRET_ACTION_CLEAR, clear.getSecretAction());
        assertNull(clear.getSecretToken());

        assertTrue(configured.chooseKeep());
        WebhookRequest keepAgain = configured.buildRequest(WEBHOOK_URL, false);
        assertNotNull(keepAgain);
        assertNull(keepAgain.getSecretToken());

        assertEquals(WebhookSecretDraft.Action.REPLACE,
                WebhookSecretDraft.Action.fromWire("REPLACE"));
        assertNull(WebhookSecretDraft.Action.fromWire("UNKNOWN"));
    }

    @Test public void clearSecretOnFailedSavePreservesNonSecretDraft() {
        WebhookSecretDraft draft = new WebhookSecretDraft(false);
        assertTrue(draft.setSecret("first_secret"));
        MyBotsViewModel.DeliveryDraft nonSecret = new MyBotsViewModel.DeliveryDraft(
                MyBotsViewModel.MODE_WEBHOOK, WEBHOOK_URL,
                MyBotsViewModel.SECRET_ACTION_REPLACE, false);
        FakeRepo repo = new FakeRepo();
        Captured callback = new Captured();
        assertTrue(draft.save(repo, BOT_ID, nonSecret.getUrl(),
                nonSecret.isDropPendingUpdates(), callback));
        assertEquals(1, repo.putCalls.size());
        WebhookRequest sent = repo.putCalls.get(0).request;
        assertEquals("first_secret", sent.getSecretToken());
        assertTrue(draft.isSaving());
        assertFalse(draft.hasSecret());

        repo.putCalls.get(0).fail(MyBotsRepository.Failure.offline(true));
        assertNull("failure clears request secret", sent.getSecretToken());
        assertNotNull(callback.failure);
        assertNull(callback.value);
        assertFalse(draft.isSaving());
        assertFalse(draft.hasSecret());
        assertEquals(WebhookSecretDraft.Action.REPLACE, draft.getAction());
        assertNull("REPLACE requires re-entering the secret after failure",
                draft.buildRequest(nonSecret.getUrl(), nonSecret.isDropPendingUpdates()));
        assertTrue(draft.getLastFailure().isUncertain());

        assertEquals("WEBHOOK", nonSecret.getMode());
        assertEquals(WEBHOOK_URL, nonSecret.getUrl());
        assertEquals(MyBotsViewModel.SECRET_ACTION_REPLACE, nonSecret.getSecretAction());
        assertFalse(nonSecret.isDropPendingUpdates());
        assertEquals(new MyBotsViewModel.DeliveryDraft(
                MyBotsViewModel.MODE_WEBHOOK, WEBHOOK_URL,
                MyBotsViewModel.SECRET_ACTION_REPLACE, false), nonSecret);
        assertEquals("no automatic secret retry", 1, repo.putCalls.size());

        assertTrue(draft.setSecret("second_secret"));
        assertNotNull(draft.buildRequest(nonSecret.getUrl(),
                nonSecret.isDropPendingUpdates()));
    }

    @Test public void backgroundDestroySessionScrubSecretAndCancelCallbacks() {
        for (String lifecycle : List.of("background", "destroy", "session")) {
            WebhookSecretDraft draft = new WebhookSecretDraft(true);
            assertTrue(draft.chooseReplace());
            assertTrue(draft.setSecret("secret_" + lifecycle));
            FakeRepo repo = new FakeRepo();
            Captured callback = new Captured();
            assertTrue(draft.save(repo, BOT_ID, WEBHOOK_URL, false, callback));
            PutCall call = repo.putCalls.get(0);
            assertEquals("secret_" + lifecycle, call.request.getSecretToken());
            switch (lifecycle) {
                case "background": draft.onBackground(); break;
                case "destroy": draft.onDestroy(); break;
                default: draft.onSessionChanged(); break;
            }
            assertTrue(draft + " must cancel the call", call.cancelled);
            assertNull("request secret must clear", call.request.getSecretToken());
            assertFalse(draft.hasSecret());
            assertFalse(draft.isSaving());
            assertNull(callback.value);
            assertNull(callback.failure);
            // Late repository callbacks must neither publish nor invoke UI callbacks.
            call.success(delivery(true));
            call.fail(MyBotsRepository.Failure.offline(true));
            assertNull(callback.value);
            assertNull(callback.failure);
            assertNull(draft.buildRequest(WEBHOOK_URL, false));
            if ("session".equals(lifecycle)) {
                assertFalse(draft.isSecretConfigured());
                assertEquals(WebhookSecretDraft.Action.REPLACE, draft.getAction());
            } else {
                assertEquals(WebhookSecretDraft.Action.REPLACE, draft.getAction());
            }
        }

        WebhookSecretDraft direct = new WebhookSecretDraft(true);
        assertTrue(direct.chooseReplace());
        assertTrue(direct.setSecret("direct_secret"));
        WebhookRequest built = direct.buildRequest(WEBHOOK_URL, false);
        assertNotNull(built);
        assertEquals("direct_secret", built.getSecretToken());
        direct.onDestroy();
        assertNull("pending built request clears on destroy", built.getSecretToken());
        assertFalse(direct.hasSecret());
        assertNull(direct.buildRequest(WEBHOOK_URL, false));
    }

    @Test public void buildRequestOnlyOnExplicitSaveAndNoRefillStoredSecret() {
        WebhookSecretDraft draft = new WebhookSecretDraft(true);
        assertEquals(WebhookSecretDraft.Action.KEEP, draft.getAction());
        assertFalse(draft.hasSecret());
        WebhookRequest keep = draft.buildRequest(WEBHOOK_URL, false);
        assertNotNull(keep);
        assertEquals(OwnerBotDtos.SECRET_ACTION_KEEP, keep.getSecretAction());
        assertNull(keep.getSecretToken());
        assertFalse("stored server secret is never refilled", draft.hasSecret());

        FakeRepo repo = new FakeRepo();
        Captured callback = new Captured();
        assertTrue(draft.save(repo, BOT_ID, WEBHOOK_URL, false, callback));
        assertNull(repo.putCalls.get(0).request.getSecretToken());
        assertFalse("duplicate save while pending is rejected",
                draft.save(repo, BOT_ID, WEBHOOK_URL, false, callback));
        assertEquals(1, repo.putCalls.size());
        repo.putCalls.get(0).success(delivery(true));
        assertNotNull(callback.value);
        assertTrue(callback.value.isSecretConfigured());
        assertEquals(WebhookSecretDraft.Action.KEEP, draft.getAction());
        assertFalse(draft.hasSecret());
        assertNull(draft.buildRequest(WEBHOOK_URL, false).getSecretToken());

        assertTrue(draft.chooseReplace());
        assertTrue(draft.setSecret("replacement_secret"));
        FakeRepo repo2 = new FakeRepo();
        Captured callback2 = new Captured();
        assertTrue(draft.save(repo2, BOT_ID, WEBHOOK_URL, false, callback2));
        assertFalse("secret only moves into explicit request", draft.hasSecret());
        WebhookRequest sent = repo2.putCalls.get(0).request;
        assertEquals("replacement_secret", sent.getSecretToken());
        repo2.putCalls.get(0).success(delivery(true));
        assertNull("terminal success clears request secret", sent.getSecretToken());
        assertEquals(WebhookSecretDraft.Action.KEEP, draft.getAction());
        assertFalse(draft.hasSecret());
        assertNull(draft.buildRequest(WEBHOOK_URL, false).getSecretToken());
        assertFalse(draft.toString().contains("replacement_secret"));
        assertTrue(draft.toString().contains("<cleared>"));

        for (Field field : WebhookSecretDraft.class.getDeclaredFields()) {
            if ("secret".equals(field.getName())) {
                assertEquals("owned secret must be char[], not a stable String/DTO",
                        char[].class, field.getType());
            }
        }
    }

    @Test public void localValidationRejectsBeforeAnyRepositoryCall() {
        FakeRepo repo = new FakeRepo();
        Captured callback = new Captured();
        WebhookSecretDraft draft = new WebhookSecretDraft(false);
        assertFalse(draft.save(repo, BOT_ID, WEBHOOK_URL, false, callback));
        assertTrue(repo.putCalls.isEmpty());

        assertTrue(draft.setSecret("valid_secret"));
        assertFalse(draft.save(repo, BOT_ID, "http://insecure.example/hook", false, callback));
        assertTrue(repo.putCalls.isEmpty());
        assertNull(callback.value);
        assertNull(callback.failure);

        WebhookSecretDraft configured = new WebhookSecretDraft(true);
        configured.chooseClear();
        // CLEAR does not need a secret and is valid for an existing configured secret.
        WebhookRequest clear = configured.buildRequest(WEBHOOK_URL, false);
        assertNotNull(clear);
        assertEquals(OwnerBotDtos.SECRET_ACTION_CLEAR, clear.getSecretAction());
    }

    @Test public void repositoryCancelClear() throws Exception {
        MockWebServer server = new MockWebServer();
        server.start();
        try {
            Moshi moshi = new Moshi.Builder().build();
            MyBotsApi api = new Retrofit.Builder()
                    .baseUrl(server.url("/"))
                    .client(new OkHttpClient())
                    .addConverterFactory(MoshiConverterFactory.create(moshi))
                    .build()
                    .create(MyBotsApi.class);
            RetrofitMyBotsRepository repository = new RetrofitMyBotsRepository(api, moshi);

            server.enqueue(new MockResponse().setResponseCode(200).setBody(DELIVERY_JSON)
                    .setHeadersDelay(300, TimeUnit.MILLISECONDS));
            WebhookSecretDraft draft = new WebhookSecretDraft(false);
            assertTrue(draft.setSecret("secret_repository_cancel"));
            Captured callback = new Captured();
            assertTrue(draft.save(repository, BOT_ID, WEBHOOK_URL, false, callback));
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
            draft.onBackground();
            assertFalse("cancelled draft save must not publish",
                    callback.await(600));
            assertNull(callback.value);
            assertNull(callback.failure);
            assertFalse(draft.hasSecret());

            server.enqueue(new MockResponse().setResponseCode(200).setBody(DELIVERY_JSON)
                    .setHeadersDelay(300, TimeUnit.MILLISECONDS));
            WebhookRequest direct = new WebhookRequest(WEBHOOK_URL,
                    OwnerBotDtos.SECRET_ACTION_REPLACE, "secret_direct_cancel", false);
            Captured directCallback = new Captured();
            MyBotsRepository.Cancellable handle =
                    repository.putWebhook(BOT_ID, direct, directCallback);
            assertNotNull(server.takeRequest(5, TimeUnit.SECONDS));
            handle.cancel();
            assertNull("repository cancel clears request secret immediately",
                    direct.getSecretToken());
            assertFalse("cancelled repository callback must not publish",
                    directCallback.await(600));
            assertNull(directCallback.value);
            assertNull(directCallback.failure);
        } finally {
            server.shutdown();
        }
    }

    // ---------------------------------------------------------------- fixtures

    private static DeliveryDto delivery(boolean secretConfigured) {
        return new DeliveryDto("WEBHOOK", WEBHOOK_URL, secretConfigured,
                0L, 0L, null, null, null, null, 1L);
    }

    private static final class Captured implements MyBotsRepository.Callback<DeliveryDto> {
        final CountDownLatch latch = new CountDownLatch(1);
        DeliveryDto value;
        MyBotsRepository.Failure failure;

        public void onSuccess(DeliveryDto value) {
            this.value = value;
            latch.countDown();
        }

        public void onFailure(MyBotsRepository.Failure failure) {
            this.failure = failure;
            latch.countDown();
        }

        boolean await(long millis) throws InterruptedException {
            return latch.await(millis, TimeUnit.MILLISECONDS);
        }
    }

    private static final class PutCall implements MyBotsRepository.Cancellable {
        final String botId;
        final WebhookRequest request;
        final MyBotsRepository.Callback<DeliveryDto> callback;
        boolean cancelled;

        PutCall(String botId, WebhookRequest request,
                MyBotsRepository.Callback<DeliveryDto> callback) {
            this.botId = botId;
            this.request = request;
            this.callback = callback;
        }

        public void cancel() { cancelled = true; }

        void success(DeliveryDto delivery) { callback.onSuccess(delivery); }

        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class FakeRepo implements MyBotsRepository {
        final List<PutCall> putCalls = new ArrayList<>();

        public Cancellable listBots(int limit, String cursor,
                                    Callback<OwnerBotDtos.OwnerBotPageDto> callback) {
            throw new AssertionError("unexpected listBots");
        }
        public Cancellable createBot(String idempotencyKey, OwnerBotDtos.CreateBotRequest request,
                                     Callback<FreshBotCredentialDto> callback) {
            throw new AssertionError("unexpected createBot");
        }
        public Cancellable getBot(String botId, Callback<OwnerBotDtos.OwnerBotDto> callback) {
            throw new AssertionError("unexpected getBot");
        }
        public Cancellable updateBot(String botId, OwnerBotDtos.PatchBotRequest request,
                                     Callback<OwnerBotDtos.OwnerBotDto> callback) {
            throw new AssertionError("unexpected updateBot");
        }
        public Cancellable replaceCommands(String botId, OwnerBotDtos.CommandsRequest request,
                                           Callback<OwnerBotDtos.CommandsDto> callback) {
            throw new AssertionError("unexpected replaceCommands");
        }
        public Cancellable rotateToken(String botId, String idempotencyKey,
                                       Callback<FreshBotCredentialDto> callback) {
            throw new AssertionError("unexpected rotateToken");
        }
        public Cancellable revokeToken(String botId,
                                       Callback<OwnerBotDtos.OwnerBotDto> callback) {
            throw new AssertionError("unexpected revokeToken");
        }
        public Cancellable deleteBot(String botId, CompletionCallback callback) {
            throw new AssertionError("unexpected deleteBot");
        }
        public Cancellable putWebhook(String botId, WebhookRequest request,
                                      Callback<DeliveryDto> callback) {
            PutCall call = new PutCall(botId, request, callback);
            putCalls.add(call);
            return call;
        }
        public Cancellable deleteWebhook(String botId, boolean dropPendingUpdates,
                                         Callback<DeliveryDto> callback) {
            throw new AssertionError("unexpected deleteWebhook");
        }
        public Cancellable getDelivery(String botId, Callback<DeliveryDto> callback) {
            throw new AssertionError("unexpected getDelivery");
        }
    }
}
