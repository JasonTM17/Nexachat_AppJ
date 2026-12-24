package com.nexachat.feature.groupcall;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Contract for the group-call permission recovery: permanently denied mic
 * offers Settings instead of a dead-end toast, and a denied camera (optional
 * in video mode) offers a voice-only join.
 */
public final class GroupCallPermissionContractTest {

    @Test
    public void permanentlyDeniedPermissionsOfferSettingsAndVoiceFallback() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/groupcall/ui/GroupCallActivity.java");
        assertTrue("permission outcomes route through the shared policy",
                source.contains("GroupCallPermissionPolicy.afterPermissionResult("));
        assertTrue("permanent denial is detected from the rationale flag",
                source.contains("ActivityCompat.shouldShowRequestPermissionRationale(this, MICROPHONE)")
                        && source.contains("ActivityCompat.shouldShowRequestPermissionRationale(this, CAMERA)"));
        assertTrue("soft mic denial keeps the existing toast flow",
                source.contains("case MIC_DENIED -> fail(R.string.call_mic_permission_needed);"));
        assertTrue("settings dialog uses the existing Settings action",
                source.contains("setPositiveButton(R.string.call_open_settings")
                        && source.contains("ACTION_APPLICATION_DETAILS_SETTINGS")
                        && source.contains("R.string.group_call_mic_permission_settings"));
        assertTrue("camera denial offers the voice-only fallback promised by the copy",
                source.contains("setMessage(R.string.call_camera_permission_needed)")
                        && source.contains("setPositiveButton(R.string.call_start_as_voice")
                        && source.indexOf("video = false;") > source.indexOf("private void showCameraVoiceFallbackDialog("));
        assertTrue("camera voice fallback opens the room after clearing video",
                source.contains("case CAMERA_VOICE_FALLBACK -> showCameraVoiceFallbackDialog(false);")
                        && source.contains("case CAMERA_SETTINGS_FALLBACK -> showCameraVoiceFallbackDialog(true);"));
        assertTrue("permanently denied camera keeps the Settings shortcut too",
                source.contains("builder.setNeutralButton(R.string.call_open_settings"));
        assertTrue("manual permission grants still open the room directly",
                source.contains("allowed(MICROPHONE) && (!video || allowed(CAMERA))"));
        assertFalse("the old camera dead-end toast is gone",
                source.contains("fail(R.string.call_camera_permission_needed)"));
    }

    @Test
    public void permissionCopyExistsInBothLocales() throws Exception {
        for (String locale : new String[]{"values", "values-vi"}) {
            String strings = read("src/main/res/" + locale + "/strings_group_call.xml");
            assertTrue(locale + " missing group_call_mic_permission_settings",
                    strings.contains("name=\"group_call_mic_permission_settings\""));
        }
        String en = read("src/main/res/values/strings_call.xml");
        assertTrue(en.contains("name=\"call_camera_permission_needed\">Allow camera access for video, or continue with voice only."));
        assertTrue(en.contains("name=\"call_start_as_voice\""));
        assertTrue(en.contains("name=\"call_open_settings\""));
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[]{"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
