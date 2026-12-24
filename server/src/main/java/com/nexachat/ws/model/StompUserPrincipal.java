package com.nexachat.ws.model;

import java.security.Principal;
import java.time.Instant;
import java.util.UUID;
/**
 * Authenticated STOMP session identity: carries the typed user id while
 * {@link #getName()} returns its string form — that string is what
 * {@code DefaultUserDestinationResolver} and {@code SimpMessagingTemplate
 * .convertAndSendToUser} match for {@code /user/queue/*} routing, so it MUST be
 * the plain user id, not a {@code toString()} of a richer record.
 */
public record StompUserPrincipal(UUID userId, Instant issuedAt, Instant expiresAt,
                                 Long accessTokenVersion) implements Principal {

    public StompUserPrincipal(UUID userId, Instant issuedAt, Instant expiresAt) {
        this(userId, issuedAt, expiresAt, null);
    }

    /** Convenience identity for unit fixtures that do not model JWT claims. */
    public StompUserPrincipal(UUID userId) {
        this(userId, null, null);
    }

    @Override
    public String getName() {
        return userId.toString();
    }
}
