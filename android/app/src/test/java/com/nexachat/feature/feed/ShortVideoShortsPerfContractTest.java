package com.nexachat.feature.feed;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
/** Source/wiring contracts for the pooled, bounded Shorts playback pipeline. */
public final class ShortVideoShortsPerfContractTest {

    @Test
    public void fragmentUsesBoundedPoolInsteadOfSingleSharedPlayer() throws Exception {
        String fragment = read("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains("ShortVideoPlayerPool pool;"));
        assertFalse(fragment.contains("new FeedVideoController("));
        assertTrue(fragment.contains("new ShortVideoPlayerPool(requireContext(), client, binding.clipMute,"));
        assertTrue(fragment.contains("pool.onActiveChanged(post.id(), absoluteUrl, keepIds, urls);"));
        assertTrue(fragment.contains("ShortsPlayerPoolPolicy.retentionIds(position, orderedIds)"));
        assertTrue(fragment.contains("pool.flushPendingPreload();"));
        assertTrue(fragment.contains("pool.release();"));
        assertTrue(fragment.contains("pool.reset();"));
    }

    @Test
    public void pageChangesNeverRebindTheWholePage() throws Exception {
        String fragment = read("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        String adapter = read("src/main/java/com/nexachat/feature/feed/adapter/ShortVideoPagerAdapter.java");
        assertFalse("page selection must not trigger notifyItemChanged", fragment.contains("notifyItemChanged"));
        assertFalse("page selection must not post a deferred rebind", fragment.contains("clipPager.post("));
        assertFalse(adapter.contains("notifyItemChanged"));
        assertTrue(adapter.contains("playerPool.bindPage("));
        assertTrue(adapter.contains("playerPool.unregisterHolder(holder)"));
        assertTrue(fragment.contains("recycler.setItemAnimator(null);"));
        assertTrue(fragment.contains("tunePagerRecyclerView();"));
    }

    @Test
    public void poolUsesPolicyForWindowEvictionAndDebouncedPreload() throws Exception {
        String pool = read("src/main/java/com/nexachat/feature/feed/model/ShortVideoPlayerPool.java");
        assertTrue(pool.contains("ShortsPlayerPoolPolicy.evictionIds("));
        assertTrue(pool.contains("ShortsPlayerPoolPolicy.preloadTargets("));
        assertTrue(pool.contains("ShortsPlayerPoolPolicy.PRELOAD_SETTLE_DELAY_MS"));
        assertTrue(pool.contains("ShortsPlayerPoolPolicy.MAX_PLAYERS"));
        assertTrue(pool.contains("preloadGeneration.cancel();"));
        assertTrue(pool.contains("pendingPreloadToken != preloadGeneration.current()"));
        assertTrue(pool.contains("clip.controller.prime("));
        assertTrue(pool.contains("clip.controller.activate("));
        assertTrue(pool.contains(".controller.deactivate();"));
        assertTrue(pool.contains("clip.controller.release();"));
        assertTrue(pool.contains("void flushPendingPreload()"));
        assertTrue(pool.contains("void pauseBackground()"));
    }

    @Test
    public void controllerPrimesPausedMutedAndReusesPreparedPlayerOnActivate() throws Exception {
        String controller = read("src/main/java/com/nexachat/feature/feed/service/FeedVideoController.java");
        assertTrue(controller.contains("DefaultLoadControl.Builder"));
        assertTrue(controller.contains(".setBufferDurationsMs("));
        assertTrue(controller.contains("void prime(@NonNull String postId, @NonNull String absoluteUrl)"));
        assertTrue(controller.contains("boolean isPreparedFor("));
        assertTrue(controller.contains("void deactivate()"));
        assertTrue(controller.contains("void attachPreview("));

        int primeAt = controller.indexOf("void prime(");
        String primeBody = controller.substring(primeAt, controller.indexOf("void attachPreview("));
        assertTrue("preloads must stay silent", primeBody.contains("exo.setMuted(true);"));
        assertTrue("preloads must stay paused", primeBody.contains("exo.setPlayWhenReady(false);"));
        assertTrue(primeBody.contains("exo.prepare();"));

        int activateAt = controller.indexOf("void activate(");
        int fallbackAt = controller.indexOf(
                "startPlayback(holderKey, postId, absoluteUrl, playerView", activateAt);
        String reusePath = controller.substring(activateAt, fallbackAt);
        assertTrue(reusePath.contains("if (prepared) {"));
        assertTrue(reusePath.contains("exo.setPlayWhenReady(true);"));
        assertFalse("reuse path must not reset the media item", reusePath.contains("exo.setMediaUrl("));
        assertFalse("reuse path must not re-prepare", reusePath.contains("exo.prepare("));
    }

    @Test
    public void stagePassesDragsToPagerAndWiresAccessibilityNavigation() throws Exception {
        String stage = read("src/main/java/com/nexachat/feature/feed/ui/ShortVideoStage.java");
        String fragment = read("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(stage.contains("void setPagerNavigation(@NonNull IntConsumer listener)"));
        assertTrue(stage.contains("playbackContent = null;"));
        assertTrue(stage.contains(
                "tracking = playbackContent != null && (previousEnabled || nextEnabled || isClickable());"));
        assertTrue(fragment.contains("binding.clipStage.setPagerNavigation(this::stepClip);"));
        assertTrue(fragment.contains("ValueAnimator.areAnimatorsEnabled()"));
        assertTrue(fragment.contains(
                "ShortsPlayerPoolPolicy.stepTarget(index, direction, loadedPosts.size())"));
    }

    @Test
    public void lifecycleAndStateRestoreCancelWorkAndPreserveMute() throws Exception {
        String fragment = read("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains("state.putBoolean(ARG_MUTED, history.muted);"));
        assertTrue(fragment.contains("history.muted = state.getBoolean(ARG_MUTED, history.muted);"));
        assertTrue(fragment.contains("boolean muted = true;"));
        assertTrue(fragment.contains("pool.pauseBackground();"));
        assertTrue(fragment.contains("cancelAvatarPrefetch();"));
        int destroyAt = fragment.indexOf("public void onDestroyView()");
        int saveAt = fragment.indexOf("public void onSaveInstanceState");
        assertTrue(destroyAt >= 0 && saveAt > destroyAt);
        String destroyBody = fragment.substring(destroyAt, saveAt);
        assertTrue(destroyBody.contains("scrubberHandler.removeCallbacks(avatarPrefetch);"));
        assertTrue(destroyBody.contains("pool.release();"));
    }

    @Test
    public void mediaPrefetchIsLatestWinsAndSkipsWarmCache() throws Exception {
        String cache = read("src/main/java/com/nexachat/feature/feed/repository/FeedMediaCache.java");
        assertTrue(cache.contains("pendingPrefetchUrl = absoluteUrl;"));
        assertTrue(cache.contains("url.equals(runningPrefetchUrl)"));
        assertTrue(cache.contains("cache.getCachedBytes(key, 0L, PREFETCH_BYTES)"));
        String fragment = read("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains(
                "ShortsPlayerPoolPolicy.prefetchWindow(position, loadedPosts.size())"));
        assertTrue(fragment.contains(".diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)"));
        assertTrue(fragment.contains(".preload();"));
        assertFalse(fragment.contains("prefetchAdjacentReels"));
    }

    @Test
    public void poolRecyclesEvictedPlayersAndReleasesSparesOnReset() throws Exception {
        String pool = read("src/main/java/com/nexachat/feature/feed/model/ShortVideoPlayerPool.java");
        assertTrue(pool.contains("evictClip(stale);"));
        assertTrue(pool.contains("spareControllers"));
        assertTrue(pool.contains("ShortsPlayerPoolPolicy.MAX_SPARE_PLAYERS"));
        assertTrue(pool.contains("clip.controller.recycleForReuse()"));
        assertTrue(pool.contains("spare.release();"));
        String controller = read("src/main/java/com/nexachat/feature/feed/service/FeedVideoController.java");
        int recycleAt = controller.indexOf("boolean recycleForReuse()");
        assertTrue(recycleAt >= 0);
        String recycleBody = controller.substring(recycleAt, controller.indexOf("void activate(", recycleAt));
        assertTrue(recycleBody.contains("player.stop();"));
        assertTrue(recycleBody.contains("player.clearMediaItems();"));
        assertFalse("recycling must keep the ExoPlayer instance", recycleBody.contains("player.release();"));
    }

    @Test
    public void pagerTuningDropsOverscrollAndCapsCachedPages() throws Exception {
        String fragment = read("src/main/java/com/nexachat/feature/feed/ui/ShortVideoFragment.java");
        assertTrue(fragment.contains("recycler.setOverScrollMode(View.OVER_SCROLL_NEVER);"));
        assertTrue(fragment.contains("recycler.setItemViewCacheSize(ShortsPlayerPoolPolicy.PAGE_VIEW_CACHE_SIZE);"));
        assertTrue(fragment.contains("private static final long SCRUBBER_TICK_MS = 100L;"));
        assertTrue(fragment.contains("scrubberHandler.postDelayed(this, SCRUBBER_TICK_MS);"));
        String adapter = read("src/main/java/com/nexachat/feature/feed/adapter/ShortVideoPagerAdapter.java");
        assertTrue(adapter.contains("boolean openReactionPicker()"));
        assertTrue(adapter.contains("ValueAnimator.areAnimatorsEnabled()"));
        assertTrue("double tap only likes when not already liked",
                adapter.contains("if (!FeedRules.hasReaction(post.reactions(), \"❤️\")) {"));
        assertTrue("unchanged resize modes must not trigger relayout",
                adapter.contains("if (holder.resizeMode != mode) {"));
    }

    private static String read(String relative) throws IOException {
        File[] candidates = {
                new File(relative),
                new File("app/" + relative),
                new File("android/" + relative),
                new File("../" + relative)
        };
        for (File candidate : candidates) {
            if (candidate.isFile()) {
                return Files.readString(candidate.toPath(), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
