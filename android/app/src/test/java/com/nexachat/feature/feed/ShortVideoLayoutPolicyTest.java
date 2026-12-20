package com.nexachat.feature.feed;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ShortVideoLayoutPolicyTest {
    @Test
    public void overlaysTallPortraitAtNarrowWidths() {
        assertTrue(ShortVideoLayoutPolicy.useOverlay(320, 640, 1.0f, false));
    }

    @Test
    public void usesOverlayAtMinimumHeight() {
        assertFalse(ShortVideoLayoutPolicy.useOverlay(412, 439, 1.0f, false));
        assertTrue(ShortVideoLayoutPolicy.useOverlay(412, 440, 1.0f, false));
    }

    @Test
    public void keepsLargeTextInAccessibleLayouts() {
        assertTrue(ShortVideoLayoutPolicy.useOverlay(320, 640, 1.49f, false));
        assertFalse(ShortVideoLayoutPolicy.useOverlay(320, 640, 1.5f, false));
        assertFalse(ShortVideoLayoutPolicy.useOverlay(320, 640, 2.0f, false));
    }

    @Test
    public void keepsLandscapeInAlternateLayouts() {
        assertFalse(ShortVideoLayoutPolicy.useOverlay(840, 560, 1.0f, true));
    }

    @Test
    public void compactRailAppliesOnlyToShortOverlayWindows() {
        assertTrue(ShortVideoLayoutPolicy.useCompactRail(440));
        assertTrue(ShortVideoLayoutPolicy.useCompactRail(599));
        assertFalse(ShortVideoLayoutPolicy.useCompactRail(600));
        assertFalse(ShortVideoLayoutPolicy.useCompactRail(750));
    }
}
