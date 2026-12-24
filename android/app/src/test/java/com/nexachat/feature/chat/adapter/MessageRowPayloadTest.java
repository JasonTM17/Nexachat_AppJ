package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.ReactionChip;
import java.util.List;
import org.junit.Test;
/** Partial payload selection for reaction, status/delivery, edited, deleted and pinned rows. */
public final class MessageRowPayloadTest {

    @Test
    public void reactionsOnlyChangeSelectsReactionsPayload() {
        Msg before = new Msg();
        Msg after = new Msg();
        after.reactions = List.of(new ReactionChip("👍", 1, true));
        assertEquals(MessageRowPayload.REACTIONS,
                MessageRowPayload.classify(item(before.build()), item(after.build())));
    }

    @Test
    public void statusAndDeliveryReceiptChangesSelectStatusPayload() {
        Msg before = new Msg();
        Msg after = new Msg();
        after.status = DeliveryStatus.DELIVERED;
        MessageListItem oldItem = MessageListItem.message(
                before.build(), MessageGroupPosition.SINGLE, false, false, false);
        MessageListItem newItem = MessageListItem.message(
                after.build(), MessageGroupPosition.SINGLE, false, false, true);
        assertEquals(MessageRowPayload.STATUS, MessageRowPayload.classify(oldItem, newItem));

        Msg failed = new Msg();
        failed.status = DeliveryStatus.FAILED;
        failed.pausedRefusal = true;
        Msg paused = new Msg();
        paused.status = DeliveryStatus.FAILED;
        assertEquals(MessageRowPayload.STATUS, MessageRowPayload.classify(
                item(failed.build()), item(paused.build())));
    }

    @Test
    public void pinnedSeenDeliveredAndTimestampMetaChangesSelectMetaPayload() {
        Msg base = new Msg();
        for (MessageListItem changed : List.of(
                MessageListItem.message(base.build(), MessageGroupPosition.SINGLE,
                        false, false, false, false, true, false),
                MessageListItem.message(base.build(), MessageGroupPosition.SINGLE,
                        false, true, false, false, false, false),
                MessageListItem.message(base.build(), MessageGroupPosition.SINGLE,
                        false, false, true, false, false, false),
                MessageListItem.message(base.build(), MessageGroupPosition.SINGLE,
                        false, false, false, false, false, true))) {
            assertEquals(MessageRowPayload.META,
                    MessageRowPayload.classify(item(base.build()), changed));
        }
    }

    @Test
    public void editedPlainTextSelectsEditedPayload() {
        Msg before = new Msg();
        Msg after = new Msg();
        after.content = "hello edited";
        after.editedAt = 2_000L;
        after.mentions = List.of(new MessageMention("u2", 0, 5));
        assertEquals(MessageRowPayload.EDITED,
                MessageRowPayload.classify(item(before.build()), item(after.build())));
    }

    @Test
    public void editedNonPlainTextFallsBackToFullBind() {
        Msg before = new Msg();
        Msg after = new Msg();
        after.content = "new caption";
        after.type = MessageDto.TYPE_IMAGE;
        assertNull(MessageRowPayload.classify(item(before.build()), item(after.build())));

        Msg callBefore = new Msg();
        callBefore.content = "CALL|ENDED|12";
        Msg callAfter = new Msg();
        callAfter.content = "CALL|ENDED|34";
        assertNull(MessageRowPayload.classify(item(callBefore.build()), item(callAfter.build())));

        Msg tampered = new Msg();
        tampered.decryptFailed = true;
        assertNull("decrypt-failed rows keep the full bind", MessageRowPayload.classify(
                item(tampered.build()), item(new Msg().build())));
    }

    @Test
    public void newTombstoneSelectsDeletedPayload() {
        Msg before = new Msg();
        Msg after = new Msg();
        after.deletedAt = 2_000L;
        after.content = "";
        after.reactions = List.of();
        assertEquals(MessageRowPayload.DELETED,
                MessageRowPayload.classify(item(before.build()), item(after.build())));
    }

    @Test
    public void senderOrGroupChangesSelectSenderPayload() {
        Msg base = new Msg();
        MessageListItem grouped = MessageListItem.message(
                base.build(), MessageGroupPosition.FIRST, true, false, false);
        assertEquals(MessageRowPayload.SENDER,
                MessageRowPayload.classify(item(base.build()), grouped));

        Msg renamed = new Msg();
        renamed.senderName = "Renamed";
        assertEquals(MessageRowPayload.SENDER,
                MessageRowPayload.classify(item(base.build()), item(renamed.build())));
    }

    @Test
    public void structuralOrCombinedChangesFallBackToFullBind() {
        Msg base = new Msg();
        Msg attachments = new Msg();
        attachments.attachments = List.of(new AttachmentDto("att-1", "a.png", "image/png", 10L));
        assertNull(MessageRowPayload.classify(item(base.build()), item(attachments.build())));

        Msg reactionsAndStatus = new Msg();
        reactionsAndStatus.status = DeliveryStatus.DELIVERED;
        reactionsAndStatus.reactions = List.of(new ReactionChip("❤️", 1, false));
        assertNull(MessageRowPayload.classify(item(base.build()), item(reactionsAndStatus.build())));

        Msg mineFlip = new Msg();
        mineFlip.mine = false;
        assertNull(MessageRowPayload.classify(item(base.build()), item(mineFlip.build())));

        assertEquals("identical rows have no payload",
                null, MessageRowPayload.classify(item(base.build()), item(new Msg().build())));
    }

    @Test
    public void diffCallbackExposesClassificationPayload() {
        Msg before = new Msg();
        Msg after = new Msg();
        after.reactions = List.of(new ReactionChip("🔥", 2, false));
        MessageListDiffCallback callback = new MessageListDiffCallback();
        MessageListItem oldItem = item(before.build());
        MessageListItem newItem = item(after.build());
        assertEquals(MessageRowPayload.REACTIONS, callback.getChangePayload(oldItem, newItem));
        assertNull(callback.getChangePayload(oldItem, item(before.build())));
    }

    private static MessageListItem item(ChatMessage message) {
        return MessageListItem.message(message, MessageGroupPosition.SINGLE,
                false, false, false, false, false, false);
    }

    private static final class Msg {
        String id = "m1";
        String conv = "c1";
        Long seq = 2L;
        String senderId = "u1";
        String senderName = "User";
        String type = MessageDto.TYPE_TEXT;
        String content = "hello";
        long createdAt = 1_000L;
        String clientId = "cm1";
        DeliveryStatus status = DeliveryStatus.SENT;
        boolean mine = true;
        List<AttachmentDto> attachments = List.of();
        List<ReactionChip> reactions = List.of();
        Long editedAt;
        Long deletedAt;
        List<MessageMention> mentions = List.of();
        boolean mentionAll;
        boolean encrypted;
        boolean decryptFailed;
        boolean replyToEncrypted;
        boolean pausedRefusal;
        Long expiresAt;
        ChatMessage.AttachmentRejection rejection;

        ChatMessage build() {
            return new ChatMessage(id, conv, seq, senderId, senderName, type, content,
                    null, null, null, createdAt, clientId, status, mine, attachments, reactions,
                    editedAt, deletedAt, mentions, mentionAll, encrypted, decryptFailed,
                    replyToEncrypted, pausedRefusal, expiresAt, rejection);
        }
    }
}
