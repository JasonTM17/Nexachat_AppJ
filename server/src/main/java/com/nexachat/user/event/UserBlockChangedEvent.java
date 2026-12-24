package com.nexachat.user.event;

import java.util.UUID;
/**
 * Published after a block edge is created or removed (AFTER_COMMIT) so the
 * Firebase RTDB {@code blocked/{blockerId}/{blockedId}} mirror can be
 * projected from the durable {@code user_blocks} state. Carries the final
 * edge state so listeners can fail closed (a {@code blocked=true} projection
 * that cannot be written is retried, never skipped).
 */
public record UserBlockChangedEvent(UUID blockerId, UUID blockedId, boolean blocked) {
}
