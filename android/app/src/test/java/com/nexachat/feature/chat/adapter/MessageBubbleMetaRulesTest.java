package com.nexachat.feature.chat.adapter;

import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.model.DeliveryStatus;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
public final class MessageBubbleMetaRulesTest {

    @Test
    public void callLogSystemRowKeepsTimestampWithoutReceiptMeta() {
        ChatMessage callLog = new ChatMessage(
                "call-1", "conv-1", 1L, "u1", "Alice",
                MessageDto.TYPE_TEXT, "CALL|missed", null, null, null,
                1_700_000_123_000L, null, DeliveryStatus.SENT, false,
                Collections.emptyList(), Collections.emptyList(), null, null);

        assertEquals(
                MessageBubbleMetaRules.MetaRowPolicy.TIMESTAMP_WITHOUT_RECEIPTS,
                MessageBubbleMetaRules.policyFor(callLog));
        assertNotEquals(MessageBubbleMetaRules.MetaRowPolicy.HIDDEN,
                MessageBubbleMetaRules.policyFor(callLog));
    }

    @Test
    public void useMediaMetaPillHighlightsStickersAndMediaOnlyRowsOverWallpaper() {
        assertTrue(MessageBubbleMetaRules.isBorderlessRow(true, false));
        assertTrue(MessageBubbleMetaRules.isBorderlessRow(false, true));
        assertFalse(MessageBubbleMetaRules.isBorderlessRow(false, false));

        assertTrue(MessageBubbleMetaRules.useMediaMetaPill(true, true));
        assertFalse(MessageBubbleMetaRules.useMediaMetaPill(true, false));
        assertFalse(MessageBubbleMetaRules.useMediaMetaPill(false, true));
        assertFalse(MessageBubbleMetaRules.useMediaMetaPill(false, false));
    }

    @Test
    public void formatVideoDurationDisplaysLengthOnlyWhenPositive() {
        assertNull(MessageBubbleMetaRules.formatVideoDuration(null));
        assertNull(MessageBubbleMetaRules.formatVideoDuration(0L));
        assertNull(MessageBubbleMetaRules.formatVideoDuration(-250L));
        assertEquals("0:01", MessageBubbleMetaRules.formatVideoDuration(450L));
        assertEquals("0:08", MessageBubbleMetaRules.formatVideoDuration(8_000L));
        assertEquals("1:15", MessageBubbleMetaRules.formatVideoDuration(75_000L));
    }
}
