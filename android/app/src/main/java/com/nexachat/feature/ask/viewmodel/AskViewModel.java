package com.nexachat.feature.ask.viewmodel;

import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.disposables.Disposable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import javax.inject.Inject;
import javax.inject.Named;
import com.nexachat.feature.ask.dto.AskRequest;
import com.nexachat.feature.ask.dto.AskResponse;
import com.nexachat.feature.ask.dto.AskVerifiedPriorTurn;
import com.nexachat.feature.ask.model.AskCitationJump;
import com.nexachat.feature.ask.model.AskError;
import com.nexachat.feature.ask.model.AskErrorMapping;
import com.nexachat.feature.ask.model.AskTurn;
import com.nexachat.feature.ask.repository.AskRepository;
import com.nexachat.feature.ask.repository.AskThreadStore;
/** Keeps the question draft, sheet thread, and transient response across rotation. */
@HiltViewModel
public final class AskViewModel extends ViewModel {
    public static final String ARG_CONVERSATION_ID = "conversationId";
    public static final int MAX_PRIOR_TURNS = 3;

    public enum HistoryState { NONE, CHECKING, UNAVAILABLE, ERROR }

    private final SavedStateHandle savedStateHandle;
    private final AskRepository repository;
    private final AskThreadStore threadStore;
    private final Executor mainExecutor;
    private final LongSupplier elapsedRealtime;
    private final MutableLiveData<AskUiState> state;
    private final MutableLiveData<HistoryState> historyState = new MutableLiveData<>(HistoryState.NONE);
    private final Disposable sessionSubscription;
    private final long sessionBoundary;
    private final long storeGeneration;

    private String draft = "";
    private String pendingConsentQuestion;
    private String boundConversationId;
    @Nullable private AskTurn regeneratingTurn;
    private int regeneratingIndex = -1;
    private long requestGeneration;
    private boolean consentRetryUsed;
    private boolean consentSavePending;
    @Nullable private com.nexachat.summary.repository.AiConsentRepository.SessionScope activeConsentOrigin;
    private AskRepository.Cancellable activeRequest;
    private List<AskTurn> thread = List.of();
    private final Set<AskTurn> hiddenAnswers = Collections.newSetFromMap(new IdentityHashMap<>());
    private long historyGeneration;
    private boolean historyVisible;
    private boolean historySuspended;
    private boolean readingHistory;
    private AskRepository.Cancellable historyRequest;

    @Inject
    public AskViewModel(
            SavedStateHandle savedStateHandle,
            AskRepository repository,
            AskThreadStore threadStore,
            @Named("summary_main") Executor mainExecutor) {
        this(savedStateHandle, repository, threadStore, mainExecutor, SystemClock::elapsedRealtime);
    }

    public AskViewModel(SavedStateHandle savedStateHandle, AskRepository repository, AskThreadStore threadStore,
                 Executor mainExecutor, LongSupplier elapsedRealtime) {
        this.savedStateHandle = Objects.requireNonNull(savedStateHandle, "savedStateHandle");
        this.repository = Objects.requireNonNull(repository, "repository");
        this.threadStore = Objects.requireNonNull(threadStore, "threadStore");
        this.mainExecutor = Objects.requireNonNull(mainExecutor, "mainExecutor");
        this.elapsedRealtime = Objects.requireNonNull(elapsedRealtime, "elapsedRealtime");
        this.state = new MutableLiveData<>(AskUiState.idle(draft));
        this.boundConversationId = savedStateHandle.get(ARG_CONVERSATION_ID);
        this.sessionBoundary = repository.sessionBoundary();
        AskThreadStore.Binding binding = threadStore.bind(boundConversationId, sessionBoundary);
        this.storeGeneration = binding.generation();
        this.sessionSubscription = threadStore.boundaries().subscribe(ignored -> {
            if (!isSessionCurrent()) this.mainExecutor.execute(this::clearForSessionBoundary);
        });
        AskThreadStore.Snapshot retained = binding.snapshot();
        if (retained != null && isSessionCurrent()) {
            draft = retained.draft();
            thread = retained.turns();
            hideAnswers();
            render(false);
        }
    }

    public LiveData<AskUiState> state() {
        return state;
    }

    public LiveData<HistoryState> getHistoryState() {
        return historyState;
    }

    public void onHistoryVisible() {
        if (historyVisible || !canActInConversation()) return;
        historyVisible = true;
        historySuspended = false;
        retryHistory();
    }

