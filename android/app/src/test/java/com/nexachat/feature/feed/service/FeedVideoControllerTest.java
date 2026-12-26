package com.nexachat.feature.feed.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.Context;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ProgressBar;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.ui.PlayerView;
import com.google.android.material.button.MaterialButton;
import com.nexachat.R;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import com.nexachat.feature.feed.repository.OkHttpMediaDataSource;
public final class FeedVideoControllerTest {

    private Context context;
    private FakePlayerGateway fakePlayer;
    private Player.Listener playerListener;
    private FeedVideoController controller;

    @Before
    public void setUp() {
        context = mock(Context.class);
        when(context.getApplicationContext()).thenReturn(context);
        when(context.getString(anyInt())).thenReturn("cd");
        fakePlayer = new FakePlayerGateway();
        controller = new FeedVideoController(context, listener -> {
            playerListener = listener;
            return fakePlayer;
        });
    }

    @Test
    public void rebindingActiveHolderToDifferentPostPausesAndIsolatesCallbacks() {
        SlotViews holder1 = new SlotViews();
        bindSlot(holder1, "holder-1", "post-1");

        // Click play on post-1
        holder1.playClick.get().onClick(holder1.playPause);
        assertEquals("post-1", controller.getActivePostId());
        assertEquals("https://api.example.test/v1.mp4", fakePlayer.mediaUrl);
        fakePlayer.playing = true;
        fakePlayer.playbackState = Player.STATE_READY;
        playerListener.onIsPlayingChanged(true);

        clearInvocations(holder1.playPause, holder1.buffering, holder1.errorOverlay, holder1.mute, holder1.playerView);

        // Rebind the SAME holderKey to post-2 without calling onRecycled first
        bindSlot(holder1, "holder-1", "post-2");

        assertEquals(1, fakePlayer.pauseCount);
        verify(holder1.playerView).setPlayer(null);
        verify(holder1.errorOverlay).setVisibility(View.GONE);
        verify(holder1.buffering).setVisibility(View.GONE);
        verify(holder1.playPause).setVisibility(View.VISIBLE);

        // Subsequent player callbacks for post-1 must NOT update holder1's newly bound post-2 views
        clearInvocations(holder1.playPause, holder1.buffering, holder1.errorOverlay, holder1.mute);
        playerListener.onPlayerError(mock(PlaybackException.class));
        playerListener.onIsPlayingChanged(false);
        playerListener.onPlaybackStateChanged(Player.STATE_BUFFERING);

        verify(holder1.errorOverlay, never()).setVisibility(View.VISIBLE);
        verify(holder1.buffering, never()).setVisibility(View.VISIBLE);
        verify(holder1.playPause, never()).setVisibility(View.GONE);
    }

    @Test
    public void onRecycledPausesActiveSlotAndIgnoresOtherHolders() {
        SlotViews holder1 = new SlotViews();
        SlotViews holder2 = new SlotViews();
        bindSlot(holder1, "holder-1", "post-1");
        bindSlot(holder2, "holder-2", "post-2");

        holder1.playClick.get().onClick(holder1.playPause);
        fakePlayer.playing = true;

        // Recycling inactive holder2 must not pause post-1
        clearInvocations(holder1.playerView, holder2.playerView);
        controller.onRecycled("holder-2", holder2.playerView);
        verify(holder2.playerView).setPlayer(null);
        assertEquals(0, fakePlayer.pauseCount);

        // Recycling active holder1 pauses player and detaches callbacks
        controller.onRecycled("holder-1", holder1.playerView);
        verify(holder1.playerView).setPlayer(null);
        assertEquals(1, fakePlayer.pauseCount);

        clearInvocations(holder1.errorOverlay);
        playerListener.onPlayerError(mock(PlaybackException.class));
        verify(holder1.errorOverlay, never()).setVisibility(View.VISIBLE);
    }

