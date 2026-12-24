package com.nexachat.feature.ask.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import com.nexachat.data.support.SessionOperationTracker;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.schedulers.TestScheduler;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import com.nexachat.feature.ask.FakeAskApi;
import com.nexachat.feature.ask.dto.AskHistoryValidation;
import com.nexachat.feature.ask.dto.AskPriorTurn;
import com.nexachat.feature.ask.dto.AskRequest;
import com.nexachat.feature.ask.dto.AskResponse;
import com.nexachat.feature.ask.dto.AskUsage;
import com.nexachat.feature.ask.dto.AskVerifiedPriorTurn;
import com.nexachat.feature.ask.model.AskError;
import com.nexachat.feature.ask.model.AskErrorMapping;
public final class AskRepositoryTest {
    @Test
    public void requestUsesFakeApiAndTrimsQuestionWithoutCachingResponse() {
        FakeAskApi api = new FakeAskApi();
        AskRepository repository = api.repository();
        AskResponse expected = answer("The migration is on Friday.");
        AtomicReference<AskResponse> received = new AtomicReference<>();

        repository.ask("conversation-1", new AskRequest("  When is it?  ", "AUTO"),
                repository.sessionBoundary(), callback(received, new AtomicReference<>()));

        assertEquals("conversation-1", api.conversationId);
        assertEquals("When is it?", api.request.getQuestion());
        assertEquals(41L, api.session.epoch());
        api.lastCall().succeed(expected);
        assertSame(expected, received.get());

        repository.ask("conversation-1", new AskRequest("When is it?", "AUTO"),
                repository.sessionBoundary(), callback(new AtomicReference<>(), new AtomicReference<>()));
        assertEquals("A second ask creates a fresh call", 2, api.calls.size());

        repository.ask("conversation-1",
                new AskRequest("Who owns it?", "AUTO",
                        java.util.List.of(new AskPriorTurn("When is it?", "Friday."))),
                repository.sessionBoundary(), callback(new AtomicReference<>(), new AtomicReference<>()));
        assertEquals("Who owns it?", api.request.getQuestion());
        assertEquals(1, api.request.getPriorTurns().size());
        assertEquals("When is it?", api.request.getPriorTurns().get(0).getQuestion());
        assertEquals("Friday.", api.request.getPriorTurns().get(0).getAnswer());
    }

    @Test
    public void cancelSuppressesLateResultAndCancelsFakeCall() {
        FakeAskApi api = new FakeAskApi();
        AskRepository repository = api.repository();
        AtomicInteger callbacks = new AtomicInteger();
        AskRepository.Cancellable request = repository.ask(
                "conversation-1", new AskRequest("Question?", "AUTO"),
                repository.sessionBoundary(), new AskRepository.ResultCallback() {
                    @Override public void onSuccess(AskResponse response) { callbacks.incrementAndGet(); }
                    @Override public void onError(AskErrorMapping error) { callbacks.incrementAndGet(); }
                });

        request.cancel();
        assertTrue(api.lastCall().isCanceled());
        api.lastCall().succeed(answer("late"));
        assertEquals(0, callbacks.get());
    }

    @Test
    public void mapsRetryDelayAndDoesNotCallApiForInvalidQuestion() {
        FakeAskApi api = new FakeAskApi();
        AskRepository repository = api.repository();
        AtomicReference<AskErrorMapping> error = new AtomicReference<>();
        repository.ask("conversation-1", new AskRequest("Question?", "AUTO"),
                repository.sessionBoundary(), callback(new AtomicReference<>(), error));
        api.lastCall().fail(429,
                "{\"error\":{\"code\":\"RATE_LIMITED\",\"details\":{\"retryAfterSeconds\":17}}}");
        assertEquals(AskError.RATE_LIMITED, error.get().getError());
        assertEquals(Long.valueOf(17L), error.get().getRetryAfterSeconds());

        AtomicReference<AskErrorMapping> invalid = new AtomicReference<>();
        repository.ask("conversation-1", new AskRequest(String.join("", Collections.nCopies(501, "x")), "AUTO"),
                repository.sessionBoundary(), callback(new AtomicReference<>(), invalid));
        assertEquals(AskError.VALIDATION, invalid.get().getError());
        assertEquals(1, api.calls.size());
    }

