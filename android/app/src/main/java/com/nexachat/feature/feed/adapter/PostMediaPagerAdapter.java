package com.nexachat.feature.feed.adapter;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;
import com.bumptech.glide.Glide;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.ui.support.ReactionPicker;
import java.util.List;
import java.util.Objects;
import com.nexachat.feature.feed.repository.FeedRepository;
/** Horizontal multi-photo carousel adapter used inside Feed cards when a post has 2-10 images. */
public final class PostMediaPagerAdapter extends RecyclerView.Adapter<PostMediaPagerAdapter.PhotoHolder> {

    public interface InteractionListener {
        void onPhotoTap(int position);
        void onPhotoDoubleTap();
    }

    private List<FeedRepository.Image> images = List.of();
    private InteractionListener listener;
    private ReactionPicker picker;
    private final Runnable doubleTapRunner = () -> {
        if (listener != null) listener.onPhotoDoubleTap();
    };

    public void submitImages(
            @NonNull List<FeedRepository.Image> next,
            @NonNull ReactionPicker picker,
            @NonNull InteractionListener listener) {
        // Unchanged payload for the same picker and interaction owner is a no-op:
        // no page notifications and no per-page Glide reloads.
        if (sameSubmission(images, this.picker, this.listener, next, picker, listener)) {
            return;
        }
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

    /** True when the same images, picker and interaction listener are already bound. */
    public static boolean sameSubmission(
            @NonNull List<FeedRepository.Image> current,
            @Nullable ReactionPicker currentPicker,
            @Nullable InteractionListener currentListener,
            @NonNull List<FeedRepository.Image> next,
            @NonNull ReactionPicker picker,
            @NonNull InteractionListener listener) {
        return currentPicker == picker && currentListener == listener && current.equals(next);
    }

    @NonNull
    @Override
    public PhotoHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_feed_carousel_image, parent, false);
        PhotoHolder holder = new PhotoHolder(view);
        holder.image.setOnClickListener(v -> {
            int index = holder.getBindingAdapterPosition();
            if (index != RecyclerView.NO_POSITION && listener != null) listener.onPhotoTap(index);
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull PhotoHolder holder, int position) {
        FeedRepository.Image item = images.get(position);
        String url = AppConfig.absoluteMediaUrl(item.url());
        if (!holder.hasBound || !Objects.equals(holder.boundUrl, url)) {
            holder.hasBound = true;
            holder.boundUrl = url;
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
        }
        if (picker != null) picker.bindMedia(holder.image, doubleTapRunner);
    }

    @Override
    public void onViewRecycled(@NonNull PhotoHolder holder) {
        ReactionPicker.unbindLongPress(holder.image);
        holder.hasBound = false;
        holder.boundUrl = null;
        super.onViewRecycled(holder);
    }

    @Override
    public int getItemCount() {
        return images.size();
    }

    public static final class PhotoHolder extends RecyclerView.ViewHolder {
        public final ImageView image;
        @Nullable public String boundUrl;
        public boolean hasBound;

        public PhotoHolder(@NonNull View itemView) {
            super(itemView);
            image = (ImageView) itemView;
        }
    }
}
