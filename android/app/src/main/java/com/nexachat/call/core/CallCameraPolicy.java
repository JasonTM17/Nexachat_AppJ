package com.nexachat.call.core;

import android.hardware.camera2.CameraCharacteristics;

/**
 * Decides whether a call can ask for camera access or must fall back to voice.
 * A video request on a device with no camera hardware cannot succeed as video,
 * so it is offered as voice instead of skipping permissions and starting a
 * video call without a camera track.
 */
public final class CallCameraPolicy {

    /** WebRTC switches only to a camera facing in the opposite direction. */
    public static boolean canSwitchCamera(int... lensFacings) {
        boolean front = false;
        boolean back = false;
        for (int facing : lensFacings) {
            front |= facing == CameraCharacteristics.LENS_FACING_FRONT;
            back |= facing == CameraCharacteristics.LENS_FACING_BACK;
        }
        return front && back;
    }

    private CallCameraPolicy() {
    }

    public static boolean shouldOfferVoiceOnly(boolean videoCall, boolean hasCamera) {
        return videoCall && !hasCamera;
    }

    public static boolean shouldRequestCamera(boolean videoCall, boolean hasCamera) {
        return videoCall && hasCamera;
    }

    /**
     * A manifest camera feature is not sufficient if the camera service exposes
     * no device (for example an emulator image with no configured cameras).
     */
    public static boolean hasCamera(boolean cameraFeature, int cameraIdCount) {
        return cameraFeature && cameraIdCount > 0;
    }
}
