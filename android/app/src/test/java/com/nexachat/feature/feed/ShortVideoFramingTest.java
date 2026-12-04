package com.nexachat.feature.feed;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ShortVideoFramingTest {
    @Test
    public void ordinaryVerticalVideoFillsTallPortraitWithoutStretching() {
        assertTrue(ShortVideoStage.canFillPortrait(1080, 2208, 1080, 1920, 1f));
        assertTrue(ShortVideoStage.canFillPortrait(850, 2000, 1000, 2000, 1f));
    }

    @Test
    public void unlikeAspectRatiosKeepTheFullPicture() {
        assertFalse(ShortVideoStage.canFillPortrait(849, 2000, 1000, 2000, 1f));
        assertFalse(ShortVideoStage.canFillPortrait(1080, 2208, 1080, 1350, 1f));
        assertFalse(ShortVideoStage.canFillPortrait(1080, 2208, 1920, 1080, 1f));
        assertFalse(ShortVideoStage.canFillPortrait(2208, 1080, 1080, 1920, 1f));
    }

    @Test
    public void dimensionsBeforeDecoderInitializationKeepFit() {
        assertFalse(ShortVideoStage.canFillPortrait(0, 2208, 1080, 1920, 1f));
        assertFalse(ShortVideoStage.canFillPortrait(1080, 2208, 0, 0, 1f));
        assertFalse(ShortVideoStage.canFillPortrait(1080, 2208, 1080, 1920, Float.NaN));
        assertFalse(ShortVideoStage.canFillPortrait(1080, 2208, 1080, 1920, 2f));
    }
}
