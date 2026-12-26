package com.nexachat.attachment.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.message.dto.AttachmentServingRow;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.repository.MessageAttachmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.exception.RangeNotSatisfiableException;
import com.nexachat.attachment.service.AttachmentService;
import com.nexachat.attachment.service.StorageService;
/**
 * Controller-level coverage of {@link FileController}: the raw
 * {@code /api/v1/files/**} door must reject hostile keys in
 * {@code extractKey} BEFORE any authZ lookup or storage read, and the
 * attachment member-check must run before bytes leave storage.
 *
 * <p>The download path is also asserted to be range-aware and streaming:
 * the response body is written through the real
 * {@link ResourceHttpMessageConverter} into a capture response, and the
 * resulting bytes and headers are checked for 200/206/416 semantics. A range
 * request must reach storage only through a bounded leading read and one
 * exact slice, never a full-object open. Whole-object GETs are asserted to
 * resolve the Content-Type from the persisted attachment metadata (key
 * extension and octet-stream as fallbacks) without any sniff read, to carry
 * a strong ETag with {@code private, max-age=604800, immutable} caching for
 * attachment keys, and to answer a matching {@code If-None-Match} with
 * {@code 304} before storage is opened. Service-side rules are covered in
 * {@link AttachmentServiceTest} / {@link LocalStorageServiceTest}; the
 * end-to-end HTTP path is covered in {@link AttachmentFlowIT}.</p>
 */
@ExtendWith(MockitoExtension.class)
public class FileControllerTest {

    private static final byte[] PNG_BYTES = hex("89504E470D0A1A0A0000000D49484452");
    private static final int SNIFF_WINDOW = 64 * 1024;
    private static final String SERVER_AVATAR_KEY =
            "avatars/123e4567-e89b-12d3-a456-426614174000.png";
    private static final String SERVER_AVATAR_ETAG = "\"" + SERVER_AVATAR_KEY + "\"";

    @Mock
    private StorageService storageService;
    @Mock
    private AttachmentService attachmentService;
    @Mock
    private MessageAttachmentRepository attachmentRepository;

