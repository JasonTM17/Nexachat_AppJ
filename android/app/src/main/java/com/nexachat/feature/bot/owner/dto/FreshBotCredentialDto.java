package com.nexachat.feature.bot.owner.dto;

import androidx.annotation.Nullable;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;

/**
 * Separate transient one-time credential parse/consume type returned only by
 * create/rotate. It is never cached, persisted or logged; {@link #toString()}
 * redacts the raw token and {@link #takeToken()} consumes it once.
 */
public final class FreshBotCredentialDto {
    @Nullable private final OwnerBotDto bot;
    @Nullable private String token;
    @Nullable private final Long credentialGeneration;

    public FreshBotCredentialDto() { this(null, null, null); }

    public FreshBotCredentialDto(@Nullable OwnerBotDto bot, @Nullable String token,
                                 @Nullable Long credentialGeneration) {
        this.bot = bot;
        this.token = token;
        this.credentialGeneration = credentialGeneration;
    }

    @Nullable public OwnerBotDto getBot() { return bot; }

    /**
     * Returns the raw token once and clears the reference. Subsequent calls
     * return {@code null}; lost tokens require an explicit new rotate operation.
     */
    @Nullable public synchronized String takeToken() {
        String value = token;
        token = null;
        return value;
    }

    public synchronized boolean isConsumed() { return token == null; }

    @Nullable public Long getCredentialGeneration() { return credentialGeneration; }

    public boolean isValid() {
        if (bot == null || credentialGeneration == null || credentialGeneration < 0) return false;
        synchronized (this) {
            if (token == null || token.isEmpty()) return false;
        }
        return bot.verifiedCopy() != null;
    }

    @Override public String toString() {
        return "FreshBotCredentialDto[bot=" + bot + ", token=<redacted>, credentialGeneration="
                + credentialGeneration + "]";
    }
}
