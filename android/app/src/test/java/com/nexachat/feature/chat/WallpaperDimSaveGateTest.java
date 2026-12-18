package com.nexachat.feature.chat;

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
}