    private FileController fileController;

    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        fileController = new FileController(storageService, attachmentService);
        org.mockito.Mockito.lenient().when(attachmentService.assertStorageKeyReadable(anyString(), any()))
                .thenAnswer(invocation ->
                        attachmentRepository.findServingRowByStorageKey((String) invocation.getArgument(0)));
        // Default: every attachments/* key has a row (mime/size left null/0 so
        // the sniffing and extension-fallback paths stay exercised). Tests that
        // need a row-less key stub findServingRowByStorageKey explicitly afterwards.
        AttachmentServingRow defaultRow = defaultAttachment();
        org.mockito.Mockito.lenient()
                .when(attachmentRepository.findServingRowByStorageKey(org.mockito.ArgumentMatchers.argThat(
                        key -> key != null && key.startsWith("attachments/"))))
                .thenReturn(Optional.of(defaultRow));
    }

    /** Attachment metadata row with a stable identity for ETags. */
    private static AttachmentServingRow defaultAttachment() {
        return new AttachmentServingRow(UUID.randomUUID(), UUID.randomUUID(), "attachments/x.png",
                Instant.parse("2025-06-01T12:00:00Z"), null, 0L,
                null, null, null, null, false, null);
    }

    private static MockHttpServletRequest mappedTo(String pathWithinMapping) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(
                HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE, pathWithinMapping);
        return request;
    }

    private static MockHttpServletRequest mappedTo(String pathWithinMapping, String range) {
        MockHttpServletRequest request = mappedTo(pathWithinMapping);
        if (range != null) {
            request.addHeader("Range", range);
        }
        return request;
    }

    private static StorageService.StreamHandle handle(byte[] content) {
        return new StorageService.StreamHandle(
                new ByteArrayInputStream(content), content.length);
    }

    private static TrackingInputStream tracking(byte[] content) {
        return new TrackingInputStream(content);
    }

    private static StorageService.PrefixRead prefix(byte[] content) {
        return new StorageService.PrefixRead(content, content.length);
    }

    /** Strong ETag the controller derives from the immutable identity. */
    private static String etagOf(UUID id, Instant createdAt) {
        return "\"" + id + "-" + createdAt.toEpochMilli() + "\"";
    }

    /** Serving-row projection with the identity fields relevant to ETags. */
    private static AttachmentServingRow attachment(UUID id, Instant createdAt) {
        return row("attachments/x.png", id, createdAt, null);
    }

    private static AttachmentServingRow row(String key, UUID id, Instant createdAt, String mimeType) {
        return new AttachmentServingRow(id, UUID.randomUUID(), key, createdAt, mimeType, 0L,
                null, null, null, null, false, null);
    }

    /** Writes the response body through the real converter and returns the capture. */
    private static MockHttpServletResponse drain(ResponseEntity<?> response) throws IOException {
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        servletResponse.setStatus(response.getStatusCode().value());
        response.getHeaders().forEach((name, values) ->
                values.forEach(value -> servletResponse.addHeader(name, value)));
        new ResourceHttpMessageConverter().write(
                (Resource) response.getBody(),
                response.getHeaders().getContentType(),
                new ServletServerHttpResponse(servletResponse));
        return servletResponse;
    }

    // ------------------------------------------------------------ authN

    @Test
    public void serve_unauthenticatedPrincipal_throwsUnauthorized() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(mappedTo("/api/v1/files/avatars/x.png"), null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.UNAUTHORIZED);
        assertThat(ex.getHttpStatus()).isEqualTo(401);
        // Identity is checked before the key is even extracted.
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), anyInt());
    }

    // --------------------------------------------------------- traversal

    @Test
    public void serve_dotDotKey_throwsFileNotFoundBeforeStorage() {
        for (String hostile : new String[] {
                "/api/v1/files/../secret.png",
                "/api/v1/files/attachments/../../escape.png"}) {
            ApiException ex = catchThrowableOfType(ApiException.class, () ->
                    fileController.serve(mappedTo(hostile), new JwtPrincipal(userId)));
            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        }
        // Rejected in extractKey — authZ and storage are never reached.
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), anyInt());
    }

    @Test
    public void serve_backslashKey_throwsFileNotFoundBeforeStorage() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(
                        mappedTo("/api/v1/files/dir\\..\\secret.png"), new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), anyInt());
    }

    @Test
    public void serve_blankOrWrongPrefixKey_throwsFileNotFound() {
        JwtPrincipal principal = new JwtPrincipal(userId);
        for (String bad : new String[] {"/api/v1/files/", "/api/v1/other/x.png"}) {
            ApiException ex = catchThrowableOfType(ApiException.class,
                    () -> fileController.serve(mappedTo(bad), principal));
            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        }
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), anyInt());
    }

    // ------------------------------------------------------ authZ ordering

    @Test
    public void serve_attachmentKey_memberCheckPropagatesAndSkipsRead() {
        MockHttpServletRequest request = mappedTo("/api/v1/files/attachments/x.png");
        org.mockito.Mockito.doThrow(ApiException.of(ApiErrorCode.NOT_MEMBER))
                .when(attachmentService)
                .assertStorageKeyReadable("attachments/x.png", userId);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(request, new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        // A denied attachment key never reaches the disk read.
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), anyInt());
    }

    @Test
    public void serve_deniedAttachmentRangeReadsNoBytes() {
        MockHttpServletRequest request = mappedTo(
                "/api/v1/files/attachments/x.png", "bytes=-1");
        org.mockito.Mockito.doThrow(ApiException.of(ApiErrorCode.NOT_MEMBER))
                .when(attachmentService)
                .assertStorageKeyReadable("attachments/x.png", userId);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(request, new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);
        verify(storageService, never()).readPrefix(anyString(), anyInt());
        verify(storageService, never()).openRange(anyString(), anyLong(), anyLong());
    }

    // ------------------------------------------------------------ happy path

    @Test
    public void serve_avatarKeyWithoutAttachmentRow_extensionTypeNoEtagNoStore() throws Exception {
        MockHttpServletRequest request = mappedTo("/api/v1/files/avatars/x.png");
        when(storageService.open("avatars/x.png")).thenReturn(handle(PNG_BYTES));

        ResponseEntity<?> response = fileController.serve(request, new JwtPrincipal(userId));

        verify(attachmentService).assertStorageKeyReadable("avatars/x.png", userId);
        verify(storageService).open("avatars/x.png");
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        // No attachment row and not a server-generated avatar key: the
        // Content-Type comes from the key extension, and the file keeps the
        // non-cached policy.
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/png");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getFirst("Content-Disposition")).isEqualTo("inline");
        assertThat(response.getHeaders().getFirst("Accept-Ranges")).isEqualTo("bytes");
        assertThat(response.getHeaders().getETag()).isNull();
        assertThat(response.getHeaders().getCacheControl())
                .contains("no-store")
                .contains("private");
        assertThat(response.getHeaders().getContentLength()).isEqualTo(PNG_BYTES.length);
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
        verify(storageService, never()).readPrefix(anyString(), anyInt());
        verify(storageService, never()).readSuffix(anyString(), anyLong(), anyInt());
    }

    @Test
    public void serve_attachmentRow_persistedMimeEtagAndImmutableCacheControl() throws Exception {
        UUID id = UUID.randomUUID();
        Instant createdAt = Instant.parse("2025-06-01T12:00:00Z");
        AttachmentServingRow metadata = row("attachments/x.png", id, createdAt, "image/png");
        when(attachmentRepository.findServingRowByStorageKey("attachments/x.png"))
                .thenReturn(Optional.of(metadata));
        TrackingInputStream body = tracking(PNG_BYTES);
        when(storageService.open("attachments/x.png"))
                .thenReturn(new StorageService.StreamHandle(body, PNG_BYTES.length));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/x.png"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/png");
        assertThat(response.getHeaders().getETag()).isEqualTo(etagOf(id, createdAt));
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800")
                .contains("private")
                .contains("immutable");
        assertThat(response.getHeaders().getContentLength()).isEqualTo(PNG_BYTES.length);
        // No sniff window was requested and the serving stream was never
        // pre-read: it still holds every byte when the response is built.
        verify(storageService, never()).readPrefix(anyString(), anyInt());
        verify(storageService, never()).readSuffix(anyString(), anyLong(), anyInt());
        verify(storageService, never()).openRange(anyString(), anyLong(), anyLong());
        assertThat(body.available()).isEqualTo(PNG_BYTES.length);
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
    }

    @Test
    public void serve_matchingIfNoneMatch_returns304WithEtagNoBodyNoStorageRead() {
        UUID id = UUID.randomUUID();
        Instant createdAt = Instant.parse("2025-06-01T12:00:00Z");
        String etag = etagOf(id, createdAt);
        AttachmentServingRow metadata = attachment(id, createdAt);
        when(attachmentRepository.findServingRowByStorageKey("attachments/x.png"))
                .thenReturn(Optional.of(metadata));

        for (String headerValue : new String[] {etag, "W/" + etag, "\"other\", " + etag, "*"}) {
            MockHttpServletRequest request = mappedTo("/api/v1/files/attachments/x.png");
            request.addHeader("If-None-Match", headerValue);

            ResponseEntity<?> response = fileController.serve(request, new JwtPrincipal(userId));

            assertThat(response.getStatusCode().value())
                    .as("If-None-Match %s", headerValue).isEqualTo(304);
            assertThat(response.getHeaders().getETag())
                    .as("If-None-Match %s", headerValue).isEqualTo(etag);
            assertThat(response.getHeaders().getCacheControl())
                    .as("If-None-Match %s", headerValue)
                    .contains("max-age=604800").contains("private").contains("immutable");
            assertThat(response.getBody()).as("If-None-Match %s", headerValue).isNull();
        }
        // A revalidation hit is answered from metadata alone: storage is
        // never opened for any accepted If-None-Match form.
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), anyInt());
    }

    @Test
    public void serve_attachmentRowWithoutCreatedAt_servesIdOnlyEtagWithoutNpe() throws Exception {
        UUID id = UUID.randomUUID();
        AttachmentServingRow metadata = attachment(id, null);
        when(attachmentRepository.findServingRowByStorageKey("attachments/x.png"))
                .thenReturn(Optional.of(metadata));
        when(storageService.open("attachments/x.png"))
                .thenReturn(handle("0123456789".getBytes()));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/x.png"), new JwtPrincipal(userId));

        // Legacy rows without a creation timestamp still get a stable, strong
        // ETag derived from the immutable attachment id instead of a 500.
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"" + id + "\"");
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        drain(response);
    }

    @Test
    public void serve_serverGeneratedAvatarKey_emitsStrongEtagAndImmutablePrivateCache() throws Exception {
        when(storageService.open(SERVER_AVATAR_KEY)).thenReturn(handle(PNG_BYTES));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/" + SERVER_AVATAR_KEY), new JwtPrincipal(userId));

        // Server-generated avatar keys skip the attachment lookup (0 authZ queries).
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(storageService).open(SERVER_AVATAR_KEY);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/png");
        assertThat(response.getHeaders().getETag()).isEqualTo(SERVER_AVATAR_ETAG);
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800")
                .contains("private")
                .contains("immutable");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getFirst("Content-Disposition")).isEqualTo("inline");
        assertThat(response.getHeaders().getFirst("Accept-Ranges")).isEqualTo("bytes");
        assertThat(response.getHeaders().getContentLength()).isEqualTo(PNG_BYTES.length);
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
        verify(storageService, never()).readPrefix(anyString(), anyInt());
    }

    @Test
    public void serve_serverGeneratedAvatarKeyMatchingIfNoneMatch_returns304WithoutOpeningStorage() {
        for (String headerValue : new String[] {
                SERVER_AVATAR_ETAG, "W/" + SERVER_AVATAR_ETAG, "\"other\", " + SERVER_AVATAR_ETAG, "*"}) {
            MockHttpServletRequest request = mappedTo("/api/v1/files/" + SERVER_AVATAR_KEY);
            request.addHeader("If-None-Match", headerValue);

            ResponseEntity<?> response = fileController.serve(request, new JwtPrincipal(userId));

            assertThat(response.getStatusCode().value())
                    .as("If-None-Match %s", headerValue).isEqualTo(304);
            assertThat(response.getHeaders().getETag())
                    .as("If-None-Match %s", headerValue).isEqualTo(SERVER_AVATAR_ETAG);
            assertThat(response.getHeaders().getCacheControl())
                    .as("If-None-Match %s", headerValue)
                    .contains("max-age=604800").contains("private").contains("immutable");
            assertThat(response.getBody()).as("If-None-Match %s", headerValue).isNull();
        }
        // Revalidation is answered from the key-derived ETag alone: server-generated
        // avatar keys run no attachment lookup on any of the four requests.
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), anyInt());
    }

    @Test
    public void serve_serverGeneratedAvatarKeyNonMatchingIfNoneMatch_returnsFullBody() throws Exception {
        when(storageService.open(SERVER_AVATAR_KEY)).thenReturn(handle(PNG_BYTES));
        MockHttpServletRequest request = mappedTo("/api/v1/files/" + SERVER_AVATAR_KEY);
        request.addHeader("If-None-Match", "\"different-avatar\"");

        ResponseEntity<?> response = fileController.serve(request, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isEqualTo(SERVER_AVATAR_ETAG);
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
        verify(storageService).open(SERVER_AVATAR_KEY);
    }

    @Test
    public void serve_avatarKeysOutsideServerGeneratedPattern_stayNoStoreWithoutEtag() throws Exception {
        for (String key : new String[] {
                "avatars/legacy.png",
                "avatars/123e4567-e89b-12d3-a456-426614174000",
                "avatars/123e4567-e89b-12d3-a456-426614174000.PNG",
                "avatars/123e4567-e89b-12d3-a456-426614174000.tar.gz"}) {
            when(storageService.open(key)).thenReturn(handle(PNG_BYTES));
            MockHttpServletRequest request = mappedTo("/api/v1/files/" + key);
            request.addHeader("If-None-Match", "*");

            ResponseEntity<?> response = fileController.serve(request, new JwtPrincipal(userId));

            assertThat(response.getStatusCode().value()).as("key %s", key).isEqualTo(200);
            assertThat(response.getHeaders().getETag()).as("key %s", key).isNull();
            assertThat(response.getHeaders().getCacheControl()).as("key %s", key)
                    .contains("no-store").contains("private").doesNotContain("immutable");
            assertThat(drain(response).getContentAsByteArray())
                    .as("key %s", key).containsExactly(PNG_BYTES);
        }
    }

    @Test
    public void serve_disappearingAttachment_keepsNoStoreNoEtagAndBypasses304() throws Exception {
        UUID id = UUID.randomUUID();
        Instant createdAt = Instant.parse("2025-06-01T12:00:00Z");
        AttachmentServingRow metadata = new AttachmentServingRow(
                id, UUID.randomUUID(), "attachments/ephemeral.png", createdAt, null, 0L,
                UUID.randomUUID(), createdAt.minusSeconds(5), null, createdAt.plusSeconds(3600),
                false, UUID.randomUUID());
        when(attachmentRepository.findServingRowByStorageKey("attachments/ephemeral.png"))
                .thenReturn(Optional.of(metadata));
        when(storageService.open("attachments/ephemeral.png")).thenReturn(handle(PNG_BYTES));
        MockHttpServletRequest request = mappedTo("/api/v1/files/attachments/ephemeral.png");
        request.addHeader("If-None-Match", etagOf(id, createdAt));

        ResponseEntity<?> response = fileController.serve(request, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isNull();
        assertThat(response.getHeaders().getCacheControl())
                .contains("no-store")
                .contains("private")
                .doesNotContain("immutable");
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
        verify(storageService).open("attachments/ephemeral.png");
    }

    @Test
    public void serve_rangeWithMatchingIfNoneMatch_stillStreams206() throws Exception {
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix("0123456789".getBytes()));
        when(storageService.openRange("attachments/x.txt", 2, 4))
                .thenReturn(handle("2345".getBytes()));

        // Pin the range-path contract: byte ranges never revalidate against
        // If-None-Match, so a matching etag must not swallow the slice.
        MockHttpServletRequest rangeRequest =
                mappedTo("/api/v1/files/attachments/x.txt", "bytes=2-5");
        rangeRequest.addHeader("If-None-Match", "\"stale-or-fresh-anyway\"");
        ResponseEntity<?> response = fileController.serve(rangeRequest, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        MockHttpServletResponse servletResponse = drain(response);
        assertThat(servletResponse.getContentAsByteArray()).containsExactly("2345".getBytes());
    }

    @Test
    public void serve_nonMatchingIfNoneMatch_returnsFullBody() throws Exception {
        UUID id = UUID.randomUUID();
        Instant createdAt = Instant.parse("2025-06-01T12:00:00Z");
        AttachmentServingRow metadata = row("attachments/x.png", id, createdAt, "image/png");
        when(attachmentRepository.findServingRowByStorageKey("attachments/x.png"))
                .thenReturn(Optional.of(metadata));
        when(storageService.open("attachments/x.png")).thenReturn(handle(PNG_BYTES));
        MockHttpServletRequest request = mappedTo("/api/v1/files/attachments/x.png");
        request.addHeader("If-None-Match", "\"stale-tag\"");

        ResponseEntity<?> response = fileController.serve(request, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isEqualTo(etagOf(id, createdAt));
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
    }

    @Test
    public void serve_attachmentRowWithoutMimeType_fallsBackToKeyExtension() throws Exception {
        UUID id = UUID.randomUUID();
        Instant createdAt = Instant.parse("2025-06-01T12:00:00Z");
        AttachmentServingRow metadata = row("attachments/photo.jpg", id, createdAt, null);
        when(attachmentRepository.findServingRowByStorageKey("attachments/photo.jpg"))
                .thenReturn(Optional.of(metadata));
        when(storageService.open("attachments/photo.jpg")).thenReturn(handle(PNG_BYTES));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/photo.jpg"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/jpeg");
        assertThat(response.getHeaders().getETag()).isEqualTo(etagOf(id, createdAt));
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
    }

    @Test
    public void serve_noAttachmentRow_failsClosedInsteadOfServingRaw() {
        // B-H1: an attachments/ key with no message_attachments row must not be
        // treated as profile-public — it answers FILE_NOT_FOUND and storage is
        // never opened.
        when(attachmentRepository.findServingRowByStorageKey("attachments/blob.dat"))
                .thenReturn(Optional.empty());

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(
                        mappedTo("/api/v1/files/attachments/blob.dat"), new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), anyInt());
    }

    @Test
    public void serve_feedKeyWithoutPublicImageRow_failsClosed() {
        // No feed row (and no feed slice wired here): fail closed.
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(
                        mappedTo("/api/v1/files/feed/presigned-leak.png"), new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void serve_feedKeyWithRowButAccessRejects_failsClosed() {
        com.nexachat.feed.support.FeedImageAccess access = org.mockito.Mockito.mock(com.nexachat.feed.support.FeedImageAccess.class);
        com.nexachat.feed.service.FeedImageService feedService = org.mockito.Mockito.mock(com.nexachat.feed.service.FeedImageService.class);
        fileController.setFeedImageAccess(access);
        fileController.setFeedImageService(feedService);
        org.mockito.Mockito.doThrow(ApiException.of(ApiErrorCode.FILE_NOT_FOUND))
                .when(access).assertStorageKeyReadable("feed/hidden.png", userId);
        org.mockito.Mockito.lenient().when(feedService.hasFeedImageRow("feed/hidden.png")).thenReturn(true);

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(
                        mappedTo("/api/v1/files/feed/hidden.png"), new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void serve_feedKeyWithRowAndAccess_servesBytes() throws Exception {
        com.nexachat.feed.support.FeedImageAccess access = org.mockito.Mockito.mock(com.nexachat.feed.support.FeedImageAccess.class);
        com.nexachat.feed.service.FeedImageService feedService = org.mockito.Mockito.mock(com.nexachat.feed.service.FeedImageService.class);
        fileController.setFeedImageAccess(access);
        fileController.setFeedImageService(feedService);
        when(feedService.hasFeedImageRow("feed/x.png")).thenReturn(true);
        when(storageService.open("feed/x.png")).thenReturn(handle(PNG_BYTES));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/feed/x.png"), new JwtPrincipal(userId));

        verify(access).assertStorageKeyReadable("feed/x.png", userId);
        // Prefix gating: feed/ keys never consult the attachment table.
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isNull();
        assertThat(response.getHeaders().getCacheControl())
                .contains("no-store").contains("private");
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
    }

    @Test
    public void serve_nonFeedKeysNeverConsultFeedImageAccess() throws Exception {
        com.nexachat.feed.support.FeedImageAccess access =
                org.mockito.Mockito.mock(com.nexachat.feed.support.FeedImageAccess.class);
        fileController.setFeedImageAccess(access);
        when(storageService.open(SERVER_AVATAR_KEY)).thenReturn(handle(PNG_BYTES));
        when(storageService.open("avatars/x.png")).thenReturn(handle(PNG_BYTES));
        when(storageService.open("attachments/x.png")).thenReturn(handle(PNG_BYTES));

        fileController.serve(
                mappedTo("/api/v1/files/" + SERVER_AVATAR_KEY), new JwtPrincipal(userId));
        fileController.serve(
                mappedTo("/api/v1/files/avatars/x.png"), new JwtPrincipal(userId));
        fileController.serve(
                mappedTo("/api/v1/files/attachments/x.png"), new JwtPrincipal(userId));

        verify(access, never()).assertStorageKeyReadable(anyString(), any());
        // Server-generated avatar skips the attachment check; the hand-placed
        // avatar key and the attachment key still run it.
        verify(attachmentService, never()).assertStorageKeyReadable(SERVER_AVATAR_KEY, userId);
        verify(attachmentService).assertStorageKeyReadable("avatars/x.png", userId);
        verify(attachmentService).assertStorageKeyReadable("attachments/x.png", userId);
    }

    @Test
    public void serve_unrecognizedPrefix_failsClosedBeforeAnyLookup() {
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(
                        mappedTo("/api/v1/files/other/secret.bin"), new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void serve_avatarKeyStillPublicForAnyAuthenticatedUser() throws Exception {
        when(storageService.open("avatars/x.png")).thenReturn(handle(PNG_BYTES));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/avatars/x.png"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
    }

    @Test
    public void serve_markupBytes_neverEmitsAnActiveContentType() throws Exception {
        // Whole GETs resolve the type from metadata and the key extension —
        // never from the stored bytes — so HTML/SVG-looking content under a
        // neutral key degrades to octet-stream. Range GETs still sniff, and
        // markup has no magic-byte signature either. In both cases the
        // content can never be rendered inline as text/html or image/svg+xml.
        byte[] html = "<html><script>alert(1)</script></html>"
                .getBytes(StandardCharsets.UTF_8);
        byte[] svg = "<?xml version=\"1.0\"?><svg xmlns=\"http://www.w3.org/2000/svg\"/>"
                .getBytes(StandardCharsets.UTF_8);

        for (byte[] hostile : new byte[][] {html, svg}) {
            when(storageService.open("attachments/evil.bin"))
                    .thenReturn(handle(hostile));
            when(storageService.readPrefix("attachments/evil.bin", SNIFF_WINDOW))
                    .thenReturn(prefix(hostile));
            when(storageService.openRange("attachments/evil.bin", 0, hostile.length))
                    .thenReturn(handle(hostile));

            ResponseEntity<?> whole = fileController.serve(
                    mappedTo("/api/v1/files/attachments/evil.bin"), new JwtPrincipal(userId));
            assertThat(whole.getHeaders().getContentType().toString())
                    .as("whole-object content type for %d bytes", hostile.length)
                    .isEqualTo("application/octet-stream");
            assertThat(whole.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");

            ResponseEntity<?> ranged = fileController.serve(
                    mappedTo("/api/v1/files/attachments/evil.bin", "bytes=0-"),
                    new JwtPrincipal(userId));
            assertThat(ranged.getHeaders().getContentType().toString())
                    .as("range content type for %d bytes", hostile.length)
                    .isEqualTo("application/octet-stream");
        }
    }

    @Test
    public void serve_noMappingAttribute_fallsBackToRequestUri() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRequestURI("/api/v1/files/avatars/x.png");
        when(storageService.open("avatars/x.png")).thenReturn(handle(PNG_BYTES));

        ResponseEntity<?> response = fileController.serve(request, new JwtPrincipal(userId));

        verify(storageService).open("avatars/x.png");
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(drain(response).getContentAsByteArray()).containsExactly(PNG_BYTES);
    }

    @Test
    public void serve_unknownKey_throwsFileNotFound() {
        when(storageService.open("avatars/missing.png"))
                .thenThrow(ApiException.of(ApiErrorCode.FILE_NOT_FOUND));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(
                        mappedTo("/api/v1/files/avatars/missing.png"), new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
    }

    @Test
    public void serve_unknownRangeKey_throwsFileNotFoundBeforeBodyOpen() {
        when(storageService.readPrefix("avatars/missing.png", SNIFF_WINDOW))
                .thenThrow(ApiException.of(ApiErrorCode.FILE_NOT_FOUND));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> fileController.serve(
                        mappedTo("/api/v1/files/avatars/missing.png", "bytes=0-1"),
                        new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        verify(storageService, never()).openRange(anyString(), anyLong(), anyLong());
    }

    // -------------------------------------------------------------- ranges

    @Test
    public void serve_firstRange_returns206WithContentRangeAndSlice() throws Exception {
        byte[] body = "0123456789".getBytes();
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix(body));
        when(storageService.openRange("attachments/x.txt", 2, 4))
                .thenReturn(handle("2345".getBytes()));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/x.txt", "bytes=2-5"),
                new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        assertThat(response.getHeaders().getCacheControl())
                .contains("no-store")
                .contains("private");
        MockHttpServletResponse servletResponse = drain(response);
        assertThat(servletResponse.getHeader("Content-Range")).isEqualTo("bytes 2-5/10");
        assertThat(servletResponse.getHeader("Cache-Control"))
                .contains("no-store")
                .contains("private");
        assertThat(servletResponse.getContentLength()).isEqualTo(4);
        assertThat(servletResponse.getContentAsByteArray()).containsExactly("2345".getBytes());
        assertThat(servletResponse.getHeader("Accept-Ranges")).isEqualTo("bytes");
        // The skipped bytes never leave storage: no full-object open.
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void serve_openEndedRange_returns206ToEof() throws Exception {
        byte[] body = "0123456789".getBytes();
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix(body));
        when(storageService.openRange("attachments/x.txt", 4, 6))
                .thenReturn(handle("456789".getBytes()));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/x.txt", "bytes=4-"),
                new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        MockHttpServletResponse servletResponse = drain(response);
        assertThat(servletResponse.getHeader("Content-Range")).isEqualTo("bytes 4-9/10");
        assertThat(servletResponse.getContentLength()).isEqualTo(6);
        assertThat(servletResponse.getContentAsByteArray()).containsExactly("456789".getBytes());
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void serve_suffixRange_returnsLastNBytes() throws Exception {
        byte[] body = "0123456789".getBytes();
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix(body));
        when(storageService.openRange("attachments/x.txt", 7, 3))
                .thenReturn(handle("789".getBytes()));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/x.txt", "bytes=-3"),
                new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        MockHttpServletResponse servletResponse = drain(response);
        assertThat(servletResponse.getHeader("Content-Range")).isEqualTo("bytes 7-9/10");
        assertThat(servletResponse.getContentLength()).isEqualTo(3);
        assertThat(servletResponse.getContentAsByteArray()).containsExactly("789".getBytes());
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void serve_suffixRangeLargerThanFile_returnsWholeFileAs206() throws Exception {
        byte[] body = "0123456789".getBytes();
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix(body));
        when(storageService.openRange("attachments/x.txt", 0, 10))
                .thenReturn(handle(body));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/x.txt", "bytes=-99"),
                new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        MockHttpServletResponse servletResponse = drain(response);
        assertThat(servletResponse.getHeader("Content-Range")).isEqualTo("bytes 0-9/10");
        assertThat(servletResponse.getContentLength()).isEqualTo(10);
        assertThat(servletResponse.getContentAsByteArray()).containsExactly(body);
    }

    @Test
    public void serve_endBeyondSize_isClamped() throws Exception {
        byte[] body = "0123456789".getBytes();
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix(body));
        when(storageService.openRange("attachments/x.txt", 8, 2))
                .thenReturn(handle("89".getBytes()));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/x.txt", "bytes=8-999"),
                new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        MockHttpServletResponse servletResponse = drain(response);
        assertThat(servletResponse.getHeader("Content-Range")).isEqualTo("bytes 8-9/10");
        assertThat(servletResponse.getContentLength()).isEqualTo(2);
        assertThat(servletResponse.getContentAsByteArray()).containsExactly("89".getBytes());
    }

    @Test
    public void serve_multipleRanges_honoursOnlyTheFirst() throws Exception {
        byte[] body = "0123456789".getBytes();
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix(body));
        when(storageService.openRange("attachments/x.txt", 1, 2))
                .thenReturn(handle("12".getBytes()));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/x.txt", "bytes=1-2,6-7"),
                new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        MockHttpServletResponse servletResponse = drain(response);
        assertThat(servletResponse.getHeader("Content-Range")).isEqualTo("bytes 1-2/10");
        assertThat(servletResponse.getContentAsByteArray()).containsExactly("12".getBytes());
    }

    @Test
    public void serve_unsatisfiableRanges_throwRangeNotSatisfiableWithoutBodyRead() {
        byte[] body = "0123456789".getBytes();
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix(body));

        for (String bad : new String[] {"bytes=10-", "bytes=99-100", "bytes=-0", "bytes=5-3"}) {
            RangeNotSatisfiableException ex = catchThrowableOfType(RangeNotSatisfiableException.class,
                    () -> fileController.serve(
                            mappedTo("/api/v1/files/attachments/x.txt", bad),
                            new JwtPrincipal(userId)));

            assertThat(ex.getCode()).as("range %s", bad).isEqualTo(ApiErrorCode.RANGE_NOT_SATISFIABLE);
            assertThat(ex.getSizeBytes()).as("range %s", bad).isEqualTo(10);
        }
        // 416 is decided from the bounded sniff alone; the body range is never opened.
        verify(storageService, never()).openRange(anyString(), anyLong(), anyLong());
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void serve_malformedRange_throwsRangeNotSatisfiableWithoutBodyRead() {
        byte[] body = "0123456789".getBytes();
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix(body));

        for (String bad : new String[] {"bytes=abc-def", "items=0-1", "bytes=-", "bytes=1"}) {
            RangeNotSatisfiableException ex = catchThrowableOfType(RangeNotSatisfiableException.class,
                    () -> fileController.serve(
                            mappedTo("/api/v1/files/attachments/x.txt", bad),
                            new JwtPrincipal(userId)));

            assertThat(ex.getCode()).as("range %s", bad).isEqualTo(ApiErrorCode.RANGE_NOT_SATISFIABLE);
            assertThat(ex.getSizeBytes()).as("range %s", bad).isEqualTo(10);
        }
        verify(storageService, never()).openRange(anyString(), anyLong(), anyLong());
    }

    @Test
    public void serve_rangeOnEmptyFile_throwsRangeNotSatisfiable() {
        when(storageService.readPrefix("attachments/empty.txt", SNIFF_WINDOW))
                .thenReturn(new StorageService.PrefixRead(new byte[0], 0));

        RangeNotSatisfiableException ex = catchThrowableOfType(RangeNotSatisfiableException.class,
                () -> fileController.serve(
                        mappedTo("/api/v1/files/attachments/empty.txt", "bytes=0-0"),
                        new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RANGE_NOT_SATISFIABLE);
        assertThat(ex.getSizeBytes()).isEqualTo(0);
        verify(storageService, never()).openRange(anyString(), anyLong(), anyLong());
    }

    // ----------------------------------------------------------- streaming

    @Test
    public void serve_largeFile_isReadIncrementallyNotWholeIntoHeap() throws Exception {
        int size = 30 * 1024 * 1024;
        int[] maxSingleRead = {0};
        InputStream source = new InputStream() {
            private int position = 0;

            @Override
            public int read() {
                if (position >= size) {
                    return -1;
                }
                position++;
                return 'A';
            }

            @Override
            public int read(byte[] b, int off, int len) {
                maxSingleRead[0] = Math.max(maxSingleRead[0], len);
                int chunk = Math.min(len, size - position);
                if (chunk <= 0) {
                    return -1;
                }
                Arrays.fill(b, off, off + chunk, (byte) 'A');
                position += chunk;
                return chunk;
            }
        };
        when(storageService.open("attachments/big.bin"))
                .thenReturn(new StorageService.StreamHandle(source, size));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/big.bin"),
                new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        MockHttpServletResponse servletResponse = drain(response);
        assertThat(servletResponse.getContentLength()).isEqualTo(size);
        byte[] served = servletResponse.getContentAsByteArray();
        assertThat(served).hasSize(size);
        for (int i = 0; i < served.length; i++) {
            if (served[i] != (byte) 'A') {
                throw new AssertionError("Unexpected response byte at index " + i);
            }
        }
        // The converter never asks the source for more than its bounded buffer
        // (16 KiB), never for the whole 30 MB file.
        assertThat(maxSingleRead[0]).isLessThanOrEqualTo(16 * 1024);
    }

    @Test
    public void serve_clientAbortOnRange_closesTheRangeHandle() throws Exception {
        byte[] body = "0123456789".getBytes();
        TrackingInputStream slice = tracking("2345".getBytes());
        when(storageService.readPrefix("attachments/x.txt", SNIFF_WINDOW))
                .thenReturn(prefix(body));
        when(storageService.openRange("attachments/x.txt", 2, 4))
                .thenReturn(new StorageService.StreamHandle(slice, body.length));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/x.txt", "bytes=2-5"),
                new JwtPrincipal(userId));

        // Closing the returned resource without draining it is a client abort:
        // the backend handle must be released.
        ((Resource) response.getBody()).getInputStream().close();
        assertThat(slice.closed).isTrue();
    }

    // ------------------------------------- ISO-BMFF prefix + suffix sniffing

    @Test
    public void serve_voiceNoteWholeGet_usesPersistedMimeAndSkipsEverySniffRead() throws Exception {
        // A large ISO-BMFF file whose moov sits at the end used to cost a
        // 64 KiB prefix read plus a 64 KiB tail read on every whole GET. The
        // persisted MIME makes both disappear: the type comes from the
        // attachment row and the body stream is handed over unopened.
        byte[] content = isoBmff("isom", 200_000, "soun");
        UUID id = UUID.randomUUID();
        Instant createdAt = Instant.parse("2025-06-01T12:00:00Z");
        AttachmentServingRow metadata = row("attachments/voice.m4a", id, createdAt, "audio/mp4");
        when(attachmentRepository.findServingRowByStorageKey("attachments/voice.m4a"))
                .thenReturn(Optional.of(metadata));
        TrackingInputStream body = tracking(content);
        when(storageService.open("attachments/voice.m4a"))
                .thenReturn(new StorageService.StreamHandle(body, content.length));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/voice.m4a"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("audio/mp4");
        assertThat(response.getHeaders().getETag()).isEqualTo(etagOf(id, createdAt));
        verify(storageService, never()).readPrefix(anyString(), anyInt());
        verify(storageService, never()).readSuffix(anyString(), anyLong(), anyInt());
        assertThat(body.available()).isEqualTo(content.length);
        assertThat(drain(response).getContentAsByteArray()).containsExactly(content);
    }

    @Test
    public void serve_videoClipWholeGet_usesPersistedMimeWithoutSniffReads() throws Exception {
        byte[] content = isoBmff("isom", 200_000, "vide", "soun");
        UUID id = UUID.randomUUID();
        Instant createdAt = Instant.parse("2025-06-01T12:00:00Z");
        AttachmentServingRow metadata = row("attachments/clip.mp4", id, createdAt, "video/mp4");
        when(attachmentRepository.findServingRowByStorageKey("attachments/clip.mp4"))
                .thenReturn(Optional.of(metadata));
        when(storageService.open("attachments/clip.mp4"))
                .thenReturn(new StorageService.StreamHandle(
                        new ByteArrayInputStream(content), content.length));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/clip.mp4"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("video/mp4");
        verify(storageService, never()).readPrefix(anyString(), anyInt());
        verify(storageService, never()).readSuffix(anyString(), anyLong(), anyInt());
        assertThat(drain(response).getContentAsByteArray()).containsExactly(content);
    }

    @Test
    public void serve_h264VoiceNoteWithBothTracks_rangeStillSniffsVideoMp4() throws Exception {
        byte[] content = isoBmff("isom", 200_000, "vide", "soun");
        byte[] head = Arrays.copyOf(content, SNIFF_WINDOW);
        byte[] tail = Arrays.copyOfRange(content, content.length - SNIFF_WINDOW, content.length);
        when(storageService.readPrefix("attachments/clip.mp4", SNIFF_WINDOW))
                .thenReturn(new StorageService.PrefixRead(head, content.length));
        when(storageService.readSuffix("attachments/clip.mp4", content.length, SNIFF_WINDOW))
                .thenReturn(tail);
        when(storageService.openRange("attachments/clip.mp4", 10, 10))
                .thenReturn(handle(Arrays.copyOfRange(content, 10, 20)));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/clip.mp4", "bytes=10-19"),
                new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("video/mp4");
        assertThat(drain(response).getContentAsByteArray())
                .containsExactly(Arrays.copyOfRange(content, 10, 20));
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void serve_rangeOnVoiceNote_readsBoundedPrefixAndTailThenExactSlice() throws Exception {
        byte[] content = isoBmff("isom", 200_000, "soun");
        byte[] head = Arrays.copyOf(content, SNIFF_WINDOW);
        byte[] tail = Arrays.copyOfRange(content, content.length - SNIFF_WINDOW, content.length);
        when(storageService.readPrefix("attachments/voice.m4a", SNIFF_WINDOW))
                .thenReturn(new StorageService.PrefixRead(head, content.length));
        when(storageService.readSuffix("attachments/voice.m4a", content.length, SNIFF_WINDOW))
                .thenReturn(tail);
        when(storageService.openRange("attachments/voice.m4a", 10, 10))
                .thenReturn(handle(Arrays.copyOfRange(content, 10, 20)));

        ResponseEntity<?> response = fileController.serve(
                mappedTo("/api/v1/files/attachments/voice.m4a", "bytes=10-19"),
                new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("audio/mp4");
        assertThat(drain(response).getContentAsByteArray())
                .containsExactly(Arrays.copyOfRange(content, 10, 20));
        verify(storageService, never()).open(anyString());
    }

    /** Builds an ISO-BMFF file with a generic brand, an mdat of {@code mdatBytes}, and tracks. */
    private static byte[] isoBmff(String brand, int mdatBytes, String... handlers) {
        byte[] ftypPayload = new byte[8];
        System.arraycopy(brand.getBytes(StandardCharsets.US_ASCII), 0, ftypPayload, 0, 4);
        byte[] ftyp = box("ftyp", ftypPayload);
        byte[] mdat = box("mdat", new byte[mdatBytes]);
        byte[] moovPayload = new byte[0];
        for (String handler : handlers) {
            byte[] hdlrPayload = new byte[16];
            System.arraycopy(handler.getBytes(StandardCharsets.US_ASCII), 0, hdlrPayload, 8, 4);
            moovPayload = concat(moovPayload, box("trak", box("mdia", box("hdlr", hdlrPayload))));
        }
        return concat(ftyp, mdat, box("moov", moovPayload));
    }

    private static byte[] box(String type, byte[] payload) {
        int size = 8 + payload.length;
        byte[] out = new byte[size];
        out[0] = (byte) (size >>> 24);
        out[1] = (byte) (size >>> 16);
        out[2] = (byte) (size >>> 8);
        out[3] = (byte) size;
        for (int i = 0; i < 4; i++) {
            out[4 + i] = (byte) type.charAt(i);
        }
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] out = new byte[length];
        int offset = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, offset, part.length);
            offset += part.length;
        }
        return out;
    }

    private static byte[] hex(String hex) {
        int length = hex.length();
        byte[] out = new byte[length / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    /** Stream that records whether the serving path released it. */
    private static final class TrackingInputStream extends ByteArrayInputStream {

        private boolean closed;

        public TrackingInputStream(byte[] content) {
            super(content);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    @Test
    public void rejectsNotesKeysWithForbiddenBeforeOpeningStorage() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/files/notes/abc.jpg");
        request.setAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE, "/api/v1/files/notes/abc.jpg");
        ApiException thrown = catchThrowableOfType(
                () -> fileController.serve(request, new JwtPrincipal(userId)),
                ApiException.class);
        assertThat(thrown).isNotNull();
        assertThat(thrown.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);
        verify(storageService, never()).open(anyString());
    }
}
