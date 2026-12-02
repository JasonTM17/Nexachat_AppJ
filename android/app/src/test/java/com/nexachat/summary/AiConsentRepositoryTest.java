package com.nexachat.summary;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import org.junit.Test;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.squareup.moshi.Moshi;

public final class AiConsentRepositoryTest {
    @Test
    public void refreshReadsConsentAndUpdateIsOptimisticUntilResponse() throws Exception {
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor()) {
            CountDownLatch patchReceived = new CountDownLatch(1);
            CountDownLatch releasePatch = new CountDownLatch(1);
            AtomicReference<String> requestBody = new AtomicReference<>();
            try (SummaryTestServer server = new SummaryTestServer(exchange -> {
                if ("GET".equals(exchange.getRequestMethod())) {
                    SummaryTestServer.respond(exchange, 200,
                            "{\"showPresence\":true,\"aiSummaryConsent\":true}");
                    return;
                }
                requestBody.set(SummaryTestServer.requestBody(exchange));
                patchReceived.countDown();
                try {
                    releasePatch.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                SummaryTestServer.respond(exchange, 200,
                        "{\"showPresence\":true,\"aiSummaryConsent\":false}");
            })) {
                AiConsentRepository repository = new AiConsentRepository(consentApi(server.baseUrl()),
                        new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())));
                assertFalse(repository.aiSummaryConsent().getValue());

                repository.refresh();
                awaitValue(repository, true);
                repository.setConsent(false);
                assertFalse(repository.aiSummaryConsent().getValue());
                assertTrue(patchReceived.await(5, TimeUnit.SECONDS));
                assertTrue(requestBody.get().contains("\"aiSummaryConsent\":false"));
                releasePatch.countDown();
                awaitValue(repository, false);
                assertEquals(null, repository.error().getValue());
            } finally {
                releasePatch.countDown();
            }
        }
    }

    @Test
    public void failedOptimisticUpdateRollsBackToConfirmedConsent() throws Exception {
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor()) {
            try (SummaryTestServer server = new SummaryTestServer(exchange -> {
                if ("GET".equals(exchange.getRequestMethod())) {
                    SummaryTestServer.respond(exchange, 200,
                            "{\"aiSummaryConsent\":true}");
                    return;
                }
                SummaryTestServer.requestBody(exchange);
                SummaryTestServer.respond(exchange, 500,
                        "{\"error\":{\"code\":\"INTERNAL_ERROR\",\"message\":\"synthetic\"}}");
            })) {
                AiConsentRepository repository = new AiConsentRepository(consentApi(server.baseUrl()),
                        new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())));
                repository.refresh();
                awaitValue(repository, true);

                repository.setConsent(false);
                assertFalse(repository.aiSummaryConsent().getValue());
                awaitError(repository, SummaryError.UNKNOWN);

                assertTrue(repository.aiSummaryConsent().getValue());
                assertEquals(SummaryError.UNKNOWN, repository.error().getValue());
                assertEquals(SummaryError.UNKNOWN, repository.updateError().getValue());

                repository.clearUpdateError();
                assertEquals(null, repository.updateError().getValue());
            }
        }
    }

    @Test
    public void backgroundRefreshFailureDoesNotEmitUpdateError() throws Exception {
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor()) {
            try (SummaryTestServer server = new SummaryTestServer(exchange -> SummaryTestServer.respond(
                    exchange, 500, "{\"error\":{\"code\":\"INTERNAL_ERROR\",\"message\":\"down\"}}"))) {
                AiConsentRepository repository = new AiConsentRepository(consentApi(server.baseUrl()),
                        new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())));
                repository.refresh();
                awaitError(repository, SummaryError.UNKNOWN);
                assertEquals(SummaryError.UNKNOWN, repository.error().getValue());
                assertEquals(null, repository.updateError().getValue());
            }
        }
    }

    @Test
    public void sessionBoundaryResetsConsentAndDoesNotShortCircuitOnUnconfirmedSetConsent()
            throws Exception {
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor()) {
            java.util.concurrent.atomic.AtomicInteger patchCount =
                    new java.util.concurrent.atomic.AtomicInteger();
            com.nexachat.core.network.SessionEvents sessionEvents =
                    new com.nexachat.core.network.SessionEvents();
            try (SummaryTestServer server = new SummaryTestServer(exchange -> {
                if ("GET".equals(exchange.getRequestMethod())) {
                    SummaryTestServer.respond(exchange, 200,
                            "{\"aiSummaryConsent\":true}");
                    return;
                }
                patchCount.incrementAndGet();
                SummaryTestServer.requestBody(exchange);
                SummaryTestServer.respond(exchange, 200,
                        "{\"aiSummaryConsent\":true}");
            })) {
                AiConsentRepository repository = new AiConsentRepository(
                        consentApi(server.baseUrl()),
                        new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())),
                        sessionEvents);
                repository.refresh();
                awaitValue(repository, true);
                assertTrue(repository.isConsentConfirmed());

                sessionEvents.emitLoggedOut();
                assertFalse(repository.aiSummaryConsent().getValue());
                assertFalse(repository.isConsentConfirmed());

                CountDownLatch confirmed = new CountDownLatch(1);
                repository.setConsent(true, confirmed::countDown);
                assertTrue(confirmed.await(5, TimeUnit.SECONDS));
                assertEquals(1, patchCount.get());
                assertTrue(repository.isConsentConfirmed());
            }
        }
    }

    @Test
    public void sessionBoundaryClearsUpdateErrorBeforeNextAccount() throws Exception {
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor()) {
            com.nexachat.core.network.SessionEvents sessionEvents =
                    new com.nexachat.core.network.SessionEvents();
            try (SummaryTestServer server = new SummaryTestServer(exchange -> {
                if ("PATCH".equals(exchange.getRequestMethod())) {
                    SummaryTestServer.requestBody(exchange);
                    SummaryTestServer.respond(exchange, 500,
                            "{\"error\":{\"code\":\"INTERNAL_ERROR\",\"message\":\"down\"}}");
                    return;
                }
                SummaryTestServer.respond(exchange, 200, "{\"aiSummaryConsent\":false}");
            })) {
                AiConsentRepository repository = new AiConsentRepository(
                        consentApi(server.baseUrl()),
                        new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())),
                        sessionEvents);
                repository.setConsent(true);
                awaitError(repository, SummaryError.UNKNOWN);
                assertEquals(SummaryError.UNKNOWN, repository.updateError().getValue());

                sessionEvents.emitLoggedOut();
                assertEquals(null, repository.updateError().getValue());
                assertEquals(null, repository.error().getValue());
            }
        }
    }

    @Test
    public void isConsentConfirmedIsAlreadyTrueInsideRefreshObserver() throws Exception {
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor()) {
            try (SummaryTestServer server = new SummaryTestServer(exchange ->
                    SummaryTestServer.respond(exchange, 200, "{\"aiSummaryConsent\":true}"))) {
                AiConsentRepository repository = new AiConsentRepository(
                        consentApi(server.baseUrl()),
                        new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())));
                CountDownLatch confirmedInsideObserver = new CountDownLatch(1);
                repository.aiSummaryConsent().observeForever(value -> {
                    if (Boolean.TRUE.equals(value) && repository.isConsentConfirmed()) {
                        confirmedInsideObserver.countDown();
                    }
                });
                repository.refresh();
                assertTrue(confirmedInsideObserver.await(5, TimeUnit.SECONDS));
            }
        }
    }

    private static AiConsentApi consentApi(String baseUrl) {
        return new Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(new OkHttpClient())
                .addConverterFactory(MoshiConverterFactory.create(new Moshi.Builder().build()))
                .build()
                .create(AiConsentApi.class);
    }

    private static void awaitValue(AiConsentRepository repository, boolean value)
            throws InterruptedException {
        LiveDataTestSupport.awaitBoolean(repository.aiSummaryConsent(), value);
    }

    private static void awaitError(AiConsentRepository repository, SummaryError error)
            throws InterruptedException {
        LiveDataTestSupport.awaitError(repository.error(), error);
    }
}