    @Test
    public void stopPostStopsMatchingActivePostAndIgnoresOthers() {
        SlotViews holder1 = new SlotViews();
        bindSlot(holder1, "holder-1", "post-1");
        holder1.playClick.get().onClick(holder1.playPause);
        assertEquals("post-1", controller.getActivePostId());

        // Stopping an unrelated post does nothing
        controller.stopPost("post-999");
        assertEquals("post-1", controller.getActivePostId());
        assertEquals(0, fakePlayer.stopCount);

        // Stopping active post clears state, stops player, and resets UI to idle
        clearInvocations(holder1.playerView, holder1.errorOverlay, holder1.buffering, holder1.playPause);
        controller.stopPost("post-1");
        assertNull(controller.getActivePostId());
        assertEquals(1, fakePlayer.stopCount);
        assertEquals(1, fakePlayer.clearMediaItemsCount);
        verify(holder1.playerView).setPlayer(null);
        verify(holder1.errorOverlay, atLeastOnce()).setVisibility(View.GONE);
        verify(holder1.buffering, atLeastOnce()).setVisibility(View.GONE);
        verify(holder1.playPause, atLeastOnce()).setVisibility(View.VISIBLE);
    }

    @Test
    public void selectingAnotherShortReusesPlayerAfterClearingOldClip() {
        AtomicInteger builds = new AtomicInteger();
        controller = new FeedVideoController(context, listener -> {
            playerListener = listener;
            builds.incrementAndGet();
            return fakePlayer;
        });
        SlotViews surface = new SlotViews();
        when(surface.container.getContext()).thenReturn(context);
        controller.setTapToPauseSurface(surface.container);
        FeedVideoController.MediaAccessListener gate = mock(FeedVideoController.MediaAccessListener.class);
        controller.setMediaAccessListener(gate);
        controller.setMuted(true);
        bindSlot(surface, "shorts", "post-1");
        surface.playClick.get().onClick(surface.playPause);
        String previousMedia = fakePlayer.mediaId;
        clearInvocations(surface.playerView);

        controller.prepareForNextShort();
        playerListener.onPlaybackStateChanged(Player.STATE_READY);

        assertNull(controller.getActivePostId());
        assertEquals(1, fakePlayer.clearMediaItemsCount);
        verify(gate, never()).onMediaReady(any());
        bindSlot(surface, "shorts", "post-2");
        verify(surface.playerView, never()).setPlayer(null);
        surface.playClick.get().onClick(surface.playPause);
        fakePlayer.firstFrame.accept(previousMedia);
        verify(gate, never()).onMediaReady(any());
        fakePlayer.firstFrame.accept(fakePlayer.mediaId);
        fakePlayer.firstFrame.accept(fakePlayer.mediaId);
        verify(gate).onMediaReady("post-2");
        assertEquals("post-2", controller.getActivePostId());
        assertTrue(fakePlayer.muted);
        assertEquals(1, builds.get());
        assertEquals(0, fakePlayer.releaseCount);
    }

    @Test
    public void releaseClearsPlayerAndActiveState() {
        SlotViews holder1 = new SlotViews();
        bindSlot(holder1, "holder-1", "post-1");
        holder1.playClick.get().onClick(holder1.playPause);

        clearInvocations(holder1.playerView);
        controller.release();
        assertNull(controller.getActivePostId());
        assertEquals(1, fakePlayer.releaseCount);
        verify(holder1.playerView).setPlayer(null);
    }

    @Test
    public void leavingDuringBufferingCancelsPendingPlayback() {
        SlotViews slot = new SlotViews();
        bindSlot(slot, "holder-1", "post-1");
        controller.setMuted(true);
        slot.playClick.get().onClick(slot.playPause);
        assertTrue(fakePlayer.muted);
        fakePlayer.playbackState = Player.STATE_BUFFERING;
        controller.pause();
        assertEquals(1, fakePlayer.pauseCount);
    }

