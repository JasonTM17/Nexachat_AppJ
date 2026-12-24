package com.nexachat.message.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;
import com.nexachat.message.entity.Message;
import com.nexachat.message.entity.MessageAttachment;
import com.nexachat.message.repository.MessageAttachmentRepository;
import com.nexachat.message.repository.MessageRepository;
public class MessageAttachmentClaimTest {
    private final MessageAttachmentRepository attachments = mock(MessageAttachmentRepository.class);
    private final MessageRepository messages = mock(MessageRepository.class);

    @Test
    public void claimDeduplicatesIdsAndBindsOnlyTheManagedRowItValidated() {
        UUID id = UUID.randomUUID();
        UUID sender = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        User owner = mock(User.class);
        MessageAttachment row = mock(MessageAttachment.class);
        Message target = mock(Message.class);
        when(owner.getId()).thenReturn(sender);
        when(row.getOwner()).thenReturn(owner);
        when(row.getMimeType()).thenReturn("image/png");
        when(attachments.findAllByIdForUpdateOrderById(List.of(id))).thenReturn(List.of(row));
        when(messages.getReferenceById(messageId)).thenReturn(target);

        var claim = MessageAttachmentClaim.lock(Message.Type.IMAGE, Arrays.asList(id, null, id), attachments);
        verifyNoInteractions(row);
        var validated = claim.validateFor(sender);
        verifyNoInteractions(messages);
        validated.bindTo(messageId, messages);
        verify(row).bindTo(target);
        verify(attachments).findAllByIdForUpdateOrderById(List.of(id));
        verifyNoMoreInteractions(attachments);
    }

    @Test
    public void missingRowIsRejectedAtValidationAfterTheReplayCheckpoint() {
        var claim = MessageAttachmentClaim.lock(Message.Type.FILE, List.of(UUID.randomUUID()), attachments);
        var error = assertThrows(ApiException.class, () -> claim.validateFor(UUID.randomUUID()));
        assertThat(error.getCode()).isEqualTo(ApiErrorCode.FILE_NOT_FOUND);
        verifyNoInteractions(messages);
    }

    @Test
    public void textWithAttachmentsFailsBeforeLocking() {
        var error = assertThrows(ApiException.class, () -> MessageAttachmentClaim.lock(
                Message.Type.TEXT, List.of(UUID.randomUUID()), attachments));
        assertThat(error.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(attachments);
    }
}
