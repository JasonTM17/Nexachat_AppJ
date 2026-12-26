package com.nexachat.feature.feed.model;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;
import com.google.android.material.button.MaterialButton;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import okhttp3.OkHttpClient;
import com.nexachat.feature.feed.service.FeedVideoController;
/**
 * Bounded pool of Shorts players: the active clip plus at most one adjacent clip on each side
 * (see {@link ShortsPlayerPoolPolicy}). Every pooled clip owns one {@link FeedVideoController};
 * only the active clip plays with audio, adjacent clips are prepared paused and muted after the
 * viewer settles, and clips outside the retention window are released immediately. Page holder
 * views are registered per post so activation/eviction never has to rebind the whole page.
 */
@OptIn(markerClass = UnstableApi.class)
public final class ShortVideoPlayerPool {

    public interface Listener {
        void onMediaReady(@NonNull String postId);
        void onMediaError(@NonNull String postId, boolean accessDenied);
        void onMuteChanged(boolean muted);
    }

    /** Views a bound pager page exposes to the pool. */
    public static final class ClipSlot {
        public final Object holderKey;
        public final View container;
        public final PlayerView playerView;
        public final ImageButton playPause;
        public final ProgressBar buffering;
        public final View errorOverlay;
        public final MaterialButton retry;

        public ClipSlot(
                @NonNull Object holderKey,
                @NonNull View container,
                @NonNull PlayerView playerView,
                @NonNull ImageButton playPause,
                @NonNull ProgressBar buffering,
                @NonNull View errorOverlay,
                @NonNull MaterialButton retry) {
            this.holderKey = holderKey;
            this.container = container;
            this.playerView = playerView;
            this.playPause = playPause;
            this.buffering = buffering;
            this.errorOverlay = errorOverlay;
            this.retry = retry;
        }
    }

    private static final class PooledClip {
        public final String postId;
        public final String url;
        public final FeedVideoController controller;

        public PooledClip(@NonNull String postId, @NonNull String url, @NonNull FeedVideoController controller) {
            this.postId = postId;
            this.url = url;
            this.controller = controller;
        }
    }

    private final Context appContext;
    private final OkHttpClient client;
    private final ImageButton sharedMuteButton;
    private final Listener listener;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ShortsPlayerPoolPolicy.Generation preloadGeneration = new ShortsPlayerPoolPolicy.Generation();
    private final LinkedHashMap<String, PooledClip> clips = new LinkedHashMap<>();
    private final List<FeedVideoController> spareControllers = new ArrayList<>();
    private final Map<String, ClipSlot> slots = new HashMap<>();
    private final List<String> pendingPreloadIds = new ArrayList<>();
    private final Map<String, String> knownUrls = new HashMap<>();
    private final Runnable preloadTask = this::drainPreload;

    @Nullable private String activePostId;
    @Nullable private View tapToPauseSurface;
    private boolean muted = true;
    private boolean looping = true;
    private long pendingPreloadToken = -1L;

    public ShortVideoPlayerPool(
            @NonNull Context context,
            @NonNull OkHttpClient client,
            @NonNull ImageButton sharedMuteButton,
            @NonNull Listener listener) {
        Context application = context.getApplicationContext();
        this.appContext = application != null ? application : context;
        this.client = client;
        this.sharedMuteButton = sharedMuteButton;
        this.listener = listener;
    }

    public void setTapToPauseSurface(@Nullable View surface) {
        tapToPauseSurface = surface;
        for (PooledClip clip : clips.values()) {
            clip.controller.setTapToPauseSurface(surface);
        }
    }

    public void setLooping(boolean enabled) {
        looping = enabled;
        for (PooledClip clip : clips.values()) {
            clip.controller.setLooping(enabled);
        }
    }

    public boolean isMuted() {
        return muted;
    }

    public void setMuted(boolean enabled) {
        if (muted == enabled) {
            return;
        }
        muted = enabled;
        PooledClip active = activePostId == null ? null : clips.get(activePostId);
        if (active != null) {
            active.controller.setMuted(enabled);
        }
    }

    public long getDurationMs() {
        PooledClip active = activePostId == null ? null : clips.get(activePostId);
        return active == null ? 0L : active.controller.getDurationMs();
    }

    public long getCurrentPositionMs() {
        PooledClip active = activePostId == null ? null : clips.get(activePostId);
        return active == null ? 0L : active.controller.getCurrentPositionMs();
    }

    public void seekToPositionMs(long positionMs) {
        PooledClip active = activePostId == null ? null : clips.get(activePostId);
        if (active != null) {
            active.controller.seekToPositionMs(positionMs);
        }
    }

