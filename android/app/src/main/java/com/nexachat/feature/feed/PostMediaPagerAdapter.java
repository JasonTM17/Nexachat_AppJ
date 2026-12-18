package com.nexachat.feature.feed;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.bumptech.glide.Glide;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.ui.ReactionPicker;
import java.util.List;

/** Horizontal multi-photo carousel adapter used inside Feed cards when a post has 2-10 images. */
final class PostMediaPagerAdapter extends RecyclerView.Adapter<PostMediaPagerAdapter.PhotoHolder> {

    interface InteractionListener {
        void onPhotoTap(int position);
        void onPhotoDoubleTap();
    }

    private List<FeedRepository.Image> images = List.of();
    private InteractionListener listener;
    private ReactionPicker picker;

    void submitImages(
            @NonNull List<FeedRepository.Image> next,
            @NonNull ReactionPicker picker,
            @NonNull InteractionListener listener) {
        int oldCount = images.size();
        images = List.copyOf(next);
        this.picker = picker;
        this.listener = listener;
        // Each surviving page must use the new post's reaction picker and double-tap callback,
        // even when two posts share an image. The caller restores the current page immediately.
        int common = Math.min(oldCount, images.size());
        if (common > 0) notifyItemRangeChanged(0, common);
        if (oldCount > common) notifyItemRangeRemoved(common, oldCount - common);
        if (images.size() > common) notifyItemRangeInserted(common, images.size() - common);
    }

    @NonNull
    @Override
    public PhotoHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_feed_carousel_image, parent, false);
        return new PhotoHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull PhotoHolder holder, int position) {
        FeedRepository.Image item = images.get(position);
        String url = AppConfig.absoluteMediaUrl(item.url());
        if (url != null) {
            Glide.with(holder.image)
                    .load(url)
                    .placeholder(R.drawable.bg_message_image)
                    .centerCrop()
                    .into(holder.image);
        } else {
            Glide.with(holder.image).clear(holder.image);
            holder.image.setImageResource(R.drawable.bg_message_image);
        }
        holder.image.setOnClickListener(v -> {
            int index = holder.getBindingAdapterPosition();
            if (index != RecyclerView.NO_POSITION) listener.onPhotoTap(index);
        });
        picker.bindMedia(holder.image, listener::onPhotoDoubleTap);
    }

    @Override
    public void onViewRecycled(@NonNull PhotoHolder holder) {
        ReactionPicker.unbindLongPress(holder.image);
        holder.image.setOnClickListener(null);
        super.onViewRecycled(holder);
    }

    @Override
    public int getItemCount() {
        return images.size();
    }

    static final class PhotoHolder extends RecyclerView.ViewHolder {
        final ImageView image;

        PhotoHolder(@NonNull View itemView) {
            super(itemView);
            image = (ImageView) itemView;
        }
    }
}
