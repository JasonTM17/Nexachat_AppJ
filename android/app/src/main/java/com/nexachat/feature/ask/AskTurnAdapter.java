package com.nexachat.feature.ask;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.ImageViewCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.color.MaterialColors;
import com.nexachat.R;
import com.nexachat.databinding.ItemAskTurnBinding;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** RecyclerView-backed ask thread: one item per immutable {@link AskTurn}. */
final class AskTurnAdapter extends ListAdapter<AskTurnAdapter.Row, AskTurnAdapter.TurnHolder> {

    /** Per-turn status text; the fragment owns the live-region/last-turn rules. */
    interface StatusTextProvider {
        @Nullable CharSequence statusText(@NonNull AskTurn turn, boolean isLastTurn);
    }

    interface Listener {
        void onCitationClick(@NonNull AskTurn turn, @NonNull AskCitationJump target);

        default void onRegenerateClick(@NonNull AskTurn turn) {}

        default void onFeedbackClick(@NonNull AskTurn turn, @NonNull AskTurn.Feedback feedback) {}
    }

    /** Wraps a turn with its last-position flag so DiffUtil rebinds on position changes. */
    record Row(@NonNull AskTurn turn, boolean isLast) {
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

    AskTurnAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    void setStatusTextProvider(@NonNull StatusTextProvider provider) {
        this.statusTextProvider = Objects.requireNonNull(provider, "provider");
    }

    void submitTurns(@NonNull List<AskTurn> turns) {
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
        context.startActivity(Intent.createChooser(send, context.getString(R.string.ask_share_answer)));
    }

    final class TurnHolder extends RecyclerView.ViewHolder {
        private final ItemAskTurnBinding binding;

        TurnHolder(@NonNull ItemAskTurnBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }

        void bind(@NonNull Row row) {
            AskTurn turn = row.turn();
            Context context = itemView.getContext();
            binding.askTurnQuestion.setText(turn.getQuestion());
            boolean answerVisible = turn.getStatus() == AskTurn.Status.ANSWER
                    && turn.getResponse() != null;
            binding.askTurnAnswerCard.setVisibility(answerVisible ? View.VISIBLE : View.GONE);
            if (answerVisible) {
                AskResponse response = turn.getResponse();
                String answer = response.getAnswer();
                binding.askAnswer.setText(answer);
                boolean extractive = "EXTRACTIVE".equals(response.getMode());
                boolean cached = "CACHE".equals(response.getMode())
                        || (response.getProvenance() != null
                                && response.getProvenance().getCacheType() != null);
                binding.askModeBadge.setVisibility(extractive || cached ? View.VISIBLE : View.GONE);
                if (extractive) {
                    binding.askModeBadge.setText(R.string.ask_from_message);
                } else if (cached) {
                    binding.askModeBadge.setText(R.string.ask_mode_cache);
                }
                CharSequence notice = answerNotice(context, response, turn.isCitationStale());
                binding.askTurnNotice.setVisibility(notice == null ? View.GONE : View.VISIBLE);
                if (notice != null) {
                    binding.askTurnNotice.setText(notice);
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
            } else {
                binding.askModeBadge.setVisibility(View.GONE);
                binding.askTurnNotice.setVisibility(View.GONE);
                binding.askCitationsLabel.setVisibility(View.GONE);
                binding.askTurnCitations.setVisibility(View.GONE);
                hideAnswerActions();
                CharSequence status = statusTextProvider.statusText(turn, row.isLast());
                binding.askTurnStatus.setVisibility(status == null ? View.GONE : View.VISIBLE);
                if (status != null) {
                    binding.askTurnStatus.setText(status);
                }
            }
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
                            binding.getRoot(), com.google.android.material.R.attr.colorPrimary)
                    : neutral;
            int downColor = notHelpful
                    ? MaterialColors.getColor(
                            binding.getRoot(), com.google.android.material.R.attr.colorError)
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
