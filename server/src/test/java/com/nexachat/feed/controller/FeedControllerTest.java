package com.nexachat.feed.controller;

import com.nexachat.attachment.exception.RangeNotSatisfiableException;
import com.nexachat.attachment.support.SizedInputStreamResource;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.dto.PresignUploadDto;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.social.service.SocialSettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.feed.FeedImageVariantFixtures;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.feed.service.FeedImageVariantService;
import com.nexachat.feed.service.FeedService;
import com.nexachat.feed.service.FollowService;
import com.nexachat.feed.support.FeedStore;
public class FeedControllerTest {

    private final FeedService feedService = mock(FeedService.class);
    private final FeedImageService imageService = mock(FeedImageService.class);
    private final SocialSettingsService socialSettings = mock(SocialSettingsService.class);
    private final FollowService followService = mock(FollowService.class);
    private final FeedController controller = new FeedController(
            feedService, imageService, socialSettings, followService);
    private final UUID viewerId = UUID.randomUUID();

    private static MockHttpServletResponse drain(ResponseEntity<Resource> response) throws IOException {
        MockHttpServletResponse servletResponse = new MockHttpServletResponse();
        servletResponse.setStatus(response.getStatusCode().value());
        response.getHeaders().forEach((name, values) ->
                values.forEach(value -> servletResponse.addHeader(name, value)));
        new ResourceHttpMessageConverter().write(
                response.getBody(),
                response.getHeaders().getContentType(),
                new ServletServerHttpResponse(servletResponse));
        return servletResponse;
    }

