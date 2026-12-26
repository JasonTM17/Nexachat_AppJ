package com.nexachat.attachment;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.repository.MessageAttachmentRepository;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.HandlerMapping;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.attachment.controller.AttachmentController;
import com.nexachat.attachment.controller.FileController;
import com.nexachat.attachment.service.AttachmentService;
import com.nexachat.attachment.service.StorageService;
/** B4-T2: Deterministic StreamHandle closure when response header assembly throws. */
public class StreamLeakTest {

    @Test
    public void closesStreamHandlesAcrossFileAndAttachmentControllersWhenHeaderBuildingThrows() {
        UUID userId = UUID.randomUUID();
        StorageService storage = mock(StorageService.class);
        AttachmentService attachmentService = mock(AttachmentService.class);
        MessageAttachmentRepository repo = mock(MessageAttachmentRepository.class);
        FileController fileController = new FileController(storage, attachmentService);

        // 1. FileController.serveRange invalid DB mimeType throws InvalidMediaTypeException -> must close handle.
        AtomicBoolean rangeClosed = new AtomicBoolean(false);
        com.nexachat.message.dto.AttachmentServingRow badRangeMeta =
                new com.nexachat.message.dto.AttachmentServingRow(
                        UUID.randomUUID(), userId, "attachments/bad.mp4", java.time.Instant.parse("2026-12-01T00:00:00Z"),
                        "not/a/valid/mime/type", 10L, null, null, null, null, false, null);
        when(attachmentService.assertStorageKeyReadable("attachments/bad.mp4", userId))
                .thenReturn(Optional.of(badRangeMeta));
        when(storage.openRange("attachments/bad.mp4", 0L, 4L)).thenReturn(
                new StorageService.StreamHandle(trackingStream(rangeClosed), 10L));

        MockHttpServletRequest rangeReq = new MockHttpServletRequest();
        rangeReq.setAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE, "/api/v1/files/attachments/bad.mp4");
        rangeReq.addHeader("Range", "bytes=0-3");
        assertThatThrownBy(() -> fileController.serve(rangeReq, new JwtPrincipal(userId)))
                .isInstanceOf(RuntimeException.class);
        assertThat(rangeClosed.get()).isTrue();

        // 2. AttachmentController.content -> must close AttachmentContent handle on header exception.
        AtomicBoolean attachmentClosed = new AtomicBoolean(false);
        AttachmentController attachmentController = new AttachmentController(attachmentService);
        UUID attachmentId = UUID.randomUUID();
        MessageAttachment badAttachMeta = MessageAttachment.upload(
                null, "attachments/bad.bin", "bad.bin", "invalid//mime", 5L, null, null, null, null);
        ReflectionTestUtils.setField(badAttachMeta, "id", attachmentId);
        AttachmentService.LoadedAttachment badLoaded =
                new AttachmentService.LoadedAttachment(badAttachMeta, "attachments/bad.bin");
        when(attachmentService.loadAttachmentMetadata(attachmentId, userId)).thenReturn(badLoaded);
        when(attachmentService.openContent(badLoaded)).thenReturn(
                new AttachmentService.AttachmentContent(
                        badAttachMeta,
                        new StorageService.StreamHandle(trackingStream(attachmentClosed), 5L)));

        assertThatThrownBy(() -> attachmentController.content(new JwtPrincipal(userId), attachmentId, null))
                .isInstanceOf(RuntimeException.class);
        assertThat(attachmentClosed.get()).isTrue();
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