    public void onHistoryHidden() {
        historyVisible = false;
        historySuspended = true;
        cancelHistoryRequest();
        hideAnswers();
        render(isLoading());
        historyState.setValue(HistoryState.NONE);
    }

    public void retryHistory() {
        if (!historyVisible || !canActInConversation() || readingHistory) return;
        List<AskTurn> pending = thread.stream().filter(hiddenAnswers::contains).toList();
        if (!pending.isEmpty()) {
            checkHistory(pending, null, isLoading());
        }
    }

    public void openCitation(@NonNull AskTurn turn, @NonNull AskCitationJump target,
                             @NonNull Consumer<AskCitationJump> onVerified) {
        if (!historyVisible || !canActInConversation() || readingHistory || !visibleTurns().contains(turn)) return;
        if (receipt(turn) == null) {
            // An old backend can still show a freshly answered turn until the sheet is hidden.
            onVerified.accept(target);
            return;
        }
        long askGenerationAtClick = requestGeneration;
        checkHistory(List.of(turn), () -> {
            if (requestGeneration == askGenerationAtClick) onVerified.accept(target);
        }, isLoading());
    }

    public void updateDraft(@NonNull String value) {
        if (!isSessionCurrent()) return;
        synchronizeConversation();
        String next = Objects.requireNonNull(value, "value");
        if (draft.equals(next)) {
            return;
        }
        draft = next;
        // Keep pendingConsentQuestion: the consent save may still be in flight, and
        // its success must retry the question that triggered the prompt exactly once.
        // Typing must not cancel an in-flight answer: the input is disabled while
        // loading, so this path never ran in production anyway, and a completed
        // answer is appended without touching the draft (it is only cleared when
        // the user left it unchanged).
        render(isLoading());
    }

    public void submitSuggestion(@NonNull String suggestion) {
        updateDraft(Objects.requireNonNull(suggestion, "suggestion"));
        submit();
    }

    public void submit() {
        if (!isSessionCurrent()) return;
        synchronizeConversation();
        if (!canStartQuestion()) return;
        String question = draft.trim();
        if (question.isEmpty()) return;
        if (question.length() > 500) {
            replaceThread(AskUiState.append(thread, AskTurn.error(question, AskError.VALIDATION)), false);
            return;
        }
        pendingConsentQuestion = null;
        startRequest(question, false);
    }

    public void retry() {
        if (!isSessionCurrent()) return;
        synchronizeConversation();
        AskTurn last = lastTurn();
        if (last == null || !last.canRetry() || !canStartQuestion()) return;
        String question = last.getQuestion();
        if (draft.isBlank()) {
            draft = question;
        }
        AskTurn priorAnswer = precedingAnswerFor(last, question);
        if (priorAnswer != null) {
            // Retrying a failed regeneration must replace the earlier answer in
            // place instead of appending a second answer for the same question.
            int index = thread.indexOf(priorAnswer);
            if (index >= 0) {
                hiddenAnswers.remove(priorAnswer);
                regeneratingTurn = priorAnswer;
                regeneratingIndex = index;
                startRequest(question, false, true);
                return;
            }
        }
        startRequest(question, false);
    }

    @Nullable
    private AskTurn precedingAnswerFor(@NonNull AskTurn failureTurn, @NonNull String question) {
        int index = thread.indexOf(failureTurn);
        if (index <= 0) return null;
        AskTurn previous = thread.get(index - 1);
        return previous.getStatus() == AskTurn.Status.ANSWER
                && question.equals(previous.getQuestion()) ? previous : null;
    }

    public void regenerateTurn(@NonNull AskTurn turn) {
        Objects.requireNonNull(turn, "turn");
        if (!isSessionCurrent()) return;
        synchronizeConversation();
        if (turn.getStatus() != AskTurn.Status.ANSWER || !canStartQuestion()) return;
        int index = thread.indexOf(turn);
        if (index < 0) return;
        hiddenAnswers.remove(turn);
        // Keep the previous answer visible in place while the replacement is in flight;
        // cancel() or a failed request therefore leaves the user's answer and its receipt intact.
        regeneratingTurn = turn;
        regeneratingIndex = index;
        startRequest(turn.getQuestion(), false, true);
    }

