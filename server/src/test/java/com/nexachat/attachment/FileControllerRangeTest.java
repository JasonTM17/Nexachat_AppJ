package com.nexachat.attachment;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.message.MessageAttachment;
import com.nexachat.message.MessageAttachmentRepository;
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

/** B4-T1: Range with DB metadata avoids 64 KB prefix/suffix sniffs; .webp resolves image/webp. */
class FileControllerRangeTest {

    @Test
    void persistedAttachmentMetadataSkipsPrefixAndSuffixSniffReadsOnRangeRequest() {
        UUID userId = UUID.randomUUID();
        StorageService storage = mock(StorageService.class);
        AttachmentService attachmentService = mock(AttachmentService.class);
        MessageAttachmentRepository repo = mock(MessageAttachmentRepository.class);
        FileController controller = new FileController(storage, attachmentService);

        MessageAttachment meta = MessageAttachment.upload(
                null, "attachments/clip.mp4", "clip.mp4", "video/mp4", 100L, null, null, null, null);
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
    void webpAvatarResolvesExplicitWebpMimeAndAttachmentContentHonorsIfNoneMatch() {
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
    void authorizedAttachmentRowIsReusedWithoutASecondStorageKeyLookup() {
        UUID userId = UUID.randomUUID();
        StorageService storage = mock(StorageService.class);
        AttachmentService attachmentService = mock(AttachmentService.class);
        MessageAttachmentRepository repo = mock(MessageAttachmentRepository.class);
        FileController controller = new FileController(storage, attachmentService);

        MessageAttachment meta = MessageAttachment.upload(
                null, "attachments/clip.mp4", "clip.mp4", "video/mp4", 100L, null, null, null, null);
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

}
