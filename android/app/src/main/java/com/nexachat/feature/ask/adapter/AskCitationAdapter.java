package com.nexachat.feature.ask.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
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
import com.nexachat.feature.ask.dto.AskCitation;
import com.nexachat.feature.ask.model.AskCitationJump;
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
                            && Objects.equals(oldItem.getSenderName(), newItem.getSenderName())
                            && Objects.equals(oldItem.getSentAt(), newItem.getSentAt())
                            && Objects.equals(oldItem.getSnippet(), newItem.getSnippet())
                            && Objects.equals(oldItem.getRole(), newItem.getRole());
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
        String role = formatRole(context, citation.getRole());
        String detail = joinDetail(role, sender, sentAt);
        String label = detail.isEmpty()
                ? context.getString(R.string.ask_source_number, sourceNumber)
                : context.getString(R.string.ask_citation_label, sourceNumber, detail);
        holder.binding.citationOpen.setVisibility(target == null ? View.GONE : View.VISIBLE);
        holder.binding.citationDetail.setText(target == null
                ? context.getString(R.string.ask_source_unavailable) : label);
        holder.binding.citationSnippet.setText(snippet);
        holder.binding.citationSnippet.setVisibility(snippet.isBlank()
                ? View.GONE : View.VISIBLE);
        holder.binding.getRoot().setContentDescription(target == null
                ? context.getString(R.string.ask_source_unavailable) + " " + snippet
                : context.getString(R.string.ask_citation_accessibility, sourceNumber,
                        detail.isEmpty() ? snippet : detail + ". " + snippet));
        holder.binding.getRoot().setEnabled(target != null);
        holder.binding.getRoot().setOnClickListener(target == null ? null : view -> listener.onCitationClick(target));
        holder.binding.getRoot().setClickable(target != null);
    }

    @Nullable
    private static String formatRole(@NonNull Context context, @Nullable String role) {
        if (role == null) {
            return null;
        }
        return "CONTEXT".equalsIgnoreCase(role.trim())
                ? context.getString(R.string.ask_citation_role_context) : null;
    }

    private static String joinDetail(@Nullable String role, @Nullable String sender,
                                     @Nullable String sentAt) {
        StringBuilder detail = new StringBuilder();
        for (String part : new String[]{role, sender, sentAt}) {
            if (part == null || part.isEmpty()) {
                continue;
            }
            if (detail.length() > 0) {
                detail.append(" · ");
            }
            detail.append(part);
        }
        return detail.toString();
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

    public static final class CitationHolder extends RecyclerView.ViewHolder {
        private final ItemAskCitationBinding binding;

        public CitationHolder(@NonNull ItemAskCitationBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