    public void toggleFeedback(@NonNull AskTurn turn, @NonNull AskTurn.Feedback target) {
        Objects.requireNonNull(turn, "turn");
        Objects.requireNonNull(target, "target");
        if (!isSessionCurrent()) return;
        synchronizeConversation();
        int idx = thread.indexOf(turn);
        if (idx < 0 || turn.getStatus() != AskTurn.Status.ANSWER) return;
        AskTurn.Feedback next = turn.getFeedback() == target ? AskTurn.Feedback.NONE : target;
        AskTurn updatedTurn = turn.withFeedback(next);
        List<AskTurn> updated = new ArrayList<>(thread);
        updated.set(idx, updatedTurn);
        if (hiddenAnswers.remove(turn)) {
            hiddenAnswers.add(updatedTurn);
        }
        replaceThread(List.copyOf(updated), isLoading());
    }

    public boolean canStartQuestion() {
        if (!canActInConversation() || isLoading() || remainingRetryMillis() > 0) return false;
        AskTurn last = lastTurn();
        return !readingHistory || last == null || last.getError() != AskError.CONTEXT_CHANGED;
    }

    public long remainingRetryMillis() {
        AskTurn last = lastTurn();
        return !canActInConversation() || last == null || last.getRetryAfterSeconds() == null
                ? 0 : last.remainingRetryMillis(elapsedRealtime.getAsLong());
    }

    public void cancel() {
        if (!canActInConversation()) {
            clearForSessionBoundary();
            return;
        }
        requestGeneration++;
        cancelActiveRequest();
        pendingConsentQuestion = null;
        clearPendingRegeneration();
        render(false);
    }

    /** Starts a fresh thread, retaining unsent edits but dropping the previous retry prompt. */
    public void clearThread() {
        if (!isSessionCurrent()) {
            return;
        }
        AskTurn last = lastTurn();
        if (last != null && last.getStatus() != AskTurn.Status.ANSWER
                && draft.equals(last.getQuestion())) {
            draft = "";
        }
        requestGeneration++;
        cancelActiveRequest();
        cancelHistoryRequest();
        pendingConsentQuestion = null;
        consentRetryUsed = false;
        clearPendingRegeneration();
        thread = List.of();
        hiddenAnswers.clear();
        render(false);
        historyState.setValue(HistoryState.NONE);
    }

    public boolean isConsentSavePending() {
        return consentSavePending;
    }

    public void grantConsentAndRetry(
            @NonNull com.nexachat.summary.repository.AiConsentRepository consentRepository,
            @Nullable com.nexachat.summary.repository.AiConsentRepository.SessionScope origin) {
        if (!canActInConversation() || !consentRepository.isCurrent(origin)) {
            return;
        }
        consentSavePending = true;
        activeConsentOrigin = origin;
        consentRepository.setConsent(origin, true, () -> {
            if (!consentSavePending
                    || !Objects.equals(origin, activeConsentOrigin)
                    || !consentRepository.isCurrent(origin)) {
                return;
            }
            consentSavePending = false;
            activeConsentOrigin = null;
            retryAfterConsentOnce();
        });
    }

    public void onConsentUpdateError(
            @NonNull com.nexachat.summary.repository.AiConsentRepository consentRepository,
            @Nullable com.nexachat.summary.repository.AiConsentRepository.SessionScope scope) {
        if (!consentSavePending || !consentRepository.isCurrent(scope)) {
            return;
        }
        consentSavePending = false;
        activeConsentOrigin = null;
        consentUpdateFailed();
    }

    public void retryAfterConsentOnce() {
        if (!isSessionCurrent()) return;
        synchronizeConversation();
        AskUiState current = state.getValue();
        if (current == null || current.getStatus() != AskUiState.Status.CONSENT_REQUIRED) {
            return;
        }
        String question = pendingConsentQuestion;
        if (question == null) {
            AskTurn last = lastTurn();
            if (last != null && last.getStatus() == AskTurn.Status.CONSENT_REQUIRED) {
                question = last.getQuestion();
            }
        }
        pendingConsentQuestion = null;
        if (question == null || consentRetryUsed) {
            // Consent is already settled; drop the stale prompt so it cannot reopen.
            replaceThread(dropLastConsentTurn(thread), false);
            return;
        }
        startRequest(question, true);
    }

