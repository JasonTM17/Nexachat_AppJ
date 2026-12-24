package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class WallpaperDimSaveGateTest {

    @Test public void keyboardAndAccessibilityChangesSaveImmediately() {
        WallpaperDimSaveGate gate = new WallpaperDimSaveGate();

        assertTrue(gate.changeFromUser(true));
        assertFalse(gate.changeFromUser(false));
    }

    @Test public void touchDragSavesOnceOnReleaseInsteadOfPerStep() {
        WallpaperDimSaveGate gate = new WallpaperDimSaveGate();
        gate.beginTouch();

        assertFalse(gate.changeFromUser(true));
        assertFalse(gate.changeFromUser(true));
        assertTrue(gate.endTouch());
        assertTrue(gate.changeFromUser(true));
    }

    @Test public void observerSyncIgnoresBothProgrammaticAndUserCallbacks() {
        WallpaperDimSaveGate gate = new WallpaperDimSaveGate();

        gate.beginSync();
        assertFalse(gate.changeFromUser(true));
        assertFalse(gate.changeFromUser(false));
        gate.endSync();

        assertTrue(gate.changeFromUser(true));
    }

    @Test public void materialDownSnapBeforeStartTrackingDoesNotSave() {
        WallpaperDimSaveGate gate = new WallpaperDimSaveGate();

        // BaseSlider.onTouchEvent(ACTION_DOWN) outside a vertical scroller: the
        // external OnTouchListener arms the gate, then snapTouchPosition()
        // dispatches fromUser=true before onStartTrackingTouch().
        gate.beginTouch();
        assertFalse("the DOWN snap must not commit", gate.changeFromUser(true));

        // onStartTrackingTouch() calls beginTouch() again while already armed.
        gate.beginTouch();
        assertFalse("moves during the drag must not commit", gate.changeFromUser(true));

        assertTrue("onStopTrackingTouch commits exactly once", gate.endTouch());
        assertFalse("the posted UP/CANCEL cleanup after stop is a no-op", gate.endTouch());
        assertTrue("keyboard/accessibility can save again after release",
                gate.changeFromUser(true));
    }

    @Test public void tapReleaseCommitsOnceEvenThoughDownSnapWasSuppressed() {
        // BaseSlider's tap path runs onStartTrackingTouch, snap, then stop on UP.
        WallpaperDimSaveGate gate = new WallpaperDimSaveGate();
        gate.beginTouch();
        assertFalse(gate.changeFromUser(true)); // DOWN snap
        gate.beginTouch(); // UP: onStartTrackingTouch
        assertFalse(gate.changeFromUser(true)); // UP: snap
        assertTrue(gate.endTouch()); // UP: onStopTrackingTouch
        assertFalse(gate.endTouch()); // posted UP cleanup
    }

    @Test public void postedCancelCleanupClearsArmedTouchWhenStopWasSkipped() {
        WallpaperDimSaveGate gate = new WallpaperDimSaveGate();
        gate.beginTouch();
        assertFalse(gate.changeFromUser(true));

        // If the slider skipped onStopTrackingTouch (for example it became
        // disabled mid-gesture), the posted cleanup must clear the armed state
        // without committing (the binder ignores the returned value), and later
        // controls must save again.
        gate.endTouch(); // posted cleanup: return value is discarded by the binder
        assertFalse(gate.endTouch());
        assertTrue(gate.changeFromUser(true));
    }

    @Test public void duplicateStopCannotSaveTwice() {
        WallpaperDimSaveGate gate = new WallpaperDimSaveGate();
        gate.beginTouch();

        assertTrue(gate.endTouch());
        assertFalse(gate.endTouch());
        assertFalse(gate.endTouch());
    }

    @Test public void endTouchDuringObserverSyncDoesNotCommit() {
        WallpaperDimSaveGate gate = new WallpaperDimSaveGate();
        gate.beginTouch();
        gate.beginSync();

        assertFalse(gate.endTouch());
        gate.endSync();
        assertFalse("the gesture stays released after a synced stop", gate.endTouch());
        assertTrue(gate.changeFromUser(true));
    }
}
