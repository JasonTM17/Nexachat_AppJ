package com.nexachat.call;

import java.util.UUID;

/** Published when a ringing call is accepted by the callee. */
public record CallAcceptedEvent(UUID callId, UUID acceptingUserId) {
}
