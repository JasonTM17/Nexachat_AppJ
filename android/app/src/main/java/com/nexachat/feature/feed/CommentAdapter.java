package com.nexachat.feature.feed;

import android.content.Context;
import android.text.format.DateUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
import com.nexachat.core.ui.components.AvatarView;

/**
 * Flat comment cards under a post: header-aligned author + time + edited label,
 * author tap target, and overflow menu shown on every comment.
 */
public final class CommentAdapter extends ListAdapter<FeedRepository.Comment, CommentAdapter.Holder> {

    /** What the list does when a comment menu or author header is tapped. */
    public interface Listener {
        default void reply(FeedRepository.Comment row) {}
        default void react(FeedRepository.Comment row, String emoji) {}
        default void jumpTo(String id) {}
        void onCommentMenu(@NonNull FeedRepository.Comment comment, @NonNull View anchor);

        default void onOpenAuthor(@NonNull FeedRepository.Author author, boolean isMine) { }
    }

    private static final DiffUtil.ItemCallback<FeedRepository.Comment> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull FeedRepository.Comment oldItem,
                        @NonNull FeedRepository.Comment newItem) {
                    return oldItem.id().equals(newItem.id());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull FeedRepository.Comment oldItem,
                        @NonNull FeedRepository.Comment newItem) {
                    return oldItem.equals(newItem);
                }
            };

    private final Listener listener;

    public CommentAdapter(@NonNull Listener listener) {
        super(DIFF);
        this.listener = listener;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View row = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_feed_comment, parent, false);
        return new Holder(row);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        FeedRepository.Comment comment = getItem(position);
        Context context = holder.itemView.getContext();
        String author = comment.author().displayName() == null ? "" : comment.author().displayName();
        holder.author.setText(author);
        holder.avatar.setName(author);
        holder.avatar.setAvatarUrl(comment.author().avatarUrl());
        holder.avatar.setOnlineStatus(null);
        CharSequence timeText = relativeTime(context, comment.createdAt());
        holder.time.setText(timeText);
        boolean edited = comment.editedAt() != null && !comment.editedAt().isBlank();
        holder.edited.setVisibility(edited ? View.VISIBLE : View.GONE);
        String body = comment.body() == null ? "" : comment.body();
        holder.body.setText(body);
        boolean reply = comment.parentCommentId() != null;
        holder.parent.setVisibility(reply ? View.VISIBLE : View.GONE);
        holder.parent.setText(reply ? context.getString(R.string.feed_comment_parent,
                comment.parentAuthorName() == null ? "…" : comment.parentAuthorName()) : "");
        holder.parent.setOnClickListener(v -> listener.jumpTo(comment.parentCommentId()));
        holder.reply.setOnClickListener(v -> listener.reply(comment));
        String mine = null;
        int total = 0;
        for (var item : comment.reactions()) {
            total += item.count();
            if (item.mine()) mine = item.emoji();
        }
        String choice = mine == null ? "👍" : mine;
        String action = mine == null ? context.getString(R.string.reaction_like) : mine;
        holder.like.setText(total > 0 ? action + " · " + total : action);
        holder.like.setSelected(mine != null);
        holder.like.setOnClickListener(v -> listener.react(comment, choice));
        var picker = com.nexachat.core.ui.ReactionPicker.bind(holder.itemView,
                emoji -> FeedRules.hasReaction(comment.reactions(), emoji),
                emoji -> listener.react(comment, emoji), null);
        picker.offerRemoval(FeedRules.removalOnlyEmoji(comment.reactions()));
        picker.bindLongPress(holder.like);
        picker.bindLongPress(holder.body);
        holder.menu.setVisibility(View.VISIBLE);
        holder.menu.setOnClickListener(anchor -> listener.onCommentMenu(comment, anchor));
        holder.authorHeader.setContentDescription(author);
        holder.authorHeader.setOnClickListener(
                ignored -> listener.onOpenAuthor(comment.author(), comment.mine()));
        holder.itemView.setContentDescription(formatContentDescription(
                context, author, timeText, edited, body));
    }

    @NonNull
    private static String formatContentDescription(
            @NonNull Context context,
            @NonNull String author,
            @NonNull CharSequence timeText,
            boolean edited,
            @NonNull String body) {
        String editedLabel = edited ? context.getString(R.string.feed_edited_parens) : null;
        String meta = buildMeta(timeText, editedLabel);
        if (meta.isEmpty()) {
            return context.getString(R.string.feed_comment_cd, author, body);
        }
        return context.getString(R.string.feed_comment_cd_with_meta, author, meta, body);
    }

    @NonNull
    static String buildMeta(@NonNull CharSequence timeText, @Nullable String editedLabel) {
        String time = timeText.toString().trim();
        String edited = editedLabel == null ? "" : editedLabel.trim();
        if (time.isEmpty()) {
            return edited;
        }
        if (edited.isEmpty()) {
            return time;
        }
        return time + " " + edited;
    }

    @NonNull
    static String formatContentDescription(
            @NonNull String author,
            @NonNull CharSequence timeText,
            @Nullable String editedLabel,
            @NonNull String body,
            @NonNull String basePattern,
            @NonNull String metaPattern) {
        String meta = buildMeta(timeText, editedLabel);
        if (meta.isEmpty()) {
            return String.format(basePattern, author, body);
        }
        return String.format(metaPattern, author, meta, body);
    }

    private static CharSequence relativeTime(Context context, @Nullable String createdAt) {
        long epochMs = FeedTimeRules.epochMillis(createdAt);
        if (epochMs <= 0L) {
            return "";
        }
        if (FeedTimeRules.isJustNow(epochMs, System.currentTimeMillis())) {
            return context.getString(R.string.time_just_now);
        }
        return DateUtils.getRelativeTimeSpanString(
                epochMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS);
    }

    @Override public void onViewRecycled(@NonNull Holder holder) {
        com.nexachat.core.ui.ReactionPicker.clear(holder.itemView);
        super.onViewRecycled(holder);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView parent, reply, like;
        final View authorHeader;
        final AvatarView avatar;
        final TextView author;
        final TextView time;
        final TextView edited;
        final TextView body;
        final ImageButton menu;

        Holder(@NonNull View itemView) {
            super(itemView);
            authorHeader = itemView.findViewById(R.id.commentAuthorHeader);
            avatar = itemView.findViewById(R.id.commentAvatar);
            author = itemView.findViewById(R.id.commentAuthor);
            time = itemView.findViewById(R.id.commentTime);
            edited = itemView.findViewById(R.id.commentEdited);
            body = itemView.findViewById(R.id.commentBody);
            parent = itemView.findViewById(R.id.commentParent);
            reply = itemView.findViewById(R.id.commentReply);
            like = itemView.findViewById(R.id.commentLike);
            menu = itemView.findViewById(R.id.commentMenu);
        }
    }
}
