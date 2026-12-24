package com.nexachat.feature.groupcall.model;

import static org.junit.Assert.assertEquals;
import org.junit.Test;
public final class GroupCallPermissionPolicyTest {

    @Test
    public void grantedMicrophoneAndCameraOpensTheRoom() {
        assertEquals(GroupCallPermissionPolicy.Outcome.OPEN_ROOM,
                GroupCallPermissionPolicy.afterPermissionResult(true, true, true, false, false));
        assertEquals(GroupCallPermissionPolicy.Outcome.OPEN_ROOM,
                GroupCallPermissionPolicy.afterPermissionResult(true, false, false, false, false));
    }

    @Test
    public void firstMicDenialKeepsTheExistingToastAndCloseFlow() {
        assertEquals(GroupCallPermissionPolicy.Outcome.MIC_DENIED,
                GroupCallPermissionPolicy.afterPermissionResult(false, false, false, true, true));
        assertEquals(GroupCallPermissionPolicy.Outcome.MIC_DENIED,
                GroupCallPermissionPolicy.afterPermissionResult(false, true, false, true, true));
    }

    @Test
    public void permanentlyDeniedMicOpensTheSettingsDialog() {
        assertEquals(GroupCallPermissionPolicy.Outcome.MIC_SETTINGS,
                GroupCallPermissionPolicy.afterPermissionResult(false, false, false, false, false));
        assertEquals(GroupCallPermissionPolicy.Outcome.MIC_SETTINGS,
                GroupCallPermissionPolicy.afterPermissionResult(false, true, false, false, true));
    }

    @Test
    public void deniedCameraFallsBackToVoiceOnlyWithSettingsWhenPermanent() {
        assertEquals(GroupCallPermissionPolicy.Outcome.CAMERA_VOICE_FALLBACK,
                GroupCallPermissionPolicy.afterPermissionResult(true, true, false, false, true));
        assertEquals(GroupCallPermissionPolicy.Outcome.CAMERA_SETTINGS_FALLBACK,
                GroupCallPermissionPolicy.afterPermissionResult(true, true, false, false, false));
    }
}