    public List<String> pooledIds() {
        return new ArrayList<>(clips.keySet());
    }

    public Collection<String> preparedIds() {
        List<String> ready = new ArrayList<>();
        for (PooledClip clip : clips.values()) {
            if (clip.controller.isPreparedFor(clip.postId, clip.url)) {
                ready.add(clip.postId);
            }
        }
        return ready;
    }

    /**
     * Applies a new active page: evicts clips outside {@code keepIds}, pauses the previous active
     * clip (retaining its prepared buffer when it stays adjacent), activates or primes the new
     * active clip, and schedules debounced preloading for the remaining retained neighbours.
     */
    public void onActiveChanged(
            @NonNull String postId,
            @NonNull String url,
            @NonNull List<String> keepIds,
            @NonNull Map<String, String> urlById) {
        boolean sameActive = postId.equals(activePostId);
        String previousActive = activePostId;
        activePostId = postId;
        cancelPendingPreload();
        knownUrls.clear();
        knownUrls.putAll(urlById);
        knownUrls.put(postId, url);

        PooledClip current = clips.get(postId);
        if (current != null && !url.equals(current.url)) {
            releaseClip(postId);
            current = null;
        }
        for (String stale : ShortsPlayerPoolPolicy.evictionIds(new ArrayList<>(clips.keySet()), keepIds)) {
            evictClip(stale);
        }
        if (current != null && clips.get(postId) != current) {
            current = null;
        }
        if (!sameActive && previousActive != null && !previousActive.equals(postId)) {
            PooledClip previous = clips.get(previousActive);
            if (previous != null) {
                previous.controller.deactivate();
                attachPreview(previous);
            }
        }
        if (current == null) {
            current = createClip(postId, url);
            clips.put(postId, current);
        }
        ClipSlot slot = slots.get(postId);
        if (slot != null) {
            activate(slot, current);
        } else {
            prime(current);
        }
        if (!sameActive) {
            notifyIfActiveError(current);
        }

        List<String> targets = ShortsPlayerPoolPolicy.preloadTargets(keepIds, postId, preparedIds());
        if (!targets.isEmpty()) {
            pendingPreloadToken = preloadGeneration.next();
            pendingPreloadIds.addAll(targets);
            mainHandler.postDelayed(preloadTask, ShortsPlayerPoolPolicy.PRELOAD_SETTLE_DELAY_MS);
        }
    }

    /** Runs the pending debounced preload immediately (used when a swipe drag starts). */
    public void flushPendingPreload() {
        if (pendingPreloadIds.isEmpty()) {
            return;
        }
        mainHandler.removeCallbacks(preloadTask);
        drainPreload();
    }

    private void drainPreload() {
        if (pendingPreloadToken != preloadGeneration.current()) {
            return;
        }
        List<String> targets = new ArrayList<>(pendingPreloadIds);
        pendingPreloadIds.clear();
        pendingPreloadToken = -1L;
        for (String postId : targets) {
            if (postId.equals(activePostId)) {
                continue;
            }
            String url = knownUrls.get(postId);
            if (url != null) {
                preloadClip(postId, url);
            }
        }
    }

    private void cancelPendingPreload() {
        mainHandler.removeCallbacks(preloadTask);
        preloadGeneration.cancel();
        pendingPreloadIds.clear();
        pendingPreloadToken = -1L;
    }

    /**
     * Binds a pager page holder to the pool. Idempotent: rebinding the same page never restarts an
     * already active player and never re-prepares a primed neighbour.
     */
    public void bindPage(
            @NonNull Object holderKey,
            @NonNull String postId,
            @NonNull String absoluteUrl,
            boolean active,
            @NonNull View container,
            @NonNull PlayerView playerView,
            @NonNull ImageButton playPause,
            @NonNull ProgressBar buffering,
            @NonNull View errorOverlay,
            @NonNull MaterialButton retry) {
        PooledClip clip = clips.get(postId);
        if (clip != null && !absoluteUrl.equals(clip.url)) {
            releaseClip(postId);
            clip = null;
        }
        ClipSlot previous = slots.get(postId);
        if (previous != null && previous.playerView != playerView) {
            previous.playerView.setPlayer(null);
        }
        ClipSlot slot = new ClipSlot(holderKey, container, playerView, playPause, buffering, errorOverlay, retry);
        slots.put(postId, slot);
        if (active) {
            if (clip == null) {
                evictOneInactive(postId);
                clip = createClip(postId, absoluteUrl);
                clips.put(postId, clip);
            }
            activate(slot, clip);
        } else if (clip != null && clip.controller.isPreparedFor(postId, absoluteUrl)) {
            clip.controller.attachPreview(postId, absoluteUrl, playerView, playPause,
                    buffering, errorOverlay);
        } else {
            if (playerView.getPlayer() != null) {
                playerView.setPlayer(null);
            }
            renderPreviewUi(playPause, buffering, errorOverlay);
        }
    }