    @Test
    public void mapsNetworkFailuresWithoutExposingFailureText() {
        FakeAskApi api = new FakeAskApi();
        AskRepository repository = api.repository();
        AtomicReference<AskErrorMapping> error = new AtomicReference<>();
        repository.ask("conversation-1", new AskRequest("Question?", "AUTO"),
                repository.sessionBoundary(), callback(new AtomicReference<>(), error));

        api.lastCall().fail(new IOException("private request detail"));

        assertEquals(AskError.NETWORK, error.get().getError());
        assertFalse(error.get().toString().contains("private request detail"));
    }

    @Test
    public void queuedRequestCannotCreateACallFromTheReplacementSession() {
        FakeAskApi api = new FakeAskApi();
        SessionOperationTracker sessions = new SessionOperationTracker();
        TestScheduler io = new TestScheduler();
        AskRepository repository = new AskRepository(api, sessions, () -> 42L, io);
        long original = repository.sessionBoundary();

        repository.ask("conversation-1", new AskRequest("Question from the old session?", "AUTO"),
                original, callback(new AtomicReference<>(), new AtomicReference<>()));
        sessions.activate(sessions.invalidate());
        io.triggerActions();

        assertTrue(api.calls.isEmpty());
        repository.ask("conversation-1", new AskRequest("Question from the new session?", "AUTO"),
                repository.sessionBoundary(), callback(new AtomicReference<>(), new AtomicReference<>()));
        io.triggerActions();
        assertEquals(1, api.calls.size());
        assertEquals(42L, api.session.epoch());
    }

    @Test
    public void boundaryDuringEpochReadCannotTagACallWithTheNewEpoch() {
        FakeAskApi api = new FakeAskApi();
        SessionOperationTracker sessions = new SessionOperationTracker();
        AskRepository repository = new AskRepository(api, sessions, () -> {
            sessions.activate(sessions.invalidate());
            return 42L;
        }, Schedulers.trampoline());

        repository.ask("conversation-1", new AskRequest("Question from the old session?", "AUTO"),
                repository.sessionBoundary(), callback(new AtomicReference<>(), new AtomicReference<>()));

        assertTrue(api.calls.isEmpty());
    }

    @Test
    public void invalidatingTheSessionCancelsTheCallAndDropsLateAnswers() {
        FakeAskApi api = new FakeAskApi();
        SessionOperationTracker sessions = new SessionOperationTracker();
        AskRepository repository = new AskRepository(api, sessions, () -> 41L, Schedulers.trampoline());
        AtomicReference<AskResponse> received = new AtomicReference<>();
        AtomicReference<AskErrorMapping> error = new AtomicReference<>();
        repository.ask("conversation-1", new AskRequest("Question?", "AUTO"),
                repository.sessionBoundary(), callback(received, error));

        FakeAskApi.FakeCall<AskResponse> pending = api.lastCall();
        sessions.invalidate();
        assertTrue(pending.isCanceled());
        pending.succeed(answer("Old answer"));
        assertNull(received.get());
        assertNull(error.get());
    }

    @Test
    public void trimsTheNewQuestionAndPreservesTheExactProvedTurn() {
        FakeAskApi api = new FakeAskApi();
        AskRepository repository = api.repository();
        AskVerifiedPriorTurn previous = new AskVerifiedPriorTurn(
                "\u2003When is it?\u2003", "  Friday.  ", "receipt-1");

        repository.ask("conversation-1",
                AskRequest.withVerifiedPriorTurns("  Who owns it?  ", "AUTO", List.of(previous)),
                repository.sessionBoundary(), callback(new AtomicReference<>(), new AtomicReference<>()));

        assertEquals("Who owns it?", api.request.getQuestion());
        assertNull(api.request.getPriorTurns());
        assertSame(previous, api.request.getVerifiedPriorTurns().get(0));
        assertEquals("\u2003When is it?\u2003", previous.getQuestion());
        assertEquals("  Friday.  ", previous.getAnswer());
        assertEquals("receipt-1", previous.getReceipt());
    }

    @Test
    public void validatesHistoryWithTheBoundSessionAndOrderedResults() {
        FakeAskApi api = new FakeAskApi();
        AskRepository repository = api.repository();
        AtomicReference<List<Boolean>> received = new AtomicReference<>();
        AtomicReference<AskErrorMapping> error = new AtomicReference<>();

        repository.validateHistory("conversation-1", List.of("receipt-a", "receipt-b"),
                repository.sessionBoundary(), historyCallback(received, error));

        assertEquals("conversation-1", api.historyConversationId);
        assertEquals(List.of("receipt-a", "receipt-b"), api.historyRequest.getReceipts());
        assertEquals(41L, api.historySession.epoch());
        api.lastHistoryCall().succeed(new AskHistoryValidation(List.of(false, true)));
        assertEquals(List.of(false, true), received.get());
        assertNull(error.get());
    }

