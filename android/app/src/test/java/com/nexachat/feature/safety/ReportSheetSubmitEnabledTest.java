package com.nexachat.feature.safety;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import com.nexachat.feature.safety.ui.ReportSheetFragment;
public class ReportSheetSubmitEnabledTest {

    @Test
    public void submitNeedsAReasonAndNoPendingOrStaleSubmission() {
        assertTrue(ReportSheetFragment.submitEnabled(false, false, true));
        assertFalse("no reason selected", ReportSheetFragment.submitEnabled(false, false, false));
        assertFalse("submission in flight", ReportSheetFragment.submitEnabled(true, false, true));
        assertFalse("stale target", ReportSheetFragment.submitEnabled(false, true, true));
        assertFalse("reason change during a submission stays disabled",
                ReportSheetFragment.submitEnabled(true, false, true));
    }
}
