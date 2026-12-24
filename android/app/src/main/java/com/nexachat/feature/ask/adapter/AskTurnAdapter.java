package com.nexachat.feature.ask.adapter;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;
import androidx.core.view.ViewCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;
import com.nexachat.databinding.ItemAskAnswerParagraphBinding;
import com.nexachat.databinding.ItemAskBulletRowBinding;
import com.nexachat.databinding.ItemAskChipBinding;
import com.nexachat.databinding.ItemAskTurnBinding;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import com.nexachat.feature.ask.dto.AskCitation;
import com.nexachat.feature.ask.dto.AskResponse;
import com.nexachat.feature.ask.model.AskAnswerFormatter;
import com.nexachat.feature.ask.model.AskCitationJump;
import com.nexachat.feature.ask.model.AskNotFoundCopy;
import com.nexachat.feature.ask.model.AskTurn;
/** RecyclerView-backed ask thread: one item per immutable {@link AskTurn}. */
public final class AskTurnAdapter extends ListAdapter<AskTurnAdapter.Row, AskTurnAdapter.TurnHolder> {

    /** Per-turn status text; the fragment owns the live-region/last-turn rules. */
    public interface StatusTextProvider {
        @Nullable CharSequence statusText(@NonNull AskTurn turn, boolean isLastTurn);
    }

    public interface Listener {
        void onCitationClick(@NonNull AskTurn turn, @NonNull AskCitationJump target);

        default void onRegenerateClick(@NonNull AskTurn turn) {}

        default void onFeedbackClick(@NonNull AskTurn turn, @NonNull AskTurn.Feedback feedback) {}

        /** Fills the editable composer with a follow-up or clarification chip; never sends. */
        default void onSuggestionClick(@NonNull String suggestion) {}
    }

    /** Wraps a turn with its last-position flag so DiffUtil rebinds on position changes. */
    public record Row(@NonNull AskTurn turn, boolean isLast) {
    }

    private static final DiffUtil.ItemCallback<Row> DIFF = new DiffUtil.ItemCallback<Row>() {
        @Override
        public boolean areItemsTheSame(@NonNull Row oldItem, @NonNull Row newItem) {
            AskTurn a = oldItem.turn();
            AskTurn b = newItem.turn();
            return a == b || (Objects.equals(a.getQuestion(), b.getQuestion())
                    && a.getStatus() == b.getStatus()
                    && a.getResponse() == b.getResponse());
        }

        @Override
        public boolean areContentsTheSame(@NonNull Row oldItem, @NonNull Row newItem) {
            return Objects.equals(oldItem.turn(), newItem.turn())
                    && oldItem.turn().isCitationStale() == newItem.turn().isCitationStale()
                    && Objects.equals(oldItem.turn().getFeedback(), newItem.turn().getFeedback())
                    && oldItem.isLast() == newItem.isLast();
        }
    };

    private final Listener listener;
    private StatusTextProvider statusTextProvider = (turn, isLastTurn) -> null;

    public AskTurnAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    public void setStatusTextProvider(@NonNull StatusTextProvider provider) {
        this.statusTextProvider = Objects.requireNonNull(provider, "provider");
    }

    public void submitTurns(@NonNull List<AskTurn> turns) {
        List<Row> rows = new ArrayList<>(turns.size());
        for (int index = 0; index < turns.size(); index++) {
            rows.add(new Row(turns.get(index), index == turns.size() - 1));
        }
        submitList(rows);
    }

