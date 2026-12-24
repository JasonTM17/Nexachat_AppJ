package com.nexachat.bot.support;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Immutable built-in registry: API metadata and dispatch share these definitions. */
public final class BotCatalog {
    public static final String KIND_BUILTIN = "BUILTIN";
    public static final String KIND_EXTERNAL = "EXTERNAL";
    public static final long BUILTIN_METADATA_VERSION = 1L;

    public record BotCommandDto(String command, String description, String usage) {}
    public record BotDto(UUID id, String username, String displayName, String description,
                         boolean installed, List<BotCommandDto> commands,
                         String kind, boolean enabled, long metadataVersion) {
        /** Legacy constructor kept for compatible callers and built-in projections. */
        public BotDto(UUID id, String username, String displayName, String description,
                      boolean installed, List<BotCommandDto> commands) {
            this(id, username, displayName, description, installed, commands,
                    KIND_BUILTIN, true, BUILTIN_METADATA_VERSION);
        }
    }
    public record ConversationBotsDto(List<BotDto> bots, boolean canManage, boolean available,
                                      String unavailableReason) {}
    public record Bot(UUID id, String username, String displayName, String description,
                      List<BotCommandDto> commands) {
        public Bot { commands = List.copyOf(commands); }
        public BotDto dto(boolean installed) {
            return new BotDto(id, username, displayName, description, installed, commands,
                    KIND_BUILTIN, true, BUILTIN_METADATA_VERSION);
        }
        public boolean supports(String command) {
            return commands.stream().anyMatch(c -> c.command().equals(command));
        }
    }
    private static BotCommandDto command(String name, String bot, String description, String args) {
        return new BotCommandDto(name, description, "/" + name + "@" + bot + args);
    }
    private static final List<Bot> BOTS = List.of(
        new Bot(UUID.fromString("00000000-0000-4000-8000-000000000001"), "helper_bot", "Helper Bot",
            "Get command help, repeat text and check UTC time.", List.of(
                command("start", "helper_bot", "Meet Helper Bot", ""),
                command("help", "helper_bot", "Show supported commands", ""),
                command("echo", "helper_bot", "Repeat your text", " <text>"),
                command("time", "helper_bot", "Show message time in UTC", ""))),
        new Bot(UUID.fromString("00000000-0000-4000-8000-000000000002"), "dice_bot", "Dice Bot",
            "Roll a die with 2 to 100 sides.", List.of(
                command("start", "dice_bot", "Meet Dice Bot", ""),
                command("help", "dice_bot", "Show supported commands", ""),
                command("roll", "dice_bot", "Roll a die (default: 6 sides)", " [2–100]")))
    );
    private BotCatalog() {}
    public static List<Bot> all() { return BOTS; }
    public static Optional<Bot> find(String username) {
        if (username == null) return Optional.empty();
        String normalized = username.toLowerCase(Locale.ROOT);
        return BOTS.stream().filter(b -> b.username().equals(normalized)).findFirst();
    }
    public static boolean isBot(UUID id) { return BOTS.stream().anyMatch(b -> b.id().equals(id)); }
    public static List<BotDto> dtos(Set<UUID> installed) {
        return BOTS.stream().map(b -> b.dto(installed.contains(b.id()))).toList();
    }

    /** Usage suffix after "/command@username" for a built-in command definition. */
    public static String usageSuffix(Bot bot, BotCommandDto command) {
        String prefix = "/" + command.command() + "@" + bot.username();
        return command.usage().startsWith(prefix) ? command.usage().substring(prefix.length()) : command.usage();
    }
}
