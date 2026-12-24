package com.nexachat.feature.group.model;

import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.data.support.ChatMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
/** Only new incoming images while this group is foregrounded. Never backfill history. */
public final class GroupPhotoPolicy {
    private static final Set<String> TYPES = Set.of("image/jpeg", "image/png", "image/webp", "image/gif");
    private final String group;
    private final long openedAt;
    private long highestSeq = -1;

    public record Photo(String messageId, String id, String name, String mime) {}

    public GroupPhotoPolicy(String group, long openedAt) {
        this.group = group;
        this.openedAt = openedAt;
    }

    public List<Photo> accept(List<ChatMessage> messages, boolean privateChat) {
        long previous = highestSeq;
        List<Photo> incoming = new ArrayList<>();
        for (ChatMessage message : messages) {
            Long seq = message.getSeq();
            if (seq == null || seq <= previous || !group.equals(message.getConversationId())) continue;
            highestSeq = Math.max(highestSeq, seq);
            if (privateChat || previous == -1 || !eligible(message)) continue;
            for (AttachmentDto file : message.getAttachments()) {
                String mime = file.getMimeType();
                String id = file.getId();
                if (id != null && !id.isBlank() && mime != null && TYPES.contains(mime)) {
                    incoming.add(new Photo(message.getId(), id, file.getOriginalName(), mime));
                }
            }
        }
        highestSeq = Math.max(0, highestSeq);
        return incoming;
    }

    public boolean available(Photo photo, List<ChatMessage> messages) {
        for (ChatMessage message : messages) {
            if (!photo.messageId().equals(message.getId()) || !eligible(message)) continue;
            for (AttachmentDto attachment : message.getAttachments()) {
                if (photo.id().equals(attachment.getId()) && photo.mime().equals(attachment.getMimeType())) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean eligible(ChatMessage message) {
        return group.equals(message.getConversationId())
                && message.getCreatedAtEpochMs() >= openedAt
                && !message.getMine() && !message.isDeleted() && !message.isEncrypted()
                && !message.isDecryptFailed() && message.getExpiresAtEpochMs() == null
                && message.getAttachmentRejection() == null && MessageDto.TYPE_IMAGE.equals(message.getType());
    }
}
