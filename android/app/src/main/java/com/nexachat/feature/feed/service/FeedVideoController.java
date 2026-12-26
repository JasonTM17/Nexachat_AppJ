package com.nexachat.feature.feed.service;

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
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import com.google.android.material.button.MaterialButton;
import com.nexachat.R;
import java.util.function.Consumer;
import okhttp3.OkHttpClient;
import com.nexachat.feature.feed.repository.FeedMediaCache;
import com.nexachat.feature.feed.repository.OkHttpMediaDataSource;
/**
 * Single-instance Media3 ExoPlayer controller shared across feed video cards.
 * Ensures at most one active video streams at a time, uses authenticated HTTP 206 Range
 * requests via {@link OkHttpMediaDataSource}, and releases cleanly on pause/destroy.
 */
@OptIn(markerClass = UnstableApi.class)
public final class FeedVideoController {

    // Short clips start quickly and stay memory-bounded with a tight buffer window instead of the
    // 50 s / 2.5 s defaults. Values satisfy DefaultLoadControl's min <= play/rebuffer <= max rules.
    public static final int MIN_BUFFER_MS = 1_500;
    public static final int MAX_BUFFER_MS = 5_000;
    public static final int BUFFER_FOR_PLAYBACK_MS = 300;
    public static final int BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 800;
    /** A returned-to clip restarts only when it had played past the opening moment. */
    public static final long RESTART_POSITION_THRESHOLD_MS = 500L;

    private static final class ActiveSlot {
        public final Object holderKey;
        public final PlayerView playerView;
        public final ImageButton playPause;
        public final ImageButton mute;
        public final ProgressBar buffering;
        public final View errorOverlay;

