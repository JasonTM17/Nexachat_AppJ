package com.nexachat.feature.ask;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.core.ui.components.ChatTimeRules;
import com.nexachat.databinding.ItemAskCitationBinding;
import java.time.Instant;
import java.util.Objects;

/** Displays citation sender names, send times, and snippets when the backend provides them. */
public final class AskCitationAdapter
        extends ListAdapter<AskCitation, AskCitationAdapter.CitationHolder> {
    public interface Listener {
        void onCitationClick(@NonNull AskCitationJump target);
    }

    private static final DiffUtil.ItemCallback<AskCitation> DIFF =
            new DiffUtil.ItemCallback<AskCitation>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull AskCitation oldItem,
                        @NonNull AskCitation newItem) {
                    return Objects.equals(oldItem.getMessageId(), newItem.getMessageId());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull AskCitation oldItem,
                        @NonNull AskCitation newItem) {
                    return Objects.equals(oldItem.getMessageId(), newItem.getMessageId())
                            && Objects.equals(oldItem.getSeq(), newItem.getSeq())
                            && Objects.equals(oldItem.getSnippet(), newItem.getSnippet());
                }
            };

    private final Listener listener;

    public AskCitationAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = Objects.requireNonNull(listener, "listener");
    }

    @NonNull
    @Override
    public CitationHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        ItemAskCitationBinding binding = ItemAskCitationBinding.inflate(
                LayoutInflater.from(parent.getContext()), parent, false);
        return new CitationHolder(binding);
    }

    @Override
    public void onBindViewHolder(@NonNull CitationHolder holder, int position) {
        AskCitation citation = getItem(position);
        Context context = holder.itemView.getContext();
        String snippet = citation.getSnippet() == null ? "" : citation.getSnippet();
        AskCitationJump target = AskCitationJump.from(citation);
        String sourceNumber = Integer.toString(position + 1);
        String sender = citation.getSenderName() == null ? "" : citation.getSenderName().trim();
        String sentAt = formatSentAt(context, citation.getSentAt());
        String detail = sender.isEmpty() ? sentAt
                : sentAt.isEmpty() ? sender : sender + " · " + sentAt;
        String body = detail.isEmpty() ? snippet : detail + " — " + snippet;
        holder.binding.citationButton.setText(context.getString(
                R.string.ask_citation_label, sourceNumber, body));
        holder.binding.citationButton.setContentDescription(
                context.getString(
                        R.string.ask_citation_accessibility, sourceNumber, snippet));
        holder.binding.citationButton.setEnabled(target != null);
        holder.binding.citationButton.setOnClickListener(view -> {
            if (target != null) {
                listener.onCitationClick(target);
            }
        });
    }

    @Nullable
    private static String formatSentAt(@NonNull Context context, @Nullable String sentAt) {
        if (sentAt == null || sentAt.isBlank()) {
            return "";
        }
        try {
            long epochMs = Instant.parse(sentAt.trim()).toEpochMilli();
            return ChatTimeRules.resolveRelativeTimeLabel(epochMs, System.currentTimeMillis(),
                    context.getString(R.string.time_just_now),
                    context.getString(R.string.time_yesterday));
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    static final class CitationHolder extends RecyclerView.ViewHolder {
        private final ItemAskCitationBinding binding;

        CitationHolder(@NonNull ItemAskCitationBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