    public void declineConsent() {
        if (!canActInConversation()) return;
        consentSavePending = false;
        activeConsentOrigin = null;
        pendingConsentQuestion = null;
        List<AskTurn> turns = thread;
        if (draft.isEmpty()) {
            AskTurn last = turns.isEmpty() ? null : turns.get(turns.size() - 1);
            if (last != null && last.getStatus() == AskTurn.Status.CONSENT_REQUIRED) {
                draft = last.getQuestion();
            }
        }
        replaceThread(dropLastConsentTurn(turns), false);
    }

    public void consentUpdateFailed() {
        if (!canActInConversation()) return;
        pendingConsentQuestion = null;
        List<AskTurn> turns = dropLastConsentTurn(thread);
        replaceThread(AskUiState.append(turns, AskTurn.error(lastQuestion(), AskError.UNKNOWN)), false);
    }

    /**
     * Clears all transient ask data when the sheet is closed. The completed thread is
     * first retained in the session-scoped {@link AskThreadStore} so reopening the sheet
     * for the same conversation restores it; a trailing consent prompt is dropped because
     * its one-shot retry state cannot survive the close.
     */
    public void close() {
        requestGeneration++;
        cancelActiveRequest();
        cancelHistoryRequest();
        historyVisible = false;
        historySuspended = true;
        pendingConsentQuestion = null;
        clearPendingRegeneration();
        consentSavePending = false;
        activeConsentOrigin = null;
        if (canActInConversation()) {
            List<AskTurn> turns = thread.stream().filter(AskViewModel::canRetain).toList();
            String retainedDraft = draft;
            AskTurn last = turns.isEmpty() ? null : turns.get(turns.size() - 1);
            if (last != null && last.getStatus() == AskTurn.Status.CONSENT_REQUIRED) {
                turns = new ArrayList<>(turns.subList(0, turns.size() - 1));
                if (retainedDraft.isEmpty()) {
                    retainedDraft = last.getQuestion();
                }
            }
            threadStore.save(boundConversationId, retainedDraft, turns, storeGeneration, sessionBoundary);
        }
        thread = List.of();
        hiddenAnswers.clear();
        draft = "";
        render(false);
        historyState.setValue(HistoryState.NONE);
    }

    @Override
    protected void onCleared() {
        requestGeneration++;
        cancelActiveRequest();
        cancelHistoryRequest();
        thread = List.of();
        hiddenAnswers.clear();
        pendingConsentQuestion = null;
        clearPendingRegeneration();
        consentSavePending = false;
        activeConsentOrigin = null;
        draft = "";
        sessionSubscription.dispose();
    }

    private void startRequest(String question, boolean afterConsent) {
        startRequest(question, afterConsent, false);
    }

