package com.nexachat.conversation.event;

import java.time.Instant;
import java.util.UUID;
/**
 * Domain event published when a group-call room changes occupancy (join/leave/expiry).
 * {@code started} is true only on the 0 -&gt; 1 live-seat transition; {@code ended} is
 * true only when the last live seat leaves or expires.
 */
public record GroupCallStateEvent(
        UUID conversationId,
        String groupTitle,
        UUID actorUserId,
        String actorDisplayName,
        boolean started,
        boolean ended,
        boolean video,
        Instant occurredAt
) {
}
