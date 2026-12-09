package com.nexachat.presence;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Active-conversation admission rules backing the push suppression gate. */
class PresenceSessionStateTest {

    private final PresenceSessionState state = new PresenceSessionState();
    private final UUID userId = UUID.randomUUID();
    private final UUID conversationId = UUID.randomUUID();
    private final UUID otherConversationId = UUID.randomUUID();

    @Test
    void offlineMemberIsNeverActive() {
        state.markActiveConversation(userId, conversationId);
        assertFalse(state.isActiveIn(userId, conversationId,
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS));
    }

    @Test
    void onlineMemberIsActiveOnlyForTheReportedConversationWhileFresh() {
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
    void clearingTheReportEndsSuppressionImmediately() {
        state.setOnline(userId, true);
        state.markActiveConversation(userId, conversationId);
        state.clearActiveConversation(userId);

        assertFalse(state.isActiveIn(userId, conversationId,
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS));
    }

    @Test
    void nullArgumentsAreRejectedGracefully() {
        state.markActiveConversation(userId, null);
        state.clearActiveConversation(null);
        assertFalse(state.isActiveIn(userId, null,
                PresenceSessionState.ACTIVE_CONVERSATION_TTL_MS));
    }
}
