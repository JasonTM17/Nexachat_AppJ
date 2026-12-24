package com.nexachat.feature.feed.adapter;

import android.animation.ValueAnimator;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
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
import com.nexachat.core.ui.support.ReactionPicker;
import java.util.HashMap;
import java.util.Map;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.model.ShortVideoPlayerPool;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.ui.ShortVideoStage;
/**
 * Vertical {@link androidx.viewpager2.widget.ViewPager2} adapter for Short Video / Reels.
 * Each page is bound to its own pooled player from {@link ShortVideoPlayerPool} instead of
 * sharing one player: the active page plays, adjacent pages show a primed paused frame, and
 * page changes never trigger a full rebind.
 */
@OptIn(markerClass = UnstableApi.class)
public final class ShortVideoPagerAdapter extends ListAdapter<FeedRepository.Post, ShortVideoPagerAdapter.ReelPageHolder> {

    public interface PageCallback {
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

    private final ShortVideoPlayerPool playerPool;
    private final ImageButton sharedMuteButton;
    private final PageCallback pageCallback;
    private final Map<String, ReelPageHolder> boundHolders = new HashMap<>();
    @Nullable private String activePostId;
    private boolean immersiveMode;
    @Nullable private ReelPageHolder activeHolder;
    @Nullable private Player listenedPlayer;
    /** Refits the active page whenever the bound player reports a new video size. */
    private final Player.Listener videoSizeListener = new Player.Listener() {
        @Override
        public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
            fitActiveVideo();
        }
    };

    public ShortVideoPagerAdapter(
            @NonNull ShortVideoPlayerPool playerPool,
            @NonNull ImageButton sharedMuteButton,
            @NonNull PageCallback pageCallback) {
        super(DIFF);
        this.playerPool = playerPool;
        this.sharedMuteButton = sharedMuteButton;
        this.pageCallback = pageCallback;
    }

    public void setActivePostId(@Nullable String postId) {
        activePostId = postId;
        // Always refresh: a resumed/rebound page can attach a fresh player instance whose
        // video-size listener and fill/fit mode must be wired even when the id did not change.
        refreshActiveHolder();
    }

    public void setImmersiveMode(boolean immersive) {
        this.immersiveMode = immersive;
    }

    private void refreshActiveHolder() {
        detachActiveHolder();
        ReelPageHolder holder = activePostId == null ? null : boundHolders.get(activePostId);
        if (holder != null) {
            bindActiveHolder(holder);
        }
    }

    private void detachActiveHolder() {
        if (listenedPlayer != null) {
            removeVideoSizeListener(listenedPlayer);
            listenedPlayer = null;
        }
        activeHolder = null;
    }

    private void bindActiveHolder(@NonNull ReelPageHolder holder) {
        if (activeHolder != null && activeHolder != holder) {
            detachActiveHolder();
        }
        activeHolder = holder;
        Player player = holder.playerView.getPlayer();
        if (listenedPlayer != player) {
            if (listenedPlayer != null) {
                removeVideoSizeListener(listenedPlayer);
            }
            listenedPlayer = player;
            if (player != null) {
                player.addListener(videoSizeListener);
            }
        }
        fitActiveVideo();
        // First bind can run before the page has been measured; refit once layout has a size.
        if (holder.playerView.getWidth() == 0) {
            holder.playerView.post(this::fitActiveVideo);
        }
    }

    private void removeVideoSizeListener(@NonNull Player player) {
        try {
            player.removeListener(videoSizeListener);
        } catch (RuntimeException ignored) {
            // A pooled player may already have been released while its page was being recycled.
        }
    }

    /** Opens the reaction picker anchored on the active clip page (long-press on the like rail). */
    public boolean openReactionPicker() {
        ReelPageHolder holder = activeHolder;
        if (holder == null || !holder.itemView.isAttachedToWindow()) {
            return false;
        }
        return holder.itemView.performLongClick();
    }

