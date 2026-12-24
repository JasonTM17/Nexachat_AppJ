package com.nexachat.attachment.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import com.nexachat.attachment.support.StorageContentPolicy;
/**
 * Filesystem-backed {@link StorageService}: writes below
 * {@code ${nexachat.storage.root}} (default {@code ./data/uploads}).
 *
 * <p>Security properties:</p>
 * <ul>
 *   <li>MIME is sniffed from the bytes via {@link MagicBytes}; the client
 *       filename and declared Content-Type are never trusted.</li>
 *   <li>The extension is derived from the sniffed MIME only.</li>
 *   <li>The subdirectory must be one safe segment, so a generated key can
 *       never escape the root.</li>
 *   <li>Files larger than {@value #MAX_FILE_SIZE_BYTES} bytes are rejected
 *       before anything is written.</li>
 * </ul>
 */
@Service
@Primary
@ConditionalOnProperty(prefix = "nexachat.storage", name = "provider", havingValue = "local", matchIfMissing = true)
public class LocalStorageService implements StorageService {

    /** Hard ceiling for a single upload; also enforced by the multipart config. */
    public static final long MAX_FILE_SIZE_BYTES = StorageService.MAX_FILE_SIZE_BYTES;

    private final Path root;

    public LocalStorageService(
            @Value("${nexachat.storage.root:./data/uploads}") String rootDir) {
        this.root = Path.of(rootDir).toAbsolutePath().normalize();
    }

    @PostConstruct
    public void init() throws IOException {
        Files.createDirectories(root);
    }

