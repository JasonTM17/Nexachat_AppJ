package com.nexachat.feature.ask;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.chip.Chip;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import com.nexachat.databinding.BottomSheetAskChatBinding;
import com.nexachat.databinding.ItemAskTurnBinding;
import com.nexachat.summary.AiConsentRepository;
import com.nexachat.summary.SummaryError;
import dagger.hilt.android.AndroidEntryPoint;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;

/** Bottom sheet for asking questions about the current conversation. */
@AndroidEntryPoint
public final class AskBottomSheetFragment extends com.nexachat.feature.ui.NexaBottomSheetFragment {
    public interface Listener {
        void onDismissed(@Nullable AskCitationJump target);
    }

    private static final String ARG_CONVERSATION_ID = AskViewModel.ARG_CONVERSATION_ID;
    private static final int COUNTER_THRESHOLD = 450;

    @Inject AiConsentRepository consentRepository;

    private BottomSheetAskChatBinding binding;
    private AskViewModel viewModel;
    @Nullable private Listener listener;
    @Nullable private androidx.appcompat.app.AlertDialog consentDialog;
    private boolean updatingDraft;
    private boolean consentDialogShowing;
    private boolean consentSavePending;
    @Nullable private AiConsentRepository.SessionScope consentSession;
    private boolean suggestionsBound;
    private int renderedTurnCount;
    private boolean renderingLoading;
    private boolean historyVisible;
    @Nullable private AskCitationJump selectedSource;
    /** References of the turns currently inflated in the thread; compared by identity. */
    private final List<AskTurn> renderedTurnRefs = new ArrayList<>();
    private final Runnable updateRetryWait = this::renderCurrentState;
    private boolean showingRetryWait;

    @NonNull
    public static AskBottomSheetFragment newInstance(@NonNull String conversationId) {
        AskBottomSheetFragment fragment = new AskBottomSheetFragment();
        Bundle arguments = new Bundle();
        arguments.putString(ARG_CONVERSATION_ID, conversationId);
        fragment.setArguments(arguments);
        return fragment;
    }

    public void setListener(@Nullable Listener value) {
        listener = value;
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = BottomSheetAskChatBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        viewModel = new ViewModelProvider(this).get(AskViewModel.class);
        consentSession = consentRepository.currentSession();
        configureInput();
        bindSuggestions();
        binding.askClose.setOnClickListener(ignored -> dismissSheet());
        binding.askSend.setOnClickListener(ignored -> submitQuestion());
        binding.askRetry.setOnClickListener(ignored -> viewModel.retry());
        binding.askHistoryRetry.setOnClickListener(ignored -> viewModel.retryHistory());
        binding.askCancel.setOnClickListener(ignored -> viewModel.cancel());
        viewModel.state().observe(getViewLifecycleOwner(), this::render);
        viewModel.getHistoryState().observe(getViewLifecycleOwner(), this::renderHistory);
        consentRepository.updateError().observe(getViewLifecycleOwner(),
                ignored -> onConsentError(consentRepository.visibleUpdateError(consentSession)));
    }

