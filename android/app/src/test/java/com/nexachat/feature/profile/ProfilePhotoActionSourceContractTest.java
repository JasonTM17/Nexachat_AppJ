package com.nexachat.feature.profile;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Pins the profile photo action state: avatar upload and cover save share one
 * in-flight guard, but only a cover save/remove may relabel the cover button
 * as "Saving photo…".
 */
public final class ProfilePhotoActionSourceContractTest {

    @Test
    public void coverLabelFollowsCoverSavingRatherThanAvatarUpload() throws Exception {
        String source = read("com/nexachat/feature/profile/ui/ProfileEditSheet.java");
        String label = statementAfter(source, "binding.editCover.setText(");
        assertTrue("cover saving must be driven by the cover-specific state; got: " + label,
                label.contains("state.isCoverSaving() ? R.string.profile_cover_saving"));
        assertFalse("an avatar-only upload must not show the cover action as saving: " + label,
                label.contains("isAvatarUploading"));
    }

    @Test
    public void bothPhotoControlsShareTheAnyPhotoMutationGuard() throws Exception {
        String source = read("com/nexachat/feature/profile/ui/ProfileFragment.java");
        assertTrue("render must derive one guard covering both photo mutations",
                source.contains("boolean photoSaving = state.isPhotoSaving();"));
        assertTrue(source.contains("binding.profileAvatar.setEnabled(!photoSaving);"));
        String sheet = read("com/nexachat/feature/profile/ui/ProfileEditSheet.java");
        assertTrue(sheet.contains("boolean photoSaving = state.isPhotoSaving();"));
        assertTrue(sheet.contains("binding.editCover.setEnabled(!photoSaving);"));
        assertTrue(sheet.contains("binding.editAvatar.setEnabled(!photoSaving);"));
        assertTrue(source.contains("binding.cameraBadge.setEnabled(!photoSaving);"));
        assertTrue(source.contains("binding.cameraBadge.setAlpha(photoSaving ? 0.5f : 1f);"));
    }

    private static String statementAfter(String source, String marker) {
        int at = source.indexOf(marker);
        assertTrue("missing " + marker, at >= 0);
        int end = source.indexOf(';', at);
        assertTrue("unterminated " + marker, end > at);
        return source.substring(at, end + 1);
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
