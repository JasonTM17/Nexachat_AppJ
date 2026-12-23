package com.nexachat.feature.ask;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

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
}
