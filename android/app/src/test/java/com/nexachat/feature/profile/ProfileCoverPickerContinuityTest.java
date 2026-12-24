package com.nexachat.feature.profile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import org.junit.Test;
import com.nexachat.feature.profile.model.ProfileCoverEditor;
public final class ProfileCoverPickerContinuityTest {

    @Test
    public void coverOwnerRoundTripsThroughSavedState() {
        ProfileCoverEditor editor = new ProfileCoverEditor(null, null);

        assertNull(editor.pendingOwner());
        editor.restorePendingOwner("owner-1");
        assertEquals("owner-1", editor.pendingOwner());
    }

    @Test
    public void blankRestoredCoverOwnerDoesNotReplaceAPendingOwner() {
        ProfileCoverEditor editor = new ProfileCoverEditor(null, null);
        editor.restorePendingOwner("owner-1");

        editor.restorePendingOwner(null);
        assertEquals("owner-1", editor.pendingOwner());
        editor.restorePendingOwner("   ");
        assertEquals("owner-1", editor.pendingOwner());
    }
}
