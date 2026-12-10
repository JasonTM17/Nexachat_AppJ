package com.nexachat.feature.feed;

import android.content.Context;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.annotation.VisibleForTesting;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Timeline;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import com.google.android.material.button.MaterialButton;
import com.nexachat.R;
import java.util.function.Consumer;
import okhttp3.OkHttpClient;

/**
 * Single-instance Media3 ExoPlayer controller shared across feed video cards.
 * Ensures at most one active video streams at a time, uses authenticated HTTP 206 Range
 * requests via {@link OkHttpMediaDataSource}, and releases cleanly on pause/destroy.
 */
@OptIn(markerClass = UnstableApi.class)
public final class FeedVideoController {

    private static final class ActiveSlot {
        final Object holderKey;
        final PlayerView playerView;
        final ImageButton playPause;
        final ImageButton mute;
        final ProgressBar buffering;
        final View errorOverlay;

        ActiveSlot(
                Object holderKey,
                PlayerView playerView,
                ImageButton playPause,
                ImageButton mute,
                ProgressBar buffering,
                View errorOverlay) {
            this.holderKey = holderKey;
            this.playerView = playerView;
            this.playPause = playPause;
            this.mute = mute;
            this.buffering = buffering;
            this.errorOverlay = errorOverlay;
        }
    }

    interface PlayerGateway {
        @Nullable Player asMedia3Player();
        void setMediaUrl(@NonNull String url, @NonNull String mediaId);
        void setFirstFrameListener(@NonNull Consumer<String> listener);
        void setMuted(boolean muted);
        void setPlayWhenReady(boolean playWhenReady);
        void prepare();
        void play();
        void pause();
        void stop();
        void clearMediaItems();
        void seekTo(long positionMs);
        boolean isPlaying();
        int getPlaybackState();
        long getCurrentPositionMs();
        long getDurationMs();
        void setLooping(boolean looping);
        void release();
    }

    interface PlayerFactory {
        @NonNull PlayerGateway create(@NonNull Player.Listener listener);
    }

    interface MediaAccessListener {
        void onMediaReady(@NonNull String postId);
        void onMediaError(@NonNull String postId, boolean accessDenied);
    }

    private final Context appContext;
    private final PlayerFactory playerFactory;
    @Nullable private PlayerGateway player;
    @Nullable private String activePostId;
    @Nullable private String activeMediaId;
    @Nullable private ActiveSlot activeSlot;
    @Nullable private MediaAccessListener mediaAccessListener;
    @Nullable private View tapToPauseSurface;
    private boolean muted;
    private boolean looping;
    private boolean hasError;
    private long playbackGeneration;
    private boolean renderedFirstFrame;

    public FeedVideoController(@NonNull Context context, @NonNull OkHttpClient okHttpClient) {
        this(context.getApplicationContext(), createExoPlayerFactory(context.getApplicationContext(), okHttpClient));
    }

    @VisibleForTesting
    FeedVideoController(@NonNull Context context, @NonNull PlayerFactory playerFactory) {
        Context resolved = context.getApplicationContext();
        this.appContext = resolved != null ? resolved : context;
        this.playerFactory = playerFactory;
    }

