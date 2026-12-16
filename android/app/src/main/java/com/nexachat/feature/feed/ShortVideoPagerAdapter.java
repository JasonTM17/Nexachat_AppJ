package com.nexachat.feature.feed;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.ui.ReactionPicker;

/**
 * Vertical {@link androidx.viewpager2.widget.ViewPager2} adapter for Short Video / Reels.
 * Shares one active {@link FeedVideoController} attached strictly to the centered active page.
 */
@OptIn(markerClass = UnstableApi.class)
final class ShortVideoPagerAdapter extends ListAdapter<FeedRepository.Post, ShortVideoPagerAdapter.ReelPageHolder> {

    interface PageCallback {
        void onReaction(@NonNull FeedRepository.Post post, @NonNull String emoji);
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
    private boolean immersiveMode;
    @Nullable private ReelPageHolder activeHolder;
    /** Refits the active page whenever the bound player reports a new video size. */
    private final Player.Listener videoSizeListener = new Player.Listener() {
        @Override
        public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
            fitActiveVideo();
        }
    };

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

    void setImmersiveMode(boolean immersive) {
        this.immersiveMode = immersive;
    }

    /**
     * Applies fill-vs-fit to the active ViewHolder's bound {@link PlayerView}. The
     * fragment-level {@code clipPlayer} is never attached to the shared player, so
     * resizing must happen on the page that actually owns it.
     */
    void fitActiveVideo() {
        ReelPageHolder holder = activeHolder;
        if (holder == null || !immersiveMode) {
            return;
        }
        Player player = holder.playerView.getPlayer();
        if (player == null) {
            return;
        }
        VideoSize video = player.getVideoSize();
        boolean fill = ShortVideoStage.canFillPortrait(
                holder.playerView.getWidth(), holder.playerView.getHeight(),
                video.width, video.height, video.pixelWidthHeightRatio);
        holder.playerView.setResizeMode(fill
                ? AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                : AspectRatioFrameLayout.RESIZE_MODE_FIT);
    }

    @NonNull
    @Override
    public ReelPageHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_short_video_page, parent, false);
        return new ReelPageHolder(view);
    }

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
                activeHolder = holder;
                fitActiveVideo();
                Player player = holder.playerView.getPlayer();
                if (player != null) {
                    player.removeListener(videoSizeListener);
                    player.addListener(videoSizeListener);
                }
            }
        } else if (activeHolder == holder) {
            activeHolder = null;
        }
        ReactionPicker picker = ReactionPicker.bind(holder.itemView,
                emoji -> FeedRules.hasReaction(post.reactions(), emoji),
                emoji -> pageCallback.onReaction(post, emoji), null);
        picker.offerRemoval(FeedRules.removalOnlyEmoji(post.reactions()));
        holder.itemView.setOnClickListener(v -> holder.playPause.performClick());
        picker.bindLongPress(holder.playPause);
        picker.bindMedia(holder.itemView, () -> {
            showHeartBurst(holder.heartBurst);
            pageCallback.onReaction(post, "❤️");
        });
    }

    @Override
    public void onViewDetachedFromWindow(@NonNull ReelPageHolder holder) {
        detachActiveHolder(holder);
        videoController.onRecycled(holder, holder.playerView);
        super.onViewDetachedFromWindow(holder);
    }

    @Override
    public void onViewRecycled(@NonNull ReelPageHolder holder) {
        detachActiveHolder(holder);
        videoController.onRecycled(holder, holder.playerView);
        ReactionPicker.clear(holder.itemView);
        super.onViewRecycled(holder);
    }

    private void detachActiveHolder(@NonNull ReelPageHolder holder) {
        Player player = holder.playerView.getPlayer();
        if (player != null) {
            player.removeListener(videoSizeListener);
        }
        if (activeHolder == holder) {
            activeHolder = null;
        }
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
