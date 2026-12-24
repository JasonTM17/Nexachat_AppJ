package com.nexachat.e2ee.event;

import java.util.UUID;
/**
 * Published inside the E2EE toggle transaction only when a DIRECT conversation
 * switches from disabled to enabled. Listeners that must purge state which is
 * not allowed to survive in an encrypted conversation (for example active
 * live-location sessions) consume it AFTER COMMIT so a rolled-back switch has
 * no side effects.
 */
public record ConversationE2eeEnabledEvent(UUID conversationId) {
}
