package com.nexachat.bot;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** Bounded pure handlers. Only explicitly installed bots and anchored commands are routed. */
public final class BotCommands {
    private static final Pattern TOKEN = Pattern.compile(
        "^/([a-z0-9_]{1,32})(?:@([a-z0-9_]{1,32}))?(?:\\s([\\s\\S]*))?$", Pattern.CASE_INSENSITIVE);
    public record Reply(BotCatalog.Bot bot, String content) {}

    public Optional<Reply> respond(UUID sourceId, Instant sourceTime, String text,
                                    List<BotCatalog.Bot> installed) {
        if (text == null || text.length() > 10000 || installed.isEmpty()) return Optional.empty();
        var matcher = TOKEN.matcher(text);
        if (!matcher.matches()) return Optional.empty();
        String command = matcher.group(1).toLowerCase(Locale.ROOT);
        String target = matcher.group(2) == null ? null : matcher.group(2).toLowerCase(Locale.ROOT);
        String args = matcher.group(3) == null ? "" : matcher.group(3);
        List<BotCatalog.Bot> candidates = installed.stream()
            .filter(b -> (target == null || b.username().equals(target)) && b.supports(command)).toList();
        BotCatalog.Bot bot;
        String body;
        if (candidates.size() != 1) {
            bot = installed.getFirst();
            String guidance = installed.stream().map(b -> "/help@" + b.username()).collect(Collectors.joining("\n"));
            if (candidates.size() > 1) {
                body = "Choose a bot:\n" + candidates.stream().map(b -> "/" + command + "@" + b.username()).collect(Collectors.joining("\n"));
            } else if (target != null && installed.stream().noneMatch(b -> b.username().equals(target))) {
                body = "@" + target + " is not installed in this chat. Open Bots to enable a bot.\n" + guidance;
            } else {
                body = "Unknown command. Available help:\n" + guidance;
            }
        } else {
            bot = candidates.getFirst();
            body = switch (command) {
                case "start", "help" -> bot.description() + "\n" + bot.commands().stream()
                    .map(c -> c.usage() + " — " + c.description()).collect(Collectors.joining("\n"));
                case "echo" -> args.isBlank() ? "Usage: /echo@helper_bot <text>" : args;
                case "time" -> sourceTime + " (UTC)";
                case "roll" -> roll(sourceId, args);
                default -> throw new IllegalStateException("Catalog command has no handler: " + command);
            };
        }
        String content = bot.displayName() + " (@" + bot.username() + ")\n" + body;
        if (content.length() > 10000) {
            int end = Character.isHighSurrogate(content.charAt(9999)) ? 9999 : 10000;
            content = content.substring(0, end);
        }
        return Optional.of(new Reply(bot, content));
    }
    private static String roll(UUID sourceId, String args) {
        int sides = 6;
        try {
            if (!args.isBlank()) sides = Integer.parseInt(args.strip());
            if (sides < 2 || sides > 100) throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
            return "Usage: /roll@dice_bot [2–100] (default: 6)";
        }
        return "Rolled " + (Math.floorMod(sourceId.hashCode(), sides) + 1) + " (d" + sides + ")";
    }
}
