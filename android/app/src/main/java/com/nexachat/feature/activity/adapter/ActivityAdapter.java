package com.nexachat.feature.activity.adapter;

import android.graphics.Typeface;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.core.ui.components.AvatarView;
import com.nexachat.core.ui.components.RelativeTimeText;
import com.nexachat.feature.activity.model.ActivityRow;
public final class ActivityAdapter extends ListAdapter<ActivityRow, ActivityAdapter.Holder> {

    public interface OnItemClickListener {
        void onActivityClick(@NonNull ActivityRow item);
    }

    public static final DiffUtil.ItemCallback<ActivityRow> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull ActivityRow a,
                        @NonNull ActivityRow b) {
                    return a.id().equals(b.id());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull ActivityRow a,
                        @NonNull ActivityRow b) {
                    return a.equals(b);
                }
            };

    private final OnItemClickListener listener;

    public ActivityAdapter(@NonNull OnItemClickListener listener) {
        super(DIFF);
        this.listener = listener;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_activity_notification, parent, false);
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        ActivityRow item = getItem(position);
        String actor = (item.actorName() == null || item.actorName().isBlank()) ? "NexaChat" : item.actorName();
        holder.avatar.setName(actor);
        holder.avatar.setAvatarUrl(item.actorAvatarUrl());
        holder.avatar.setOnlineStatus(null);
        // The row is one tap target: the avatar's own label would repeat the
        // actor name already read from the body text.
        holder.avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        String body = formatBody(holder.itemView, item, actor);
        holder.text.setText(body);
        holder.text.setTypeface(holder.text.getTypeface(), textStyleFor(item.read()));
        CharSequence time = RelativeTimeText.formatIso(
                holder.itemView.getContext(), item.createdAt());
        holder.time.setText(time);
        holder.unreadDot.setVisibility(item.read() ? View.GONE : View.VISIBLE);
        String unreadLabel = item.read() ? null
                : holder.itemView.getContext().getString(R.string.inbox_filter_unread);
        String description = rowDescription(
                body, time == null ? "" : time.toString(), unreadLabel);
        holder.itemView.setContentDescription(description);
        // The unread dot is color-only; expose the same state to TalkBack.
        ViewCompat.setStateDescription(holder.itemView, unreadLabel);
        holder.itemView.setOnClickListener(ignored -> listener.onActivityClick(item));
    }

    private static int textStyleFor(boolean read) {
        return read ? Typeface.NORMAL : Typeface.BOLD;
    }

    public static String rowDescription(
            @NonNull String body, @NonNull String time, @Nullable String unreadLabel) {
        StringBuilder description = new StringBuilder(body);
        if (!time.isEmpty()) {
            description.append(", ").append(time);
        }
        if (unreadLabel != null && !unreadLabel.isEmpty()) {
            description.append(", ").append(unreadLabel);
        }
        return description.toString();
    }

    private static String formatBody(
            @NonNull View root,
            @NonNull ActivityRow item,
            @NonNull String actor) {
        String kind = item.kind() == null ? "" : item.kind();
        String snippet = item.snippet();
        boolean hasSnippet = snippet != null && !snippet.isBlank();
        int resId = bodyStringRes(kind, hasSnippet);
        if (hasSnippet && ("POST_REACTION".equals(kind)
                || "POST_COMMENT".equals(kind)
                || "NOTE_REPLY".equals(kind))) {
            return root.getContext().getString(resId, actor, snippet);
        }
        return root.getContext().getString(resId, actor);
    }

    @VisibleForTesting
    @StringRes
    public static int bodyStringRes(@Nullable String kind, boolean hasSnippet) {
        String normalized = kind == null ? "" : kind;
        return switch (normalized) {
            case "POST_REACTION" -> hasSnippet
                    ? R.string.activity_post_reaction
                    : R.string.activity_post_reaction_default;
            case "POST_COMMENT" -> hasSnippet
                    ? R.string.activity_post_comment
                    : R.string.activity_post_comment_default;
            case "NOTE_REPLY" -> hasSnippet
                    ? R.string.activity_note_reply
                    : R.string.activity_note_reply_default;
            case "FRIEND_REQUEST" -> R.string.activity_friend_request;
            case "FRIEND_ACCEPTED" -> R.string.activity_friend_accepted;
            case "CONTACT_ADDED" -> R.string.activity_contact_added;
            case "USER_FOLLOWED" -> R.string.activity_user_followed;
            default -> R.string.activity_push_body_generic;
        };
    }

    public static final class Holder extends RecyclerView.ViewHolder {
        public final AvatarView avatar;
        public final TextView text;
        public final TextView time;
        public final View unreadDot;

        public Holder(@NonNull View itemView) {
            super(itemView);
            avatar = itemView.findViewById(R.id.activityActorAvatar);
            text = itemView.findViewById(R.id.activityText);
            time = itemView.findViewById(R.id.activityTime);
            unreadDot = itemView.findViewById(R.id.activityUnreadDot);
        }
    }
}
