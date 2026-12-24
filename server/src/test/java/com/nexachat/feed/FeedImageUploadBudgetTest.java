package com.nexachat.feed;

import com.nexachat.attachment.service.LocalStorageService;
import com.nexachat.attachment.support.MultipartTempDirectory;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.UploadAdmission;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.testutil.FeedImageFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.web.multipart.MultipartFile;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.feed.service.FeedService;
import com.nexachat.feed.support.FeedRateLimits;
import com.nexachat.feed.support.FeedStore;
public class FeedImageUploadBudgetTest {
    private static final Instant NOW = Instant.parse("2026-12-06T08:00:00Z");
    private static final int MAX_BYTES = (int) StorageService.MAX_FILE_SIZE_BYTES;
    private static final byte[] PNG = FeedImageFixtures.png();

    @TempDir public Path tempDir;
    private final UUID owner = UUID.randomUUID();
    private final FeedStore store = mock(FeedStore.class);
    private final FeedRateLimits rateLimits = mock(FeedRateLimits.class);
    private final UploadAdmission admission = new UploadAdmission(1, 0);

    @Test
    public void multipartRejectsLocationMetadataBeforeStoringOrCharging() throws Exception {
        var storage = new LocalStorageService(tempDir.resolve("stored").toString());
        var service = service(storage);
        byte[] tagged = FeedImageFixtures.addChunk(FeedImageFixtures.png(), "eXIf",
                java.util.HexFormat.of().parseHex("49492a0008000000010025880400010000001a00000000000000000000000000"));
        var file = new MockMultipartFile("file", "photo.jpg", "image/jpeg", tagged);

        var error = catchThrowableOfType(ApiException.class, () -> service.upload(owner, file, 16, 16));
        assertThat(error).isNotNull();
        assertThat(error.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        assertThat(storage.list("feed")).isEmpty();
        verifyNoInteractions(rateLimits);
        assertSpoolEmpty();
    }

    @Test
    public void largeStillImageUsesBoundedStreamAndPreservesBytes() throws Exception {
        var file = new GeneratedPart(MAX_BYTES, MAX_BYTES, true, -1);
        var storage = new LocalStorageService(tempDir.resolve("stored").toString());
        var service = service(storage);
        var response = service.upload(owner, file, 100, 200);

        var key = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(store).insertImage(eq(response.imageId()), eq(owner), key.capture(), eq("image/png"),
                eq((long) MAX_BYTES), eq(100), eq(200), isNull(), eq(NOW));
        assertThat(response.mimeType()).isEqualTo("image/png");
        assertThat(response.url()).isEqualTo(FeedService.IMAGE_PATH + response.imageId());
        assertThat(key.getValue()).startsWith("feed/").endsWith(".png");
        try (var handle = storage.open(key.getValue())) {
            assertThat(handle.sizeBytes()).isEqualTo(MAX_BYTES);
            assertThat(digest(handle.content())).containsExactly(expectedDigest(MAX_BYTES));
        }
        verify(rateLimits, times(2)).consume(anyString(), anyLong(), any(), anyString());

        // This is an actual call/byte measurement, not a process heap estimate.
        // The legacy path calls getBytes and materialises an entire upload array.
        System.out.printf("FEED_IMAGE_BUDGET getBytesCalls=%d materializedBytes=%d streamBytes=%d maxRequested=%d streamsClosed=%d%n",
                file.getBytesCalls, file.materializedBytes, file.streamBytes,
                file.maxRequested, file.streamsClosed);
        assertThat(file.getBytesCalls).as("feed upload full-array budget").isZero();
        assertThat(file.materializedBytes).isZero();
        assertThat(file.streamBytes).isEqualTo(MAX_BYTES);
        assertThat(file.maxRequested).isBetween(1, 16 * 1024);
        assertThat(file.streamsClosed).isEqualTo(1);
        assertSpoolEmpty();
    }

    @Test
    public void understatedSizeCannotBypassActualLimitOrConsumeQuota() throws Exception {
        var storage = new LocalStorageService(tempDir.resolve("stored").toString());
        var file = new GeneratedPart(MAX_BYTES + 1, 1, true, -1);
        var failure = catchThrowableOfType(ApiException.class,
                () -> service(storage).upload(owner, file, null, null));
        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.FILE_TOO_LARGE);
        verifyNoInteractions(rateLimits);
        verify(store, never()).insertImage(any(), any(), anyString(), anyString(), anyLong(), any(), any(), any(), any());
        assertThat(storage.list("feed")).isEmpty();
        assertThat(file.getBytesCalls).isZero();
        assertThat(file.streamBytes).isEqualTo(MAX_BYTES + 1L);
        assertThat(file.streamsClosed).isEqualTo(1);
        assertSpoolEmpty();
    }