    /** Releases pool knowledge of views owned by a recycled holder without touching media state. */
    public void unregisterHolder(@NonNull Object holderKey) {
        List<String> held = new ArrayList<>();
        for (Map.Entry<String, ClipSlot> entry : slots.entrySet()) {
            if (entry.getValue().holderKey == holderKey) {
                held.add(entry.getKey());
            }
        }
        for (String postId : held) {
            ClipSlot slot = slots.remove(postId);
            if (slot == null) {
                continue;
            }
            if (slot.playerView.getPlayer() != null) {
                slot.playerView.setPlayer(null);
            }
            PooledClip clip = clips.get(postId);
            if (clip != null) {
                clip.controller.detachViews();
            }
        }
    }

    private void preloadClip(@NonNull String postId, @NonNull String url) {
        PooledClip clip = clips.get(postId);
        if (clip != null && !url.equals(clip.url)) {
            releaseClip(postId);
            clip = null;
        }
        if (clip == null) {
            if (clips.size() >= ShortsPlayerPoolPolicy.MAX_PLAYERS) {
                return;
            }
            clip = createClip(postId, url);
            clips.put(postId, clip);
        }
        prime(clip);
        attachPreview(clip);
    }

    private void prime(PooledClip clip) {
        if (!clip.controller.isPreparedFor(clip.postId, clip.url)) {
            clip.controller.prime(clip.postId, clip.url);
        }
    }

    private void activate(ClipSlot slot, PooledClip clip) {
        clip.controller.setMuted(muted);
        clip.controller.activate(
                slot.holderKey,
                clip.postId,
                clip.url,
                slot.container,
                slot.playerView,
                slot.playPause,
                sharedMuteButton,
                slot.buffering,
                slot.errorOverlay,
                slot.retry);
    }

    private void attachPreview(PooledClip clip) {
        ClipSlot slot = slots.get(clip.postId);
        if (slot == null) {
            return;
        }
        if (clip.controller.isPreparedFor(clip.postId, clip.url)) {
            clip.controller.attachPreview(
                    clip.postId,
                    clip.url,
                    slot.playerView,
                    slot.playPause,
                    slot.buffering,
                    slot.errorOverlay);
        } else {
            if (slot.playerView.getPlayer() != null) {
                slot.playerView.setPlayer(null);
            }
            renderPreviewUi(slot.playPause, slot.buffering, slot.errorOverlay);
        }
    }

    private void notifyIfActiveError(PooledClip clip) {
        if (!clip.controller.hasError()) {
            return;
        }
        boolean accessDenied = clip.controller.isAccessDeniedError();
        mainHandler.post(() -> {
            if (clip == clips.get(activePostId) && clip.controller.hasError()) {
                listener.onMediaError(clip.postId, accessDenied);
            }
        });
    }

    /** Drops the active clip's media while keeping its player view for the next authorized clip. */
    public void prepareForNextShort() {
        cancelPendingPreload();
        PooledClip active = activePostId == null ? null : clips.get(activePostId);
        if (active != null) {
            active.controller.prepareForNextShort();
        }
    }

    /** Pauses active playback and cancels pending preloads while the screen is hidden. */
    public void pauseBackground() {
        cancelPendingPreload();
        PooledClip active = activePostId == null ? null : clips.get(activePostId);
        if (active != null) {
            active.controller.pause();
        }
    }

    /** True when the active clip still owns its prepared player for this post and URL. */
    public boolean isActivePrepared(@NonNull String postId, @NonNull String url) {
        PooledClip clip = clips.get(postId);
        return postId.equals(activePostId) && clip != null && url.equals(clip.url)
                && clip.controller.isPreparedFor(postId, url) && !clip.controller.hasError();
    }

    /**
     * Resumes the paused active clip in place without rebuilding its player, re-preparing media
     * or revalidating access; a controller that lost its slot is re-attached to the bound page.
     * Returns false when no prepared, error-free active clip is bound to a live slot so the
     * caller can fall back to the validated full load.
     */
    public boolean resumeActive() {
        PooledClip active = activePostId == null ? null : clips.get(activePostId);
        if (active == null || !active.controller.isPreparedFor(active.postId, active.url)
                || active.controller.hasError()) {
            return false;
        }
        active.controller.setMuted(muted);
        if (active.controller.resume()) {
            return true;
        }
        ClipSlot slot = slots.get(active.postId);
        if (slot == null) {
            return false;
        }
        activate(slot, active);
        return true;
    }

