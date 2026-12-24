package com.nexachat.attachment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.attachment.dto.PresignUploadDto;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.service.AttachmentService;
import com.nexachat.attachment.service.PresignTokenService;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.PendingPresignStore;
import com.nexachat.attachment.support.UploadAdmission;
/**
 * B-H1 regression coverage for the persistent presigned-upload reservation:
 * {@code presignUpload} must count active pending presigns against the unbound
 * quota and insert a {@code pending_presigned_uploads} row before the URL is
 * used, and {@code finalizeUpload} must drop that row inside the bind
 * transaction while excluding the finalizing upload from the quota count.
 */
@ExtendWith(MockitoExtension.class)
public class AttachmentPresignTest {

    private static final byte[] PNG_BYTES = hex("89504E470D0A1A0A0000000D49484452");
    private static final int MAX_UNBOUND = 2;
    private static final String PRESIGNED_KEY = "attachments/presigned.png";

    @Mock
    private MessageAttachmentRepository attachmentRepository;
    @Mock
    private ConversationMemberRepository memberRepository;
    @Mock
    private StorageService storageService;
    @Mock
    private UserRepository userRepository;
    @Mock
    private PendingPresignStore pendingPresignStore;

    private final UUID ownerId = UUID.randomUUID();
    private PresignTokenService tokens;
    private AttachmentService service;

    @BeforeEach
    public void setUp() {
        tokens = new PresignTokenService(
                new JwtProperties("01234567890123456789012345678901", 900, 14),
                new ObjectMapper().findAndRegisterModules());
        service = new AttachmentService(
                attachmentRepository, memberRepository, storageService, userRepository,
                new UploadAdmission(4, 100), transactionManagerProvider(),
                MAX_UNBOUND, tokens, pendingPresignStore);
        lenient().when(storageService.resolveUrl(anyString()))
                .thenAnswer(i -> "/api/v1/files/" + i.getArgument(0));
        lenient().when(userRepository.findByIdForUpdate(ownerId)).thenReturn(Optional.of(user(ownerId)));
        lenient().when(userRepository.findById(ownerId)).thenReturn(Optional.of(user(ownerId)));
        lenient().when(storageService.supportsDirectPresignedPut()).thenReturn(true);
        lenient().when(storageService.createPresignedPutUrl(
                        eq("attachments"), anyString(), any(Long.class), any()))
                .thenReturn(new StorageService.PresignedPutUrl(
                        PRESIGNED_KEY,
                        "https://s3.example/upload",
                        "PUT",
                        java.util.Map.of("Content-Type", "image/png"),
                        Instant.now().plusSeconds(300)));
    }

    @Test
    public void presignUpload_reservesPendingRowBeforeReturningUrl() {
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(0L);
        when(pendingPresignStore.countOutstanding(ownerId, "ATTACHMENT")).thenReturn(0L);

        PresignUploadDto.PresignUploadResponse response = service.presignUpload(ownerId,
                new PresignUploadDto.PresignAttachmentRequest(
                        "clip.png", "image/png", PNG_BYTES.length, null, null, null, null));

        assertThat(response.directUploadSupported()).isTrue();
        verify(pendingPresignStore).insert(
                eq(response.uploadId()), eq(ownerId), eq("ATTACHMENT"), anyString(), any(Instant.class));
    }

