package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import org.junit.Test;
/** Pure sizing contracts for the chat options sheet: scroll cap, chrome and small screens. */
public final class ChatOverflowMetricsTest {

    @Test
    public void capsScrollAreaToTheSheetScreenBudgetMinusChrome() {
        // 80% of 2400px = 1920px sheet budget; 500px of handle/header/quick actions leaves 1420px.
        assertEquals(1420, ChatOverflowMetrics.scrollHeightPx(2400, 500, 3000));
    }

    @Test
    public void shortContentKeepsTheSheetHuggingItsRows() {
        assertEquals(420, ChatOverflowMetrics.scrollHeightPx(2400, 500, 420));
        assertEquals(1420, ChatOverflowMetrics.scrollHeightPx(2400, 500, 1420));
    }

    @Test
    public void largeTypeOnSmallScreensKeepsAMinimumScrollableList() {
        // 80% of 1000px = 800px; 900px chrome leaves nothing, so the list keeps 20% of the screen.
        assertEquals(200, ChatOverflowMetrics.scrollHeightPx(1000, 900, 2000));
        // 200% font: chrome 700px on a 1200px screen -> 960 - 700 = 260px still above the 240px floor.
        assertEquals(260, ChatOverflowMetrics.scrollHeightPx(1200, 700, 2400));
    }

    @Test
    public void chromeIsMeasuredAsRootHeightOutsideTheScrollArea() {
        assertEquals(460, ChatOverflowMetrics.chromeHeightPx(2460, 2000));
        assertEquals(0, ChatOverflowMetrics.chromeHeightPx(300, 400));
    }

    @Test
    public void degenerateMeasurementsNeverProduceNegativeOrZeroHeights() {
        assertEquals(0, ChatOverflowMetrics.scrollHeightPx(2400, 500, 0));
        assertEquals(0, ChatOverflowMetrics.scrollHeightPx(2400, 500, -10));
        assertEquals(300, ChatOverflowMetrics.scrollHeightPx(0, 500, 300));
        // Negative chrome is clamped to zero, leaving the full 80% sheet budget for the list.
        assertEquals(1920, ChatOverflowMetrics.scrollHeightPx(2400, -50, 3000));
    }
}
