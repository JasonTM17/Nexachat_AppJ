package com.nexachat.feature.bot;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** Conversation catalog, confirmed installation flags and authoritative permissions. */
public final class ConversationBotsDto {
    @Nullable private final List<BotDto> bots;
    @Nullable private final Boolean canManage;
    @Nullable private final Boolean available;
    @Nullable private final String unavailableReason;

    public ConversationBotsDto() { this(null, null, null, null); }
    public ConversationBotsDto(List<BotDto> bots, Boolean canManage, Boolean available,
                               String unavailableReason) {
        this.bots = bots == null ? null : List.copyOf(bots);
        this.canManage = canManage;
        this.available = available;
        this.unavailableReason = unavailableReason;
    }
    public List<BotDto> getBots() { return bots == null ? List.of() : bots; }
    public boolean canManage() { return Boolean.TRUE.equals(canManage); }
    public boolean isAvailable() { return Boolean.TRUE.equals(available); }
    @Nullable public String getUnavailableReason() { return unavailableReason; }
    @Nullable public BotDto findBot(String username) {
        for (BotDto bot : getBots()) {
            if (bot != null && username != null && username.equals(bot.getUsername())) return bot;
        }
        return null;
    }

    @Nullable
    ConversationBotsDto verifiedCopy() {
        if (bots == null || canManage == null || available == null) return null;
        List<BotDto> copy = new ArrayList<>();
        for (BotDto bot : bots) {
            BotDto verified = bot == null ? null : bot.verifiedCopy();
            if (verified == null) return null;
            copy.add(verified);
        }
        return new ConversationBotsDto(copy, canManage, available, unavailableReason);
    }
}
