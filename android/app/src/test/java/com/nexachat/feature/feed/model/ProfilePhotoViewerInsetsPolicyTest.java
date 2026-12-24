package com.nexachat.feature.feed.model;

import static org.junit.Assert.assertEquals;
import org.junit.Test;
public final class ProfilePhotoViewerInsetsPolicyTest {

    @Test
    public void offsetAddsNonNegativeInsetsToTheBaseValue() {
        assertEquals(8, ProfilePhotoViewerInsetsPolicy.offset(8, 0));
        assertEquals(32, ProfilePhotoViewerInsetsPolicy.offset(8, 24));
        assertEquals(24, ProfilePhotoViewerInsetsPolicy.offset(24, 0));
        assertEquals(64, ProfilePhotoViewerInsetsPolicy.offset(16, 48));
    }

    @Test
    public void offsetIgnoresNegativeBaseOrInset() {
        assertEquals(8, ProfilePhotoViewerInsetsPolicy.offset(-5, 8));
        assertEquals(8, ProfilePhotoViewerInsetsPolicy.offset(8, -12));
        assertEquals(0, ProfilePhotoViewerInsetsPolicy.offset(-3, -4));
    }
}