    @Test
    public void mutePreferenceAppliesOnPlaybackStartAndWhileTheClipIsPaused() {
        SlotViews slot = new SlotViews();
        bindSlot(slot, "shorts", "post-1");
        controller.setMuted(true);
        slot.playClick.get().onClick(slot.playPause);
        assertTrue(fakePlayer.muted);

        controller.pause();
        controller.setMuted(false);
        assertFalse(fakePlayer.muted);
        assertFalse(fakePlayer.isPlaying());

        controller.release();
        SlotViews nextSlot = new SlotViews();
        bindSlot(nextSlot, "shorts", "post-2");
        nextSlot.playClick.get().onClick(nextSlot.playPause);
        assertFalse(fakePlayer.muted);
    }

    @Test
    public void deniedMediaAfterMetadataDoesNotNotifyReady() {
        SlotViews slot = new SlotViews();
        bindSlot(slot, "holder-1", "post-1");
        FeedVideoController.MediaAccessListener gate = mock(FeedVideoController.MediaAccessListener.class);
        controller.setMediaAccessListener(gate);
        slot.playClick.get().onClick(slot.playPause);
        PlaybackException denied = mock(PlaybackException.class);
        when(denied.getCause()).thenReturn(new OkHttpMediaDataSource.MediaAccessDenied());
        playerListener.onPlayerError(denied);
        verify(gate).onMediaError("post-1", true);
        verify(gate, never()).onMediaReady("post-1");
    }

    @Test
    public void shortsShowsTheCenterControlOnlyWhenPausedAndAnnouncesTheStageAction() {
        SlotViews slot = new SlotViews();
        Context stageContext = mock(Context.class);
        when(slot.container.getContext()).thenReturn(stageContext);
        when(stageContext.getString(R.string.feed_pause_video)).thenReturn("Tạm dừng video");
        when(stageContext.getString(R.string.cd_play_video)).thenReturn("Phát video");
        controller.setTapToPauseSurface(slot.container);
        bindSlot(slot, "shorts", "post-1");
        slot.playClick.get().onClick(slot.playPause);
        fakePlayer.playbackState = Player.STATE_READY;
        fakePlayer.playing = true;
        playerListener.onIsPlayingChanged(true);

        verify(slot.playPause, atLeastOnce()).setVisibility(View.GONE);
        verify(slot.container, atLeastOnce()).setContentDescription("Tạm dừng video");

        clearInvocations(slot.playPause, slot.container);
        slot.playClick.get().onClick(slot.playPause);
        playerListener.onIsPlayingChanged(false);

        verify(slot.playPause, atLeastOnce()).setVisibility(View.VISIBLE);
        verify(slot.container, atLeastOnce()).setContentDescription("Phát video");
    }

    @Test
    public void feedCardHidesCenterControlWhilePlayingAndShowsItWhenPaused() {
        SlotViews slot = new SlotViews();
        bindSlot(slot, "feed", "post-1");
        slot.playClick.get().onClick(slot.playPause);
        fakePlayer.playbackState = Player.STATE_READY;
        fakePlayer.playing = true;
        clearInvocations(slot.playPause);

        playerListener.onIsPlayingChanged(true);

        verify(slot.playPause, atLeastOnce()).setVisibility(View.GONE);

        clearInvocations(slot.playPause);
        fakePlayer.playing = false;
        playerListener.onIsPlayingChanged(false);

        verify(slot.playPause, atLeastOnce()).setVisibility(View.VISIBLE);
    }

    @Test
    public void setLoopingForwardsLoopModeToGateway() {
        controller.setLooping(true);
        SlotViews slot = new SlotViews();
        bindSlot(slot, "reel", "post-1");
        slot.playClick.get().onClick(slot.playPause);
        assertTrue(fakePlayer.looping);
        controller.setLooping(false);
        assertFalse(fakePlayer.looping);
    }

