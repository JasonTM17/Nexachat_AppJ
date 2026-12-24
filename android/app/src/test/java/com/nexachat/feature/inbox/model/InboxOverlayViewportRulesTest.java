package com.nexachat.feature.inbox.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class InboxOverlayViewportRulesTest {

    @Test
    public void socialRailsRenderOnlyForUnfilteredAllInbox() {
        assertTrue(InboxOverlayViewportRules.showSocialRails(InboxFilter.ALL, false));
        assertFalse(InboxOverlayViewportRules.showSocialRails(InboxFilter.UNREAD, false));
        assertFalse(InboxOverlayViewportRules.showSocialRails(InboxFilter.GROUPS, false));
        assertFalse(InboxOverlayViewportRules.showSocialRails(InboxFilter.ARCHIVED, false));
        assertFalse(InboxOverlayViewportRules.showSocialRails(InboxFilter.ALL, true));
    }

    @Test
    public void overlayPaddingAddsVisibleHeaderAndFabClearanceWhilePreservingScrollFloor() {
        assertEquals(620, InboxOverlayViewportRules.computeOverlayPaddingBottom(
                1600, 500, 120, 180));
        assertEquals(120, InboxOverlayViewportRules.computeOverlayPaddingBottom(
                1600, 0, 120, 180));
        assertEquals(700, InboxOverlayViewportRules.computeOverlayPaddingBottom(
                900, 820, 120, 200));
        assertEquals(0, InboxOverlayViewportRules.computeOverlayPaddingBottom(
                100, 500, 120, 200));
    }

    @Test
    public void compactEmptyModeEngagesWhenUsableHeightBelowHeaderIsTight() {
        assertTrue(InboxOverlayViewportRules.shouldUseCompactEmptyState(1000, 520, 120, 480));
        assertFalse(InboxOverlayViewportRules.shouldUseCompactEmptyState(1600, 400, 120, 480));
        assertFalse(InboxOverlayViewportRules.shouldUseCompactEmptyState(0, 400, 120, 480));
    }

    @Test
    public void requiredHeaderCollapseDeltaCollapsesOnlyMissingPortion() {
        assertEquals(0, InboxOverlayViewportRules.requiredHeaderCollapseDelta(1200, 600, 300));
        assertEquals(200, InboxOverlayViewportRules.requiredHeaderCollapseDelta(1000, 900, 300));
        assertEquals(400, InboxOverlayViewportRules.requiredHeaderCollapseDelta(700, 800, 300));
        assertEquals(800, InboxOverlayViewportRules.requiredHeaderCollapseDelta(700, 800, 900));
        assertEquals(0, InboxOverlayViewportRules.requiredHeaderCollapseDelta(0, 800, 300));
    }
}
