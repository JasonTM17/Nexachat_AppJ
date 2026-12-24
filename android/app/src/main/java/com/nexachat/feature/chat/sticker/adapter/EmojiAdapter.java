package com.nexachat.feature.chat.sticker.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.nexachat.R;
/**
 * The emoji grid inside {@link StickerPickerView}: one catalog emoji per cell,
 * rendered as scalable text with a localized accessibility label. Tapping a
 * cell reports the emoji through {@link OnEmojiClickListener}; the panel stays
 * open so emojis can be chained.
 */
public final class EmojiAdapter extends ListAdapter<String, EmojiAdapter.Holder> {

    public interface OnEmojiClickListener {
        void onEmojiClick(@NonNull String emoji);
    }

    private static final DiffUtil.ItemCallback<String> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(@NonNull String oldItem, @NonNull String newItem) {
                    return oldItem.equals(newItem);
                }

                @Override
                public boolean areContentsTheSame(@NonNull String oldItem, @NonNull String newItem) {
                    return oldItem.equals(newItem);
                }
            };

    private final OnEmojiClickListener listener;

    public EmojiAdapter(@NonNull OnEmojiClickListener listener) {
        super(DIFF);
        this.listener = listener;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_emoji, parent, false);
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        String emoji = getItem(position);
        TextView text = holder.text;
        text.setText(emoji);
        // TalkBack announces the localized category plus the glyph itself.
        text.setContentDescription(text.getContext().getString(R.string.emoji_cell_cd, emoji));
        text.setOnClickListener(v -> listener.onEmojiClick(emoji));
    }

    @Override
    public void onViewRecycled(@NonNull Holder holder) {
        super.onViewRecycled(holder);
        holder.text.setOnClickListener(null);
    }

    public static final class Holder extends RecyclerView.ViewHolder {
        public final TextView text;

        public Holder(@NonNull View itemView) {
            super(itemView);
            text = itemView.findViewById(R.id.emojiText);
        }
    }
}