    @Test
    public void failsClosedWhenTheHistoryResponseIsIncompleteOrContainsNull() {
        FakeAskApi api = new FakeAskApi();
        AskRepository repository = api.repository();
        AtomicReference<List<Boolean>> received = new AtomicReference<>();
        AtomicReference<AskErrorMapping> error = new AtomicReference<>();

        for (List<Boolean> malformed : List.of(List.of(true), List.of(true, false, true),
                Arrays.asList(false, null))) {
            error.set(null);
            repository.validateHistory("conversation-1", List.of("receipt-a", "receipt-b"),
                    repository.sessionBoundary(), historyCallback(received, error));
            api.lastHistoryCall().succeed(new AskHistoryValidation(malformed));
            assertNull(received.get());
            assertEquals(AskError.UNKNOWN, error.get().getError());
        }
    }

    @Test
    public void rejectsInvalidReceiptBatchesWithoutMakingARequest() {
        FakeAskApi api = new FakeAskApi();
        AskRepository repository = api.repository();
        AtomicReference<AskErrorMapping> error = new AtomicReference<>();
        for (List<String> invalid : List.of(List.<String>of(), Collections.nCopies(9, "receipt"),
                Arrays.asList("receipt", null), List.of(" "), List.of("q".repeat(2049)))) {
            error.set(null);
            repository.validateHistory("conversation-1", invalid, repository.sessionBoundary(),
                    historyCallback(new AtomicReference<>(), error));
            assertEquals(AskError.VALIDATION, error.get().getError());
        }
        assertTrue(api.historyCalls.isEmpty());
    }

    @Test
    public void invalidatingTheSessionCancelsHistoryValidationAndDropsLateResults() {
        FakeAskApi api = new FakeAskApi();
        SessionOperationTracker sessions = new SessionOperationTracker();
        AskRepository repository = new AskRepository(api, sessions, () -> 41L, Schedulers.trampoline());
        AtomicReference<List<Boolean>> received = new AtomicReference<>();
        AtomicReference<AskErrorMapping> error = new AtomicReference<>();
        repository.validateHistory("conversation-1", List.of("receipt"), repository.sessionBoundary(),
                historyCallback(received, error));

        FakeAskApi.FakeCall<AskHistoryValidation> pending = api.lastHistoryCall();
        sessions.activate(sessions.invalidate());
        assertTrue(pending.isCanceled());
        pending.succeed(new AskHistoryValidation(List.of(true)));
        assertNull(received.get());
        assertNull(error.get());
    }

    @Test
    public void queuedHistoryValidationDoesNotUseTheReplacementSessionEpoch() {
        FakeAskApi api = new FakeAskApi();
        SessionOperationTracker sessions = new SessionOperationTracker();
        TestScheduler io = new TestScheduler();
        AskRepository repository = new AskRepository(api, sessions, () -> 42L, io);
        AtomicReference<List<Boolean>> received = new AtomicReference<>();
        AtomicReference<AskErrorMapping> error = new AtomicReference<>();
        repository.validateHistory("conversation-1", List.of("receipt"), repository.sessionBoundary(),
                historyCallback(received, error));

        sessions.activate(sessions.invalidate());
        io.triggerActions();

        assertTrue(api.historyCalls.isEmpty());
        assertNull(received.get());
        assertNull(error.get());
    }

    private static AskResponse answer(String text) {
        return new AskResponse(text, Collections.emptyList(), "LLM", new AskUsage(0, 0, false));
    }

    private static AskRepository.ResultCallback callback(
            AtomicReference<AskResponse> response,
            AtomicReference<AskErrorMapping> error) {
        return new AskRepository.ResultCallback() {
            @Override public void onSuccess(AskResponse value) { response.set(value); }
            @Override public void onError(AskErrorMapping value) { error.set(value); }
        };
    }

    private static AskRepository.HistoryCallback historyCallback(
            AtomicReference<List<Boolean>> result,
            AtomicReference<AskErrorMapping> error) {
        return new AskRepository.HistoryCallback() {
            @Override public void onSuccess(List<Boolean> value, List<String> reasons) { result.set(value); }
            @Override public void onError(AskErrorMapping value) { error.set(value); }
        };
    }
}
