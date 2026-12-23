package com.nexachat.core.common;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public final class RefreshThrottleTest {

    @Test
    public void firstCallAlwaysRefreshesAndThenThrottlesWithinInterval() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        RefreshThrottle throttle = new RefreshThrottle(clock::get);

        assertTrue(throttle.shouldRefresh(15_000L));
        clock.addAndGet(14_999L);
        assertFalse(throttle.shouldRefresh(15_000L));
        clock.addAndGet(1L);
        assertTrue(throttle.shouldRefresh(15_000L));
        assertFalse(throttle.shouldRefresh(15_000L));
    }

    @Test
    public void markRefreshedCountsFinalPassiveRefreshes() {
        AtomicLong clock = new AtomicLong(5_000L);
        RefreshThrottle throttle = new RefreshThrottle(clock::get);
        throttle.markRefreshed();

        assertFalse(throttle.shouldRefresh(30_000L));
        clock.addAndGet(30_000L);
        assertTrue(throttle.shouldRefresh(30_000L));
    }

    @Test
    public void zeroIntervalAllowsEveryCall() {
        AtomicLong clock = new AtomicLong(5_000L);
        RefreshThrottle throttle = new RefreshThrottle(clock::get);

        assertTrue(throttle.shouldRefresh(0L));
        assertTrue(throttle.shouldRefresh(0L));
    }

    @Test
    public void backwardClockJumpStillAllowsRecoveryRefresh() {
        AtomicLong clock = new AtomicLong(10_000L);
        RefreshThrottle throttle = new RefreshThrottle(clock::get);
        assertTrue(throttle.shouldRefresh(15_000L));

        clock.set(1_000L);
        assertTrue(throttle.shouldRefresh(15_000L));
    }

    @Test
    public void resetMakesNextCallRefreshAgain() {
        AtomicLong clock = new AtomicLong(10_000L);
        RefreshThrottle throttle = new RefreshThrottle(clock::get);
        assertTrue(throttle.shouldRefresh(15_000L));
        throttle.reset();

        assertTrue(throttle.shouldRefresh(15_000L));
    }
}
