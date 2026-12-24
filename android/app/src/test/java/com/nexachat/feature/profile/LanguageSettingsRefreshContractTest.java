package com.nexachat.feature.profile;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/**
 * Guards the language switch path: notification-channel label refresh does
 * binder work and must not run synchronously inside the main-thread click
 * listener.
 */
public final class LanguageSettingsRefreshContractTest {

    @Test
    public void channelLabelRefreshRunsOffTheMainThread() throws Exception {
        String source = read();
        int listener = source.indexOf("button.setOnClickListener(");
        assertTrue("language option click listener must exist", listener >= 0);
        int apply = source.indexOf("AppLocaleManager.apply(", listener);
        int refresh = source.indexOf("NotificationChannelLabels.refreshAll(", apply);
        assertTrue("click listener must still apply the locale and refresh labels",
                apply > listener && refresh > apply);
        String clickBlock = source.substring(listener, refresh + 80);
        assertTrue("refresh must be scheduled on a background scheduler",
                clickBlock.contains("Schedulers.io().scheduleDirect("));
        String beforeRefresh = source.substring(listener, source.indexOf(
                "Schedulers.io().scheduleDirect(", listener));
        assertFalse("refreshAll must not be invoked directly in the click listener",
                beforeRefresh.contains("NotificationChannelLabels.refreshAll("));
    }

    private static String read() throws Exception {
        for (Path candidate : new Path[]{
                Path.of("src/main/java/com/nexachat/feature/profile/ui/LanguageSettingsFragment.java"),
                Path.of("app/src/main/java/com/nexachat/feature/profile/ui/LanguageSettingsFragment.java"),
                Path.of("android/app/src/main/java/com/nexachat/feature/profile/ui/LanguageSettingsFragment.java")
        }) {
            if (Files.isRegularFile(candidate)) {
                return new String(Files.readAllBytes(candidate), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Missing LanguageSettingsFragment.java");
    }
}
