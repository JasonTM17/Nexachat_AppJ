package com.nexachat.core.common;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

/** STOMP-aware cadence that stops 30 s REST fallback ticks while realtime is connected. */
public final class RealtimePollingCadenceTest {

    private static final long FALLBACK_MS = 30_000L;
    private static final long RECONCILE_MS = RealtimePollingCadence.RECONCILE_INTERVAL_MS;
    private static final long NOTES_MS = RealtimePollingCadence.NOTES_RECONCILE_INTERVAL_MS;

    private static RealtimePollingCadence.ConnectionStep connectedAt(
            RealtimePollingCadence cadence, boolean connected, long nowMs) {
        return cadence.onConnectionState(connected, FALLBACK_MS, RECONCILE_MS, nowMs);
    }

    @Test
    public void cadenceConstantsKeepSlowReconcileAndFasterNotesRefresh() {
        assertEquals(300_000L, RECONCILE_MS);
        assertEquals(120_000L, NOTES_MS);
        assertEquals(30_000L, RealtimePollingCadence.intervalMs(false, FALLBACK_MS, RECONCILE_MS));
        assertEquals(RECONCILE_MS, RealtimePollingCadence.intervalMs(true, FALLBACK_MS, RECONCILE_MS));
        assertTrue("notes reconcile faster than inbox/contacts because they have no STOMP push",
                NOTES_MS < RECONCILE_MS);
        assertTrue("connected reconciles stay slower than the 15 s resume throttle",
                NOTES_MS > 15_000L);
    }

    @Test
    public void firstConnectedObservationSelectsReconcileWithoutExtraRefresh() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        RealtimePollingCadence.ConnectionStep step = connectedAt(cadence, true, 0L);

