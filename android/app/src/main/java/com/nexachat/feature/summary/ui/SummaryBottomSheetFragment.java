package com.nexachat.feature.summary.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.View.MeasureSpec;
import androidx.core.graphics.Insets;
import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import android.widget.LinearLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.ViewModelProvider;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.AppLocaleManager;
import com.nexachat.core.ui.policy.SummaryUiRules;
import com.nexachat.databinding.BottomSheetSummaryBinding;
import com.nexachat.summary.repository.AiConsentRepository;
import com.nexachat.summary.model.SummaryError;
import com.nexachat.summary.model.SummaryHeaderText;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.model.SummaryPeriod;
import com.nexachat.summary.model.SummaryProvenance;
import com.nexachat.summary.dto.SummaryResponse;
import com.nexachat.summary.model.SummaryScope;
import com.nexachat.summary.model.SummaryTextFormatter;
import com.nexachat.summary.viewmodel.SummaryUiState;
import com.nexachat.summary.viewmodel.SummaryViewModel;
import com.nexachat.summary.viewmodel.SummaryViewModel.Mode;
import dagger.hilt.android.AndroidEntryPoint;
import java.util.HashMap;
import java.util.Map;
import javax.inject.Inject;
import com.nexachat.feature.summary.model.SummaryErrorViewHelper;
/**
 * Bottom sheet for conversation catch-up summaries.
 */
@AndroidEntryPoint
public final class SummaryBottomSheetFragment extends NexaBottomSheetFragment {

    public interface Listener {
        void onJumpToMessage(@NonNull String messageId, @Nullable Long seq);

        void onShareIntoChat(@NonNull String shareText);
    }

