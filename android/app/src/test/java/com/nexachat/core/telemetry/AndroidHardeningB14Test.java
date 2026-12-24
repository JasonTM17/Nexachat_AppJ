package com.nexachat.core.telemetry;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
/** Regression contract for audit B-14 Android hardening. */
public final class AndroidHardeningB14Test {

    @Test
    public void localCrashReportsAreClearedAtSessionBoundariesAndNoDsnIsAdvertised()
            throws Exception {
        String reporter = read("src/main/java/com/nexachat/core/telemetry/CrashReporter.java");
        assertTrue(reporter.contains("clearStoredReports"));
        assertTrue(reporter.contains("deleteStoredReports"));
        assertFalse(reporter.contains("normalizeHttpsDsn"));
        assertFalse(reporter.contains("remote reporting endpoint active"));

        String cleaner = read("src/main/java/com/nexachat/data/support/AccountDataCleaner.java");
        assertTrue(cleaner.contains("CrashReporter.clearStoredReports(applicationContext)"));

        String app = read("src/main/java/com/nexachat/NexaChatApp.java");
        assertTrue(app.contains("CrashReporter.install(this)"));
        assertFalse(app.contains("CRASH_REPORTING_DSN"));

        String gradle = read("build.gradle");
        assertFalse(gradle.contains("CRASH_REPORTING_DSN"));
        assertFalse(gradle.contains("crashReportingDsn"));
        assertTrue(gradle.contains("Release builds require an HTTPS API_BASE_URL"));
    }

    @Test
    public void bubblePendingIntentIsSeparatedFromMutableQuickReply() throws Exception {
        String notifications = read(
                "src/main/java/com/nexachat/notification/service/MessageNotifications.java");
        int quick = notifications.indexOf("private PendingIntent quickReplyPendingIntent(");
        int bubble = notifications.indexOf("private PendingIntent bubblePendingIntent(");
        int stable = notifications.indexOf("static int stableId(");
        assertTrue(quick >= 0 && bubble > quick && stable > bubble);
        String quickReplyBody = notifications.substring(quick, bubble);
        String bubbleBody = notifications.substring(bubble, stable);

        assertTrue("quick reply keeps mutable flags for RemoteInput",
                quickReplyBody.contains("interactivePendingIntentFlags(sdkInt)"));
        assertTrue("bubble intent must use immutable flags",
                bubbleBody.contains("bubblePendingIntentFlags(sdkInt)"));
        assertFalse("bubble intent must not share quick-reply mutable flags",
                bubbleBody.contains("interactivePendingIntentFlags"));
    }

    private static String read(String relative) throws Exception {
        Path source = Path.of(relative);
        if (!Files.exists(source)) {
            source = Path.of("android").resolve(source);
        }
        return new String(Files.readAllBytes(source), StandardCharsets.UTF_8);
    }
}
