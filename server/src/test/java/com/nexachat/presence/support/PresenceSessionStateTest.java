package com.nexachat.presence.support;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.util.UUID;
import org.junit.jupiter.api.Test;
/** Active-conversation admission rules backing the push suppression gate. */
public class PresenceSessionStateTest {

    private final PresenceSessionState state = new PresenceSessionState();
    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID otherConversationId = UUID.randomUUID();

    @Test
    public void offlineMemberIsNeverActive() {
        state.markActiveConversation(userId, conversationId);
        assertFalse(state.isActiveIn(userId, conversationId,
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS));
    }

    @Test
    public void onlineMemberIsActiveOnlyForTheReportedConversationWhileFresh() {
        state.setOnline(userId, true);
        state.markActiveConversation(userId, conversationId);

        assertTrue(state.isActiveIn(userId, conversationId,
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS));
        assertFalse(state.isActiveIn(userId, otherConversationId,
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS));
        // A half-open socket stops refreshing: once the report ages past the
        // TTL the member stops being suppressed and pushes flow again.
        assertFalse(state.isActiveIn(userId, conversationId, 0,
                System.currentTimeMillis() + 10_000));
    }

    @Test
    public void clearingTheReportEndsSuppressionImmediately() {
        state.setOnline(userId, true);
        state.markActiveConversation(userId, conversationId);
        state.clearActiveConversation(userId);

        assertFalse(state.isActiveIn(userId, conversationId,
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS));
    }

    @Test
    public void nullArgumentsAreRejectedGracefully() {
        state.markActiveConversation(userId, null);
        state.clearActiveConversation(null);
        assertFalse(state.isActiveIn(userId, null,
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS));
    }

    @Test
    public void disconnectRemovesActiveConversationAndPruneCleansExpiredEntries() {
        state.setOnline(userId, true);
        state.markActiveConversation(userId, conversationId, 1_000L);
        assertTrue(state.activeConversationCount() == 1);

        state.setOnline(userId, false);
        assertTrue(state.activeConversationCount() == 0);
        assertFalse(state.isActiveIn(userId, conversationId,
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS, 2_000L));

        UUID secondUser = UUID.randomUUID();
        state.setOnline(secondUser, true);
        state.markActiveConversation(secondUser, conversationId, 1_000L);
        state.pruneExpiredActive(1_000L + PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS + 1L);
        assertTrue(state.activeConversationCount() == 0);
    }
}
