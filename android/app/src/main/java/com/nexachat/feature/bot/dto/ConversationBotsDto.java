package com.nexachat.feature.bot.dto;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Conversation catalog, complete installed metadata and authoritative permissions. */
public final class ConversationBotsDto {
    public static final int MAX_INSTALLED = 32;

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
    @Nullable public BotDto findBotById(String id) {
        for (BotDto bot : getBots()) {
            if (bot != null && id != null && id.equals(bot.getId())) return bot;
        }
        return null;
    }
    public List<BotDto> installedBots() {
        List<BotDto> installed = new ArrayList<>();
        for (BotDto bot : getBots()) {
            if (bot != null && bot.isInstalled()) installed.add(bot);
        }
        return List.copyOf(installed);
    }
    public int installedCount() { return installedBots().size(); }

    @Nullable
    public ConversationBotsDto verifiedCopy() {
        if (bots == null || canManage == null || available == null) return null;
        List<BotDto> copy = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> usernames = new HashSet<>();
        int installed = 0;
        for (BotDto bot : bots) {
            BotDto verified = bot == null ? null : bot.verifiedCopy();
            if (verified == null) return null;
            if (!ids.add(verified.getId()) || !usernames.add(verified.getUsername().toLowerCase(Locale.ROOT))) {
                return null;
            }
            if (verified.isInstalled()) installed++;
            copy.add(verified);
        }
        if (installed > MAX_INSTALLED) return null;
        return new ConversationBotsDto(copy, canManage, available, unavailableReason);
    }
}
