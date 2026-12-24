package com.nexachat.attachment.service;

import com.nexachat.common.util.MagicBytes;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import com.nexachat.attachment.config.AzureBlobStorageProperties;
import com.nexachat.attachment.support.StorageContentPolicy;
/**
 * Private Azure Blob Storage backend over the Azure Blob REST API ({@value #API_VERSION}).
 * Zero external Azure SDK dependencies; supports both SharedKey operations and
 * direct-to-blob BlockBlob Service SAS PUT URLs.
 */
@Service
@EnableConfigurationProperties(AzureBlobStorageProperties.class)
@ConditionalOnProperty(prefix = "nexachat.storage", name = "provider", havingValue = "azure")
public class AzureBlobStorageService implements StorageService {

    public static final String API_VERSION = "2023-11-03";
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
    private static final DateTimeFormatter RFC_1123 = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter SAS_ISO =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private final AzureBlobStorageProperties properties;
    private final HttpClient httpClient;
    private final byte[] decodedAccountKey;
    private final String endpoint;
    private final String basePath;

    @Autowired
    public AzureBlobStorageService(AzureBlobStorageProperties properties) {
        this(properties, HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
    }

    public AzureBlobStorageService(AzureBlobStorageProperties properties, HttpClient httpClient) {
        this.properties = properties;
        this.httpClient = httpClient;
        this.endpoint = properties.resolvedEndpoint();
        String parsedPath = URI.create(this.endpoint).getRawPath();
        this.basePath = (parsedPath == null || "/".equals(parsedPath)) ? "" : parsedPath;
        try {
            this.decodedAccountKey = Base64.getDecoder().decode(properties.accountKey());
        } catch (IllegalArgumentException badKey) {
            throw new IllegalStateException("NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY must be valid Base64", badKey);
        }
        if (this.decodedAccountKey.length == 0) {
            throw new IllegalStateException("NEXACHAT_STORAGE_AZURE_ACCOUNT_KEY must not be empty");
        }
    }

    @Override
    public StoredFile store(String subdir, String originalFilename, String contentTypeDeclared, byte[] bytes) {
        if (bytes == null) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        if (bytes.length > MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        String mimeType = StorageContentPolicy.sniffMime(contentTypeDeclared, bytes);
        if (mimeType == null) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        String key = StorageContentPolicy.newStorageKey(subdir, mimeType);
        putBlockBlob(key, mimeType, bytes.length, HttpRequest.BodyPublishers.ofByteArray(bytes));
        return new StoredFile(key, bytes.length, mimeType);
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
        try {
            putBlockBlob(key, mimeType, sizeBytes, HttpRequest.BodyPublishers.ofFile(source));
            return new StoredFile(key, sizeBytes, mimeType);
        } catch (IOException failure) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to store file");
        }
    }

    private void putBlockBlob(String key, String mimeType, long contentLength, HttpRequest.BodyPublisher body) {
        TreeMap<String, String> xms = new TreeMap<>();
        xms.put("x-ms-blob-type", "BlockBlob");
        xms.put("x-ms-date", RFC_1123.format(Instant.now()));
        xms.put("x-ms-version", API_VERSION);
        HttpResponse<byte[]> response = sendSigned(
                "PUT", key, Map.of(), xms, contentLength, mimeType, body,
                HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to store file");
        }
    }

    @Override
    public byte[] read(String storageKey) {
        try (StreamHandle handle = open(storageKey)) {
            return handle.content().readAllBytes();
        } catch (IOException failure) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
    }

    @Override
    public StreamHandle open(String storageKey) {
        String key = requireSafeKey(storageKey);
        TreeMap<String, String> xms = defaultXmsHeaders();
        HttpResponse<InputStream> response = sendSigned(
                "GET", key, Map.of(), xms, 0L, "", HttpRequest.BodyPublishers.noBody(),
                HttpResponse.BodyHandlers.ofInputStream());
        if (response.statusCode() == 404) {
            closeQuietly(response.body());
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            closeQuietly(response.body());
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
        long length = response.headers().firstValueAsLong("Content-Length").orElse(0L);
        return new StreamHandle(response.body(), length);
    }

    @Override
    public PrefixRead readPrefix(String storageKey, int maxBytes) {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        String key = requireSafeKey(storageKey);
        TreeMap<String, String> xms = defaultXmsHeaders();
        xms.put("x-ms-range", "bytes=0-" + (maxBytes - 1L));
        HttpResponse<byte[]> response = sendSigned(
                "GET", key, Map.of(), xms, 0L, "", HttpRequest.BodyPublishers.noBody(),
                HttpResponse.BodyHandlers.ofByteArray());
        int status = response.statusCode();
        if (status == 404) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        if (status == 416) {
            ObjectMetadata meta = headObject(key);
            if (meta.contentLength() == 0L) {
                return new PrefixRead(new byte[0], 0L);
            }
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
        if (status < 200 || status >= 300) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
        long total = totalSizeFromHeaders(key, status, response);
        byte[] body = response.body() == null ? new byte[0] : response.body();
        if (body.length > maxBytes) {
            body = java.util.Arrays.copyOf(body, maxBytes);
        }
        return new PrefixRead(body, total);
    }

    @Override
    public byte[] readSuffix(String storageKey, long sizeBytes, int maxBytes) {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("maxBytes must be positive");
        }
        String key = requireSafeKey(storageKey);
        if (sizeBytes < 0) {
            throw new IllegalArgumentException("sizeBytes must not be negative");
        }
        if (sizeBytes == 0) {
            return new byte[0];
        }
        int suffixLength = (int) Math.min(sizeBytes, maxBytes);
        long start = sizeBytes - suffixLength;
        long end = sizeBytes - 1L;
        TreeMap<String, String> xms = defaultXmsHeaders();
        xms.put("x-ms-range", "bytes=" + start + "-" + end);
        HttpResponse<byte[]> response = sendSigned(
                "GET", key, Map.of(), xms, 0L, "", HttpRequest.BodyPublishers.noBody(),
                HttpResponse.BodyHandlers.ofByteArray());
        int status = response.statusCode();
        if (status == 404) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        if (status != 206) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Object store ignored the range request");
        }
        long[] range = parseContentRange(response.headers().firstValue("Content-Range").orElse(null));
        if (range == null || range[0] != start || range[1] != end) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Object store ignored the range request");
        }
        if (range[2] != sizeBytes) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Stored file changed while serving");
        }
        byte[] suffix = response.body() == null ? new byte[0] : response.body();
        if (suffix.length != suffixLength) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
        return suffix;
    }

    @Override
    public StreamHandle openRange(String storageKey, long start, long length) {
        if (start < 0 || length <= 0 || start > Long.MAX_VALUE - length) {
            throw new IllegalArgumentException("Invalid byte range");
        }
        String key = requireSafeKey(storageKey);
        long end = start + length - 1L;
        TreeMap<String, String> xms = defaultXmsHeaders();
        xms.put("x-ms-range", "bytes=" + start + "-" + end);
        HttpResponse<InputStream> response = sendSigned(
                "GET", key, Map.of(), xms, 0L, "", HttpRequest.BodyPublishers.noBody(),
                HttpResponse.BodyHandlers.ofInputStream());
        int status = response.statusCode();
        if (status == 404) {
            closeQuietly(response.body());
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        if (status < 200 || status >= 300) {
            closeQuietly(response.body());
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to read stored file");
        }
        try {
            long total = totalSizeFromHeaders(key, status, response);
            if (total < start + length) {
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Stored file changed while serving");
            }
            long[] contentRange = parseContentRange(response.headers().firstValue("Content-Range").orElse(null));
            if (contentRange != null) {
                if (contentRange[0] != start || contentRange[1] != end) {
                    throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Stored file changed while serving");
                }
            } else if (start > 0) {
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Object store ignored the range request");
            }
            return new StreamHandle(new ExactLengthInputStream(response.body(), length), total);
        } catch (RuntimeException failure) {
            closeQuietly(response.body());
            throw failure;
        }
    }

    @Override
    public boolean exists(String storageKey) {
        String key = requireSafeKey(storageKey);
        HttpResponse<Void> response = sendSigned(
                "HEAD", key, Map.of(), defaultXmsHeaders(), 0L, "", HttpRequest.BodyPublishers.noBody(),
                HttpResponse.BodyHandlers.discarding());
        int status = response.statusCode();
        if (status == 404) {
            return false;
        }
        if (status >= 200 && status < 300) {
            return true;
        }
        throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to check stored file");
    }

    @Override
    public ObjectMetadata headObject(String storageKey) {
        String key = requireSafeKey(storageKey);
        HttpResponse<Void> response = sendSigned(
                "HEAD", key, Map.of(), defaultXmsHeaders(), 0L, "", HttpRequest.BodyPublishers.noBody(),
                HttpResponse.BodyHandlers.discarding());
        int status = response.statusCode();
        if (status == 404) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        if (status < 200 || status >= 300) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to check stored file");
        }
        long length = response.headers().firstValueAsLong("Content-Length").orElse(0L);
        String contentType = response.headers().firstValue("Content-Type").orElse(null);
        return new ObjectMetadata(length, contentType);
    }

    @Override
    public StoredFile copyStoredObject(String sourceStorageKey, String subdir, String expectedMimeType) {
        String mime = expectedMimeType != null && MagicBytes.ALLOWED_MIMES.contains(expectedMimeType)
                ? expectedMimeType
                : "application/octet-stream";
        return copyStoredObjectTo(sourceStorageKey,
                StorageContentPolicy.newStorageKey(subdir, mime), expectedMimeType);
    }

    @Override
    public StoredFile copyStoredObjectTo(String sourceStorageKey, String destinationStorageKey,
                                         String expectedMimeType) {
        String sourceKey = requireSafeKey(sourceStorageKey);
        String destKey = requireSafeKey(destinationStorageKey);
        String mime = expectedMimeType != null && MagicBytes.ALLOWED_MIMES.contains(expectedMimeType)
                ? expectedMimeType
                : "application/octet-stream";
        ObjectMetadata meta = headObject(sourceKey);
        if (meta.contentLength() > MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        TreeMap<String, String> xms = defaultXmsHeaders();
        xms.put("x-ms-copy-source", endpoint + "/" + properties.container() + "/" + sourceKey);
        HttpResponse<Void> response = sendSigned(
                "PUT", destKey, Map.of(), xms, 0L, "", HttpRequest.BodyPublishers.noBody(),
                HttpResponse.BodyHandlers.discarding());
        int status = response.statusCode();
        if (status == 404) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        if (status < 200 || status >= 300) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to copy stored file");
        }
        String copyStatus = response.headers().firstValue("x-ms-copy-status").orElse("success");
        if ("pending".equalsIgnoreCase(copyStatus)) {
            awaitCopyCompletion(destKey);
        } else if (!"success".equalsIgnoreCase(copyStatus)) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to copy stored file");
        }
        return new StoredFile(destKey, meta.contentLength(), mime);
    }

    private void awaitCopyCompletion(String destKey) {
        for (int attempt = 0; attempt < 25; attempt++) {
            HttpResponse<Void> head = sendSigned(
                    "HEAD", destKey, Map.of(), defaultXmsHeaders(), 0L, "", HttpRequest.BodyPublishers.noBody(),
                    HttpResponse.BodyHandlers.discarding());
            String copyStatus = head.headers().firstValue("x-ms-copy-status").orElse("");
            if ("success".equalsIgnoreCase(copyStatus)) {
                return;
            }
            if ("failed".equalsIgnoreCase(copyStatus) || "aborted".equalsIgnoreCase(copyStatus)) {
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to copy stored file");
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Interrupted while copying stored file");
            }
        }
        throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Timed out waiting for blob copy");
    }

    @Override
    public void deleteIfExists(String storageKey) {
        String key = requireSafeKey(storageKey);
        HttpResponse<Void> response = sendSigned(
                "DELETE", key, Map.of(), defaultXmsHeaders(), 0L, "", HttpRequest.BodyPublishers.noBody(),
                HttpResponse.BodyHandlers.discarding());
        int status = response.statusCode();
        if (status != 404 && (status < 200 || status >= 300)) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to delete stored file");
        }
    }

    @Override
    public List<StoredFileInfo> list(String subdir) {
        String prefix = StorageContentPolicy.safeSubdir(subdir) + "/";
        List<StoredFileInfo> files = new ArrayList<>();
        String marker = null;
        while (true) {
            TreeMap<String, String> query = new TreeMap<>();
            query.put("comp", "list");
            query.put("delimiter", "/");
            query.put("prefix", prefix);
            query.put("restype", "container");
            if (marker != null && !marker.isBlank()) {
                query.put("marker", marker);
            }
            HttpResponse<byte[]> response = sendSigned(
                    "GET", "", query, defaultXmsHeaders(), 0L, "", HttpRequest.BodyPublishers.noBody(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() == 404) {
                return List.of();
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to list stored files");
            }
            String nextMarker = parseListResponse(response.body(), prefix, files);
            if (nextMarker == null || nextMarker.isBlank()) {
                break;
            }
            if (nextMarker.equals(marker)) {
                throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to list stored files");
            }
            marker = nextMarker;
        }
        files.sort(Comparator.comparing(StoredFileInfo::lastModified)
                .thenComparing(StoredFileInfo::storageKey));
        return List.copyOf(files);
    }

    @Override
    public String resolveUrl(String storageKey) {
        return "/api/v1/files/" + storageKey;
    }

    @Override
    public boolean supportsDirectPresignedPut() {
        return true;
    }

    @Override
    public PresignedPutUrl createPresignedPutUrl(String subdir, String mimeType, long contentLength, Duration ttl) {
        if (!StorageContentPolicy.isPresignMimeAllowed(mimeType)) {
            throw ApiException.of(ApiErrorCode.MIME_NOT_ALLOWED);
        }
        if (contentLength <= 0 || contentLength > MAX_FILE_SIZE_BYTES) {
            throw ApiException.of(ApiErrorCode.FILE_TOO_LARGE);
        }
        Duration effectiveTtl = (ttl == null || ttl.isNegative() || ttl.isZero())
                ? Duration.ofMinutes(5)
                : ttl;
        Instant now = Instant.now();
        Instant expiresAt = now.plus(effectiveTtl);
        String st = SAS_ISO.format(now.minusSeconds(120));
        String se = SAS_ISO.format(expiresAt);
        String spr = endpoint.startsWith("http://") ? "https,http" : "https";
        String key = StorageContentPolicy.newStorageKey(subdir, mimeType);
        String canonicalizedResource = "/blob/" + properties.accountName() + "/" + properties.container() + "/" + key;

        // Azure Blob Service SAS StringToSign (version 2020-12-06+, sv=2023-11-03): 16 newline-delimited fields.
        String stringToSign = String.join("\n",
                "cw",
                st,
                se,
                canonicalizedResource,
                "",
                "",
                spr,
                API_VERSION,
                "b",
                "",
                "",
                "",
                "",
                "",
                "",
                ""
        );
        String sig = hmacSha256Base64(stringToSign);

        String sasQuery = "sv=" + urlEncode(API_VERSION)
                + "&st=" + urlEncode(st)
                + "&se=" + urlEncode(se)
                + "&sr=b"
                + "&sp=cw"
                + "&spr=" + urlEncode(spr)
                + "&sig=" + urlEncode(sig);
        String uploadUrl = endpoint + "/" + properties.container() + "/" + key + "?" + sasQuery;

        return new PresignedPutUrl(
                key,
                uploadUrl,
                "PUT",
                Map.of(
                        "x-ms-blob-type", "BlockBlob",
                        "Content-Type", mimeType),
                expiresAt);
    }

    private TreeMap<String, String> defaultXmsHeaders() {
        TreeMap<String, String> xms = new TreeMap<>();
        xms.put("x-ms-date", RFC_1123.format(Instant.now()));
        xms.put("x-ms-version", API_VERSION);
        return xms;
    }

    private <T> HttpResponse<T> sendSigned(
            String method,
            String key,
            Map<String, String> query,
            TreeMap<String, String> xmsHeaders,
            long contentLength,
            String contentType,
            HttpRequest.BodyPublisher body,
            HttpResponse.BodyHandler<T> handler) {
        StringBuilder uriBuilder = new StringBuilder(endpoint)
                .append('/')
                .append(properties.container());
        if (key != null && !key.isEmpty()) {
            uriBuilder.append('/').append(key);
        }
        if (!query.isEmpty()) {
            uriBuilder.append('?');
            boolean first = true;
            for (Map.Entry<String, String> entry : new TreeMap<>(query).entrySet()) {
                if (!first) {
                    uriBuilder.append('&');
                }
                first = false;
                uriBuilder.append(urlEncode(entry.getKey())).append('=').append(urlEncode(entry.getValue()));
            }
        }

        String authorization = buildSharedKeyAuthorization(method, key, query, xmsHeaders, contentLength, contentType);
        HttpRequest.Builder request = HttpRequest.newBuilder()
                .uri(URI.create(uriBuilder.toString()))
                .timeout(REQUEST_TIMEOUT)
                .method(method, body);
        if (contentType != null && !contentType.isEmpty()) {
            request.header("Content-Type", contentType);
        }
        for (Map.Entry<String, String> entry : xmsHeaders.entrySet()) {
            request.header(entry.getKey(), entry.getValue());
        }
        request.header("Authorization", authorization);

        try {
            return httpClient.send(request.build(), handler);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Storage request interrupted");
        } catch (IOException failure) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Storage request failed");
        }
    }

    public String buildSharedKeyAuthorization(
            String method,
            String key,
            Map<String, String> query,
            TreeMap<String, String> xmsHeaders,
            long contentLength,
            String contentType) {
        StringBuilder canonicalHeaders = new StringBuilder();
        for (Map.Entry<String, String> entry : xmsHeaders.entrySet()) {
            String name = entry.getKey().toLowerCase(Locale.ROOT).trim();
            String value = entry.getValue().trim().replace('\n', ' ').replace('\r', ' ');
            canonicalHeaders.append(name).append(':').append(value).append('\n');
        }

        StringBuilder canonicalResource = new StringBuilder()
                .append('/')
                .append(properties.accountName())
                .append(basePath)
                .append('/')
                .append(properties.container());
        if (key != null && !key.isEmpty()) {
            canonicalResource.append('/').append(key);
        }
        if (!query.isEmpty()) {
            TreeMap<String, String> sortedQuery = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            sortedQuery.putAll(query);
            for (Map.Entry<String, String> entry : sortedQuery.entrySet()) {
                canonicalResource.append('\n')
                        .append(entry.getKey().toLowerCase(Locale.ROOT))
                        .append(':')
                        .append(entry.getValue());
            }
        }

        String lengthHeader = contentLength > 0 ? Long.toString(contentLength) : "";
        String typeHeader = contentType == null ? "" : contentType;
        String stringToSign = String.join("\n",
                method,
                "",
                "",
                lengthHeader,
                "",
                typeHeader,
                "",
                "",
                "",
                "",
                "",
                "",
                canonicalHeaders.toString() + canonicalResource);
        return "SharedKey " + properties.accountName() + ":" + hmacSha256Base64(stringToSign);
    }

    private String hmacSha256Base64(String stringToSign) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(decodedAccountKey, "HmacSHA256"));
            byte[] signature = mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature);
        } catch (NoSuchAlgorithmException | InvalidKeyException failure) {
            throw new IllegalStateException("Failed to sign Azure Blob request", failure);
        }
    }

    private long totalSizeFromHeaders(String key, int status, HttpResponse<?> response) {
        long[] range = parseContentRange(response.headers().firstValue("Content-Range").orElse(null));
        if (range != null) {
            return range[2];
        }
        if (status == 200) {
            var contentLength = response.headers().firstValueAsLong("Content-Length");
            if (contentLength.isPresent()) {
                return contentLength.getAsLong();
            }
        }
        return headObject(key).contentLength();
    }

    private static String parseListResponse(byte[] xmlBytes, String prefix, List<StoredFileInfo> out) {
        if (xmlBytes == null || xmlBytes.length == 0) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);

            Document doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xmlBytes));
            NodeList blobs = doc.getElementsByTagName("Blob");
            for (int i = 0; i < blobs.getLength(); i++) {
                if (!(blobs.item(i) instanceof Element blob)) {
                    continue;
                }
                String name = directChildText(blob, "Name");
                if (name == null || !name.startsWith(prefix)) {
                    continue;
                }
                String childName = name.substring(prefix.length());
                if (childName.isEmpty() || childName.contains("/")) {
                    continue;
                }
                Element props = directChildElement(blob, "Properties");
                String lastModifiedRaw = props == null ? null : directChildText(props, "Last-Modified");
                if (lastModifiedRaw == null || lastModifiedRaw.isBlank()) {
                    continue;
                }
                Instant lastModified = RFC_1123.parse(lastModifiedRaw.trim(), Instant::from);
                out.add(new StoredFileInfo(name, lastModified));
            }
            return directChildText(doc.getDocumentElement(), "NextMarker");
        } catch (Exception failure) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Failed to list stored files");
        }
    }

    private static Element directChildElement(Element parent, String tagName) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node child = children.item(i);
            if (child instanceof Element el && tagName.equals(el.getTagName())) {
                return el;
            }
        }
        return null;
    }

    private static String directChildText(Element parent, String tagName) {
        Element el = directChildElement(parent, tagName);
        return el == null ? null : el.getTextContent();
    }

    private static String requireSafeKey(String storageKey) {
        if (!StorageContentPolicy.isCanonicalStorageKey(storageKey)) {
            throw ApiException.of(ApiErrorCode.FILE_NOT_FOUND);
        }
        return storageKey;
    }

    private static long[] parseContentRange(String contentRange) {
        if (contentRange == null || !contentRange.startsWith("bytes ")) {
            return null;
        }
        int dash = contentRange.indexOf('-');
        int slash = contentRange.indexOf('/');
        if (dash < 0 || slash < 0 || slash < dash) {
            return null;
        }
        try {
            long start = Long.parseLong(contentRange.substring("bytes ".length(), dash).trim());
            long end = Long.parseLong(contentRange.substring(dash + 1, slash).trim());
            long total = Long.parseLong(contentRange.substring(slash + 1).trim());
            return new long[] {start, end, total};
        } catch (NumberFormatException failure) {
            return null;
        }
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void closeQuietly(InputStream content) {
        if (content == null) {
            return;
        }
        try {
            content.close();
        } catch (IOException ignored) {
            // Best-effort abort on error path.
        }
    }

    /** Caps a range response at the exact requested length. */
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
