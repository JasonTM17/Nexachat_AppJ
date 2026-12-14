package com.nexachat.feature.ask;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AskViewportTest {
    @Test public void keyboardKeepsLatestSourcesVisibleOnlyWhenAlreadyAtEnd() {
        assertTrue(AskBottomSheetFragment.keepLatestVisible(600, 300, 850, 250));
        assertTrue(AskBottomSheetFragment.keepLatestVisible(600, 300, 500, 0));
        assertFalse(AskBottomSheetFragment.keepLatestVisible(600, 300, 850, 50));
        assertFalse(AskBottomSheetFragment.keepLatestVisible(300, 600, 850, 550));
    }
}
