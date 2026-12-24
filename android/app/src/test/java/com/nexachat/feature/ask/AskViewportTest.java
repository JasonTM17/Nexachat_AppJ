package com.nexachat.feature.ask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import com.nexachat.feature.ask.model.AskSheetViewport;
import com.nexachat.feature.ask.ui.AskBottomSheetFragment;
public class AskViewportTest {
    @Test public void openingAnswerKeepsItsFirstLineAboveLongSourcesOnSmallScreens() {
        assertEquals(84, AskBottomSheetFragment.answerScrollY(980, 368, 84));
        assertEquals(610, AskBottomSheetFragment.answerScrollY(1180, 368, 610));
        assertEquals(300, AskBottomSheetFragment.answerScrollY(900, 600, 610));
        assertEquals(0, AskBottomSheetFragment.answerScrollY(450, 600, 84));
    }

    @Test public void keyboardKeepsLatestSourcesVisibleOnlyWhenAlreadyAtEnd() {
        assertTrue(AskBottomSheetFragment.keepLatestVisible(600, 300, 850, 250));
        assertTrue(AskBottomSheetFragment.keepLatestVisible(600, 300, 500, 0));
        assertFalse(AskBottomSheetFragment.keepLatestVisible(600, 300, 850, 50));
        assertFalse(AskBottomSheetFragment.keepLatestVisible(300, 600, 850, 550));
    }

    @Test public void closedKeyboardKeepsNinetyPercentSheetAboveTheNavBar() {
        // 800dp-tall phone at 3x: 2400px window, 24dp status bar (72px), 16dp gesture bar (48px).
        int height = AskSheetViewport.sheetHeight(2400, 72, 48, 0);
        int usable = 2400 - 72 - 48;
        assertEquals(Math.round(usable * 0.9f) + 48, height);
        // The top reveal is 10% of the usable height below the status bar.
        assertEquals(72 + Math.round(usable * 0.1f), 2400 - height);
        assertEquals(48, AskSheetViewport.bottomInset(48, 0));
    }

    @Test public void openKeyboardGrowsTheSheetAboveTheImeWithoutDoublePadding() {
        // Edge-to-edge window that the IME does not resize: full height, 300dp keyboard (900px).
        int height = AskSheetViewport.sheetHeight(2400, 72, 48, 900);
        assertEquals(2400 - 72, height);
        assertEquals("keyboard replaces the nav bar in the bottom inset",
                900, AskSheetViewport.bottomInset(48, 900));
        assertEquals(2400 - 72 - 900, AskSheetViewport.visibleContentHeight(2400, 72, 900));
        // A small floating keyboard (20dp) only lifts the sheet by the few pixels it adds
        // over the nav bar, and never pushes the sheet top above the status bar.
        int content = Math.round((2400 - 72 - 48) * 0.9f);
        int closedHeight = content + 48;
        assertEquals(content + 60, AskSheetViewport.sheetHeight(2400, 72, 48, 60));
        assertEquals(2400 - closedHeight, 300);
        assertEquals(2400 - 72, AskSheetViewport.sheetHeight(2400, 72, 48, 2000));
    }

    @Test public void resizedWindowForTheKeyboardFitsWithoutDoublePadding() {
        // Pre-15 adjustResize: window itself shrank to 1200px and reports no IME inset.
        int height = AskSheetViewport.sheetHeight(1200, 0, 0, 0);
        assertEquals(1080, height);
        assertTrue(height <= 1200);
        assertEquals(0, AskSheetViewport.bottomInset(0, 0));
    }

    @Test public void landscapeAndSmallScreensCapAtTheWindowBelowTheTopInset() {
        // 360dp-tall landscape window at 2.5x = 900px, 24dp status bar (60px), 48dp nav (120px),
        // 160dp keyboard (400px): sheet fills everything below the status bar.
        int height = AskSheetViewport.sheetHeight(900, 60, 120, 400);
        assertEquals(900 - 60, height);
        assertEquals(440, AskSheetViewport.visibleContentHeight(900, 60, 400));

        // Tiny 280dp-tall window at 2x = 560px, top inset 48px, 48dp nav (96px):
        // usable = 416, content = 374, sheet = 470 <= 512.
        assertEquals(374 + 96, AskSheetViewport.sheetHeight(560, 48, 96, 0));
        // Keyboard taller than the whole usable area never makes the sheet exceed the window.
        assertEquals(560 - 48, AskSheetViewport.sheetHeight(560, 48, 96, 520));
    }

    @Test public void degenerateHeightsNeverProduceNegativeOrZeroSizeNoise() {
        assertEquals(0, AskSheetViewport.sheetHeight(0, 72, 48, 900));
        assertEquals(0, AskSheetViewport.sheetHeight(-10, 72, 48, 900));
        assertEquals(0, AskSheetViewport.sheetHeight(72, 72, 48, 0));
        assertEquals(0, AskSheetViewport.sheetHeight(60, 72, 48, 0));
        assertEquals(0, AskSheetViewport.bottomInset(-4, -8));
        assertEquals(0, AskSheetViewport.visibleContentHeight(0, 72, 48));
        assertEquals(0, AskSheetViewport.visibleContentHeight(100, 200, 0));
        // Window shorter than the nav bar still yields the remaining strip, never a negative height.
        assertEquals(20, AskSheetViewport.sheetHeight(100, 80, 48, 0));
        assertEquals(0, AskSheetViewport.sheetHeight(100, 120, 48, 0));
    }

    @Test public void chromeCollapsesOnlyWhenTheVisibleContentAreaIsShort() {
        // Portrait phone, density 3 (800dp tall): keyboard open leaves 476dp -> full chrome.
        assertFalse(AskSheetViewport.compactChrome(2400, 72, 48, 900, 3f));
        assertFalse(AskSheetViewport.compactChrome(2400, 72, 48, 0, 3f));
        // Landscape/small window, density 2.5 (360dp tall): keyboard leaves 176dp -> compact.
        assertTrue(AskSheetViewport.compactChrome(900, 60, 120, 400, 2.5f));
        // Extra-large font windows can be short even without a keyboard.
        assertTrue(AskSheetViewport.compactChrome(560, 48, 96, 0, 2f));
        assertFalse("no window yet keeps the default chrome",
                AskSheetViewport.compactChrome(0, 72, 48, 900, 3f));
    }
}
