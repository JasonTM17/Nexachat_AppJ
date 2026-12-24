package com.nexachat.feature.feed;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import com.nexachat.feature.feed.model.PersonalWallpaperEditor.PendingPick;
import org.junit.Test;
import com.nexachat.feature.feed.viewmodel.PersonalWallpaperViewModel;
public final class PhotoPickerContinuityTest {

    @Test
    public void pendingWallpaperPickRestoresTheRevisionThePickerWasOpenedAgainst() {
        PendingPick restored = PendingPick.fromSaved(7L, "rev-7");

        assertNotNull(restored);
        assertEquals(7L, restored.epoch());
        assertEquals("rev-7", restored.revision());
        PersonalWallpaperViewModel.State source = restored.source();
        assertEquals(7L, source.epoch());
        assertEquals("rev-7", source.value().revision);
        assertNull(source.value().preset);
        assertNull(source.value().photo);
        assertFalse(source.busy());
        assertFalse(source.failed());
        assertFalse(source.conflict());
    }

    @Test
    public void missingWallpaperSavedStateDoesNotRestoreAPick() {
        assertNull(PendingPick.fromSaved(Long.MIN_VALUE, "rev-7"));
        assertNull(PendingPick.fromSaved(7L, null));
        assertNull(PendingPick.fromSaved(7L, ""));
        assertNull(PendingPick.fromSaved(7L, "   "));
    }
}