        assertTrue(cadence.isInitialized());
        assertTrue(cadence.isConnected());
        assertEquals(RECONCILE_MS, cadence.currentIntervalMs(FALLBACK_MS, RECONCILE_MS));
        assertEquals(RECONCILE_MS, step.intervalMs());
        assertTrue(step.changed());
        assertFalse("the screen already refreshes on resume", step.refreshNow());
    }

    @Test
    public void firstDisconnectedObservationKeepsFallback() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        RealtimePollingCadence.ConnectionStep step = connectedAt(cadence, false, 0L);

        assertTrue(cadence.isInitialized());
        assertFalse(cadence.isConnected());
        assertEquals(FALLBACK_MS, cadence.currentIntervalMs(FALLBACK_MS, RECONCILE_MS));
        assertEquals(FALLBACK_MS, step.intervalMs());
        assertTrue(step.changed());
        assertFalse(step.refreshNow());
    }

    @Test
    public void repeatedIdenticalStateIsNoOp() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        connectedAt(cadence, true, 0L);

        RealtimePollingCadence.ConnectionStep repeat = connectedAt(cadence, true, 1_000L);
        assertFalse(repeat.changed());
        assertFalse(repeat.refreshNow());
        assertEquals(RECONCILE_MS, repeat.intervalMs());

        RealtimePollingCadence offline = new RealtimePollingCadence();
        connectedAt(offline, false, 0L);
        RealtimePollingCadence.ConnectionStep repeatOffline = connectedAt(offline, false, 1_000L);
        assertFalse(repeatOffline.changed());
        assertFalse(repeatOffline.refreshNow());
        assertEquals(FALLBACK_MS, repeatOffline.intervalMs());
    }

    @Test
    public void disconnectSwitchesToFallbackWithoutImmediateRefresh() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        connectedAt(cadence, true, 0L);

        RealtimePollingCadence.ConnectionStep step = connectedAt(cadence, false, 1_000L);
        assertTrue(step.changed());
        assertFalse(step.refreshNow());
        assertEquals(FALLBACK_MS, step.intervalMs());
        assertFalse(cadence.isConnected());
        assertEquals(FALLBACK_MS, cadence.currentIntervalMs(FALLBACK_MS, RECONCILE_MS));
    }

    @Test
    public void reconnectRequestsImmediateRefreshAndReconcileCadence() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        connectedAt(cadence, false, 0L);

        RealtimePollingCadence.ConnectionStep step = connectedAt(cadence, true, 5_000L);
        assertTrue(step.changed());
        assertTrue("reconnect catches up on changes missed while disconnected", step.refreshNow());
        assertEquals(RECONCILE_MS, step.intervalMs());
        assertTrue(cadence.isConnected());

        RealtimePollingCadence.ConnectionStep repeat = connectedAt(cadence, true, 6_000L);
        assertFalse(repeat.changed());
        assertFalse(repeat.refreshNow());
    }

    @Test
    public void connectedTimerNeverPollsAtTheThirtySecondFallbackCadence() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        connectedAt(cadence, true, 0L);

        // A 30 s fallback timer that fires after the socket opened must not hit REST.
        RealtimePollingCadence.TickStep early =
                cadence.onTimerTick(FALLBACK_MS, FALLBACK_MS, RECONCILE_MS);
        assertFalse("connected screen must not issue the 30 s REST poll", early.refreshNow());
        assertEquals(RECONCILE_MS - FALLBACK_MS, early.nextDelayMs());

        RealtimePollingCadence.TickStep reconcile =
                cadence.onTimerTick(RECONCILE_MS, FALLBACK_MS, RECONCILE_MS);
        assertTrue("slow reconcile still refreshes once the window elapsed", reconcile.refreshNow());
        assertEquals(RECONCILE_MS, reconcile.nextDelayMs());

        RealtimePollingCadence.TickStep next =
                cadence.onTimerTick(2 * RECONCILE_MS, FALLBACK_MS, RECONCILE_MS);
        assertTrue(next.refreshNow());
        assertEquals(RECONCILE_MS, next.nextDelayMs());

        RealtimePollingCadence.TickStep earlyAfterReconcile = cadence.onTimerTick(
                2 * RECONCILE_MS + FALLBACK_MS, FALLBACK_MS, RECONCILE_MS);
        assertFalse(earlyAfterReconcile.refreshNow());
        assertEquals(RECONCILE_MS - FALLBACK_MS, earlyAfterReconcile.nextDelayMs());
    }

    @Test
    public void disconnectedTimerPollsRestOnEveryFallbackTick() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        connectedAt(cadence, false, 0L);

        RealtimePollingCadence.TickStep first =
                cadence.onTimerTick(FALLBACK_MS, FALLBACK_MS, RECONCILE_MS);
        assertTrue(first.refreshNow());
        assertEquals(FALLBACK_MS, first.nextDelayMs());

        RealtimePollingCadence.TickStep second =
                cadence.onTimerTick(2 * FALLBACK_MS, FALLBACK_MS, RECONCILE_MS);
        assertTrue(second.refreshNow());
        assertEquals(FALLBACK_MS, second.nextDelayMs());
    }

    @Test
    public void fallbackTickRacingReconnectIsDeferredToTheReconcileWindow() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        connectedAt(cadence, false, 0L);
        cadence.onTimerTick(FALLBACK_MS, FALLBACK_MS, RECONCILE_MS);
        connectedAt(cadence, true, FALLBACK_MS + 5_000L);

        // A stale 30 s timer fires right after reconnect: no second REST call.
        RealtimePollingCadence.TickStep raced =
                cadence.onTimerTick(FALLBACK_MS + 10_000L, FALLBACK_MS, RECONCILE_MS);
        assertFalse(raced.refreshNow());
        assertEquals(RECONCILE_MS - 5_000L, raced.nextDelayMs());

        RealtimePollingCadence.TickStep due = cadence.onTimerTick(
                FALLBACK_MS + 5_000L + RECONCILE_MS, FALLBACK_MS, RECONCILE_MS);
        assertTrue(due.refreshNow());
        assertEquals(RECONCILE_MS, due.nextDelayMs());
    }

    @Test
    public void disconnectedTicksKeepPollingAfterAConnectedReconcile() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        connectedAt(cadence, true, 0L);
        cadence.onTimerTick(RECONCILE_MS, FALLBACK_MS, RECONCILE_MS);

        connectedAt(cadence, false, RECONCILE_MS + 1_000L);
        RealtimePollingCadence.TickStep tick =
                cadence.onTimerTick(RECONCILE_MS + 1_000L + FALLBACK_MS, FALLBACK_MS, RECONCILE_MS);
        assertTrue("closing STOMP restores the 30 s fallback poll", tick.refreshNow());
        assertEquals(FALLBACK_MS, tick.nextDelayMs());
    }

    @Test
    public void notesCadenceSlowsWhileConnectedButStillRefreshes() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        cadence.onConnectionState(true, FALLBACK_MS, NOTES_MS, 0L);

        assertEquals(NOTES_MS, cadence.currentIntervalMs(FALLBACK_MS, NOTES_MS));
        RealtimePollingCadence.TickStep early =
                cadence.onTimerTick(FALLBACK_MS, FALLBACK_MS, NOTES_MS);
        assertFalse("notes must not keep the 30 s REST poll while STOMP is open", early.refreshNow());
        assertEquals(NOTES_MS - FALLBACK_MS, early.nextDelayMs());

        RealtimePollingCadence.TickStep due = cadence.onTimerTick(NOTES_MS, FALLBACK_MS, NOTES_MS);
        assertTrue("notes have no STOMP push and still reconcile", due.refreshNow());
        assertEquals(NOTES_MS, due.nextDelayMs());

        cadence.onConnectionState(false, FALLBACK_MS, NOTES_MS, NOTES_MS + 1_000L);
        RealtimePollingCadence.TickStep fallback =
                cadence.onTimerTick(NOTES_MS + 1_000L + FALLBACK_MS, FALLBACK_MS, NOTES_MS);
        assertTrue("notes return to the 30 s fallback when STOMP is down", fallback.refreshNow());
        assertEquals(FALLBACK_MS, fallback.nextDelayMs());
    }

    @Test
    public void backwardClockJumpTriggersReconcileImmediately() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        connectedAt(cadence, true, 0L);
        cadence.onTimerTick(10 * RECONCILE_MS, FALLBACK_MS, RECONCILE_MS);

        RealtimePollingCadence.TickStep jumped =
                cadence.onTimerTick(1_000L, FALLBACK_MS, RECONCILE_MS);
        assertTrue(jumped.refreshNow());
        assertEquals(RECONCILE_MS, jumped.nextDelayMs());
    }

    @Test
    public void resetClearsStateSoNextObservationIsTreatedAsInitial() {
        RealtimePollingCadence cadence = new RealtimePollingCadence();
        connectedAt(cadence, false, 0L);
        cadence.onTimerTick(FALLBACK_MS, FALLBACK_MS, RECONCILE_MS);
        cadence.reset();

        assertFalse(cadence.isInitialized());
        assertFalse(cadence.isConnected());
        assertEquals(FALLBACK_MS, cadence.currentIntervalMs(FALLBACK_MS, RECONCILE_MS));

        RealtimePollingCadence.ConnectionStep step = connectedAt(cadence, true, 100_000L);
        assertTrue(step.changed());
        assertFalse("resume refreshes on its own after a reset", step.refreshNow());
        assertEquals(RECONCILE_MS, step.intervalMs());
        assertFalse(cadence.onTimerTick(100_000L + FALLBACK_MS, FALLBACK_MS, RECONCILE_MS).refreshNow());
        assertTrue(cadence.onTimerTick(100_000L + RECONCILE_MS, FALLBACK_MS, RECONCILE_MS).refreshNow());
    }
}
