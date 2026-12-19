package com.nexachat.feature.ask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.nexachat.R;
import org.junit.Test;

public final class AskSheetPolicyTest {

    @Test
    public void newThreadAsksForConfirmationOnlyWhenMultiTurn() {
        assertFalse(AskSheetPolicy.confirmNewThread(0));
        assertFalse("a single turn clears immediately as before", AskSheetPolicy.confirmNewThread(1));
        assertTrue(AskSheetPolicy.confirmNewThread(2));
        assertTrue(AskSheetPolicy.confirmNewThread(8));
    }

    @Test
    public void composerCounterSwitchesLabelForFollowUps() {
        assertEquals(R.string.ask_question_counter, AskSheetPolicy.counterLabelRes(false));
        assertEquals(R.string.ask_follow_up_counter, AskSheetPolicy.counterLabelRes(true));
    }
}
