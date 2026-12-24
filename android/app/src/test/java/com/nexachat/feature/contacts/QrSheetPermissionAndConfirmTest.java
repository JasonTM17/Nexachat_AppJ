package com.nexachat.feature.contacts;

import static org.junit.Assert.assertTrue;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;
/** A-4 camera permission recovery and A-3(d) external scan confirmation restoration. */
public final class QrSheetPermissionAndConfirmTest {

    @Test
    public void permanentCameraDenialOffersSettingsInsteadOfRelaunchingFailure() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/contacts/ui/QrFriendSheetFragment.java");
        int ensure = source.indexOf("private void ensureCameraPermissionAndStart()");
        int end = source.indexOf("private void showCameraPermissionBlocked()", ensure);
        assertTrue(ensure >= 0 && end > ensure);
        String body = source.substring(ensure, end);
        assertTrue("permanent denial must short-circuit before launching the permission request",
                body.contains("cameraPermissionRequested()")
                        && body.contains("showCameraPermissionBlocked();")
                        && body.indexOf("cameraPermissionRequested()")
                                < body.indexOf("cameraPermissionLauncher.launch"));
        assertTrue("blocked state offers an Open settings dialog action",
                source.contains("setPositiveButton(R.string.action_open_app_settings"));
        assertTrue("blocked hint is actionable and opens app settings",
                source.contains("binding.qrScanHint.setOnClickListener(v -> openAppSettings())"));
        assertTrue("settings intent targets this package",
                source.contains("Settings.ACTION_APPLICATION_DETAILS_SETTINGS")
                        && source.contains("package:\" + requireContext().getPackageName()"));
        assertTrue("permission request flag persists across sheet reopens",
                source.contains("KEY_CAMERA_REQUESTED") && source.contains("MODE_PRIVATE"));
    }

    @Test
    public void externalScanConfirmationSurvivesRotationAndClearsOnDecision() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/contacts/ui/QrFriendSheetFragment.java");
        assertTrue("pending payload saved to instance state",
                source.contains("STATE_PENDING_EXTERNAL_SCAN") && source.contains("outState.putString(STATE_PENDING_EXTERNAL_SCAN"));
        assertTrue("pending payload restored before showing confirm",
                source.contains("savedInstanceState.getString(STATE_PENDING_EXTERNAL_SCAN)"));
        int confirm = source.indexOf("private void confirmExternalScan(");
        int end = source.indexOf("@Override\n    public void onSaveInstanceState", confirm);
        assertTrue(confirm >= 0 && end > confirm);
        String body = source.substring(confirm, end);
        assertTrue("accept clears pending payload before adding the contact",
                body.contains("pendingExternalScanPayload = null;")
                        && body.indexOf("pendingExternalScanPayload = null;")
                                < body.indexOf("handleDecodedPayload(confirmed)"));
        assertTrue("cancel/back clear pending payload so the dialog cannot loop",
                body.contains(".setOnCancelListener(dialog -> pendingExternalScanPayload = null)"));
        assertTrue("negative cancel clears pending payload",
                body.contains("(dialog, which) -> pendingExternalScanPayload = null"));
        assertTrue("dialog dismissed when the view is destroyed",
                source.contains("externalScanDialog.dismiss();"));
    }

    @Test
    public void galleryDecodeCapturesApplicationContextBeforeTheIoCallable() throws Exception {
        String source = read("src/main/java/com/nexachat/feature/contacts/ui/QrFriendSheetFragment.java");
        int decode = source.indexOf("private void decodeGalleryImage(");
        int end = source.indexOf("private static Bitmap decodeBoundedBitmap", decode);
        assertTrue(decode >= 0 && end > decode);
        String body = source.substring(decode, end);
        assertTrue("context must be validated before touching binding/requireContext",
                body.contains("if (binding == null || !isAdded()) return;"));
        int fromCallable = body.indexOf("Single.fromCallable(");
        int capture = body.indexOf("final Context decodeContext = requireContext().getApplicationContext();");
        assertTrue("application context must be captured before the IO callable is built",
                capture >= 0 && fromCallable > capture);
        String callable = body.substring(fromCallable);
        assertTrue("IO callable must use the captured context",
                callable.contains("decodeBoundedBitmap(decodeContext, uri)"));
        assertTrue("requireContext() must not be called inside the IO callable",
                !callable.contains("requireContext()"));
    }

    private static String read(String relative) throws Exception {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            File candidate = new File(prefix + relative);
            if (candidate.isFile()) {
                return new String(Files.readAllBytes(candidate.toPath()), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