    @Test
    public void videoWithoutRangeReturns200WithAcceptRangesAndLength() throws Exception {
        UUID videoId = UUID.randomUUID();
        byte[] bytes = "0123456789".getBytes(StandardCharsets.US_ASCII);
        FeedStore.ImageRow row = new FeedStore.ImageRow(
                videoId, viewerId, "feed/v.mp4", "video/mp4", bytes.length, null, null, java.time.Instant.EPOCH, "EVERYONE");
        when(imageService.loadVideoMetadata(viewerId, videoId)).thenReturn(row);
        when(imageService.openAuthorized(row)).thenReturn(new FeedImageService.ImageContent(
                row, new StorageService.StreamHandle(new ByteArrayInputStream(bytes), bytes.length)));

        ResponseEntity<Resource> response = controller.video(new JwtPrincipal(viewerId), videoId, null, null);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        MockHttpServletResponse drained = drain(response);
        assertThat(drained.getHeader("Accept-Ranges")).isEqualTo("bytes");
        assertThat(drained.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(drained.getHeader("Cache-Control")).contains("max-age=604800");
        assertThat(drained.getHeader("ETag")).isEqualTo("\"" + videoId + "\"");
        assertThat(drained.getContentLength()).isEqualTo(bytes.length);
        assertThat(drained.getContentAsByteArray()).containsExactly(bytes);
        verify(imageService, never()).openAuthorizedVideoRange(any(), anyString());
    }

    @Test
    public void videoWithRangeReturns206WithoutOpeningFullStream() throws Exception {
        UUID videoId = UUID.randomUUID();
        byte[] slice = "2345".getBytes(StandardCharsets.US_ASCII);
        FeedStore.ImageRow row = new FeedStore.ImageRow(
                videoId, viewerId, "feed/v.mp4", "video/mp4", 10L, null, null, java.time.Instant.EPOCH, "EVERYONE");
        when(imageService.loadVideoMetadata(viewerId, videoId)).thenReturn(row);
        when(imageService.openAuthorizedVideoRange(row, "bytes=2-5"))
                .thenReturn(new FeedImageService.VideoRangeContent(
                        row,
                        new StorageService.StreamHandle(new ByteArrayInputStream(slice), 10L),
                        2L, 5L, 4L, 10L));

        ResponseEntity<Resource> response = controller.video(
                new JwtPrincipal(viewerId), videoId, "bytes=2-5", null);

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        MockHttpServletResponse drained = drain(response);
        assertThat(drained.getHeader("Accept-Ranges")).isEqualTo("bytes");
        assertThat(drained.getHeader("Content-Range")).isEqualTo("bytes 2-5/10");
        assertThat(drained.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(drained.getHeader("Cache-Control")).contains("max-age=604800");
        assertThat(drained.getContentLength()).isEqualTo(4);
        assertThat(drained.getContentAsByteArray()).containsExactly(slice);
        verify(imageService, never()).openAuthorized(any());
    }

    @Test
    public void videoWithInvalidRangePropagates416() {
        UUID videoId = UUID.randomUUID();
        FeedStore.ImageRow row = new FeedStore.ImageRow(
                videoId, viewerId, "feed/v.mp4", "video/mp4", 10L, null, null, java.time.Instant.EPOCH, "EVERYONE");
        when(imageService.loadVideoMetadata(viewerId, videoId)).thenReturn(row);
        when(imageService.openAuthorizedVideoRange(row, "bytes=99-100"))
                .thenThrow(new RangeNotSatisfiableException(10L, "Requested range not satisfiable"));

        RangeNotSatisfiableException ex = catchThrowableOfType(RangeNotSatisfiableException.class,
                () -> controller.video(new JwtPrincipal(viewerId), videoId, "bytes=99-100", null));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RANGE_NOT_SATISFIABLE);
        assertThat(ex.getSizeBytes()).isEqualTo(10L);
        verify(imageService, never()).openAuthorized(any());
    }

    @Test
    public void uploadImageAndVideoRejectDuplicateOrMissingFileParts() {
        List<MultipartFile> two = List.of(
                new MockMultipartFile("file", "a.png", "image/png", new byte[] {1}),
                new MockMultipartFile("file", "b.png", "image/png", new byte[] {2}));

        ApiException imgEx = catchThrowableOfType(ApiException.class,
                () -> controller.uploadImage(new JwtPrincipal(viewerId), two, null, null));
        assertThat(imgEx.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(imageService, never()).upload(any(), any(), any(), any());

        when(socialSettings.isVideoUploadsEnabled()).thenReturn(true);
        ApiException vidEx = catchThrowableOfType(ApiException.class,
                () -> controller.uploadVideo(new JwtPrincipal(viewerId), two));
        assertThat(vidEx.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(imageService, never()).uploadVideo(any(), any());

        when(socialSettings.isVideoUploadsEnabled()).thenReturn(false);
        ApiException disabledEx = catchThrowableOfType(ApiException.class,
                () -> controller.uploadVideo(new JwtPrincipal(viewerId), two));
        assertThat(disabledEx.getCode()).isEqualTo(ApiErrorCode.SOCIAL_FEATURE_DISABLED);
    }

    @Test
    public void imageReturns200WithSizedResourceExactContentLengthAndBytes() throws Exception {
        UUID imageId = UUID.randomUUID();
        byte[] bytes = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A};
        FeedStore.ImageRow row = new FeedStore.ImageRow(
                imageId, viewerId, "feed/i.png", "image/png", bytes.length, 16, 16, java.time.Instant.EPOCH, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(row);
        when(imageService.openAuthorized(row)).thenReturn(new FeedImageService.ImageContent(
                row, new StorageService.StreamHandle(new ByteArrayInputStream(bytes), bytes.length)));

        ResponseEntity<Resource> response = controller.image(new JwtPrincipal(viewerId), imageId, null);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getBody()).isInstanceOf(SizedInputStreamResource.class);
        MockHttpServletResponse drained = drain(response);
        assertThat(drained.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(drained.getHeader("Cache-Control")).contains("private");
        assertThat(drained.getContentLength()).isEqualTo(bytes.length);
        assertThat(drained.getContentAsByteArray()).containsExactly(bytes);
    }

    @Test
    public void imageAndVideoIfNoneMatchReturn304WithoutOpeningStorageStreams() {
        UUID imageId = UUID.randomUUID();
        FeedStore.ImageRow imageRow = new FeedStore.ImageRow(
                imageId, viewerId, "feed/i.png", "image/png", 8L, 16, 16, java.time.Instant.EPOCH, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(imageRow);
        String imageEtag = "\"" + imageId + "\"";

        ResponseEntity<Resource> imageResponse = controller.image(
                new JwtPrincipal(viewerId), imageId, imageEtag);

        assertThat(imageResponse.getStatusCode().value()).isEqualTo(304);
        assertThat(imageResponse.getHeaders().getETag()).isEqualTo(imageEtag);
        assertThat(imageResponse.getHeaders().getCacheControl()).contains("max-age=604800");
        assertThat(imageResponse.getBody()).isNull();

        UUID videoId = UUID.randomUUID();
        FeedStore.ImageRow videoRow = new FeedStore.ImageRow(
                videoId, viewerId, "feed/v.mp4", "video/mp4", 10L, null, null, java.time.Instant.EPOCH, "EVERYONE");
        when(imageService.loadVideoMetadata(viewerId, videoId)).thenReturn(videoRow);
        String videoEtag = "\"" + videoId + "\"";

        ResponseEntity<Resource> videoResponse = controller.video(
                new JwtPrincipal(viewerId), videoId, null, videoEtag);

        assertThat(videoResponse.getStatusCode().value()).isEqualTo(304);
        assertThat(videoResponse.getHeaders().getETag()).isEqualTo(videoEtag);
        assertThat(videoResponse.getHeaders().getCacheControl()).contains("max-age=604800");
        assertThat(videoResponse.getBody()).isNull();
        verify(imageService, never()).openAuthorized(any());
        verify(imageService, never()).openAuthorizedVideoRange(any(), anyString());
    }

    @Test
    public void presignAndFinalizeMediaPassSocialVideoFlag() {
        when(socialSettings.isVideoUploadsEnabled()).thenReturn(true);
        var presignReq = new PresignUploadDto.PresignFeedMediaRequest("video/mp4", 2048L, null, null);
        var presignResp = PresignUploadDto.PresignUploadResponse.direct(
                UUID.randomUUID(), "https://s3.example/v", java.util.Map.of("Content-Type", "video/mp4"),
                "tok", java.time.Instant.now().plusSeconds(300));
        when(imageService.presignMedia(viewerId, presignReq, true)).thenReturn(presignResp);

        var got = controller.presignMedia(new JwtPrincipal(viewerId), presignReq);
        assertThat(got.uploadId()).isEqualTo(presignResp.uploadId());

        UUID mediaId = UUID.randomUUID();
        var finReq = new PresignUploadDto.FinalizeUploadRequest("tok");
        var finResp = PresignUploadDto.FeedMediaFinalizeResponse.forVideo(
                mediaId, "/api/v1/feed/videos/" + mediaId, "video/mp4");
        when(imageService.finalizePresignedMedia(viewerId, mediaId, finReq, true)).thenReturn(finResp);

        var finGot = controller.finalizeMedia(new JwtPrincipal(viewerId), mediaId, finReq);
        assertThat(finGot.videoId()).isEqualTo(mediaId);
    }

    @Test
    public void followEndpointsDelegateToFollowServiceAndListPassesFollowingFlag() {
        UUID authorId = UUID.randomUUID();
        var followStatus = new com.nexachat.feed.dto.FollowStatusResponse(true, 4L, 2L);
        var unfollowStatus = new com.nexachat.feed.dto.FollowStatusResponse(false, 3L, 2L);
        var followList = new com.nexachat.feed.dto.FollowListResponse(List.of(), null);
        when(followService.follow(viewerId, authorId)).thenReturn(followStatus);
        when(followService.unfollow(viewerId, authorId)).thenReturn(unfollowStatus);
        when(followService.followers(viewerId, authorId, 10, "c1")).thenReturn(followList);
        when(followService.following(viewerId, authorId, 10, "c2")).thenReturn(followList);

        assertThat(controller.followAuthor(new JwtPrincipal(viewerId), authorId)).isEqualTo(followStatus);
        assertThat(controller.unfollowAuthor(new JwtPrincipal(viewerId), authorId)).isEqualTo(unfollowStatus);
        assertThat(controller.authorFollowers(new JwtPrincipal(viewerId), authorId, 10, "c1")).isEqualTo(followList);
        assertThat(controller.authorFollowing(new JwtPrincipal(viewerId), authorId, 10, "c2")).isEqualTo(followList);

        controller.list(new JwtPrincipal(viewerId), 12, null, null, null, FeedController.MediaFilter.SHORT_VIDEO, true);
        verify(feedService).list(viewerId, 12, null, null, null, true, true);
    }

    private FeedController variantController(FeedImageVariantService variantService) {
        return new FeedController(feedService, imageService, socialSettings, followService, variantService);
    }

    private static FeedStore.ImageRow imageRow(UUID imageId, UUID ownerId, String mimeType, int sizeBytes,
                                               Integer width, Integer height, String audience) {
        return new FeedStore.ImageRow(imageId, ownerId, "feed/image", mimeType, sizeBytes, width, height,
                java.time.Instant.EPOCH, audience);
    }

    @Test
    public void imageVariant640ReturnsResizedJpegWithStrongEtagAndCacheHeaders() throws Exception {
        UUID imageId = UUID.randomUUID();
        byte[] original = FeedImageVariantFixtures.jpeg(1080, 1350);
        FeedStore.ImageRow row = imageRow(imageId, viewerId, "image/jpeg", original.length,
                1080, 1350, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(row);
        when(imageService.openAuthorized(row)).thenAnswer(inv -> FeedImageVariantFixtures.content(row, original));
        FeedController controller = variantController(new FeedImageVariantService());
        String variantEtag = "\"" + imageId + "-w640-v1\"";

        // The original validator must not match the variant representation.
        ResponseEntity<Resource> response = controller.image(
                new JwtPrincipal(viewerId), imageId, "640", "\"" + imageId + "\"");

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getETag()).isEqualTo(variantEtag);
        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(response.getHeaders().getFirst("X-Content-Type-Options")).isEqualTo("nosniff");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).isEqualTo("inline");
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        MockHttpServletResponse drained = drain(response);
        assertThat(drained.getContentType()).isEqualTo("image/jpeg");
        byte[] body = drained.getContentAsByteArray();
        assertThat(body.length).isLessThan(original.length);
        assertThat(drained.getContentLength()).isEqualTo(body.length);
        assertThat(drained.getHeader("ETag")).isEqualTo(variantEtag);
        assertThat(drained.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
        BufferedImage decoded = FeedImageVariantFixtures.decode(body);
        assertThat(decoded.getWidth()).isEqualTo(640);
        assertThat(decoded.getHeight()).isEqualTo(800);
    }

    @Test
    public void imageVariantIfNoneMatchReturns304BeforeOpeningStorage() {
        UUID imageId = UUID.randomUUID();
        FeedStore.ImageRow row = imageRow(imageId, viewerId, "image/jpeg", 1000, 1080, 1350, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(row);
        FeedController controller = variantController(new FeedImageVariantService());
        String variantEtag = "\"" + imageId + "-w640-v1\"";

        ResponseEntity<Resource> response = controller.image(
                new JwtPrincipal(viewerId), imageId, "640", "W/" + variantEtag);

        assertThat(response.getStatusCode().value()).isEqualTo(304);
        assertThat(response.getHeaders().getETag()).isEqualTo(variantEtag);
        assertThat(response.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        assertThat(response.getBody()).isNull();
        verify(imageService).loadImageMetadata(viewerId, imageId);
        verify(imageService, never()).openAuthorized(any());
    }

    @Test
    public void imageVariantWildcardIfNoneMatchRendersBefore304WithRealVariantEtag() throws Exception {
        UUID imageId = UUID.randomUUID();
        byte[] original = FeedImageVariantFixtures.jpeg(1080, 1350);
        FeedStore.ImageRow row = imageRow(imageId, viewerId, "image/jpeg", original.length,
                1080, 1350, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(row);
        when(imageService.openAuthorized(row)).thenAnswer(inv -> FeedImageVariantFixtures.content(row, original));
        FeedController controller = variantController(new FeedImageVariantService());
        String variantEtag = "\"" + imageId + "-w640-v1\"";

        ResponseEntity<Resource> first = controller.image(new JwtPrincipal(viewerId), imageId, "640", "*");
        assertThat(first.getStatusCode().value()).isEqualTo(304);
        assertThat(first.getHeaders().getETag()).isEqualTo(variantEtag);
        assertThat(first.getHeaders().getCacheControl())
                .contains("max-age=604800").contains("private").contains("immutable");
        assertThat(first.getBody()).isNull();
        verify(imageService, times(1)).openAuthorized(row);

        ResponseEntity<Resource> second = controller.image(
                new JwtPrincipal(viewerId), imageId, "640", "\"other\", *");
        assertThat(second.getStatusCode().value()).isEqualTo(304);
        assertThat(second.getHeaders().getETag()).isEqualTo(variantEtag);
        verify(imageService, times(1)).openAuthorized(row);
    }

    @Test
    public void imageVariantWildcardIfNoneMatchOnNonRenderableSourceUsesOriginalValidator() throws Exception {
        UUID imageId = UUID.randomUUID();
        byte[] corrupt = new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x00, 0x01, 0x02};
        FeedStore.ImageRow row = imageRow(imageId, viewerId, "image/jpeg", corrupt.length,
                1080, 1350, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(row);
        when(imageService.openAuthorized(row))
                .thenAnswer(inv -> FeedImageVariantFixtures.content(row, corrupt));
        FeedController controller = variantController(new FeedImageVariantService());
        String variantEtag = "\"" + imageId + "-w640-v1\"";
        String originalEtag = "\"" + imageId + "\"";

        ResponseEntity<Resource> wildcard = controller.image(
                new JwtPrincipal(viewerId), imageId, "640", "*");
        assertThat(wildcard.getStatusCode().value()).isEqualTo(304);
        assertThat(wildcard.getHeaders().getETag()).isEqualTo(originalEtag).isNotEqualTo(variantEtag);
        assertThat(wildcard.getBody()).isNull();
        verify(imageService, times(1)).openAuthorized(row);

        ResponseEntity<Resource> full = controller.image(new JwtPrincipal(viewerId), imageId, "640", null);
        assertThat(full.getStatusCode().value()).isEqualTo(200);
        assertThat(full.getHeaders().getETag()).isEqualTo(originalEtag);
        assertThat(drain(full).getContentAsByteArray()).isEqualTo(corrupt);
        // Failed renders are not cached: the full request retries the bounded
        // render read once, then streams the original.
        verify(imageService, times(3)).openAuthorized(row);
    }

    @Test
    public void imageVariantRejectsWidthsOutsideAllowlistBeforeMetadataLookup() {
        UUID imageId = UUID.randomUUID();
        FeedController controller = variantController(new FeedImageVariantService());
        for (String bad : List.of("0", "641", "1080", "-640", "640px")) {
            ApiException error = catchThrowableOfType(ApiException.class,
                    () -> controller.image(new JwtPrincipal(viewerId), imageId, bad, null));
            assertThat(error).as("width %s", bad).isNotNull();
            assertThat(error.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        }
        verify(imageService, never()).loadImageMetadata(any(), any());
        verify(imageService, never()).openAuthorized(any());
    }

    @Test
    public void imageVariantChecksAuthenticationAndVisibilityOnEveryRequestEvenWhenCached() throws Exception {
        UUID imageId = UUID.randomUUID();
        UUID otherViewer = UUID.randomUUID();
        byte[] original = FeedImageVariantFixtures.jpeg(1080, 1350);
        FeedStore.ImageRow row = imageRow(imageId, viewerId, "image/jpeg", original.length,
                1080, 1350, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(row);
        when(imageService.loadImageMetadata(otherViewer, imageId))
                .thenThrow(ApiException.of(ApiErrorCode.FILE_NOT_FOUND));
        when(imageService.openAuthorized(row)).thenAnswer(inv -> FeedImageVariantFixtures.content(row, original));
        FeedController controller = variantController(new FeedImageVariantService());

        ApiException unauthenticated = catchThrowableOfType(ApiException.class,
                () -> controller.image(null, imageId, "640", null));
        assertThat(unauthenticated.getCode()).isEqualTo(ApiErrorCode.UNAUTHORIZED);

        ResponseEntity<Resource> first = controller.image(new JwtPrincipal(viewerId), imageId, "640", null);
        assertThat(first.getStatusCode().value()).isEqualTo(200);
        byte[] firstBody = drain(first).getContentAsByteArray();

        ApiException denied = catchThrowableOfType(ApiException.class,
                () -> controller.image(new JwtPrincipal(otherViewer), imageId, "640", null));
        assertThat(denied.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);

        ResponseEntity<Resource> second = controller.image(new JwtPrincipal(viewerId), imageId, "640", null);
        assertThat(second.getStatusCode().value()).isEqualTo(200);
        assertThat(drain(second).getContentAsByteArray()).isEqualTo(firstBody);

        verify(imageService, times(2)).loadImageMetadata(viewerId, imageId);
        verify(imageService, times(1)).loadImageMetadata(otherViewer, imageId);
        verify(imageService, times(1)).openAuthorized(row);
    }

    @Test
    public void imageVariantForRestrictedAudienceKeepsNoStoreCacheControl() throws Exception {
        UUID imageId = UUID.randomUUID();
        byte[] original = FeedImageVariantFixtures.jpeg(1080, 1350);
        FeedStore.ImageRow row = imageRow(imageId, viewerId, "image/jpeg", original.length,
                1080, 1350, "FRIENDS");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(row);
        when(imageService.openAuthorized(row)).thenAnswer(inv -> FeedImageVariantFixtures.content(row, original));
        FeedController controller = variantController(new FeedImageVariantService());

        ResponseEntity<Resource> response = controller.image(new JwtPrincipal(viewerId), imageId, "640", null);

        assertThat(response.getStatusCode().value()).isEqualTo(200);
        assertThat(response.getHeaders().getCacheControl())
                .contains("no-store").contains("private").doesNotContain("max-age");
        assertThat(response.getHeaders().getETag()).isEqualTo("\"" + imageId + "-w640-v1\"");
        assertThat(drain(response).getContentAsByteArray()).isNotEmpty();
    }

    @Test
    public void imageVariantFallsBackToOriginalForWebpCorruptNarrowAndLegacySources() throws Exception {
        FeedController controller = variantController(new FeedImageVariantService());

        UUID webpId = UUID.randomUUID();
        byte[] webp = FeedImageVariantFixtures.bytes("RIFFxxxxWEBPfake");
        FeedStore.ImageRow webpRow = imageRow(webpId, viewerId, "image/webp", webp.length,
                1080, 1350, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, webpId)).thenReturn(webpRow);
        when(imageService.openAuthorized(webpRow)).thenAnswer(inv -> FeedImageVariantFixtures.content(webpRow, webp));
        ResponseEntity<Resource> webpResponse = controller.image(new JwtPrincipal(viewerId), webpId, "640", null);
        assertThat(webpResponse.getHeaders().getETag()).isEqualTo("\"" + webpId + "\"");
        assertThat(webpResponse.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType("image/webp"));
        assertThat(drain(webpResponse).getContentAsByteArray()).isEqualTo(webp);
        verify(imageService, times(1)).openAuthorized(webpRow);

        UUID corruptId = UUID.randomUUID();
        byte[] corrupt = new byte[] {(byte) 0xff, (byte) 0xd8, (byte) 0xff, 0x00, 0x01, 0x02};
        FeedStore.ImageRow corruptRow = imageRow(corruptId, viewerId, "image/jpeg", corrupt.length,
                1080, 1350, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, corruptId)).thenReturn(corruptRow);
        when(imageService.openAuthorized(corruptRow))
                .thenAnswer(inv -> FeedImageVariantFixtures.content(corruptRow, corrupt));
        ResponseEntity<Resource> corruptResponse = controller.image(
                new JwtPrincipal(viewerId), corruptId, "640", null);
        assertThat(corruptResponse.getHeaders().getETag()).isEqualTo("\"" + corruptId + "\"");
        assertThat(corruptResponse.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(drain(corruptResponse).getContentAsByteArray()).isEqualTo(corrupt);
        verify(imageService, times(2)).openAuthorized(corruptRow);

        UUID narrowId = UUID.randomUUID();
        byte[] narrow = FeedImageVariantFixtures.jpeg(480, 600);
        FeedStore.ImageRow narrowRow = imageRow(narrowId, viewerId, "image/jpeg", narrow.length,
                480, 600, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, narrowId)).thenReturn(narrowRow);
        when(imageService.openAuthorized(narrowRow))
                .thenAnswer(inv -> FeedImageVariantFixtures.content(narrowRow, narrow));
        ResponseEntity<Resource> narrowResponse = controller.image(
                new JwtPrincipal(viewerId), narrowId, "640", null);
        assertThat(narrowResponse.getHeaders().getETag()).isEqualTo("\"" + narrowId + "\"");
        assertThat(drain(narrowResponse).getContentAsByteArray()).isEqualTo(narrow);
        verify(imageService, times(1)).openAuthorized(narrowRow);

        UUID legacyId = UUID.randomUUID();
        FeedStore.ImageRow legacyRow = imageRow(legacyId, viewerId, "image/jpeg", narrow.length,
                null, null, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, legacyId)).thenReturn(legacyRow);
        when(imageService.openAuthorized(legacyRow))
                .thenAnswer(inv -> FeedImageVariantFixtures.content(legacyRow, narrow));
        ResponseEntity<Resource> legacyResponse = controller.image(
                new JwtPrincipal(viewerId), legacyId, "640", null);
        assertThat(legacyResponse.getHeaders().getETag()).isEqualTo("\"" + legacyId + "\"");
        assertThat(drain(legacyResponse).getContentAsByteArray()).isEqualTo(narrow);
        verify(imageService, times(2)).openAuthorized(legacyRow);
    }

    @Test
    public void imageWithoutWidthOrWithBlankWidthServesOriginalUnchanged() throws Exception {
        UUID imageId = UUID.randomUUID();
        byte[] original = FeedImageVariantFixtures.jpeg(1080, 1350);
        FeedStore.ImageRow row = imageRow(imageId, viewerId, "image/jpeg", original.length,
                1080, 1350, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(row);
        when(imageService.openAuthorized(row)).thenAnswer(inv -> FeedImageVariantFixtures.content(row, original));
        FeedController controller = variantController(new FeedImageVariantService());

        ResponseEntity<Resource> noWidth = controller.image(new JwtPrincipal(viewerId), imageId, null);
        assertThat(noWidth.getHeaders().getETag()).isEqualTo("\"" + imageId + "\"");
        assertThat(noWidth.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(drain(noWidth).getContentAsByteArray()).isEqualTo(original);

        ResponseEntity<Resource> blank = controller.image(new JwtPrincipal(viewerId), imageId, "   ", null);
        assertThat(blank.getHeaders().getETag()).isEqualTo("\"" + imageId + "\"");
        assertThat(drain(blank).getContentAsByteArray()).isEqualTo(original);

        ResponseEntity<Resource> notModified = controller.image(
                new JwtPrincipal(viewerId), imageId, null, "\"" + imageId + "\"");
        assertThat(notModified.getStatusCode().value()).isEqualTo(304);
        assertThat(notModified.getBody()).isNull();
        verify(imageService, times(2)).openAuthorized(row);
    }

    @Test
    public void imageVariantForPngServesFlattenedJpeg() throws Exception {
        UUID imageId = UUID.randomUUID();
        byte[] original = FeedImageVariantFixtures.pngWithTransparency(800, 600);
        FeedStore.ImageRow row = imageRow(imageId, viewerId, "image/png", original.length,
                800, 600, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(row);
        when(imageService.openAuthorized(row)).thenAnswer(inv -> FeedImageVariantFixtures.content(row, original));
        FeedController controller = variantController(new FeedImageVariantService());

        ResponseEntity<Resource> response = controller.image(new JwtPrincipal(viewerId), imageId, "640", null);

        assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(response.getHeaders().getETag()).isEqualTo("\"" + imageId + "-w640-v1\"");
        byte[] body = drain(response).getContentAsByteArray();
        BufferedImage decoded = FeedImageVariantFixtures.decode(body);
        assertThat(decoded.getWidth()).isEqualTo(640);
        assertThat(decoded.getHeight()).isEqualTo(480);
        int pixel = decoded.getRGB(15, 15);
        assertThat((pixel >> 16) & 0xff).isGreaterThan(225);
        assertThat((pixel >> 8) & 0xff).isGreaterThan(225);
        assertThat(pixel & 0xff).isGreaterThan(225);
    }

}