    private void startRequest(String question, boolean afterConsent, boolean preserveRegeneration) {
        if (!preserveRegeneration) clearPendingRegeneration();
        if (!canStartQuestion()) {
            clearPendingRegeneration();
            return;
        }
        requestGeneration++;
        long token = requestGeneration;
        cancelActiveRequest();
        String conversationId = boundConversationId;
        if (!canActInConversation()) return;
        consentRetryUsed = afterConsent;
        replaceThread(turnsForNewRequest(question), true);

        // Loading observers can synchronously cancel or switch the active conversation.
        if (!isCurrent(token, conversationId)) {
            return;
        }
        if (conversationId == null || conversationId.trim().isEmpty()) {
            replaceThread(AskUiState.append(thread, AskTurn.error(question, AskError.CHAT_UNAVAILABLE)), false);
            return;
        }

        AskRepository.Cancellable request = repository.ask(
                conversationId,
                AskRequest.withVerifiedPriorTurns(question, "AUTO",
                        priorTurns(withoutAnswerTo(visibleTurns(), question))),
                sessionBoundary,
                new AskRepository.ResultCallback() {
                    @Override
                    public void onSuccess(@NonNull AskResponse response) {
                        publish(token, conversationId, () -> {
                            activeRequest = null;
                            AskTurn previous = regeneratingTurn;
                            int previousIndex = regeneratingIndex;
                            clearPendingRegeneration();
                            String answer = response.getAnswer();
                            boolean draftMatchesQuestion = draft.trim().equals(question);
                            AskTurn turn;
                            if ("NOT_FOUND".equals(response.getMode())) {
                                if (response.requiresExternalConsent() && !consentRetryUsed) {
                                    pendingConsentQuestion = question;
                                    turn = AskTurn.consentRequired(question);
                                } else {
                                    turn = AskTurn.notFound(question, response, elapsedRealtime);
                                }
                            } else if (answer == null || answer.trim().isEmpty()) {
                                turn = AskTurn.notFound(question, response.isContextOmitted());
                            } else {
                                turn = AskTurn.answer(question, response);
                            }
                            // Answered and abstained questions are now in the thread: clear the
                            // matching draft so the sheet never leaves a stale question glued to
                            // the next edit. Retryable transport/provider errors keep their draft
                            // and existing retry flow; the abstain turn offers an edit-question chip.
                            if (draftMatchesQuestion && (turn.getStatus() == AskTurn.Status.ANSWER
                                    || turn.getStatus() == AskTurn.Status.NOT_FOUND)) {
                                draft = "";
                            }
                            boolean requiresExternalConsent = response.requiresExternalConsent();
                            boolean hadAnswers = requiresExternalConsent
                                    && thread.stream().anyMatch(prev -> prev.getStatus() == AskTurn.Status.ANSWER);
                            if (requiresExternalConsent) {
                                discardAnswers();
                            }
                            if (previous != null && !requiresExternalConsent) {
                                // Regeneration replaces the prior answer in its original position so
                                // older turns keep their order and history state follows the slot.
                                List<AskTurn> updated = new ArrayList<>(thread);
                                hiddenAnswers.remove(previous);
                                int at = updated.indexOf(previous);
                                if (at >= 0) {
                                    updated.set(at, turn);
                                } else {
                                    updated.add(Math.min(Math.max(previousIndex, 0), updated.size()), turn);
                                }
                                thread = List.copyOf(updated);
                            } else {
                                List<AskTurn> relevantTurns = response.reportsMissingEvidence()
                                        ? withoutAnswerTo(thread, question) : thread;
                                thread = AskUiState.append(relevantTurns, turn);
                            }
                            if (historySuspended || response.isContextChanged()) {
                                cancelHistoryRequest();
                                hideAnswers();
                            }
                            if (historyVisible && response.isContextChanged() && !hiddenAnswers.isEmpty()) {
                                // Hide the old answers and start verification before presenting a retry.
                                checkHistory(thread.stream().filter(hiddenAnswers::contains).toList(), null, false);
                                return;
                            }
                            replaceThread(thread, false);
                            if (hadAnswers && isCurrent(token, conversationId)) {
                                historyState.setValue(HistoryState.UNAVAILABLE);
                            }
                            if (historyVisible && !hiddenAnswers.isEmpty()) retryHistory();
                        });
                    }

                    @Override
                    public void onError(@NonNull AskErrorMapping mapping) {
                        publish(token, conversationId, () -> {
                            activeRequest = null;
                            clearPendingRegeneration();
                            AskTurn turn;
                            if (historyUnavailable(mapping) || mapping.getError() == AskError.CONSENT_REQUIRED) {
                                discardAnswers();
                                render(isLoading());
                                if (!isCurrent(token, conversationId)) return;
                                historyState.setValue(HistoryState.UNAVAILABLE);
                                if (!isCurrent(token, conversationId)) return;
                            }
                            if (mapping.getError() == AskError.CONSENT_REQUIRED
                                    && !consentRetryUsed) {
                                pendingConsentQuestion = question;
                                turn = AskTurn.consentRequired(question);
                            } else if (mapping.getError() == AskError.RATE_LIMITED) {
                                turn = AskTurn.rateLimited(question, mapping.getRetryAfterSeconds(), elapsedRealtime);
                            } else {
                                turn = AskTurn.error(question, mapping.getError());
                            }
                            replaceThread(AskUiState.append(thread, turn), false);
                        });
                    }
                });
        if (isCurrent(token, conversationId)
                && state.getValue() != null
                && state.getValue().getStatus() == AskUiState.Status.LOADING) {
            activeRequest = request;
        } else {
            request.cancel();
        }
    }

    private boolean isCurrent(long token, String conversationId) {
        return token == requestGeneration && isSessionCurrent()
                && Objects.equals(conversationId, savedStateHandle.get(ARG_CONVERSATION_ID));
    }

    public boolean canActInConversation() {
        return isSessionCurrent()
                && Objects.equals(boundConversationId, savedStateHandle.get(ARG_CONVERSATION_ID));
    }

    private boolean isSessionCurrent() {
        return threadStore.isCurrent(storeGeneration) && repository.isSessionCurrent(sessionBoundary);
    }

