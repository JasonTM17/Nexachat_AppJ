package com.nexachat.feature.ask.ui;

import android.animation.Animator;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Rect;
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
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.nexachat.R;
import com.nexachat.databinding.BottomSheetAskChatBinding;
import com.nexachat.databinding.ItemAskSuggestionBinding;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import com.nexachat.summary.repository.AiConsentRepository;
import com.nexachat.summary.model.SummaryError;
import dagger.hilt.android.AndroidEntryPoint;
import java.util.ArrayList;
import java.util.List;
import javax.inject.Inject;
import com.nexachat.feature.ask.adapter.AskTurnAdapter;
import com.nexachat.feature.ask.dto.AskResponse;
import com.nexachat.feature.ask.model.AskCitationJump;
import com.nexachat.feature.ask.model.AskError;
import com.nexachat.feature.ask.model.AskNotFoundCopy;
import com.nexachat.feature.ask.model.AskSheetPolicy;
import com.nexachat.feature.ask.model.AskSheetViewport;
import com.nexachat.feature.ask.model.AskSuggestions;
import com.nexachat.feature.ask.model.AskTurn;
import com.nexachat.feature.ask.viewmodel.AskUiState;
import com.nexachat.feature.ask.viewmodel.AskViewModel;
/** Bottom sheet for asking questions about the current conversation. */
@AndroidEntryPoint
public final class AskBottomSheetFragment extends NexaBottomSheetFragment {
    public interface Listener {
        void onDismissed(@Nullable AskCitationJump target);
    }

    private static final String ARG_CONVERSATION_ID = AskViewModel.ARG_CONVERSATION_ID;
    private static final String ARG_IS_GROUP = "isGroup";
    private static final String ARG_CONVERSATION_NAME = "conversationName";
    private static final int COUNTER_THRESHOLD = 450;

    @Inject public AiConsentRepository consentRepository;