    @Test
    public void presignUpload_atCapIncludingPendingPresigns_rejectsWithoutReservation() {
        // Precheck sees 1 unbound row (under the cap of 2); the locked reservation
        // re-counts and now finds 1 unbound row + 1 active pending presign = cap.
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(1L);
        when(pendingPresignStore.countOutstanding(ownerId, "ATTACHMENT"))
                .thenReturn(0L, 1L);

        ApiException ex = catchThrowableOfType(ApiException.class, () -> service.presignUpload(ownerId,
                new PresignUploadDto.PresignAttachmentRequest(
                        "clip.png", "image/png", PNG_BYTES.length, null, null, null, null)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(ex.getHttpStatus()).isEqualTo(429);
        verify(pendingPresignStore, never()).insert(any(), any(), any(), any(), any());
    }

    @Test
    public void presignUpload_reclaimsExpiredReservationsBeforeCountingQuota() {
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(0L);
        UUID expiredId = UUID.randomUUID();
        when(pendingPresignStore.findExpiredByOwner(eq(ownerId), eq("ATTACHMENT"), any(), anyInt()))
                .thenReturn(List.of(new PendingPresignStore.ExpiredReservation(
                        expiredId, "attachments/stale.png")));
        when(pendingPresignStore.isStorageKeyReferenced("attachments/stale.png")).thenReturn(false);
        when(pendingPresignStore.countOutstanding(ownerId, "ATTACHMENT")).thenReturn(0L);

        service.presignUpload(ownerId, new PresignUploadDto.PresignAttachmentRequest(
                "clip.png", "image/png", PNG_BYTES.length, null, null, null, null));

        verify(storageService).deleteIfExists("attachments/stale.png");
        verify(pendingPresignStore).deleteByUploadId(expiredId);
        verify(pendingPresignStore).insert(
                any(), eq(ownerId), eq("ATTACHMENT"), eq(PRESIGNED_KEY), any(Instant.class));
    }

    @Test
    public void expiredReservationThatCannotBeReclaimedStillCountsAgainstQuota() {
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(0L);
        UUID expiredId = UUID.randomUUID();
        when(pendingPresignStore.findExpiredByOwner(eq(ownerId), eq("ATTACHMENT"), any(), anyInt()))
                .thenReturn(List.of(new PendingPresignStore.ExpiredReservation(
                        expiredId, "attachments/stale.png")));
        when(pendingPresignStore.isStorageKeyReferenced("attachments/stale.png")).thenReturn(false);
        org.mockito.Mockito.doThrow(new IllegalStateException("storage outage"))
                .when(storageService).deleteIfExists("attachments/stale.png");
        // The unreclaimed expired row is still counted (cap is 2).
        when(pendingPresignStore.countOutstanding(ownerId, "ATTACHMENT")).thenReturn(5L);

        ApiException ex = catchThrowableOfType(ApiException.class, () -> service.presignUpload(ownerId,
                new PresignUploadDto.PresignAttachmentRequest(
                        "clip.png", "image/png", PNG_BYTES.length, null, null, null, null)));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        verify(pendingPresignStore, never()).deleteByUploadId(expiredId);
        verify(pendingPresignStore, never()).insert(any(), any(), any(), any(), any());
    }

    @Test
    public void replayNeverDeletesOrCopiesAnAttachmentBoundByAnOlderServer() {
        var upload = service.presignUpload(ownerId, new PresignUploadDto.PresignAttachmentRequest(
                "clip.png", "image/png", PNG_BYTES.length, null, null, null, null));
        var legacy = MessageAttachment.upload(user(ownerId), PRESIGNED_KEY, "clip.png", "image/png",
                PNG_BYTES.length, null, null, null, null);
        when(attachmentRepository.findByStorageKey(PRESIGNED_KEY)).thenReturn(Optional.of(legacy));
        var request = new PresignUploadDto.FinalizeUploadRequest(upload.uploadToken());
        assertThat(service.finalizeUpload(ownerId, upload.uploadId(), request).mimeType()).isEqualTo("image/png");
        verify(attachmentRepository, never()).save(any());
        verify(storageService, never()).copyStoredObjectTo(anyString(), anyString(), anyString());
        verify(storageService, never()).deleteIfExists(PRESIGNED_KEY);
    }

    @Test
    public void finalizeUpload_deletesPendingRowInsideBindAndExcludesItFromQuota() {
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(0L);
        when(pendingPresignStore.countOutstanding(ownerId, "ATTACHMENT")).thenReturn(1L);
        PresignUploadDto.PresignUploadResponse presign = service.presignUpload(ownerId,
                new PresignUploadDto.PresignAttachmentRequest(
                        "clip.png", "image/png", PNG_BYTES.length, 16, 16, null, null));

        String storageKey = PRESIGNED_KEY;
        var destination = org.mockito.ArgumentCaptor.forClass(String.class);
        when(storageService.copyStoredObjectTo(eq(storageKey), destination.capture(), eq("image/png")))
                .thenAnswer(i -> new StorageService.StoredFile(i.getArgument(1), PNG_BYTES.length, "image/png"));
        when(storageService.headObject(anyString()))
                .thenReturn(new StorageService.ObjectMetadata(PNG_BYTES.length, "image/png"));
        when(storageService.readPrefix(anyString(), eq(64 * 1024)))
                .thenReturn(new StorageService.PrefixRead(PNG_BYTES, PNG_BYTES.length));
        // The finalizing upload itself is excluded from the quota count.
        when(pendingPresignStore.countOutstandingExcluding(
                ownerId, "ATTACHMENT", presign.uploadId())).thenReturn(0L);

        var finalized = service.finalizeUpload(ownerId, presign.uploadId(),
                new PresignUploadDto.FinalizeUploadRequest(presign.uploadToken()));

        assertThat(finalized.mimeType()).isEqualTo("image/png");
        org.mockito.ArgumentCaptor<MessageAttachment> saved =
                org.mockito.ArgumentCaptor.forClass(MessageAttachment.class);
        verify(attachmentRepository).save(saved.capture());
        String finalKey = destination.getValue();
        assertThat(finalKey).startsWith("attachments/").isNotEqualTo(PRESIGNED_KEY);
        verify(storageService).headObject(finalKey);
        verify(storageService).readPrefix(finalKey, 64 * 1024);
        assertThat(saved.getValue().getPresignUploadId()).isEqualTo(presign.uploadId());
        assertThat(saved.getValue().getStorageKey()).isEqualTo(finalKey);
        verify(storageService).copyStoredObjectTo(storageKey, finalKey, "image/png");
        verify(pendingPresignStore).deleteByUploadId(presign.uploadId());
    }

    @Test
    public void finalizeUpload_atCapFromOtherUploads_rejectsAndKeepsReservation() {
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(0L);
        when(pendingPresignStore.countOutstanding(ownerId, "ATTACHMENT")).thenReturn(1L);
        PresignUploadDto.PresignUploadResponse presign = service.presignUpload(ownerId,
                new PresignUploadDto.PresignAttachmentRequest(
                        "clip.png", "image/png", PNG_BYTES.length, null, null, null, null));

        // Cap of 2 already consumed by 2 unbound rows; the finalizing upload is
        // excluded, so the count still reaches the cap.
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(2L);
        when(pendingPresignStore.countOutstandingExcluding(
                ownerId, "ATTACHMENT", presign.uploadId())).thenReturn(0L);

        ApiException ex = catchThrowableOfType(ApiException.class, () -> service.finalizeUpload(
                ownerId, presign.uploadId(),
                new PresignUploadDto.FinalizeUploadRequest(presign.uploadToken())));

        assertThat(ex.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        verify(attachmentRepository, never()).save(any(MessageAttachment.class));
    }

    @Test
    public void finalizeUpload_rollbackRetainsObjectWhenConcurrentCommitAlreadyReferencedKey() {
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(0L);
        when(pendingPresignStore.countOutstanding(ownerId, "ATTACHMENT")).thenReturn(1L);
        PresignUploadDto.PresignUploadResponse presign = service.presignUpload(ownerId,
                new PresignUploadDto.PresignAttachmentRequest(
                        "clip.png", "image/png", PNG_BYTES.length, null, null, null, null));

        when(attachmentRepository.findByStorageKey(anyString())).thenAnswer(i -> {
            String key = i.getArgument(0);
            if (PRESIGNED_KEY.equals(key)) {
                return Optional.empty();
            }
            return Optional.of(MessageAttachment.upload(user(ownerId), key, "clip.png", "image/png",
                    PNG_BYTES.length, null, null, null, null));
        });
        var destination = org.mockito.ArgumentCaptor.forClass(String.class);
        when(storageService.copyStoredObjectTo(eq(PRESIGNED_KEY), destination.capture(), eq("image/png")))
                .thenAnswer(i -> new StorageService.StoredFile(i.getArgument(1), PNG_BYTES.length, "image/png"));
        when(storageService.headObject(anyString()))
                .thenReturn(new StorageService.ObjectMetadata(PNG_BYTES.length, "image/png"));
        when(storageService.readPrefix(anyString(), eq(64 * 1024)))
                .thenReturn(new StorageService.PrefixRead(PNG_BYTES, PNG_BYTES.length));
        when(pendingPresignStore.countOutstandingExcluding(
                ownerId, "ATTACHMENT", presign.uploadId())).thenReturn(0L);
        when(attachmentRepository.save(any(MessageAttachment.class)))
                .thenThrow(new IllegalStateException("unique violation from concurrent winner"));

        assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> service.finalizeUpload(
                ownerId, presign.uploadId(),
                new PresignUploadDto.FinalizeUploadRequest(presign.uploadToken()))))
                .isInstanceOf(IllegalStateException.class);
        var order = org.mockito.Mockito.inOrder(userRepository, attachmentRepository);
        order.verify(attachmentRepository).save(any(MessageAttachment.class));
        order.verify(userRepository).findByIdForUpdate(ownerId);
        String finalKey = destination.getValue();
        order.verify(attachmentRepository).findByStorageKey(finalKey);
        verify(storageService, never()).deleteIfExists(finalKey);
    }

    @Test
    public void finalizeUpload_storesServerOwnedCopySoOverwritingPresignedKeyCannotChangeServedBytes() {
        when(attachmentRepository.countByOwner_IdAndMessageIsNull(ownerId)).thenReturn(0L);
        when(pendingPresignStore.countOutstanding(ownerId, "ATTACHMENT")).thenReturn(0L);
        PresignUploadDto.PresignUploadResponse presign = service.presignUpload(ownerId,
                new PresignUploadDto.PresignAttachmentRequest(
                        "clip.png", "image/png", PNG_BYTES.length, 16, 16, null, null));

        String stagingKey = PRESIGNED_KEY;
        var destination = org.mockito.ArgumentCaptor.forClass(String.class);
        when(storageService.copyStoredObjectTo(eq(stagingKey), destination.capture(), eq("image/png")))
                .thenAnswer(i -> new StorageService.StoredFile(i.getArgument(1), PNG_BYTES.length, "image/png"));
        when(storageService.headObject(anyString()))
                .thenReturn(new StorageService.ObjectMetadata(PNG_BYTES.length, "image/png"));
        when(storageService.readPrefix(anyString(), eq(64 * 1024)))
                .thenReturn(new StorageService.PrefixRead(PNG_BYTES, PNG_BYTES.length));
        when(pendingPresignStore.countOutstandingExcluding(
                ownerId, "ATTACHMENT", presign.uploadId())).thenReturn(0L);

        service.finalizeUpload(ownerId, presign.uploadId(),
                new PresignUploadDto.FinalizeUploadRequest(presign.uploadToken()));

        org.mockito.ArgumentCaptor<MessageAttachment> saved =
                org.mockito.ArgumentCaptor.forClass(MessageAttachment.class);
        verify(attachmentRepository).save(saved.capture());
        // The row references a key the presigned PUT URL never covered, so a
        // replay of that URL can only mutate the unserved staging object.
        String finalKey = destination.getValue();
        assertThat(finalKey).startsWith("attachments/").isNotEqualTo(PRESIGNED_KEY);
        verify(storageService).headObject(finalKey);
        verify(storageService).readPrefix(finalKey, 64 * 1024);
        assertThat(saved.getValue().getPresignUploadId()).isEqualTo(presign.uploadId());
        assertThat(saved.getValue().getStorageKey()).isEqualTo(finalKey);
        assertThat(saved.getValue().getStorageKey()).isNotEqualTo(stagingKey);
        verify(storageService).copyStoredObjectTo(stagingKey, finalKey, "image/png");
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<PlatformTransactionManager> transactionManagerProvider() {
        PlatformTransactionManager transactionManager =
                new org.springframework.jdbc.datasource.DataSourceTransactionManager(
                        org.mockito.Mockito.mock(javax.sql.DataSource.class,
                                org.mockito.Mockito.RETURNS_DEEP_STUBS));
        ObjectProvider<PlatformTransactionManager> provider = org.mockito.Mockito.mock(ObjectProvider.class);
        lenient().when(provider.getObject()).thenReturn(transactionManager);
        return provider;
    }

    private static User user(UUID id) {
        User user = User.create("+84901112233", "hash", "User");
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    private static byte[] hex(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