    private void synchronizeConversation() {
        String conversationId = savedStateHandle.get(ARG_CONVERSATION_ID);
        if (!Objects.equals(boundConversationId, conversationId)) {
            boundConversationId = conversationId;
            clearForSessionBoundary();
        }
    }

    private void publish(long token, String conversationId, Runnable update) {
        mainExecutor.execute(() -> {
            if (isCurrent(token, conversationId)) {
                update.run();
            }
        });
    }

    private void replaceThread(List<AskTurn> turns, boolean loading) {
        thread = turns;
        hiddenAnswers.retainAll(turns);
        render(loading);
    }

    private void render(boolean loading) {
        state.setValue(AskUiState.fromTurns(draft, visibleTurns(), loading));
    }

    private List<AskTurn> visibleTurns() {
        return thread.stream().filter(turn -> !hiddenAnswers.contains(turn)).toList();
    }

    private boolean isLoading() {
        return state.getValue() != null && state.getValue().getStatus() == AskUiState.Status.LOADING;
    }

    private List<AskTurn> turnsForNewRequest(String question) {
        List<AskTurn> turns = thread;
        if (turns.isEmpty()) {
            return turns;
        }
        AskTurn last = turns.get(turns.size() - 1);
        if (last.getQuestion().equals(question) && last.getStatus() != AskTurn.Status.ANSWER) {
            return new ArrayList<>(turns.subList(0, turns.size() - 1));
        }
        return turns;
    }

    @Nullable
    private AskTurn lastTurn() {
        List<AskTurn> turns = visibleTurns();
        return turns.isEmpty() ? null : turns.get(turns.size() - 1);
    }

    private String lastQuestion() {
        AskTurn last = lastTurn();
        return last == null ? draft.trim() : last.getQuestion();
    }

    private static List<AskTurn> dropLastConsentTurn(List<AskTurn> turns) {
        if (turns.isEmpty()) {
            return turns;
        }
        AskTurn last = turns.get(turns.size() - 1);
        if (last.getStatus() != AskTurn.Status.CONSENT_REQUIRED) {
            return turns;
        }
        return new ArrayList<>(turns.subList(0, turns.size() - 1));
    }

    public static List<AskVerifiedPriorTurn> priorTurns(List<AskTurn> turns) {
        List<AskVerifiedPriorTurn> prior = new ArrayList<>();
        if (turns == null) {
            return prior;
        }
        for (int index = turns.size() - 1; index >= 0 && prior.size() < MAX_PRIOR_TURNS; index--) {
            AskTurn turn = turns.get(index);
            String token = receipt(turn);
            if (token == null || turn.getResponse() == null || turn.isCitationStale()) {
                continue;
            }
            String answer = turn.getResponse().getAnswer();
            if (answer == null || answer.isBlank()) {
                continue;
            }
            prior.add(0, new AskVerifiedPriorTurn(turn.getQuestion(), answer, token));
        }
        return prior;
    }

    private static List<AskTurn> withoutAnswerTo(List<AskTurn> turns, String question) {
        List<AskTurn> remaining = new ArrayList<>(turns);
        remaining.removeIf(turn -> turn.getStatus() == AskTurn.Status.ANSWER && question.equals(turn.getQuestion()));
        return remaining;
    }

    private void clearForSessionBoundary() {
        requestGeneration++;
        cancelActiveRequest();
        cancelHistoryRequest();
        pendingConsentQuestion = null;
        consentSavePending = false;
        activeConsentOrigin = null;
        clearPendingRegeneration();
        thread = List.of();
        hiddenAnswers.clear();
        draft = "";
        render(false);
        historyState.setValue(HistoryState.NONE);
    }

    private void hideAnswers() {
        thread = thread.stream().filter(AskViewModel::canRetain).toList();
        hiddenAnswers.clear();
        for (AskTurn turn : thread) {
            if (receipt(turn) != null) hiddenAnswers.add(turn);
        }
    }

    private static boolean canRetain(AskTurn turn) {
        return turn.getStatus() != AskTurn.Status.ANSWER || receipt(turn) != null;
    }

    @Nullable
    private static String receipt(AskTurn turn) {
        AskResponse response = turn.getResponse();
        String token = response == null ? null : response.getHistoryReceipt();
        return turn.getStatus() == AskTurn.Status.ANSWER && token != null && !token.isBlank() ? token : null;
    }

