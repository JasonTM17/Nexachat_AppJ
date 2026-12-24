package com.nexachat.summary.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNull;
import com.squareup.moshi.Moshi;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.di.SummaryModule;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.ResponseBody;
import okio.Timeout;
import org.junit.Test;
import retrofit2.Call;
import retrofit2.Response;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.nexachat.summary.SummaryTestServer;
import com.nexachat.summary.api.SummaryApi;
import com.nexachat.summary.dto.SummaryRequest;
import com.nexachat.summary.dto.SummaryResponse;
import com.nexachat.summary.model.SummaryError;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryScope;
public final class SummaryRepositoryTest {
    private static final long EXPECTED_CACHE_TTL_MILLIS = 5 * 60 * 1000L;

    @Test
    public void retrofitUsesContractPathBodyAndParsesSummary() throws Exception {
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        try (SummaryTestServer server = new SummaryTestServer(exchange -> {
            path.set(exchange.getRequestURI().getPath());
            requestBody.set(SummaryTestServer.requestBody(exchange));
            SummaryTestServer.respond(exchange, 200, responseJson("summary-1", false));
        })) {
            SummaryRepository repository = new SummaryRepository(api(server.baseUrl()));
            ResultCapture result = request(repository, "conversation-1",
                    new SummaryRequest(SummaryScope.LAST_N, 25, SummaryLanguage.EN, false));

            assertNotNull(result.response.get());
            assertEquals("/api/v1/conversations/conversation-1/summary", path.get());
            assertTrue(requestBody.get().contains("\"scope\":\"LAST_N\""));
            assertTrue(requestBody.get().contains("\"limit\":25"));
            assertTrue(requestBody.get().contains("\"language\":\"EN\""));
            assertTrue(requestBody.get().contains("\"refresh\":false"));
            assertTrue(requestBody.get().contains("\"timeZone\":"));
            assertEquals("conversation-1", result.response.get().getConversationId());
            assertEquals("Overview", result.response.get().getOverview());
            assertEquals("message-1", result.response.get().getKeyPoints().get(0).getMessageIds().get(0));
        }
    }

    @Test
    public void localRequestsRejectLegacyResultsAndDoNotFallBackOnAnOlderServer() throws Exception {
        AtomicInteger localCalls = new AtomicInteger();
        AtomicInteger legacyCalls = new AtomicInteger();
        try (SummaryTestServer server = new SummaryTestServer(exchange -> {
            if ("/api/v1/conversations/conversation-1/summary/local".equals(
                    exchange.getRequestURI().getPath())) {
                switch (localCalls.incrementAndGet()) {
                    case 1 -> SummaryTestServer.respond(exchange, 404,
                            "{\"error\":{\"code\":\"NOT_FOUND\"}}");
                    case 2 -> SummaryTestServer.redirect(exchange,
                            "/api/v1/conversations/conversation-1/summary");
                    case 3 -> SummaryTestServer.respond(exchange, 200, responseJson("wrong-engine", false)
                            .replace("\"generatedBy\":\"LOCAL\"", "\"generatedBy\":\"LLM\""));
                    default -> SummaryTestServer.respond(exchange, 200, responseJson("local-result", false));
                }
            } else {
                legacyCalls.incrementAndGet();
                SummaryTestServer.respond(exchange, 200, responseJson("legacy-ai", false)
                        .replace("\"generatedBy\":\"LOCAL\"", "\"generatedBy\":\"LLM\""));
            }
        })) {
            SummaryRepository repository = new SummaryRepository(api(server.baseUrl()));
            assertEquals("legacy-ai", request(repository, "conversation-1", unread())
                    .response.get().getSummaryId());

            for (int attempt = 0; attempt < 3; attempt++) {
                ResultCapture local = new ResultCapture();
                repository.requestLocally("conversation-1", unread(), local);
                await(local.completed);
                assertEquals(SummaryError.LOCAL_MODE_UNAVAILABLE, local.error.get());
                assertNull(local.response.get());
            }
            assertFalse(repository.findCachedLocalById("conversation-1", unread(), "legacy-ai").isPresent());
            assertFalse(repository.findCachedLocalById("conversation-1", unread(), "wrong-engine").isPresent());

            ResultCapture local = new ResultCapture();
            repository.requestLocally("conversation-1", unread(), local);
            await(local.completed);
            assertEquals("local-result", local.response.get().getSummaryId());
            assertTrue(repository.findCachedLocalById("conversation-1", unread(), "local-result").isPresent());
            assertTrue(repository.findCachedById("conversation-1", unread(), "legacy-ai").isPresent());
            assertEquals(1, legacyCalls.get());
            assertEquals(4, localCalls.get());
        }
    }

