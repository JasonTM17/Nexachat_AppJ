package com.nexachat.feature.chat.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class ScheduleButtonRulesTest {

    @Test
    public void visibleWhenDraftSendableComposeModeWideAndNotE2ee() {
        assertTrue(ScheduleButtonRules.shouldShow(true, false, false, false, 360));
        assertTrue(ScheduleButtonRules.shouldShow(true, false, false, false, 432));
    }

    @Test
    public void hiddenForBlankDraftEditingRecordingE2eeAndNarrowWindows() {
        assertFalse("blank draft", ScheduleButtonRules.shouldShow(false, false, false, false, 360));
        assertFalse("edit mode", ScheduleButtonRules.shouldShow(true, true, false, false, 360));
        assertFalse("recording", ScheduleButtonRules.shouldShow(true, false, true, false, 360));
        assertFalse("E2EE chat", ScheduleButtonRules.shouldShow(true, false, false, true, 360));
        assertFalse("narrow window", ScheduleButtonRules.shouldShow(true, false, false, false, 359));
        assertFalse("zero width", ScheduleButtonRules.shouldShow(true, false, false, false, 0));
    }

    @Test
    public void minimumWidthMatchesCompactPhoneBreakpoint() {
        assertEquals(360, ScheduleButtonRules.MIN_WINDOW_WIDTH_DP);
        assertTrue(ScheduleButtonRules.shouldShow(
                true, false, false, false, ScheduleButtonRules.MIN_WINDOW_WIDTH_DP));
        assertFalse(ScheduleButtonRules.shouldShow(
                true, false, false, false, ScheduleButtonRules.MIN_WINDOW_WIDTH_DP - 1));
    }
}
