package com.nexachat.admin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.admin.config.AdminOpsProperties;
class OpsBackupInspectorTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    @Test
    void unsetOrUnreadableDirectoryReportsUnknownNotFailure() {
        AdminOpsProperties unset = props("", "");
        OpsBackupInspector.BackupStatus status = inspector(unset).inspect();
        assertThat(status.configured()).isFalse();
        assertThat(status.status()).isEqualTo("UNKNOWN");
        assertThat(status.detail()).isEqualTo("not_configured");
        assertThat(status.stale()).isFalse();
        assertThat(status.restoreDrill().status()).isEqualTo("UNKNOWN");

        AdminOpsProperties missing = props(tempDir.resolve("missing").toString(), "");
        OpsBackupInspector.BackupStatus missingStatus = inspector(missing).inspect();
        assertThat(missingStatus.configured()).isFalse();
        assertThat(missingStatus.status()).isEqualTo("UNKNOWN");
        assertThat(missingStatus.detail()).isEqualTo("unreadable_directory");
    }

    @Test
    void picksLatestCompletedBundleAndReportsFreshAge() throws IOException {
        writeBundle(tempDir.resolve("older"), "2026-12-20T00:00:00Z", true);
        writeBundle(tempDir.resolve("newest"), "2026-12-23T06:00:00Z", true);
        // A manifest without complete.marker is an incomplete capture and must be ignored.
        writeBundle(tempDir.resolve("incomplete"), "2026-12-23T11:00:00Z", false);

        OpsBackupInspector.BackupStatus status = inspector(props(tempDir.toString(), "")).inspect();

        assertThat(status.configured()).isTrue();
        assertThat(status.status()).isEqualTo("OK");
        assertThat(status.latestBundle()).isEqualTo("newest");
        assertThat(status.latestManifestAt()).isEqualTo(Instant.parse("2026-12-23T06:00:00Z"));
        assertThat(status.ageHours()).isEqualTo(6.0);
        assertThat(status.stale()).isFalse();
        assertThat(status.detail()).isEqualTo("fresh");
        assertThat(status.staleAfterHours()).isEqualTo(24);
    }

    @Test
    void reportsStaleWhenLatestManifestIsOlderThanThreshold() throws IOException {
        writeBundle(tempDir.resolve("prod-old"), "2026-12-22T10:00:00Z", true);

        OpsBackupInspector.BackupStatus status = inspector(props(tempDir.toString(), "")).inspect();

        assertThat(status.configured()).isTrue();
        assertThat(status.status()).isEqualTo("STALE");
        assertThat(status.ageHours()).isEqualTo(26.0);
        assertThat(status.stale()).isTrue();
        assertThat(status.detail()).isEqualTo("manifest_older_than_threshold");
    }

    @Test
    void reportsMissingWhenNoCompletedBundleExists() throws IOException {
        writeBundle(tempDir.resolve("incomplete"), "2026-12-23T11:00:00Z", false);

        OpsBackupInspector.BackupStatus status = inspector(props(tempDir.toString(), "")).inspect();

        assertThat(status.configured()).isTrue();
        assertThat(status.status()).isEqualTo("MISSING");
        assertThat(status.stale()).isTrue();
        assertThat(status.detail()).isEqualTo("no_complete_manifest");
    }

    @Test
    void reportsRestoreDrillAbsentFreshAndStaleWithoutLeakingPaths() throws IOException {
        writeBundle(tempDir.resolve("prod"), "2026-12-23T06:00:00Z", true);

        OpsBackupInspector.BackupStatus absent = inspector(props(tempDir.toString(), "")).inspect();
        assertThat(absent.restoreDrill().configured()).isTrue();
        assertThat(absent.restoreDrill().status()).isEqualTo("ABSENT");
        assertThat(absent.restoreDrill().stale()).isFalse();

        Path drill = tempDir.resolve("restore-drill.json");
        Files.writeString(drill, "{\"drilledAt\":\"2026-12-10T09:00:00Z\"}");
        OpsBackupInspector.BackupStatus fresh = inspector(props(tempDir.toString(), drill.toString())).inspect();
        assertThat(fresh.restoreDrill().status()).isEqualTo("OK");
        assertThat(fresh.restoreDrill().ageDays()).isEqualTo(13L);
        assertThat(fresh.restoreDrill().stale()).isFalse();
        assertThat(String.valueOf(fresh)).doesNotContain(tempDir.toString());

        Files.writeString(drill, "{\"drilledAt\":\"2026-08-01T09:00:00Z\"}");
        OpsBackupInspector.BackupStatus stale = inspector(props(tempDir.toString(), drill.toString())).inspect();
        assertThat(stale.restoreDrill().status()).isEqualTo("STALE");
        assertThat(stale.restoreDrill().stale()).isTrue();

        Files.writeString(drill, "{\"drilledAt\":\"not-a-date\"}");
        OpsBackupInspector.BackupStatus invalid = inspector(props(tempDir.toString(), drill.toString())).inspect();
        assertThat(invalid.restoreDrill().status()).isEqualTo("INVALID");
    }

    private void writeBundle(Path dir, String createdAt, boolean complete) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("manifest.json"),
                "{\"format_version\":1,\"created_at\":\"" + createdAt + "\"}");
        if (complete) {
            Files.writeString(dir.resolve("complete.marker"), createdAt + "\n");
        }
    }

    private static OpsBackupInspector inspector(AdminOpsProperties props) {
        return new OpsBackupInspector(props, MAPPER, CLOCK);
    }

    private static AdminOpsProperties props(String backupDir, String drillFile) {
        return new AdminOpsProperties(null, null, null, backupDir, drillFile,
                null, null, null, null, null, null);
    }
}
