package com.nexachat.feature.ask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.core.network.SessionEvents;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;

/** Verifies P7A stale vs revoked citation behavior and device-locale forwarding. */
public final class AskViewModelCitationTest {

    @Rule public final InstantTaskExecutorRule instantExecutorRule = new InstantTaskExecutorRule();

    @Test
    public void staleCitationKeepsThreadVisibleWithNoticeAndNeverJumps() {
        FakeAskApi api = new FakeAskApi();
        AskThreadStore store = new AskThreadStore(new SessionEvents());
        SavedStateHandle handle = new SavedStateHandle();
        handle.set(AskViewModel.ARG_CONVERSATION_ID, "conv-1");
        AskViewModel vm = new AskViewModel(handle, api.repository(), store, Runnable::run);
        vm.onHistoryVisible();

        vm.submitSuggestion("What did we agree on?");
        assertEquals(Locale.getDefault().toLanguageTag(), api.request.getLanguage());
        AskResponse answer = new AskResponse(
                "Launch on Friday.",
                List.of(new AskCitation("msg-1", 10L, "Launch on Friday", "Lan", "2026-12-09T10:00:00Z")),
                "CACHE",
                new AskUsage(10, 5, false),
                false,
                null,
                false,
                "receipt-1",
                "PARTIAL",
                true,
                false,
                true,
                new AskProvenance("LLM", "deepseek", "exact", null, false));
        api.lastCall().succeed(answer);

        AskTurn turn = vm.state().getValue().lastTurn();
        assertNotNull(turn);
        assertFalse(turn.isCitationStale());

        AtomicInteger jumps = new AtomicInteger();
        vm.openCitation(turn, AskCitationJump.from(answer.getCitations().get(0)),
                ignored -> jumps.incrementAndGet());
        api.lastHistoryCall().succeed(new AskHistoryValidation(List.of(false), List.of("STALE")));

        assertEquals(0, jumps.get());
        assertEquals(1, vm.state().getValue().getTurns().size());
        assertEquals(AskUiState.Status.ANSWER, vm.state().getValue().getStatus());
        assertEquals(AskViewModel.HistoryState.NONE, vm.getHistoryState().getValue());
        assertTrue(vm.state().getValue().lastTurn().isCitationStale());

        // Stale turn is excluded from follow-up priorTurns while remaining readable on screen.
        assertTrue(AskViewModel.priorTurns(vm.state().getValue().getTurns()).isEmpty());
    }

    @Test
    public void revokedCitationRemovesTurnAndMarksHistoryUnavailable() {
        FakeAskApi api = new FakeAskApi();
        AskThreadStore store = new AskThreadStore(new SessionEvents());
        SavedStateHandle handle = new SavedStateHandle();
        handle.set(AskViewModel.ARG_CONVERSATION_ID, "conv-1");
        AskViewModel vm = new AskViewModel(handle, api.repository(), store, Runnable::run);
        vm.onHistoryVisible();

        vm.submitSuggestion("Who is in the chat?");
        AskResponse answer = new AskResponse(
                "Alice.",
                List.of(new AskCitation("msg-2", 12L, "Alice joined")),
                "LLM",
                new AskUsage(4, 2, false),
                false, null, false, "receipt-2", null, false, false, false, null);
        api.lastCall().succeed(answer);

        AskTurn turn = vm.state().getValue().lastTurn();
        AtomicInteger jumps = new AtomicInteger();
        vm.openCitation(turn, AskCitationJump.from(answer.getCitations().get(0)),
                ignored -> jumps.incrementAndGet());
        api.lastHistoryCall().succeed(new AskHistoryValidation(List.of(false), List.of("REVOKED")));

        assertEquals(0, jumps.get());
        assertTrue(vm.state().getValue().getTurns().isEmpty());
        assertEquals(AskViewModel.HistoryState.UNAVAILABLE, vm.getHistoryState().getValue());
    }
}
