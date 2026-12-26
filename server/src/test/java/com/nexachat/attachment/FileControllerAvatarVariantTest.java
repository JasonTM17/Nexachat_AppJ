package com.nexachat.attachment;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.dto.AttachmentServingRow;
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
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.controller.FileController;
import com.nexachat.attachment.service.AttachmentService;
import com.nexachat.attachment.service.AvatarVariantService;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.MediaResponseHelper;
/**
 * Controller-level coverage of the allowlisted avatar thumbnail variant on
 * {@code GET /api/v1/files/avatars/<uuid>.<ext>?w=96|160|320}.
 */
@ExtendWith(MockitoExtension.class)
public class FileControllerAvatarVariantTest {

    private static final String AVATAR_UUID = "123e4567-e89b-12d3-a456-426614174000";
    private static final String JPEG_KEY = "avatars/" + AVATAR_UUID + ".jpg";
    private static final String PNG_KEY = "avatars/" + AVATAR_UUID + ".png";
    private static final String WEBP_KEY = "avatars/" + AVATAR_UUID + ".webp";

    @Mock
    private StorageService storageService;
    @Mock
    private AttachmentService attachmentService;
    @Mock
    private MessageAttachmentRepository attachmentRepository;

    private AvatarVariantService variantService;
    private FileController controller;
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        variantService = new AvatarVariantService();
        controller = new FileController(storageService, attachmentService, variantService);
        lenient().when(attachmentService.assertStorageKeyReadable(anyString(), any()))
                .thenAnswer(invocation ->
                        attachmentRepository.findServingRowByStorageKey((String) invocation.getArgument(0)));
        lenient().when(attachmentRepository.findServingRowByStorageKey(anyString()))
                .thenReturn(Optional.empty());
    }

    private static MockHttpServletRequest mappedTo(String pathWithinMapping) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute(
                HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE, pathWithinMapping);
        return request;
    }

    private static MockHttpServletRequest mappedToWidth(String pathWithinMapping, String width) {
        MockHttpServletRequest request = mappedTo(pathWithinMapping);
        if (width != null) {
            request.setParameter("w", width);
        }
        return request;
    }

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

    private void storeOpensWith(String key, byte[] bytes) {
        lenient().when(storageService.open(key)).thenAnswer(invocation -> AvatarVariantFixtures.handle(bytes));
    }

    private static AttachmentServingRow servingRow(String storageKey, UUID id, Instant createdAt,
                                                   String mimeType) {
        return new AttachmentServingRow(id, UUID.randomUUID(), storageKey, createdAt, mimeType,
                0L, null, null, null, null, false, null);
    }

    @Test
    public void serveAvatarVariant_160w_resizesToJpegWithStrongEtagAndImmutableHeaders() throws Exception {
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        storeOpensWith(JPEG_KEY, original);

        ResponseEntity<?> response = controller.serve(
                mappedToWidth("/api/v1/files/" + JPEG_KEY, "160"), new JwtPrincipal(userId));

        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(storageService, times(1)).open(JPEG_KEY);
        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/jpeg");
        assertThat(response.getHeaders().getETag()).isEqualTo("\"" + JPEG_KEY + "-w160-v1\"");
        assertThat(response.getHeaders().getETag())
                .isNotEqualTo(MediaResponseHelper.strongEtagForStorageKey(JPEG_KEY));
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getFirst("Content-Disposition")).isEqualTo("inline");
        byte[] body = drain(response).getContentAsByteArray();
        assertThat(response.getHeaders().getContentLength()).isEqualTo(body.length);
        assertThat(body.length).isLessThan(original.length);
        BufferedImage decoded = AvatarVariantFixtures.decode(body);
        assertThat(decoded.getWidth()).isEqualTo(160);
        assertThat(decoded.getHeight()).isEqualTo(160);
        // No derived file is ever written to storage.
        verify(storageService, never()).store(anyString(), any(), any(), any());
        verify(storageService, never()).storeStillImage(anyString(), any());
        verify(storageService, never()).copyStoredObject(anyString(), anyString(), anyString());
        verify(storageService, never()).copyStoredObjectTo(anyString(), anyString(), anyString());
        verify(storageService, never()).deleteIfExists(anyString());
    }

    @Test
    public void serveAvatarVariant_otherAllowlistedWidthsRenderMatchingDimensions() throws Exception {
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        storeOpensWith(JPEG_KEY, original);

        for (int width : new int[] {96, 320}) {
            ResponseEntity<?> response = controller.serve(
                    mappedToWidth("/api/v1/files/" + JPEG_KEY, String.valueOf(width)),
                    new JwtPrincipal(userId));
            assertThat(response.getStatusCode().value()).as("width %d", width).isEqualTo(200);
            assertThat(response.getHeaders().getETag()).isEqualTo("\"" + JPEG_KEY + "-w" + width + "-v1\"");
            BufferedImage decoded = AvatarVariantFixtures.decode(drain(response).getContentAsByteArray());
            assertThat(decoded.getWidth()).as("width %d", width).isEqualTo(width);
            assertThat(decoded.getHeight()).as("width %d", width).isEqualTo(width);
        }
        verify(storageService, times(2)).open(JPEG_KEY);
    }

    @Test
    public void serveAvatarVariant_matchingIfNoneMatch_returns304WithoutOpeningStorage() {
        lenient().when(storageService.open(JPEG_KEY))
                .thenThrow(new AssertionError("storage must not be opened for a 304"));
        String variantEtag = "\"" + JPEG_KEY + "-w160-v1\"";

        for (String headerValue : new String[] {
                variantEtag, "W/" + variantEtag, "\"other\", " + variantEtag}) {
            MockHttpServletRequest request = mappedToWidth("/api/v1/files/" + JPEG_KEY, "160");
            request.addHeader("If-None-Match", headerValue);

            ResponseEntity<?> response = controller.serve(request, new JwtPrincipal(userId));

            assertThat(response.getStatusCode().value())
                    .as("If-None-Match %s", headerValue).isEqualTo(304);
            assertThat(response.getHeaders().getETag())
                    .as("If-None-Match %s", headerValue).isEqualTo(variantEtag);
            assertThat(response.getHeaders().getCacheControl())
                    .as("If-None-Match %s", headerValue)
                    .contains("max-age=604800").contains("private").contains("immutable");
            assertThat(response.getBody()).as("If-None-Match %s", headerValue).isNull();
            assertThat(response.getHeaders().getContentLength())
                    .as("If-None-Match %s", headerValue).isLessThanOrEqualTo(0L);
        }
        // Server-generated avatar keys query no authZ table even for revalidation.
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    public void serveAvatarVariant_wildcardIfNoneMatchRendersBefore304WithRealVariantEtag() throws Exception {
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        storeOpensWith(JPEG_KEY, original);
        String variantEtag = "\"" + JPEG_KEY + "-w160-v1\"";

        MockHttpServletRequest firstRequest = mappedToWidth("/api/v1/files/" + JPEG_KEY, "160");
        firstRequest.addHeader("If-None-Match", "*");
        ResponseEntity<?> first = controller.serve(firstRequest, new JwtPrincipal(userId));

        assertThat(first.getStatusCode().value()).isEqualTo(304);
        assertThat(first.getHeaders().getETag()).isEqualTo(variantEtag);
        assertThat(first.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        assertThat(first.getBody()).isNull();
        verify(storageService, times(1)).open(JPEG_KEY);
        assertThat(variantService.cachedEntryCount()).isEqualTo(1);

        MockHttpServletRequest secondRequest = mappedToWidth("/api/v1/files/" + JPEG_KEY, "160");
        secondRequest.addHeader("If-None-Match", "\"other\", *");
        ResponseEntity<?> second = controller.serve(secondRequest, new JwtPrincipal(userId));

        assertThat(second.getStatusCode().value()).isEqualTo(304);
        assertThat(second.getHeaders().getETag()).isEqualTo(variantEtag);
        verify(storageService, times(1)).open(JPEG_KEY);
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
    }

    @Test
    public void serveAvatarVariant_wildcardOnNonRenderableSourceUsesActualFullSizeValidator() throws Exception {
        byte[] narrow = AvatarVariantFixtures.jpeg(160, 160);
        storeOpensWith(JPEG_KEY, narrow);
        String variantEtag = "\"" + JPEG_KEY + "-w160-v1\"";
        String fullEtag = MediaResponseHelper.strongEtagForStorageKey(JPEG_KEY);

        for (String validator : new String[] {"*", "\"other\", *"}) {
            MockHttpServletRequest request = mappedToWidth("/api/v1/files/" + JPEG_KEY, "160");
            request.addHeader("If-None-Match", validator);
            ResponseEntity<?> response = controller.serve(request, new JwtPrincipal(userId));

            assertThat(response.getStatusCode().value()).as("validator %s", validator).isEqualTo(304);
            assertThat(response.getHeaders().getETag()).as("validator %s", validator)
                    .isEqualTo(fullEtag).isNotEqualTo(variantEtag);
            assertThat(response.getHeaders().getCacheControl())
                    .contains("max-age=604800").contains("private").contains("immutable");
            assertThat(response.getBody()).as("validator %s", validator).isNull();
        }
        // Each request performs one bounded render read, then the fallback
        // full-size validator (not the fabricated variant ETag) is returned.
        verify(storageService, times(2)).open(JPEG_KEY);
        assertThat(variantService.cachedEntryCount()).isZero();

        ResponseEntity<?> full = controller.serve(
                mappedToWidth("/api/v1/files/" + JPEG_KEY, "160"), new JwtPrincipal(userId));
        assertThat(full.getStatusCode().value()).isEqualTo(200);
        assertThat(full.getHeaders().getETag()).isEqualTo(fullEtag);
        assertThat(drain(full).getContentAsByteArray()).containsExactly(narrow);
        verify(storageService, times(4)).open(JPEG_KEY);
    }

    @Test
    public void serveAvatarVariant_secondRequestUsesCacheWithoutStorageRead() throws Exception {
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        storeOpensWith(JPEG_KEY, original);

        ResponseEntity<?> first = controller.serve(
                mappedToWidth("/api/v1/files/" + JPEG_KEY, "160"), new JwtPrincipal(userId));
        ResponseEntity<?> second = controller.serve(
                mappedToWidth("/api/v1/files/" + JPEG_KEY, "160"), new JwtPrincipal(userId));

        byte[] firstBody = drain(first).getContentAsByteArray();
        byte[] secondBody = drain(second).getContentAsByteArray();
        assertThat(secondBody).containsExactly(firstBody);
        verify(storageService, times(1)).open(JPEG_KEY);
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        assertThat(variantService.cachedEntryCount()).isEqualTo(1);
    }

    @Test
    public void serveAvatarVariant_invalidWidth_returnsValidationFailedAfterAccessCheckBeforeStorage() {
        for (String invalid : new String[] {"0", "-160", "161", "480", "160px", "abc", "160.0"}) {
            ApiException error = catchThrowableOfType(ApiException.class,
                    () -> controller.serve(
                            mappedToWidth("/api/v1/files/" + JPEG_KEY, invalid), new JwtPrincipal(userId)));
            assertThat(error).as("width %s", invalid).isNotNull();
            assertThat(error.getCode()).as("width %s", invalid).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            assertThat(error.getHttpStatus()).isEqualTo(400);
        }
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    public void serveAvatarVariant_fullSizeEtagDoesNotValidateVariantAndVariantEtagDoesNotValidateFullSize()
            throws Exception {
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        storeOpensWith(JPEG_KEY, original);
        String fullEtag = MediaResponseHelper.strongEtagForStorageKey(JPEG_KEY);
        String variantEtag = "\"" + JPEG_KEY + "-w160-v1\"";

        MockHttpServletRequest variantRequest = mappedToWidth("/api/v1/files/" + JPEG_KEY, "160");
        variantRequest.addHeader("If-None-Match", fullEtag);
        ResponseEntity<?> variantResponse = controller.serve(variantRequest, new JwtPrincipal(userId));
        assertThat(variantResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(variantResponse.getHeaders().getETag()).isEqualTo(variantEtag);
        BufferedImage decoded = AvatarVariantFixtures.decode(drain(variantResponse).getContentAsByteArray());
        assertThat(decoded.getWidth()).isEqualTo(160);

        MockHttpServletRequest fullRequest = mappedTo("/api/v1/files/" + JPEG_KEY);
        fullRequest.addHeader("If-None-Match", variantEtag);
        ResponseEntity<?> fullResponse = controller.serve(fullRequest, new JwtPrincipal(userId));
        assertThat(fullResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(fullResponse.getHeaders().getETag()).isEqualTo(fullEtag);
        assertThat(drain(fullResponse).getContentAsByteArray()).containsExactly(original);
    }

    @Test
    public void serveAvatarVariant_absentOrBlankWidthServesFullSizeUnchanged() throws Exception {
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        storeOpensWith(JPEG_KEY, original);
        String fullEtag = MediaResponseHelper.strongEtagForStorageKey(JPEG_KEY);

        for (String width : new String[] {null, "", "   "}) {
            ResponseEntity<?> response = controller.serve(
                    mappedToWidth("/api/v1/files/" + JPEG_KEY, width), new JwtPrincipal(userId));
            assertThat(response.getStatusCode().value()).as("width %s", width).isEqualTo(200);
            assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/jpeg");
            assertThat(response.getHeaders().getETag()).as("width %s", width).isEqualTo(fullEtag);
            assertThat(response.getHeaders().getCacheControl())
                    .contains("max-age=604800").contains("private").contains("immutable");
            assertThat(drain(response).getContentAsByteArray()).containsExactly(original);
        }
        verify(storageService, times(3)).open(JPEG_KEY);
        assertThat(variantService.cachedEntryCount()).isZero();
    }

    @Test
    public void serveAvatarVariant_anonymousRequestReturns401BeforeValidationOrStorage() {
        for (String width : new String[] {"160", "abc"}) {
            ApiException ex = catchThrowableOfType(ApiException.class,
                    () -> controller.serve(mappedToWidth("/api/v1/files/" + JPEG_KEY, width), null));
            assertThat(ex.getCode()).isEqualTo(ApiErrorCode.UNAUTHORIZED);
            assertThat(ex.getHttpStatus()).isEqualTo(401);
        }
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(storageService, never()).open(anyString());
    }

    @Test
    public void serveAvatarVariant_existingPathAndAuthorizationChecksRunBeforeVariant() {
        // Forbidden prefix check runs before width validation and storage.
        ApiException notes = catchThrowableOfType(ApiException.class,
                () -> controller.serve(
                        mappedToWidth("/api/v1/files/notes/secret.png", "160"), new JwtPrincipal(userId)));
        assertThat(notes.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);

        // Traversal key rejected in extractKey before authZ or width parsing.
        ApiException traversal = catchThrowableOfType(ApiException.class,
                () -> controller.serve(
                        mappedToWidth("/api/v1/files/avatars/../secret.jpg", "160"),
                        new JwtPrincipal(userId)));
        assertThat(traversal.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);

        // Attachment keys keep their member check before anything else.
        MockHttpServletRequest denied = mappedToWidth("/api/v1/files/attachments/x.png", "160");
        org.mockito.Mockito.doThrow(ApiException.of(ApiErrorCode.NOT_MEMBER))
                .when(attachmentService).assertStorageKeyReadable("attachments/x.png", userId);
        ApiException notMember = catchThrowableOfType(ApiException.class,
                () -> controller.serve(denied, new JwtPrincipal(userId)));
        assertThat(notMember.getCode()).isEqualTo(ApiErrorCode.NOT_MEMBER);

        verify(storageService, never()).open(anyString());
        verify(storageService, never()).readPrefix(anyString(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    public void serveAvatarVariant_attachmentKeysKeepFullAttachmentResponseAndIgnoreWidth() throws Exception {
        UUID attachmentId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-12-01T00:00:00Z");
        AttachmentServingRow row = servingRow(
                "attachments/photo.jpg", attachmentId, createdAt, "image/jpeg");
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        lenient().when(attachmentRepository.findServingRowByStorageKey("attachments/photo.jpg"))
                .thenReturn(Optional.of(row));
        storeOpensWith("attachments/photo.jpg", original);
        String attachmentEtag = MediaResponseHelper.strongEtag(attachmentId, createdAt);

        for (String width : new String[] {"160", "abc"}) {
            ResponseEntity<?> response = controller.serve(
                    mappedToWidth("/api/v1/files/attachments/photo.jpg", width), new JwtPrincipal(userId));
            assertThat(response.getStatusCode().value()).as("width %s", width).isEqualTo(200);
            assertThat(response.getHeaders().getETag()).isEqualTo(attachmentEtag);
            assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/jpeg");
            assertThat(response.getHeaders().getCacheControl())
                    .contains("max-age=604800").contains("private").contains("immutable");
            assertThat(drain(response).getContentAsByteArray()).containsExactly(original);
        }
        verify(storageService, times(2)).open("attachments/photo.jpg");
    }

    @Test
    public void serveAvatarVariant_legacyAvatarKeyFallsBackToFullLegacyResponse() throws Exception {
        String legacyKey = "avatars/legacy.png";
        byte[] original = AvatarVariantFixtures.pngWithTransparency(640, 640);
        storeOpensWith(legacyKey, original);

        ResponseEntity<?> response = controller.serve(
                mappedToWidth("/api/v1/files/" + legacyKey, "160"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/png");
        assertThat(response.getHeaders().getETag()).isNull();
        assertThat(response.getHeaders().getCacheControl())
                .contains("no-store").contains("private").doesNotContain("immutable");
        assertThat(drain(response).getContentAsByteArray()).containsExactly(original);
        verify(attachmentService).assertStorageKeyReadable(legacyKey, userId);
        verify(storageService, times(1)).open(legacyKey);
        assertThat(variantService.cachedEntryCount()).isZero();
    }

    @Test
    public void serveAvatarVariant_webpAvatarFallsBackToFullSizeWithoutVariantRead() throws Exception {
        byte[] original = AvatarVariantFixtures.bytes("RIFF----WEBP");
        storeOpensWith(WEBP_KEY, original);

        MockHttpServletRequest request = mappedToWidth("/api/v1/files/" + WEBP_KEY, "160");
        request.addHeader("If-None-Match", "\"" + WEBP_KEY + "-w160-v1\"");
        ResponseEntity<?> response = controller.serve(request, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/webp");
        assertThat(response.getHeaders().getETag()).isEqualTo(MediaResponseHelper.strongEtagForStorageKey(WEBP_KEY));
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        assertThat(drain(response).getContentAsByteArray()).containsExactly(original);
        verify(storageService, times(1)).open(WEBP_KEY);
        assertThat(variantService.cachedEntryCount()).isZero();
    }

    @Test
    public void serveAvatarVariant_corruptJpegFallsBackToFullSizeResponse() throws Exception {
        byte[] corrupt = AvatarVariantFixtures.bytes("not an image at all");
        storeOpensWith(JPEG_KEY, corrupt);

        ResponseEntity<?> response = controller.serve(
                mappedToWidth("/api/v1/files/" + JPEG_KEY, "160"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/jpeg");
        assertThat(response.getHeaders().getETag()).isEqualTo(MediaResponseHelper.strongEtagForStorageKey(JPEG_KEY));
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        assertThat(drain(response).getContentAsByteArray()).containsExactly(corrupt);
        // One bounded read to inspect/encode, then the existing full-size stream.
        verify(storageService, times(2)).open(JPEG_KEY);
        assertThat(variantService.cachedEntryCount()).isZero();
    }

    @Test
    public void serveAvatarVariant_narrowJpegFallsBackToFullSizeResponse() throws Exception {
        byte[] narrow = AvatarVariantFixtures.jpeg(160, 160);
        storeOpensWith(JPEG_KEY, narrow);

        for (String width : new String[] {"160", "320"}) {
            ResponseEntity<?> response = controller.serve(
                    mappedToWidth("/api/v1/files/" + JPEG_KEY, width), new JwtPrincipal(userId));
            assertThat(response.getStatusCode().value()).as("width %s", width).isEqualTo(200);
            assertThat(response.getHeaders().getETag())
                    .isEqualTo(MediaResponseHelper.strongEtagForStorageKey(JPEG_KEY));
            assertThat(drain(response).getContentAsByteArray()).containsExactly(narrow);
        }
        verify(storageService, times(4)).open(JPEG_KEY);
        assertThat(variantService.cachedEntryCount()).isZero();
    }

    @Test
    public void serveAvatarVariant_pngTransparencyIsFlattenedOntoWhiteJpeg() throws Exception {
        byte[] original = AvatarVariantFixtures.pngWithTransparency(640, 640);
        storeOpensWith(PNG_KEY, original);

        ResponseEntity<?> response = controller.serve(
                mappedToWidth("/api/v1/files/" + PNG_KEY, "160"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("image/jpeg");
        assertThat(response.getHeaders().getETag()).isEqualTo("\"" + PNG_KEY + "-w160-v1\"");
        byte[] body = drain(response).getContentAsByteArray();
        assertThat(body.length).isLessThan(original.length);
        BufferedImage decoded = AvatarVariantFixtures.decode(body);
        assertThat(decoded.getWidth()).isEqualTo(160);
        assertThat(decoded.getHeight()).isEqualTo(160);
        int transparent = decoded.getRGB(20, 20);
        assertThat((transparent >> 16) & 0xff).isGreaterThan(225);
        assertThat((transparent >> 8) & 0xff).isGreaterThan(225);
        assertThat(transparent & 0xff).isGreaterThan(225);
        int red = decoded.getRGB(130, 80);
        assertThat((red >> 16) & 0xff).isGreaterThan(180);
        assertThat((red >> 8) & 0xff).isLessThan(90);
        assertThat(red & 0xff).isLessThan(90);
        verify(storageService, times(1)).open(PNG_KEY);
    }

    @Test
    public void serveAvatarVariant_serverGeneratedAvatarKeySkipsAttachmentLookupEntirely() throws Exception {
        // Server-generated avatar keys can never have a message_attachments row
        // (those live under attachments/), so the files path never queries that
        // table for them — even a stale row cannot shadow the avatar variant.
        UUID attachmentId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-12-01T00:00:00Z");
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        lenient().when(attachmentRepository.findServingRowByStorageKey(JPEG_KEY))
                .thenReturn(Optional.of(servingRow(JPEG_KEY, attachmentId, createdAt, "image/jpeg")));
        storeOpensWith(JPEG_KEY, original);

        ResponseEntity<?> response = controller.serve(
                mappedToWidth("/api/v1/files/" + JPEG_KEY, "160"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"" + JPEG_KEY + "-w160-v1\"");
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        assertThat(drain(response).getContentAsByteArray()).isNotEmpty();
        verify(attachmentService, never()).assertStorageKeyReadable(anyString(), any());
        verify(attachmentRepository, never()).findServingRowByStorageKey(anyString());
        verify(attachmentRepository, never()).findByStorageKey(anyString());
        verify(storageService, times(1)).open(JPEG_KEY);
    }

    @Test
    public void disappearingAttachmentWithWidthKeepsNoStoreNoEtagAndBypasses304() throws Exception {
        UUID attachmentId = UUID.randomUUID();
        Instant createdAt = Instant.parse("2026-12-01T00:00:00Z");
        AttachmentServingRow row = new AttachmentServingRow(
                attachmentId, UUID.randomUUID(), "attachments/ephemeral.jpg", createdAt, "image/jpeg",
                100L, UUID.randomUUID(), createdAt.minusSeconds(10), null,
                createdAt.plusSeconds(3600), false, UUID.randomUUID());
        byte[] original = AvatarVariantFixtures.jpeg(640, 640);
        lenient().when(attachmentRepository.findServingRowByStorageKey("attachments/ephemeral.jpg"))
                .thenReturn(Optional.of(row));
        storeOpensWith("attachments/ephemeral.jpg", original);

        MockHttpServletRequest request = mappedToWidth(
                "/api/v1/files/attachments/ephemeral.jpg", "160");
        request.addHeader("If-None-Match", "*");
        ResponseEntity<?> response = controller.serve(request, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isNull();
        assertThat(response.getHeaders().getCacheControl())
                .contains("no-store").contains("private").doesNotContain("immutable");
        assertThat(drain(response).getContentAsByteArray()).containsExactly(original);
        verify(storageService, times(1)).open("attachments/ephemeral.jpg");
        assertThat(variantService.cachedEntryCount()).isZero();
    }

    @Test
    public void serveAvatarVariant_rangeRequestKeepsExistingFullSizeRangeBehavior() {
        byte[] original = AvatarVariantFixtures.bytes("0123456789");
        lenient().when(storageService.readPrefix(JPEG_KEY, 64 * 1024))
                .thenReturn(new StorageService.PrefixRead(original, original.length));
        lenient().when(storageService.openRange(JPEG_KEY, 0L, 4L))
                .thenReturn(new StorageService.StreamHandle(
                        new java.io.ByteArrayInputStream(original, 0, 4), original.length));

        MockHttpServletRequest request = mappedToWidth("/api/v1/files/" + JPEG_KEY, "160");
        request.addHeader("Range", "bytes=0-3");
        ResponseEntity<?> response = controller.serve(request, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        assertThat(response.getHeaders().getETag()).isNull();
        assertThat(response.getHeaders().getCacheControl()).contains("no-store").contains("private");
        assertThat(response.getHeaders().getFirst("Content-Range")).isEqualTo("bytes 0-3/10");
        assertThat(response.getHeaders().getContentLength()).isEqualTo(4L);
        verify(storageService, never()).open(anyString());
        verify(storageService, org.mockito.Mockito.times(1)).openRange(JPEG_KEY, 0L, 4L);
        assertThat(variantService.cachedEntryCount()).isZero();
    }

    @Test
    public void serveAvatarVariant_unknownAvatarKeyPropagatesFileNotFound() {
        lenient().when(storageService.open(JPEG_KEY)).thenThrow(ApiException.of(ApiErrorCode.FILE_NOT_FOUND));

        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> controller.serve(
                        mappedToWidth("/api/v1/files/" + JPEG_KEY, "160"), new JwtPrincipal(userId)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        verify(storageService, times(1)).open(JPEG_KEY);
    }

    @Test
    public void serveNonAvatarFeedKeyIgnoresWidthAndKeepsExistingNoStoreResponse() throws Exception {
        com.nexachat.feed.support.FeedImageAccess access = mock(com.nexachat.feed.support.FeedImageAccess.class);
        com.nexachat.feed.service.FeedImageService feedService = mock(com.nexachat.feed.service.FeedImageService.class);
        controller.setFeedImageAccess(access);
        controller.setFeedImageService(feedService);
        byte[] original = AvatarVariantFixtures.bytes("feed-bytes");
        lenient().when(feedService.hasFeedImageRow("feed/x.jpg")).thenReturn(true);
        lenient().when(storageService.open("feed/x.jpg")).thenAnswer(invocation -> AvatarVariantFixtures.handle(original));

        ResponseEntity<?> response = controller.serve(
                mappedToWidth("/api/v1/files/feed/x.jpg", "abc"), new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isNull();
        assertThat(response.getHeaders().getCacheControl()).contains("no-store").contains("private");
        assertThat(drain(response).getContentAsByteArray()).containsExactly(original);
        verify(access).assertStorageKeyReadable("feed/x.jpg", userId);
        verify(storageService, times(1)).open("feed/x.jpg");
    }
}
