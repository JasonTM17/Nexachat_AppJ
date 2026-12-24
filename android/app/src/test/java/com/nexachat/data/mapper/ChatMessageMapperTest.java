package com.nexachat.data.mapper;

import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.network.dto.AttachmentDto;
import com.squareup.moshi.Moshi;
import com.squareup.moshi.Types;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import com.nexachat.data.support.ReactionChip;
import com.nexachat.data.support.StagedUploadMetadata;
public class ChatMessageMapperTest {
    @Test
    public void expiredRowHidesBodyAndReactionsEvenBeforeDeletionArrives() {
        var moshi = new Moshi.Builder().build();
        var now = new AtomicLong(998L);
        var mapper = new ChatMessageMapper(
                moshi.adapter(Types.newParameterizedType(List.class, AttachmentDto.class)),
                new StagedUploadMetadata(moshi.adapter(Object.class)), now::get);
        var row = new MessageEntity("message", "chat", 1L, "other", "Sender", "TEXT",
                "expired", null, null, null, null, 100L, null, null, null, "[]", false,
                1L, 0L, false, false, false, 999L);
        var reactions = List.of(new ReactionChip("👍", 1, false));
        var visible = mapper.toChatMessage(row, "viewer", reactions);
        assertEquals("expired", visible.getContent());
        assertEquals(reactions, visible.getReactions());

        now.set(999L);
        var message = mapper.toChatMessage(row, "viewer", reactions);
        assertTrue(message.isDeleted());
        assertEquals(Long.valueOf(999L), message.getDeletedAtEpochMs());
        assertEquals("", message.getContent());
        assertTrue(message.getReactions().isEmpty());
    }
}
