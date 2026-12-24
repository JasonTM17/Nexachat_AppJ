package com.nexachat.feature.chat.adapter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import java.util.List;
import org.junit.Test;
/** Incoming mentions highlight the bubble; my own @all/@me bubbles keep outgoing surface paint. */
public final class MessageMentionBubblePolicyTest {

    @Test
    public void ownMentionAllAndOwnDirectMentionDoNotTurnBubbleIntoMentionSurface() {
        ChatMessage ownAll = message(true, true, List.of());
        assertFalse(MessageBubbleBinder.shouldHighlightMentionBubble(ownAll, "me-1"));

        ChatMessage ownDirect = message(true, false, List.of(new MessageMention("me-1", 0, 3)));
        assertFalse(MessageBubbleBinder.shouldHighlightMentionBubble(ownDirect, "me-1"));
    }

    @Test
    public void incomingMentionOfMeAndMentionAllStillHighlight() {
        ChatMessage peerAll = message(false, true, List.of());
        assertTrue(MessageBubbleBinder.shouldHighlightMentionBubble(peerAll, "me-1"));

        ChatMessage peerDirect = message(false, false, List.of(new MessageMention("me-1", 0, 3)));
        assertTrue(MessageBubbleBinder.shouldHighlightMentionBubble(peerDirect, "me-1"));

        ChatMessage peerOtherMention = message(false, false,
                List.of(new MessageMention("someone-else", 0, 3)));
        assertFalse(MessageBubbleBinder.shouldHighlightMentionBubble(peerOtherMention, "me-1"));
    }

    private static ChatMessage message(boolean mine, boolean mentionAll, List<MessageMention> mentions) {
        return new ChatMessage(
                "m-1", "c-1", 1L, mine ? "me-1" : "peer-1", "Sender",
                MessageDto.TYPE_TEXT, "@all chào cả nhà", null, null, null, 1_000L,
                "cm-1", DeliveryStatus.SENT, mine, List.of(), List.of(), null, null,
                mentions, mentionAll, false, false, false, false, null, null);
    }
}
