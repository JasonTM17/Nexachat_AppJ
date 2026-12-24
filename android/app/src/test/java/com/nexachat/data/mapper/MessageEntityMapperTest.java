package com.nexachat.data.mapper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.entity.MessageReactionEntity;
import com.nexachat.core.network.dto.ReactionSummaryDto;
import java.util.List;
import org.junit.Test;
public class MessageEntityMapperTest {
    @Test public void tombstoneClearsMentionsButKeepsSyncEncryptionAndExpiryMetadata() {
        MessageEntity source = new MessageEntity("m", "chat", 9L, "sender", null, "TEXT",
                "hello", "client", "reply", null, null, 1L, "[]", 2L, null,
                "[{}]", true, 7L, 3L, true, false, true, 99L);

        MessageEntity tombstone = MessageEntityMapper.copyMessage(source, "", null, 2L, 4L, null);

        assertEquals("[]", tombstone.getMentionsJson());
        assertFalse(tombstone.isMentionAll());
        assertNull(tombstone.getAttachmentsJson());
        assertEquals(7L, tombstone.getChangeVersion());
        assertEquals(3L, tombstone.getGeneration());
        assertTrue(tombstone.isEncrypted());
        assertFalse(tombstone.isDecryptFailed());
        assertTrue(tombstone.isReplyToEncrypted());
        assertEquals(Long.valueOf(99L), tombstone.getExpiresAtEpochMs());
    }

    @Test public void reactionUsesExplicitFlagBeforeResolvingMembershipForTheCurrentAccount() {
        ReactionSummaryDto explicit = new ReactionSummaryDto("like", -1, false, true, List.of("me"));
        MessageReactionEntity row = MessageEntityMapper.toReactionEntity(explicit, "m", "chat", "me");
        assertFalse(row.getReactedByMe());
        assertEquals(0, row.getCount());

        ReactionSummaryDto inferred = new ReactionSummaryDto("like", null, List.of("me", "peer"));
        MessageReactionEntity mine = MessageEntityMapper.toReactionEntity(inferred, "m", "chat", "me");
        assertTrue(mine.getReactedByMe());
        assertEquals(2, mine.getCount());
        assertFalse(MessageEntityMapper.toReactionEntity(inferred, "m", "chat", "other").getReactedByMe());
    }
}
