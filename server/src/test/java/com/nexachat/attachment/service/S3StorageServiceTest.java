package com.nexachat.attachment.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import java.net.URI;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.config.S3StorageConfiguration;
import com.nexachat.attachment.config.S3StorageProperties;
import com.nexachat.attachment.support.StorageContentPolicy;
public class S3StorageServiceTest {

    private static final String BUCKET = "nexa-storage-test";
    private static final S3StorageProperties PROPERTIES = new S3StorageProperties(
            "http://localhost:9000", "auto", BUCKET, "test-access", "test-secret",
            null, null, null, null);

    @Test
    public void copyTimeoutMustNotResendToTheSameDestination() throws IOException {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var endpoint = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        endpoint.createContext("/", exchange -> {
            try (exchange) {
                if (exchange.getRequestMethod().equals("HEAD")) {
                    exchange.getResponseHeaders().set("Content-Length", "16");
                    exchange.sendResponseHeaders(200, -1);
                } else if (exchange.getRequestHeaders().containsKey("x-amz-copy-source")) {
                    attempts.incrementAndGet();
                    try {
                        Thread.sleep(650);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    exchange.sendResponseHeaders(503, -1);
                } else {
                    exchange.sendResponseHeaders(400, -1);
                }
            }
        });
        endpoint.start();
        var config = new S3StorageConfiguration();
        var properties = new S3StorageProperties("http://127.0.0.1:" + endpoint.getAddress().getPort(),
                "us-east-1", BUCKET, "test-access", "test-secret", Duration.ofSeconds(6),
                Duration.ofSeconds(2), Duration.ofSeconds(1), Duration.ofMillis(300));
        try (var client = config.s3StorageClient(properties);
             var copyClient = config.s3CopyClient(properties)) {
            var service = new S3StorageService(client, properties,
                    (org.springframework.beans.factory.ObjectProvider<S3Presigner>) null, copyClient);
            String stage = StorageContentPolicy.newStorageKey("feed", "image/png");
            String destination = StorageContentPolicy.newStorageKey("feed", "image/png");
            var failure = catchThrowableOfType(ApiException.class,
                    () -> service.copyStoredObjectTo(stage, destination, "image/png"));
            assertThat(failure.getCode()).isEqualTo(ApiErrorCode.INTERNAL_ERROR);
            assertThat(attempts.get()).isOne();
        } finally {
            endpoint.stop(0);
        }
    }

    @Test
    public void avatarSweepListsObjectsAcrossListObjectsV2Pages() {
        S3Client client = mock(S3Client.class);
        when(client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(
                ListObjectsV2Response.builder()
                        .isTruncated(true)
                        .nextContinuationToken("page-2")
                        .contents(
                                object("avatars/new.png", "2026-01-03T00:00:00Z"),
                                object("avatars/nested/ignored.png", "2026-01-01T00:00:00Z"),
                                object("avatars/", "2026-01-01T00:00:00Z"))
                        .build(),
                ListObjectsV2Response.builder()
                        .isTruncated(false)
                        .contents(
                                object("avatars/middle.png", "2026-01-02T00:00:00Z"),
                                object("avatars/old.png", "2026-01-01T00:00:00Z"))
                        .build());

        List<StorageService.StoredFileInfo> listed = new S3StorageService(client, PROPERTIES).list("avatars");

        assertThat(listed).extracting(StorageService.StoredFileInfo::storageKey)
                .containsExactly("avatars/old.png", "avatars/middle.png", "avatars/new.png");
        ArgumentCaptor<ListObjectsV2Request> requests = ArgumentCaptor.forClass(ListObjectsV2Request.class);
        verify(client, times(2)).listObjectsV2(requests.capture());
        assertThat(requests.getAllValues())
                .allSatisfy(request -> {
                    assertThat(request.bucket()).isEqualTo(BUCKET);
                    assertThat(request.prefix()).isEqualTo("avatars/");
                    assertThat(request.delimiter()).isEqualTo("/");
                });
        assertThat(requests.getAllValues()).extracting(ListObjectsV2Request::continuationToken)
                .containsExactly(null, "page-2");
    }

    @Test
    public void deleteIfExistsUsesOneIdempotentDeleteWithoutAHeadObjectProbe() {
        S3Client client = mock(S3Client.class);
        when(client.deleteObject(any(DeleteObjectRequest.class)))
                .thenReturn(DeleteObjectResponse.builder().build());

        new S3StorageService(client, PROPERTIES).deleteIfExists("avatars/removed.png");
        new S3StorageService(client, PROPERTIES).deleteIfExists("avatars/removed.png");

        ArgumentCaptor<DeleteObjectRequest> request = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(client, times(2)).deleteObject(request.capture());
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo("avatars/removed.png");
        verify(client, never()).headObject(any(HeadObjectRequest.class));
    }

    // ------------------------------------------------- bounded range reads

    @Test
    public void readPrefix_requestsExactlyTheSniffWindow() {
        S3Client client = mock(S3Client.class);
        AtomicBoolean closed = new AtomicBoolean();
        when(client.getObject(any(GetObjectRequest.class)))
                .thenReturn(response("bytes 0-3/12", 4, "0123", closed));

        StorageService.PrefixRead prefix = new S3StorageService(client, PROPERTIES)
                .readPrefix("attachments/x.png", 4);

        assertThat(new String(prefix.bytes(), StandardCharsets.UTF_8)).isEqualTo("0123");
        assertThat(prefix.sizeBytes()).isEqualTo(12);
        ArgumentCaptor<GetObjectRequest> request = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(client).getObject(request.capture());
        assertThat(request.getValue().bucket()).isEqualTo(BUCKET);
        assertThat(request.getValue().key()).isEqualTo("attachments/x.png");
        assertThat(request.getValue().range()).isEqualTo("bytes=0-3");
        assertThat(closed).isTrue();
    }

    @Test
    public void readPrefix_ignoresANonRangedResponseBodyPastTheWindow() {
        S3Client client = mock(S3Client.class);
        AtomicBoolean closed = new AtomicBoolean();
        when(client.getObject(any(GetObjectRequest.class)))
                .thenReturn(plainResponse(5, "01234", closed));
        when(client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().contentLength(5L).build());

        StorageService.PrefixRead prefix = new S3StorageService(client, PROPERTIES)
                .readPrefix("attachments/x.png", 3);

        assertThat(new String(prefix.bytes(), StandardCharsets.UTF_8)).isEqualTo("012");
        assertThat(prefix.sizeBytes()).isEqualTo(5);
        assertThat(closed).isTrue();
    }

    @Test
    public void readPrefix_emptyObjectIsReportedAsZeroBytes() {
        S3Client client = mock(S3Client.class);
        when(client.getObject(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(416).build());
        when(client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().contentLength(0L).build());

        StorageService.PrefixRead prefix = new S3StorageService(client, PROPERTIES)
                .readPrefix("attachments/empty.png", 64);

        assertThat(prefix.bytes()).isEmpty();
        assertThat(prefix.sizeBytes()).isZero();
    }

    @Test
    public void readSuffix_requestsTheExactTailRange() {
        S3Client client = mock(S3Client.class);
        AtomicBoolean closed = new AtomicBoolean();
        when(client.getObject(any(GetObjectRequest.class)))
                .thenReturn(response("bytes 8-11/12", 4, "89ab", closed));

        byte[] suffix = new S3StorageService(client, PROPERTIES)
                .readSuffix("attachments/x.png", 12, 4);

        assertThat(new String(suffix, StandardCharsets.UTF_8)).isEqualTo("89ab");
        ArgumentCaptor<GetObjectRequest> request = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(client).getObject(request.capture());
        assertThat(request.getValue().range()).isEqualTo("bytes=8-11");
        assertThat(closed).isTrue();
    }

    @Test
    public void readSuffix_shortProviderBodyFailsClosedAndReleasesTheStream() {
        S3Client client = mock(S3Client.class);
        AtomicBoolean closed = new AtomicBoolean();
        when(client.getObject(any(GetObjectRequest.class)))
                .thenReturn(response("bytes 8-11/12", 4, "89", closed));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> new S3StorageService(client, PROPERTIES)
                        .readSuffix("attachments/x.png", 12, 4));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INTERNAL_ERROR);
        assertThat(closed).isTrue();
    }

    @Test
    public void readSuffix_rejectsAProviderThatIgnoredTheRange() {
        S3Client client = mock(S3Client.class);
        AtomicBoolean closed = new AtomicBoolean();
        when(client.getObject(any(GetObjectRequest.class)))
                .thenReturn(plainResponse(12, "0123456789ab", closed));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> new S3StorageService(client, PROPERTIES)
                        .readSuffix("attachments/x.png", 12, 4));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INTERNAL_ERROR);
        assertThat(closed).isTrue();
    }

    @Test
    public void openRange_requestsTheExactSliceAndStopsAtItsLength() throws IOException {
        S3Client client = mock(S3Client.class);
        AtomicBoolean closed = new AtomicBoolean();
        when(client.getObject(any(GetObjectRequest.class)))
                .thenReturn(response("bytes 4-5/10", 2, "45EXTRA", closed));

        try (StorageService.StreamHandle handle = new S3StorageService(client, PROPERTIES)
                .openRange("attachments/x.png", 4, 2)) {
            assertThat(handle.sizeBytes()).isEqualTo(10);
            assertThat(handle.content().readAllBytes())
                    .containsExactly("45".getBytes(StandardCharsets.UTF_8));
        }

        ArgumentCaptor<GetObjectRequest> request = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(client).getObject(request.capture());
        assertThat(request.getValue().range()).isEqualTo("bytes=4-5");
        assertThat(closed).isTrue();
    }

    @Test
    public void openRange_rejectsAnIgnoredSliceAtANonZeroOffset() {
        S3Client client = mock(S3Client.class);
        AtomicBoolean closed = new AtomicBoolean();
        when(client.getObject(any(GetObjectRequest.class)))
                .thenReturn(plainResponse(10, "0123456789", closed));
        when(client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(HeadObjectResponse.builder().contentLength(10L).build());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> new S3StorageService(client, PROPERTIES)
                        .openRange("attachments/x.png", 4, 2));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INTERNAL_ERROR);
        assertThat(closed).isTrue();
    }

    @Test
    public void openRange_missingObjectMapsToFileNotFound() {
        S3Client client = mock(S3Client.class);
        when(client.getObject(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(404).build());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> new S3StorageService(client, PROPERTIES)
                        .openRange("attachments/missing.png", 0, 4));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
    }

    @Test
    public void readPrefix_providerFailureMapsToInternalError() {
        S3Client client = mock(S3Client.class);
        when(client.getObject(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(500).build());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> new S3StorageService(client, PROPERTIES)
                        .readPrefix("attachments/x.png", 4));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.INTERNAL_ERROR);
    }

    @Test
    public void readPrefix_rejectsAHostileKeyBeforeAnyCall() {
        S3Client client = mock(S3Client.class);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> new S3StorageService(client, PROPERTIES).readPrefix("../x.png", 4));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        verify(client, never()).getObject(any(GetObjectRequest.class));
    }

    @Test
    public void propertiesApplyBoundedDeadlineDefaults() {
        S3StorageProperties properties = new S3StorageProperties(
                "http://localhost:9000", null, BUCKET, "key", "secret",
                null, null, null, null);

        assertThat(properties.region()).isEqualTo("auto");
        assertThat(properties.apiCallTimeout()).isEqualTo(S3StorageProperties.DEFAULT_API_CALL_TIMEOUT);
        assertThat(properties.apiCallAttemptTimeout())
                .isEqualTo(S3StorageProperties.DEFAULT_API_CALL_ATTEMPT_TIMEOUT);
        assertThat(properties.connectionTimeout())
                .isEqualTo(S3StorageProperties.DEFAULT_CONNECTION_TIMEOUT);
        assertThat(properties.socketTimeout()).isEqualTo(S3StorageProperties.DEFAULT_SOCKET_TIMEOUT);
    }

    @Test
    public void propertiesRejectNonPositiveDeadlines() {
        for (int slot = 0; slot < 4; slot++) {
            Duration[] values = {
                    Duration.ofSeconds(60), Duration.ofSeconds(30),
                    Duration.ofSeconds(5), Duration.ofSeconds(30)};
            values[slot] = Duration.ZERO;
            assertThat(catchThrowableOfType(IllegalStateException.class,
                    () -> new S3StorageProperties("http://localhost:9000", "auto", BUCKET,
                            "key", "secret", values[0], values[1], values[2], values[3])))
                    .as("slot %s", slot)
                    .isNotNull();
        }
    }

    @Test
    public void propertiesRejectAnAttemptDeadlineBeyondTheCallDeadline() {
        assertThat(catchThrowableOfType(IllegalStateException.class,
                () -> new S3StorageProperties("http://localhost:9000", "auto", BUCKET,
                        "key", "secret", Duration.ofSeconds(1), Duration.ofSeconds(2),
                        Duration.ofSeconds(1), Duration.ofSeconds(1))))
                .isNotNull();
    }

    @Test
    public void presignedPutGeneratesSignedUrlAndValidatesHeadAndCopy() {
        S3Client client = mock(S3Client.class);
        try (S3Presigner presigner = S3Presigner.builder()
                .endpointOverride(URI.create("http://localhost:9000"))
                .region(Region.of("us-east-1"))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create("test-access", "test-secret")))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build()) {
            S3StorageService service = new S3StorageService(client, PROPERTIES, presigner);
            assertThat(service.supportsDirectPresignedPut()).isTrue();

            StorageService.PresignedPutUrl put = service.createPresignedPutUrl(
                    "attachments", "video/mp4", 1024L, Duration.ofMinutes(5));
            assertThat(put.storageKey()).startsWith("attachments/").endsWith(".mp4");
            assertThat(put.method()).isEqualTo("PUT");
            assertThat(put.requiredHeaders()).containsEntry("Content-Type", "video/mp4");
            assertThat(put.uploadUrl()).contains(BUCKET + "/" + put.storageKey())
                    .contains("X-Amz-Signature=");

            when(client.headObject(any(HeadObjectRequest.class)))
                    .thenReturn(HeadObjectResponse.builder().contentLength(1024L).contentType("video/mp4").build());
            StorageService.ObjectMetadata meta = service.headObject(put.storageKey());
            assertThat(meta.contentLength()).isEqualTo(1024L);
            assertThat(meta.contentType()).isEqualTo("video/mp4");

            when(client.copyObject(any(CopyObjectRequest.class)))
                    .thenReturn(CopyObjectResponse.builder().build());
            StorageService.StoredFile copied = service.copyStoredObject(
                    put.storageKey(), "attachments", "video/mp4");
            assertThat(copied.storageKey()).startsWith("attachments/").endsWith(".mp4")
                    .isNotEqualTo(put.storageKey());
            assertThat(copied.sizeBytes()).isEqualTo(1024L);
            assertThat(copied.mimeType()).isEqualTo("video/mp4");

            String finalKey = StorageContentPolicy.newStorageKey("attachments", "video/mp4");
            StorageService.StoredFile immutable = service.copyStoredObjectTo(
                    put.storageKey(), finalKey, "video/mp4");
            assertThat(immutable.storageKey()).isEqualTo(finalKey);
            ArgumentCaptor<CopyObjectRequest> copies = ArgumentCaptor.forClass(CopyObjectRequest.class);
            verify(client, times(2)).copyObject(copies.capture());
            CopyObjectRequest exactCopy = copies.getAllValues().get(1);
            assertThat(exactCopy.sourceKey()).isEqualTo(put.storageKey());
            assertThat(exactCopy.destinationKey()).isEqualTo(finalKey);
        }
    }

    private static ResponseInputStream<GetObjectResponse> response(
            String contentRange, long length, String body, AtomicBoolean closed) {
        GetObjectResponse response = GetObjectResponse.builder()
                .contentRange(contentRange)
                .contentLength(length)
                .build();
        return stream(response, body, closed);
    }

    private static ResponseInputStream<GetObjectResponse> plainResponse(
            long length, String body, AtomicBoolean closed) {
        GetObjectResponse response = GetObjectResponse.builder()
                .contentLength(length)
                .build();
        return stream(response, body, closed);
    }

    private static ResponseInputStream<GetObjectResponse> stream(
            GetObjectResponse response, String body, AtomicBoolean closed) {
        ByteArrayInputStream delegate = new ByteArrayInputStream(
                body.getBytes(StandardCharsets.UTF_8)) {
            @Override
            public void close() throws IOException {
                closed.set(true);
                super.close();
            }
        };
        return new ResponseInputStream<>(response, AbortableInputStream.create(delegate));
    }

    private static S3Object object(String key, String lastModified) {
        return S3Object.builder().key(key).lastModified(Instant.parse(lastModified)).build();
    }
}
