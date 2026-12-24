package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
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

    @Test
    public void feedTabsStayInlineOnlyInTheImmersiveOverlay() {
        assertEquals(ShortVideoLayoutPolicy.HeaderTabsPlacement.INLINE_OVERLAY,
                ShortVideoLayoutPolicy.headerTabsPlacement(320, 640, 1.0f, false));
        assertEquals(ShortVideoLayoutPolicy.HeaderTabsPlacement.INLINE_OVERLAY,
                ShortVideoLayoutPolicy.headerTabsPlacement(412, 440, 1.49f, false));
    }

    @Test
    public void compactLandscapeAndLargeFontStackTabsBelowToolbar() {
        assertEquals(ShortVideoLayoutPolicy.HeaderTabsPlacement.STACKED_BELOW_TOOLBAR,
                ShortVideoLayoutPolicy.headerTabsPlacement(412, 439, 1.0f, false));
        assertEquals(ShortVideoLayoutPolicy.HeaderTabsPlacement.STACKED_BELOW_TOOLBAR,
                ShortVideoLayoutPolicy.headerTabsPlacement(840, 560, 1.0f, true));
        assertEquals(ShortVideoLayoutPolicy.HeaderTabsPlacement.STACKED_BELOW_TOOLBAR,
                ShortVideoLayoutPolicy.headerTabsPlacement(320, 640, 1.5f, false));
        assertEquals(ShortVideoLayoutPolicy.HeaderTabsPlacement.STACKED_BELOW_TOOLBAR,
                ShortVideoLayoutPolicy.headerTabsPlacement(320, 640, 2.0f, false));
        assertEquals(ShortVideoLayoutPolicy.HeaderTabsPlacement.STACKED_BELOW_TOOLBAR,
                ShortVideoLayoutPolicy.headerTabsPlacement(360, 400, 1.0f, false));
    }

    @Test
    public void shortsOwnsTheFullWindowInPortraitOverlayAndLandscape() {
        // Portrait tall overlay hides the dock (unchanged).
        assertTrue(ShortVideoLayoutPolicy.hidesDock(412, 915, 1.0f, false));
        // Landscape hides the dock even though it uses the non-overlay split/scroll layouts.
        assertTrue(ShortVideoLayoutPolicy.hidesDock(915, 412, 1.0f, true));
        assertTrue(ShortVideoLayoutPolicy.hidesDock(714, 343, 1.0f, true));
        assertTrue(ShortVideoLayoutPolicy.hidesDock(800, 360, 2.0f, true));
        // Compact or large-font portrait keeps the dock and the fallback layouts.
        assertFalse(ShortVideoLayoutPolicy.hidesDock(320, 400, 1.0f, false));
        assertFalse(ShortVideoLayoutPolicy.hidesDock(412, 915, 1.5f, false));
        assertFalse(ShortVideoLayoutPolicy.hidesDock(412, 915, 2.0f, false));
    }

    @Test
    public void landscapeKeepsDockHiddenButStillLeavesTheOverlayForThePlayer() {
        assertFalse(ShortVideoLayoutPolicy.useOverlay(714, 343, 1.0f, true));
        assertFalse(ShortVideoLayoutPolicy.useOverlay(915, 412, 1.0f, true));
        assertFalse(ShortVideoLayoutPolicy.useOverlay(800, 360, 1.5f, true));
        assertTrue(ShortVideoLayoutPolicy.useOverlay(343, 714, 1.0f, false));
    }

    @Test
    public void inlineLandscapeHeaderOnlyOnWideEnoughNormalFontLandscape() {
        // Emulator 900x1875 @420dpi in landscape is ~714x343dp.
        assertTrue(ShortVideoLayoutPolicy.inlineLandscapeHeader(714, 343, 1.0f, true));
        assertTrue(ShortVideoLayoutPolicy.inlineLandscapeHeader(915, 412, 1.0f, true));
        assertTrue(ShortVideoLayoutPolicy.inlineLandscapeHeader(840, 560, 1.0f, true));
        // Minimum width boundary.
        assertFalse(ShortVideoLayoutPolicy.inlineLandscapeHeader(559, 343, 1.0f, true));
        assertTrue(ShortVideoLayoutPolicy.inlineLandscapeHeader(560, 343, 1.0f, true));
        // Medium font scales need proportionally more width before tabs share the toolbar row.
        assertTrue(ShortVideoLayoutPolicy.inlineLandscapeHeader(714, 343, 1.2f, true));
        assertFalse(ShortVideoLayoutPolicy.inlineLandscapeHeader(671, 343, 1.2f, true));
        assertFalse(ShortVideoLayoutPolicy.inlineLandscapeHeader(714, 343, 1.3f, true));
        assertTrue(ShortVideoLayoutPolicy.inlineLandscapeHeader(840, 560, 1.2f, true));
        // Large fonts keep the stacked toolbar + tabs row so labels never overlap the title.
        assertFalse(ShortVideoLayoutPolicy.inlineLandscapeHeader(714, 343, 1.49f, true));
        assertFalse(ShortVideoLayoutPolicy.inlineLandscapeHeader(714, 343, 1.5f, true));
        assertFalse(ShortVideoLayoutPolicy.inlineLandscapeHeader(714, 343, 2.0f, true));
        // Portrait never moves the tabs inline in the non-overlay fallback.
        assertFalse(ShortVideoLayoutPolicy.inlineLandscapeHeader(412, 915, 1.0f, false));
        assertFalse(ShortVideoLayoutPolicy.inlineLandscapeHeader(320, 640, 1.0f, false));
    }
}