    private BottomSheetAskChatBinding binding;
    private AskViewModel viewModel;
    @Nullable private Listener listener;
    @Nullable private androidx.appcompat.app.AlertDialog consentDialog;
    @Nullable private androidx.appcompat.app.AlertDialog newThreadDialog;
    private boolean updatingDraft;
    private boolean consentDialogShowing;
    @Nullable private AiConsentRepository.SessionScope consentSession;
    private boolean suggestionsBound;
    private int renderedTurnCount;
    private boolean renderingLoading;
    private boolean historyVisible;
    @Nullable private AskTurn announcedTurn;
    @Nullable private AskTurn turnBeforeLoading;
    @Nullable private AskCitationJump selectedSource;
    @Nullable private AskTurnAdapter turnAdapter;
    private final List<Animator> skeletonAnimators = new ArrayList<>();
    private final Runnable updateRetryWait = this::renderCurrentState;
    private boolean showingRetryWait;
    @Nullable private View sheetFrame;
    @Nullable private View sheetParent;
    private int sheetBasePaddingLeft;
    private int sheetBasePaddingTop;
    private int sheetBasePaddingRight;
    private int sheetBasePaddingBottom;
    private int insetTop;
    private int insetNavBottom;
    private int insetImeBottom;
    @Nullable private List<AskSuggestions.Suggestion> starterSuggestions;
    private String starterConversationName = "";
    private int starterColumns;
    private final View.OnLayoutChangeListener sheetParentLayoutListener =
            (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                    applySheetFrame();
    private final View.OnLayoutChangeListener suggestionsLayoutListener =
            (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                if (binding == null || !suggestionsBound || starterSuggestions == null) {
                    return;
                }
                int width = right - left;
                if (width <= 0) {
                    return;
                }
                int columns = AskSuggestions.gridColumns(dpFromPx(width),
                        getResources().getConfiguration().fontScale);
                if (columns != starterColumns) {
                    renderSuggestions(columns);
                }
            };

    @NonNull
    public static AskBottomSheetFragment newInstance(@NonNull String conversationId) {
        return newInstance(conversationId, false);
    }

    @NonNull
    public static AskBottomSheetFragment newInstance(@NonNull String conversationId, boolean isGroup) {
        return newInstance(conversationId, isGroup, null);
    }

    @NonNull
    public static AskBottomSheetFragment newInstance(
            @NonNull String conversationId, boolean isGroup, @Nullable String conversationName) {
        AskBottomSheetFragment fragment = new AskBottomSheetFragment();
        Bundle arguments = new Bundle();
        arguments.putString(ARG_CONVERSATION_ID, conversationId);
        arguments.putBoolean(ARG_IS_GROUP, isGroup);
        arguments.putString(ARG_CONVERSATION_NAME, conversationName);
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
        bindHeader();
        installSheetInsets(view);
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
        turnAdapter = new AskTurnAdapter(new AskTurnAdapter.Listener() {
            @Override
            public void onCitationClick(@NonNull AskTurn turn, @NonNull AskCitationJump target) {
                handleCitationClick(turn, target);
            }

            @Override
            public void onRegenerateClick(@NonNull AskTurn turn) {
                if (viewModel != null) {
                    viewModel.regenerateTurn(turn);
                }
            }

            @Override
            public void onFeedbackClick(@NonNull AskTurn turn, @NonNull AskTurn.Feedback feedback) {
                if (viewModel != null) {
                    viewModel.toggleFeedback(turn, feedback);
                }
            }

            @Override
            public void onSuggestionClick(@NonNull String suggestion) {
                fillDraftFromSuggestion(suggestion);
            }
        });
        turnAdapter.setStatusTextProvider((turn, isLastTurn) ->
                isLastTurn && hasInlineStatus(turn) && turn.getStatus() != AskTurn.Status.NOT_FOUND
                        ? null : turnStatusMessage(turn));
        binding.askThread.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.askThread.setAdapter(turnAdapter);
        binding.askNewThread.setOnClickListener(ignored -> onNewThreadClicked());
        consentRepository.updateError().observe(getViewLifecycleOwner(),
                ignored -> onConsentError(consentRepository.visibleUpdateError(consentSession)));
    }

    // Follow the newest source as the keyboard opens or the draft grows,
    // without taking focus or moving a reader who scrolled up to older turns.
    public static boolean keepLatestVisible(int oldHeight, int height, int contentBottom, int scrollY) {
        return oldHeight > height && height > 0 && scrollY + oldHeight >= contentBottom;
    }

    // Follow the newest turn, but do not scroll its answer offscreen to show long citations.
    public static int answerScrollY(int contentBottom, int height, int answerTop) {
        return Math.max(0, Math.min(contentBottom - height, answerTop));
    }

    private boolean revealLatestAnswer(NestedScrollView scroll) {
        if (binding == null || binding.askContentScroll != scroll || renderedTurnCount == 0
                || renderingLoading || scroll.getHeight() == 0) return false;
        var holder = binding.askThread.findViewHolderForAdapterPosition(renderedTurnCount - 1);
        if (holder == null) return false;
        View card = holder.itemView.findViewById(R.id.askTurnAnswerCard);
        if (card == null || card.getVisibility() != View.VISIBLE || card.getHeight() == 0) return false;
        Rect bounds = new Rect();
        card.getDrawingRect(bounds);
        scroll.offsetDescendantRectToMyCoords(card, bounds);
        int contentBottom = scroll.getChildAt(0).getBottom() + scroll.getPaddingBottom();
        scroll.scrollTo(0, answerScrollY(contentBottom, scroll.getHeight(),
                bounds.top - scroll.getPaddingTop()));
        return true;
    }

    private void configureInput() {
        NestedScrollView scroll = binding.askContentScroll;
        // ListAdapter may commit the answer after the loading-state scroll.
        // Follow growth only if the previous content was already at the end.
        scroll.getChildAt(0).addOnLayoutChangeListener((view, l, top, r, bottom, ol, ot, or, ob) -> {
            if (binding != null && renderedTurnCount > 0 && bottom > ob
                    && scroll.getHeight() + scroll.getScrollY() >= ob + scroll.getPaddingBottom()
                    && !revealLatestAnswer(scroll)) {
                scroll.scrollTo(0, Math.max(0, bottom + scroll.getPaddingBottom() - scroll.getHeight()));
            }
        });
        scroll.addOnLayoutChangeListener((view, l, top, r, bottom, ol, ot, or, ob) -> {
            if (binding == null || renderedTurnCount == 0 || !binding.askQuestion.hasFocus()
                    || scroll.getChildCount() == 0) return;
            int contentBottom = scroll.getChildAt(0).getBottom() + scroll.getPaddingBottom();
            if (keepLatestVisible(ob - ot, bottom - top, contentBottom, scroll.getScrollY())) {
                scroll.scrollTo(0, Math.max(0, contentBottom - scroll.getHeight()));
            }
        });
        binding.askQuestion.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!updatingDraft && viewModel != null) {
                    viewModel.updateDraft(s.toString());
                }
                updateCounter(s.length(), hasTurns());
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

    private void bindHeader() {
        if (binding == null) {
            return;
        }
        ViewCompat.setAccessibilityHeading(binding.askTitle, true);
        String rawName = getArguments() == null
                ? null : getArguments().getString(ARG_CONVERSATION_NAME);
        String subtitle = AskSheetPolicy.conversationSubtitle(
                rawName, getString(R.string.ask_conversation_fallback));
        binding.askSubtitle.setText(subtitle);
        binding.askSubtitle.setVisibility(subtitle.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void installSheetInsets(@NonNull View view) {
        sheetBasePaddingLeft = view.getPaddingLeft();
        sheetBasePaddingTop = view.getPaddingTop();
        sheetBasePaddingRight = view.getPaddingRight();
        sheetBasePaddingBottom = view.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(view, (target, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
            applyInsets(bars.left, bars.top, bars.right, bars.bottom, ime.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(view);
    }

    private void applyInsets(int left, int top, int right, int barBottom, int imeBottom) {
        if (binding == null) {
            return;
        }
        insetTop = Math.max(0, top);
        insetNavBottom = Math.max(0, barBottom);
        insetImeBottom = Math.max(0, imeBottom);
        binding.getRoot().setPadding(
                sheetBasePaddingLeft + Math.max(0, left),
                sheetBasePaddingTop,
                sheetBasePaddingRight + Math.max(0, right),
                sheetBasePaddingBottom
                        + AskSheetViewport.bottomInset(insetNavBottom, insetImeBottom));
        applySheetFrame();
    }

    private void attachSheetFrame(@NonNull FrameLayout frame) {
        View parent = frame.getParent() instanceof View view ? view : null;
        if (sheetFrame != frame) {
            detachSheetFrame();
            sheetFrame = frame;
            sheetParent = parent;
            if (sheetParent != null) {
                sheetParent.addOnLayoutChangeListener(sheetParentLayoutListener);
            }
        }
        applySheetFrame();
    }

    private void detachSheetFrame() {
        if (sheetParent != null) {
            sheetParent.removeOnLayoutChangeListener(sheetParentLayoutListener);
        }
        sheetFrame = null;
        sheetParent = null;
    }

    /**
     * Sizes the sheet from the real window height and current insets instead of display
     * metrics so the composer stays above the keyboard whether or not the window resizes.
     */
    private void applySheetFrame() {
        if (binding == null || sheetFrame == null) {
            return;
        }
        int windowHeight = sheetParent != null && sheetParent.getHeight() > 0
                ? sheetParent.getHeight() : sheetFrame.getRootView().getHeight();
        if (windowHeight <= 0) {
            return;
        }
        int height = AskSheetViewport.sheetHeight(
                windowHeight, insetTop, insetNavBottom, insetImeBottom);
        if (height <= 0) {
            return;
        }
        ViewGroup.LayoutParams params = sheetFrame.getLayoutParams();
        if (params != null && params.height != height) {
            params.height = height;
            sheetFrame.setLayoutParams(params);
            if (sheetFrame instanceof FrameLayout frame) {
                BottomSheetBehavior<FrameLayout> behavior = BottomSheetBehavior.from(frame);
                int state = behavior.getState();
                if (state == BottomSheetBehavior.STATE_COLLAPSED
                        || state == BottomSheetBehavior.STATE_HALF_EXPANDED) {
                    behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                }
            }
        }
        boolean compact = AskSheetViewport.compactChrome(windowHeight, insetTop,
                insetNavBottom, insetImeBottom, getResources().getDisplayMetrics().density);
        int handleVisibility = compact ? View.GONE : View.VISIBLE;
        if (binding.askHandle.getRoot().getVisibility() != handleVisibility) {
            binding.askHandle.getRoot().setVisibility(handleVisibility);
        }
    }

    private int dpFromPx(int px) {
        float density = getResources().getDisplayMetrics().density;
        return density <= 0f ? 0 : Math.round(px / density);
    }

    private void bindSuggestions() {
        if (suggestionsBound || binding == null) {
            return;
        }
        suggestionsBound = true;
        boolean group = getArguments() != null && getArguments().getBoolean(ARG_IS_GROUP, false);
        String conversationName = getArguments() == null
                ? null : getArguments().getString(ARG_CONVERSATION_NAME);
        starterConversationName = AskSuggestions.normalizeConversationName(conversationName);
        starterSuggestions = AskSuggestions.forConversation(group, conversationName);
        int padding = binding.askContentScroll.getPaddingStart()
                + binding.askContentScroll.getPaddingEnd();
        int widthPx = getResources().getDisplayMetrics().widthPixels - padding;
        starterColumns = AskSuggestions.gridColumns(
                dpFromPx(widthPx), getResources().getConfiguration().fontScale);
        renderSuggestions(starterColumns);
        binding.askSuggestions.addOnLayoutChangeListener(suggestionsLayoutListener);
    }

    private void renderSuggestions(int columns) {
        if (binding == null || starterSuggestions == null) {
            return;
        }
        starterColumns = columns;
        LinearLayout container = binding.askSuggestions;
        container.removeAllViews();
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        int gap = Math.round(AskSuggestions.GRID_COLUMN_GAP_DP
                * getResources().getDisplayMetrics().density);
        List<AskSuggestions.Suggestion> items = starterSuggestions;
        if (columns <= 1) {
            for (int index = 0; index < items.size(); index++) {
                View card = buildSuggestionCard(inflater, items.get(index), container);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                if (index < items.size() - 1) {
                    params.bottomMargin = gap;
                }
                container.addView(card, params);
            }
            return;
        }
        for (int start = 0; start < items.size(); start += columns) {
            LinearLayout row = new LinearLayout(requireContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            if (start + columns < items.size()) {
                rowParams.bottomMargin = gap;
            }
            for (int column = 0; column < columns; column++) {
                LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
                if (column > 0) {
                    cardParams.setMarginStart(gap);
                }
                int index = start + column;
                if (index < items.size()) {
                    row.addView(buildSuggestionCard(inflater, items.get(index), row), cardParams);
                } else {
                    View spacer = new View(requireContext());
                    spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    row.addView(spacer, cardParams);
                }
            }
            container.addView(row, rowParams);
        }
    }

    private View buildSuggestionCard(@NonNull LayoutInflater inflater,
                                     @NonNull AskSuggestions.Suggestion suggestion,
                                     @NonNull ViewGroup parent) {
        ItemAskSuggestionBinding card = ItemAskSuggestionBinding.inflate(inflater, parent, false);
        String topic = suggestion.usesConversationName() && !starterConversationName.isEmpty()
                ? starterConversationName : getString(suggestion.topic());
        String draft = getString(suggestion.question(), topic);
        card.suggestionTitle.setText(suggestion.label());
        card.suggestionExample.setText(draft);
        card.suggestionIcon.setImageResource(suggestion.icon());
        card.getRoot().setContentDescription(getString(suggestion.label()) + ". " + draft);
        card.getRoot().setOnClickListener(ignored -> fillStarterDraft(draft, topic));
        return card.getRoot();
    }

    private void fillStarterDraft(@NonNull String draft, @NonNull String topic) {
        if (viewModel == null || binding == null) {
            return;
        }
        viewModel.updateDraft(draft);
        var input = binding.askQuestion;
        if (!draft.contentEquals(input.getText())) {
            return;
        }
        input.requestFocus();
        int start = draft.indexOf(topic);
        if (start >= 0) {
            input.setSelection(start, start + topic.length());
        }
        InputMethodManager keyboard = requireContext().getSystemService(InputMethodManager.class);
        if (keyboard != null) {
            keyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        }
    }

    private void submitQuestion() {
        if (viewModel == null || binding == null || !viewModel.canStartQuestion()) return;
        CharSequence raw = binding.askQuestion.getText();
        if (raw == null || raw.toString().trim().isEmpty()) return;
        InputMethodManager inputMethod = (InputMethodManager)
                requireContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (inputMethod != null) {
            inputMethod.hideSoftInputFromWindow(binding.askQuestion.getWindowToken(), 0);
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
        updateCounter(state.getDraft().length(), !state.getTurns().isEmpty());
        binding.askQuestion.setHint(state.getTurns().isEmpty()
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
        binding.askEmptyHelper.setVisibility(state.getTurns().isEmpty() && !loading ? View.VISIBLE : View.GONE);
        int helper = state.getDraft().isBlank() ? R.string.ask_empty_helper : R.string.ask_draft_helper;
        if (!getString(helper).contentEquals(binding.askEmptyHelper.getText())) {
            binding.askEmptyHelper.setText(helper);
        }
        binding.askSuggestionsLabel.setVisibility(suggestions ? View.VISIBLE : View.GONE);
        binding.askSuggestions.setVisibility(suggestions ? View.VISIBLE : View.GONE);
        // Keep the field editable while an answer loads so a follow-up can be
        // typed immediately; only the send action is gated by canStartQuestion.
        binding.askSend.setEnabled(canStartQuestion
                && !state.getDraft().trim().isEmpty()
                && state.getDraft().trim().length() <= 500);
        binding.askSkeleton.setVisibility(loading ? View.VISIBLE : View.GONE);
        // Cancel takes the send button's slot while an answer loads, so the composer row
        // keeps its exact size and the input stays visible and editable above the keyboard.
        binding.askCancel.setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.askSend.setVisibility(loading ? View.GONE : View.VISIBLE);
        binding.askNewThread.setVisibility(state.getTurns().isEmpty() ? View.GONE : View.VISIBLE);
        updateSkeletonAnimation(loading);

        int previousTurnCount = renderedTurnCount;
        boolean settledFromLoading = renderingLoading && !loading;
        if (loading && !renderingLoading) {
            // Cancel leaves the previous answer in place; remember it so a
            // cancelled request never announces that old answer as ready.
            turnBeforeLoading = state.lastTurn();
        }
        renderTurns(state.getTurns());
        renderedTurnCount = state.getTurns().size();
        if (renderedTurnCount > previousTurnCount || (loading && !renderingLoading)
                || (renderingLoading && state.getStatus() == AskUiState.Status.ANSWER)) {
            NestedScrollView scroll = binding.askContentScroll;
            scroll.post(() -> {
                if (binding != null && !revealLatestAnswer(scroll)) {
                    scroll.fullScroll(View.FOCUS_DOWN);
                }
            });
        }
        renderingLoading = loading;

        AskTurn lastTurn = state.lastTurn();
        renderAnnouncement(loading, settledFromLoading, lastTurn);
        CharSequence status = !loading && lastTurn != null && hasInlineStatus(lastTurn)
                && lastTurn.getStatus() != AskTurn.Status.NOT_FOUND
                ? inlineStatusMessage(lastTurn, retryWait, canStartQuestion) : null;
        boolean waiting = retryWait > 0;
        boolean abstainAnnounced = !loading && lastTurn != null
                && lastTurn.getStatus() == AskTurn.Status.NOT_FOUND;
        binding.askStatusMessage.setAccessibilityLiveRegion(
                (waiting && showingRetryWait) || abstainAnnounced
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

    private void renderAnnouncement(boolean loading, boolean settledFromLoading,
                                    @Nullable AskTurn lastTurn) {
        if (binding == null) {
            return;
        }
        if (loading) {
            announcedTurn = null;
            if (binding.askLiveAnnouncement.length() > 0) {
                binding.askLiveAnnouncement.setText("");
            }
            return;
        }
        if (!settledFromLoading || lastTurn == null || lastTurn == announcedTurn) {
            return;
        }
        AskTurn prior = turnBeforeLoading;
        turnBeforeLoading = null;
        if (prior != null && lastTurn == prior) {
            return;
        }
        CharSequence announcement = null;
        if (lastTurn.getStatus() == AskTurn.Status.ANSWER) {
            AskResponse response = lastTurn.getResponse();
            int sources = response == null ? 0 : response.getCitations().size();
            announcement = getResources().getQuantityString(
                    R.plurals.ask_answer_ready, sources, sources);
        } else if (lastTurn.getStatus() == AskTurn.Status.NOT_FOUND) {
            CharSequence base = turnStatusMessage(lastTurn);
            String hint = AskNotFoundCopy.serverHint(lastTurn);
            announcement = hint.isEmpty() || hint.equalsIgnoreCase(base.toString().trim())
                    ? base : TextUtils.concat(base, " ", hint);
        }
        if (announcement != null) {
            announcedTurn = lastTurn;
            binding.askLiveAnnouncement.setText(announcement);
        }
    }

    private void renderTurns(@NonNull List<AskTurn> turns) {
        if (turnAdapter != null) {
            turnAdapter.submitTurns(turns);
        }
    }

    private void updateSkeletonAnimation(boolean loading) {
        for (Animator animator : skeletonAnimators) {
            animator.cancel();
        }
        skeletonAnimators.clear();
        if (binding == null) {
            return;
        }
        if (!loading) {
            setSkeletonAlpha(1f);
            return;
        }
        if (!ValueAnimator.areAnimatorsEnabled()) {
            setSkeletonAlpha(0.65f);
            return;
        }
        setSkeletonAlpha(0.35f);
        View[] lines = {
                binding.askSkeletonLine1, binding.askSkeletonLine2, binding.askSkeletonLine3};
        long[] delays = {0L, 120L, 240L};
        for (int index = 0; index < lines.length; index++) {
            ValueAnimator animator = ValueAnimator.ofFloat(0.35f, 1f);
            animator.setDuration(700L);
            animator.setStartDelay(delays[index]);
            animator.setRepeatMode(ValueAnimator.REVERSE);
            animator.setRepeatCount(ValueAnimator.INFINITE);
            View line = lines[index];
            animator.addUpdateListener(animation -> line.setAlpha((Float) animation.getAnimatedValue()));
            animator.start();
            skeletonAnimators.add(animator);
        }
    }

    private void cancelSkeletonAnimation() {
        for (Animator animator : skeletonAnimators) {
            animator.cancel();
        }
        skeletonAnimators.clear();
        if (binding != null) {
            setSkeletonAlpha(1f);
        }
    }

    private void setSkeletonAlpha(float alpha) {
        if (binding == null) {
            return;
        }
        binding.askSkeletonLine1.setAlpha(alpha);
        binding.askSkeletonLine2.setAlpha(alpha);
        binding.askSkeletonLine3.setAlpha(alpha);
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

    @Nullable
    private CharSequence turnStatusMessage(@NonNull AskTurn turn) {
        if (turn.getStatus() == AskTurn.Status.ANSWER) {
            return null;
        }
        AskError error = turn.getError();
        if (error == null) {
            return getString(AskNotFoundCopy.statusRes(turn.getNoAnswerReason()));
        }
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
            case BLOCKED -> R.string.ask_blocked;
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
        return android.text.TextUtils.concat(reason, "\n", retryHint);
    }

    private boolean hasTurns() {
        AskUiState current = viewModel == null ? null : viewModel.state().getValue();
        return current != null && !current.getTurns().isEmpty();
    }

    private void onNewThreadClicked() {
        if (viewModel == null) {
            return;
        }
        AskUiState current = viewModel.state().getValue();
        int turns = current == null ? 0 : current.getTurns().size();
        if (!AskSheetPolicy.confirmNewThread(turns)) {
            viewModel.clearThread();
            return;
        }
        if (!isAdded() || getParentFragmentManager().isStateSaved()) {
            return;
        }
        if (newThreadDialog != null && newThreadDialog.isShowing()) {
            return;
        }
        newThreadDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.ask_new_thread_confirm_title)
                .setMessage(R.string.ask_new_thread_confirm_message)
                .setPositiveButton(R.string.ask_new_thread, (dialog, which) -> {
                    if (viewModel != null) {
                        viewModel.clearThread();
                    }
                })
                .setNegativeButton(R.string.ask_cancel, null)
                .setOnDismissListener(dialog -> newThreadDialog = null)
                .show();
    }

    private void updateCounter(int length, boolean followUp) {
        if (binding == null) {
            return;
        }
        boolean visible = length >= COUNTER_THRESHOLD;
        binding.askCounter.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible) {
            binding.askCounter.setText(getString(
                    AskSheetPolicy.counterLabelRes(followUp), length));
        }
    }

    private void showConsentDialog() {
        if (consentDialogShowing
                || (viewModel != null && viewModel.isConsentSavePending())
                || !isAdded()
                || !consentRepository.isCurrent(consentSession)) {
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
        if (viewModel == null || !origin.equals(consentSession)) {
            return;
        }
        viewModel.grantConsentAndRetry(consentRepository, origin);
    }

    private void onConsentError(@Nullable SummaryError error) {
        if (error == null || viewModel == null) {
            return;
        }
        viewModel.onConsentUpdateError(consentRepository, consentSession);
    }

    private void fillDraftFromSuggestion(@NonNull String suggestion) {
        if (viewModel == null || binding == null) {
            return;
        }
        String next = AskSuggestions.clampDraft(suggestion);
        if (next.isEmpty()) {
            return;
        }
        viewModel.updateDraft(next);
        var input = binding.askQuestion;
        if (!next.contentEquals(input.getText())) {
            updatingDraft = true;
            input.setText(next);
            updatingDraft = false;
        }
        input.requestFocus();
        input.setSelection(input.length());
        InputMethodManager keyboard = requireContext().getSystemService(InputMethodManager.class);
        if (keyboard != null) {
            keyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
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
                bottomSheet.setBackgroundResource(android.R.color.transparent);
                attachSheetFrame(bottomSheet);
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
            if (binding.askLiveAnnouncement.length() > 0) {
                binding.askLiveAnnouncement.setText("");
            }
        }
        announcedTurn = null;
        turnBeforeLoading = null;
        cancelSkeletonAnimation();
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
        if (consentDialog != null) {
            consentDialog.dismiss();
            consentDialog = null;
        }
        if (newThreadDialog != null) {
            newThreadDialog.dismiss();
            newThreadDialog = null;
        }
        detachSheetFrame();
        insetTop = 0;
        insetNavBottom = 0;
        insetImeBottom = 0;
        suggestionsBound = false;
        starterSuggestions = null;
        starterConversationName = "";
        starterColumns = 0;
        historyVisible = false;
        renderingLoading = false;
        renderedTurnCount = 0;
        announcedTurn = null;
        turnBeforeLoading = null;
        selectedSource = null;
        cancelSkeletonAnimation();
        turnAdapter = null;
        binding = null;
        super.onDestroyView();
    }
}
