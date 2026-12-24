package com.nexachat.feature.group.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.data.support.ChatMessage;
import java.util.List;
import org.junit.Test;
public final class GroupPhotoPolicyTest {
    private final GroupPhotoPolicy policy = new GroupPhotoPolicy("group", 100);

    @Test public void doesNotBackfillOrDuplicatePagingAndReplays() {
        ChatMessage first = incoming(20);
        assertTrue(policy.accept(List.of(first), false).isEmpty());
        ChatMessage next = incoming(21);
        assertEquals("photo21", policy.accept(List.of(next, first), false).get(0).id());
        assertTrue(policy.accept(List.of(next, first, incoming(10)), false).isEmpty());
        ChatMessage delayed = incoming(22);
        when(delayed.getCreatedAtEpochMs()).thenReturn(99L);
        assertTrue(policy.accept(List.of(delayed), false).isEmpty());
    }

    @Test public void excludesPrivateRemovedOutgoingAndNonImageContent() {
        policy.accept(List.of(), false);
        ChatMessage encrypted = incoming(1);
        when(encrypted.isEncrypted()).thenReturn(true);
        ChatMessage expiring = incoming(2);
        when(expiring.getExpiresAtEpochMs()).thenReturn(1000L);
        ChatMessage mine = incoming(3);
        when(mine.getMine()).thenReturn(true);
        ChatMessage sticker = incoming(4);
        when(sticker.getType()).thenReturn("STICKER");
        ChatMessage other = incoming(5);
        when(other.getConversationId()).thenReturn("other");
        ChatMessage unsafe = incoming(6);
        when(unsafe.getAttachments()).thenReturn(List.of(new AttachmentDto("id", "x.svg", "image/svg+xml")));
        ChatMessage deleted = incoming(7);
        when(deleted.isDeleted()).thenReturn(true);
        ChatMessage failed = incoming(8);
        when(failed.isDecryptFailed()).thenReturn(true);
        ChatMessage rejected = incoming(9);
        when(rejected.getAttachmentRejection()).thenReturn(ChatMessage.AttachmentRejection.MIME_NOT_ALLOWED);
        assertTrue(policy.accept(List.of(encrypted, expiring, mine, sticker, other, unsafe, deleted,
                failed, rejected), false).isEmpty());
        ChatMessage hidden = incoming(10);
        assertTrue(policy.accept(List.of(hidden), true).isEmpty());
        assertTrue(policy.accept(List.of(hidden), false).isEmpty());
    }

    @Test public void rechecksIfDeletedDuringDownload() {
        policy.accept(List.of(), false);
        ChatMessage message = incoming(1);
        var photo = policy.accept(List.of(message), false).get(0);
        assertTrue(policy.available(photo, List.of(message)));
        assertFalse(policy.available(photo, List.of()));
        when(message.isDeleted()).thenReturn(true);
        assertFalse(policy.available(photo, List.of(message)));
    }

    private ChatMessage incoming(long seq) {
        ChatMessage row = mock(ChatMessage.class);
        when(row.getId()).thenReturn("msg" + seq);
        when(row.getSeq()).thenReturn(seq);
        when(row.getConversationId()).thenReturn("group");
        when(row.getType()).thenReturn(MessageDto.TYPE_IMAGE);
        when(row.getCreatedAtEpochMs()).thenReturn(100L);
        // A non-expiring message has null here. Mockito defaults boxed Long to zero.
        when(row.getExpiresAtEpochMs()).thenReturn(null);
        when(row.getAttachments()).thenReturn(List.of(new AttachmentDto("photo" + seq, "p.jpg", "image/jpeg")));
        return row;
    }
}
