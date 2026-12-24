package com.nexachat.feed;

import com.nexachat.attachment.service.StorageService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.social.service.SocialSettingsService;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.feed.controller.FeedController;
import com.nexachat.feed.service.FeedImageService;
import com.nexachat.feed.service.FeedService;
import com.nexachat.feed.support.FeedStore;
/** B4-T2: Deterministic StreamHandle closure in FeedController.image() and video(). */
public class FeedStreamLeakTest {

    @Test
    public void closesStreamHandlesOnFeedImageAndVideoHeaderFailure() {
        UUID userId = UUID.randomUUID();
        FeedImageService imageService = mock(FeedImageService.class);
        FeedController feedController = new FeedController(
                mock(FeedService.class), imageService, mock(SocialSettingsService.class));

        UUID imageId = UUID.randomUUID();
        AtomicBoolean feedImgClosed = new AtomicBoolean(false);
        FeedStore.ImageRow imageRow = new FeedStore.ImageRow(
                imageId, userId, "feed/i.png", "invalid//mime", 4L, null, null, null);
        when(imageService.loadImageMetadata(userId, imageId)).thenReturn(imageRow);
        when(imageService.openAuthorized(imageRow)).thenReturn(new FeedImageService.ImageContent(
                imageRow, new StorageService.StreamHandle(trackingStream(feedImgClosed), 4L)));
        assertThatThrownBy(() -> feedController.image(new JwtPrincipal(userId), imageId, null))
                .isInstanceOf(RuntimeException.class);
        assertThat(feedImgClosed.get()).isTrue();

        UUID videoId = UUID.randomUUID();
        AtomicBoolean feedVidClosed = new AtomicBoolean(false);
        FeedStore.ImageRow videoRow = new FeedStore.ImageRow(
                videoId, userId, "feed/v.mp4", "invalid//mime", 4L, null, null, null);
        when(imageService.loadVideoMetadata(userId, videoId)).thenReturn(videoRow);
        when(imageService.openAuthorized(videoRow)).thenReturn(new FeedImageService.ImageContent(
                videoRow, new StorageService.StreamHandle(trackingStream(feedVidClosed), 4L)));
        assertThatThrownBy(() -> feedController.video(new JwtPrincipal(userId), videoId, null, null))
                .isInstanceOf(RuntimeException.class);
        assertThat(feedVidClosed.get()).isTrue();
    }

    private static ByteArrayInputStream trackingStream(AtomicBoolean closedFlag) {
        return new ByteArrayInputStream(new byte[] { 1, 2, 3, 4 }) {
            @Override
            public void close() throws IOException {
                closedFlag.set(true);
                super.close();
            }
        };
    }
}
