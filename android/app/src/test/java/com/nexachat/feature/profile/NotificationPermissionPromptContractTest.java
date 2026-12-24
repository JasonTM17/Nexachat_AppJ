package com.nexachat.feature.profile;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Android 13+ POST_NOTIFICATIONS runtime prompt must be tracked by the single
 * SettingsRepository cooldown ledger; Profile used to keep a separate
 * "notification_settings/permission_requested" flag, so a denial at Inbox was
 * followed by a second runtime prompt from Profile (and vice versa).
 */
public final class NotificationPermissionPromptContractTest {

    @Test
    public void inboxAndProfileShareOnePromptLedger() throws IOException {
        String inbox = read("src/main/java/com/nexachat/feature/inbox/ui/InboxFragment.java");
        String profile = read("src/main/java/com/nexachat/feature/profile/ui/ProfileFragment.java");
        String profileViewModel = read("src/main/java/com/nexachat/feature/profile/viewmodel/ProfileViewModel.java");
        String repository = read("src/main/java/com/nexachat/data/repository/SettingsRepository.java");

        assertTrue("SettingsRepository owns the shared prompt cooldown",
                repository.contains("KEY_NOTIFICATION_PROMPT_AT")
                        && repository.contains("public boolean shouldPromptNotificationPermission()")
                        && repository.contains("public void recordNotificationPermissionPrompt()"));

        int inboxPrompt = inbox.indexOf("private void maybePromptNotificationPermission()");
        int inboxEnd = inbox.indexOf("private void onNotificationPermissionResult", inboxPrompt);
        assertTrue(inboxPrompt >= 0 && inboxEnd > inboxPrompt);
        String inboxBody = inbox.substring(inboxPrompt, inboxEnd);
        assertTrue(inboxBody.contains("settingsRepository.shouldPromptNotificationPermission()"));
        assertTrue("Inbox must record the prompt before launching the OS dialog",
                inboxBody.indexOf("recordNotificationPermissionPrompt()")
                        < inboxBody.indexOf("notificationPermissionRequest.launch("));

        int profilePrompt = profile.indexOf("private void openNotificationSettings()");
        int profileEnd = profile.indexOf("Intent settings = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)",
                profilePrompt);
        assertTrue(profilePrompt >= 0 && profileEnd > profilePrompt);
        String profileBody = profile.substring(profilePrompt, profileEnd);
        assertTrue("Profile must delegate the shared prompt decision to its ViewModel",
                profileBody.contains("viewModel.consumeNotificationPermissionPrompt()"));
        assertTrue("Profile must decide/record the prompt before launching the OS dialog",
                profileBody.indexOf("consumeNotificationPermissionPrompt()")
                        < profileBody.indexOf("notificationPermissionRequest.launch("));
        assertFalse("Profile must not inject SettingsRepository",
                profile.contains("SettingsRepository"));
        assertFalse("Profile must not keep the duplicate legacy prompt store",
                profile.contains("notification_settings")
                        || profile.contains("permission_requested"));

        int vmPrompt = profileViewModel.indexOf("public boolean consumeNotificationPermissionPrompt()");
        assertTrue(vmPrompt >= 0);
        String vmBody = profileViewModel.substring(vmPrompt);
        assertTrue("ProfileViewModel must check the shared cooldown before asking again",
                vmBody.contains("settingsRepository.shouldPromptNotificationPermission()"));
        assertTrue("ProfileViewModel must record the prompt in the shared ledger before allowing launch",
                vmBody.indexOf("recordNotificationPermissionPrompt()")
                        < vmBody.indexOf("return true;"));
    }

    private static String read(String relative) throws IOException {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