    @Test
    public void primeAndActivateReusePreparedPlayerWithoutRepreparing() {
        AtomicInteger builds = new AtomicInteger();
        controller = new FeedVideoController(context, listener -> {
            playerListener = listener;
            builds.incrementAndGet();
            return fakePlayer;
        });
        FeedVideoController.MediaAccessListener gate = mock(FeedVideoController.MediaAccessListener.class);
        controller.setMediaAccessListener(gate);
        controller.setMuted(false);
        String url = "https://api.example.test/short-1.mp4";

        controller.prime("post-1", url);
        assertEquals(1, builds.get());
        assertEquals(1, fakePlayer.setMediaUrlCount);
        assertEquals(1, fakePlayer.prepareCount);
        assertEquals(url, fakePlayer.mediaUrl);
        assertFalse("preloads must stay paused", fakePlayer.playWhenReady);
        assertTrue("preloads must stay silent", fakePlayer.muted);
        assertTrue(controller.isPreparedFor("post-1", url));
        assertFalse(controller.isPreparedFor("post-2", url));
        assertFalse(controller.isPreparedFor("post-1", url + "?v=2"));

        controller.prime("post-1", url);
        assertEquals("priming the same clip twice must not re-prepare", 1, fakePlayer.prepareCount);
        assertEquals(1, fakePlayer.setMediaUrlCount);

        SlotViews slot = new SlotViews();
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);

        assertEquals("activation must not build another player", 1, builds.get());
        assertEquals("activation must reuse the primed buffer", 1, fakePlayer.prepareCount);
        assertEquals(1, fakePlayer.setMediaUrlCount);
        assertTrue(fakePlayer.playWhenReady);
        assertFalse("user mute preference applies on activation", fakePlayer.muted);
        verify(slot.playerView).setPlayer(fakePlayer.media3Player);
        verify(slot.playPause, atLeastOnce()).setOnClickListener(any());