    /** Releases every pooled player and resets bound pages while keeping holder slots registered. */
    public void reset() {
        cancelPendingPreload();
        knownUrls.clear();
        activePostId = null;
        for (String postId : new ArrayList<>(clips.keySet())) {
            releaseClip(postId);
        }
        clips.clear();
        for (FeedVideoController spare : spareControllers) {
            spare.release();
        }
        spareControllers.clear();
        for (ClipSlot slot : slots.values()) {
            if (slot.playerView.getPlayer() != null) {
                slot.playerView.setPlayer(null);
            }
            renderPreviewUi(slot.playPause, slot.buffering, slot.errorOverlay);
        }
    }

    /** Full teardown on view destroy: releases players, pending callbacks, and holder registrations. */
    public void release() {
        reset();
        slots.clear();
        mainHandler.removeCallbacksAndMessages(null);
    }

    private PooledClip createClip(@NonNull String postId, @NonNull String url) {
        FeedVideoController controller = spareControllers.isEmpty()
                ? new FeedVideoController(appContext, client)
                : spareControllers.remove(spareControllers.size() - 1);
        PooledClip clip = new PooledClip(postId, url, controller);
        controller.setMuted(muted);
        controller.setLooping(looping);
        if (tapToPauseSurface != null) {
            controller.setTapToPauseSurface(tapToPauseSurface);
        }
        controller.setMuteListener(value -> onControllerMuteChanged(clip, value));
        controller.setMediaAccessListener(new FeedVideoController.MediaAccessListener() {
            @Override
            public void onMediaReady(@NonNull String id) {
                if (postId.equals(activePostId) && clips.get(postId) == clip) {
                    listener.onMediaReady(id);
                }
            }

            @Override
            public void onMediaError(@NonNull String id, boolean accessDenied) {
                if (postId.equals(activePostId) && clips.get(postId) == clip) {
                    listener.onMediaError(id, accessDenied);
                }
            }
        });
        return clip;
    }

    private void onControllerMuteChanged(PooledClip clip, boolean value) {
        if (clip != clips.get(activePostId) || value == muted) {
            return;
        }
        muted = value;
        listener.onMuteChanged(value);
    }

    /**
     * Releases a clip that fell outside the retention window. Its player instance is recycled
     * for the next clip when possible so a swipe does not rebuild an ExoPlayer on the main thread.
     */
    private void evictClip(@NonNull String postId) {
        PooledClip clip = clips.remove(postId);
        if (clip == null) {
            return;
        }
        clip.controller.setMediaAccessListener(null);
        clip.controller.setMuteListener(null);
        ClipSlot slot = slots.get(postId);
        if (slot != null) {
            if (slot.playerView.getPlayer() != null) {
                slot.playerView.setPlayer(null);
            }
            renderPreviewUi(slot.playPause, slot.buffering, slot.errorOverlay);
        }
        if (spareControllers.size() < ShortsPlayerPoolPolicy.MAX_SPARE_PLAYERS
                && clip.controller.recycleForReuse()) {
            spareControllers.add(clip.controller);
        } else {
            clip.controller.release();
        }
    }

    private void releaseClip(@NonNull String postId) {
        PooledClip clip = clips.remove(postId);
        if (clip == null) {
            return;
        }
        clip.controller.setMediaAccessListener(null);
        clip.controller.setMuteListener(null);
        clip.controller.release();
        ClipSlot slot = slots.get(postId);
        if (slot != null) {
            if (slot.playerView.getPlayer() != null) {
                slot.playerView.setPlayer(null);
            }
            renderPreviewUi(slot.playPause, slot.buffering, slot.errorOverlay);
        }
    }

    private void evictOneInactive(@Nullable String keepPostId) {
        if (clips.size() < ShortsPlayerPoolPolicy.MAX_PLAYERS) {
            return;
        }
        for (String pooledId : new ArrayList<>(clips.keySet())) {
            if (!pooledId.equals(activePostId) && !pooledId.equals(keepPostId)) {
                evictClip(pooledId);
                return;
            }
        }
    }

    private static void renderPreviewUi(
            @NonNull ImageButton playPause,
            @NonNull ProgressBar buffering,
            @NonNull View errorOverlay) {
        errorOverlay.setVisibility(View.GONE);
        buffering.setVisibility(View.GONE);
        playPause.setVisibility(View.GONE);
    }
}