    private void configureInput() {
        binding.askQuestion.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!updatingDraft && viewModel != null) {
                    viewModel.updateDraft(s.toString());
                }
                updateCounter(s.length());
            }

            @Override public void afterTextChanged(Editable editable) { }
        });
        binding.askQuestion.setOnEditorActionListener((textView, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                submitQuestion();
                return true;
            }
            return false;
        });
    }

    private void bindSuggestions() {
        if (suggestionsBound || binding == null) {
            return;
        }
        suggestionsBound = true;
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (AskSuggestions.Suggestion suggestion : AskSuggestions.STARTERS) {
            Chip chip = (Chip) inflater.inflate(
                    R.layout.item_ask_suggestion, binding.askSuggestions, false);
            chip.setText(suggestion.label());
            chip.setOnClickListener(ignored -> {
                if (viewModel != null) {
                    viewModel.submitSuggestion(getString(suggestion.question()));
                }
            });
            binding.askSuggestions.addView(chip);
        }
    }

    private void submitQuestion() {
        if (viewModel == null || !viewModel.canStartQuestion()) return;
        if (binding != null) {
            InputMethodManager inputMethod = (InputMethodManager)
                    requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
            if (inputMethod != null) {
                inputMethod.hideSoftInputFromWindow(binding.askQuestion.getWindowToken(), 0);
            }
        }
        viewModel.submit();
    }

    private void render(@NonNull AskUiState state) {
        if (binding == null) {
            return;
        }
        if (!state.getDraft().contentEquals(binding.askQuestion.getText())) {
            updatingDraft = true;
            binding.askQuestion.setText(state.getDraft());
            binding.askQuestion.setSelection(binding.askQuestion.length());
            updatingDraft = false;
        }
        updateCounter(state.getDraft().length());
        binding.askQuestionLayout.setHint(state.getTurns().isEmpty()
                ? getString(R.string.ask_question_hint)
                : getString(R.string.ask_follow_up_hint));

        boolean loading = state.getStatus() == AskUiState.Status.LOADING;
        long retryWait = viewModel.remainingRetryMillis();
        boolean canStartQuestion = viewModel.canStartQuestion();
        binding.getRoot().removeCallbacks(updateRetryWait);
        if (retryWait > 0 && isResumed()) {
            long unit = retryWait > 60_000 ? 60_000 : 1000;
            binding.getRoot().postDelayed(updateRetryWait, (retryWait - 1) % unit + 1);
        }
        boolean suggestions = state.suggestionsVisible();
        binding.askEmptyHelper.setVisibility(suggestions ? View.VISIBLE : View.GONE);
        binding.askSuggestionsLabel.setVisibility(suggestions ? View.VISIBLE : View.GONE);
        binding.askSuggestions.setVisibility(suggestions ? View.VISIBLE : View.GONE);
        binding.askQuestion.setEnabled(!loading);
        binding.askSend.setEnabled(canStartQuestion
                && !state.getDraft().trim().isEmpty()
                && state.getDraft().trim().length() <= 500);
        binding.askSkeleton.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.askCancel.setVisibility(loading ? View.VISIBLE : View.GONE);

        int previousTurnCount = renderedTurnCount;
        renderTurns(state.getTurns());
        renderedTurnCount = state.getTurns().size();
        if (renderedTurnCount > previousTurnCount || (loading && !renderingLoading)) {
            NestedScrollView scroll = binding.askContentScroll;
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        }
        renderingLoading = loading;

        AskTurn lastTurn = state.lastTurn();
        CharSequence status = !loading && lastTurn != null && hasInlineStatus(lastTurn)
                ? inlineStatusMessage(lastTurn, retryWait, canStartQuestion) : null;
        boolean waiting = retryWait > 0;
        binding.askStatusMessage.setAccessibilityLiveRegion(waiting && showingRetryWait
                ? View.ACCESSIBILITY_LIVE_REGION_NONE : View.ACCESSIBILITY_LIVE_REGION_POLITE);
        showingRetryWait = waiting;
        if (status != null && !TextUtils.equals(binding.askStatusMessage.getText(), status)) {
            binding.askStatusMessage.setText(status);
        }
        binding.askStatusMessage.setVisibility(status == null ? View.GONE : View.VISIBLE);
        boolean retryVisible = !loading && lastTurn != null && lastTurn.canRetry();
        binding.askRetry.setVisibility(retryVisible ? View.VISIBLE : View.GONE);
        binding.askRetry.setEnabled(retryVisible && canStartQuestion);
        binding.askContextOmitted.setVisibility(
                state.isContextOmitted() ? View.VISIBLE : View.GONE);
        if (state.getStatus() == AskUiState.Status.CONSENT_REQUIRED) {
            showConsentDialog();
        } else if (consentDialog != null) {
            consentDialog.dismiss();
        }
    }

    private void renderTurns(@NonNull List<AskTurn> turns) {
        // Draft-only emissions (every keystroke) reuse the same immutable turn instances,
        // so an element-wise identity match means the inflated thread is already correct.
        if (sameTurnElements(renderedTurnRefs, turns)) {
            return;
        }
        renderedTurnRefs.clear();
        renderedTurnRefs.addAll(turns);
        binding.askThread.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (int index = 0; index < turns.size(); index++) {
            AskTurn turn = turns.get(index);
            ItemAskTurnBinding item = ItemAskTurnBinding.inflate(inflater, binding.askThread, false);
            item.askTurnQuestion.setText(turn.getQuestion());
            boolean answerVisible = turn.getStatus() == AskTurn.Status.ANSWER
                    && turn.getResponse() != null;
            item.askTurnAnswerCard.setVisibility(answerVisible ? View.VISIBLE : View.GONE);
            if (answerVisible) {
                AskResponse response = turn.getResponse();
                item.askAnswer.setText(response.getAnswer());
                boolean extractive = "EXTRACTIVE".equals(response.getMode());
                item.askModeBadge.setVisibility(extractive ? View.VISIBLE : View.GONE);
                boolean hasCitations = !response.getCitations().isEmpty();
                item.askCitationsLabel.setVisibility(hasCitations ? View.VISIBLE : View.GONE);
                item.askTurnCitations.setVisibility(hasCitations ? View.VISIBLE : View.GONE);
                if (hasCitations) {
                    AskCitationAdapter adapter = new AskCitationAdapter(
                            target -> handleCitationClick(turn, target));
                    item.askTurnCitations.setLayoutManager(new LinearLayoutManager(requireContext()));
                    item.askTurnCitations.setNestedScrollingEnabled(false);
                    item.askTurnCitations.setAdapter(adapter);
                    adapter.submitList(response.getCitations());
                }
                item.askTurnStatus.setVisibility(View.GONE);
            } else {
                item.askModeBadge.setVisibility(View.GONE);
                item.askCitationsLabel.setVisibility(View.GONE);
                item.askTurnCitations.setVisibility(View.GONE);
                // The current status appears once, in the live region above Retry.
                CharSequence status = index == turns.size() - 1 && hasInlineStatus(turn)
                        ? null : turnStatusMessage(turn);
                item.askTurnStatus.setVisibility(status == null ? View.GONE : View.VISIBLE);
                if (status != null) {
                    item.askTurnStatus.setText(status);
                }
            }
            binding.askThread.addView(item.getRoot());
        }
    }

    private void renderHistory(@NonNull AskViewModel.HistoryState state) {
        if (binding == null) {
            return;
        }
        int message = switch (state) {
            case NONE -> 0;
            case CHECKING -> R.string.ask_history_checking;
            case UNAVAILABLE -> R.string.ask_history_unavailable;
            case ERROR -> R.string.ask_history_check_failed;
        };
        if (message != 0) {
            binding.askHistoryMessage.setText(message);
        }
        binding.askHistoryMessage.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        binding.askHistoryRetry.setVisibility(
                state == AskViewModel.HistoryState.ERROR ? View.VISIBLE : View.GONE);
        renderCurrentState();
    }

    private void renderCurrentState() {
        AskUiState current = viewModel == null ? null : viewModel.state().getValue();
        if (current != null) render(current);
    }

    private static boolean sameTurnElements(
            @NonNull List<AskTurn> rendered, @NonNull List<AskTurn> next) {
        if (rendered.size() != next.size()) {
            return false;
        }
        for (int index = 0; index < rendered.size(); index++) {
            if (rendered.get(index) != next.get(index)) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    private CharSequence turnStatusMessage(@NonNull AskTurn turn) {
        if (turn.getStatus() == AskTurn.Status.ANSWER) {
            return null;
        }
        AskError error = turn.getError();
        if (error == null) return getString(R.string.ask_not_found);
        return getString(switch (error) {
            case RATE_LIMITED -> R.string.ask_rate_limited;
            case CONSENT_REQUIRED -> R.string.ask_consent_required;
            case CHAT_UNAVAILABLE -> R.string.ask_chat_unavailable;
            case VALIDATION -> R.string.ask_invalid_question;
            case NETWORK -> R.string.ask_error_offline;
            case E2EE_UNAVAILABLE -> R.string.ask_e2ee_unavailable;
            case TIMED_OUT -> R.string.ask_error_timed_out;
            case TEMPORARILY_UNAVAILABLE -> R.string.ask_error_temporarily_unavailable;
            case CONTEXT_CHANGED -> R.string.ask_error_context_changed;
            case EXTERNAL_AI_UNAVAILABLE -> R.string.ask_error_external_ai_unavailable;
            case FEATURE_UNAVAILABLE -> R.string.ask_service_unavailable;
            case UNKNOWN -> R.string.ask_error_generic;
        });
    }

    private static boolean hasInlineStatus(@NonNull AskTurn turn) {
        return switch (turn.getStatus()) {
            case NOT_FOUND, ERROR, RATE_LIMITED -> true;
            default -> false;
        };
    }

    private CharSequence inlineStatusMessage(AskTurn turn, long retryWait, boolean canStartQuestion) {
        if (turn.getRetryAfterSeconds() == null || retryWait == 0 && !canStartQuestion) {
            return turnStatusMessage(turn);
        }
        CharSequence retryHint;
        if (retryWait == 0) {
            retryHint = getString(R.string.ask_retry_available);
        } else if (retryWait > 60_000) {
            int minutes = (int) ((retryWait + 59_999) / 60_000);
            retryHint = getResources().getQuantityString(R.plurals.ask_rate_limited_retry_minutes, minutes, minutes);
        } else {
            retryHint = com.nexachat.res.QuantityStrings.askRateLimitedRetry(
                    getResources(), (int) ((retryWait + 999) / 1000));
        }
        CharSequence reason = turn.getStatus() == AskTurn.Status.RATE_LIMITED
                ? getString(R.string.ask_rate_limit_reached) : turnStatusMessage(turn);
        return getString(R.string.ask_error_with_retry_hint, reason, retryHint);
    }

    private void updateCounter(int length) {
        if (binding == null) {
            return;
        }
        boolean visible = length >= COUNTER_THRESHOLD;
        binding.askCounter.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            binding.askCounter.setText(getString(R.string.ask_question_counter, length));
        }
    }

    private void showConsentDialog() {
        if (consentDialogShowing || !isAdded() || !consentRepository.isCurrent(consentSession)) {
            return;
        }
        AiConsentRepository.SessionScope origin = consentSession;
        consentDialogShowing = true;
        consentDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.ask_consent_title)
                .setMessage(R.string.ask_consent_message)
                .setNegativeButton(R.string.dialog_ai_consent_dismiss,
                        (dialog, which) -> {
                            consentDialogShowing = false;
                            viewModel.declineConsent();
                        })
                .setPositiveButton(R.string.dialog_ai_consent_confirm,
                        (dialog, which) -> {
                            consentDialogShowing = false;
                            saveConsentAndRetry(origin);
                        })
                .setOnCancelListener(dialog -> {
                    consentDialogShowing = false;
                    if (viewModel != null) {
                        viewModel.declineConsent();
                    }
                })
                .create();
        consentDialog.setOnDismissListener(dialog -> {
            consentDialogShowing = false;
            consentDialog = null;
        });
        consentDialog.show();
    }

    private void saveConsentAndRetry(AiConsentRepository.SessionScope origin) {
        if (viewModel == null || !viewModel.canActInConversation()
                || !consentRepository.isCurrent(origin) || !origin.equals(consentSession)) return;
        consentSavePending = true;
        consentRepository.setConsent(origin, true, () -> {
            if (binding != null && viewModel != null && origin.equals(consentSession)) {
                consentSavePending = false;
                viewModel.retryAfterConsentOnce();
            }
        });
    }

    private void onConsentError(@Nullable SummaryError error) {
        if (!consentSavePending || error == null || !consentRepository.isCurrent(consentSession)) {
            return;
        }
        consentSavePending = false;
        if (viewModel != null) {
            viewModel.consentUpdateFailed();
        }
    }

    private void handleCitationClick(@NonNull AskTurn turn, @NonNull AskCitationJump target) {
        BottomSheetAskChatBinding sourceBinding = binding;
        if (sourceBinding == null || !historyVisible || viewModel == null
                || !viewModel.canActInConversation()) {
            return;
        }
        viewModel.openCitation(turn, target, verified -> {
            if (binding != sourceBinding || !historyVisible || !isAdded()
                    || getParentFragmentManager().isStateSaved() || !viewModel.canActInConversation()) {
                return;
            }
            historyVisible = false;
            selectedSource = verified;
            dismiss();
        });
    }

    private void dismissSheet() {
        dismiss();
    }

    @Override
    public void onStart() {
        super.onStart();
        if (binding != null && viewModel != null) {
            historyVisible = true;
            viewModel.onHistoryVisible();
        }
        Dialog dialog = getDialog();
        if (dialog instanceof BottomSheetDialog bottomSheetDialog) {
            FrameLayout bottomSheet = bottomSheetDialog.findViewById(
                    com.google.android.material.R.id.design_bottom_sheet);
            if (bottomSheet != null) {
                ViewGroup.LayoutParams params = bottomSheet.getLayoutParams();
                params.height = (int) (getResources().getDisplayMetrics().heightPixels * 0.9f);
                bottomSheet.setLayoutParams(params);
                bottomSheet.setBackgroundResource(android.R.color.transparent);
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        renderCurrentState();
    }

    @Override
    public void onPause() {
        if (binding != null) binding.getRoot().removeCallbacks(updateRetryWait);
        super.onPause();
    }

    @Override
    public void onStop() {
        historyVisible = false;
        if (viewModel != null) {
            viewModel.onHistoryHidden();
        }
        if (binding != null) {
            // The view observer can already be stopped when this callback runs.
            // Remove the answer text and citation accessibility nodes before resuming.
            renderTurns(List.of());
            renderedTurnCount = 0;
        }
        super.onStop();
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        // DialogFragment also dispatches onDismiss while tearing down its view.
        // Preserve the live model across configuration changes.
        boolean userDismissal = binding != null && isAdded()
                && !requireActivity().isChangingConfigurations();
        AskCitationJump source = viewModel != null && viewModel.canActInConversation()
                ? selectedSource : null;
        selectedSource = null;
        historyVisible = false;
        if (userDismissal && viewModel != null) {
            viewModel.close();
        }
        super.onDismiss(dialog);
        if (userDismissal && listener != null) {
            listener.onDismissed(source);
        }
    }

    @Override
    public void onDestroyView() {
        if (binding != null) binding.getRoot().removeCallbacks(updateRetryWait);
        showingRetryWait = false;
        consentSession = null;
        consentSavePending = false;
        if (consentDialog != null) {
            consentDialog.dismiss();
            consentDialog = null;
        }
        suggestionsBound = false;
        historyVisible = false;
        renderingLoading = false;
        renderedTurnCount = 0;
        selectedSource = null;
        renderedTurnRefs.clear();
        binding = null;
        super.onDestroyView();
    }
}
