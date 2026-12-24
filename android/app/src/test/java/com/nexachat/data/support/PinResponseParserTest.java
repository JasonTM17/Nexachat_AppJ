package com.nexachat.data.support;

import com.squareup.moshi.Moshi;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
public class PinResponseParserTest {
    private final PinResponseParser parser = new PinResponseParser(new Moshi.Builder().build());

    @Test
    public void mixedEntriesPreserveWireOrderAndIgnoreEmptyIds() throws Exception {
        var result = parser.parse("chat", """
                {"pins":["first",{"messageId":"second"},"",{"message":{"id":"third"}}]}
                """, 1000L);
        assertEquals(3, result.pins().size());
        assertEquals("first", result.pins().get(0).getMessageId());
        assertEquals("second", result.pins().get(1).getMessageId());
        assertEquals("third", result.pins().get(2).getMessageId());
        assertEquals(997L, result.pins().get(2).getPinnedAt());
        assertEquals("chat", result.pins().get(2).getConversationId());
    }

    @Test
    public void unrelatedObjectCannotCreatePins() throws Exception {
        var result = parser.parse("chat", "{}", 42L);
        assertTrue(result.pins().isEmpty());
        assertTrue(result.embedded().isEmpty());
    }
}
