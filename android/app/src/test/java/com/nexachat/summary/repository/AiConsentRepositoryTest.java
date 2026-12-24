package com.nexachat.summary.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.client.SessionEvents;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.nexachat.data.support.SessionOperationTracker;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import okhttp3.OkHttpClient;
import org.junit.Test;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.nexachat.summary.LiveDataTestExecutor;
import com.nexachat.summary.LiveDataTestSupport;
import com.nexachat.summary.SummaryTestServer;
import com.nexachat.summary.api.AiConsentApi;
import com.nexachat.summary.model.SummaryError;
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
            CountDownLatch patchReceived = new CountDownLatch(1);
            CountDownLatch releasePatch = new CountDownLatch(1);
            try (SummaryTestServer server = new SummaryTestServer(exchange -> {
                if ("GET".equals(exchange.getRequestMethod())) {
                    SummaryTestServer.respond(exchange, 200,
                            "{\"aiSummaryConsent\":true}");
                    return;
                }
                SummaryTestServer.requestBody(exchange);
                patchReceived.countDown();
                try {
                    releasePatch.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                SummaryTestServer.respond(exchange, 500,
                        "{\"error\":{\"code\":\"INTERNAL_ERROR\",\"message\":\"synthetic\"}}");
            })) {
                AiConsentRepository repository = new AiConsentRepository(consentApi(server.baseUrl()),
                        new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())));
                repository.refresh();
                awaitValue(repository, true);

                repository.setConsent(false);
                assertFalse(repository.aiSummaryConsent().getValue());
                assertTrue(patchReceived.await(5, TimeUnit.SECONDS));
                releasePatch.countDown();
                awaitError(repository, SummaryError.UNKNOWN);

                assertTrue(repository.aiSummaryConsent().getValue());
                assertEquals(SummaryError.UNKNOWN, repository.error().getValue());
                assertEquals(SummaryError.UNKNOWN, repository.updateError().getValue());

                repository.clearUpdateError();
                assertEquals(null, repository.updateError().getValue());
            }
            finally {
                releasePatch.countDown();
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
            com.nexachat.core.network.client.SessionEvents sessionEvents =
                    new com.nexachat.core.network.client.SessionEvents();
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

                sessionEvents.emitSessionAvailable();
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
            com.nexachat.core.network.client.SessionEvents sessionEvents =
                    new com.nexachat.core.network.client.SessionEvents();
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

    @Test
    public void sessionClosingDropsAnAlreadyQueuedWriteConfirmation() throws Exception {
        assertQueuedWriteOutcome(200, SessionEvents::emitSessionClosing, false, 0);
    }

    @Test
    public void replacementSessionDropsAnAlreadyQueuedWriteFailure() throws Exception {
        assertQueuedWriteOutcome(500, events -> {
            events.emitSessionClosing();
            events.emitSessionAvailable();
        }, false, 0);
    }

    @Test
    public void tokenRefreshKeepsAnAlreadyQueuedWriteConfirmation() throws Exception {
        assertQueuedWriteOutcome(200, SessionEvents::emitSessionRefreshed, true, 1);
    }

    @Test
    public void replacementAccountWritesItsOwnMatchingConsentValue() throws Exception {
        AtomicInteger patches = new AtomicInteger();
        SessionEvents events = new SessionEvents();
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor();
                SummaryTestServer server = new SummaryTestServer(exchange -> {
                    if ("PATCH".equals(exchange.getRequestMethod())) {
                        patches.incrementAndGet();
                    }
                    SummaryTestServer.respond(exchange, 200, "{\"aiSummaryConsent\":true}");
                })) {
            AiConsentRepository repository = new AiConsentRepository(consentApi(server.baseUrl()),
                    new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())), events);
            events.emitSessionAvailable();
            CountDownLatch firstConfirmed = new CountDownLatch(1);
            repository.setConsent(true, firstConfirmed::countDown);
            assertTrue(firstConfirmed.await(5, TimeUnit.SECONDS));
            assertEquals(1, patches.get());

            events.emitSessionClosing();
            events.emitSessionAvailable();
            CountDownLatch replacementConfirmed = new CountDownLatch(1);
            repository.setConsent(true, replacementConfirmed::countDown);
            assertTrue(replacementConfirmed.await(5, TimeUnit.SECONDS));
            assertEquals("The new account requires its own write", 2, patches.get());
            assertTrue(repository.isConsentConfirmed());
        }
    }

    private static void assertQueuedWriteOutcome(int status, Consumer<SessionEvents> boundary,
            boolean expectedConsent, int expectedConfirmations) throws Exception {
        var previousIo = RxJavaPlugins.getIoSchedulerHandler();
        // Synchronous Retrofit execution finishes before setConsent returns. For
        // asynchronous execution, OkHttp goes idle after the callback returns.
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor();
                SummaryTestServer server = new SummaryTestServer(exchange ->
                        SummaryTestServer.respond(exchange, status, status == 200
                                ? "{\"aiSummaryConsent\":true}"
                                : "{\"error\":{\"code\":\"INTERNAL_ERROR\"}}"))) {
            QueuedExecutor main = new QueuedExecutor();
            SessionEvents events = new SessionEvents();
            AtomicInteger confirmations = new AtomicInteger();
            OkHttpClient client = new OkHttpClient();
            CountDownLatch networkIdle = new CountDownLatch(1);
            client.dispatcher().setIdleCallback(networkIdle::countDown);
            AiConsentRepository repository = new AiConsentRepository(consentApi(server.baseUrl(), client),
                    main, new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())), events);
            events.emitSessionAvailable();
            main.drain();
            repository.setConsent(true, confirmations::incrementAndGet);
            assertTrue("The response must arrive before the session event", networkIdle.await(5, TimeUnit.SECONDS));
            assertEquals(0, confirmations.get());

            boundary.accept(events);
            main.drain();

            assertEquals(expectedConfirmations, confirmations.get());
            assertEquals(expectedConsent, repository.aiSummaryConsent().getValue());
            assertEquals(expectedConsent, repository.isConsentConfirmed());
            assertNull(repository.error().getValue());
            assertNull(repository.updateError().getValue());
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(previousIo);
        }
    }

    @Test
    public void queuedAndStaleScreenOperationsCannotUseReplacementSettings() throws Exception {
        var previousIo = RxJavaPlugins.getIoSchedulerHandler();
        TestScheduler io = new TestScheduler();
        RxJavaPlugins.setIoSchedulerHandler(ignored -> io);
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor();
                SummaryTestServer server = new SummaryTestServer(exchange ->
                        SummaryTestServer.respond(exchange, 200, "{\"aiSummaryConsent\":true}"))) {
            SessionOperationTracker tracker = new SessionOperationTracker();
            SessionEvents events = new SessionEvents();
            AtomicLong epoch = new AtomicLong(41L);
            List<String> requests = new ArrayList<>();
            OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
                var request = chain.request();
                requests.add(request.method() + ":" + request.tag(SessionBoundRequest.class).epoch());
                return chain.proceed(request);
            }).build();
            AiConsentRepository repository = new AiConsentRepository(consentApi(server.baseUrl(), client),
                    Runnable::run, new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())),
                    events, tracker, epoch::get);
            var original = repository.currentSession();
            AtomicInteger confirmations = new AtomicInteger();
            repository.setConsent(original, true, confirmations::incrementAndGet);

            tracker.activate(tracker.invalidate());
            epoch.set(42L);
            events.emitSessionAvailable();
            repository.refresh(original);
            repository.setConsent(original, true, confirmations::incrementAndGet);
            io.triggerActions();
            assertEquals(List.of(), requests);
            assertEquals(0, confirmations.get());

            var replacement = repository.currentSession();
            repository.setConsent(replacement, true, confirmations::incrementAndGet);
            io.triggerActions();
            repository.refresh(replacement);
            io.triggerActions();
            assertEquals(List.of("PATCH:42", "GET:42"), requests);
            assertEquals(1, confirmations.get());
            assertTrue(repository.isConsentConfirmed(replacement));
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(previousIo);
        }
    }

    @Test
    public void boundaryDuringEpochReadStopsDispatch() throws Exception {
        var previousIo = RxJavaPlugins.getIoSchedulerHandler();
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        AtomicInteger requests = new AtomicInteger();
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor();
                SummaryTestServer server = new SummaryTestServer(exchange -> {
                    requests.incrementAndGet();
                    SummaryTestServer.respond(exchange, 200, "{\"aiSummaryConsent\":true}");
                })) {
            SessionOperationTracker tracker = new SessionOperationTracker();
            SessionEvents events = new SessionEvents();
            AiConsentRepository repository = new AiConsentRepository(consentApi(server.baseUrl()),
                    Runnable::run, new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())),
                    events, tracker, () -> {
                        tracker.activate(tracker.invalidate());
                        events.emitSessionAvailable();
                        return 42L;
                    });
            repository.setConsent(repository.currentSession(), true, null);
            assertEquals(0, requests.get());
            assertFalse(repository.aiSummaryConsent().getValue());
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(previousIo);
        }
    }

    @Test
    public void newViewDoesNotReplayTheOldAccountsWriteErrorBeforeMainReset() throws Exception {
        var previousIo = RxJavaPlugins.getIoSchedulerHandler();
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        try (LiveDataTestExecutor ignored = new LiveDataTestExecutor();
                SummaryTestServer server = new SummaryTestServer(exchange ->
                        SummaryTestServer.respond(exchange, 500, "{\"error\":{\"code\":\"INTERNAL_ERROR\"}}"))) {
            QueuedExecutor main = new QueuedExecutor();
            SessionEvents events = new SessionEvents();
            AiConsentRepository repository = new AiConsentRepository(consentApi(server.baseUrl()),
                    main, new SummaryRepository(SummaryRepositoryTest.api(server.baseUrl())), events);
            var first = repository.currentSession();
            repository.setConsent(first, true, null);
            main.drain();
            assertEquals(SummaryError.UNKNOWN, repository.visibleUpdateError(first));

            events.emitSessionAvailable();
            var replacement = repository.currentSession();
            assertEquals(SummaryError.UNKNOWN, repository.updateError().getValue());
            assertNull(repository.visibleUpdateError(replacement));

            repository.setConsent(replacement, true, null);
            repository.clearUpdateError(first);
            main.drain();
            assertEquals(SummaryError.UNKNOWN, repository.visibleUpdateError(replacement));
            assertNull(repository.visibleUpdateError(first));
        } finally {
            RxJavaPlugins.setIoSchedulerHandler(previousIo);
        }
    }

    private static final class QueuedExecutor implements Executor {
        private final Queue<Runnable> pending = new ConcurrentLinkedQueue<>();

        @Override
        public void execute(Runnable task) {
            pending.add(task);
        }

        public void drain() {
            Runnable task;
            while ((task = pending.poll()) != null) {
                task.run();
            }
        }
    }

    private static AiConsentApi consentApi(String baseUrl) {
        return consentApi(baseUrl, new OkHttpClient());
    }

    private static AiConsentApi consentApi(String baseUrl, OkHttpClient client) {
        return new Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(client)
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