    /**
     * Applies fill-vs-fit to the active ViewHolder's bound {@link PlayerView}. The
     * fragment-level {@code clipPlayer} is never attached to a pooled player, so
     * resizing must happen on the page that actually owns it.
     */
    public void fitActiveVideo() {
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
        int mode = fill
                ? AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                : AspectRatioFrameLayout.RESIZE_MODE_FIT;
        if (holder.resizeMode != mode) {
            holder.resizeMode = mode;
            holder.playerView.setResizeMode(mode);
        }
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
        if (!post.id().equals(holder.boundPostId)) {
            releaseHolderBinding(holder);
            holder.boundPostId = post.id();
            boundHolders.put(post.id(), holder);
        }
        if (url != null) {
            boolean active = post.id().equals(activePostId);
            playerPool.bindPage(
                    holder,
                    post.id(),
                    url,
                    active,
                    holder.itemView,
                    holder.playerView,
                    holder.playPause,
                    holder.buffering,
                    holder.errorOverlay,
                    holder.retry);
            if (active) {
                bindActiveHolder(holder);
            }
        } else if (activeHolder == holder) {
            detachActiveHolder();
        }
        ReactionPicker picker = ReactionPicker.bind(holder.itemView,
                emoji -> FeedRules.hasReaction(post.reactions(), emoji),
                emoji -> pageCallback.onReaction(post, emoji), null);
        picker.offerRemoval(FeedRules.removalOnlyEmoji(post.reactions()));
        holder.itemView.setOnClickListener(v -> holder.playPause.performClick());
        picker.bindLongPress(holder.playPause);
        picker.bindMedia(holder.itemView, () -> {
            showHeartBurst(holder.heartBurst);
            if (!FeedRules.hasReaction(post.reactions(), "❤️")) {
                pageCallback.onReaction(post, "❤️");
            }
        });
    }

    @Override
    public void onViewAttachedToWindow(@NonNull ReelPageHolder holder) {
        super.onViewAttachedToWindow(holder);
        if (holder.boundPostId != null && holder.boundPostId.equals(activePostId)
                && holder.playerView.getPlayer() != null) {
            bindActiveHolder(holder);
        }
    }

    @Override
    public void onViewDetachedFromWindow(@NonNull ReelPageHolder holder) {
        if (holder == activeHolder) {
            detachActiveHolder();
        }
        super.onViewDetachedFromWindow(holder);
    }

    @Override
    public void onViewRecycled(@NonNull ReelPageHolder holder) {
        releaseHolderBinding(holder);
        ReactionPicker.clear(holder.itemView);
        super.onViewRecycled(holder);
    }

    private void releaseHolderBinding(@NonNull ReelPageHolder holder) {
        if (activeHolder == holder) {
            detachActiveHolder();
        }
        holder.resizeMode = -1;
        if (holder.boundPostId != null) {
            boundHolders.remove(holder.boundPostId, holder);
            playerPool.unregisterHolder(holder);
            holder.boundPostId = null;
        }
    }

    private static void showHeartBurst(@NonNull ImageView heart) {
        heart.animate().cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            heart.setAlpha(0f);
            return;
        }
        heart.setScaleX(0.3f);
        heart.setScaleY(0.3f);
        heart.setRotation(-12f);
        heart.setAlpha(0f);
        heart.animate()
                .alpha(1f)
                .scaleX(1.25f)
                .scaleY(1.25f)
                .rotation(0f)
                .setDuration(140L)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> heart.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(90L)
                        .withEndAction(() -> heart.animate()
                                .alpha(0f)
                                .scaleX(1.35f)
                                .scaleY(1.35f)
                                .setStartDelay(220L)
                                .setDuration(240L)
                                .start())
                        .start())
                .start();
    }

    public static final class ReelPageHolder extends RecyclerView.ViewHolder {
        public final PlayerView playerView;
        public final ImageButton playPause;
        public final ProgressBar buffering;
        public final ImageView heartBurst;
        public final View errorOverlay;
        public final MaterialButton retry;
        @Nullable public String boundPostId;
        public int resizeMode = -1;

        public ReelPageHolder(@NonNull View itemView) {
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
