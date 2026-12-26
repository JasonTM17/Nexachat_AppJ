package com.nexachat.attachment;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.dto.AttachmentServingRow;
import com.nexachat.message.repository.MessageAttachmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.HandlerMapping;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.controller.AttachmentController;
import com.nexachat.attachment.controller.FileController;
import com.nexachat.attachment.service.AttachmentService;
import com.nexachat.attachment.service.StorageService;
import com.nexachat.attachment.support.MediaResponseHelper;
/** B4-T1: Range with DB metadata avoids 64 KB prefix/suffix sniffs; .webp resolves image/webp. */
public class FileControllerRangeTest {

    @Test
    public void persistedAttachmentMetadataSkipsPrefixAndSuffixSniffReadsOnRangeRequest() {
        UUID userId = UUID.randomUUID();
        StorageService storage = mock(StorageService.class);
        AttachmentService attachmentService = mock(AttachmentService.class);
        MessageAttachmentRepository repo = mock(MessageAttachmentRepository.class);
        FileController controller = new FileController(storage, attachmentService);

        AttachmentServingRow meta = new AttachmentServingRow(
                UUID.randomUUID(), userId, "attachments/clip.mp4", Instant.parse("2026-12-01T00:00:00Z"),
                "video/mp4", 100L, null, null, null, null, false, null);
        when(attachmentService.assertStorageKeyReadable("attachments/clip.mp4", userId))
                .thenReturn(Optional.of(meta));
        when(storage.openRange("attachments/clip.mp4", 10L, 10L))
                .thenReturn(new StorageService.StreamHandle(new ByteArrayInputStream(new byte[10]), 100L));

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE, "/api/v1/files/attachments/clip.mp4");
        req.addHeader("Range", "bytes=10-19");

        ResponseEntity<?> response = controller.serve(req, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("video/mp4");
        assertThat(response.getHeaders().getFirst("Content-Range")).isEqualTo("bytes 10-19/100");
        verify(storage, never()).readPrefix(anyString(), anyInt());
        verify(storage, never()).readSuffix(anyString(), anyLong(), anyInt());
        verify(storage).openRange("attachments/clip.mp4", 10L, 10L);
    }

    @Test
    public void webpAvatarResolvesExplicitWebpMimeAndAttachmentContentHonorsIfNoneMatch() {
        UUID userId = UUID.randomUUID();
        StorageService storage = mock(StorageService.class);
        AttachmentService attachmentService = mock(AttachmentService.class);
        MessageAttachmentRepository repo = mock(MessageAttachmentRepository.class);
        FileController fileController = new FileController(storage, attachmentService);

        when(storage.open("avatars/me.webp"))
                .thenReturn(new StorageService.StreamHandle(new ByteArrayInputStream(new byte[] { 1, 2 }), 2L));
        MockHttpServletRequest webpReq = new MockHttpServletRequest();
        webpReq.setAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE, "/api/v1/files/avatars/me.webp");
        ResponseEntity<?> avatarResp = fileController.serve(webpReq, new JwtPrincipal(userId));
        assertThat(avatarResp.getHeaders().getContentType().toString()).isEqualTo("image/webp");

        AttachmentController attachmentController = new AttachmentController(attachmentService);
        UUID attId = UUID.randomUUID();
        Instant created = Instant.parse("2026-12-01T00:00:00Z");
        MessageAttachment row = MessageAttachment.upload(
                null, "attachments/a.png", "a.png", "image/png", 16L, null, null, null, null);
        ReflectionTestUtils.setField(row, "id", attId);
        ReflectionTestUtils.setField(row, "createdAt", created);
        when(attachmentService.loadAttachmentMetadata(attId, userId))
                .thenReturn(new AttachmentService.LoadedAttachment(row, "attachments/a.png"));

