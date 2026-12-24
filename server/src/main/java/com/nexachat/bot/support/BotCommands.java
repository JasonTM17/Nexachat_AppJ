package com.nexachat.bot.support;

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
    private static final int MAX_TEXT_LENGTH = 10000;
    public record Reply(BotCatalog.Bot bot, String content) {}

    /** Anchored parsed slash form shared by legacy handlers and the dynamic router. */
    public record ParsedCommand(String command, String targetUsername, String arguments) {}

    /** Parse with the original anchored ASCII command/target grammar and bounded length. */
    public static Optional<ParsedCommand> parse(String text) {
        if (text == null || text.length() > MAX_TEXT_LENGTH) return Optional.empty();
        var matcher = TOKEN.matcher(text);
        if (!matcher.matches()) return Optional.empty();
        return Optional.of(new ParsedCommand(
            matcher.group(1).toLowerCase(Locale.ROOT),
            matcher.group(2) == null ? null : matcher.group(2).toLowerCase(Locale.ROOT),
            matcher.group(3) == null ? "" : matcher.group(3)));
    }

    public Optional<Reply> respond(UUID sourceId, Instant sourceTime, String text,
                                    List<BotCatalog.Bot> installed) {
        if (installed.isEmpty()) return Optional.empty();
        Optional<ParsedCommand> parsed = parse(text);
        if (parsed.isEmpty()) return Optional.empty();
        String command = parsed.get().command();
        String target = parsed.get().targetUsername();
        String args = parsed.get().arguments();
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
        return Optional.of(new Reply(bot, formatContent(bot, body)));
    }

    /** Bot-attributed bounded content shared by built-in replies and platform guidance. */
    public static String formatContent(BotCatalog.Bot bot, String body) {
        return boundContent(bot.displayName() + " (@" + bot.username() + ")\n" + body);
    }

    /** Bound content to the original 10000 UTF-16 unit limit without splitting a surrogate pair. */
    public static String boundContent(String content) {
        if (content.length() <= MAX_TEXT_LENGTH) return content;
        int end = Character.isHighSurrogate(content.charAt(MAX_TEXT_LENGTH - 1))
            ? MAX_TEXT_LENGTH - 1 : MAX_TEXT_LENGTH;
        return content.substring(0, end);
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
