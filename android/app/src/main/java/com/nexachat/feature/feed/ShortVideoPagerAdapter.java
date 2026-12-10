package com.nexachat.feature.feed;

import android.annotation.SuppressLint;
import android.view.GestureDetector;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;

/**
 * Vertical {@link androidx.viewpager2.widget.ViewPager2} adapter for Short Video / Reels.
 * Shares one active {@link FeedVideoController} attached strictly to the centered active page.
 */
final class ShortVideoPagerAdapter extends ListAdapter<FeedRepository.Post, ShortVideoPagerAdapter.ReelPageHolder> {

    interface PageCallback {
        void onDoubleTapLike(@NonNull FeedRepository.Post post);
    }

    private static final DiffUtil.ItemCallback<FeedRepository.Post> DIFF =
            new DiffUtil.ItemCallback<>() {
                @Override
                public boolean areItemsTheSame(
                        @NonNull FeedRepository.Post a, @NonNull FeedRepository.Post b) {
                    return a.id().equals(b.id());
                }

                @Override
                public boolean areContentsTheSame(
                        @NonNull FeedRepository.Post a, @NonNull FeedRepository.Post b) {
                    return a.equals(b);
                }
            };

    private final FeedVideoController videoController;
    private final ImageButton sharedMuteButton;
    private final PageCallback pageCallback;
    @Nullable private String activePostId;

    ShortVideoPagerAdapter(
            @NonNull FeedVideoController videoController,
            @NonNull ImageButton sharedMuteButton,
            @NonNull PageCallback pageCallback) {
        super(DIFF);
        this.videoController = videoController;
        this.sharedMuteButton = sharedMuteButton;
        this.pageCallback = pageCallback;
    }

    void setActivePostId(@Nullable String postId) {
        this.activePostId = postId;
    }

    @NonNull
    @Override
    public ReelPageHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_short_video_page, parent, false);
        return new ReelPageHolder(view);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public void onBindViewHolder(@NonNull ReelPageHolder holder, int position) {
        FeedRepository.Post post = getItem(position);
        String url = post.video() == null ? null : AppConfig.absoluteMediaUrl(post.video().url());
        if (url != null) {
            videoController.bind(
                    holder,
                    post.id(),
                    url,
                    holder.itemView,
                    holder.playerView,
                    holder.playPause,
                    sharedMuteButton,
                    holder.buffering,
                    holder.errorOverlay,
                    holder.retry);
            if (post.id().equals(activePostId)) {
                videoController.autoplayPreservingAudio(
                        holder,
                        post.id(),
                        url,
                        holder.playerView,
                        holder.playPause,
                        sharedMuteButton,
                        holder.buffering,
                        holder.errorOverlay);
            }
        }
        GestureDetector detector = new GestureDetector(
                holder.itemView.getContext(),
                new GestureDetector.SimpleOnGestureListener() {
                    @Override
                    public boolean onDown(@NonNull MotionEvent e) {
                        return true;
                    }

                    @Override
                    public boolean onSingleTapConfirmed(@NonNull MotionEvent e) {
                        holder.playPause.performClick();
                        return true;
                    }

                    @Override
                    public boolean onDoubleTap(@NonNull MotionEvent e) {
                        showHeartBurst(holder.heartBurst);
                        pageCallback.onDoubleTapLike(post);
                        return true;
                    }
                });
        holder.itemView.setOnTouchListener((v, event) -> detector.onTouchEvent(event));
    }

    @Override
    public void onViewDetachedFromWindow(@NonNull ReelPageHolder holder) {
        videoController.onRecycled(holder, holder.playerView);
        super.onViewDetachedFromWindow(holder);
    }

    @Override
    public void onViewRecycled(@NonNull ReelPageHolder holder) {
        videoController.onRecycled(holder, holder.playerView);
        holder.itemView.setOnTouchListener(null);
        super.onViewRecycled(holder);
    }

    private static void showHeartBurst(@NonNull ImageView heart) {
        heart.animate().cancel();
        heart.setScaleX(0.4f);
        heart.setScaleY(0.4f);
        heart.setAlpha(0f);
        heart.animate()
                .alpha(0.95f)
                .scaleX(1.15f)
                .scaleY(1.15f)
                .setDuration(180L)
                .withEndAction(() -> heart.animate()
                        .alpha(0f)
                        .scaleX(1.35f)
                        .scaleY(1.35f)
                        .setStartDelay(220L)
                        .setDuration(220L)
                        .start())
                .start();
    }

    static final class ReelPageHolder extends RecyclerView.ViewHolder {
        final PlayerView playerView;
        final ImageButton playPause;
        final ProgressBar buffering;
        final ImageView heartBurst;
        final View errorOverlay;
        final MaterialButton retry;

        ReelPageHolder(@NonNull View itemView) {
            super(itemView);
            playerView = itemView.findViewById(R.id.reelPagePlayer);
            playPause = itemView.findViewById(R.id.reelPagePlayPause);
            buffering = itemView.findViewById(R.id.reelPageBuffering);
            heartBurst = itemView.findViewById(R.id.reelPageHeartBurst);
            errorOverlay = itemView.findViewById(R.id.reelPageError);
            retry = itemView.findViewById(R.id.reelPageRetry);
        }
    }
}
