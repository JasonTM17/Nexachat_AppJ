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
        assertTrue(inboxBody.contains("notificationPermissionRequest.launch("));
        assertFalse("Inbox must not burn the prompt cooldown before the OS dialog returns",
                inboxBody.contains("recordNotificationPermissionPrompt()"));
        int inboxResult = inbox.indexOf("private void onNotificationPermissionResult");
        int inboxResultEnd = inbox.indexOf("private void openNotificationSettingsSafely", inboxResult);
        assertTrue(inboxResult >= 0 && inboxResultEnd > inboxResult);
        String inboxResultBody = inbox.substring(inboxResult, inboxResultEnd);
        assertTrue("Inbox records the prompt only after the OS dialog returns",
                inboxResultBody.contains("settingsRepository.recordNotificationPermissionPrompt()"));
        assertTrue("Inbox re-evaluates the recovery notice after the prompt result",
                inboxResultBody.contains("maybePromptNotificationPermission()"));

        int profilePrompt = profile.indexOf("private void openNotificationSettings()");
        int profileEnd = profile.indexOf("Intent settings = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)",
                profilePrompt);
        assertTrue(profilePrompt >= 0 && profileEnd > profilePrompt);
        String profileBody = profile.substring(profilePrompt, profileEnd);
        assertTrue("Profile must delegate the shared prompt decision to its ViewModel",
                profileBody.contains("viewModel.shouldPromptNotificationPermission()"));
        assertTrue("Profile must decide before launching the OS dialog",
                profileBody.indexOf("shouldPromptNotificationPermission()")
                        < profileBody.indexOf("notificationPermissionRequest.launch("));
        assertFalse("Profile must not burn the cooldown before the OS dialog returns",
                profileBody.contains("recordNotificationPermissionPrompt()"));
        int profileRegistration = profile.indexOf("notificationPermissionRequest = registerForActivityResult(");
        int profileViewCreated = profile.indexOf("@Nullable @Override public View onCreateView", profileRegistration);
        assertTrue(profileRegistration >= 0 && profileViewCreated > profileRegistration);
        String registration = profile.substring(profileRegistration, profileViewCreated);
        assertTrue("Profile records the prompt in the ActivityResult callback",
                registration.contains("viewModel.recordNotificationPermissionPrompt()"));
        assertTrue("Profile opens settings only after recording the prompt result",
                registration.indexOf("recordNotificationPermissionPrompt()")
                        < registration.indexOf("openNotificationSettings()"));
        assertFalse("Profile must not inject SettingsRepository",
                profile.contains("SettingsRepository"));
        assertFalse("Profile must not keep the duplicate legacy prompt store",
                profile.contains("notification_settings")
                        || profile.contains("permission_requested"));

        int vmPrompt = profileViewModel.indexOf("public boolean shouldPromptNotificationPermission()");
        int vmPromptEnd = profileViewModel.indexOf("public void recordNotificationPermissionPrompt()", vmPrompt);
        assertTrue(vmPrompt >= 0 && vmPromptEnd > vmPrompt);
        String vmPromptBody = profileViewModel.substring(vmPrompt, vmPromptEnd);
        assertTrue("ProfileViewModel must check the shared cooldown before asking again",
                vmPromptBody.contains("settingsRepository.shouldPromptNotificationPermission()"));
        String vmRecordBody = profileViewModel.substring(vmPromptEnd);
        assertTrue("ProfileViewModel must record the prompt result in the shared ledger",
                vmRecordBody.contains("settingsRepository.recordNotificationPermissionPrompt()"));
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
