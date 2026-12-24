package com.nexachat.location.dto;

import java.time.Instant;
import java.util.UUID;
/**
 * Ephemeral broadcast body for a {@code LOCATION_LIVE_UPDATED} frame. The
 * outbound membership/block interceptor gates delivery per recipient, and the
 * absolute {@code expiresAt} lets clients finalize the session without a server
 * round-trip after a restart. Never persisted.
 */
public record LiveLocationPayload(
        UUID sessionId,
        UUID userId,
        double lat,
        double lon,
        Instant expiresAt,
        String status) {
}
