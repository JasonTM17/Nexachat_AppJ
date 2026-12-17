package com.nexachat.core.telemetry;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class CrashReporterTest {

    @Rule
    public final TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void redactSensitiveStripsJwtEmailPhoneAndQueryTokensWithoutCorruptingFrames() {
        String sample = "IllegalStateException at Foo.bar(Foo.java:142) "
                + "Authorization: Bearer abc.def.ghi token=eyJhbGciOiJIUzI1NiJ9.payload.sig "
                + "user alice@example.com phone +84901234567 local 0912345678 "
                + "url=https://nexachat.io.vn/join?token=secret123&x=1";

        String redacted = CrashReporter.redactSensitive(sample);

        assertTrue(redacted.contains("Foo.java:142"));
        assertFalse(redacted.contains("alice@example.com"));
        assertFalse(redacted.contains("+84901234567"));
        assertFalse(redacted.contains("0912345678"));
        assertFalse(redacted.contains("secret123"));
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiJ9"));
        assertTrue(redacted.contains("[REDACTED_EMAIL]"));
        assertTrue(redacted.contains("[REDACTED_PHONE]"));
        assertTrue(redacted.contains("token=[REDACTED]"));
    }

    @Test
    public void recordRedactedCrashWritesSanitizedDiskReport() throws Exception {
        File dir = temp.newFolder("crash-reports");
        RuntimeException err = new RuntimeException("failed for bob@nexachat.io.vn (+84987654321)");
        File out = CrashReporter.recordRedactedCrash(dir, Thread.currentThread(), err, 1733800000000L);

        String written = new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8);
        assertFalse(written.contains("bob@nexachat.io.vn"));
        assertFalse(written.contains("+84987654321"));
        assertTrue(written.contains("[REDACTED_EMAIL]"));
        assertTrue(written.contains("[REDACTED_PHONE]"));
    }

    @Test
    public void clearStoredReportsRemovesLocalCrashDirectory() throws Exception {
        File dir = temp.newFolder("crash-reports");
        File report = CrashReporter.recordRedactedCrash(
                dir, Thread.currentThread(), new RuntimeException("boom"), 1733800000000L);
        assertTrue(report.isFile());

        CrashReporter.deleteStoredReports(dir);

        assertFalse(dir.exists());
    }
}