    @Test
    public void mapsServerErrorCodesToStableSummaryErrors() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (SummaryTestServer server = new SummaryTestServer(exchange -> {
            int call = calls.incrementAndGet();
            if (call == 1) {
                SummaryTestServer.respond(exchange, 400,
                        "{\"error\":{\"code\":\"TOO_FEW_MESSAGES\",\"message\":\"synthetic\"}}");
            } else if (call == 2) {
                SummaryTestServer.respond(exchange, 403,
                        "{\"error\":{\"code\":\"NOT_MEMBER\",\"message\":\"synthetic\"}}");
            } else if (call == 3) {
                SummaryTestServer.respond(exchange, 429,
                        "{\"error\":{\"code\":\"RATE_LIMITED\",\"message\":\"synthetic\"}}");
            } else if (call == 4) {
                SummaryTestServer.respond(exchange, 400,
                        "{\"error\":{\"code\":\"VALIDATION_FAILED\",\"message\":\"synthetic\"}}");
            } else if (call == 5) {
                SummaryTestServer.respond(exchange, 429,
                        "{\"error\":{\"code\":\"UNEXPECTED_CODE\",\"message\":\"synthetic\"}}");
            } else if (call == 6) {
                SummaryTestServer.respond(exchange, 403,
                        "{\"error\":{\"code\":\"UNEXPECTED_CODE\",\"message\":\"synthetic\"}}");
            } else if (call == 7) {
                SummaryTestServer.respond(exchange, 409,
                        "{\"error\":{\"code\":\"E2EE_AI_UNAVAILABLE\",\"message\":\"synthetic\"}}");
            } else {
                SummaryTestServer.respond(exchange, 400,
                        "{\"error\":{\"code\":\"INVALID_TIME_ZONE\",\"message\":\"synthetic\"}}");
            }
        })) {
            SummaryRepository repository = new SummaryRepository(api(server.baseUrl()));
            assertEquals(SummaryError.TOO_FEW, requestError(repository));
            assertEquals(SummaryError.NOT_MEMBER, requestError(repository));
            assertEquals(SummaryError.RATE_LIMITED, requestError(repository));
            assertEquals(SummaryError.UNKNOWN, requestError(repository));
            assertEquals(SummaryError.RATE_LIMITED, requestError(repository));
            assertEquals(SummaryError.NOT_MEMBER, requestError(repository));
            assertEquals(SummaryError.E2EE_UNAVAILABLE, requestError(repository));
            assertEquals(SummaryError.INVALID_TIME_ZONE, requestError(repository));
        }
    }

    @Test
    public void networkFailureMapsToNetworkError() throws Exception {
        SummaryTestServer server = new SummaryTestServer(exchange ->
                SummaryTestServer.respond(exchange, 200, responseJson("unused", false)));
        String unavailableUrl = server.baseUrl();
        server.close();

        assertEquals(SummaryError.NETWORK,
                requestError(new SummaryRepository(api(unavailableUrl))));
    }

    @Test
    public void cacheExpiresAtFiveMinutesAndReportsCachedResponses() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicLong now = new AtomicLong(1_000L);
        try (SummaryTestServer server = new SummaryTestServer(exchange -> {
            int call = calls.incrementAndGet();
            SummaryTestServer.respond(exchange, 200, responseJson("summary-" + call, false));
        })) {
            SummaryRepository repository = new SummaryRepository(api(server.baseUrl()), now::get);
            ResultCapture original = request(repository, "conversation-1", unread());
            assertEquals("summary-1", original.response.get().getSummaryId());
            assertFalse(original.response.get().isCached());

            now.addAndGet(EXPECTED_CACHE_TTL_MILLIS - 1L);
            ResultCapture cached = request(repository, "conversation-1", unread());
            assertEquals("summary-1", cached.response.get().getSummaryId());
            assertTrue(cached.response.get().isCached());
            assertEquals(1, calls.get());

            now.incrementAndGet();
            ResultCapture expired = request(repository, "conversation-1", unread());
            assertEquals("summary-2", expired.response.get().getSummaryId());
            assertFalse(expired.response.get().isCached());
            assertEquals(2, calls.get());
        }
    }

    @Test
    public void cacheIsKeyedByConversationAndScope() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (SummaryTestServer server = new SummaryTestServer(exchange -> {
            int call = calls.incrementAndGet();
            SummaryTestServer.respond(exchange, 200, responseJson("summary-" + call, false));
        })) {
            SummaryRepository repository = new SummaryRepository(api(server.baseUrl()));

            assertEquals("summary-1", request(repository, "conversation-1", unread())
                    .response.get().getSummaryId());
            assertEquals("summary-1", request(repository, "conversation-1", unread())
                    .response.get().getSummaryId());
            assertEquals(1, calls.get());

            assertEquals("summary-2", request(repository, "conversation-2", unread())
                    .response.get().getSummaryId());
            assertEquals("summary-3", request(repository, "conversation-1",
                    new SummaryRequest(SummaryScope.TODAY, null, SummaryLanguage.AUTO, false))
                    .response.get().getSummaryId());
            assertEquals(3, calls.get());
        }
    }

    @Test
    public void cacheIsKeyedByCountZoneAndLocalDay() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        // 23:58 in Vietnam; four minutes later the local day has changed but the entry is young.
        AtomicLong now = new AtomicLong(Instant.parse("2026-11-17T16:58:00Z").toEpochMilli());
        try (SummaryTestServer server = new SummaryTestServer(exchange -> {
            int call = calls.incrementAndGet();
            SummaryTestServer.respond(exchange, 200, responseJson("summary-" + call, false));
        })) {
            SummaryRepository repository = new SummaryRepository(api(server.baseUrl()), now::get);

            request(repository, "conversation-1", lastN(20, "Asia/Ho_Chi_Minh"));
            request(repository, "conversation-1", lastN(20, "Asia/Ho_Chi_Minh"));
            assertEquals(1, calls.get());

            request(repository, "conversation-1", lastN(50, "Asia/Ho_Chi_Minh"));
            assertEquals(2, calls.get());

            request(repository, "conversation-1", today("Asia/Ho_Chi_Minh"));
            request(repository, "conversation-1", today("Asia/Ho_Chi_Minh"));
            assertEquals(3, calls.get());

            // Same local day, different zone id: the key names the zone, so it is not replayed.
            request(repository, "conversation-1", today("+07:00"));
            assertEquals(4, calls.get());

            now.addAndGet(TimeUnit.MINUTES.toMillis(4));
            request(repository, "conversation-1", today("Asia/Ho_Chi_Minh"));
            assertEquals(5, calls.get());
        }
    }

    @Test
    public void losingMembershipDropsEveryCachedSummary() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (SummaryTestServer server = new SummaryTestServer(exchange -> {
            int call = calls.incrementAndGet();
            if (call == 2) {
                SummaryTestServer.respond(exchange, 403,
                        "{\"error\":{\"code\":\"NOT_MEMBER\",\"message\":\"synthetic\"}}");
            } else {
                SummaryTestServer.respond(exchange, 200, responseJson("summary-" + call, false));
            }
        })) {
            SummaryRepository repository = new SummaryRepository(api(server.baseUrl()));
            request(repository, "conversation-1", unread());
            assertEquals(1, calls.get());

            ResultCapture denied = request(repository, "conversation-1",
                    new SummaryRequest(SummaryScope.UNREAD, null, SummaryLanguage.AUTO, true));
            assertEquals(SummaryError.NOT_MEMBER, denied.error.get());

            // The entry cached before access was lost must not be replayed.
            ResultCapture after = request(repository, "conversation-1", unread());
            assertEquals("summary-3", after.response.get().getSummaryId());
            assertEquals(3, calls.get());
        }
    }

    @Test
    public void clearCacheForcesTheNextRequestToTheNetwork() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        try (SummaryTestServer server = new SummaryTestServer(exchange -> {
            int call = calls.incrementAndGet();
            SummaryTestServer.respond(exchange, 200, responseJson("summary-" + call, false));
        })) {
            SummaryRepository repository = new SummaryRepository(api(server.baseUrl()));
            request(repository, "conversation-1", unread());
            request(repository, "conversation-1", unread());
            assertEquals(1, calls.get());

            repository.clearCache();

            assertEquals("summary-2", request(repository, "conversation-1", unread())
                    .response.get().getSummaryId());
            assertEquals(2, calls.get());
        }
    }

    @Test
    public void findCachedByIdReturnsOnlyTheSavedSummary() throws Exception {
        try (SummaryTestServer server = new SummaryTestServer(exchange ->
                SummaryTestServer.respond(exchange, 200, responseJson("summary-1", false)))) {
            SummaryRepository repository = new SummaryRepository(api(server.baseUrl()));
            request(repository, "conversation-1", unread());

            assertTrue(repository.findCachedById("conversation-1", unread(), "summary-1")
                    .isPresent());
            assertFalse(repository.findCachedById("conversation-1", unread(), "summary-2")
                    .isPresent());
            assertFalse(repository.findCachedById("conversation-2", unread(), "summary-1")
                    .isPresent());
            assertFalse(repository.findCachedById("conversation-1", lastN(20, "Asia/Ho_Chi_Minh"),
                    "summary-1").isPresent());
        }
    }

    @Test
    public void cacheClearFencesAPendingResponseAndItsSuccessCallback() {
        ControlledApi api = new ControlledApi();
        SummaryRepository repository = new SummaryRepository(api);
        ResultCapture old = new ResultCapture();
        repository.request("conversation-1", unread(), old);

        repository.clearCache();
        api.calls.get(0).succeed(summary("old"));

        assertNull(old.response.get());
        assertFalse(repository.findCachedById("conversation-1", unread(), "old").isPresent());
        repository.request("conversation-1", unread(), new ResultCapture());
        assertEquals(2, api.calls.size());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void clearCacheClearsStaticCitationContextCache() throws Exception {
        java.lang.reflect.Field field = com.nexachat.feature.summary.ui.SummaryBottomSheetFragment.class
                .getDeclaredField("CITATION_CONTEXT_CACHE");
        field.setAccessible(true);
        java.util.Map<String, Object> cache = (java.util.Map<String, Object>) field.get(null);
        cache.clear();
        cache.put("session-token-1", new Object());
        assertEquals(1, cache.size());

        SummaryRepository repository = new SummaryRepository(new ControlledApi());
        repository.clearCache();

        assertTrue(cache.isEmpty());
    }

    @Test
    public void aNewSessionWithTheSameConsentCannotReplayThePreviousAccountsSummary() {
        ControlledApi api = new ControlledApi();
        SessionEvents sessions = new SessionEvents();
        SummaryRepository repository = SummaryModule.provideSummaryRepository(api, sessions);
        sessions.emitSessionAvailable();
        repository.request("conversation-1", unread(), new ResultCapture());
        api.calls.get(0).succeed(summary("account-a"));
        assertTrue(repository.findCachedById("conversation-1", unread(), "account-a").isPresent());

        sessions.emitSessionClosing();
        sessions.emitLoggedOut();
        sessions.emitSessionAvailable();
        ResultCapture accountB = new ResultCapture();
        repository.request("conversation-1", unread(), accountB);

        assertNull(accountB.response.get());
        assertEquals(2, api.calls.size());
        api.calls.get(1).succeed(summary("account-b"));
        assertEquals("account-b", accountB.response.get().getSummaryId());
    }

    @Test
    public void sessionClosingFencesAPendingFillAndBlocksNewRequestsUntilLogin() {
        ControlledApi api = new ControlledApi();
        SessionEvents sessions = new SessionEvents();
        SummaryRepository repository = new SummaryRepository(api, sessions);
        sessions.emitSessionAvailable();
        ResultCapture old = new ResultCapture();
        repository.request("conversation-1", unread(), old);

        sessions.emitSessionClosing();
        api.calls.get(0).succeed(summary("closed-session"));
        assertNull(old.response.get());
        assertFalse(repository.findCachedById("conversation-1", unread(), "closed-session").isPresent());
        ResultCapture closed = new ResultCapture();
        repository.request("conversation-1", unread(), closed);
        assertEquals(SummaryError.UNKNOWN, closed.error.get());
        assertEquals(1, api.calls.size());

        sessions.emitSessionAvailable();
        repository.request("conversation-1", unread(), new ResultCapture());
        assertEquals(2, api.calls.size());
    }

    @Test
    public void directAccountReplacementAndReauthenticationInvalidateSummaryCache() {
        ControlledApi api = new ControlledApi();
        SessionEvents sessions = new SessionEvents();
        SummaryRepository repository = new SummaryRepository(api, sessions);
        sessions.emitSessionAvailable();
        repository.request("conversation-1", unread(), new ResultCapture());
        api.calls.get(0).succeed(summary("account-a"));

        sessions.emitSessionAvailable();
        repository.request("conversation-1", unread(), new ResultCapture());
        assertEquals(2, api.calls.size());
        api.calls.get(1).succeed(summary("account-b"));
        sessions.emitReauthenticationRequired();
        assertFalse(repository.findCachedById("conversation-1", unread(), "account-b").isPresent());
    }

    @Test
    public void timedRateLimitAllowsCachedReadsAndStopsAtTheSessionBoundary() {
        ControlledApi api = new ControlledApi();
        SessionEvents sessions = new SessionEvents();
        SummaryRepository repository = new SummaryRepository(api, sessions,
                System::currentTimeMillis, () -> 5_000L);
        sessions.emitSessionAvailable();
        repository.request("conversation-1", unread(), new ResultCapture());
        api.calls.get(0).succeed(summary("cached-before-limit"));
        repository.request("conversation-2", unread(), new ResultCapture());
        api.calls.get(1).error(429, """
                {"error":{"code":"RATE_LIMITED","details":{"retryAfterSeconds":75}}}
                """);

        ResultCapture cached = new ResultCapture();
        repository.request("conversation-1", unread(), cached);
        assertEquals("cached-before-limit", cached.response.get().getSummaryId());
        assertTrue(cached.response.get().isCached());
        ResultCapture blocked = new ResultCapture();
        repository.request("conversation-3", unread(), blocked);
        assertEquals(SummaryError.RATE_LIMITED, blocked.error.get());
        assertEquals(75_000, repository.remainingRetryMillis());
        assertEquals(2, api.calls.size());

        sessions.emitSessionAvailable();
        repository.request("conversation-3", unread(), new ResultCapture());
        assertEquals(0, repository.remainingRetryMillis());
        assertEquals(3, api.calls.size());
    }

    @Test
    public void aRateLimitFromAnExpiredSessionCannotBlockTheNewSession() {
        ControlledApi api = new ControlledApi();
        SessionEvents sessions = new SessionEvents();
        SummaryRepository repository = new SummaryRepository(api, sessions,
                System::currentTimeMillis, () -> 5_000L);
        sessions.emitSessionAvailable();
        repository.request("conversation-1", unread(), new ResultCapture());
        sessions.emitSessionAvailable();
        api.calls.get(0).error(429, """
                {"error":{"code":"RATE_LIMITED","details":{"retryAfterSeconds":75}}}
                """);
        repository.request("conversation-1", unread(), new ResultCapture());
        assertEquals(0, repository.remainingRetryMillis());
        assertEquals(2, api.calls.size());
    }

    @Test
    public void anOlderResponseCannotReplaceANewerRefresh() {
        ControlledApi api = new ControlledApi();
        SummaryRepository repository = new SummaryRepository(api);
        ResultCapture old = new ResultCapture();
        repository.request("conversation-1", unread(), old);
        repository.request("conversation-1", refreshUnread(), new ResultCapture());

        api.calls.get(1).succeed(summary("fresh"));
        api.calls.get(0).succeed(summary("old"));

        assertEquals("old", old.response.get().getSummaryId());
        assertTrue(repository.findCachedById("conversation-1", unread(), "fresh").isPresent());
        assertFalse(repository.findCachedById("conversation-1", unread(), "old").isPresent());
    }

    @Test
    public void aFailedNewerRefreshDoesNotRestoreOlderFillEligibility() {
        ControlledApi api = new ControlledApi();
        SummaryRepository repository = new SummaryRepository(api);
        repository.request("conversation-1", unread(), new ResultCapture());
        ResultCapture fresh = new ResultCapture();
        repository.request("conversation-1", refreshUnread(), fresh);

        api.calls.get(1).fail(new IOException("synthetic"));
        api.calls.get(0).succeed(summary("old"));

        assertEquals(SummaryError.NETWORK, fresh.error.get());
        assertFalse(repository.findCachedById("conversation-1", unread(), "old").isPresent());
        repository.request("conversation-1", unread(), new ResultCapture());
        assertEquals(3, api.calls.size());
    }

    @Test
    public void distinctKeysCanFillIndependentlyAndCanceledCallsCannotFill() {
        ControlledApi api = new ControlledApi();
        SummaryRepository repository = new SummaryRepository(api);
        SummaryRepository.Cancellable canceled = repository.request(
                "conversation-1", unread(), new ResultCapture());
        repository.request("conversation-2", unread(), new ResultCapture());
        canceled.cancel();
        api.calls.get(0).succeed(summary("canceled"));
        api.calls.get(1).succeed(summary("other"));

        assertFalse(repository.findCachedById("conversation-1", unread(), "canceled").isPresent());
        assertTrue(repository.findCachedById("conversation-2", unread(), "other").isPresent());
    }

    @Test
    public void enqueueFailureIsReportedAndTheNextRequestCanRecover() {
        ControlledApi api = new ControlledApi();
        api.enqueueFailure = true;
        SummaryRepository repository = new SummaryRepository(api);
        ResultCapture failed = new ResultCapture();

        repository.request("conversation-1", unread(), failed);

        assertEquals(SummaryError.UNKNOWN, failed.error.get());
        api.enqueueFailure = false;
        ResultCapture next = new ResultCapture();
        repository.request("conversation-1", unread(), next);
        api.calls.get(1).succeed(summary("recovered"));
        assertTrue(repository.findCachedById("conversation-1", unread(), "recovered").isPresent());
    }

    @Test
    public void requestedLanguagesHaveIndependentCacheIdentity() {
        ControlledApi api = new ControlledApi();
        SummaryRepository repository = new SummaryRepository(api);
        repository.request("conversation-1", unread(), new ResultCapture());
        api.calls.get(0).succeed(summary("auto"));

        repository.request("conversation-1",
                new SummaryRequest(SummaryScope.UNREAD, null, SummaryLanguage.EN, false),
                new ResultCapture());

        assertEquals(2, api.calls.size());
    }

    @Test
    public void summaryRoutesCarryTheSessionBoundRequestTag() {
        SummaryApi api = new Retrofit.Builder()
                .baseUrl("https://example.test/")
                .addConverterFactory(MoshiConverterFactory.create())
                .build()
                .create(SummaryApi.class);
        Request summarize = api.summarize("conversation-1",
                new SummaryRequest(SummaryScope.UNREAD, null, SummaryLanguage.AUTO, false),
                new SessionBoundRequest(55L)).request();
        Request local = api.summarizeLocally("conversation-1",
                new SummaryRequest(SummaryScope.UNREAD, null, SummaryLanguage.AUTO, false),
                new SessionBoundRequest(56L)).request();

        assertEquals("POST", summarize.method());
        assertEquals("/api/v1/conversations/conversation-1/summary", summarize.url().encodedPath());
        assertEquals(55L, summarize.tag(SessionBoundRequest.class).epoch());
        assertEquals("POST", local.method());
        assertEquals("/api/v1/conversations/conversation-1/summary/local", local.url().encodedPath());
        assertEquals(56L, local.tag(SessionBoundRequest.class).epoch());
    }

    @Test
    public void sessionEpochSwitchCancelsQueuedSummaryAndBindsReplacementToNewEpoch() {
        ControlledApi api = new ControlledApi();
        SessionEvents sessions = new SessionEvents();
        AtomicLong loginEpoch = new AtomicLong(7L);
        AtomicBoolean admitted = new AtomicBoolean(true);
        SummaryRepository repository = new SummaryRepository(api, sessions,
                System::currentTimeMillis, () -> 5_000L,
                loginEpoch::get, epoch -> admitted.get() && loginEpoch.get() == epoch);
        sessions.emitSessionAvailable();
        ResultCapture accountA = new ResultCapture();
        repository.request("conversation-1", unread(), accountA);

        assertEquals(1, api.sessions.size());
        assertEquals(7L, api.sessions.get(0).epoch());
        assertEquals(1, api.calls.size());
        assertTrue(api.calls.get(0).isEnqueued());

        loginEpoch.set(8L);
        sessions.emitSessionClosing();
        sessions.emitLoggedOut();
        sessions.emitSessionAvailable();
        assertTrue(api.calls.get(0).isCanceled());
        api.calls.get(0).succeed(summary("account-a"));
        assertNull(accountA.response.get());
        assertFalse(repository.findCachedById("conversation-1", unread(), "account-a").isPresent());

        ResultCapture accountB = new ResultCapture();
        repository.request("conversation-1", unread(), accountB);
        assertEquals(2, api.sessions.size());
        assertEquals(8L, api.sessions.get(1).epoch());
        assertEquals(2, api.calls.size());
        api.calls.get(1).succeed(summary("account-b"));
        assertEquals("account-b", accountB.response.get().getSummaryId());
    }

    @Test
    public void staleLoginEpochCapturedBeforeApiCallIsNotEnqueued() {
        ControlledCall call = new ControlledCall(false);
        AtomicLong loginEpoch = new AtomicLong(7L);
        SummaryApi api = new SummaryApi() {
            @Override
            public Call<SummaryResponse> summarize(String id, SummaryRequest request, SessionBoundRequest session) {
                assertEquals(7L, session.epoch());
                // The account changes while the request is being built for the previous epoch.
                loginEpoch.set(8L);
                return call;
            }

            @Override
            public Call<SummaryResponse> summarizeLocally(
                    String id, SummaryRequest request, SessionBoundRequest session) {
                throw new AssertionError("local route not expected");
            }
        };
        SessionEvents sessions = new SessionEvents();
        SummaryRepository repository = new SummaryRepository(api, sessions,
                System::currentTimeMillis, () -> 5_000L,
                loginEpoch::get, epoch -> loginEpoch.get() == epoch);
        ResultCapture result = new ResultCapture();

        repository.request("conversation-1", unread(), result);

        assertEquals(SummaryError.UNKNOWN, result.error.get());
        assertNull(result.response.get());
        assertFalse(call.isEnqueued());
        assertTrue(call.isCanceled());
    }

    @Test
    public void unadmittedSessionEpochFailsBeforeCreatingAnApiCall() {
        ControlledApi api = new ControlledApi();
        SessionEvents sessions = new SessionEvents();
        SummaryRepository repository = new SummaryRepository(api, sessions,
                System::currentTimeMillis, () -> 5_000L, () -> 9L, epoch -> false);
        ResultCapture result = new ResultCapture();

        repository.request("conversation-1", unread(), result);

        assertEquals(SummaryError.UNKNOWN, result.error.get());
        assertNull(result.response.get());
        assertTrue(api.sessions.isEmpty());
        assertTrue(api.calls.isEmpty());
    }

    private static SummaryRequest refreshUnread() {
        return new SummaryRequest(SummaryScope.UNREAD, null, SummaryLanguage.AUTO, true);
    }

    private static SummaryResponse summary(String id) {
        return new SummaryResponse(id, "conversation-1", 1, 5, 5, SummaryLanguage.EN,
                "LOCAL", null, null, false, "2026-11-21T10:00:00Z", "Overview",
                List.of(), List.of(), List.of(), List.of(), List.of(), List.of());
    }

    public static final class ControlledApi implements SummaryApi {
        public final List<ControlledCall> calls = new ArrayList<>();
        public final List<SummaryRequest> requests = new ArrayList<>();
        public final List<Boolean> localCalls = new ArrayList<>();
        public final List<SessionBoundRequest> sessions = new ArrayList<>();
        private boolean enqueueFailure;

        @Override
        public Call<SummaryResponse> summarize(
                String id, SummaryRequest request, SessionBoundRequest session) {
            requests.add(request);
            sessions.add(session);
            return recordCall(false);
        }

        @Override
        public Call<SummaryResponse> summarizeLocally(
                String id, SummaryRequest request, SessionBoundRequest session) {
            requests.add(request);
            sessions.add(session);
            return recordCall(true);
        }

        private Call<SummaryResponse> recordCall(boolean localOnly) {
            ControlledCall call = new ControlledCall(enqueueFailure);
            calls.add(call);
            localCalls.add(localOnly);
            return call;
        }
    }

    public static final class ControlledCall implements Call<SummaryResponse> {
        private final boolean enqueueFailure;
        private retrofit2.Callback<SummaryResponse> callback;
        private boolean canceled;
        private boolean enqueued;

        private ControlledCall(boolean enqueueFailure) {
            this.enqueueFailure = enqueueFailure;
        }

        @Override
        public void enqueue(retrofit2.Callback<SummaryResponse> value) {
            if (enqueueFailure) {
                throw new IllegalStateException("synthetic enqueue failure");
            }
            callback = value;
            enqueued = true;
        }

        public boolean isEnqueued() { return enqueued; }

        public void succeed(SummaryResponse response) { callback.onResponse(this, Response.success(response)); }
        public void fail(Throwable failure) { callback.onFailure(this, failure); }
        public void error(int code, String body) {
            callback.onResponse(this, Response.error(code,
                    ResponseBody.create(okhttp3.MediaType.get("application/json"), body)));
        }
        @Override public Response<SummaryResponse> execute() { throw new UnsupportedOperationException(); }
        @Override public boolean isExecuted() { return callback != null; }
        @Override public void cancel() { canceled = true; }
        @Override public boolean isCanceled() { return canceled; }
        @Override public Call<SummaryResponse> clone() { return new ControlledCall(enqueueFailure); }
        @Override public Request request() { return new Request.Builder().url("http://localhost/").build(); }
        @Override public Timeout timeout() { return Timeout.NONE; }
    }

    private static SummaryRequest unread() {
        return new SummaryRequest(SummaryScope.UNREAD, null, SummaryLanguage.AUTO, false);
    }

    private static SummaryRequest lastN(int limit, String zone) {
        return new SummaryRequest(SummaryScope.LAST_N, limit, SummaryLanguage.AUTO, false, zone);
    }

    private static SummaryRequest today(String zone) {
        return new SummaryRequest(SummaryScope.TODAY, null, SummaryLanguage.AUTO, false, zone);
    }

    private static SummaryError requestError(SummaryRepository repository) throws InterruptedException {
        CountDownLatch completed = new CountDownLatch(1);
        AtomicReference<SummaryError> error = new AtomicReference<>();
        repository.request("conversation-1", unread(),
                new SummaryRepository.Callback() {
                    @Override
                    public void onSuccess(SummaryResponse response) {
                        completed.countDown();
                    }

                    @Override
                    public void onError(SummaryError value) {
                        error.set(value);
                        completed.countDown();
                    }
                });
        await(completed);
        return error.get();
    }

    private static ResultCapture request(
            SummaryRepository repository,
            String conversationId,
            SummaryRequest request) throws InterruptedException {
        ResultCapture capture = new ResultCapture();
        repository.request(conversationId, request, capture);
        await(capture.completed);
        return capture;
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue("summary request timed out", latch.await(5, TimeUnit.SECONDS));
    }

    public static SummaryApi api(String baseUrl) {
        Moshi moshi = new Moshi.Builder().build();
        OkHttpClient client = new OkHttpClient();
        Retrofit retrofit = new Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
                .addConverterFactory(MoshiConverterFactory.create(moshi))
                .build();
        return SummaryModule.provideSummaryApi(retrofit, client);
    }

    public static String responseJson(String summaryId, boolean cached) {
        return responseJson(summaryId, cached, null, null, null);
    }

    public static String responseJson(
            String summaryId,
            boolean cached,
            String scope,
            Integer limit,
            String periodJson) {
        StringBuilder json = new StringBuilder()
                .append("{\"summaryId\":\"").append(summaryId).append("\",")
                .append("\"conversationId\":\"conversation-1\",")
                .append("\"fromSeq\":1,\"toSeq\":4,\"messageCount\":4,\"language\":\"VI\",")
                .append("\"generatedBy\":\"LOCAL\",\"model\":null,\"fallbackReason\":null,")
                .append("\"cached\":").append(cached).append(',')
                .append("\"createdAt\":\"2026-11-05T10:00:00Z\",")
                .append("\"overview\":\"Overview\",\"keyPoints\":[{\"text\":\"Point\",")
                .append("\"messageIds\":[\"message-1\"]}],\"decisions\":[],\"actionItems\":[],")
                .append("\"questions\":[],\"topics\":[\"topic\"],\"participants\":[]");
        if (scope != null) {
            json.append(",\"scope\":\"").append(scope).append('"');
        }
        if (limit != null) {
            json.append(",\"limit\":").append(limit);
        }
        if (periodJson != null) {
            json.append(",\"period\":").append(periodJson);
        }
        return json.append('}').toString();
    }

    private static final class ResultCapture implements SummaryRepository.Callback {
        private final CountDownLatch completed = new CountDownLatch(1);
        private final AtomicReference<SummaryResponse> response = new AtomicReference<>();
        private final AtomicReference<SummaryError> error = new AtomicReference<>();

        @Override
        public void onSuccess(SummaryResponse value) {
            response.set(value);
            completed.countDown();
        }

        @Override
        public void onError(SummaryError value) {
            error.set(value);
            completed.countDown();
        }
    }
}
