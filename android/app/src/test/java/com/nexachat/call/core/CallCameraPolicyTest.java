package com.nexachat.call.core;

import static android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK;
import static android.hardware.camera2.CameraCharacteristics.LENS_FACING_EXTERNAL;
import static android.hardware.camera2.CameraCharacteristics.LENS_FACING_FRONT;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class CallCameraPolicyTest {

    @Test
    public void videoRequestWithoutCameraOffersVoiceInsteadOfSkippingPermissions() {
        assertTrue(CallCameraPolicy.shouldOfferVoiceOnly(true, false));
        assertFalse(CallCameraPolicy.shouldRequestCamera(true, false));
    }

    @Test
    public void videoRequestWithCameraAsksForCameraPermission() {
        assertFalse(CallCameraPolicy.shouldOfferVoiceOnly(true, true));
        assertTrue(CallCameraPolicy.shouldRequestCamera(true, true));
    }

    @Test
    public void audioCallNeverNeedsOrOffersCameraFallback() {
        assertFalse(CallCameraPolicy.shouldOfferVoiceOnly(false, false));
        assertFalse(CallCameraPolicy.shouldOfferVoiceOnly(false, true));
        assertFalse(CallCameraPolicy.shouldRequestCamera(false, true));
    }

    @Test
    public void advertisedCameraFeatureWithoutADeviceCountsAsNoCamera() {
        assertFalse(CallCameraPolicy.hasCamera(true, 0));
        assertTrue(CallCameraPolicy.hasCamera(true, 1));
        assertFalse(CallCameraPolicy.hasCamera(false, 2));
    }

    @Test
    public void switchingRequiresAnOppositeFacingCamera() {
        assertFalse(CallCameraPolicy.canSwitchCamera());
        assertFalse(CallCameraPolicy.canSwitchCamera(LENS_FACING_FRONT));
        assertFalse(CallCameraPolicy.canSwitchCamera(LENS_FACING_BACK, LENS_FACING_BACK));
        assertFalse(CallCameraPolicy.canSwitchCamera(LENS_FACING_BACK, LENS_FACING_EXTERNAL));
        assertTrue(CallCameraPolicy.canSwitchCamera(LENS_FACING_EXTERNAL, LENS_FACING_FRONT, LENS_FACING_BACK));
    }
}
