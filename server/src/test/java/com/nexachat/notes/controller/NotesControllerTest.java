package com.nexachat.notes.controller;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletResponse;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.notes.NotesImageVariantFixtures;
import com.nexachat.notes.service.NotesImageVariantService;
import com.nexachat.notes.service.NotesService;
/**
 * Controller-level coverage of the allowlisted note image variant on
 * {@code GET /api/v1/notes/{noteId}/image?v=<rev>&w=320|640|960}.
 */
@ExtendWith(MockitoExtension.class)
public class NotesControllerTest {

    private static final String JPEG_KEY = "notes/11111111-1111-4111-8111-111111111111.jpg";
    private static final String PNG_KEY = "notes/22222222-2222-4222-8222-222222222222.png";
    private static final String WEBP_KEY = "notes/33333333-3333-4333-8333-333333333333.webp";

    @Mock
    private NotesService service;

    private NotesImageVariantService variantService;
    private NotesController controller;
    private final UUID viewerId = UUID.randomUUID();
    private final UUID otherViewerId = UUID.randomUUID();
    private final UUID noteId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        variantService = new NotesImageVariantService();
        controller = new NotesController(service, variantService);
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

    private static NotesService.NoteImageContent content(String mimeType, byte[] bytes) {
        return new NotesService.NoteImageContent(mimeType,
                new StorageService.StreamHandle(new ByteArrayInputStream(bytes), bytes.length));
    }

    private NotesService.NoteImageReference visible(String key, String mimeType) {
        NotesService.NoteImageReference reference = new NotesService.NoteImageReference(key, mimeType);
        lenient().when(service.resolveImage(eq(viewerId), eq(noteId))).thenReturn(reference);
        return reference;
    }

