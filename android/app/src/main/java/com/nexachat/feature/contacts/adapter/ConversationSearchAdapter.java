package com.nexachat.feature.contacts.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.data.model.ConversationSummary;
import java.util.Objects;
/**
 * Conversation and group search rows inside unified inbox search (R4).
 */
public final class ConversationSearchAdapter
        extends ListAdapter<ConversationSummary, ConversationSearchAdapter.Holder> {

    public interface Listener {
        void onConversationClick(@NonNull ConversationSummary conversation);
    }

    private final Listener listener;

    public ConversationSearchAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = listener;
    }

    private static final DiffUtil.ItemCallback<ConversationSummary> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull ConversationSummary oldItem,
                        @NonNull ConversationSummary newItem) {
                    return oldItem.getId().equals(newItem.getId());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull ConversationSummary oldItem,
                        @NonNull ConversationSummary newItem) {
                    return Objects.equals(oldItem, newItem);
                }
            };

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_user_search, parent, false);
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        holder.bind(getItem(position), position == getItemCount() - 1, listener);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        private final AvatarView avatar;
        private final TextView name;
        private final TextView subtitle;
        private final View divider;

        Holder(@NonNull View itemView) {
            super(itemView);
            avatar = itemView.findViewById(R.id.avatar);
            name = itemView.findViewById(R.id.name);
            subtitle = itemView.findViewById(R.id.subtitle);
            divider = itemView.findViewById(R.id.rowDivider);
        }

        void bind(
                @NonNull ConversationSummary row,
                boolean isLast,
                @NonNull Listener listener) {
            Context context = itemView.getContext();
            String title = row.getDisplayName().isBlank()
                    ? context.getString(R.string.chat_title)
                    : row.getDisplayName();
            name.setText(title);

            String snippet = buildSubtitle(context, row);
            if (snippet == null || snippet.isBlank()) {
                subtitle.setVisibility(View.GONE);
            } else {
                subtitle.setVisibility(View.VISIBLE);
                subtitle.setText(snippet);
            }
            divider.setVisibility(isLast ? View.GONE : View.VISIBLE);
            avatar.setName(title);
            avatar.setAvatarUrl(row.getDisplayAvatar());
            avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            itemView.setContentDescription(snippet == null || snippet.isBlank()
                    ? context.getString(R.string.cd_contact_row_name_only, title)
                    : context.getString(R.string.cd_contact_row, title, snippet));
            itemView.setOnClickListener(v -> listener.onConversationClick(row));
        }

        private static String buildSubtitle(
                @NonNull Context context,
                @NonNull ConversationSummary row) {
            if (row.isLastMessageEncrypted()) {
                return context.getString(R.string.chat_input_hint_encrypted);
            }
            if (row.getLastMessageDeleted()) {
                return context.getString(R.string.message_deleted);
            }
            String content = row.getLastMessageContent();
            if (content == null || content.isBlank()) {
                return null;
            }
            if (row.isGroup() && row.getLastMessageSenderName() != null
                    && !row.getLastMessageSenderName().isBlank()) {
                return row.getLastMessageSenderName() + ": " + content;
            }
            return content;
        }
    }
}
