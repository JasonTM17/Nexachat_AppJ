package com.nexachat.attachment.support;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
/**
 * Prepares the servlet-container directory that receives multipart parts.
 *
 * <p>{@code spring.servlet.multipart.file-size-threshold: 0B} makes the
 * container write every upload part to disk before the controller runs. The
 * default location is the servlet container's work directory under its temp
 * root. A deployment that mounts an explicit scratch volume points
 * {@code spring.servlet.multipart.location} (environment:
 * {@code NEXACHAT_MULTIPART_TEMP_DIR}) at it. This bean creates that directory
 * before the web server accepts requests and proves the runtime user can write
 * to it, so a bad mount fails startup with a clear message instead of turning
 * the first upload into a generic parsing error.</p>
 *
 * <p>An empty value keeps the container default unchanged.</p>
 */
@Component
public class MultipartTempDirectory implements InitializingBean {

    public static final String UPLOAD_SPOOL_PREFIX = ".feed-image-";
    public static final String UPLOAD_SPOOL_SUFFIX = ".tmp";
    public static final Duration STALE_SPOOL_MAX_AGE = Duration.ofHours(2);

    private final String location;
    private volatile Path preparedLocation;

    public MultipartTempDirectory(
            @Value("${spring.servlet.multipart.location:}") String location) {
        this.location = location;
    }

    @Override
    public void afterPropertiesSet() {
        preparedLocation = prepare(location);
    }

    /** Creates a private temporary file in the configured upload scratch directory. */
    public Path createUploadSpool() throws IOException {
        Path locationSnapshot = preparedLocation;
        return locationSnapshot == null
                ? Files.createTempFile(UPLOAD_SPOOL_PREFIX, UPLOAD_SPOOL_SUFFIX)
                : Files.createTempFile(locationSnapshot, UPLOAD_SPOOL_PREFIX, UPLOAD_SPOOL_SUFFIX);
    }

    /**
     * Creates {@code location} when configured, checks it with a real write,
     * and sweeps any abandoned {@code .feed-image-*.tmp} spools past the stale
     * age threshold.
     *
     * @return the normalized directory, or {@code null} when the container
     *         default is in use
     * @throws IllegalStateException when the path cannot be created, is not a
     *                               directory, or the runtime user cannot
     *                               create and delete a probe file there
     */
    public static Path prepare(String location) {
        return prepare(location, Instant.now());
    }

    public static Path prepare(String location, Instant now) {
        if (location == null || location.isEmpty()) {
            return null;
        }
        if (location.isBlank()) {
            throw new IllegalStateException(
                    "spring.servlet.multipart.location (NEXACHAT_MULTIPART_TEMP_DIR) must not be blank");
        }
        Path directory;
        try {
            directory = Path.of(location).toAbsolutePath().normalize();
            Files.createDirectories(directory);
            if (!Files.isDirectory(directory)) {
                throw new IOException("path is not a directory");
            }
            Path probe = Files.createTempFile(directory, ".multipart-probe-", ".tmp");
            Files.deleteIfExists(probe);
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException(
                    "spring.servlet.multipart.location (NEXACHAT_MULTIPART_TEMP_DIR) is not a "
                            + "writable directory: " + location, failure);
        }
        sweepStaleSpools(directory, now.minus(STALE_SPOOL_MAX_AGE));
        return directory;
    }

    private static void sweepStaleSpools(Path directory, Instant cutoff) {
        try (var entries = Files.list(directory)) {
            entries.filter(Files::isRegularFile)
                    .filter(MultipartTempDirectory::isFeedUploadSpoolFile)
                    .forEach(candidate -> {
                        try {
                            if (Files.getLastModifiedTime(candidate).toInstant().isBefore(cutoff)) {
                                Files.deleteIfExists(candidate);
                            }
                        } catch (IOException | RuntimeException ignored) {
                            // Best-effort orphan cleanup; keep startup resilient.
                        }
                    });
        } catch (IOException | RuntimeException ignored) {
            // Best-effort orphan cleanup; directory writability was already verified.
        }
    }

    private static boolean isFeedUploadSpoolFile(Path path) {
        String name = path.getFileName().toString();
        return name.startsWith(UPLOAD_SPOOL_PREFIX) && name.endsWith(UPLOAD_SPOOL_SUFFIX);
    }
}
