package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.Test;
public final class ShortsPlayerPoolPolicyTest {
    private static final List<String> IDS = List.of("a", "b", "c", "d", "e");

    @Test
    public void windowKeepsActiveNextThenPreviousWithinCapacity() {
        assertEquals(3, ShortsPlayerPoolPolicy.MAX_PLAYERS);
        assertEquals(80L, ShortsPlayerPoolPolicy.PRELOAD_SETTLE_DELAY_MS);
        assertEquals(1, ShortsPlayerPoolPolicy.MAX_SPARE_PLAYERS);
        assertEquals(2, ShortsPlayerPoolPolicy.PAGE_VIEW_CACHE_SIZE);
        assertTrue(ShortsPlayerPoolPolicy.PRELOAD_SETTLE_DELAY_MS > 0L);
        assertEquals(List.of(2, 3, 1), ShortsPlayerPoolPolicy.retentionWindow(2, 5));
        assertEquals(List.of(0, 1), ShortsPlayerPoolPolicy.retentionWindow(0, 5));
        assertEquals(List.of(4, 3), ShortsPlayerPoolPolicy.retentionWindow(4, 5));
        assertEquals(List.of(0), ShortsPlayerPoolPolicy.retentionWindow(0, 1));
    }

    @Test
    public void windowRejectsOutOfRangeOrEmptyInputs() {
        assertTrue(ShortsPlayerPoolPolicy.retentionWindow(-1, 5).isEmpty());
        assertTrue(ShortsPlayerPoolPolicy.retentionWindow(5, 5).isEmpty());
        assertTrue(ShortsPlayerPoolPolicy.retentionWindow(0, 0).isEmpty());
        assertTrue(ShortsPlayerPoolPolicy.retentionIds(1, null).isEmpty());
    }

    @Test
    public void retentionIdsAreBoundedDedupedAndSkipMissingUrls() {
        List<String> keep = ShortsPlayerPoolPolicy.retentionIds(1, Arrays.asList("a", "b", null, "d", "e"));
        assertEquals(List.of("b", "a"), keep);

        List<String> duplicates = ShortsPlayerPoolPolicy.retentionIds(1, List.of("x", "a", "x", "a", "x"));
        assertEquals(List.of("a", "x"), duplicates);
        assertTrue(duplicates.size() <= ShortsPlayerPoolPolicy.MAX_PLAYERS);
    }

    @Test
    public void evictionReturnsPooledClipsOutsideWindowInPoolOrder() {
        List<String> keep = List.of("b", "c", "a");
        assertEquals(List.of("old", "older"),
                ShortsPlayerPoolPolicy.evictionIds(List.of("old", "b", "older", "c"), keep));
        assertTrue(ShortsPlayerPoolPolicy.evictionIds(List.of("b", "c"), keep).isEmpty());
        assertTrue(ShortsPlayerPoolPolicy.evictionIds(null, keep).isEmpty());
    }

    @Test
    public void preloadTargetsPreferNextPreloadedSkippedAndCapAtTwo() {
        List<String> keep = List.of("b", "c", "a");
        assertEquals(List.of("c", "a"), ShortsPlayerPoolPolicy.preloadTargets(keep, "b", Set.of()));
        assertEquals(List.of("c"), ShortsPlayerPoolPolicy.preloadTargets(keep, "b", Set.of("a")));
        assertTrue(ShortsPlayerPoolPolicy.preloadTargets(keep, "b", Set.of("a", "c")).isEmpty());
        assertEquals(List.of("b", "a"), ShortsPlayerPoolPolicy.preloadTargets(keep, "c", Set.of()));
        assertEquals(List.of("b"), ShortsPlayerPoolPolicy.preloadTargets(keep, "c", Set.of("a")));
        assertEquals(List.of("a"), ShortsPlayerPoolPolicy.preloadTargets(keep, "c", Set.of("b")));
    }

    @Test
    public void planCombinesWindowEvictionAndPreload() {
        ShortsPlayerPoolPolicy.Plan plan = ShortsPlayerPoolPolicy.plan(
                2, IDS, List.of("a", "b", "old"), Set.of("b"));
        assertEquals("c", plan.activeId);
        assertEquals(List.of("c", "d", "b"), plan.keepIds);
        assertEquals(List.of("a", "old"), plan.evictIds);
        assertEquals(List.of("d"), plan.preloadIds);
        assertTrue(plan.keepIds.size() <= ShortsPlayerPoolPolicy.MAX_PLAYERS);
    }

    @Test
    public void prefetchWindowLooksTwoPagesAheadOnly() {
        assertEquals(2, ShortsPlayerPoolPolicy.PREFETCH_LOOKAHEAD_PAGES);
        assertEquals(List.of(2), ShortsPlayerPoolPolicy.prefetchWindow(0, 5));
        assertEquals(List.of(4), ShortsPlayerPoolPolicy.prefetchWindow(2, 5));
        assertTrue(ShortsPlayerPoolPolicy.prefetchWindow(3, 5).isEmpty());
        assertTrue(ShortsPlayerPoolPolicy.prefetchWindow(4, 5).isEmpty());
        assertTrue(ShortsPlayerPoolPolicy.prefetchWindow(-1, 5).isEmpty());
        assertTrue(ShortsPlayerPoolPolicy.prefetchWindow(0, 0).isEmpty());
    }

    @Test
    public void stepTargetMovesOneValidPageAndRejectsEdges() {
        assertEquals(3, ShortsPlayerPoolPolicy.stepTarget(2, 1, 5));
        assertEquals(1, ShortsPlayerPoolPolicy.stepTarget(2, -1, 5));
        assertEquals(-1, ShortsPlayerPoolPolicy.stepTarget(0, -1, 5));
        assertEquals(-1, ShortsPlayerPoolPolicy.stepTarget(4, 1, 5));
        assertEquals(-1, ShortsPlayerPoolPolicy.stepTarget(2, 0, 5));
        assertEquals(-1, ShortsPlayerPoolPolicy.stepTarget(-1, 1, 0));
    }

    @Test
    public void rapidTargetChangesInvalidateEarlierScheduledWork() {
        ShortsPlayerPoolPolicy.Generation generation = new ShortsPlayerPoolPolicy.Generation();
        long first = generation.next();
        long second = generation.next();
        assertFalse(generation.isCurrent(first));
        assertTrue(generation.isCurrent(second));
        generation.cancel();
        assertFalse(generation.isCurrent(second));
        long third = generation.next();
        assertTrue(generation.isCurrent(third));
        assertEquals(third, generation.current());
    }
}