    @Test
    public void fullSizeRequestWithoutOrWithBlankWidthKeepsExistingResponseSemantics() throws Exception {
        byte[] original = NotesImageVariantFixtures.pngWithTransparency(800, 600);
        when(service.openImage(viewerId, noteId))
                .thenAnswer(inv -> content("image/png", original));

        for (String widthParam : new String[] {null, "", "   "}) {
            ResponseEntity<Resource> response = controller.image(
                    new JwtPrincipal(viewerId), noteId, widthParam, null);

            assertThat(response.getStatusCode().value()).isEqualTo(200);
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
            assertThat(response.getHeaders().getETag()).isNull();
            assertThat(response.getHeaders().getCacheControl()).contains("no-store");
            assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).isEqualTo("inline");
            MockHttpServletResponse drained = drain(response);
            assertThat(drained.getContentAsByteArray()).isEqualTo(original);
            assertThat(drained.getContentLength()).isEqualTo(original.length);
            assertThat(drained.getHeader("ETag")).isNull();
        }
        verify(service, times(3)).openImage(viewerId, noteId);
        verify(service, never()).resolveImage(any(), any());
        verify(service, never()).readImageBytes(any(), anyLong());
        assertThat(variantService.cachedEntryCount()).isZero();
    }

    @Test
    public void variantRequestsRenderAllowlistedWidthsWithStrongEtagAndNoStoreHeaders() throws Exception {
        byte[] original = NotesImageVariantFixtures.jpeg(1080, 1350);
        visible(JPEG_KEY, "image/jpeg");
        when(service.readImageBytes(any(), eq((long) NotesService.MAX_NOTE_IMAGE_BYTES)))
                .thenReturn(Optional.of(original));

        for (int width : new int[] {320, 640, 960}) {
            ResponseEntity<Resource> response = controller.image(
                    new JwtPrincipal(viewerId), noteId, String.valueOf(width), null);

            assertThat(response.getStatusCode().value()).as("width %d", width).isEqualTo(200);
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
            assertThat(response.getHeaders().getETag())
                    .isEqualTo("\"" + JPEG_KEY + "-w" + width + "-v1\"");
            assertThat(response.getHeaders().getCacheControl())
                    .contains("no-store").doesNotContain("max-age").doesNotContain("immutable");
            assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).isEqualTo("inline");
            MockHttpServletResponse drained = drain(response);
            byte[] body = drained.getContentAsByteArray();
            assertThat(drained.getContentType()).isEqualTo("image/jpeg");
            assertThat(drained.getContentLength()).isEqualTo(body.length);
            assertThat(response.getHeaders().getContentLength()).isEqualTo(body.length);
            assertThat(body.length).isLessThan(original.length);
            BufferedImage decoded = NotesImageVariantFixtures.decode(body);
            assertThat(decoded.getWidth()).isEqualTo(width);
            assertThat(decoded.getHeight()).isEqualTo(Math.round(1350f * width / 1080f));
            assertThat(drained.getHeader("ETag")).isEqualTo("\"" + JPEG_KEY + "-w" + width + "-v1\"");
        }
        verify(service, times(3)).resolveImage(viewerId, noteId);
        verify(service, times(3)).readImageBytes(any(), anyLong());
        verify(service, never()).openImage(any(NotesService.NoteImageReference.class));
        assertThat(variantService.cachedEntryCount()).isEqualTo(3);
    }

    @Test
    public void variantRendersPngSourceAsFlattenedJpeg() throws Exception {
        byte[] original = NotesImageVariantFixtures.pngWithTransparency(800, 600);
        visible(PNG_KEY, "image/png");
        when(service.readImageBytes(any(), anyLong())).thenReturn(Optional.of(original));

        ResponseEntity<Resource> response = controller.image(
                new JwtPrincipal(viewerId), noteId, "640", null);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"" + PNG_KEY + "-w640-v1\"");
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        BufferedImage decoded = NotesImageVariantFixtures.decode(drain(response).getContentAsByteArray());
        assertThat(decoded.getWidth()).isEqualTo(640);
        assertThat(decoded.getHeight()).isEqualTo(480);
        int flattened = decoded.getRGB(20, 20);
        assertThat((flattened >> 16) & 0xff).isGreaterThan(225);
        assertThat((flattened >> 8) & 0xff).isGreaterThan(225);
        assertThat(flattened & 0xff).isGreaterThan(225);
    }

    @Test
    public void variantIfNoneMatchReturns304BeforeStorageReadOrRender() throws Exception {
        visible(JPEG_KEY, "image/jpeg");
        lenient().when(service.readImageBytes(any(), anyLong()))
                .thenThrow(new AssertionError("storage must not be read for a 304"));
        String variantEtag = "\"" + JPEG_KEY + "-w640-v1\"";

        for (String headerValue : new String[] {variantEtag, "W/" + variantEtag, "\"other\", " + variantEtag}) {
            ResponseEntity<Resource> response = controller.image(
                    new JwtPrincipal(viewerId), noteId, "640", headerValue);

            assertThat(response.getStatusCode().value()).as("If-None-Match %s", headerValue).isEqualTo(304);
            assertThat(response.getHeaders().getETag()).as("If-None-Match %s", headerValue)
                    .isEqualTo(variantEtag);
            assertThat(response.getHeaders().getCacheControl()).as("If-None-Match %s", headerValue)
                    .contains("no-store").doesNotContain("max-age");
            assertThat(response.getHeaders().getFirst("X-Content-Type-Options"))
                    .isEqualTo("nosniff");
            assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION))
                    .isEqualTo("inline");
            assertThat(response.getBody()).as("If-None-Match %s", headerValue).isNull();
            assertThat(response.getHeaders().getContentLength()).isLessThanOrEqualTo(0L);
        }
        verify(service, times(3)).resolveImage(viewerId, noteId);
        verify(service, never()).readImageBytes(any(), anyLong());
        verify(service, never()).openImage(any(NotesService.NoteImageReference.class));
        assertThat(variantService.cachedEntryCount()).isZero();
    }

    @Test
    public void variantWildcardIfNoneMatchRendersBefore304AndReturnsTheRealVariantEtag() throws Exception {
        byte[] original = NotesImageVariantFixtures.jpeg(1080, 1350);
        visible(JPEG_KEY, "image/jpeg");
        when(service.readImageBytes(any(), anyLong())).thenReturn(Optional.of(original));
        String variantEtag = "\"" + JPEG_KEY + "-w640-v1\"";

        // B-2 regression: `*` must only 304 once the variant actually exists.
        ResponseEntity<Resource> first = controller.image(
                new JwtPrincipal(viewerId), noteId, "640", "*");
        assertThat(first.getStatusCode().value()).isEqualTo(304);
        assertThat(first.getHeaders().getETag()).isEqualTo(variantEtag);
        assertThat(first.getHeaders().getCacheControl()).contains("no-store");
        assertThat(first.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(first.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).isEqualTo("inline");
        assertThat(first.getBody()).isNull();
        verify(service, times(1)).readImageBytes(any(), anyLong());
        assertThat(variantService.cachedEntryCount()).isEqualTo(1);

        // Subsequent wildcard/list requests hit the rendered variant cache.
        ResponseEntity<Resource> second = controller.image(
                new JwtPrincipal(viewerId), noteId, "640", "\"other\", *");
        assertThat(second.getStatusCode().value()).isEqualTo(304);
        assertThat(second.getHeaders().getETag()).isEqualTo(variantEtag);
        verify(service, times(1)).readImageBytes(any(), anyLong());
        verify(service, never()).openImage(any(NotesService.NoteImageReference.class));
    }

    @Test
    public void variantWildcardIfNoneMatchFallsBackToFullSizeWhenVariantCannotBeRendered() throws Exception {
        // Narrow PNG (source width <= target): no upscale → original bytes, no ETag.
        byte[] narrowPng = NotesImageVariantFixtures.flatPng(200, 120);
        UUID narrowNote = UUID.randomUUID();
        NotesService.NoteImageReference narrowRef = new NotesService.NoteImageReference(PNG_KEY, "image/png");
        when(service.resolveImage(viewerId, narrowNote)).thenReturn(narrowRef);
        when(service.readImageBytes(eq(narrowRef), anyLong())).thenReturn(Optional.of(narrowPng));
        when(service.openImage(narrowRef)).thenAnswer(inv -> content("image/png", narrowPng));
        for (String validator : new String[] {"*", "\"other\", *"}) {
            ResponseEntity<Resource> response = controller.image(
                    new JwtPrincipal(viewerId), narrowNote, "320", validator);

            assertThat(response.getStatusCode().value()).as("validator %s", validator).isEqualTo(200);
            assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
            assertThat(response.getHeaders().getETag()).as("validator %s", validator).isNull();
            assertThat(response.getHeaders().getCacheControl()).contains("no-store");
            assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
            assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).isEqualTo("inline");
            assertThat(drain(response).getContentAsByteArray()).isEqualTo(narrowPng);
        }
        verify(service, times(2)).readImageBytes(eq(narrowRef), anyLong());
        verify(service, times(2)).openImage(narrowRef);
        assertThat(variantService.cachedEntryCount()).isZero();

        // Corrupt JPEG: bounded read happens, encode fails, original bytes win.
        byte[] corrupt = new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x00, 0x01, 0x02};
        UUID corruptNote = UUID.randomUUID();
        NotesService.NoteImageReference corruptRef = new NotesService.NoteImageReference(JPEG_KEY, "image/jpeg");
        when(service.resolveImage(viewerId, corruptNote)).thenReturn(corruptRef);
        when(service.readImageBytes(eq(corruptRef), anyLong())).thenReturn(Optional.of(corrupt));
        when(service.openImage(corruptRef)).thenAnswer(inv -> content("image/jpeg", corrupt));
        ResponseEntity<Resource> corruptResponse = controller.image(
                new JwtPrincipal(viewerId), corruptNote, "640", "*");
        assertThat(corruptResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(corruptResponse.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(corruptResponse.getHeaders().getETag()).isNull();
        assertThat(drain(corruptResponse).getContentAsByteArray()).isEqualTo(corrupt);
        verify(service, times(1)).readImageBytes(eq(corruptRef), anyLong());
        verify(service, times(1)).openImage(corruptRef);
        assertThat(variantService.cachedEntryCount()).isZero();

        // Unreadable/oversized source: empty bounded read, original is served.
        UUID unreadableNote = UUID.randomUUID();
        NotesService.NoteImageReference unreadableRef = new NotesService.NoteImageReference(
                "notes/55555555-5555-4555-8555-555555555555.jpg", "image/jpeg");
        when(service.resolveImage(viewerId, unreadableNote)).thenReturn(unreadableRef);
        when(service.readImageBytes(eq(unreadableRef), anyLong())).thenReturn(Optional.empty());
        when(service.openImage(unreadableRef)).thenAnswer(inv -> content("image/jpeg", corrupt));
        ResponseEntity<Resource> unreadableResponse = controller.image(
                new JwtPrincipal(viewerId), unreadableNote, "320", "*");
        assertThat(unreadableResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(unreadableResponse.getHeaders().getETag()).isNull();
        assertThat(drain(unreadableResponse).getContentAsByteArray()).isEqualTo(corrupt);
        verify(service, times(1)).readImageBytes(eq(unreadableRef), anyLong());
        verify(service, times(1)).openImage(unreadableRef);

        // WebP keys skip the variant path entirely before any read or validator check.
        UUID webpNote = UUID.randomUUID();
        NotesService.NoteImageReference webpRef = new NotesService.NoteImageReference(WEBP_KEY, "image/webp");
        byte[] webp = NotesImageVariantFixtures.webp();
        when(service.resolveImage(viewerId, webpNote)).thenReturn(webpRef);
        when(service.openImage(webpRef)).thenAnswer(inv -> content("image/webp", webp));
        ResponseEntity<Resource> webpResponse = controller.image(
                new JwtPrincipal(viewerId), webpNote, "640", "*");
        assertThat(webpResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(webpResponse.getHeaders().getETag()).isNull();
        assertThat(drain(webpResponse).getContentAsByteArray()).isEqualTo(webp);
        verify(service, never()).readImageBytes(eq(webpRef), anyLong());
    }

    @Test
    public void variantExplicitValidatorStill304PreRenderWhenCombinedWithWildcard() {
        visible(PNG_KEY, "image/png");
        String variantEtag = "\"" + PNG_KEY + "-w320-v1\"";

        ResponseEntity<Resource> response = controller.image(
                new JwtPrincipal(viewerId), noteId, "320", "\"other\", " + variantEtag + ", *");

        assertThat(response.getStatusCode().value()).isEqualTo(304);
        assertThat(response.getHeaders().getETag()).isEqualTo(variantEtag);
        assertThat(response.getBody()).isNull();
        verify(service, never()).readImageBytes(any(), anyLong());
        verify(service, never()).openImage(any(NotesService.NoteImageReference.class));
    }

    @Test
    public void variantIfNoneMatchWithDifferentTagStillRenders() throws Exception {
        byte[] original = NotesImageVariantFixtures.jpeg(1080, 1350);
        visible(JPEG_KEY, "image/jpeg");
        when(service.readImageBytes(any(), anyLong())).thenReturn(Optional.of(original));

        ResponseEntity<Resource> response = controller.image(
                new JwtPrincipal(viewerId), noteId, "320", "\"notes/other.jpg-w320-v1\"");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"" + JPEG_KEY + "-w320-v1\"");
        assertThat(drain(response).getContentAsByteArray()).isNotEmpty();
    }

    @Test
    public void variantRejectsInvalidWidthsAfterAuthenticationBeforeVisibilityLookup() {
        ApiException unauthenticated = catchThrowableOfType(ApiException.class,
                () -> controller.image(null, noteId, "480", null));
        assertThat(unauthenticated.getCode()).isEqualTo(ApiErrorCode.UNAUTHORIZED);

        for (String invalid : List.of("0", "-320", "160", "480", "641", "1080", "320px", "abc", "320.0")) {
            ApiException error = catchThrowableOfType(ApiException.class,
                    () -> controller.image(new JwtPrincipal(viewerId), noteId, invalid, null));
            assertThat(error).as("width %s", invalid).isNotNull();
            assertThat(error.getCode()).as("width %s", invalid).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
            assertThat(error.getHttpStatus()).isEqualTo(400);
            assertThat(error.getMessage()).contains("320, 640, 960");
        }
        verify(service, never()).resolveImage(any(), any());
        verify(service, never()).openImage(any(), any());
        verify(service, never()).readImageBytes(any(), anyLong());
    }

    @Test
    public void variantResolvesVisibilityBeforeCacheOrRenderAndNeverLeaksAcrossUsers() throws Exception {
        byte[] original = NotesImageVariantFixtures.jpeg(1080, 1350);
        visible(JPEG_KEY, "image/jpeg");
        when(service.readImageBytes(any(), anyLong())).thenReturn(Optional.of(original));
        when(service.resolveImage(otherViewerId, noteId))
                .thenThrow(ApiException.of(ApiErrorCode.NOTE_UNAVAILABLE));

        ApiException unauthenticated = catchThrowableOfType(ApiException.class,
                () -> controller.image(null, noteId, "320", null));
        assertThat(unauthenticated.getCode()).isEqualTo(ApiErrorCode.UNAUTHORIZED);

        ResponseEntity<Resource> first = controller.image(new JwtPrincipal(viewerId), noteId, "320", null);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        byte[] firstBody = drain(first).getContentAsByteArray();

        ApiException denied = catchThrowableOfType(ApiException.class,
                () -> controller.image(new JwtPrincipal(otherViewerId), noteId, "320", null));
        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.NOTE_UNAVAILABLE);
        assertThat(denied.getHttpStatus()).isEqualTo(404);

        ResponseEntity<Resource> second = controller.image(new JwtPrincipal(viewerId), noteId, "320", null);
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        assertThat(drain(second).getContentAsByteArray()).isEqualTo(firstBody);

        verify(service, times(2)).resolveImage(viewerId, noteId);
        verify(service, times(1)).resolveImage(otherViewerId, noteId);
        verify(service, times(1)).readImageBytes(any(), anyLong());
        assertThat(variantService.cachedEntryCount()).isEqualTo(1);
    }

    @Test
    public void variantFallsBackToFullSizeForWebpCorruptNarrowAndUnreadableSources() throws Exception {
        byte[] webp = NotesImageVariantFixtures.webp();
        NotesService.NoteImageReference webpRef = visible(WEBP_KEY, "image/webp");
        when(service.openImage(webpRef)).thenAnswer(inv -> content("image/webp", webp));
        ResponseEntity<Resource> webpResponse = controller.image(
                new JwtPrincipal(viewerId), noteId, "640", null);
        assertThat(webpResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(webpResponse.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType("image/webp"));
        assertThat(webpResponse.getHeaders().getETag()).isNull();
        assertThat(webpResponse.getHeaders().getCacheControl()).contains("no-store");
        assertThat(drain(webpResponse).getContentAsByteArray()).isEqualTo(webp);
        verify(service, never()).readImageBytes(any(), anyLong());
        assertThat(variantService.cachedEntryCount()).isZero();

        // Corrupt JPEG: bounded read happens, encode fails, full-size stream is served and not cached.
        byte[] corrupt = new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x00, 0x01, 0x02};
        UUID corruptNote = UUID.randomUUID();
        NotesService.NoteImageReference corruptRef = new NotesService.NoteImageReference(JPEG_KEY, "image/jpeg");
        when(service.resolveImage(viewerId, corruptNote)).thenReturn(corruptRef);
        when(service.readImageBytes(eq(corruptRef), anyLong())).thenReturn(Optional.of(corrupt));
        when(service.openImage(corruptRef)).thenAnswer(inv -> content("image/jpeg", corrupt));
        for (int attempt = 0; attempt < 2; attempt++) {
            ResponseEntity<Resource> corruptResponse = controller.image(
                    new JwtPrincipal(viewerId), corruptNote, "640", null);
            assertThat(corruptResponse.getStatusCode().value()).isEqualTo(200);
            assertThat(corruptResponse.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
            assertThat(corruptResponse.getHeaders().getETag()).isNull();
            assertThat(corruptResponse.getHeaders().getCacheControl()).contains("no-store");
            assertThat(drain(corruptResponse).getContentAsByteArray()).isEqualTo(corrupt);
        }
        verify(service, times(2)).readImageBytes(eq(corruptRef), anyLong());
        verify(service, times(2)).openImage(corruptRef);
        assertThat(variantService.cachedEntryCount()).isZero();

        // Narrow JPEG: no upscale, original bytes are served.
        byte[] narrow = NotesImageVariantFixtures.jpeg(480, 600);
        UUID narrowNote = UUID.randomUUID();
        NotesService.NoteImageReference narrowRef = new NotesService.NoteImageReference(
                "notes/44444444-4444-4444-8444-444444444444.jpg", "image/jpeg");
        when(service.resolveImage(viewerId, narrowNote)).thenReturn(narrowRef);
        when(service.readImageBytes(eq(narrowRef), anyLong())).thenReturn(Optional.of(narrow));
        when(service.openImage(narrowRef)).thenAnswer(inv -> content("image/jpeg", narrow));
        ResponseEntity<Resource> narrowResponse = controller.image(
                new JwtPrincipal(viewerId), narrowNote, "640", null);
        assertThat(narrowResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(narrowResponse.getHeaders().getETag()).isNull();
        assertThat(drain(narrowResponse).getContentAsByteArray()).isEqualTo(narrow);
        verify(service, times(1)).openImage(narrowRef);

        // Unreadable/oversized source: no bytes returned, full-size stream is served.
        UUID unreadableNote = UUID.randomUUID();
        NotesService.NoteImageReference unreadableRef = new NotesService.NoteImageReference(
                "notes/55555555-5555-4555-8555-555555555555.jpg", "image/jpeg");
        when(service.resolveImage(viewerId, unreadableNote)).thenReturn(unreadableRef);
        when(service.readImageBytes(eq(unreadableRef), anyLong())).thenReturn(Optional.empty());
        when(service.openImage(unreadableRef)).thenAnswer(inv -> content("image/jpeg", narrow));
        ResponseEntity<Resource> unreadableResponse = controller.image(
                new JwtPrincipal(viewerId), unreadableNote, "320", null);
        assertThat(unreadableResponse.getStatusCode().value()).isEqualTo(200);
        assertThat(unreadableResponse.getHeaders().getETag()).isNull();
        assertThat(drain(unreadableResponse).getContentAsByteArray()).isEqualTo(narrow);
    }
}