    @Test
    public void disguisedNonImageAndReadFailureReleasePermitAndSpool() throws Exception {
        var storage = new LocalStorageService(tempDir.resolve("stored").toString());
        var service = service(storage);
        var wrong = new GeneratedPart(1024, 1024, false, -1);
        var io = new GeneratedPart(100 * 1024, 100 * 1024, true, 40 * 1024);
        assertThat(catchThrowableOfType(ApiException.class,
                () -> service.upload(owner, wrong, null, null)).getCode()).isEqualTo(ApiErrorCode.MIME_NOT_ALLOWED);
        assertThat(catchThrowableOfType(ApiException.class,
                () -> service.upload(owner, io, null, null)).getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(rateLimits);
        assertThat(storage.list("feed")).isEmpty();
        assertThat(wrong.streamsClosed).isEqualTo(1);
        assertThat(io.streamsClosed).isEqualTo(1);
        assertSpoolEmpty();
        try (var permit = admission.acquire()) {
            // No leaked permit even after two failed uploads.
        }
    }

    @Test
    public void localSpoolIoFailureReturnsInternalErrorAndReleasesAdmission() throws Exception {
        var storage = new LocalStorageService(tempDir.resolve("stored").toString());
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(new StubTransactionManager());
        MultipartTempDirectory brokenSpool = mock(MultipartTempDirectory.class);
        when(brokenSpool.createUploadSpool()).thenThrow(new IOException("scratch disk full"));
        FeedImageService brokenService = new FeedImageService(store, rateLimits, storage, admission, brokenSpool,
                Clock.fixed(NOW, ZoneOffset.UTC), provider);

        var file = new GeneratedPart(1024, 1024, true, -1);
        ApiException failure = catchThrowableOfType(ApiException.class,
                () -> brokenService.upload(owner, file, null, null));

        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.INTERNAL_ERROR);
        verifyNoInteractions(rateLimits);
        assertThat(storage.list("feed")).isEmpty();
        try (var permit = admission.acquire()) {
            // Spool failure must still release the upload permit.
        }
    }

    @Test
    public void quotaDenialAndBindFailureCleanTheSpoolAndStoredObject() throws Exception {
        var storage = new LocalStorageService(tempDir.resolve("stored").toString());
        var service = service(storage);
        var denied = new GeneratedPart(1024, 1024, true, -1);
        doThrow(ApiException.of(ApiErrorCode.RATE_LIMITED))
                .when(rateLimits).consume(anyString(), anyLong(), any(), anyString());
        assertThat(catchThrowableOfType(ApiException.class,
                () -> service.upload(owner, denied, null, null)).getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(storage.list("feed")).isEmpty();
        assertThat(denied.streamsClosed).isEqualTo(1);
        assertSpoolEmpty();

        reset(rateLimits);
        doThrow(new IllegalStateException("fixture bind failure")).when(store)
                .insertImage(any(), any(), anyString(), anyString(), anyLong(), any(), any(), any(), any());
        var bind = new GeneratedPart(1024, 1024, true, -1);
        assertThat(catchThrowableOfType(IllegalStateException.class,
                () -> service.upload(owner, bind, null, null))).hasMessage("fixture bind failure");
        assertThat(storage.list("feed")).isEmpty();
        assertThat(bind.streamsClosed).isEqualTo(1);
        assertSpoolEmpty();
        try (var permit = admission.acquire()) {
            // Both failure paths restore admission.
        }
    }

    private FeedImageService service(StorageService storage) {
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(new StubTransactionManager());
        var spool = new MultipartTempDirectory(tempDir.resolve("spool").toString());
        spool.afterPropertiesSet();
        return new FeedImageService(store, rateLimits, storage, admission, spool,
                Clock.fixed(NOW, ZoneOffset.UTC), provider);
    }

    private void assertSpoolEmpty() throws IOException {
        Path spool = tempDir.resolve("spool");
        assertThat(Files.isDirectory(spool)).isTrue();
        try (var entries = Files.list(spool)) {
            assertThat(entries.toList()).isEmpty();
        }
    }

    // Keep the size and stream budget exact with a private ancillary chunk before IEND.
    private static byte pattern(int offset, int size) {
        int start = PNG.length - 12;
        if (offset < start) return PNG[offset];
        if (offset >= size - 12) return PNG[PNG.length - (size - offset)];
        int index = offset - start;
        if (index < 4) return (byte) ((size - PNG.length - 12) >>> (24 - 8 * index));
        if (index < 8) return (byte) "raNd".charAt(index - 4);
        return (byte) (offset * 31 + 7);
    }

    private static byte[] expectedDigest(int size) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[8192];
        for (int pos = 0; pos < size; ) {
            int count = Math.min(block.length, size - pos);
            for (int i = 0; i < count; i++) block[i] = pattern(pos + i, size);
            digest.update(block, 0, count);
            pos += count;
        }
        return digest.digest();
    }

