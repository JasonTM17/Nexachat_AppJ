package com.nexachat.feed;

import com.nexachat.attachment.RangeNotSatisfiableException;
import com.nexachat.attachment.SizedInputStreamResource;
import com.nexachat.attachment.StorageService;
import com.nexachat.attachment.dto.PresignUploadDto;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.social.SocialSettingsService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.ResourceHttpMessageConverter;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FeedControllerTest {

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
    void videoWithoutRangeReturns200WithAcceptRangesAndLength() throws Exception {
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
        assertThat(drained.getHeader("Cache-Control")).contains("max-age=3600");
        assertThat(drained.getHeader("ETag")).isEqualTo("\"" + videoId + "\"");
        assertThat(drained.getContentLength()).isEqualTo(bytes.length);
        assertThat(drained.getContentAsByteArray()).containsExactly(bytes);
        verify(imageService, never()).openAuthorizedVideoRange(any(), anyString());
    }

    @Test
    void videoWithRangeReturns206WithoutOpeningFullStream() throws Exception {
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
        assertThat(drained.getHeader("Cache-Control")).contains("max-age=3600");
        assertThat(drained.getContentLength()).isEqualTo(4);
        assertThat(drained.getContentAsByteArray()).containsExactly(slice);
        verify(imageService, never()).openAuthorized(any());
    }

    @Test
    void videoWithInvalidRangePropagates416() {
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
    void uploadImageAndVideoRejectDuplicateOrMissingFileParts() {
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
    void imageReturns200WithSizedResourceExactContentLengthAndBytes() throws Exception {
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
    void imageAndVideoIfNoneMatchReturn304WithoutOpeningStorageStreams() {
        UUID imageId = UUID.randomUUID();
        FeedStore.ImageRow imageRow = new FeedStore.ImageRow(
                imageId, viewerId, "feed/i.png", "image/png", 8L, 16, 16, java.time.Instant.EPOCH, "EVERYONE");
        when(imageService.loadImageMetadata(viewerId, imageId)).thenReturn(imageRow);
        String imageEtag = "\"" + imageId + "\"";

        ResponseEntity<Resource> imageResponse = controller.image(
                new JwtPrincipal(viewerId), imageId, imageEtag);

        assertThat(imageResponse.getStatusCode().value()).isEqualTo(304);
        assertThat(imageResponse.getHeaders().getETag()).isEqualTo(imageEtag);
        assertThat(imageResponse.getHeaders().getCacheControl()).contains("max-age=3600");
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
        assertThat(videoResponse.getHeaders().getCacheControl()).contains("max-age=3600");
        assertThat(videoResponse.getBody()).isNull();
        verify(imageService, never()).openAuthorized(any());
        verify(imageService, never()).openAuthorizedVideoRange(any(), anyString());
    }

    @Test
    void presignAndFinalizeMediaPassSocialVideoFlag() {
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
    void followEndpointsDelegateToFollowServiceAndListPassesFollowingFlag() {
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

}