    @NonNull
    @Override
    public TurnHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemAskTurnBinding binding = ItemAskTurnBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new TurnHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull TurnHolder holder, int position) {
        holder.bind(getItem(position));
    }

    @Nullable
    private static CharSequence answerNotice(
            @NonNull Context context, @NonNull AskResponse response, boolean citationStale) {
        List<String> parts = new ArrayList<>();
        if (citationStale) {
            parts.add(context.getString(R.string.ask_source_updated_notice));
        }
        if (response.getDegradationReason() != null) {
            parts.add(context.getString(R.string.ask_degraded_notice));
        }
        if (response.isEvidenceOmitted() || response.isRetrievalAffected()) {
            parts.add(context.getString(R.string.ask_evidence_omitted_notice));
        }
        if (response.isSensitiveContentRedacted()) {
            parts.add(context.getString(R.string.ask_redacted_notice));
        }
        return parts.isEmpty() ? null : TextUtils.join("\n", parts);
    }

    private static void copyAnswer(@NonNull View view, @NonNull String answer) {
        Context context = view.getContext();
        ClipboardManager clipboard =
                (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) {
            return;
        }
        clipboard.setPrimaryClip(
                ClipData.newPlainText(context.getString(R.string.ask_title), answer));
        Toast.makeText(context, R.string.ask_copied, Toast.LENGTH_SHORT).show();
    }

    private static void shareAnswer(@NonNull View view, @NonNull String answer) {
        Context context = view.getContext();
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, answer);
        try {
            context.startActivity(Intent.createChooser(send, context.getString(R.string.ask_share_answer)));
        } catch (android.content.ActivityNotFoundException | SecurityException ignored) {
            // No share target available on this device/profile.
        }
    }

    private static int answerBadgeRes(@NonNull AskResponse response) {
        return switch (AskAnswerFormatter.provenanceKind(response)) {
            case EXTRACTIVE -> R.string.ask_from_message;
            case CACHE_AI -> R.string.ask_mode_cache_from_ai;
            case CACHE_EXTRACTIVE -> R.string.ask_mode_cache_from_messages;
            case CACHE -> R.string.ask_mode_cache;
            case AI -> R.string.ask_mode_ai;
        };
    }

    public final class TurnHolder extends RecyclerView.ViewHolder {
        private final ItemAskTurnBinding binding;

        public TurnHolder(@NonNull ItemAskTurnBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        public void bind(@NonNull Row row) {
            AskTurn turn = row.turn();
            Context context = itemView.getContext();
            binding.askTurnQuestion.setText(turn.getQuestion());
            boolean answerVisible = turn.getStatus() == AskTurn.Status.ANSWER
                    && turn.getResponse() != null;
            binding.askTurnAnswerCard.setVisibility(answerVisible ? View.VISIBLE : View.GONE);
            if (answerVisible) {
                AskResponse response = turn.getResponse();
                String answer = response.getAnswer();
                bindAnswerContent(context, turn, response, answer);
                binding.askModeBadge.setVisibility(View.VISIBLE);
                binding.askModeBadge.setText(answerBadgeRes(response));
                ViewCompat.setAccessibilityPaneTitle(binding.askTurnAnswerCard,
                        context.getString(R.string.ask_answer_card_label));
                bindAnswerSummary(context, response);
                CharSequence notice = answerNotice(context, response, turn.isCitationStale());
                binding.askTurnNotice.setVisibility(notice == null ? View.GONE : View.VISIBLE);
                if (notice != null) {
                    binding.askTurnNotice.setText(notice);
                } else {
                    binding.askTurnNotice.setText(null);
                }
                boolean hasCitations = !response.getCitations().isEmpty();
                binding.askCitationsLabel.setVisibility(hasCitations ? View.VISIBLE : View.GONE);
                binding.askTurnCitations.setVisibility(hasCitations ? View.VISIBLE : View.GONE);
                if (hasCitations) {
                    AskCitationAdapter adapter = new AskCitationAdapter(
                            target -> listener.onCitationClick(turn, target));
                    binding.askTurnCitations.setLayoutManager(
                            new LinearLayoutManager(context));
                    binding.askTurnCitations.setNestedScrollingEnabled(false);
                    binding.askTurnCitations.setAdapter(adapter);
                    adapter.submitList(response.getCitations());
                } else {
                    binding.askTurnCitations.setAdapter(null);
                }
                if (answer != null) {
                    binding.askCopyButton.setVisibility(View.VISIBLE);
                    binding.askShareButton.setVisibility(View.VISIBLE);
                    binding.askRegenerateButton.setVisibility(View.VISIBLE);
                    binding.askFeedbackUp.setVisibility(View.VISIBLE);
                    binding.askFeedbackDown.setVisibility(View.VISIBLE);
                    binding.askCopyButton.setOnClickListener(view -> copyAnswer(view, answer));
                    binding.askShareButton.setOnClickListener(view -> shareAnswer(view, answer));
                    binding.askRegenerateButton.setOnClickListener(view -> listener.onRegenerateClick(turn));
                    bindFeedback(turn);
                } else {
                    hideAnswerActions();
                }
                binding.askTurnStatus.setVisibility(View.GONE);
                binding.askTurnStatus.setText(null);
                bindAnswerFollowUps(context, response);
            } else {
                binding.askModeBadge.setVisibility(View.GONE);
                binding.askTurnNotice.setVisibility(View.GONE);
                binding.askTurnNotice.setText(null);
                binding.askCitationsLabel.setVisibility(View.GONE);
                binding.askTurnCitations.setVisibility(View.GONE);
                binding.askTurnCitations.setAdapter(null);
                clearAnswerContent();
                hideAnswerActions();
                CharSequence status = statusTextProvider.statusText(turn, row.isLast());
                binding.askTurnStatus.setVisibility(status == null ? View.GONE : View.VISIBLE);
                if (status != null) {
                    binding.askTurnStatus.setText(status);
                } else {
                    binding.askTurnStatus.setText(null);
                }
                bindAbstainSupport(context, turn, status, turn.getStatus() == AskTurn.Status.NOT_FOUND);
            }
        }

        private void bindAnswerContent(@NonNull Context context, @NonNull AskTurn turn,
                                       @NonNull AskResponse response, @Nullable String answer) {
            String safeAnswer = answer == null ? "" : answer;
            int citationCount = response.getCitations().size();
            if (AskAnswerFormatter.isPlainSingleParagraph(safeAnswer, citationCount)) {
                showPlainAnswer(safeAnswer);
                return;
            }
            List<AskAnswerFormatter.Block> blocks =
                    AskAnswerFormatter.parse(safeAnswer, citationCount);
            if (blocks.isEmpty()) {
                showPlainAnswer(safeAnswer);
                return;
            }
            binding.askAnswer.setVisibility(View.GONE);
            binding.askAnswer.setMovementMethod(null);
            binding.askAnswer.setTextIsSelectable(false);
            binding.askAnswerBlocks.setVisibility(View.VISIBLE);
            binding.askAnswerBlocks.removeAllViews();
            LayoutInflater inflater = LayoutInflater.from(context);
            for (AskAnswerFormatter.Block block : blocks) {
                if (block.kind() == AskAnswerFormatter.BlockKind.BULLET) {
                    ItemAskBulletRowBinding rowBinding = ItemAskBulletRowBinding.inflate(
                            inflater, binding.askAnswerBlocks, false);
                    bindBlockText(rowBinding.askBulletText, block, turn, response);
                    binding.askAnswerBlocks.addView(rowBinding.getRoot());
                } else {
                    ItemAskAnswerParagraphBinding rowBinding = ItemAskAnswerParagraphBinding.inflate(
                            inflater, binding.askAnswerBlocks, false);
                    bindBlockText(rowBinding.askParagraphText, block, turn, response);
                    binding.askAnswerBlocks.addView(rowBinding.getRoot());
                }
            }
        }

        private void showPlainAnswer(@NonNull String answer) {
            binding.askAnswerBlocks.setVisibility(View.GONE);
            binding.askAnswerBlocks.removeAllViews();
            binding.askAnswer.setVisibility(View.VISIBLE);
            binding.askAnswer.setMovementMethod(null);
            binding.askAnswer.setText(answer);
            binding.askAnswer.setTextIsSelectable(true);
        }

        private void clearAnswerContent() {
            binding.askAnswer.setText("");
            binding.askAnswer.setMovementMethod(null);
            binding.askAnswer.setTextIsSelectable(false);
            binding.askAnswerBlocks.removeAllViews();
            binding.askAnswerBlocks.setVisibility(View.GONE);
            binding.askAnswerSummary.setVisibility(View.GONE);
            binding.askAnswerSummary.setText(null);
        }

        private void bindBlockText(@NonNull TextView view, @NonNull AskAnswerFormatter.Block block,
                                   @NonNull AskTurn turn, @NonNull AskResponse response) {
            view.setMovementMethod(null);
            view.setTextIsSelectable(false);
            if (!block.hasCitations()) {
                view.setText(block.text());
                view.setTextIsSelectable(true);
                return;
            }
            List<AskCitation> citations = response.getCitations();
            int primary = MaterialColors.getColor(view, androidx.appcompat.R.attr.colorPrimary);
            int chipBackground = ColorUtils.setAlphaComponent(primary, 32);
            SpannableStringBuilder text = new SpannableStringBuilder();
            boolean linked = false;
            for (AskAnswerFormatter.Segment segment : block.segments()) {
                int start = text.length();
                text.append(segment.text());
                if (!segment.isCitation()) {
                    continue;
                }
                int index = segment.citationIndex();
                if (index < 0 || index >= citations.size()) {
                    continue;
                }
                AskCitationJump target = AskCitationJump.from(citations.get(index));
                if (target == null) {
                    continue;
                }
                text.setSpan(new ClickableSpan() {
                    @Override
                    public void onClick(@NonNull View widget) {
                        listener.onCitationClick(turn, target);
                    }

                    @Override
                    public void updateDrawState(@NonNull TextPaint ds) {
                        super.updateDrawState(ds);
                        ds.setColor(primary);
                        ds.setUnderlineText(false);
                        ds.bgColor = chipBackground;
                    }
                }, start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                linked = true;
            }
            if (!linked) {
                view.setText(block.text());
                view.setTextIsSelectable(true);
                return;
            }
            view.setText(text);
            view.setHighlightColor(Color.TRANSPARENT);
            view.setMovementMethod(LinkMovementMethod.getInstance());
            view.setTextIsSelectable(false);
        }

        private void bindAnswerSummary(@NonNull Context context, @NonNull AskResponse response) {
            int sources = response.getCitations().size();
            if (sources <= 0) {
                binding.askAnswerSummary.setVisibility(View.GONE);
                binding.askAnswerSummary.setText(null);
                return;
            }
            binding.askAnswerSummary.setVisibility(View.VISIBLE);
            binding.askAnswerSummary.setText(context.getResources()
                    .getQuantityString(R.plurals.ask_based_on_messages, sources, sources));
        }

        private void bindAnswerFollowUps(@NonNull Context context, @NonNull AskResponse response) {
            List<String> suggestions = response.getSuggestedQuestions();
            if (suggestions.isEmpty()) {
                suggestions = List.of(
                        context.getString(R.string.ask_followup_fallback_detail),
                        context.getString(R.string.ask_followup_fallback_who));
            }
            binding.askTurnClarification.setVisibility(View.GONE);
            binding.askTurnClarification.setText(null);
            binding.askTurnSuggestionsLabel.setText(R.string.ask_follow_up_label);
            LayoutInflater inflater = LayoutInflater.from(context);
            LinearLayout container = binding.askTurnSuggestions;
            container.removeAllViews();
            for (String suggestion : suggestions) {
                if (suggestion == null || suggestion.trim().isEmpty()) {
                    continue;
                }
                addChip(inflater, container, suggestion, suggestion);
            }
            if (container.getChildCount() == 0) {
                binding.askTurnSuggestionsLabel.setVisibility(View.GONE);
                container.setVisibility(View.GONE);
                return;
            }
            binding.askTurnSuggestionsLabel.setVisibility(View.VISIBLE);
            container.setVisibility(View.VISIBLE);
        }

        private void bindAbstainSupport(@NonNull Context context, @NonNull AskTurn turn,
                                        @Nullable CharSequence status, boolean abstain) {
            if (!abstain) {
                hideTurnSuggestions();
                return;
            }
            String serverHint = AskNotFoundCopy.serverHint(turn);
            String statusText = status == null ? "" : status.toString().trim();
            if (!serverHint.isEmpty() && !serverHint.equalsIgnoreCase(statusText)) {
                binding.askTurnClarification.setText(serverHint);
                binding.askTurnClarification.setVisibility(View.VISIBLE);
            } else {
                binding.askTurnClarification.setText(null);
                binding.askTurnClarification.setVisibility(View.GONE);
            }
            LayoutInflater inflater = LayoutInflater.from(context);
            LinearLayout container = binding.askTurnSuggestions;
            container.removeAllViews();
            addChip(inflater, container, context.getString(R.string.ask_edit_question_chip),
                    turn.getQuestion());
            List<String> suggestions = turn.getSuggestedQuestions();
            if (suggestions.isEmpty()) {
                for (int res : AskNotFoundCopy.fallbackSuggestionRes(turn.getNoAnswerReason())) {
                    String text = context.getString(res);
                    addChip(inflater, container, text, text);
                }
            } else {
                for (String suggestion : suggestions) {
                    if (suggestion == null || suggestion.trim().isEmpty()) {
                        continue;
                    }
                    addChip(inflater, container, suggestion, suggestion);
                }
            }
            binding.askTurnSuggestionsLabel.setText(R.string.ask_clarify_label);
            binding.askTurnSuggestionsLabel.setVisibility(View.VISIBLE);
            container.setVisibility(View.VISIBLE);
        }

        private void addChip(@NonNull LayoutInflater inflater, @NonNull LinearLayout container,
                             @NonNull String label, @NonNull String fillText) {
            ItemAskChipBinding row = ItemAskChipBinding.inflate(inflater, container, false);
            MaterialButton chip = row.getRoot();
            chip.setText(label);
            chip.setAllCaps(false);
            chip.setOnClickListener(view -> listener.onSuggestionClick(fillText));
            container.addView(chip);
        }

        private void hideTurnSuggestions() {
            binding.askTurnClarification.setVisibility(View.GONE);
            binding.askTurnClarification.setText(null);
            binding.askTurnSuggestionsLabel.setVisibility(View.GONE);
            binding.askTurnSuggestionsLabel.setText(null);
            binding.askTurnSuggestions.setVisibility(View.GONE);
            binding.askTurnSuggestions.removeAllViews();
        }

        private void hideAnswerActions() {
            binding.askCopyButton.setVisibility(View.GONE);
            binding.askShareButton.setVisibility(View.GONE);
            binding.askRegenerateButton.setVisibility(View.GONE);
            binding.askFeedbackUp.setVisibility(View.GONE);
            binding.askFeedbackDown.setVisibility(View.GONE);
        }

        private void bindFeedback(@NonNull AskTurn turn) {
            AskTurn.Feedback feedback = turn.getFeedback();
            boolean helpful = feedback == AskTurn.Feedback.HELPFUL;
            boolean notHelpful = feedback == AskTurn.Feedback.NOT_HELPFUL;
            int neutral = MaterialColors.getColor(
                    binding.getRoot(), com.google.android.material.R.attr.colorOnSurfaceVariant);
            int upColor = helpful
                    ? MaterialColors.getColor(
                            binding.getRoot(), androidx.appcompat.R.attr.colorPrimary)
                    : neutral;
            int downColor = notHelpful
                    ? MaterialColors.getColor(
                            binding.getRoot(), androidx.appcompat.R.attr.colorError)
                    : neutral;
            binding.askFeedbackUp.setSelected(helpful);
            binding.askFeedbackDown.setSelected(notHelpful);
            ImageViewCompat.setImageTintList(binding.askFeedbackUp, ColorStateList.valueOf(upColor));
            ImageViewCompat.setImageTintList(binding.askFeedbackDown, ColorStateList.valueOf(downColor));
            binding.askFeedbackUp.setOnClickListener(view ->
                    listener.onFeedbackClick(turn, AskTurn.Feedback.HELPFUL));
            binding.askFeedbackDown.setOnClickListener(view ->
                    listener.onFeedbackClick(turn, AskTurn.Feedback.NOT_HELPFUL));
        }
    }
}
