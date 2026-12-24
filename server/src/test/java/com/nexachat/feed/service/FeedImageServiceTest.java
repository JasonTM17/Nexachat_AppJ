package com.nexachat.feed.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.attachment.support.PendingPresignStore;
import com.nexachat.attachment.service.PresignTokenService;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.MultipartTempDirectory;
import com.nexachat.attachment.support.UploadAdmission;
import com.nexachat.attachment.dto.PresignUploadDto;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.feed.support.FeedRateLimits;
import com.nexachat.feed.support.FeedStore;
public class FeedImageServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-28T09:00:00Z");

    @Test
    public void openAndOpenVideoAndOpenVideoRangeReleaseDbTransactionBeforeStorageIo() throws Exception {
        FeedStore store = mock(FeedStore.class);
        FeedRateLimits rateLimits = mock(FeedRateLimits.class);
        StorageService storageService = mock(StorageService.class);
        UploadAdmission uploadAdmission = new UploadAdmission(2, 100);
        PlatformTransactionManager txManager = new StubTransactionManager();
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(txManager);

        FeedImageService service = new FeedImageService(
                store, rateLimits, storageService, uploadAdmission, new MultipartTempDirectory(""),
                Clock.fixed(NOW, ZoneOffset.UTC), provider);

        UUID ownerId = UUID.randomUUID();
        UUID imageId = UUID.randomUUID();
        UUID videoId = UUID.randomUUID();

        AtomicBoolean imageLookupTxActive = new AtomicBoolean(false);
        AtomicBoolean imageLookupTxReadOnly = new AtomicBoolean(false);
        AtomicBoolean imageStorageTxActive = new AtomicBoolean(true);

        when(store.findImage(imageId)).thenAnswer(inv -> {
            imageLookupTxActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            imageLookupTxReadOnly.set(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return Optional.of(new FeedStore.ImageRow(
                    imageId, ownerId, "feed/img.png", "image/png", 4L, 10, 10, null));
        });
        when(storageService.open("feed/img.png")).thenAnswer(inv -> {
            imageStorageTxActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            return new StorageService.StreamHandle(new ByteArrayInputStream(new byte[] {1, 2, 3, 4}), 4L);
        });

        try (FeedImageService.ImageContent img = service.open(ownerId, imageId)) {
            assertThat(img.image().id()).isEqualTo(imageId);
        }
        assertThat(imageLookupTxActive).isTrue();
        assertThat(imageLookupTxReadOnly).isTrue();
        assertThat(imageStorageTxActive).isFalse();

        AtomicBoolean videoLookupTxActive = new AtomicBoolean(false);
        AtomicBoolean videoLookupTxReadOnly = new AtomicBoolean(false);
        AtomicBoolean videoStorageOpenTxActive = new AtomicBoolean(true);
        AtomicBoolean videoStorageRangeTxActive = new AtomicBoolean(true);

        when(store.findImage(videoId)).thenAnswer(inv -> {
            videoLookupTxActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            videoLookupTxReadOnly.set(TransactionSynchronizationManager.isCurrentTransactionReadOnly());
            return Optional.of(new FeedStore.ImageRow(
                    videoId, ownerId, "feed/vid.mp4", FeedImageService.VIDEO_MIME, 10L, null, null, null));
        });
        when(storageService.open("feed/vid.mp4")).thenAnswer(inv -> {
            videoStorageOpenTxActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            return new StorageService.StreamHandle(new ByteArrayInputStream(new byte[10]), 10L);
        });
        when(storageService.openRange("feed/vid.mp4", 2L, 4L)).thenAnswer(inv -> {
            videoStorageRangeTxActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            return new StorageService.StreamHandle(new ByteArrayInputStream(new byte[4]), 10L);
        });

        try (FeedImageService.ImageContent vid = service.openVideo(ownerId, videoId)) {
            assertThat(vid.image().id()).isEqualTo(videoId);
        }
        assertThat(videoLookupTxActive).isTrue();
        assertThat(videoLookupTxReadOnly).isTrue();
        assertThat(videoStorageOpenTxActive).isFalse();

        try (FeedImageService.VideoRangeContent slice = service.openVideoRange(ownerId, videoId, "bytes=2-5")) {
            assertThat(slice.count()).isEqualTo(4L);
        }
        assertThat(videoStorageRangeTxActive).isFalse();
    }

    @Test
    public void readVideoBytesStreamsAndRejectsOversizedWithoutCallingGetBytes() {
        byte[] oversized = new byte[32];
        org.springframework.web.multipart.MultipartFile file = new org.springframework.web.multipart.MultipartFile() {
            @Override public String getName() { return "file"; }
            @Override public String getOriginalFilename() { return "clip.mp4"; }
            @Override public String getContentType() { return FeedImageService.VIDEO_MIME; }
            @Override public boolean isEmpty() { return false; }
            @Override public long getSize() { return oversized.length; }
            @Override public byte[] getBytes() { throw new AssertionError("getBytes must not be called"); }
            @Override public java.io.InputStream getInputStream() { return new ByteArrayInputStream(oversized); }
            @Override public void transferTo(java.io.File dest) { }
        };

        assertThatThrownBy(() -> FeedImageService.readVideoBytes(file, 16L))
                .isInstanceOf(com.nexachat.common.error.ApiException.class)
                .satisfies(ex -> assertThat(((com.nexachat.common.error.ApiException) ex).getCode())
                        .isEqualTo(com.nexachat.common.error.ApiErrorCode.FILE_TOO_LARGE));
    }

    @Test
    public void presignFeedMediaEnforcesVideoToggleAndSizeCeiling() {
        FeedStore store = mock(FeedStore.class);
        FeedRateLimits rateLimits = mock(FeedRateLimits.class);
        StorageService storageService = mock(StorageService.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(new StubTransactionManager());
        PresignTokenService tokens = new PresignTokenService(
                new JwtProperties("01234567890123456789012345678901", 900, 14),
                new ObjectMapper().findAndRegisterModules(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        FeedImageService service = new FeedImageService(
                store, rateLimits, storageService, new UploadAdmission(2, 100),
                new MultipartTempDirectory(""), Clock.fixed(NOW, ZoneOffset.UTC), provider, tokens);

        UUID ownerId = UUID.randomUUID();
        assertThatThrownBy(() -> service.presignMedia(
                ownerId, new PresignUploadDto.PresignFeedMediaRequest("video/mp4", 1024L, null, null), false))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.SOCIAL_FEATURE_DISABLED));

        assertThatThrownBy(() -> service.presignMedia(
                ownerId, new PresignUploadDto.PresignFeedMediaRequest(
                        "video/mp4", FeedImageService.MAX_VIDEO_BYTES + 1L, null, null), true))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.FILE_TOO_LARGE));

        when(storageService.supportsDirectPresignedPut()).thenReturn(true);
        when(storageService.createPresignedPutUrl("feed", "image/png", 512L, java.time.Duration.ofMinutes(5)))
                .thenReturn(new StorageService.PresignedPutUrl(
                        "feed/p.png", "https://s3.example/p", "PUT",
                        java.util.Map.of("Content-Type", "image/png"),
                        NOW.plusSeconds(300)));

        var resp = service.presignMedia(
                ownerId, new PresignUploadDto.PresignFeedMediaRequest("image/png", 512L, 100, 100), true);
        assertThat(resp.directUploadSupported()).isTrue();
        assertThat(resp.uploadToken()).isNotBlank();
    }

    @Test
    public void finalizePresignedMediaWhenVideoDisabledPreservesAlreadyPublishedVideoAndDeletesRejectedPendingRow() {
        FeedStore store = mock(FeedStore.class);
        FeedRateLimits rateLimits = mock(FeedRateLimits.class);
        StorageService storageService = mock(StorageService.class);
        PendingPresignStore pendingPresigns = mock(PendingPresignStore.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(new StubTransactionManager());
        PresignTokenService tokens = new PresignTokenService(
                new JwtProperties("01234567890123456789012345678901", 900, 14),
                new ObjectMapper().findAndRegisterModules(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        FeedImageService service = new FeedImageService(
                store, rateLimits, storageService, new UploadAdmission(2, 100),
                new MultipartTempDirectory(""), Clock.fixed(NOW, ZoneOffset.UTC),
                provider, tokens, pendingPresigns);

        UUID ownerId = UUID.randomUUID();
        UUID publishedUploadId = UUID.randomUUID();
        UUID publishedImageId = UUID.randomUUID();
        PresignTokenService.UploadClaims publishedClaims = new PresignTokenService.UploadClaims(
                publishedUploadId, ownerId, PresignTokenService.SCOPE_FEED,
                "feed/published.mp4", "video/mp4", 4096L, "clip.mp4",
                640, 360, 12000, null, NOW.plusSeconds(300).getEpochSecond());
        String publishedToken = tokens.issue(publishedClaims);
        String publishedFinalKey = com.nexachat.attachment.support.StorageContentPolicy.newStorageKey("feed", "video/mp4");
        FeedStore.ImageRow publishedRow = new FeedStore.ImageRow(
                publishedImageId, ownerId, publishedFinalKey, "video/mp4", 4096L, 640, 360, NOW);
        when(store.findImageByPresignUploadId(publishedUploadId)).thenReturn(Optional.of(publishedRow));

        PresignUploadDto.FeedMediaFinalizeResponse idempotent = service.finalizePresignedMedia(
                ownerId, publishedUploadId, new PresignUploadDto.FinalizeUploadRequest(publishedToken), false);
        assertThat(idempotent.mediaId()).isEqualTo(publishedImageId);
        verify(pendingPresigns).deleteByUploadId(publishedUploadId);
        // The published row references the server-owned copy; only the unused
        // writable staging object is cleaned up.
        verify(storageService).deleteIfExists("feed/published.mp4");
        verify(storageService, never()).deleteIfExists(publishedFinalKey);

        UUID legacyId = UUID.randomUUID();
        var legacy = new PresignTokenService.UploadClaims(legacyId, ownerId, PresignTokenService.SCOPE_FEED,
                "feed/legacy.mp4", "video/mp4", 4096L, "clip.mp4",
                640, 360, 12000, null, NOW.plusSeconds(300).getEpochSecond());
        when(store.findImageByStorageKey(legacy.storageKey())).thenReturn(Optional.of(new FeedStore.ImageRow(
                publishedImageId, ownerId, legacy.storageKey(), "video/mp4", 4096L, 640, 360, NOW)));
        for (boolean enabled : new boolean[] {false, true}) {
            assertThat(service.finalizePresignedMedia(ownerId, legacyId,
                    new PresignUploadDto.FinalizeUploadRequest(tokens.issue(legacy)), enabled).mediaId())
                    .isEqualTo(publishedImageId);
        }
        verify(storageService, never()).deleteIfExists(legacy.storageKey());

        UUID unfinalizedUploadId = UUID.randomUUID();
        PresignTokenService.UploadClaims unfinalizedClaims = new PresignTokenService.UploadClaims(
                unfinalizedUploadId, ownerId, PresignTokenService.SCOPE_FEED,
                "feed/pending.mp4", "video/mp4", 4096L, "pending.mp4",
                640, 360, 12000, null, NOW.plusSeconds(300).getEpochSecond());
        String unfinalizedToken = tokens.issue(unfinalizedClaims);
        assertThatThrownBy(() -> service.finalizePresignedMedia(
                ownerId, unfinalizedUploadId, new PresignUploadDto.FinalizeUploadRequest(unfinalizedToken), false))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.SOCIAL_FEATURE_DISABLED));
        verify(storageService).deleteIfExists("feed/pending.mp4");
        verify(pendingPresigns).deleteByUploadId(unfinalizedUploadId);
    }

    private static final class StubTransactionManager extends AbstractPlatformTransactionManager {
        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
