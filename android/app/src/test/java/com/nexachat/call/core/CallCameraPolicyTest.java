package com.nexachat.call.core;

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
}
