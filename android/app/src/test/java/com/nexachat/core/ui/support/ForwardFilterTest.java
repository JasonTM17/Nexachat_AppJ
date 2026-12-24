package com.nexachat.core.ui.support;

import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
public class ForwardFilterTest {

    @Test
    public void emptyQueryMatchesAnyConversation() {
        assertTrue(ForwardFilter.matchesQuery("NexaChat Team", ""));
        assertTrue(ForwardFilter.matchesQuery("NexaChat Team", "   "));
        assertTrue(ForwardFilter.matchesQuery("NexaChat Team", null));
    }

    @Test
    public void queryMatchesCaseAndDiacriticInsensitively() {
        assertTrue(ForwardFilter.matchesQuery("Nhóm Kỹ Thuật", "nhom"));
        assertTrue(ForwardFilter.matchesQuery("Nhóm Kỹ Thuật", "ky thuat"));
        assertTrue(ForwardFilter.matchesQuery("Lan Anh", "lan"));
        assertTrue(ForwardFilter.matchesQuery("Minh Khoa", "khoa"));
        assertFalse(ForwardFilter.matchesQuery("Minh Khoa", "dung"));
    }

    @Test
    public void mediaAndTextForwardWhileDeletedAndUnknownRemainBlocked() {
        assertTrue(ForwardFilter.canForward("TEXT", false));
        assertTrue(ForwardFilter.canForward("IMAGE", false));
        assertTrue(ForwardFilter.canForward("FILE", false));
        assertTrue(ForwardFilter.canForward("VIDEO", false));
        assertTrue(ForwardFilter.canForward("AUDIO", false));
        assertFalse("Deleted message cannot be forwarded", ForwardFilter.canForward("TEXT", true));
        assertFalse("Deleted image cannot be forwarded", ForwardFilter.canForward("IMAGE", true));
        assertFalse("Unsupported legacy type cannot be forwarded", ForwardFilter.canForward("VOICE", false));
        assertFalse("Unknown types cannot be forwarded", ForwardFilter.canForward(null, false));
    }
}
