package com.nexachat.bot.security;

import java.util.Objects;
import java.util.UUID;

/**
 * Isolated bot-API principal bound to the current credential generation.
 * It is intentionally not a {@link com.nexachat.common.dto.JwtPrincipal} and
 * carries no human roles, STOMP identity or session privileges.
 */
public record BotPrincipal(UUID botId, long credentialGeneration) {
    public BotPrincipal {
        Objects.requireNonNull(botId, "botId must not be null");
    }
}
