package com.nexachat.attachment.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Set;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.service.StorageService;
public class StorageContentPolicyTest {

    @Test
    public void verifyPresignedUploadAcceptsUtf8MultiByteCharSplitAcrossPrefixBoundary() {
        byte[] prefix = new byte[64 * 1024];
        Arrays.fill(prefix, (byte) 'a');
        // Place 2 bytes of a 3-byte UTF-8 sequence ("ệ" = E1 BB 87) at the end of the 64 KiB prefix.
        byte[] multibyte = "ệ".getBytes(StandardCharsets.UTF_8);
        assertThat(multibyte).hasSize(3);
        prefix[prefix.length - 2] = multibyte[0];
        prefix[prefix.length - 1] = multibyte[1];

        StorageService storage = mock(StorageService.class);
        long totalSize = prefix.length + 128L;
        when(storage.headObject("docs/split.txt")).thenReturn(new StorageService.ObjectMetadata(totalSize, "text/plain"));
        when(storage.readPrefix(eq("docs/split.txt"), anyInt()))
                .thenReturn(new StorageService.PrefixRead(prefix, totalSize));

        StorageContentPolicy.VerifiedStoredUpload verified = StorageContentPolicy.verifyPresignedUpload(
                storage, "docs/split.txt", "text/plain", 1024 * 1024L, false, Set.of("text/plain"));

        assertThat(verified.sniffedMimeType()).isEqualTo("text/plain");
        assertThat(verified.sizeBytes()).isEqualTo(totalSize);
    }

    @Test
    public void verifyPresignedUploadRejectsMalformedUtf8InMiddleOfTruncatedPrefix() {
        byte[] prefix = new byte[64 * 1024];
        Arrays.fill(prefix, (byte) 'a');
        prefix[100] = (byte) 0xFF;

        StorageService storage = mock(StorageService.class);
        long totalSize = prefix.length + 128L;
        when(storage.headObject("docs/bad.txt")).thenReturn(new StorageService.ObjectMetadata(totalSize, "text/plain"));
        when(storage.readPrefix(eq("docs/bad.txt"), anyInt()))
                .thenReturn(new StorageService.PrefixRead(prefix, totalSize));

        assertThatThrownBy(() -> StorageContentPolicy.verifyPresignedUpload(
                storage, "docs/bad.txt", "text/plain", 1024 * 1024L, false, Set.of("text/plain")))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getCode())
                .isEqualTo(ApiErrorCode.MIME_NOT_ALLOWED);
        verify(storage).deleteIfExists("docs/bad.txt");
    }

    @Test
    public void inspectMp4FileVerifiesLargeTrailingMoovWithoutWholeFileHeapBuffer(@TempDir Path dir) throws Exception {
        Path mp4 = dir.resolve("large-1min.mp4");
        byte[] ftyp = {
                0, 0, 0, 24, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm',
                0, 0, 2, 0, 'i', 's', 'o', 'm', 'a', 'v', 'c', '1'
        };
        int mdatSize = 5 * 1024 * 1024;
        byte[] mdatHeader = ByteBuffer.allocate(8).putInt(mdatSize).put("mdat".getBytes(StandardCharsets.US_ASCII)).array();
        byte[] mdatPayload = new byte[mdatSize - 8];
        // Minimal valid moov + mvhd (60s) + trak/mdia/hdlr ('vide') placed AFTER mdat.
        byte[] mvhd = ByteBuffer.allocate(108)
                .putInt(108).put("mvhd".getBytes(StandardCharsets.US_ASCII))
                .putInt(0) // version + flags
                .putInt(0).putInt(0) // creation / modification
                .putInt(1000) // timescale
                .putInt(60_000) // duration (60s)
                .array();
        byte[] hdlr = ByteBuffer.allocate(32)
                .putInt(32).put("hdlr".getBytes(StandardCharsets.US_ASCII))
                .putInt(0).putInt(0)
                .put("vide".getBytes(StandardCharsets.US_ASCII))
                .array();
        byte[] mdhd = ByteBuffer.allocate(32)
                .putInt(32).put("mdhd".getBytes(StandardCharsets.US_ASCII))
                .putInt(0).putInt(0).putInt(0).putInt(1000).putInt(60_000).putInt(0)
                .array();
        byte[] stts = ByteBuffer.allocate(24)
                .putInt(24).put("stts".getBytes(StandardCharsets.US_ASCII))
                .putInt(0).putInt(1).putInt(60).putInt(1000)
                .array();
        byte[] stsz = ByteBuffer.allocate(20)
                .putInt(20).put("stsz".getBytes(StandardCharsets.US_ASCII))
                .putInt(0).putInt(64).putInt(60)
                .array();
        byte[] stbl = ByteBuffer.allocate(8 + stts.length + stsz.length)
                .putInt(8 + stts.length + stsz.length).put("stbl".getBytes(StandardCharsets.US_ASCII))
                .put(stts).put(stsz)
                .array();
        byte[] minf = ByteBuffer.allocate(8 + stbl.length)
                .putInt(8 + stbl.length).put("minf".getBytes(StandardCharsets.US_ASCII))
                .put(stbl)
                .array();
        byte[] mdia = ByteBuffer.allocate(8 + mdhd.length + hdlr.length + minf.length)
                .putInt(8 + mdhd.length + hdlr.length + minf.length).put("mdia".getBytes(StandardCharsets.US_ASCII))
                .put(mdhd).put(hdlr).put(minf)
                .array();
        byte[] trak = ByteBuffer.allocate(8 + mdia.length)
                .putInt(8 + mdia.length).put("trak".getBytes(StandardCharsets.US_ASCII))
                .put(mdia)
                .array();
        byte[] moov = ByteBuffer.allocate(8 + mvhd.length + trak.length)
                .putInt(8 + mvhd.length + trak.length).put("moov".getBytes(StandardCharsets.US_ASCII))
                .put(mvhd)
                .put(trak)
                .array();
        try (FileChannel ch = FileChannel.open(mp4, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ch.write(ByteBuffer.wrap(ftyp));
            ch.write(ByteBuffer.wrap(mdatHeader));
            ch.write(ByteBuffer.wrap(mdatPayload));
            ch.write(ByteBuffer.wrap(moov));
        }
        assertThat(Files.size(mp4)).isGreaterThan(5L * 1024L * 1024L);
        StorageContentPolicy.StagedMp4Video staged = StorageContentPolicy.inspectMp4File(mp4, 25L * 1024L * 1024L);
        assertThat(staged.sizeBytes()).isEqualTo(Files.size(mp4));
        assertThat(staged.durationMs()).isEqualTo(60_000);
    }
}
