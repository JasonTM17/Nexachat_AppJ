package com.nexachat.feature.groupcall.model;

/**
 * Reaction rules after the group-call microphone/camera permission request
 * returns. Microphone is required (a permanently denied mic offers Settings);
 * camera is optional for video calls (a denial falls back to voice-only, with
 * a Settings shortcut when the camera is permanently denied).
 */
public final class GroupCallPermissionPolicy {

    public enum Outcome {
        OPEN_ROOM,
        MIC_DENIED,
        MIC_SETTINGS,
        CAMERA_VOICE_FALLBACK,
        CAMERA_SETTINGS_FALLBACK
    }

    private GroupCallPermissionPolicy() {
    }

    public static Outcome afterPermissionResult(
            boolean micGranted,
            boolean video,
            boolean cameraGranted,
            boolean micRationale,
            boolean cameraRationale) {
        if (!micGranted) {
            return micRationale ? Outcome.MIC_DENIED : Outcome.MIC_SETTINGS;
        }
        if (video && !cameraGranted) {
            return cameraRationale
                    ? Outcome.CAMERA_VOICE_FALLBACK
                    : Outcome.CAMERA_SETTINGS_FALLBACK;
        }
        return Outcome.OPEN_ROOM;
    }
}
