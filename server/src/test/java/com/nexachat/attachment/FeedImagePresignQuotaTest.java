package com.nexachat.feed;

import com.nexachat.feed.controller.*;
import com.nexachat.feed.event.*;
import com.nexachat.feed.service.*;
import com.nexachat.feed.support.*;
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
import com.nexachat.testutil.FeedImageFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
/**
 * B-H1 regression coverage for the feed mirror of the presigned-upload
 * reservation: {@code presignMedia} must count active pending presigns (scope
 * {@code FEED}) against the unbound-image cap and insert a reservation row, and
 * {@code finalizePresignedMedia} must delete it inside the bind transaction
 * while excluding the finalizing upload from the count.
 *
 * <p>Lives under the attachment test tree (Phase 01 ownership) but declares the
 * feed package so it can drive the package-private {@link FeedImageService}
 * constructor with a mocked {@link FeedStore}.</p>
 */
public class FeedImagePresignQuotaTest {

    private static final Instant NOW = Instant.parse("2026-11-28T09:00:00Z");
    private static final byte[] PNG_BYTES = FeedImageFixtures.png();

    private FeedStore store;
    private FeedRateLimits rateLimits;
    private StorageService storageService;
    private PendingPresignStore pendingPresignStore;
    private PresignTokenService tokens;
    private FeedImageService service;

    private final UUID ownerId = UUID.randomUUID();

    @BeforeEach
    public void setUp() {
        store = mock(FeedStore.class);
        rateLimits = mock(FeedRateLimits.class);
        storageService = mock(StorageService.class);
        pendingPresignStore = mock(PendingPresignStore.class);
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(new StubTransactionManager());
        tokens = new PresignTokenService(
                new JwtProperties("01234567890123456789012345678901", 900, 14),
                new ObjectMapper().findAndRegisterModules(),
                Clock.fixed(NOW, ZoneOffset.UTC));
        service = new FeedImageService(
                store, rateLimits, storageService, new UploadAdmission(2, 100),
                new MultipartTempDirectory(""), Clock.fixed(NOW, ZoneOffset.UTC), provider,
                tokens, pendingPresignStore);
        lenient().when(storageService.supportsDirectPresignedPut()).thenReturn(true);
        lenient().when(storageService.createPresignedPutUrl(
                        eq("feed"), any(), anyLong(), any()))
                .thenReturn(new StorageService.PresignedPutUrl(
                        "feed/presigned.png", "https://s3.example/p", "PUT",
                        java.util.Map.of("Content-Type", "image/png"),
                        NOW.plusSeconds(300)));
    }

    @Test
    public void presignMedia_reservesPendingRowUnderQuotaLock() {
        when(store.countUnboundImages(ownerId)).thenReturn(0);
        when(pendingPresignStore.countOutstanding(ownerId, "FEED")).thenReturn(0L);

        var response = service.presignMedia(ownerId,
                new PresignUploadDto.PresignFeedMediaRequest("image/png", PNG_BYTES.length, 16, 16), true);

        assertThat(response.directUploadSupported()).isTrue();
        verify(pendingPresignStore).insert(eq(response.uploadId()), eq(ownerId),
                eq("FEED"), eq("feed/presigned.png"), any(Instant.class));
    }

    @Test
    public void presignMedia_atCapIncludingPendingPresigns_rejectsWithoutReservation() {
        // 19 unbound rows + 1 active pending presign fill the cap of 20.
        when(store.countUnboundImages(ownerId)).thenReturn(FeedImageService.MAX_UNBOUND_IMAGES - 1);
        when(pendingPresignStore.countOutstanding(ownerId, "FEED")).thenReturn(1L);

        ApiException ex = catchThrowableOfType(ApiException.class, () -> service.presignMedia(ownerId,
                new PresignUploadDto.PresignFeedMediaRequest("image/png", PNG_BYTES.length, null, null), true));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        verify(pendingPresignStore, never()).insert(any(), any(), any(), any(), any());
    }