        // Activating the already-active clip again only refreshes UI.
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        assertEquals(1, fakePlayer.prepareCount);
        assertEquals(1, fakePlayer.setMediaUrlCount);
        assertEquals(1, builds.get());
    }

    @Test
    public void primingAnotherUrlReplacesThePreparedMedia() {
        controller.prime("post-1", "https://api.example.test/a.mp4");
        controller.prime("post-1", "https://api.example.test/b.mp4");
        assertEquals(2, fakePlayer.setMediaUrlCount);
        assertEquals(2, fakePlayer.prepareCount);
        assertEquals("https://api.example.test/b.mp4", fakePlayer.mediaUrl);
        assertTrue(controller.isPreparedFor("post-1", "https://api.example.test/b.mp4"));
        assertFalse(controller.isPreparedFor("post-1", "https://api.example.test/a.mp4"));
    }

    @Test
    public void deactivateKeepsPreparedBufferAndReactivateSeeksToStartWithoutRepreparing() {
        FeedVideoController.MediaAccessListener gate = mock(FeedVideoController.MediaAccessListener.class);
        controller.setMediaAccessListener(gate);
        controller.setMuted(false);
        String url = "https://api.example.test/short-1.mp4";
        SlotViews slot = new SlotViews();
        controller.prime("post-1", url);
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        fakePlayer.firstFrame.accept(fakePlayer.mediaId);
        fakePlayer.currentPositionMs = 4_200L;
        clearInvocations(gate, slot.playPause, slot.buffering, slot.errorOverlay);

        controller.deactivate();
        assertEquals(1, fakePlayer.pauseCount);
        assertFalse(fakePlayer.playWhenReady);
        verify(slot.playPause, atLeastOnce()).setVisibility(View.GONE);
        verify(slot.buffering, atLeastOnce()).setVisibility(View.GONE);
        verify(slot.errorOverlay, atLeastOnce()).setVisibility(View.GONE);
        verify(gate, never()).onMediaReady("post-1");

        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        assertEquals("return swipe must reuse the prepared player", 1, fakePlayer.prepareCount);
        assertEquals(1, fakePlayer.setMediaUrlCount);
        assertEquals("re-activated clip restarts from the beginning", 0L, fakePlayer.seekToPositionMs);
        assertTrue(fakePlayer.playWhenReady);
        verify(gate, atLeastOnce()).onMediaReady("post-1");
    }

    @Test
    public void attachPreviewShowsPreparedFramePausedAndReleaseDetachesIt() {
        controller.setMuted(true);
        String url = "https://api.example.test/short-1.mp4";
        SlotViews slot = new SlotViews();
        controller.prime("post-1", url);

        controller.attachPreview("post-1", url, slot.playerView, slot.playPause,
                slot.buffering, slot.errorOverlay);

        verify(slot.playerView).setPlayer(fakePlayer.media3Player);
        assertEquals(1, fakePlayer.prepareCount);
        assertFalse(fakePlayer.playWhenReady);
        verify(slot.playPause).setVisibility(View.GONE);
        verify(slot.buffering).setVisibility(View.GONE);
        verify(slot.errorOverlay).setVisibility(View.GONE);
        assertEquals(0, fakePlayer.releaseCount);

        clearInvocations(slot.playerView);
        controller.release();
        verify(slot.playerView).setPlayer(null);
        assertEquals(1, fakePlayer.releaseCount);
        assertFalse(controller.isPreparedFor("post-1", url));
    }

    @Test
    public void attachPreviewClearsAnUnpreparedPage() {
        SlotViews slot = new SlotViews();
        controller.attachPreview("post-1", "https://api.example.test/short-1.mp4",
                slot.playerView, slot.playPause, slot.buffering, slot.errorOverlay);
        verify(slot.playerView).setPlayer(null);
        verify(slot.playPause).setVisibility(View.GONE);
        assertEquals(0, fakePlayer.prepareCount);
    }

    @Test
    public void detachedHolderPausesActiveClipWithoutReleasingTheBuffer() {
        controller.setMuted(true);
        String url = "https://api.example.test/short-1.mp4";
        SlotViews slot = new SlotViews();
        controller.prime("post-1", url);
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);

        controller.detachViews();

        assertEquals(1, fakePlayer.pauseCount);
        assertEquals(0, fakePlayer.releaseCount);
        verify(slot.playerView).setPlayer(null);
        assertTrue(controller.isPreparedFor("post-1", url));
    }

    @Test
    public void primedClipThatFailedReportsStoredErrorWhenActivated() {
        controller.setMuted(true);
        String url = "https://api.example.test/short-1.mp4";
        controller.prime("post-1", url);
        PlaybackException denied = mock(PlaybackException.class);
        when(denied.getCause()).thenReturn(new OkHttpMediaDataSource.MediaAccessDenied());
        playerListener.onPlayerError(denied);
        assertTrue(controller.hasError());
        assertTrue(controller.isAccessDeniedError());

        SlotViews slot = new SlotViews();
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        assertFalse("errored clip must not autoplay", fakePlayer.playWhenReady);
        assertEquals(1, fakePlayer.prepareCount);
        verify(slot.errorOverlay, atLeastOnce()).setVisibility(View.VISIBLE);
    }

    @Test
    public void muteListenerFiresOnlyWhenMutePreferenceChanges() {
        FeedVideoController.MuteListener listener = mock(FeedVideoController.MuteListener.class);
        controller.setMuteListener(listener);
        controller.setMuted(false);
        verify(listener, never()).onMuteChanged(anyBoolean());

        controller.setMuted(true);
        controller.setMuted(true);
        verify(listener, times(1)).onMuteChanged(true);

        controller.setMuted(false);
        verify(listener, times(1)).onMuteChanged(false);
        assertFalse(controller.isMuted());
    }

    @Test
    public void recycleForReuseKeepsPlayerDetachesViewsAndStopsMedia() {
        AtomicInteger builds = new AtomicInteger();
        controller = new FeedVideoController(context, listener -> {
            playerListener = listener;
            builds.incrementAndGet();
            return fakePlayer;
        });
        SlotViews slot = new SlotViews();
        controller.setMuted(true);
        String url = "https://api.example.test/short-1.mp4";
        controller.prime("post-1", url);
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        fakePlayer.playing = true;
        clearInvocations(slot.playerView);

        assertTrue(controller.recycleForReuse());
        verify(slot.playerView).setPlayer(null);
        assertEquals(1, fakePlayer.stopCount);
        assertEquals(1, fakePlayer.clearMediaItemsCount);
        assertFalse(fakePlayer.playWhenReady);
        assertEquals(0, fakePlayer.releaseCount);
        assertNull(controller.getActivePostId());
        assertFalse(controller.isPreparedFor("post-1", url));

        controller.prime("post-2", url);
        controller.activate("holder-2", "post-2", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        assertEquals("next clip must reuse the retained player", 1, builds.get());
        assertEquals(2, fakePlayer.setMediaUrlCount);
        assertTrue(fakePlayer.playWhenReady);

        controller.release();
        assertEquals(1, fakePlayer.releaseCount);
    }

    @Test
    public void recycleForReuseReportsWhenNoPlayerWasCreated() {
        assertFalse(controller.recycleForReuse());
        assertEquals(0, fakePlayer.stopCount);
    }

    @Test
    public void bufferDurationsAreTunedForFastShortClipStartWithinBoundedMemory() {
        assertEquals(1_500, FeedVideoController.MIN_BUFFER_MS);
        assertEquals(5_000, FeedVideoController.MAX_BUFFER_MS);
        assertEquals(300, FeedVideoController.BUFFER_FOR_PLAYBACK_MS);
        assertEquals(800, FeedVideoController.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS);
        assertTrue(FeedVideoController.MIN_BUFFER_MS >= FeedVideoController.BUFFER_FOR_PLAYBACK_MS);
        assertTrue(FeedVideoController.MIN_BUFFER_MS
                >= FeedVideoController.BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS);
        assertTrue(FeedVideoController.MAX_BUFFER_MS >= FeedVideoController.MIN_BUFFER_MS);
    }

    @Test
    public void autoplayAfterLifecyclePauseResumesPreparedPlayerWithoutRebuffering() {
        SlotViews holder = new SlotViews();
        bindSlot(holder, "holder-1", "post-1");
        controller.autoplayIfNeeded("holder-1", "post-1", "https://api.example.test/v1.mp4",
                holder.playerView, holder.playPause, holder.mute, holder.buffering, holder.errorOverlay);
        assertEquals(1, fakePlayer.prepareCount);
        assertEquals(1, fakePlayer.setMediaUrlCount);
        assertTrue(fakePlayer.playWhenReady);

        fakePlayer.currentPositionMs = 1_200L;
        controller.pause();
        assertEquals("post-1", controller.getActivePostId());
        assertEquals(1, fakePlayer.pauseCount);
        assertFalse("lifecycle pause must actually stop playback", fakePlayer.playWhenReady);

        controller.autoplayIfNeeded("holder-1", "post-1", "https://api.example.test/v1.mp4",
                holder.playerView, holder.playPause, holder.mute, holder.buffering, holder.errorOverlay);
        assertEquals("must reuse the paused prepared player", 1, fakePlayer.prepareCount);
        assertEquals("must not re-issue setMediaUrl", 1, fakePlayer.setMediaUrlCount);
        assertTrue("resume must request playback", fakePlayer.playWhenReady);
        assertTrue("feed autoplay must stay muted", fakePlayer.muted);
        assertEquals("returning to a clip past the threshold restarts it", 0L, fakePlayer.seekToPositionMs);
    }

    @Test
    public void manualPauseIsNotUndoneByAutoplayOnNextListEmission() {
        SlotViews holder = new SlotViews();
        bindSlot(holder, "holder-1", "post-1");
        controller.autoplayIfNeeded("holder-1", "post-1", "https://api.example.test/v1.mp4",
                holder.playerView, holder.playPause, holder.mute, holder.buffering, holder.errorOverlay);
        fakePlayer.playing = true;
        holder.playClick.get().onClick(holder.playPause);
        assertFalse("user pause stops playback", fakePlayer.playing);
        fakePlayer.playWhenReady = false;

        controller.autoplayIfNeeded("holder-1", "post-1", "https://api.example.test/v1.mp4",
                holder.playerView, holder.playPause, holder.mute, holder.buffering, holder.errorOverlay);
        assertFalse("manual pause must survive state emissions", fakePlayer.playWhenReady);
        assertEquals(1, fakePlayer.prepareCount);
    }

    @Test
    public void resumeAfterLifecyclePauseContinuesOnTheSamePreparedPlayerWithoutRebuffering() {
        AtomicInteger builds = new AtomicInteger();
        controller = new FeedVideoController(context, listener -> {
            playerListener = listener;
            builds.incrementAndGet();
            return fakePlayer;
        });
        FeedVideoController.MediaAccessListener gate = mock(FeedVideoController.MediaAccessListener.class);
        controller.setMediaAccessListener(gate);
        controller.setMuted(false);
        String url = "https://api.example.test/short-1.mp4";
        SlotViews slot = new SlotViews();
        controller.prime("post-1", url);
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        fakePlayer.firstFrame.accept(fakePlayer.mediaId);
        fakePlayer.playing = true;
        fakePlayer.currentPositionMs = 4_200L;
        clearInvocations(slot.playerView, slot.playPause, slot.buffering, slot.errorOverlay);

        controller.pause();
        assertEquals("background pause must stop playback", false, fakePlayer.playWhenReady);
        assertEquals(1, fakePlayer.pauseCount);
        assertEquals("the active clip and its buffer stay pooled", "post-1", controller.getActivePostId());
        assertTrue(controller.isPreparedFor("post-1", url));
        assertEquals(0, fakePlayer.releaseCount);

        assertTrue(controller.resume());

        assertEquals("resume must keep the same ExoPlayer instance", 1, builds.get());
        assertEquals("resume must not re-prepare the media", 1, fakePlayer.prepareCount);
        assertEquals("resume must not re-issue setMediaUrl", 1, fakePlayer.setMediaUrlCount);
        assertEquals("resume must not release/recreate", 0, fakePlayer.releaseCount);
        assertTrue("resume must request playback on the prepared player", fakePlayer.playWhenReady);
        assertEquals("resume keeps the user's mute preference", false, fakePlayer.muted);
        assertEquals("a clip paused past the opening moment restarts from the beginning",
                0L, fakePlayer.seekToPositionMs);
        assertEquals("resume does not pause again", 1, fakePlayer.pauseCount);
    }

    @Test
    public void resumeUnderRestartThresholdKeepsPausedPosition() {
        controller.setMuted(true);
        String url = "https://api.example.test/short-1.mp4";
        SlotViews slot = new SlotViews();
        controller.prime("post-1", url);
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        fakePlayer.currentPositionMs = 200L;

        controller.pause();
        assertTrue(controller.resume());

        assertEquals("short pauses continue from the paused position",
                200L, fakePlayer.currentPositionMs);
        assertEquals("no seek is issued under the restart threshold", 0L, fakePlayer.seekToPositionMs);
        assertTrue(fakePlayer.playWhenReady);
        assertEquals(1, fakePlayer.prepareCount);
        assertEquals(1, fakePlayer.setMediaUrlCount);
    }

    @Test
    public void resumeReturnsFalseWhenThereIsNoLivePausedClip() {
        String url = "https://api.example.test/short-1.mp4";
        assertFalse("a controller without a player cannot resume", controller.resume());

        SlotViews slot = new SlotViews();
        controller.prime("post-1", url);
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        controller.pause();

        PlaybackException denied = mock(PlaybackException.class);
        when(denied.getCause()).thenReturn(new OkHttpMediaDataSource.MediaAccessDenied());
        playerListener.onPlayerError(denied);
        assertFalse("an errored clip must not autoplay on resume", controller.resume());
        assertFalse(fakePlayer.playWhenReady);

        controller.release();
        assertFalse(controller.resume());
    }

    @Test
    public void resumeFallsBackToFalseWhenTheActiveSlotWasDetached() {
        controller.setMuted(true);
        String url = "https://api.example.test/short-1.mp4";
        SlotViews slot = new SlotViews();
        controller.prime("post-1", url);
        controller.activate("holder-1", "post-1", url, slot.container, slot.playerView,
                slot.playPause, slot.mute, slot.buffering, slot.errorOverlay, slot.retry);
        controller.pause();

        controller.detachViews();

        assertFalse("detached holder needs the pool's activate() re-attach path",
                controller.resume());
        assertTrue("the prepared player and buffer are still retained",
                controller.isPreparedFor("post-1", url));
        assertEquals(0, fakePlayer.releaseCount);
    }

    private void bindSlot(SlotViews views, Object holderKey, String postId) {
        controller.bind(
                holderKey,
                postId,
                "https://api.example.test/v1.mp4",
                views.container,
                views.playerView,
                views.playPause,
                views.mute,
                views.buffering,
                views.errorOverlay,
                views.retry);
        ArgumentCaptor<View.OnClickListener> captor = ArgumentCaptor.forClass(View.OnClickListener.class);
        verify(views.playPause, atLeastOnce()).setOnClickListener(captor.capture());
        views.playClick.set(captor.getValue());
    }

    private static final class SlotViews {
        public final View container = mock(View.class);
        public final PlayerView playerView = mock(PlayerView.class);
        public final ImageButton playPause = mock(ImageButton.class);
        public final ImageButton mute = mock(ImageButton.class);
        public final ProgressBar buffering = mock(ProgressBar.class);
        public final View errorOverlay = mock(View.class);
        public final MaterialButton retry = mock(MaterialButton.class);
        public final AtomicReference<View.OnClickListener> playClick = new AtomicReference<>();
    }

    private static final class FakePlayerGateway implements FeedVideoController.PlayerGateway {
        public final Player media3Player = mock(Player.class);
        public String mediaUrl;
        public boolean playing;
        public boolean muted;
        public boolean looping;
        public long currentPositionMs;
        public long durationMs;
        public long seekToPositionMs;
        public int playbackState = Player.STATE_IDLE;
        public int pauseCount;
        public int stopCount;
        public int clearMediaItemsCount;
        public int releaseCount;
        public int prepareCount;
        public int setMediaUrlCount;
        public boolean playWhenReady;

        @Override public Player asMedia3Player() { return media3Player; }
        public String mediaId;
        public Consumer<String> firstFrame;
        @Override public void setMediaUrl(String url, String id) {
            this.mediaUrl = url;
            this.mediaId = id;
            setMediaUrlCount++;
        }
        @Override public void setFirstFrameListener(Consumer<String> listener) { firstFrame = listener; }
        @Override public void setMuted(boolean muted) { this.muted = muted; }
        @Override public void setPlayWhenReady(boolean playWhenReady) { this.playWhenReady = playWhenReady; }
        @Override public void prepare() { prepareCount++; }
        @Override public void play() { playing = true; }
        @Override public void pause() { playing = false; playWhenReady = false; pauseCount++; }
        @Override public void stop() { playing = false; stopCount++; }
        @Override public void clearMediaItems() { clearMediaItemsCount++; }
        @Override public void seekTo(long positionMs) { this.seekToPositionMs = positionMs; this.currentPositionMs = positionMs; }
        @Override public boolean isPlaying() { return playing; }
        @Override public int getPlaybackState() { return playbackState; }
        @Override public long getCurrentPositionMs() { return currentPositionMs; }
        @Override public long getDurationMs() { return durationMs; }
        @Override public void setLooping(boolean looping) { this.looping = looping; }
        @Override public void release() { releaseCount++; }
    }
}
