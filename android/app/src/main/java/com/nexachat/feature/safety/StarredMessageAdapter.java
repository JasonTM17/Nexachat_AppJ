package com.nexachat.feature.safety;

import android.text.format.DateFormat;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.core.ui.PreviewText;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.ui.MessageUiRules;
import com.nexachat.feature.chat.SharedContentUi;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;

/** Starred-message rows: sender, snippet, star time; tap jumps to the message. */
public final class StarredMessageAdapter
        extends ListAdapter<SafetyRepository.StarredMessage, StarredMessageAdapter.Holder> {

    public interface Listener {
        void onOpen(@NonNull SafetyRepository.StarredMessage row);
    }

    private static final DiffUtil.ItemCallback<SafetyRepository.StarredMessage> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull SafetyRepository.StarredMessage before,
                        @NonNull SafetyRepository.StarredMessage after) {
                    return java.util.Objects.equals(before.message().getId(), after.message().getId());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull SafetyRepository.StarredMessage before,
                        @NonNull SafetyRepository.StarredMessage after) {
                    return before.equals(after);
                }
            };

    private final Listener listener;

    public StarredMessageAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = listener;
    }

    public void submit(@NonNull List<SafetyRepository.StarredMessage> rows) {
        submitList(List.copyOf(rows));
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View row = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_starred_message, parent, false);
        return new Holder(row);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        SafetyRepository.StarredMessage row = getItem(position);
        MessageDto message = row.message();
        String sender = message.getSenderDisplayName();
        holder.sender.setText(sender == null || sender.isBlank()
                ? holder.itemView.getContext().getString(R.string.archive_unknown_sender)
                : sender);
        String content = message.getContent();
        String livePreview = content == null || content.isBlank()
                ? null
                : SharedContentUi.previewText(holder.itemView.getContext(), content);
        String snippet = MessageUiRules.resolvePlaceholderPreview(
                message.getDeletedAt() != null && !message.getDeletedAt().isBlank(),
                false,
                livePreview,
                holder.itemView.getContext().getString(R.string.inbox_preview_file),
                holder.itemView.getContext().getString(R.string.message_deleted),
                holder.itemView.getContext().getString(R.string.e2ee_message_placeholder));
        PreviewText.STARRED.collapse(holder.snippet);
        holder.snippet.setText(snippet);
        holder.time.setText(formatTime(holder, row.starredAt()));
        // One tap target per row: the announced label names sender and snippet
        // so TalkBack reads the message instead of three detached strings.
        holder.itemView.setContentDescription(holder.itemView.getContext().getString(
                R.string.cd_starred_message_row,
                sender == null || sender.isBlank()
                        ? holder.itemView.getContext().getString(R.string.archive_unknown_sender)
                        : sender,
                snippet));
        holder.itemView.setOnClickListener(ignored -> listener.onOpen(row));
    }

    @NonNull
    private static String formatTime(@NonNull Holder holder, @Nullable String starredAt) {
        if (starredAt == null) {
            return "";
        }
        try {
            return DateFormat.getDateFormat(holder.itemView.getContext())
                    .format(java.util.Date.from(Instant.parse(starredAt)));
        } catch (DateTimeParseException ignored) {
            return "";
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView sender;
        final TextView snippet;
        final TextView time;

        Holder(@NonNull View itemView) {
            super(itemView);
            sender = itemView.findViewById(R.id.starredSender);
            snippet = itemView.findViewById(R.id.starredSnippet);
            time = itemView.findViewById(R.id.starredTime);
        }
    }
}