        String etag = MediaResponseHelper.strongEtag(attId, created);
        ResponseEntity<?> cachedResp = attachmentController.content(new JwtPrincipal(userId), attId, etag);
        assertThat(cachedResp.getStatusCode().value()).isEqualTo(304);
        verify(attachmentService, never()).loadContent(attId, userId);
    }

    @Test
    public void authorizedAttachmentRowIsReusedWithoutASecondStorageKeyLookup() {
        UUID userId = UUID.randomUUID();
        StorageService storage = mock(StorageService.class);
        AttachmentService attachmentService = mock(AttachmentService.class);
        MessageAttachmentRepository repo = mock(MessageAttachmentRepository.class);
        FileController controller = new FileController(storage, attachmentService);

        AttachmentServingRow meta = new AttachmentServingRow(
                UUID.randomUUID(), userId, "attachments/clip.mp4", Instant.parse("2026-12-01T00:00:00Z"),
                "video/mp4", 100L, null, null, null, null, false, null);
        when(attachmentService.assertStorageKeyReadable("attachments/clip.mp4", userId))
                .thenReturn(Optional.of(meta));
        when(storage.openRange("attachments/clip.mp4", 10L, 10L))
                .thenReturn(new StorageService.StreamHandle(new ByteArrayInputStream(new byte[10]), 100L));

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE, "/api/v1/files/attachments/clip.mp4");
        req.addHeader("Range", "bytes=10-19");

        ResponseEntity<?> response = controller.serve(req, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        verify(repo, never()).findByStorageKey(anyString());
        verify(storage).openRange("attachments/clip.mp4", 10L, 10L);
    }

    @Test
    public void serverGeneratedAvatarRangeKeepsExisting206NoStoreBehavior() {
        UUID userId = UUID.randomUUID();
        String key = "avatars/123e4567-e89b-12d3-a456-426614174000.png";
        StorageService storage = mock(StorageService.class);
        AttachmentService attachmentService = mock(AttachmentService.class);
        FileController controller = new FileController(storage, attachmentService);
        byte[] body = "0123456789".getBytes();

        when(attachmentService.assertStorageKeyReadable(key, userId)).thenReturn(Optional.empty());
        when(storage.readPrefix(key, 64 * 1024)).thenReturn(prefix(body));
        when(storage.openRange(key, 0L, 4L))
                .thenReturn(new StorageService.StreamHandle(new ByteArrayInputStream(body, 0, 4), 10L));

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE, "/api/v1/files/" + key);
        req.addHeader("Range", "bytes=0-3");
        req.addHeader("If-None-Match", MediaResponseHelper.strongEtagForStorageKey(key));

        ResponseEntity<?> response = controller.serve(req, new JwtPrincipal(userId));

        assertThat(response.getStatusCode().value()).isEqualTo(206);
        assertThat(response.getHeaders().getETag()).isNull();
        assertThat(response.getHeaders().getCacheControl()).contains("no-store").contains("private");
        assertThat(response.getHeaders().getFirst("Content-Range")).isEqualTo("bytes 0-3/10");
        verify(storage, never()).open(anyString());
    }

    private static StorageService.PrefixRead prefix(byte[] content) {
        return new StorageService.PrefixRead(content, content.length);
    }

    @Test
    public void disappearingMessageAttachmentUsesNoStoreOmitsEtagAndSkipsNotModified() {
        UUID userId = UUID.randomUUID();
        UUID attId = UUID.randomUUID();
        Instant created = Instant.parse("2026-12-01T00:00:00Z");

        StorageService storage = mock(StorageService.class);
        AttachmentService attachmentService = mock(AttachmentService.class);
        FileController fileController = new FileController(storage, attachmentService);
        AttachmentController attachmentController = new AttachmentController(attachmentService);

        com.nexachat.message.entity.Message disappearingMessage = mock(com.nexachat.message.entity.Message.class);
        when(disappearingMessage.getExpiresAt()).thenReturn(created.plusSeconds(3600));
        MessageAttachment row = MessageAttachment.upload(
                null, "attachments/ephemeral.png", "ephemeral.png", "image/png", 8L, null, null, null, null);
        ReflectionTestUtils.setField(row, "id", attId);
        ReflectionTestUtils.setField(row, "createdAt", created);
        ReflectionTestUtils.setField(row, "message", disappearingMessage);

        AttachmentServingRow servingRow = new AttachmentServingRow(
                attId, userId, "attachments/ephemeral.png", created,
                "image/png", 8L, UUID.randomUUID(), created.minusSeconds(10), null,
                created.plusSeconds(3600), false, UUID.randomUUID());
        when(attachmentService.assertStorageKeyReadable("attachments/ephemeral.png", userId))
                .thenReturn(Optional.of(servingRow));
        when(storage.open("attachments/ephemeral.png"))
                .thenReturn(new StorageService.StreamHandle(new ByteArrayInputStream(new byte[8]), 8L));

        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE,
                "/api/v1/files/attachments/ephemeral.png");
        String wouldMatchEtag = MediaResponseHelper.strongEtag(attId, created);
        req.addHeader("If-None-Match", wouldMatchEtag);

        ResponseEntity<?> fileResp = fileController.serve(req, new JwtPrincipal(userId));
        assertThat(fileResp.getStatusCode().value()).isEqualTo(200);
        assertThat(fileResp.getHeaders().getETag()).isNull();
        assertThat(fileResp.getHeaders().getCacheControl()).contains("no-store");

        AttachmentService.LoadedAttachment ephemeralMeta =
                new AttachmentService.LoadedAttachment(row, "attachments/ephemeral.png", true);
        when(attachmentService.loadAttachmentMetadata(attId, userId))
                .thenReturn(ephemeralMeta);
        when(attachmentService.openContent(ephemeralMeta))
                .thenReturn(new AttachmentService.AttachmentContent(
                        row,
                        new StorageService.StreamHandle(new ByteArrayInputStream(new byte[8]), 8L),
                        true));

        ResponseEntity<?> contentResp = attachmentController.content(
                new JwtPrincipal(userId), attId, wouldMatchEtag);
        assertThat(contentResp.getStatusCode().value()).isEqualTo(200);
        assertThat(contentResp.getHeaders().getETag()).isNull();
        assertThat(contentResp.getHeaders().getCacheControl()).contains("no-store");
    }

}
