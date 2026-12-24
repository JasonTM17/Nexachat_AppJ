package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
public final class ShortVideoCommentsPolicyTest {

    @Test
    public void portraitSheetCoversRoughlyTwoThirdsOfTheWindow() {
        float fraction = ShortVideoCommentsPolicy.heightFraction(false, 891, 1f);
        assertEquals(0.68f, fraction, 0.0001f);
        assertTrue("portrait sheet must stay inside the 65-72% band",
                fraction >= 0.65f && fraction <= 0.72f);
        assertEquals(Math.round(2400 * 0.68f),
                ShortVideoCommentsPolicy.sheetHeightPx(2400, false, 891, 1f));
    }

    @Test
    public void compactLandscapeAndLargeTextWindowsExpandTheSheet() {
        assertEquals(0.90f, ShortVideoCommentsPolicy.heightFraction(true, 891, 1f), 0.0001f);
        assertEquals(0.90f, ShortVideoCommentsPolicy.heightFraction(false, 360, 1f), 0.0001f);
        assertEquals(0.90f, ShortVideoCommentsPolicy.heightFraction(false, 891, 1.5f), 0.0001f);
        assertEquals(0.90f, ShortVideoCommentsPolicy.heightFraction(false, 439, 1f), 0.0001f);
        assertTrue(ShortVideoCommentsPolicy.sheetHeightPx(0, false, 891, 1f) == 0);
    }

    @Test
    public void sheetGrowsUpwardForBottomInsetsButNeverPastTheWindow() {
        assertEquals(1632, ShortVideoCommentsPolicy.heightForBottomInset(2400, 1632, 0));
        assertEquals(1776, ShortVideoCommentsPolicy.heightForBottomInset(2400, 1632, 144));
        assertEquals(2400, ShortVideoCommentsPolicy.heightForBottomInset(2400, 1632, 1200));
        assertEquals(1632, ShortVideoCommentsPolicy.heightForBottomInset(2400, 1632, -20));
        assertEquals(1632, ShortVideoCommentsPolicy.heightForBottomInset(0, 1632, 100));
        assertEquals(0, ShortVideoCommentsPolicy.heightForBottomInset(2400, 0, 100));
    }

    @Test
    public void backClosesAnOpenSheetBeforeLeavingShorts() {
        assertEquals(ShortVideoCommentsPolicy.BackAction.CLOSE_SHEET,
                ShortVideoCommentsPolicy.backAction(true));
        assertEquals(ShortVideoCommentsPolicy.BackAction.LEAVE_SHORTS,
                ShortVideoCommentsPolicy.backAction(false));
    }
}
