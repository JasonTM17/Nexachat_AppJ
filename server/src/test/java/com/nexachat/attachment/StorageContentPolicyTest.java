package com.nexachat.attachment;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StorageContentPolicyTest {

    @Test
    void verifyPresignedUploadAcceptsUtf8MultiByteCharSplitAcrossPrefixBoundary() {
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
    void verifyPresignedUploadRejectsMalformedUtf8InMiddleOfTruncatedPrefix() {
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
}