        public ActiveSlot(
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

    public interface PlayerGateway {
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

    public interface PlayerFactory {
        @NonNull PlayerGateway create(@NonNull Player.Listener listener);
    }

    public interface MediaAccessListener {
        void onMediaReady(@NonNull String postId);
        void onMediaError(@NonNull String postId, boolean accessDenied);
    }

    public interface MuteListener {
        void onMuteChanged(boolean muted);
    }

    private final Context appContext;
    private final PlayerFactory playerFactory;
    @Nullable private PlayerGateway player;
    @Nullable private String activePostId;
    @Nullable private String activeUrl;
    @Nullable private String activeMediaId;
    @Nullable private ActiveSlot activeSlot;
    @Nullable private PlayerView previewView;
    @Nullable private MediaAccessListener mediaAccessListener;
    @Nullable private MuteListener muteListener;
    @Nullable private View tapToPauseSurface;
    private boolean muted;
    private boolean looping;
    private boolean hasError;
    private boolean lastErrorAccessDenied;
    private boolean restartOnActivate;
    private long playbackGeneration;
    private boolean renderedFirstFrame;

    public FeedVideoController(@NonNull Context context, @NonNull OkHttpClient okHttpClient) {
        this(context.getApplicationContext(), createExoPlayerFactory(context.getApplicationContext(), okHttpClient));
    }

    @VisibleForTesting
    public FeedVideoController(@NonNull Context context, @NonNull PlayerFactory playerFactory) {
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
            DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                            MIN_BUFFER_MS,
                            MAX_BUFFER_MS,
                            BUFFER_FOR_PLAYBACK_MS,
                            BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS)
                    .build();
            ExoPlayer exoPlayer = new ExoPlayer.Builder(appContext)
                    .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSourceFactory))
                    .setLoadControl(loadControl)
                    .setAudioAttributes(audioAttributes, false)
                    .build();
            exoPlayer.addListener(listener);
            return new ExoPlayerGateway(exoPlayer);
        };
    }

    private static final class ExoPlayerGateway implements PlayerGateway {
        private final ExoPlayer exoPlayer;
        private long mediaSelectedAtMs;

        public ExoPlayerGateway(ExoPlayer exoPlayer) {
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
        if (previewView == playerView) {
            previewView = null;
        }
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

    /** True when this controller already holds a prepared or playing player for the clip URL. */
    public boolean isPreparedFor(@NonNull String postId, @NonNull String absoluteUrl) {
        return player != null && postId.equals(activePostId) && absoluteUrl.equals(activeUrl);
    }

    public boolean hasError() {
        return hasError;
    }

    public boolean isAccessDeniedError() {
        return lastErrorAccessDenied;
    }

    public boolean isMuted() {
        return muted;
    }

    public void setMuteListener(@Nullable MuteListener listener) {
        muteListener = listener;
    }

    /**
     * Prepares a pooled clip paused and silent without binding UI. A later {@link #activate}
     * for the same post/URL reuses this prepared player instead of re-buffering.
     */
    public void prime(@NonNull String postId, @NonNull String absoluteUrl) {
        if (isPreparedFor(postId, absoluteUrl)) {
            return;
        }
        if (activeSlot != null) {
            activeSlot.playerView.setPlayer(null);
            activeSlot = null;
        }
        if (previewView != null) {
            previewView.setPlayer(null);
            previewView = null;
        }
        PlayerGateway exo = ensurePlayer();
        activePostId = postId;
        activeUrl = absoluteUrl;
        activeMediaId = Long.toString(++playbackGeneration);
        renderedFirstFrame = false;
        hasError = false;
        lastErrorAccessDenied = false;
        restartOnActivate = false;
        exo.setLooping(looping);
        // Preloads never emit sound or interrupt other apps; only the active clip unmutes.
        exo.setMuted(true);
        exo.setMediaUrl(absoluteUrl, activeMediaId);
        exo.setPlayWhenReady(false);
        exo.prepare();
    }

    /**
     * Attaches a prepared pooled player to an offscreen/adjacent page as a paused preview so the
     * first frame is already on its surface when the viewer swipes to it.
     */
    public void attachPreview(
            @NonNull String postId,
            @NonNull String absoluteUrl,
            @NonNull PlayerView playerView,
            @NonNull ImageButton playPause,
            @NonNull ProgressBar buffering,
            @NonNull View errorOverlay) {
        if (activeSlot != null) {
            return;
        }
        if (previewView != null && previewView != playerView) {
            previewView.setPlayer(null);
        }
        previewView = playerView;
        if (isPreparedFor(postId, absoluteUrl) && player != null) {
            Player media3 = player.asMedia3Player();
            if (media3 != null && playerView.getPlayer() != media3) {
                playerView.setPlayer(media3);
            }
        } else {
            playerView.setPlayer(null);
        }
        renderPreviewUi(playPause, buffering, errorOverlay);
    }

    /**
     * Stops playback, clears the media item and detaches every bound view while keeping the
     * underlying player instance alive so the Shorts pool can reuse it for the next clip without
     * rebuilding an ExoPlayer on the main thread. Returns false when no player was ever created.
     */
    public boolean recycleForReuse() {
        if (activeSlot != null) {
            activeSlot.playerView.setPlayer(null);
            activeSlot = null;
        }
        if (previewView != null) {
            previewView.setPlayer(null);
            previewView = null;
        }
        if (player != null) {
            player.setPlayWhenReady(false);
            player.stop();
            player.clearMediaItems();
        }
        activePostId = null;
        activeUrl = null;
        activeMediaId = null;
        hasError = false;
        lastErrorAccessDenied = false;
        restartOnActivate = false;
        renderedFirstFrame = false;
        return player != null;
    }

    /**
     * Makes this controller the active pooled Shorts player. When the clip was primed or played
     * earlier, playback resumes in place without calling {@code setMediaUrl}/{@code prepare}.
     */
    public void activate(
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
        if (postId.equals(activePostId) && absoluteUrl.equals(activeUrl) && player != null
                && activeSlot != null && activeSlot.holderKey == holderKey
                && activeSlot.playerView == playerView) {
            syncActiveUi();
            return;
        }
        if (previewView != null && previewView != playerView) {
            previewView.setPlayer(null);
        }
        previewView = null;
        if (activeSlot != null && activeSlot.playerView != playerView) {
            activeSlot.playerView.setPlayer(null);
        }
        boolean prepared = isPreparedFor(postId, absoluteUrl);
        if (prepared) {
            PlayerGateway exo = player;
            activeSlot = new ActiveSlot(holderKey, playerView, playPause, mute, buffering, errorOverlay);
            container.setClipToOutline(true);
            if (playerView.getPlayer() != exo.asMedia3Player()) {
                playerView.setPlayer(exo.asMedia3Player());
            }
            exo.setLooping(looping);
            exo.setMuted(muted);
            if (restartOnActivate && !hasError
                    && exo.getCurrentPositionMs() > RESTART_POSITION_THRESHOLD_MS) {
                exo.seekTo(0L);
            }
            restartOnActivate = false;
            if (!hasError) {
                exo.setPlayWhenReady(true);
            }
        } else {
            startPlayback(holderKey, postId, absoluteUrl, playerView, playPause, mute, buffering, errorOverlay);
            container.setClipToOutline(true);
        }
        View.OnClickListener togglePlay = ignored -> onPlayPauseClicked(
                holderKey, postId, absoluteUrl, playerView, playPause, mute, buffering, errorOverlay);
        playPause.setOnClickListener(togglePlay);
        container.setOnClickListener(togglePlay);
        mute.setOnClickListener(ignored -> toggleMute(mute));
        retry.setOnClickListener(ignored -> startPlayback(
                holderKey, postId, absoluteUrl, playerView, playPause, mute, buffering, errorOverlay));
        if (prepared) {
            syncActiveUi();
            if (renderedFirstFrame && !hasError && mediaAccessListener != null) {
                mediaAccessListener.onMediaReady(postId);
            }
        }
    }

    /**
     * Pauses a pooled clip that just left the active page while keeping its prepared buffer warm
     * for a quick return swipe. The page surface keeps showing the paused frame.
     */
    public void deactivate() {
        if (player != null) {
            player.setPlayWhenReady(false);
            player.pause();
        }
        restartOnActivate = true;
        if (activeSlot != null) {
            renderPreviewUi(activeSlot.playPause, activeSlot.buffering, activeSlot.errorOverlay);
            previewView = activeSlot.playerView;
            activeSlot = null;
        }
    }

    /** Detaches every surface owned by this controller when its page holder is recycled. */
    public void detachViews() {
        if (activeSlot != null) {
            if (player != null) {
                player.pause();
            }
            activeSlot.playerView.setPlayer(null);
            activeSlot = null;
        }
        if (previewView != null) {
            previewView.setPlayer(null);
            previewView = null;
        }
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
        activeUrl = null;
        activeMediaId = null;
        hasError = false;
        lastErrorAccessDenied = false;
        restartOnActivate = false;
    }

    /** Drop the old short while retaining its player view and surface for the next authorized item. */
    public void prepareForNextShort() {
        if (activePostId == null || player == null) return;
        activePostId = null;
        activeUrl = null;
        activeMediaId = null;
        hasError = false;
        lastErrorAccessDenied = false;
        restartOnActivate = false;
        renderedFirstFrame = false;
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
            if (player == null || hasError) {
                return;
            }
            boolean surfaceChanged = activeSlot == null
                    || activeSlot.holderKey != holderKey
                    || activeSlot.playerView != playerView;
            // Lifecycle pauses detach the slot and ask for restart on activate; a manual
            // pause keeps the bound slot and must not be undone by the next list emission.
            if (!restartOnActivate && !(surfaceChanged && !player.isPlaying())) {
                return;
            }
            if (surfaceChanged) {
                if (activeSlot != null) {
                    activeSlot.playerView.setPlayer(null);
                }
                activeSlot = new ActiveSlot(
                        holderKey, playerView, playPause, mute, buffering, errorOverlay);
                if (playerView.getPlayer() != player.asMedia3Player()) {
                    playerView.setPlayer(player.asMedia3Player());
                }
            }
            if (restartOnActivate && player.getCurrentPositionMs() > RESTART_POSITION_THRESHOLD_MS) {
                player.seekTo(0L);
            }
            restartOnActivate = false;
            if (player.getPlaybackState() == Player.STATE_ENDED) {
                player.seekTo(0L);
            }
            setMuted(true);
            player.setPlayWhenReady(true);
            syncActiveUi();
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

    /**
     * Resumes a lifecycle-paused clip on its existing active slot without re-attaching views,
     * re-preparing media or touching the network. Mirrors {@link #activate}'s restart policy: a
     * clip that had played past the opening moment restarts from the beginning, otherwise
     * playback continues from the paused position. Returns false when there is no paused,
     * error-free active clip bound to a live slot so callers can fall back to a full activate.
     */
    public boolean resume() {
        if (player == null || activeSlot == null || activePostId == null || hasError) {
            return false;
        }
        if (restartOnActivate && player.getCurrentPositionMs() > RESTART_POSITION_THRESHOLD_MS) {
            player.seekTo(0L);
        }
        restartOnActivate = false;
        if (player.getPlaybackState() == Player.STATE_ENDED) {
            player.seekTo(0L);
        }
        player.setPlayWhenReady(true);
        syncActiveUi();
        return true;
    }

    /** Lifecycle pause (screen/app/background tab); autoplay may resume this call on return. */
    public void pause() {
        if (player != null) {
            player.pause();
        }
        // pause() is only called by the feed fragment lifecycle. Mark the pause
        // as lifecycle-owned so autoplayIfNeeded can resume the prepared clip;
        // user-initiated pause goes through onPlayPauseClicked and leaves this false.
        restartOnActivate = true;
        syncActiveUi();
    }

    public void release() {
        if (activeSlot != null) {
            activeSlot.playerView.setPlayer(null);
            activeSlot = null;
        }
        if (previewView != null) {
            previewView.setPlayer(null);
            previewView = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        activePostId = null;
        activeUrl = null;
        activeMediaId = null;
        hasError = false;
        lastErrorAccessDenied = false;
        restartOnActivate = false;
        renderedFirstFrame = false;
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
        activeUrl = absoluteUrl;
        String mediaId = Long.toString(++playbackGeneration);
        activeMediaId = mediaId;
        renderedFirstFrame = false;
        hasError = false;
        lastErrorAccessDenied = false;
        restartOnActivate = false;
        activeSlot = new ActiveSlot(holderKey, playerView, playPause, mute, buffering, errorOverlay);
        if (playerView.getPlayer() != exo.asMedia3Player()) {
            playerView.setPlayer(exo.asMedia3Player());
        }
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
        boolean changed = muted != enabled;
        muted = enabled;
        if (player != null) {
            player.setMuted(muted);
        }
        if (changed && muteListener != null) {
            muteListener.onMuteChanged(muted);
        }
    }

    public void setTapToPauseSurface(@Nullable View surface) {
        tapToPauseSurface = surface;
    }

    public void setMediaAccessListener(@Nullable MediaAccessListener listener) {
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
                    lastErrorAccessDenied = false;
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
                lastErrorAccessDenied = false;
                for (Throwable cause = error.getCause(); cause != null; cause = cause.getCause()) {
                    if (cause instanceof OkHttpMediaDataSource.MediaAccessDenied) {
                        lastErrorAccessDenied = true;
                        break;
                    }
                }
                syncActiveUi();
                if (mediaAccessListener == null || activePostId == null) return;
                mediaAccessListener.onMediaError(activePostId, lastErrorAccessDenied);
            }
        });
        // Registered once per player and resolved against the current clip, so recycled players
        // reused by the Shorts pool keep reporting first frames for their next clip.
        created.setFirstFrameListener(mediaId -> {
            if (activePostId == null || !mediaId.equals(activeMediaId) || renderedFirstFrame || hasError) return;
            renderedFirstFrame = true;
            syncActiveUi();
            if (mediaAccessListener != null) {
                mediaAccessListener.onMediaReady(activePostId);
            }
        });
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
        boolean hideCenterControl = hasError || showBuffering || playing;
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

    private void renderPreviewUi(ImageButton playPause, ProgressBar buffering, View errorOverlay) {
        errorOverlay.setVisibility(View.GONE);
        buffering.setVisibility(View.GONE);
        // Adjacent/preloaded pages show their video frame, not a play button overlay.
        playPause.setVisibility(View.GONE);
        // The shared mute button always reflects the active clip, never an inactive preview.
    }

    private void applyMuteIcon(@NonNull ImageButton muteButton) {
        muteButton.setImageResource(muted ? R.drawable.ic_volume_off : R.drawable.ic_volume_up);
        muteButton.setContentDescription(appContext.getString(
                muted ? R.string.feed_video_unmute : R.string.feed_video_mute));
    }
}
