package com.nexachat.attachment.support;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
public class MultipartTempDirectoryTest {

    @TempDir
    public Path tempDir;

    @Test
    public void blankLocationKeepsTheContainerDefault() {
        assertThat(MultipartTempDirectory.prepare(null)).isNull();
        assertThat(MultipartTempDirectory.prepare("")).isNull();
    }

    @Test
    public void aWhitespaceOnlyLocationFailsStartup() {
        IllegalStateException failure = catchThrowableOfType(IllegalStateException.class,
                () -> MultipartTempDirectory.prepare("   "));

        assertThat(failure).isNotNull();
        assertThat(failure.getMessage()).contains("must not be blank");
    }

    @Test
    public void createsAMissingDirectoryAndDeletesItsProbeFile() throws IOException {
        Path nested = tempDir.resolve("scratch/nexachat");

        Path prepared = MultipartTempDirectory.prepare(nested.toString());

        assertThat(prepared).isEqualTo(nested.toAbsolutePath().normalize());
        assertThat(Files.isDirectory(nested)).isTrue();
        try (var entries = Files.list(nested)) {
            assertThat(entries.toList()).isEmpty();
        }
    }

    @Test
    public void startupFailsWhenTheConfiguredPathIsAFile() throws IOException {
        Path file = Files.writeString(tempDir.resolve("not-a-directory"), "occupied");

        IllegalStateException failure = catchThrowableOfType(IllegalStateException.class,
                () -> new MultipartTempDirectory(file.toString()).afterPropertiesSet());

        assertThat(failure).isNotNull();
        assertThat(failure.getMessage())
                .contains("not a writable directory")
                .contains(file.toString());
    }

    @Test
    public void startupFailsWhenThePathCannotBeCreated() {
        Path file = tempDir.resolve("parent-file");
        try {
            Files.writeString(file, "occupied");
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }

        IllegalStateException failure = catchThrowableOfType(IllegalStateException.class,
                () -> MultipartTempDirectory.prepare(file.resolve("child").toString()));

        assertThat(failure).isNotNull();
        assertThat(failure.getMessage()).contains("not a writable directory");
    }

    @Test
    public void configuredDirectoryIsUsableByTheRuntimeUser() throws IOException {
        Path scratch = tempDir.resolve("scratch");

        MultipartTempDirectory.prepare(scratch.toString());

        assertThat(Files.isWritable(scratch)).isTrue();
        assertThat(Files.createTempFile(scratch, "probe", ".tmp")).exists();
        try (var entries = Files.list(scratch)) {
            assertThat(entries.toList()).hasSize(1);
        }
    }

    @Test
    public void prepareSweepsStaleFeedUploadSpoolsAndKeepsFreshOrUnrelatedFiles() throws IOException {
        Path scratch = tempDir.resolve("spool-sweep");
        Files.createDirectories(scratch);
        Instant now = Instant.parse("2026-12-07T12:00:00Z");

        Path staleSpool = Files.createTempFile(scratch, MultipartTempDirectory.UPLOAD_SPOOL_PREFIX,
                MultipartTempDirectory.UPLOAD_SPOOL_SUFFIX);
        Path freshSpool = Files.createTempFile(scratch, MultipartTempDirectory.UPLOAD_SPOOL_PREFIX,
                MultipartTempDirectory.UPLOAD_SPOOL_SUFFIX);
        Path unrelatedOldFile = Files.writeString(scratch.resolve("keep-me.tmp"), "keep");

        Instant staleTime = now.minus(MultipartTempDirectory.STALE_SPOOL_MAX_AGE).minusSeconds(10);
        Instant freshTime = now.minus(MultipartTempDirectory.STALE_SPOOL_MAX_AGE).plusSeconds(10);
        Files.setLastModifiedTime(staleSpool, FileTime.from(staleTime));
        Files.setLastModifiedTime(unrelatedOldFile, FileTime.from(staleTime));
        Files.setLastModifiedTime(freshSpool, FileTime.from(freshTime));

        MultipartTempDirectory.prepare(scratch.toString(), now);

        assertThat(Files.exists(staleSpool)).isFalse();
        assertThat(Files.exists(freshSpool)).isTrue();
        assertThat(Files.exists(unrelatedOldFile)).isTrue();
    }
}
