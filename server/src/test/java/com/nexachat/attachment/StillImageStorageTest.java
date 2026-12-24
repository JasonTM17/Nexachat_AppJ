package com.nexachat.attachment;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicReference;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import com.nexachat.attachment.config.S3StorageProperties;
import com.nexachat.attachment.service.LocalStorageService;
import com.nexachat.attachment.service.S3StorageService;
import com.nexachat.attachment.service.StorageService;
public class StillImageStorageTest {
    @TempDir public Path tempDir;

    @Test
    public void localBackendStoresEachAllowedSignatureWithMintedKeyAndRetainsSource() throws Exception {
        var storage = new LocalStorageService(tempDir.resolve("root").toString());
        var signatures = new String[][] {
                {"ffd8ff00112233", "image/jpeg", ".jpg"},
                {"89504e470d0a1a0a00112233", "image/png", ".png"},
                {"52494646040000005745425000112233", "image/webp", ".webp"}
        };
        for (String[] signature : signatures) {
            byte[] bytes = HexFormat.of().parseHex(signature[0]);
            Path source = Files.write(tempDir.resolve("client-name.exe"), bytes);
            var result = storage.storeStillImage("feed", source);
            assertThat(result.storageKey()).startsWith("feed/").endsWith(signature[2])
                    .doesNotContain("client-name");
            assertThat(result.mimeType()).isEqualTo(signature[1]);
            assertThat(result.sizeBytes()).isEqualTo(bytes.length);
            assertThat(storage.read(result.storageKey())).containsExactly(bytes);
            assertThat(Files.readAllBytes(source)).containsExactly(bytes);
        }
    }

    @Test
    public void s3RequestBodyCanReplayExactFileForSdkRetriesWithoutTakingSourceOwnership() throws Exception {
        byte[] bytes = HexFormat.of().parseHex("89504e470d0a1a0a00112233");
        Path source = Files.write(tempDir.resolve("stage.tmp"), bytes);
        S3Client client = mock(S3Client.class);
        AtomicReference<String> key = new AtomicReference<>();
        when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class))).thenAnswer(invocation -> {
            PutObjectRequest request = invocation.getArgument(0);
            RequestBody body = invocation.getArgument(1);
            key.set(request.key());
            assertThat(request.bucket()).isEqualTo("test-bucket");
            assertThat(request.contentType()).isEqualTo("image/png");
            try (var input = body.contentStreamProvider().newStream()) {
                assertThat(input.readAllBytes()).containsExactly(bytes);
            }
            try (var retry = body.contentStreamProvider().newStream()) {
                assertThat(retry.readAllBytes()).containsExactly(bytes);
            }
            return PutObjectResponse.builder().build();
        });

        var result = s3(client).storeStillImage("feed", source);
        assertThat(result.storageKey()).isEqualTo(key.get()).startsWith("feed/").endsWith(".png");
        assertThat(result.mimeType()).isEqualTo("image/png");
        assertThat(result.sizeBytes()).isEqualTo(bytes.length);
        assertThat(Files.readAllBytes(source)).containsExactly(bytes);
        verify(client).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }

    @Test
    public void bothBackendsRejectInvalidMagicOversizedActualFileAndUnsafeSubdir() throws Exception {
        var local = new LocalStorageService(tempDir.resolve("root").toString());
        S3Client client = mock(S3Client.class);
        Path disguised = Files.write(tempDir.resolve("disguised.png"), new byte[] {1, 2, 3});
        Path oversized = tempDir.resolve("oversized.tmp");
        try (var file = new RandomAccessFile(oversized.toFile(), "rw")) {
            file.write(HexFormat.of().parseHex("89504e470d0a1a0a"));
            file.setLength(StorageService.MAX_FILE_SIZE_BYTES + 1);
        }
        Path valid = Files.write(tempDir.resolve("valid.tmp"), HexFormat.of().parseHex("89504e470d0a1a0a"));
        for (StorageService storage : new StorageService[] {local, s3(client)}) {
            assertThat(catchThrowableOfType(ApiException.class, () -> storage.storeStillImage("feed", disguised))
                    .getCode()).isEqualTo(ApiErrorCode.MIME_NOT_ALLOWED);
            assertThat(catchThrowableOfType(ApiException.class, () -> storage.storeStillImage("feed", oversized))
                    .getCode()).isEqualTo(ApiErrorCode.FILE_TOO_LARGE);
            assertThat(catchThrowableOfType(ApiException.class, () -> storage.storeStillImage("../escape", valid))
                    .getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
        assertThat(local.list("feed")).isEmpty();
        verifyNoInteractions(client);
        assertThat(Files.exists(disguised)).isTrue();
        assertThat(Files.exists(oversized)).isTrue();
        assertThat(Files.exists(valid)).isTrue();
    }

    private static S3StorageService s3(S3Client client) {
        return new S3StorageService(client, new S3StorageProperties(
                "http://localhost:9090", "us-east-1", "test-bucket", "test-key",
                "test-secret", null, null, null, null));
    }
}