    private void checkHistory(List<AskTurn> candidates, @Nullable Runnable onVerified, boolean loading) {
        long token = ++historyGeneration;
        String conversationId = boundConversationId;
        if (conversationId == null || conversationId.isBlank()) return;
        hiddenAnswers.addAll(candidates);
        readingHistory = true;
        render(loading);
        if (!isHistoryCurrent(token, conversationId)) return;
        historyState.setValue(HistoryState.CHECKING);
        if (!isHistoryCurrent(token, conversationId)) return;
        List<String> receipts = candidates.stream().map(AskViewModel::receipt).toList();
        AskRepository.Cancellable request = repository.validateHistory(conversationId, receipts, sessionBoundary,
                new AskRepository.HistoryCallback() {
                    @Override
                    public void onSuccess(@NonNull List<Boolean> valid, @Nullable List<String> reasons) {
                        mainExecutor.execute(() -> {
                            if (!isHistoryCurrent(token, conversationId)) return;
                            finishHistoryRequest();
                            boolean invalidated = false;
                            List<AskTurn> remaining = new ArrayList<>(thread);
                            for (int i = 0; i < candidates.size(); i++) {
                                AskTurn turn = candidates.get(i);
                                hiddenAnswers.remove(turn);
                                if (Boolean.TRUE.equals(valid.get(i))) {
                                    int idx = remaining.indexOf(turn);
                                    if (idx >= 0 && turn.isCitationStale()) {
                                        remaining.set(idx, turn.withCitationStale(false));
                                    }
                                    continue;
                                }
                                String reason = reasons != null && i < reasons.size()
                                        ? reasons.get(i) : null;
                                if ("STALE".equals(reason)) {
                                    int idx = remaining.indexOf(turn);
                                    if (idx >= 0) {
                                        remaining.set(idx, turn.withCitationStale(true));
                                    }
                                } else {
                                    invalidated |= remaining.remove(turn);
                                }
                            }
                            replaceThread(remaining, isLoading());
                            if (!isHistoryCurrent(token, conversationId)) return;
                            historyState.setValue(invalidated ? HistoryState.UNAVAILABLE
                                    : hiddenAnswers.isEmpty() ? HistoryState.NONE : HistoryState.ERROR);
                            if (onVerified != null && Boolean.TRUE.equals(valid.get(0))
                                    && isHistoryCurrent(token, conversationId)
                                    && visibleTurns().contains(candidates.get(0))) {
                                onVerified.run();
                            }
                        });
                    }

                    @Override
                    public void onError(@NonNull AskErrorMapping error) {
                        mainExecutor.execute(() -> {
                            if (!isHistoryCurrent(token, conversationId)) return;
                            finishHistoryRequest();
                            if (historyUnavailable(error)) {
                                discardAnswers();
                                render(isLoading());
                                if (historyVisible && canActInConversation()) {
                                    historyState.setValue(HistoryState.UNAVAILABLE);
                                }
                            } else {
                                historyState.setValue(HistoryState.ERROR);
                            }
                        });
                    }
                });
        if (readingHistory && isHistoryCurrent(token, conversationId)) {
            historyRequest = request;
        } else {
            request.cancel();
        }
    }

    private boolean isHistoryCurrent(long token, String conversationId) {
        return token == historyGeneration && historyVisible && canActInConversation()
                && Objects.equals(conversationId, boundConversationId);
    }

    private static boolean historyUnavailable(AskErrorMapping error) {
        return error.getError() == AskError.CHAT_UNAVAILABLE || error.getError() == AskError.E2EE_UNAVAILABLE;
    }

    private void discardAnswers() {
        cancelHistoryRequest();
        thread = thread.stream().filter(turn -> turn.getStatus() != AskTurn.Status.ANSWER).toList();
        hiddenAnswers.clear();
    }

    private void finishHistoryRequest() {
        readingHistory = false;
        historyRequest = null;
    }

    private void cancelHistoryRequest() {
        historyGeneration++;
        AskRepository.Cancellable request = historyRequest;
        finishHistoryRequest();
        if (request != null) request.cancel();
    }

    private void cancelActiveRequest() {
        if (activeRequest != null) {
            activeRequest.cancel();
            activeRequest = null;
        }
    }

    private void clearPendingRegeneration() {
        regeneratingTurn = null;
        regeneratingIndex = -1;
    }
}
