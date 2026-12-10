package com.nexachat.feature.feed;

import android.annotation.SuppressLint;
import android.view.GestureDetector;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.bumptech.glide.Glide;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import java.util.List;

/** Horizontal multi-photo carousel adapter used inside Feed cards when a post has 2-10 images. */
final class PostMediaPagerAdapter extends RecyclerView.Adapter<PostMediaPagerAdapter.PhotoHolder> {

    interface InteractionListener {
        void onPhotoTap(int position);
        void onPhotoDoubleTap();
    }

    private List<FeedRepository.Image> images = List.of();
    private InteractionListener listener;

    void submitImages(
            @NonNull List<FeedRepository.Image> next,
            @NonNull InteractionListener listener) {
        this.images = next;
        this.listener = listener;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public PhotoHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_feed_carousel_image, parent, false);
        return new PhotoHolder(view);
    }

    @SuppressLint("ClickableViewAccessibility")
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
        }
        GestureDetector detector = new GestureDetector(
                holder.itemView.getContext(),
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                        if (listener != null) {
                            listener.onPhotoTap(holder.getBindingAdapterPosition());
                        }
                        return true;
                    }

                    @Override
                    public boolean onDoubleTap(@NonNull MotionEvent e) {
                        if (listener != null) {
                            listener.onPhotoDoubleTap();
                        }
                        return true;
                    }
                });
        holder.image.setOnTouchListener((v, event) -> {
            detector.onTouchEvent(event);
            return true;
        });
    }

    @Override
    public void onViewRecycled(@NonNull PhotoHolder holder) {
        holder.image.setOnTouchListener(null);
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
