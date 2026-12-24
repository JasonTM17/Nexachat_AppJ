package com.nexachat.feature.chat.sticker.adapter;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.bumptech.glide.Glide;
import com.nexachat.R;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.chat.sticker.model.StickerCatalog;
import com.nexachat.feature.chat.sticker.model.StickerPack;
/**
 * The sticker grid inside {@link StickerPickerView}: fixed 72dp cells, one
 * catalog sticker per cell, loaded from the bundled WebP assets. A missing
 * asset degrades to the sticker-outline icon instead of a broken image.
 */
public final class StickerAdapter extends ListAdapter<SharedContent.Sticker, StickerAdapter.Holder> {

    public interface OnStickerClickListener {
        void onStickerClick(@NonNull SharedContent.Sticker sticker);
    }

    private static final DiffUtil.ItemCallback<SharedContent.Sticker> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull SharedContent.Sticker oldItem,
                        @NonNull SharedContent.Sticker newItem) {
                    return oldItem.getPackId().equals(newItem.getPackId())
                            && oldItem.getStickerId().equals(newItem.getStickerId());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull SharedContent.Sticker oldItem,
                        @NonNull SharedContent.Sticker newItem) {
                    return oldItem.equals(newItem);
                }
            };

    private final OnStickerClickListener listener;

    public StickerAdapter(@NonNull OnStickerClickListener listener) {
        super(DIFF);
        this.listener = listener;
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_sticker, parent, false);
        return new Holder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        SharedContent.Sticker sticker = getItem(position);
        ImageView image = holder.image;
        Context context = image.getContext();
        StickerPack pack = StickerCatalog.findPack(sticker.getPackId());
        String packName = pack != null
                ? context.getString(pack.getNameRes())
                : sticker.getPackId();
        // Every tile in the pack would otherwise announce the same pack name;
        // the grid position lets TalkBack tell one sticker from another.
        image.setContentDescription(context.getString(
                R.string.sticker_grid_content_description,
                packName, position + 1, Math.max(getItemCount(), position + 1)));
        image.setImageDrawable(null);
        Glide.with(image)
                .load(StickerCatalog.stickerAssetPath(sticker.getPackId(), sticker.getStickerId()))
                .error(R.drawable.ic_sticker_24)
                .into(image);
        image.setOnClickListener(v -> listener.onStickerClick(sticker));
    }

    /** Static WebP needs no scroll-idle gating; just drop the image on recycle. */
    @Override
    public void onViewRecycled(@NonNull Holder holder) {
        super.onViewRecycled(holder);
        Glide.with(holder.image).clear(holder.image);
        holder.image.setImageDrawable(null);
        holder.image.setOnClickListener(null);
    }

    public static final class Holder extends RecyclerView.ViewHolder {
        public final ImageView image;

        public Holder(@NonNull View itemView) {
            super(itemView);
            image = itemView.findViewById(R.id.stickerImage);
        }
    }
}
