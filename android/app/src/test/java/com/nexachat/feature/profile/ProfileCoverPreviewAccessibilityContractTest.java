package com.nexachat.feature.profile;

import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * The cover preview is created in code inside an AlertDialog whose message
 * already describes the photo. It must not show up as an unnamed image: the
 * preview is decorative for TalkBack, and it mirrors the dialog message because
 * flat API 36 accessibility dumps still list views marked
 * importantForAccessibility="no".
 */
public final class ProfileCoverPreviewAccessibilityContractTest {

    @Test
    public void coverPreviewIsDecorativeAndMirrorsTheDialogDescription() throws Exception {
        String source = read("com/nexachat/feature/profile/model/ProfileCoverEditor.java");
        int created = source.indexOf(
                "ProfileCoverView preview = new ProfileCoverView(context, null);");
        assertTrue("cover preview creation must stay in selected()", created >= 0);
        int dialogView = source.indexOf(".setView(preview)", created);
        assertTrue("the preview must be the dialog view", dialogView > created);
        String configured = source.substring(created, dialogView);
        assertTrue("the preview must be decorative so the dialog message is read once:\n"
                        + configured,
                configured.contains(
                        "preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);"));
        assertTrue("the decorative preview still needs a description for flat a11y dumps:\n"
                        + configured,
                configured.contains(
                        "preview.setContentDescription(context.getString(R.string.profile_cover_public));"));
        assertTrue("the dialog message remains the accessible description",
                source.contains(".setMessage(R.string.profile_cover_public)"));
    }

    private static String read(String relative) throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java", relative),
                Path.of("app/src/main/java", relative),
                Path.of("android/app/src/main/java", relative)
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8)
                        .replace("\r\n", "\n");
            }
        }
        throw new AssertionError("Missing " + relative);
    }
}