    @Override
    public StoredFile store(String subdir, String originalFilename, String contentTypeDeclared, byte[] bytes) {
        if (bytes == null) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        if (bytes.length > MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        String sniffed = StorageContentPolicy.sniffMime(contentTypeDeclared, bytes);
        if (sniffed == null) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        String storageKey = StorageContentPolicy.newStorageKey(subdir, sniffed);
        Path target = root.resolve(storageKey).normalize();
        if (!target.startsWith(root)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid storage path");
        }
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, bytes);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to store file");
        }
        return new StoredFile(storageKey, bytes.length, sniffed);
    }

    @Override
    public StoredFile storeStillImage(String subdir, Path source) {
        var image = StorageContentPolicy.inspectStillImage(source);
        return storeVerifiedFile(subdir, image.mimeType(), image.sizeBytes(), source);
    }

    @Override
    public StoredFile storeMp4Video(String subdir, Path source) {
        var video = StorageContentPolicy.inspectMp4File(source, MAX_FILE_SIZE_BYTES);
        return storeVerifiedFile(subdir, "video/mp4", video.sizeBytes(), source);
    }

    private StoredFile storeVerifiedFile(String subdir, String mimeType, long sizeBytes, Path source) {
        String key = StorageContentPolicy.newStorageKey(subdir, mimeType);
        Path target = root.resolve(key).normalize();
        if (!target.startsWith(root)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid storage path");
        }
        boolean created = false;
        try {
            Files.createDirectories(target.getParent());
            try (OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE)) {
                created = true;
                Files.copy(source, output);
            }
        } catch (IOException failure) {
            if (created) {
                try {
                    Files.deleteIfExists(target);
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to store file");
        }
        return new StoredFile(key, sizeBytes, mimeType);
    }

    @Override
    public byte[] read(String storageKey) {
        Path target = resolveExactPath(storageKey);
        try {
            return Files.readAllBytes(target);
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
    }

    @Override
    public StreamHandle open(String storageKey) {
        Path target = resolveExactPath(storageKey);
        final long size;
        try {
            size = Files.size(target);
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
        try {
            return new StreamHandle(Files.newInputStream(target), size);
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
    }

    @Override
    public PrefixRead readPrefix(String storageKey, int maxBytes) {
        requirePositive(maxBytes, "maxBytes");
        Path target = resolveExactPath(storageKey);
        try (InputStream content = Files.newInputStream(target)) {
            long size = Files.size(target);
            byte[] prefix = content.readNBytes(maxBytes);
            return new PrefixRead(prefix, size);
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
    }

    @Override
    public byte[] readSuffix(String storageKey, long sizeBytes, int maxBytes) {
        requirePositive(maxBytes, "maxBytes");
        Path target = resolveExactPath(storageKey);
        final long actualSize;
        try {
            actualSize = Files.size(target);
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
        if (actualSize != sizeBytes) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Stored file changed while serving");
        }
        if (actualSize == 0) {
            return new byte[0];
        }
        int suffixLength = (int) Math.min(actualSize, maxBytes);
        long skip = actualSize - suffixLength;
        try (InputStream content = Files.newInputStream(target)) {
            content.skipNBytes(skip);
            byte[] suffix = content.readNBytes(suffixLength);
            if (suffix.length != suffixLength) {
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
            }
            return suffix;
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
    }

    @Override
    public StreamHandle openRange(String storageKey, long start, long length) {
        requireRange(start, length);
        Path target = resolveExactPath(storageKey);
        final long size;
        try {
            size = Files.size(target);
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
        if (start > size || length > size - start) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Stored file changed while serving");
        }
        InputStream content = null;
        try {
            content = Files.newInputStream(target);
            content.skipNBytes(start);
            return new StreamHandle(new ExactLengthInputStream(content, length), size);
        } catch (NoSuchFileException ex) {
            closeQuietly(content);
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            closeQuietly(content);
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
    }

    @Override
    public boolean exists(String storageKey) {
        Path target = resolveDeletionPath(storageKey);
        return target != null && Files.isRegularFile(target, java.nio.file.LinkOption.NOFOLLOW_LINKS);
    }

    @Override
    public void deleteIfExists(String storageKey) {
        Path target = resolveDeletionPath(storageKey);
        if (target == null) {
            return;
        }
        try {
            Files.deleteIfExists(target);
        } catch (NoSuchFileException ex) {
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to delete stored file");
        }
    }

    @Override
    public List<StoredFileInfo> list(String subdir) {
        String folder = StorageContentPolicy.safeSubdir(subdir);
        Path directory = root.resolve(folder).normalize();
        if (!directory.startsWith(root) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        List<StoredFileInfo> files = new ArrayList<>();
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                try {
                    Instant lastModified = Files.getLastModifiedTime(entry, LinkOption.NOFOLLOW_LINKS)
                            .toInstant();
                    files.add(new StoredFileInfo(
                            folder + "/" + entry.getFileName(), lastModified));
                } catch (NoSuchFileException vanished) {
                    // A concurrent delete won the race; the next walk will not see it either.
                }
            }
        } catch (NoSuchFileException vanished) {
            return List.of();
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to list stored files");
        }
        files.sort(Comparator.comparing(StoredFileInfo::lastModified)
                .thenComparing(StoredFileInfo::storageKey));
        return List.copyOf(files);
    }

    /**
     * Resolves a deletion target without following a path outside the storage
     * root. The nearest existing ancestor is canonicalized even when the file
     * is already absent, so a symlinked directory cannot bypass the guard.
     */
    private Path resolveDeletionPath(String storageKey) {
        if (!StorageContentPolicy.isSafeStorageKey(storageKey)) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        Path target = root.resolve(storageKey).normalize();
        if (!target.startsWith(root) || target.equals(root)) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        if (!Files.exists(root)) {
            return null;
        }
        try {
            Path realRoot = root.toRealPath();
            Path existing = target;
            while (existing != null
                    && !Files.exists(existing, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                existing = existing.getParent();
            }
            if (existing == null || !existing.toRealPath().startsWith(realRoot)) {
                throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
            }
            if (Files.exists(target, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(target)) {
                    throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
                }
                Path realTarget = target.toRealPath();
                if (!realTarget.startsWith(realRoot)) {
                    throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
                }
                String actualKey = realRoot.relativize(realTarget).toString().replace('\\', '/');
                if (!actualKey.equals(storageKey)) {
                    throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
                }
            }
            return target;
        } catch (NoSuchFileException ex) {
            return null;
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to resolve stored file");
        }
    }

    private Path resolveExactPath(String storageKey) {
        if (!StorageContentPolicy.isSafeStorageKey(storageKey)) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        Path target = root.resolve(storageKey).normalize();
        if (!target.startsWith(root) || !Files.isRegularFile(target)) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        try {
            Path realRoot = root.toRealPath();
            Path realTarget = target.toRealPath();
            if (!realTarget.startsWith(realRoot)) {
                throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
            }
            String actualKey = realRoot.relativize(realTarget).toString().replace('\\', '/');
            if (!actualKey.equals(storageKey)) {
                throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
            }
            return target;
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
    }

    @Override
    public String resolveUrl(String storageKey) {
        return "/api/v1/files/" + storageKey;
    }

    @Override
    public ObjectMetadata headObject(String storageKey) {
        Path target = resolveExactPath(storageKey);
        try {
            return new ObjectMetadata(Files.size(target), null);
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to inspect stored file");
        }
    }

    @Override
    public StoredFile copyStoredObject(String sourceStorageKey, String subdir, String expectedMimeType) {
        String mime = expectedMimeType != null && com.nexachat.common.util.MagicBytes.ALLOWED_MIMES.contains(expectedMimeType)
                ? expectedMimeType
                : "application/octet-stream";
        return copyStoredObjectTo(sourceStorageKey,
                StorageContentPolicy.newStorageKey(subdir, mime), expectedMimeType);
    }

    @Override
    public StoredFile copyStoredObjectTo(String sourceStorageKey, String destinationStorageKey,
                                         String expectedMimeType) {
        Path source = resolveExactPath(sourceStorageKey);
        String mime = expectedMimeType != null && com.nexachat.common.util.MagicBytes.ALLOWED_MIMES.contains(expectedMimeType)
                ? expectedMimeType
                : "application/octet-stream";
        if (!StorageContentPolicy.isCanonicalStorageKey(destinationStorageKey)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid storage path");
        }
        String destKey = destinationStorageKey;
        Path target = root.resolve(destKey).normalize();
        if (!target.startsWith(root)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid storage path");
        }
        try {
            long size = Files.size(source);
            if (size > MAX_FILE_SIZE_BYTES) {
                throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
            }
            Files.createDirectories(target.getParent());
            Files.copy(source, target);
            return new StoredFile(destKey, size, mime);
        } catch (NoSuchFileException ex) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        } catch (IOException ex) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to copy stored file");
        }
    }

    private static void requirePositive(int value, String name) {
        if (value <= 0) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static void requireRange(long start, long length) {
        if (start < 0 || length <= 0 || start > Long.MAX_VALUE - length) {
            throw new IllegalArgumentException("Invalid byte range");
        }
    }

    private static void closeQuietly(InputStream content) {
        if (content == null) {
            return;
        }
        try {
            content.close();
        } catch (IOException ignored) {
            // Best-effort release on an error path.
        }
    }

    /** Local counterpart of the bounded slice a remote range request returns. */
    private static final class ExactLengthInputStream extends FilterInputStream {

        private long remaining;

        public ExactLengthInputStream(InputStream in, long length) {
            super(in);
            this.remaining = length;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int value = super.read();
            if (value >= 0) {
                remaining--;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int read = super.read(buffer, offset, (int) Math.min(length, remaining));
            if (read > 0) {
                remaining -= read;
            }
            return read;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(Math.min(n, remaining));
            remaining -= skipped;
            return skipped;
        }

        @Override
        public int available() throws IOException {
            return (int) Math.min(super.available(), remaining);
        }
    }
}