    private static final String ARG_CITATION_TOKEN = "summary_citation_token";
    private static final int MAX_CACHED_CITATION_CONTEXTS = 4;
    private static final java.util.LinkedHashMap<String, CitationContextSnapshot> CITATION_CONTEXT_CACHE =
            new java.util.LinkedHashMap<>(8, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CitationContextSnapshot> eldest) {
                    return size() > MAX_CACHED_CITATION_CONTEXTS;
                }
            };

    private record CitationContextSnapshot(
            Map<String, Long> seqs,
            Map<String, String> senders,
            Map<String, Long> times
    ) {}
    private static final int[] LAST_N_CHOICES = {20, 50, 100};
    private static final int RECENT_SCOPE_LIMIT = LAST_N_CHOICES[0];

    @Inject
    public AiConsentRepository consentRepository;

    private BottomSheetSummaryBinding binding;
    @Nullable private DialogInterface languageDialog;
    private SummaryViewModel viewModel;
    @Nullable
    private Listener listener;
    private final Map<String, Long> messageSeqMap = new HashMap<>();
    private final Map<String, String> messageSenderMap = new HashMap<>();
    private final Map<String, Long> messageTimeMap = new HashMap<>();
    @Nullable private AiConsentRepository.SessionScope consentSession;
    private int selectedLimit = SummaryViewModel.DEFAULT_LAST_N;
    private boolean showedRetryWait;
    private final Runnable updateRetryWait = this::renderRetryAvailability;

    @NonNull
    public static SummaryBottomSheetFragment newInstance(@NonNull String conversationId) {
        SummaryBottomSheetFragment fragment = new SummaryBottomSheetFragment();
        Bundle args = new Bundle();
        args.putString(SummaryViewModel.ARG_CONVERSATION_ID, conversationId);
        fragment.setArguments(args);
        return fragment;
    }

    public void setListener(@Nullable Listener value) {
        listener = value;
    }

    public void setCitationContext(
            @NonNull Map<String, Long> seqMap,
            @NonNull Map<String, String> senders,
            @NonNull Map<String, Long> times
    ) {
        messageSeqMap.clear();
        messageSeqMap.putAll(seqMap);
        messageSenderMap.clear();
        messageSenderMap.putAll(senders);
        messageTimeMap.clear();
        messageTimeMap.putAll(times);
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState
    ) {
        binding = BottomSheetSummaryBinding.inflate(inflater, container, false);
        readCitationArgs();
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        viewModel = new ViewModelProvider(this).get(SummaryViewModel.class);
        if (!messageSeqMap.isEmpty()) {
            viewModel.setCitationContext(messageSeqMap, messageSenderMap, messageTimeMap);
        } else if (!viewModel.citationSeqs().isEmpty()) {
            setCitationContext(viewModel.citationSeqs(), viewModel.citationSenders(), viewModel.citationTimes());
        }
        consentSession = consentRepository.currentSession();
        consentRepository.refresh(consentSession);
        setupScopeChips();
        setupLimitChips();
        setupModeChips();
        setupActions();
        applyFooterInsets();
        updateConsentCard(viewModel.isAwaitingAiConsent()
                && !consentRepository.visibleConsent(consentSession)
                && !viewModel.isConsentSavePending());
        updateModeSelection();
        consentRepository.aiSummaryConsent().observe(getViewLifecycleOwner(), consent -> {
            if (!consentRepository.isCurrent(consentSession)) {
                viewModel.clearConsentUiState();
                updateConsentCard(false);
            } else if (viewModel.consumePendingAiConsent(consentRepository, consentSession)) {
                // The consent read finished after the user tapped AI; start that pending mode.
                applyMode(Mode.AI);
                return;
            } else if (consentRepository.visibleConsent(consentSession)) {
                updateConsentCard(false);
            }
            updateModeSelection();
        });
        viewModel.state().observe(getViewLifecycleOwner(), this::render);
        consentRepository.updateError().observe(getViewLifecycleOwner(),
                ignored -> onConsentError(consentRepository.visibleUpdateError(consentSession)));
        SummaryUiState restored = viewModel.state().getValue();
        if (restored != null && restored.getLimit() != null) {
            selectedLimit = restored.getLimit();
        }
        if (restored == null || restored.getStatus() == SummaryUiState.Status.IDLE) {
            // A rotation keeps the chosen scope; only a fresh sheet starts on unread.
            requestScope(
                    restored == null ? SummaryScope.UNREAD : restored.getScope(),
                    restored == null ? null : restored.getLimit());
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (viewModel != null) {
            // A sheet left open across midnight or a zone change must not keep yesterday's day.
            viewModel.revalidate();
            renderRetryAvailability();
        }
    }

    private void requestScope(@NonNull SummaryScope scope, @Nullable Integer limit) {
        Integer effective = scope == SummaryScope.LAST_N
                ? (limit == null ? selectedLimit : limit)
                : null;
        viewModel.request(scope, effective);
    }

    private void readCitationArgs() {
        if (!messageSeqMap.isEmpty()) {
            return;
        }
        Bundle args = getArguments();
        if (args == null) {
            return;
        }
        String token = args.getString(ARG_CITATION_TOKEN);
        if (token == null) {
            return;
        }
        CitationContextSnapshot snapshot;
        synchronized (CITATION_CONTEXT_CACHE) {
            snapshot = CITATION_CONTEXT_CACHE.get(token);
        }
        if (snapshot != null) {
            setCitationContext(snapshot.seqs(), snapshot.senders(), snapshot.times());
        }
    }

    private void setupScopeChips() {
        if (binding == null) {
            return;
        }
        ChipGroup group = binding.summaryScopeChips;
        group.removeAllViews();
        for (SummaryScope scope : SummaryScope.values()) {
            Chip chip = filterChip(group);
            chip.setTag(scope);
            chip.setText(scopeLabel(scope));
            chip.setOnClickListener(v -> {
                if (!(v.getTag() instanceof SummaryScope selected)) {
                    return;
                }
                SummaryUiState current = viewModel.state().getValue();
                if (current != null && current.getScope() == selected) {
                    return;
                }
                requestScope(selected, selected == SummaryScope.LAST_N ? selectedLimit : null);
            });
            group.addView(chip);
        }
    }

    private void setupLimitChips() {
        if (binding == null) {
            return;
        }
        ChipGroup group = binding.summaryLimitChips;
        group.removeAllViews();
        for (int choice : LAST_N_CHOICES) {
            Chip chip = filterChip(group);
            chip.setTag(choice);
            chip.setText(String.valueOf(choice));
            chip.setContentDescription(getResources().getQuantityString(
                R.plurals.summary_scope_last_n_format, choice, choice));
            chip.setOnClickListener(v -> {
                if (!(v.getTag() instanceof Integer count)) {
                    return;
                }
                requestScope(SummaryScope.LAST_N, count);
            });
            group.addView(chip);
        }
    }

    @NonNull
    private Chip filterChip(@NonNull ChipGroup parent) {
        Chip chip = (Chip) LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_inbox_label_chip, parent, false);
        chip.setCheckable(true);
        chip.setCheckedIconVisible(false);
        com.nexachat.feature.inbox.model.InboxFilterChipColourRules.apply(chip, parent.getContext());
        return chip;
    }

    private void setupModeChips() {
        if (binding == null) {
            return;
        }
        binding.summaryModeLocal.setOnClickListener(v -> selectMode(Mode.LOCAL));
        binding.summaryModeAi.setOnClickListener(v -> selectMode(Mode.AI));
        AiConsentRepository.SessionScope origin = consentSession;
        binding.summaryConsentConfirm.setOnClickListener(v -> {
            if (!consentRepository.isCurrent(origin) || !origin.equals(consentSession)
                    || viewModel.remainingRetryMillis() > 0) return;
            updateConsentCard(false);
            viewModel.grantAiConsentAndRefresh(consentRepository, origin);
        });
        binding.summaryConsentDismiss.setOnClickListener(v -> {
            viewModel.setAwaitingAiConsent(false);
            updateModeSelection();
            updateConsentCard(false);
        });
    }

    private void selectMode(Mode mode) {
        if (viewModel.remainingRetryMillis() > 0) {
            updateModeSelection();
            return;
        }
        if (mode == Mode.AI && !consentRepository.isCurrent(consentSession)) return;
        if (mode == Mode.AI && !consentRepository.isConsentConfirmed(consentSession)) {
            viewModel.setAwaitingAiConsent(true);
            updateModeSelection();
            updateConsentCard(true);
            return;
        }
        applyMode(mode);
    }

    private void applyMode(Mode mode) {
        viewModel.setAwaitingAiConsent(false);
        updateConsentCard(false);
        if (mode == Mode.LOCAL && viewModel.mode() != Mode.LOCAL
                && viewModel.remainingRetryMillis() == 0) {
            // Hide the prior result immediately, before the posted loading state is rendered.
            binding.summaryContent.setVisibility(View.GONE);
            binding.summaryResultHeader.setVisibility(View.GONE);
            binding.summaryCopy.setEnabled(false);
            binding.summaryShare.setEnabled(false);
        }
        viewModel.refreshWithMode(mode);
        updateModeSelection();
    }

    private void updateModeSelection() {
        if (binding == null) {
            return;
        }
        Integer selected = modeChipFor(viewModel.mode(), viewModel.isAwaitingAiConsent(),
                viewModel.state().getValue());
        if (selected != null) {
            binding.summaryModeChips.check(selected);
        } else {
            binding.summaryModeChips.clearCheck();
        }
    }

    /**
     * Explicit modes and pending AI keep their chip; an automatic result highlights the
     * engine named in its header so the selected chip stays visible after rendering.
     */
    @Nullable
    public static Integer modeChipFor(@NonNull Mode mode, boolean awaitingAiConsent,
            @Nullable SummaryUiState state) {
        if (awaitingAiConsent || mode == Mode.AI) {
            return R.id.summaryModeAi;
        }
        if (mode == Mode.LOCAL) {
            return R.id.summaryModeLocal;
        }
        if (state != null && state.getStatus() == SummaryUiState.Status.READY
                && state.getSummary() != null) {
            String generatedBy = state.getSummary().getGeneratedBy();
            if (SummaryUiRules.shouldShowEngineBadge(generatedBy)) {
                return SummaryUiRules.isLlmGenerated(generatedBy)
                        ? R.id.summaryModeAi : R.id.summaryModeLocal;
            }
        }
        return null;
    }

    private void updateConsentCard(boolean visible) {
        if (binding != null) {
            binding.summaryConsentCard.setVisibility(visible ? View.VISIBLE : View.GONE);
        }
    }

    /**
     * Mirrors the ask sheet: a failed consent write rolls back to the last confirmed
     * value and restores the consent card for retry.
     */
    private void onConsentError(@Nullable SummaryError error) {
        if (viewModel == null || !viewModel.handleConsentUpdateError(consentRepository, consentSession, error)) {
            return;
        }
        if (binding == null) {
            return;
        }
        updateConsentCard(viewModel.isAwaitingAiConsent());
        Snackbar.make(binding.getRoot(), R.string.settings_consent_update_failed,
                Snackbar.LENGTH_LONG).show();
    }

    private void applyFooterInsets() {
        if (binding == null) return;
        // Material's single-line ellipsis can conceal the selected range or share target.
        for (android.widget.Button button : new android.widget.Button[] {
                binding.summaryError.summaryRetry, binding.summaryShare }) {
            button.setSingleLine(false);
            button.setMaxLines(3);
            button.setEllipsize(null);
        }
        final int baseBottom = binding.summaryActions.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(binding.getRoot(), (view, windowInsets) -> {
            if (binding == null) {
                return windowInsets;
            }
            Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());
            Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            binding.summaryActions.setPadding(
                    binding.summaryActions.getPaddingLeft(),
                    binding.summaryActions.getPaddingTop(),
                    binding.summaryActions.getPaddingRight(),
                    baseBottom + Math.max(ime.bottom, bars.bottom));
            return windowInsets;
        });
        binding.summaryActions.post(this::stackFooterIfNeeded);
        binding.summaryActions.addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    if (binding != null && right - left != oldRight - oldLeft) {
                        stackFooterIfNeeded();
                    }
                });
    }

    private void stackFooterIfNeeded() {
        if (binding == null) return;
        LinearLayout actions = binding.summaryActions;
        int content = actions.getWidth()
                - actions.getPaddingLeft()
                - actions.getPaddingRight();
        if (content <= 0 || actions.getOrientation() == LinearLayout.VERTICAL) {
            return;
        }
        int desired = SummaryFooterRules.desiredHorizontalSpan(actions);
        if (!SummaryFooterRules.stack(desired, content)) {
            return;
        }
        actions.setOrientation(LinearLayout.VERTICAL);
        int rowGap = getResources().getDimensionPixelSize(R.dimen.space_xs);
        for (int i = 0; i < actions.getChildCount(); i++) {
            View child = actions.getChildAt(i);
            ViewGroup.LayoutParams raw = child.getLayoutParams();
            if (!(raw instanceof LinearLayout.LayoutParams params)) {
                continue;
            }
            params.width = ViewGroup.LayoutParams.MATCH_PARENT;
            params.weight = 0f;
            params.topMargin = i == 0 ? 0 : rowGap;
            params.setMarginStart(0);
            child.setLayoutParams(params);
        }
    }

    private void setupActions() {
        if (binding == null) {
            return;
        }
        binding.summaryClose.setOnClickListener(v -> dismissSheet());
        binding.summaryLanguage.setOnClickListener(v -> chooseLanguage());
        binding.summaryRegenerate.setOnClickListener(v -> {
            if (viewModel.mode() == Mode.AI) {
                selectMode(Mode.AI);
            } else {
                viewModel.refresh();
            }
        });
        binding.summaryCopy.setOnClickListener(v -> {
            SummaryUiState state = viewModel.state().getValue();
            if (state == null || state.getSummary() == null) {
                return;
            }
            String text = shareText(state.getSummary());
            ClipboardManager clipboard = (ClipboardManager) requireContext()
                    .getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("summary", text));
            }
            requireView().performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            Snackbar.make(binding.getRoot(), R.string.summary_copied_to_clipboard,
                    Snackbar.LENGTH_SHORT).show();
        });
        binding.summaryShare.setOnClickListener(v -> {
            SummaryUiState state = viewModel.state().getValue();
            if (state == null || state.getSummary() == null) {
                return;
            }
            String text = shareText(state.getSummary());
            dismissSheet();
            if (listener != null) {
                listener.onShareIntoChat(text);
            }
        });
    }

    private String shareText(SummaryResponse summary) {
        // Explicit choices use the actual result language for headings, including local fallback.
        boolean followApp = viewModel.language() == SummaryLanguage.AUTO
                || summary.getLanguage() == SummaryLanguage.AUTO;
        return SummaryTextFormatter.toShareText(summary,
                followApp ? AppLocaleManager.contextLocale(requireContext()) : null);
    }

    private String languageName(SummaryLanguage language) {
        return getString(switch (language) {
            case AUTO -> R.string.summary_language_follow_chat;
            case EN -> R.string.lang_en;
            case VI -> R.string.lang_vi;
        });
    }

    private void chooseLanguage() {
        if (languageDialog != null) return;
        SummaryLanguage[] options = SummaryLanguage.values();
        String[] labels = new String[options.length];
        for (int i = 0; i < options.length; i++) labels[i] = languageName(options[i]);
        languageDialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.summary_language_title)
                .setSingleChoiceItems(labels, viewModel.language().ordinal(), (dialog, which) -> {
                    dialog.dismiss();
                    if (binding != null && binding.summaryLanguage.isEnabled()) {
                        viewModel.selectLanguage(options[which]);
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .setOnDismissListener(dialog -> languageDialog = null)
                .show();
    }

    private void render(@Nullable SummaryUiState state) {
        if (binding == null || state == null) {
            return;
        }
        updateScopeSelection(state.getScope(), state.getLimit());
        updateModeSelection();
        SummaryLanguage language = viewModel.language();
        binding.summaryLanguage.setText(language == SummaryLanguage.AUTO
                ? getString(R.string.summary_language_auto) : languageName(language));
        binding.summaryLanguage.setContentDescription(
                getString(R.string.summary_language_selection, languageName(language)));
        boolean loading = state.getStatus() == SummaryUiState.Status.LOADING
                || (state.getStatus() == SummaryUiState.Status.IDLE
                && !SummaryUiRules.restoredSummaryMissing(state.getStatus(), state.getLastSummaryId()));
        boolean ready = state.getStatus() == SummaryUiState.Status.READY;

        binding.summarySkeleton.getRoot().setVisibility(loading ? View.VISIBLE : View.GONE);
        binding.summaryContent.setVisibility(ready ? View.VISIBLE : View.GONE);
        boolean newResult = binding.summaryResultHeader.getVisibility() != View.VISIBLE;
        binding.summaryResultHeader.setVisibility(
                ready && state.getSummary() != null ? View.VISIBLE : View.GONE);

        if (ready && state.getSummary() != null) {
            binding.summaryResultHeader.setText(resultHeader(state.getSummary()));
            SummarySheetContentBinder binder = new SummarySheetContentBinder(
                    requireContext(),
                    messageSeqMap,
                    messageSenderMap,
                    messageTimeMap,
                    viewModel.actionItemChecks(),
                    (messageId, seq) -> handleCitationClick(messageId, seq)
            );
            binder.bind(binding.summaryContent, state.getSummary());
            if (newResult) revealIfBelowFold(binding.summaryResultHeader);
        }
        renderRetryAvailability();
    }

    // Wrapped scope chips can push the entire response below the viewport. Reveal
    // it once after layout, without taking focus or scrolling on countdown ticks.
    private void revealIfBelowFold(@NonNull View target) {
        OneShotPreDrawListener.add(target, () -> {
            if (binding == null || !target.isShown() || binding.summaryConsentCard.isShown()) return;
            var scroll = binding.summarySheetScroll;
            if (scroll.hasFocus() && !scroll.isInTouchMode()) return;
            Rect bounds = new Rect();
            target.getDrawingRect(bounds);
            scroll.offsetDescendantRectToMyCoords(target, bounds);
            if (bounds.bottom > scroll.getScrollY() + scroll.getHeight()) {
                scroll.scrollTo(0, bounds.top);
            }
        });
    }

    private void renderRetryAvailability() {
        SummaryUiState state = viewModel.state().getValue();
        if (binding == null || state == null) {
            return;
        }
        long retryWait = viewModel.remainingRetryMillis();
        boolean waiting = retryWait > 0;
        binding.getRoot().removeCallbacks(updateRetryWait);
        if (waiting) {
            long unit = retryWait > 60_000 ? 60_000 : 1000;
            binding.getRoot().postDelayed(updateRetryWait, (retryWait - 1) % unit + 1);
        }
        boolean restoredMissing = SummaryUiRules.restoredSummaryMissing(
                state.getStatus(), state.getLastSummaryId());
        SummaryError failure = restoredMissing ? SummaryError.UNKNOWN : state.getError();
        boolean permanentlyIneligible = failure == SummaryError.NOT_MEMBER
                || failure == SummaryError.E2EE_UNAVAILABLE;
        boolean scopeOptions = !waiting && !permanentlyIneligible
                && failure != SummaryError.LOCAL_MODE_UNAVAILABLE;
        setOptionsEnabled(binding.summaryScopeChips, scopeOptions);
        setOptionsEnabled(binding.summaryLimitChips, scopeOptions);
        boolean modeOptions = !waiting && !permanentlyIneligible && failure != SummaryError.TOO_FEW;
        binding.summaryLanguage.setEnabled(scopeOptions && modeOptions);
        binding.summaryModeAi.setEnabled(modeOptions);
        binding.summaryModeLocal.setEnabled(
                modeOptions && failure != SummaryError.LOCAL_MODE_UNAVAILABLE);
        binding.summaryConsentConfirm.setEnabled(!waiting && !permanentlyIneligible);
        boolean loading = state.getStatus() == SummaryUiState.Status.LOADING
                || (state.getStatus() == SummaryUiState.Status.IDLE && !restoredMissing);
        SummaryError notice = waiting && failure == null ? SummaryError.RATE_LIMITED : failure;
        if (notice != SummaryError.RATE_LIMITED) {
            showedRetryWait = false;
        } else if (waiting) {
            showedRetryWait = true;
        }
        boolean newNotice = binding.summaryError.getRoot().getVisibility() != View.VISIBLE;
        binding.summaryError.getRoot().setVisibility(notice != null ? View.VISIBLE : View.GONE);
        if (notice != null) {
            if (newNotice) revealIfBelowFold(binding.summaryError.getRoot());
            // Widen the scope only when the user explicitly requests the labelled range.
            boolean offerRecent = notice == SummaryError.TOO_FEW && state.getScope() != SummaryScope.LAST_N;
            SummaryErrorViewHelper.bind(
                    binding.summaryError.getRoot(), notice, retryWait, showedRetryWait && !waiting,
                    viewModel::retry, offerRecent
                            ? () -> requestScope(SummaryScope.LAST_N, RECENT_SCOPE_LIMIT)
                            : this::focusScopeChips);
            if (offerRecent) {
                binding.summaryError.summaryRetry.setText(getResources().getQuantityString(
                        R.plurals.summary_action_recent, RECENT_SCOPE_LIMIT, RECENT_SCOPE_LIMIT));
            }
        }
        SummaryUiRules.FooterButtonState footer = SummaryUiRules.footerButtonState(
                loading, failure, waiting, state.getStatus(), state.getSummary());
        // Keep the inset padding, but don't cover the notice with three inert rows at large type.
        int visibility = footer.hasActions() ? View.VISIBLE : View.GONE;
        binding.summaryRegenerate.setVisibility(visibility);
        binding.summaryCopy.setVisibility(visibility);
        binding.summaryShare.setVisibility(visibility);
        binding.summaryRegenerate.setEnabled(footer.regenerateEnabled);
        binding.summaryCopy.setEnabled(footer.copyEnabled);
        binding.summaryShare.setEnabled(footer.shareEnabled);
    }

    private static void setOptionsEnabled(@NonNull ChipGroup group, boolean enabled) {
        for (int i = 0; i < group.getChildCount(); i++) {
            group.getChildAt(i).setEnabled(enabled);
        }
    }

    @NonNull
    private String resultHeader(@NonNull SummaryResponse summary) {
        SummaryScope scope = summary.getScope() == null ? SummaryScope.UNREAD : summary.getScope();
        int limitCount = summary.getLimit() == null ? selectedLimit : summary.getLimit();
        String scopeLabel = scope == SummaryScope.LAST_N
                ? getResources().getQuantityString(R.plurals.summary_scope_last_n_format,
                        limitCount, limitCount)
                : scopeLabel(scope);
        SummaryPeriod period = summary.getPeriod();
        String dateLabel = period == null
                ? null
                : SummaryHeaderText.dateLabel(period.getDate(),
                        AppLocaleManager.contextLocale(requireContext()));
        String zone = period == null ? null : period.getTimeZone();
        String processor = null;
        if (SummaryUiRules.shouldShowEngineBadge(summary.getGeneratedBy())) {
            processor = getString(SummaryUiRules.isLlmGenerated(summary.getGeneratedBy())
                    ? R.string.summary_badge_ai
                    : R.string.summary_badge_local);
        }
        String header = SummaryHeaderText.format(scopeLabel, dateLabel, zone, processor);
        SummaryLanguage requested = viewModel.language();
        SummaryLanguage actual = summary.getLanguage();
        if (requested != SummaryLanguage.AUTO && requested != actual) {
            String notice = actual == SummaryLanguage.AUTO
                    ? getString(R.string.summary_language_unknown)
                    : getString(R.string.summary_language_fallback, languageName(actual));
            header += "\n" + notice;
        }
        int noteRes = provenanceNote(summary);
        if (noteRes == 0) {
            return header;
        }
        String note = getString(noteRes);
        return header.isEmpty() ? note : header + "\n" + note;
    }

    private int provenanceNote(@NonNull SummaryResponse summary) {
        SummaryProvenance.Note note = SummaryProvenance.note(
                summary.getGeneratedBy(),
                summary.getProvider(),
                summary.getFallbackReason(),
                summary.isCached(),
                summary.isContextOmitted());
        switch (note) {
            case CACHED:
                return R.string.summary_note_cached;
            case FALLBACK_MODEL:
                return R.string.summary_note_fallback_model;
            case NO_CONSENT:
                return R.string.summary_note_no_consent;
            case LLM_DISABLED:
                return R.string.summary_note_llm_disabled;
            case LLM_UNAVAILABLE:
                return R.string.summary_note_llm_unavailable;
            case NO_EXTERNAL_CONTEXT:
                return R.string.summary_note_no_external_context;
            case CONTEXT_OMITTED:
                return R.string.summary_note_context_omitted;
            case NONE:
            default:
                return 0;
        }
    }

    private void handleCitationClick(@NonNull String messageId, @Nullable Long seq) {
        dismissSheet();
        if (listener != null) {
            listener.onJumpToMessage(messageId, seq);
        }
    }

    private void updateScopeSelection(@NonNull SummaryScope selected, @Nullable Integer limit) {
        if (binding == null) {
            return;
        }
        if (limit != null) {
            selectedLimit = limit;
        }
        ChipGroup group = binding.summaryScopeChips;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof Chip chip && chip.getTag() == selected) {
                chip.setChecked(true);
                break;
            }
        }
        binding.summaryLimitRow.setVisibility(
                selected == SummaryScope.LAST_N ? View.VISIBLE : View.GONE);
        ChipGroup limits = binding.summaryLimitChips;
        for (int i = 0; i < limits.getChildCount(); i++) {
            View child = limits.getChildAt(i);
            if (child instanceof Chip chip && chip.getTag() instanceof Integer count) {
                chip.setChecked(count == selectedLimit);
            }
        }
    }

    private void focusScopeChips() {
        if (binding == null) {
            return;
        }
        ChipGroup group = binding.summaryScopeChips;
        View target = group;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof Chip chip && chip.isChecked()) {
                target = chip;
                break;
            }
        }
        target.requestFocus();
        target.requestRectangleOnScreen(
                new Rect(0, 0, target.getWidth(), target.getHeight()), true);
    }

    @NonNull
    private String scopeLabel(@NonNull SummaryScope scope) {
        switch (scope) {
            case LAST_N:
                return getString(R.string.summary_scope_last_n);
            case TODAY:
                return getString(R.string.summary_scope_today);
            case UNREAD:
            default:
                return getString(R.string.summary_scope_unread);
        }
    }

    @Override
    public void onDismiss(@NonNull DialogInterface dialog) {
        androidx.fragment.app.FragmentActivity host = getActivity();
        if (viewModel != null && (host == null || !host.isChangingConfigurations())) {
            viewModel.dismiss();
        }
        super.onDismiss(dialog);
    }

    private void dismissSheet() {
        if (viewModel != null) {
            viewModel.dismiss();
        }
        dismiss();
    }

    @Override
    public void onDestroyView() {
        if (languageDialog != null) {
            languageDialog.dismiss();
            languageDialog = null;
        }
        if (binding != null) {
            binding.getRoot().removeCallbacks(updateRetryWait);
        }
        super.onDestroyView();
        consentSession = null;
        binding = null;
    }

    public void putCitationArgs(
            @NonNull Map<String, Long> seqMap,
            @NonNull Map<String, String> senders,
            @NonNull Map<String, Long> times
    ) {
        if (getArguments() == null) {
            setArguments(new Bundle());
        }
        Bundle args = requireArguments();
        String token = java.util.UUID.randomUUID().toString();
        synchronized (CITATION_CONTEXT_CACHE) {
            CITATION_CONTEXT_CACHE.put(token, new CitationContextSnapshot(
                    new HashMap<>(seqMap),
                    new HashMap<>(senders),
                    new HashMap<>(times)));
        }
        args.putString(ARG_CITATION_TOKEN, token);
        setCitationContext(seqMap, senders, times);
    }

    /** Drops statically retained citation metadata snapshots on logout or session clear. */
    public static void clearCitationContextCache() {
        synchronized (CITATION_CONTEXT_CACHE) {
            CITATION_CONTEXT_CACHE.clear();
        }
    }

    /** Footer labels stack when intrinsic widths plus margins no longer fit the sheet. */
    public static final class SummaryFooterRules {
        private SummaryFooterRules() {
        }

        public static boolean stack(int desiredSpan, int contentWidth) {
            return contentWidth > 0 && desiredSpan > contentWidth;
        }

        public static int desiredSpan(int[] childDesiredWidths, int[] horizontalMargins) {
            int sum = 0;
            for (int i = 0; i < childDesiredWidths.length; i++) {
                sum += childDesiredWidths[i] + horizontalMargins[i];
            }
            return sum;
        }

        public static int desiredHorizontalSpan(@NonNull ViewGroup row) {
            int sum = 0;
            int widthSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            int heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            for (int i = 0; i < row.getChildCount(); i++) {
                View child = row.getChildAt(i);
                child.measure(widthSpec, heightSpec);
                sum += child.getMeasuredWidth();
                ViewGroup.LayoutParams raw = child.getLayoutParams();
                if (raw instanceof ViewGroup.MarginLayoutParams margin) {
                    sum += margin.getMarginStart() + margin.getMarginEnd();
                }
            }
            return sum;
        }
    }
}