    @Test
    public void presignMedia_reclaimsExpiredReservationsBeforeCountingQuota() {
        when(store.countUnboundImages(ownerId)).thenReturn(0);
        UUID expiredId = UUID.randomUUID();
        when(pendingPresignStore.findExpiredByOwner(eq(ownerId), eq("FEED"), any(), anyInt()))
                .thenReturn(List.of(new PendingPresignStore.ExpiredReservation(
                        expiredId, "feed/stale.png")));
        when(pendingPresignStore.isStorageKeyReferenced("feed/stale.png")).thenReturn(false);
        when(pendingPresignStore.countOutstanding(ownerId, "FEED")).thenReturn(0L);

        service.presignMedia(ownerId,
                new PresignUploadDto.PresignFeedMediaRequest("image/png", PNG_BYTES.length, 16, 16), true);

        verify(storageService).deleteIfExists("feed/stale.png");
        verify(pendingPresignStore).deleteByUploadId(expiredId);
    }

    @Test
    public void expiredFeedReservationThatCannotBeReclaimedStillCountsAgainstQuota() {
        when(store.countUnboundImages(ownerId)).thenReturn(FeedImageService.MAX_UNBOUND_IMAGES - 1);
        UUID expiredId = UUID.randomUUID();
        when(pendingPresignStore.findExpiredByOwner(eq(ownerId), eq("FEED"), any(), anyInt()))
                .thenReturn(List.of(new PendingPresignStore.ExpiredReservation(
                        expiredId, "feed/stale.png")));
        when(pendingPresignStore.isStorageKeyReferenced("feed/stale.png")).thenReturn(false);
        org.mockito.Mockito.doThrow(new IllegalStateException("storage outage"))
                .when(storageService).deleteIfExists("feed/stale.png");
        when(pendingPresignStore.countOutstanding(ownerId, "FEED")).thenReturn(1L);

        ApiException ex = catchThrowableOfType(ApiException.class, () -> service.presignMedia(ownerId,
                new PresignUploadDto.PresignFeedMediaRequest("image/png", PNG_BYTES.length, null, null), true));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        verify(pendingPresignStore, never()).deleteByUploadId(expiredId);
        verify(pendingPresignStore, never()).insert(any(), any(), any(), any(), any());
    }

    @Test
    public void finalizePresignedMedia_deletesPendingRowInsideBindAndExcludesItFromQuota() {
        when(store.countUnboundImages(ownerId)).thenReturn(0);
        when(pendingPresignStore.countOutstanding(ownerId, "FEED")).thenReturn(1L);
        var presign = service.presignMedia(ownerId,
                new PresignUploadDto.PresignFeedMediaRequest("image/png", PNG_BYTES.length, 16, 16), true);

        var destination = org.mockito.ArgumentCaptor.forClass(String.class);
        when(storageService.copyStoredObjectTo(eq("feed/presigned.png"), destination.capture(), eq("image/png")))
                .thenAnswer(i -> new StorageService.StoredFile(i.getArgument(1), PNG_BYTES.length, "image/png"));
        when(storageService.headObject(anyString()))
                .thenReturn(new StorageService.ObjectMetadata(PNG_BYTES.length, "image/png"));
        when(storageService.readPrefix(anyString(), eq(64 * 1024)))
                .thenReturn(new StorageService.PrefixRead(PNG_BYTES, PNG_BYTES.length));
        when(storageService.open(anyString())).thenAnswer(i -> new StorageService.StreamHandle(
                new java.io.ByteArrayInputStream(PNG_BYTES), PNG_BYTES.length));
        when(pendingPresignStore.countOutstandingExcluding(
                ownerId, "FEED", presign.uploadId())).thenReturn(0L);

        var finalized = service.finalizePresignedMedia(ownerId, presign.uploadId(),
                new PresignUploadDto.FinalizeUploadRequest(presign.uploadToken()), true);

        assertThat(finalized.mimeType()).isEqualTo("image/png");
        String finalKey = destination.getValue();
        assertThat(finalKey).startsWith("feed/").isNotEqualTo("feed/presigned.png");
        verify(store).insertImage(any(), eq(ownerId), eq(finalKey),
                eq("image/png"), anyLong(), any(), any(), any(), any(), eq(presign.uploadId()));
        verify(storageService).copyStoredObjectTo("feed/presigned.png", finalKey, "image/png");
        verify(pendingPresignStore).deleteByUploadId(presign.uploadId());
    }

