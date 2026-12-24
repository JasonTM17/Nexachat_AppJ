package com.nexachat.feature.groupcall.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
/** JVM contract for the single-shot group-call WebView warmup state machine. */
public final class GroupCallWarmupStateTest {

    @Test
    public void idleSchedulesOnlyOnceAndClaimsOnce() {
        GroupCallWarmupState state = new GroupCallWarmupState();
        assertEquals(GroupCallWarmupState.Phase.IDLE, state.phase());
        assertFalse(state.postponeOnInteraction());
        assertFalse(state.beginRun());
        assertFalse(state.cancelForActivity());
        assertFalse(state.cancelForRoom());
        assertEquals("the real room marks the process warm even without a timer",
                GroupCallWarmupState.Phase.DONE, state.phase());
    }

    @Test
    public void scheduleIsSingleShotUntilClaimed() {
        GroupCallWarmupState state = new GroupCallWarmupState();
        assertTrue(state.schedule());
        assertEquals(GroupCallWarmupState.Phase.SCHEDULED, state.phase());
        assertFalse("a pending timer must not be scheduled twice", state.schedule());
        assertTrue("interaction postpones a pending timer", state.postponeOnInteraction());

        assertTrue(state.beginRun());
        assertEquals(GroupCallWarmupState.Phase.DONE, state.phase());
        assertFalse("a warm process never runs warmup again", state.beginRun());
        assertFalse(state.schedule());
        assertFalse(state.postponeOnInteraction());
        assertFalse(state.requestImmediate());
    }

    @Test
    public void activityCancelReturnsToIdleSoHostCanRearm() {
        GroupCallWarmupState state = new GroupCallWarmupState();
        assertTrue(state.schedule());
        assertTrue(state.cancelForActivity());
        assertEquals(GroupCallWarmupState.Phase.IDLE, state.phase());
        assertFalse("the stale runnable must not claim the run", state.beginRun());
        assertFalse(state.cancelForActivity());

        assertTrue("resuming the host can re-arm after a cancelled call screen", state.schedule());
        assertTrue(state.beginRun());
        assertFalse("a warm process ignores later cancelForActivity", state.cancelForActivity());
    }

    @Test
    public void roomMarksProcessWarmAndDropsPendingRun() {
        GroupCallWarmupState state = new GroupCallWarmupState();
        assertTrue(state.schedule());
        assertTrue("a pending timer must be removed when the room opens", state.cancelForRoom());
        assertEquals(GroupCallWarmupState.Phase.DONE, state.phase());
        assertFalse(state.beginRun());
        assertFalse(state.schedule());
        assertFalse(state.cancelForRoom());
    }

    @Test
    public void backgroundWarmupRunsFromIdleOrScheduledButNeverAfterDone() {
        GroupCallWarmupState idle = new GroupCallWarmupState();
        assertTrue(idle.requestImmediate());
        assertEquals(GroupCallWarmupState.Phase.SCHEDULED, idle.phase());
        assertTrue(idle.beginRun());
        assertFalse(idle.requestImmediate());

        GroupCallWarmupState pending = new GroupCallWarmupState();
        assertTrue(pending.schedule());
        assertTrue(pending.requestImmediate());
        assertTrue(pending.beginRun());
        assertFalse(pending.beginRun());
    }
}
