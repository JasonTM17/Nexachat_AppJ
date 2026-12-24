package com.nexachat.feature.groupcall.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
/** STOMP connection cadence transitions for active group-call discovery. */
public final class GroupCallRealtimeCadenceTest {

    @Test
    public void initialConnectedStateSelectsThirtySecondsWithoutExtraReconcile() {
        GroupCallRealtimeCadence cadence = new GroupCallRealtimeCadence();
        GroupCallRealtimeCadence.Step step = cadence.onConnectionState(true);

        assertTrue(cadence.isInitialized());
        assertTrue(cadence.isConnected());
        assertEquals(30_000L, cadence.currentIntervalMs());
        assertEquals(30_000L, step.intervalMs());
        assertTrue(step.changed());
        assertFalse("screen already refreshes on resume", step.reconcileNow());
    }

    @Test
    public void initialDisconnectedStateKeepsThreeSecondFallback() {
        GroupCallRealtimeCadence cadence = new GroupCallRealtimeCadence();
        GroupCallRealtimeCadence.Step step = cadence.onConnectionState(false);

        assertTrue(cadence.isInitialized());
        assertFalse(cadence.isConnected());
        assertEquals(3000L, cadence.currentIntervalMs());
        assertEquals(3000L, step.intervalMs());
        assertTrue(step.changed());
        assertFalse(step.reconcileNow());
    }

    @Test
    public void repeatedIdenticalStateIsNoOp() {
        GroupCallRealtimeCadence cadence = new GroupCallRealtimeCadence();
        cadence.onConnectionState(true);

        GroupCallRealtimeCadence.Step repeat = cadence.onConnectionState(true);
        assertFalse(repeat.changed());
        assertFalse(repeat.reconcileNow());
        assertEquals(30_000L, repeat.intervalMs());

        GroupCallRealtimeCadence disconnected = new GroupCallRealtimeCadence();
        disconnected.onConnectionState(false);
        GroupCallRealtimeCadence.Step repeatOffline = disconnected.onConnectionState(false);
        assertFalse(repeatOffline.changed());
        assertFalse(repeatOffline.reconcileNow());
        assertEquals(3000L, repeatOffline.intervalMs());
    }

    @Test
    public void disconnectSwitchesToThreeSecondFallbackWithoutImmediateReconcile() {
        GroupCallRealtimeCadence cadence = new GroupCallRealtimeCadence();
        cadence.onConnectionState(true);

        GroupCallRealtimeCadence.Step step = cadence.onConnectionState(false);
        assertTrue(step.changed());
        assertFalse(step.reconcileNow());
        assertEquals(3000L, step.intervalMs());
        assertFalse(cadence.isConnected());
        assertEquals(3000L, cadence.currentIntervalMs());
    }

    @Test
    public void reconnectRequestsImmediateReconcileThenThirtySecondCadence() {
        GroupCallRealtimeCadence cadence = new GroupCallRealtimeCadence();
        cadence.onConnectionState(false);
        GroupCallRealtimeCadence.Step step = cadence.onConnectionState(true);

        assertTrue(step.changed());
        assertTrue("reconnect catches up on events missed while disconnected", step.reconcileNow());
        assertEquals(30_000L, step.intervalMs());
        assertTrue(cadence.isConnected());

        GroupCallRealtimeCadence.Step repeat = cadence.onConnectionState(true);
        assertFalse(repeat.changed());
        assertFalse(repeat.reconcileNow());
    }

    @Test
    public void resetClearsStateSoNextObservationIsTreatedAsInitial() {
        GroupCallRealtimeCadence cadence = new GroupCallRealtimeCadence();
        cadence.onConnectionState(true);
        cadence.reset();

        assertFalse(cadence.isInitialized());
        assertFalse(cadence.isConnected());
        assertEquals(3000L, cadence.currentIntervalMs());

        GroupCallRealtimeCadence.Step step = cadence.onConnectionState(true);
        assertTrue(step.changed());
        assertFalse("after reset the screen refreshes immediately on its own",
                step.reconcileNow());
        assertEquals(30_000L, step.intervalMs());
    }
}