    private static PlayerFactory createExoPlayerFactory(
            @NonNull Context appContext, @NonNull OkHttpClient okHttpClient) {
        return listener -> {
            androidx.media3.datasource.DataSource.Factory dataSourceFactory =
                    FeedMediaCache.createDataSourceFactory(appContext, okHttpClient);
            AudioAttributes audioAttributes = new AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build();
            ExoPlayer exoPlayer = new ExoPlayer.Builder(appContext)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory))
                    .setAudioAttributes(audioAttributes, false)
                    .build();
            exoPlayer.addListener(listener);
            return new ExoPlayerGateway(exoPlayer);
        };
    }

    private static final class ExoPlayerGateway implements PlayerGateway {
        private final ExoPlayer exoPlayer;
        private long mediaSelectedAtMs;

        ExoPlayerGateway(ExoPlayer exoPlayer) {
            this.exoPlayer = exoPlayer;
        }

        @Override public Player asMedia3Player() { return exoPlayer; }
        @Override public void setMediaUrl(@NonNull String url, @NonNull String mediaId) {
            mediaSelectedAtMs = SystemClock.elapsedRealtime();
            exoPlayer.setMediaItem(new MediaItem.Builder().setUri(url).setMediaId(mediaId).build());
        }
        @Override public void setFirstFrameListener(@NonNull Consumer<String> listener) {
            exoPlayer.addAnalyticsListener(new AnalyticsListener() {
                @Override public void onRenderedFirstFrame(@NonNull EventTime time, @NonNull Object output,
                                                           long renderTimeMs) {
                    // Analytics may fall back to the current timeline for an untracked old renderer event.
                    if (time.mediaPeriodId == null || renderTimeMs < mediaSelectedAtMs
                            || time.windowIndex < 0 || time.windowIndex >= time.timeline.getWindowCount()) return;
                    listener.accept(time.timeline.getWindow(time.windowIndex, new Timeline.Window()).mediaItem.mediaId);
                }
            });
        }
        @Override public void setMuted(boolean muted) {
            // A silent autoplay must not interrupt audio from another app.
            if (muted) {
                exoPlayer.setVolume(0f);
            }
            exoPlayer.setAudioAttributes(exoPlayer.getAudioAttributes(), !muted);
            if (!muted) {
                exoPlayer.setVolume(1f);
            }
        }
        @Override public void setPlayWhenReady(boolean playWhenReady) { exoPlayer.setPlayWhenReady(playWhenReady); }
        @Override public void prepare() { exoPlayer.prepare(); }
        @Override public void play() { exoPlayer.play(); }
        @Override public void pause() { exoPlayer.pause(); }
        @Override public void stop() { exoPlayer.stop(); }
        @Override public void clearMediaItems() { exoPlayer.clearMediaItems(); }
        @Override public void seekTo(long positionMs) { exoPlayer.seekTo(positionMs); }
        @Override public boolean isPlaying() { return exoPlayer.isPlaying(); }
        @Override public int getPlaybackState() { return exoPlayer.getPlaybackState(); }
        @Override public long getCurrentPositionMs() { return Math.max(0L, exoPlayer.getCurrentPosition()); }
        @Override public long getDurationMs() {
            long dur = exoPlayer.getDuration();
            return dur == C.TIME_UNSET || dur < 0L ? 0L : dur;
        }
        @Override public void setLooping(boolean looping) {
            exoPlayer.setRepeatMode(looping ? Player.REPEAT_MODE_ONE : Player.REPEAT_MODE_OFF);
        }
        @Override public void release() { exoPlayer.release(); }
    }

    public void bind(
            @NonNull Object holderKey,
            @NonNull String postId,
            @NonNull String absoluteUrl,
            @NonNull View container,
            @NonNull PlayerView playerView,
            @NonNull ImageButton playPause,
            @NonNull ImageButton mute,
            @NonNull ProgressBar buffering,
            @NonNull View errorOverlay,
            @NonNull MaterialButton retry) {
        container.setClipToOutline(true);
        boolean isActive = postId.equals(activePostId);
        if (isActive && player != null) {
            if (activeSlot != null && activeSlot.playerView != playerView) {
                activeSlot.playerView.setPlayer(null);
            }
            activeSlot = new ActiveSlot(holderKey, playerView, playPause, mute, buffering, errorOverlay);
            playerView.setPlayer(player.asMedia3Player());
            syncActiveUi();
        } else {
            boolean waitingOnSameSurface = tapToPauseSurface == container && activePostId == null
                    && activeSlot != null && activeSlot.playerView == playerView;
            if (!waitingOnSameSurface && activeSlot != null && activeSlot.holderKey == holderKey) {
                if (player != null) {
                    player.pause();
                }
                activeSlot = null;
            }
            if (!waitingOnSameSurface) playerView.setPlayer(null);
            renderIdleUi(playPause, mute, buffering, errorOverlay);
        }

        View.OnClickListener togglePlay = ignored -> onPlayPauseClicked(
                holderKey, postId, absoluteUrl, playerView, playPause, mute, buffering, errorOverlay);
        playPause.setOnClickListener(togglePlay);
        container.setOnClickListener(togglePlay);
        mute.setOnClickListener(ignored -> toggleMute(mute));
        retry.setOnClickListener(ignored -> startPlayback(
                holderKey, postId, absoluteUrl, playerView, playPause, mute, buffering, errorOverlay));
    }

    public void onRecycled(@NonNull Object holderKey, @NonNull PlayerView playerView) {
        playerView.setPlayer(null);
        if (activeSlot != null && activeSlot.holderKey == holderKey) {
            if (player != null) {
                player.pause();
            }
            activeSlot = null;
        }
    }

    @Nullable
    public String getActivePostId() {
        return activePostId;
    }

    public void stopPost(@NonNull String postId) {
        if (!postId.equals(activePostId)) {
            return;
        }
        if (activeSlot != null) {
            activeSlot.playerView.setPlayer(null);
            renderIdleUi(activeSlot.playPause, activeSlot.mute,
                    activeSlot.buffering, activeSlot.errorOverlay);
            activeSlot = null;
        }
        if (player != null) {
            player.stop();
            player.clearMediaItems();
        }
        activePostId = null;
        activeMediaId = null;
        hasError = false;
    }

    /** Drop the old short while retaining its player view and surface for the next authorized item. */
    void prepareForNextShort() {
        if (activePostId == null || player == null) return;
        activePostId = null;
        activeMediaId = null;
        hasError = false;
        player.pause();
        player.stop();
        player.clearMediaItems();
    }

    /** Autoplays muted video in the feed if not already playing another holder or errored. */
    public void autoplayIfNeeded(
            @NonNull Object holderKey,
            @NonNull String postId,
            @NonNull String absoluteUrl,
            @NonNull PlayerView playerView,
            @NonNull ImageButton playPause,
            @NonNull ImageButton mute,
            @NonNull ProgressBar buffering,
            @NonNull View errorOverlay) {
        if (postId.equals(activePostId)) {
            return;
        }
        setMuted(true);
        startPlayback(holderKey, postId, absoluteUrl, playerView, playPause, mute, buffering, errorOverlay);
    }

    /** Autoplays an active reel while preserving the user's current mute preference across swipes. */
    public void autoplayPreservingAudio(
            @NonNull Object holderKey,
            @NonNull String postId,
            @NonNull String absoluteUrl,
            @NonNull PlayerView playerView,
            @NonNull ImageButton playPause,
            @NonNull ImageButton mute,
            @NonNull ProgressBar buffering,
            @NonNull View errorOverlay) {
        if (postId.equals(activePostId)) {
            return;
        }
        startPlayback(holderKey, postId, absoluteUrl, playerView, playPause, mute, buffering, errorOverlay);
    }

    /** Repeats the active short clip seamlessly via {@link Player#REPEAT_MODE_ONE}. */
    public void setLooping(boolean enabled) {
        this.looping = enabled;
        if (player != null) {
            player.setLooping(enabled);
        }
    }

    public long getCurrentPositionMs() {
        return player == null ? 0L : player.getCurrentPositionMs();
    }

    public long getDurationMs() {
        return player == null ? 0L : player.getDurationMs();
    }

    public void seekToPositionMs(long positionMs) {
        if (player != null) {
            player.seekTo(Math.max(0L, positionMs));
        }
    }

    public void pause() {
        if (player != null) {
            player.pause();
        }
        syncActiveUi();
    }

    public void release() {
        if (activeSlot != null) {
            activeSlot.playerView.setPlayer(null);
            activeSlot = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        activePostId = null;
        activeMediaId = null;
        hasError = false;
    }

    private void onPlayPauseClicked(
            Object holderKey,
            String postId,
            String absoluteUrl,
            PlayerView playerView,
            ImageButton playPause,
            ImageButton mute,
            ProgressBar buffering,
            View errorOverlay) {
        if (postId.equals(activePostId) && player != null && !hasError) {
            if (player.isPlaying()) {
                player.pause();
            } else {
                if (player.getPlaybackState() == Player.STATE_ENDED) {
                    player.seekTo(0L);
                }
                player.play();
            }
            syncActiveUi();
            return;
        }
        startPlayback(holderKey, postId, absoluteUrl, playerView, playPause, mute, buffering, errorOverlay);
    }

    private void startPlayback(
            Object holderKey,
            String postId,
            String absoluteUrl,
            PlayerView playerView,
            ImageButton playPause,
            ImageButton mute,
            ProgressBar buffering,
            View errorOverlay) {
        if (activeSlot != null && activeSlot.holderKey != holderKey) {
            activeSlot.playerView.setPlayer(null);
            renderIdleUi(activeSlot.playPause, activeSlot.mute,
                    activeSlot.buffering, activeSlot.errorOverlay);
        }
        PlayerGateway exo = ensurePlayer();
        activePostId = postId;
        String mediaId = Long.toString(++playbackGeneration);
        activeMediaId = mediaId;
        renderedFirstFrame = false;
        hasError = false;
        activeSlot = new ActiveSlot(holderKey, playerView, playPause, mute, buffering, errorOverlay);
        playerView.setPlayer(exo.asMedia3Player());
        exo.setLooping(looping);
        exo.setMuted(muted);
        exo.setMediaUrl(absoluteUrl, mediaId);
        exo.setPlayWhenReady(true);
        exo.prepare();
        syncActiveUi();
    }

    private void toggleMute(@NonNull ImageButton muteButton) {
        setMuted(!muted);
        applyMuteIcon(muteButton);
    }

    public void setMuted(boolean enabled) {
        muted = enabled;
        if (player != null) {
            player.setMuted(muted);
        }
    }

    void setTapToPauseSurface(@NonNull View surface) {
        tapToPauseSurface = surface;
    }

    void setMediaAccessListener(@NonNull MediaAccessListener listener) {
        mediaAccessListener = listener;
    }

    private PlayerGateway ensurePlayer() {
        if (player != null) {
            return player;
        }
        PlayerGateway created = playerFactory.create(new Player.Listener() {
            @Override
            public void onPlaybackStateChanged(int playbackState) {
                if (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING
                        || playbackState == Player.STATE_ENDED) {
                    hasError = false;
                }
                syncActiveUi();
            }

            @Override
            public void onIsPlayingChanged(boolean isPlaying) {
                syncActiveUi();
            }

            @Override
            public void onPlayerError(@NonNull PlaybackException error) {
                hasError = true;
                syncActiveUi();
                if (mediaAccessListener == null || activePostId == null) return;
                for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
                    if (cause instanceof OkHttpMediaDataSource.MediaAccessDenied) {
                        mediaAccessListener.onMediaError(activePostId, true);
                        return;
                    }
                }
                mediaAccessListener.onMediaError(activePostId, false);
            }
        });
        if (mediaAccessListener != null) {
            created.setFirstFrameListener(mediaId -> {
                if (activePostId == null || !mediaId.equals(activeMediaId) || renderedFirstFrame || hasError) return;
                renderedFirstFrame = true;
                syncActiveUi();
                mediaAccessListener.onMediaReady(activePostId);
            });
        }
        player = created;
        return created;
    }

    private void syncActiveUi() {
        if (activeSlot == null || activePostId == null || player == null) {
            return;
        }
        int state = player.getPlaybackState();
        boolean playing = player.isPlaying();
        boolean waitingForFrame = mediaAccessListener != null && !renderedFirstFrame && state == Player.STATE_READY;
        boolean showBuffering = !hasError && (state == Player.STATE_BUFFERING || waitingForFrame);
        activeSlot.errorOverlay.setVisibility(hasError ? View.VISIBLE : View.GONE);
        activeSlot.buffering.setVisibility(showBuffering ? View.VISIBLE : View.GONE);
        boolean hideCenterControl = hasError || showBuffering || (tapToPauseSurface != null && playing);
        activeSlot.playPause.setVisibility(hideCenterControl ? View.GONE : View.VISIBLE);
        activeSlot.playPause.setImageResource(
                playing ? R.drawable.ic_pause : R.drawable.ic_play_arrow);
        int action = playing ? R.string.feed_pause_video : R.string.cd_play_video;
        activeSlot.playPause.setContentDescription(appContext.getString(action));
        if (tapToPauseSurface != null) {
            int description = hasError ? R.string.action_retry
                    : showBuffering ? R.string.short_video_player : action;
            tapToPauseSurface.setContentDescription(tapToPauseSurface.getContext().getString(description));
        }
        applyMuteIcon(activeSlot.mute);
    }

    private void renderIdleUi(
            ImageButton playPause, ImageButton mute, ProgressBar buffering, View errorOverlay) {
        errorOverlay.setVisibility(View.GONE);
        buffering.setVisibility(View.GONE);
        playPause.setVisibility(View.VISIBLE);
        playPause.setImageResource(R.drawable.ic_play_arrow);
        playPause.setContentDescription(appContext.getString(R.string.cd_play_video));
        applyMuteIcon(mute);
    }

    private void applyMuteIcon(@NonNull ImageButton muteButton) {
        muteButton.setImageResource(muted ? R.drawable.ic_volume_off : R.drawable.ic_volume_up);
        muteButton.setContentDescription(appContext.getString(
                muted ? R.string.feed_video_unmute : R.string.feed_video_mute));
    }
}
