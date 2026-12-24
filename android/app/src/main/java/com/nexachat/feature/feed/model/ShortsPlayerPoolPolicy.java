package com.nexachat.feature.feed.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
/**
 * Pure decisions for the Android Shorts playback window.
 *
 * <p>The pool keeps at most {@link #MAX_PLAYERS} clips alive: the active clip plus one adjacent
 * clip on each side (next preferred over previous because most swipes go forward). Adjacent
 * players are prepared only after the viewer settles for {@link #PRELOAD_SETTLE_DELAY_MS}, so a
 * fast fling never creates and prepares a player for every page it crosses. Every target change
 * advances a {@link Generation} token, letting scheduled work detect that it is stale.
 */
public final class ShortsPlayerPoolPolicy {
    /** Active clip plus at most one clip on each side. */
    public static final int MAX_PLAYERS = 3;
    /** Idle ExoPlayer instances kept for reuse when a clip leaves the retention window. */
    public static final int MAX_SPARE_PLAYERS = 1;
    /** Quiet period after a page settles before creating/preparing adjacent players. */
    public static final long PRELOAD_SETTLE_DELAY_MS = 80L;
    /** Detached pager pages kept in the RecyclerView view cache beyond the offscreen pages. */
    public static final int PAGE_VIEW_CACHE_SIZE = 2;
    /** Prefetch bytes for the clip two pages ahead so longer swipe runs stay warm. */
    public static final int PREFETCH_LOOKAHEAD_PAGES = 2;
    /** Quiet period before warming the next author's avatar bitmap. */
    public static final long AVATAR_PREFETCH_DELAY_MS = 160L;

    private ShortsPlayerPoolPolicy() { }

    /**
     * Indices to keep pooled for {@code activeIndex}: active first, then next, then previous.
     * Returns an empty list for an out-of-range index or an empty list.
     */
    public static List<Integer> retentionWindow(int activeIndex, int itemCount) {
        if (itemCount <= 0 || activeIndex < 0 || activeIndex >= itemCount) {
            return List.of();
        }
        List<Integer> window = new ArrayList<>(Math.min(MAX_PLAYERS, itemCount));
        window.add(activeIndex);
        if (activeIndex + 1 < itemCount) {
            window.add(activeIndex + 1);
        }
        if (activeIndex - 1 >= 0) {
            window.add(activeIndex - 1);
        }
        return window;
    }

    /**
     * Ordered post ids to keep pooled for {@code activeIndex}. The ordered list may contain
     * {@code null} placeholders for pages without a playable URL; they are skipped.
     */
    public static List<String> retentionIds(int activeIndex, List<String> orderedIds) {
        List<String> keep = new ArrayList<>(MAX_PLAYERS);
        if (orderedIds == null) {
            return keep;
        }
        for (int index : retentionWindow(activeIndex, orderedIds.size())) {
            String id = orderedIds.get(index);
            if (id != null && !keep.contains(id)) {
                keep.add(id);
            }
        }
        return keep;
    }

    /** Pooled ids that fall outside the retention window and must be released immediately. */
    public static List<String> evictionIds(Collection<String> pooledIds, List<String> keepIds) {
        List<String> evict = new ArrayList<>();
        if (pooledIds == null) {
            return evict;
        }
        for (String id : pooledIds) {
            if (id != null && (keepIds == null || !keepIds.contains(id))) {
                evict.add(id);
            }
        }
        return evict;
    }

    /**
     * Preload order for a settled window: retained ids minus the active clip and any clip that
     * already has a prepared player for its current URL. Next clip precedes the previous clip;
     * at most {@link #MAX_PLAYERS} - 1 targets are returned.
     */
    public static List<String> preloadTargets(
            List<String> keepIds, String activeId, Collection<String> preparedIds) {
        List<String> targets = new ArrayList<>(MAX_PLAYERS - 1);
        if (keepIds == null) {
            return targets;
        }
        for (String id : keepIds) {
            if (id == null || id.equals(activeId) || targets.contains(id)) {
                continue;
            }
            if (preparedIds != null && preparedIds.contains(id)) {
                continue;
            }
            targets.add(id);
            if (targets.size() >= MAX_PLAYERS - 1) {
                break;
            }
        }
        return targets;
    }

    /** Complete pool decision for one settled active page. */
    public static Plan plan(
            int activeIndex,
            List<String> orderedIds,
            Collection<String> pooledIds,
            Collection<String> preparedIds) {
        List<String> keep = retentionIds(activeIndex, orderedIds);
        String active = orderedIds != null && activeIndex >= 0 && activeIndex < orderedIds.size()
                ? orderedIds.get(activeIndex) : null;
        return new Plan(
                active,
                keep,
                evictionIds(pooledIds, keep),
                preloadTargets(keep, active, preparedIds));
    }

    /**
     * Page indices whose media prefix should be prefetched ahead of the pooled window. Returns the
     * clip {@link #PREFETCH_LOOKAHEAD_PAGES} pages forward first so it is warm before it becomes
     * the next pooled neighbour.
     */
    public static List<Integer> prefetchWindow(int activeIndex, int itemCount) {
        if (itemCount <= 0 || activeIndex < 0 || activeIndex >= itemCount) {
            return List.of();
        }
        int lookahead = activeIndex + PREFETCH_LOOKAHEAD_PAGES;
        if (lookahead >= itemCount) {
            return List.of();
        }
        return List.of(lookahead);
    }

    /** Target page for a one-step accessibility/key navigation, or -1 when out of bounds. */
    public static int stepTarget(int activeIndex, int direction, int itemCount) {
        if (direction == 0 || itemCount <= 0) {
            return -1;
        }
        int target = activeIndex + (direction < 0 ? -1 : 1);
        return target >= 0 && target < itemCount ? target : -1;
    }

    /** Immutable result of {@link #plan}. */
    public static final class Plan {
        public final String activeId;
        public final List<String> keepIds;
        public final List<String> evictIds;
        public final List<String> preloadIds;

        public Plan(String activeId, List<String> keepIds, List<String> evictIds, List<String> preloadIds) {
            this.activeId = activeId;
            this.keepIds = List.copyOf(keepIds);
            this.evictIds = List.copyOf(evictIds);
            this.preloadIds = List.copyOf(preloadIds);
        }
    }

    /**
     * Monotonic token for debounced work. Calling {@link #next()} or {@link #cancel()} invalidates
     * every token handed out earlier, so a swallowed/cancelled callback cannot run stale work.
     */
    public static final class Generation {
        private long current;

        public long next() {
            return ++current;
        }

        public long current() {
            return current;
        }

        public boolean isCurrent(long token) {
            return token == current;
        }

        public void cancel() {
            current++;
        }
    }
}
