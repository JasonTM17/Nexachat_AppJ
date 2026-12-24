package com.nexachat.call.event;

import java.util.UUID;
/** Published when a ringing call is accepted by the callee. */
public record CallAcceptedEvent(UUID callId, UUID acceptingUserId) {
}