    @Test
    public void finalizeChecksImmutableCopyForMetadataBeyondPrefixBeforeBinding() {
        byte[] padded = FeedImageFixtures.addChunk(FeedImageFixtures.png(), "raNd", new byte[70_000]);
        byte[] tagged = FeedImageFixtures.addChunk(padded, "iTXt", "Location".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var upload = service.presignMedia(ownerId,
                new PresignUploadDto.PresignFeedMediaRequest("image/png", tagged.length, 16, 16), true);
        var destination = org.mockito.ArgumentCaptor.forClass(String.class);
        when(storageService.copyStoredObjectTo(eq("feed/presigned.png"), destination.capture(), eq("image/png")))
                .thenAnswer(i -> new StorageService.StoredFile(i.getArgument(1), tagged.length, "image/png"));
        when(storageService.headObject(anyString()))
                .thenReturn(new StorageService.ObjectMetadata(tagged.length, "image/png"));
        when(storageService.readPrefix(anyString(), eq(64 * 1024)))
                .thenReturn(new StorageService.PrefixRead(java.util.Arrays.copyOf(tagged, 64 * 1024), tagged.length));
        when(storageService.open(anyString())).thenAnswer(i -> new StorageService.StreamHandle(
                new java.io.ByteArrayInputStream(tagged), tagged.length));

        ApiException error = catchThrowableOfType(ApiException.class, () -> service.finalizePresignedMedia(
                ownerId, upload.uploadId(), new PresignUploadDto.FinalizeUploadRequest(upload.uploadToken()), true));
        assertThat(error).isNotNull();
        assertThat(error.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verify(storageService).open(destination.getValue());
        verify(storageService, never()).open("feed/presigned.png");
        verify(storageService).deleteIfExists(destination.getValue());
        verify(storageService, never()).deleteIfExists("feed/presigned.png");
        verify(store, never()).insertImage(any(), any(), anyString(), anyString(), anyLong(), any(), any(), any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(rateLimits);
    }

    @Test
    public void rollbackReacquiresFeedOwnerLockBeforeCheckingAndRemovingCopy() {
        var upload = service.presignMedia(ownerId,
                new PresignUploadDto.PresignFeedMediaRequest("image/png", PNG_BYTES.length, 16, 16), true);
        var destination = org.mockito.ArgumentCaptor.forClass(String.class);
        when(storageService.copyStoredObjectTo(eq("feed/presigned.png"), destination.capture(), eq("image/png")))
                .thenThrow(new IllegalStateException("copy failed"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.finalizePresignedMedia(ownerId,
                upload.uploadId(), new PresignUploadDto.FinalizeUploadRequest(upload.uploadToken()), true))
                .hasMessage("copy failed");
        var order = org.mockito.Mockito.inOrder(storageService, store);
        String key = destination.getValue();
        order.verify(storageService).copyStoredObjectTo("feed/presigned.png", key, "image/png");
        order.verify(store).lockUnboundImageQuota(ownerId);
        order.verify(store).findImageByStorageKey(key);
        order.verify(storageService).deleteIfExists(key);
        verify(storageService, never()).deleteIfExists("feed/presigned.png");
        // A provider can finish the first COPY or DELETE after the retry.
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.finalizePresignedMedia(ownerId,
                upload.uploadId(), new PresignUploadDto.FinalizeUploadRequest(upload.uploadToken()), true))
                .hasMessage("copy failed");
        assertThat(destination.getAllValues()).hasSize(2).doesNotHaveDuplicates();
    }

    @Test
    public void uploadAndPresignSharePendingPresignUnboundQuota() {
        when(store.countUnboundImages(ownerId)).thenReturn(FeedImageService.MAX_UNBOUND_IMAGES - 1);
        when(pendingPresignStore.countOutstanding(ownerId, "FEED")).thenReturn(1L);

        var file = new org.springframework.mock.web.MockMultipartFile(
                "file", "x.png", "image/png", PNG_BYTES);
        ApiException ex = catchThrowableOfType(ApiException.class,
                () -> service.upload(ownerId, file, 16, 16));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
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
