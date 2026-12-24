package com.nexachat.attachment.service;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.nexachat.attachment.config.AzureBlobStorageProperties;
public class AzureBlobStorageServiceTest {

    private static final byte[] PNG = hex("89504E470D0A1A0A0000000D4948445200000001000000010802000000907753DE");
    private static final String TEST_KEY = Base64.getEncoder().encodeToString("secret-azure-test-key-32bytes!".getBytes(StandardCharsets.UTF_8));
    private static final DateTimeFormatter RFC_1123 = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC);

    @TempDir
    public Path tempDir;

    private HttpServer server;
    private Map<String, BlobEntry> blobs;
    private AzureBlobStorageService service;
    private String baseUrl;

    private record BlobEntry(byte[] bytes, String contentType, Instant lastModified) {}

    @BeforeEach
    public void setUp() throws IOException {
        blobs = new ConcurrentHashMap<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handleRequest);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        AzureBlobStorageProperties props = new AzureBlobStorageProperties(
                baseUrl, "testacct", TEST_KEY, "nexachat-uploads");
        service = new AzureBlobStorageService(props);
    }

    @AfterEach
    public void tearDown() {
        server.stop(0);
    }

    @Test
    public void storeReadOpenRangePrefixSuffixHeadCopyListDeleteRoundTrip() throws Exception {
        StorageService.StoredFile stored = service.store("attachments", "photo.png", "image/png", PNG);
        assertThat(stored.storageKey()).startsWith("attachments/").endsWith(".png");
        assertThat(stored.mimeType()).isEqualTo("image/png");
        assertThat(stored.sizeBytes()).isEqualTo(PNG.length);
        assertThat(service.resolveUrl(stored.storageKey())).isEqualTo("/api/v1/files/" + stored.storageKey());

        assertThat(service.exists(stored.storageKey())).isTrue();
        assertThat(service.exists("attachments/missing.png")).isFalse();
        assertThat(service.read(stored.storageKey())).isEqualTo(PNG);

        StorageService.ObjectMetadata meta = service.headObject(stored.storageKey());
        assertThat(meta.contentLength()).isEqualTo(PNG.length);
        assertThat(meta.contentType()).isEqualTo("image/png");

        try (StorageService.StreamHandle full = service.open(stored.storageKey())) {
            assertThat(full.sizeBytes()).isEqualTo(PNG.length);
            assertThat(full.content().readAllBytes()).isEqualTo(PNG);
        }

        StorageService.PrefixRead prefix = service.readPrefix(stored.storageKey(), 8);
        assertThat(prefix.sizeBytes()).isEqualTo(PNG.length);
        assertThat(prefix.bytes()).isEqualTo(java.util.Arrays.copyOf(PNG, 8));

        byte[] suffix = service.readSuffix(stored.storageKey(), PNG.length, 6);
        assertThat(suffix).isEqualTo(java.util.Arrays.copyOfRange(PNG, PNG.length - 6, PNG.length));

        try (StorageService.StreamHandle slice = service.openRange(stored.storageKey(), 4, 8)) {
            assertThat(slice.sizeBytes()).isEqualTo(PNG.length);
            assertThat(slice.content().readAllBytes()).isEqualTo(java.util.Arrays.copyOfRange(PNG, 4, 12));
        }

        StorageService.StoredFile copied = service.copyStoredObject(stored.storageKey(), "forwarded", "image/png");
        assertThat(copied.storageKey()).startsWith("forwarded/");
        assertThat(service.read(copied.storageKey())).isEqualTo(PNG);

        List<StorageService.StoredFileInfo> listed = service.list("attachments");
        assertThat(listed).extracting(StorageService.StoredFileInfo::storageKey).containsExactly(stored.storageKey());

        service.deleteIfExists(stored.storageKey());
        service.deleteIfExists(stored.storageKey());
        assertThat(service.exists(stored.storageKey())).isFalse();
    }

    @Test
    public void storeStillImageStreamsAndRejectsInvalidKeysOrEmptyPrefixEdgeCases() throws Exception {
        Path img = Files.write(tempDir.resolve("still.tmp"), PNG);
        StorageService.StoredFile stored = service.storeStillImage("feed", img);
        assertThat(stored.storageKey()).startsWith("feed/").endsWith(".png");
        assertThat(service.read(stored.storageKey())).isEqualTo(PNG);

        blobs.put("attachments/empty.bin", new BlobEntry(new byte[0], "application/octet-stream", Instant.now()));
        StorageService.PrefixRead emptyPrefix = service.readPrefix("attachments/empty.bin", 16);
        assertThat(emptyPrefix.sizeBytes()).isZero();
        assertThat(emptyPrefix.bytes()).isEmpty();

        assertThatThrownBy(() -> service.open("../escape.png"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getCode())
                .isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        assertThatThrownBy(() -> service.open("attachments/missing.png"))
                .isInstanceOf(ApiException.class)
                .extracting(ex -> ((ApiException) ex).getCode())
                .isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
    }

    @Test
    public void listPaginatesWithNextMarkerAndOrdersOldestFirst() {
        Instant t1 = Instant.parse("2026-12-10T10:00:00Z");
        Instant t2 = Instant.parse("2026-12-10T10:01:00Z");
        Instant t3 = Instant.parse("2026-12-10T10:02:00Z");
        blobs.put("avatars/z.png", new BlobEntry(PNG, "image/png", t2));
        blobs.put("avatars/a.png", new BlobEntry(PNG, "image/png", t1));
        blobs.put("avatars/nested/skip.png", new BlobEntry(PNG, "image/png", t3));
        blobs.put("avatars/m.png", new BlobEntry(PNG, "image/png", t2));

        List<StorageService.StoredFileInfo> listed = service.list("avatars");
        assertThat(listed).extracting(StorageService.StoredFileInfo::storageKey)
                .containsExactly("avatars/a.png", "avatars/m.png", "avatars/z.png");
    }

    @Test
    public void presignedPutGeneratesValidBlobSasAndPropertiesRedactsSecret() {
        assertThat(service.supportsDirectPresignedPut()).isTrue();
        StorageService.PresignedPutUrl put =
                service.createPresignedPutUrl("videos", "video/mp4", 4096, Duration.ofMinutes(10));
        assertThat(put.storageKey()).startsWith("videos/").endsWith(".mp4");
        assertThat(put.method()).isEqualTo("PUT");
        assertThat(put.uploadUrl()).startsWith(baseUrl + "/nexachat-uploads/" + put.storageKey() + "?");
        assertThat(put.uploadUrl()).contains("sv=" + AzureBlobStorageService.API_VERSION)
                .contains("&sr=b&sp=cw")
                .contains("&sig=");
        assertThat(put.requiredHeaders())
                .containsEntry("x-ms-blob-type", "BlockBlob")
                .containsEntry("Content-Type", "video/mp4");

        // Finalization copies the verified bytes to an exact server-owned key:
        // no presigned SAS ever targets that destination, so overwriting the
        // original upload key cannot change the served object.
        blobs.put("feed/source.png", new BlobEntry(PNG, "image/png", Instant.now()));
        StorageService.StoredFile copied =
                service.copyStoredObjectTo("feed/source.png", "feed/server-owned.png", "image/png");
        assertThat(copied.storageKey()).isEqualTo("feed/server-owned.png");
        assertThat(service.read("feed/server-owned.png")).isEqualTo(PNG);

        AzureBlobStorageProperties props = new AzureBlobStorageProperties(null, "testacct", TEST_KEY, "nexachat-uploads");
        assertThat(props.resolvedEndpoint()).isEqualTo("https://testacct.blob.core.windows.net");
        assertThat(props.toString()).doesNotContain(TEST_KEY).contains("[REDACTED]");
    }

    private void handleRequest(HttpExchange exchange) throws IOException {
        try {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            assertThat(auth).startsWith("SharedKey testacct:");
            URI uri = exchange.getRequestURI();
            String path = uri.getPath();
            String prefix = "/nexachat-uploads";
            if (!path.startsWith(prefix)) {
                send(exchange, 404, Map.of(), new byte[0]);
                return;
            }
            String rest = path.substring(prefix.length());
            if (rest.startsWith("/")) {
                rest = rest.substring(1);
            }
            String method = exchange.getRequestMethod();
            if ("GET".equals(method) && rest.isEmpty() && uri.getRawQuery() != null) {
                handleList(exchange, uri.getRawQuery());
                return;
            }
            if ("PUT".equals(method)) {
                String copySource = exchange.getRequestHeaders().getFirst("x-ms-copy-source");
                if (copySource != null) {
                    String srcKey = copySource.substring(copySource.indexOf(prefix + "/") + prefix.length() + 1);
                    BlobEntry src = blobs.get(srcKey);
                    if (src == null) {
                        send(exchange, 404, Map.of(), new byte[0]);
                        return;
                    }
                    blobs.put(rest, new BlobEntry(src.bytes(), src.contentType(), Instant.now()));
                    send(exchange, 202, Map.of("x-ms-copy-status", "success"), new byte[0]);
                    return;
                }
                byte[] body = exchange.getRequestBody().readAllBytes();
                String ct = exchange.getRequestHeaders().getFirst("Content-Type");
                blobs.put(rest, new BlobEntry(body, ct == null ? "application/octet-stream" : ct, Instant.now()));
                send(exchange, 201, Map.of(), new byte[0]);
                return;
            }
            BlobEntry entry = blobs.get(rest);
            if ("DELETE".equals(method)) {
                if (blobs.remove(rest) == null) {
                    send(exchange, 404, Map.of(), new byte[0]);
                } else {
                    send(exchange, 202, Map.of(), new byte[0]);
                }
                return;
            }
            if (entry == null) {
                send(exchange, 404, Map.of(), new byte[0]);
                return;
            }
            if ("HEAD".equals(method)) {
                sendHeadersOnly(exchange, 200, Map.of(
                        "Content-Type", entry.contentType(),
                        "Content-Length", Long.toString(entry.bytes().length),
                        "x-ms-copy-status", "success"));
                return;
            }
            if ("GET".equals(method)) {
                String range = exchange.getRequestHeaders().getFirst("x-ms-range");
                if (range != null && range.startsWith("bytes=")) {
                    byte[] data = entry.bytes();
                    if (data.length == 0) {
                        send(exchange, 416, Map.of(), new byte[0]);
                        return;
                    }
                    String[] parts = range.substring("bytes=".length()).split("-");
                    int start = Integer.parseInt(parts[0]);
                    int end = Math.min(Integer.parseInt(parts[1]), data.length - 1);
                    byte[] slice = java.util.Arrays.copyOfRange(data, start, end + 1);
                    send(exchange, 206, Map.of(
                            "Content-Type", entry.contentType(),
                            "Content-Range", "bytes " + start + "-" + end + "/" + data.length), slice);
                    return;
                }
                send(exchange, 200, Map.of("Content-Type", entry.contentType()), entry.bytes());
                return;
            }
            send(exchange, 405, Map.of(), new byte[0]);
        } catch (Throwable failure) {
            send(exchange, 500, Map.of(), new byte[0]);
        }
    }

    private void handleList(HttpExchange exchange, String rawQuery) throws IOException {
        Map<String, String> params = new TreeMap<>();
        for (String pair : rawQuery.split("&")) {
            String[] kv = pair.split("=", 2);
            params.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
                    kv.length > 1 ? URLDecoder.decode(kv[1], StandardCharsets.UTF_8) : "");
        }
        String prefix = params.getOrDefault("prefix", "");
        String marker = params.get("marker");
        List<String> matching = blobs.keySet().stream()
                .filter(k -> k.startsWith(prefix) && !k.substring(prefix.length()).contains("/"))
                .sorted()
                .toList();
        int startIdx = 0;
        if (marker != null && !marker.isBlank()) {
            startIdx = Math.min(matching.size(), Integer.parseInt(marker));
        }
        int endIdx = Math.min(matching.size(), startIdx + 2);
        String nextMarker = endIdx < matching.size() ? Integer.toString(endIdx) : "";
        StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"utf-8\"?><EnumerationResults><Blobs>");
        for (int i = startIdx; i < endIdx; i++) {
            String k = matching.get(i);
            BlobEntry e = blobs.get(k);
            xml.append("<Blob><Name>").append(k).append("</Name><Properties><Last-Modified>")
                    .append(RFC_1123.format(e.lastModified()))
                    .append("</Last-Modified></Properties></Blob>");
        }
        xml.append("</Blobs>");
        if (!nextMarker.isEmpty()) {
            xml.append("<NextMarker>").append(nextMarker).append("</NextMarker>");
        }
        xml.append("</EnumerationResults>");
        send(exchange, 200, Map.of("Content-Type", "application/xml"), xml.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void send(HttpExchange exchange, int status, Map<String, String> headers, byte[] body) throws IOException {
        headers.forEach((k, v) -> exchange.getResponseHeaders().set(k, v));
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }

    private static void sendHeadersOnly(HttpExchange exchange, int status, Map<String, String> headers) throws IOException {
        headers.forEach((k, v) -> exchange.getResponseHeaders().set(k, v));
        exchange.sendResponseHeaders(status, -1);
        exchange.close();
    }

    private static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