    private static byte[] digest(InputStream input) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] block = new byte[8192];
        for (int read; (read = input.read(block)) != -1; ) digest.update(block, 0, read);
        return digest.digest();
    }

    /** Generates the upload on demand; only getBytes materialises the whole file. */
    private static final class GeneratedPart implements MultipartFile {
        private final int actual;
        private final long reported;
        private final boolean image;
        private final int failAt;
        public int getBytesCalls;
        public long materializedBytes;
        public long streamBytes;
        public int maxRequested;
        public int streamsClosed;

        public GeneratedPart(int actual, long reported, boolean image, int failAt) {
            this.actual = actual;
            this.reported = reported;
            this.image = image;
            this.failAt = failAt;
        }

        @Override public String getName() { return "file"; }
        @Override public String getOriginalFilename() { return "not-trusted.exe"; }
        @Override public String getContentType() { return "application/octet-stream"; }
        @Override public boolean isEmpty() { return reported == 0; }
        @Override public long getSize() { return reported; }

        private byte value(int offset) { return image ? pattern(offset, actual) : 0; }

        @Override
        public byte[] getBytes() throws IOException {
            getBytesCalls++;
            if (failAt >= 0) throw new IOException("fixture read error");
            byte[] bytes = new byte[actual];
            materializedBytes += bytes.length;
            for (int i = 0; i < bytes.length; i++) bytes[i] = value(i);
            return bytes;
        }

        @Override
        public InputStream getInputStream() {
            return new InputStream() {
                private int pos;
                private boolean closed;

                @Override
                public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
                }

                @Override
                public int read(byte[] bytes, int offset, int length) throws IOException {
                    maxRequested = Math.max(maxRequested, length);
                    if (failAt >= 0 && pos >= failAt) throw new IOException("fixture read error");
                    if (pos == actual) return -1;
                    int count = Math.min(length, actual - pos);
                    if (failAt >= 0) count = Math.min(count, failAt - pos);
                    for (int i = 0; i < count; i++) bytes[offset + i] = value(pos + i);
                    pos += count;
                    streamBytes += count;
                    return count;
                }

                @Override public void close() {
                    if (!closed) {
                        closed = true;
                        streamsClosed++;
                    }
                }
            };
        }

        @Override public void transferTo(File destination) {
            throw new UnsupportedOperationException("fixture requires bounded streaming");
        }
    }

    private static final class StubTransactionManager extends AbstractPlatformTransactionManager {
        @Override protected Object doGetTransaction() { return new Object(); }
        @Override protected void doBegin(Object transaction, TransactionDefinition definition) {}
        @Override protected void doCommit(DefaultTransactionStatus status) {}
        @Override protected void doRollback(DefaultTransactionStatus status) {}
    }
}
