package com.nexachat.attachment;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.attachment.config.S3StorageConfiguration;
import com.nexachat.attachment.config.S3StorageProperties;
import com.nexachat.attachment.service.S3StorageService;
import com.nexachat.attachment.service.StorageService;
@Testcontainers(disabledWithoutDocker = true)
public class S3StorageServiceIT {

    private static final String BUCKET = "nexa-storage-it";
    private static final String ACCESS_KEY = "test-access-key";
    private static final String SECRET_KEY = "test-secret-key";
    private static final byte[] PNG_BYTES = new byte[] {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52
    };

    @Container
    private static final GenericContainer<?> S3MOCK = new GenericContainer<>(
            DockerImageName.parse("adobe/s3mock:5.2.3"))
            .withExposedPorts(9090)
            .waitingFor(Wait.forHttp("/favicon.ico")
                    .forPort(9090)
                    .forStatusCode(200)
                    .withStartupTimeout(Duration.ofMinutes(2)));

    private static S3Client client;
    private static S3StorageService storage;

    @BeforeAll
    public static void createBucket() {
        URI endpoint = URI.create("http://" + S3MOCK.getHost() + ":" + S3MOCK.getMappedPort(9090));
        S3StorageProperties properties = new S3StorageProperties(
                endpoint.toString(), "us-east-1", BUCKET, ACCESS_KEY, SECRET_KEY, null, null, null, null);
        client = new S3StorageConfiguration().s3StorageClient(properties);
        client.createBucket(CreateBucketRequest.builder().bucket(BUCKET).build());
        storage = new S3StorageService(client, properties);
    }

    @AfterAll
    public static void closeClient() {
        if (client != null) {
            client.close();
        }
    }

    @Test
    public void storesListsStreamsAndPurgesObjectsThroughS3CompatibleApi() throws Exception {
        StorageService.StoredFile stored = storage.store("avatars", "ignored.png", "image/png", PNG_BYTES);

        assertThat(storage.resolveUrl(stored.storageKey()))
                .startsWith("/api/v1/files/")
                .doesNotContain(BUCKET)
                .doesNotContain(S3MOCK.getHost());
        assertThat(storage.exists(stored.storageKey())).isTrue();
        assertThat(storage.read(stored.storageKey())).containsExactly(PNG_BYTES);
        try (StorageService.StreamHandle handle = storage.open(stored.storageKey())) {
            assertThat(handle.sizeBytes()).isEqualTo(PNG_BYTES.length);
            assertThat(handle.content().readAllBytes()).containsExactly(PNG_BYTES);
        }
        assertThat(storage.list("avatars"))
                .extracting(StorageService.StoredFileInfo::storageKey)
                .containsExactly(stored.storageKey());

        storage.deleteIfExists(stored.storageKey());
        storage.deleteIfExists(stored.storageKey());
        assertThat(storage.exists(stored.storageKey())).isFalse();
    }

    @Test
    public void stagedStillImageRoundTripsThroughS3CompatibleApi(@TempDir Path tempDir) throws Exception {
        Path source = Files.write(tempDir.resolve("stage.tmp"), PNG_BYTES);
        var stored = storage.storeStillImage("feed", source);
        try {
            assertThat(stored.mimeType()).isEqualTo("image/png");
            assertThat(stored.sizeBytes()).isEqualTo(PNG_BYTES.length);
            assertThat(storage.read(stored.storageKey())).containsExactly(PNG_BYTES);
            assertThat(Files.readAllBytes(source)).containsExactly(PNG_BYTES);
        } finally {
            storage.deleteIfExists(stored.storageKey());
        }
    }

    @Test
    public void boundedPrefixSuffixAndRangeReadsMatchTheStoredBytes() throws Exception {
        byte[] content = new byte[200 * 1024];
        System.arraycopy(PNG_BYTES, 0, content, 0, PNG_BYTES.length);
        for (int i = PNG_BYTES.length; i < content.length; i++) {
            content[i] = (byte) ('a' + (i % 26));
        }
        StorageService.StoredFile stored =
                storage.store("attachments", "ignored.png", "image/png", content);

        StorageService.PrefixRead prefix = storage.readPrefix(stored.storageKey(), 64 * 1024);
        assertThat(prefix.sizeBytes()).isEqualTo(content.length);
        assertThat(prefix.bytes()).containsExactly(java.util.Arrays.copyOf(content, 64 * 1024));

        byte[] suffix = storage.readSuffix(stored.storageKey(), content.length, 4096);
        assertThat(suffix).containsExactly(java.util.Arrays.copyOfRange(
                content, content.length - 4096, content.length));

        try (StorageService.StreamHandle handle =
                     storage.openRange(stored.storageKey(), content.length - 1024, 1024)) {
            assertThat(handle.sizeBytes()).isEqualTo(content.length);
            assertThat(handle.content().readAllBytes()).containsExactly(
                    java.util.Arrays.copyOfRange(content, content.length - 1024, content.length));
        }

        storage.deleteIfExists(stored.storageKey());
    }
}
