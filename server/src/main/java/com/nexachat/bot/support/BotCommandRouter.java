package com.nexachat.bot.support;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Deterministic slash routing over the current installed registry and its
 * authoritative command definitions. Built-in behavior and guidance stay
 * identical when only built-ins are installed; once an external bot is
 * installed, mixed/external ambiguity becomes a platform SYSTEM notice
 * carrying the source actor, source message reference and a deterministic key.
 * Qualified external commands always route to the installed external bot even
 * when its advertised command list is empty or does not contain the command.
 */
public final class BotCommandRouter {

    public sealed interface RouteResult permits Builtin, External, Notice, None {
    }

    /** Legacy built-in reply (including deterministic built-in guidance). */
    public record Builtin(BotCommands.Reply reply) implements RouteResult {
    }

    /** Durable external-bot dispatch candidate; the queue consumes this in plan 03-06. */
    public record External(UUID botId, String username, String command, String arguments,
                           String text) implements RouteResult {
    }

    /** Platform-authored SYSTEM notice: source actor, source reference and deterministic key. */
    public record Notice(String content, UUID actorId, UUID sourceMessageId, UUID key)
            implements RouteResult {
    }

    /** Ordinary/ignored slash input (no installed bots, bot origin or unparseable text). */
    public record None() implements RouteResult {
    }

    public record Source(UUID messageId, UUID actorId, Instant createdAt, String text,
                         boolean fromBot) {
    }

    public record InstalledBot(UUID id, String username, String displayName, String description,
                               String kind, boolean enabled, long metadataVersion,
                               List<BotCatalog.BotCommandDto> commands) {
        public InstalledBot {
            commands = commands == null ? List.of() : List.copyOf(commands);
        }

        public boolean builtin() {
            return BotCatalog.KIND_BUILTIN.equals(kind);
        }

        public boolean supports(String command) {
            return commands.stream().anyMatch(c -> c.command().equals(command));
        }

        BotCatalog.Bot asCatalogBot() {
            return new BotCatalog.Bot(id, username, displayName, description, commands);
        }
    }

    private static final Comparator<InstalledBot> DETERMINISTIC_ORDER = (left, right) -> {
        if (left.builtin() != right.builtin()) {
            return left.builtin() ? -1 : 1;
        }
        if (left.builtin()) {
            return left.id().compareTo(right.id());
        }
        int byUsername = left.username().compareTo(right.username());
        return byUsername != 0 ? byUsername : left.id().compareTo(right.id());
    };

    private final BotCommands commands;

    public BotCommandRouter() {
        this(new BotCommands());
    }

    public BotCommandRouter(BotCommands commands) {
        this.commands = commands;
    }

    public RouteResult route(Source source, List<InstalledBot> installedInput) {
        if (source == null || source.fromBot()) {
            return new None();
        }
        Optional<BotCommands.ParsedCommand> parsedOptional = BotCommands.parse(source.text());
        if (parsedOptional.isEmpty() || installedInput == null || installedInput.isEmpty()) {
            return new None();
        }
        BotCommands.ParsedCommand parsed = parsedOptional.get();
        List<InstalledBot> installed = installedInput.stream()
                .filter(bot -> bot != null && bot.id() != null && bot.username() != null)
                .sorted(DETERMINISTIC_ORDER)
                .toList();
        if (installed.isEmpty()) {
            return new None();
        }
        List<InstalledBot> builtins = installed.stream().filter(InstalledBot::builtin).toList();
        List<InstalledBot> externals = installed.stream().filter(bot -> !bot.builtin()).toList();
        boolean hasBuiltin = !builtins.isEmpty();

        // Pure built-in installs keep the original handler/guidance semantics byte for byte.
        if (externals.isEmpty()) {
            return legacyBuiltin(source, builtins);
        }

        String target = parsed.targetUsername();
        if (target != null) {
            InstalledBot targetBot = installed.stream()
                    .filter(bot -> bot.username().equalsIgnoreCase(target))
                    .findFirst()
                    .orElse(null);
            if (targetBot == null) {
                if (hasBuiltin) {
                    return legacyBuiltin(source, builtins);
                }
                return notice(source, "@" + target
                        + " is not installed in this chat.\nInstalled bots:\n" + externalLines(externals));
            }
            if (targetBot.builtin()) {
                return legacyBuiltin(source, builtins);
            }
            // Qualified external commands bypass advertised metadata: empty/unknown lists still dispatch.
            return new External(targetBot.id(), targetBot.username(), parsed.command(),
                    parsed.arguments(), source.text());
        }

        List<InstalledBot> candidates = installed.stream()
                .filter(bot -> bot.supports(parsed.command()))
                .toList();
        if (candidates.size() == 1) {
            InstalledBot only = candidates.getFirst();
            return only.builtin()
                    ? legacyBuiltin(source, builtins)
                    : new External(only.id(), only.username(), parsed.command(),
                    parsed.arguments(), source.text());
        }
        if (candidates.size() > 1) {
            boolean anyExternal = candidates.stream().anyMatch(bot -> !bot.builtin());
            if (anyExternal) {
                return notice(source, choiceNotice(parsed.command(), candidates));
            }
            return legacyBuiltin(source, builtins);
        }
        if (hasBuiltin) {
            return legacyBuiltin(source, builtins);
        }
        return notice(source, "No installed bot supports /" + parsed.command()
                + ".\nInstalled bots:\n" + externalLines(externals));
    }

    private RouteResult legacyBuiltin(Source source, List<InstalledBot> builtins) {
        List<BotCatalog.Bot> catalogBots = builtins.stream().map(InstalledBot::asCatalogBot).toList();
        return commands.respond(source.messageId(), source.createdAt(), source.text(), catalogBots)
                .<RouteResult>map(Builtin::new)
                .orElseGet(None::new);
    }

    private static String choiceNotice(String command, List<InstalledBot> candidates) {
        return BotCommands.boundContent("Choose a bot:\n" + candidates.stream()
                .map(bot -> "/" + command + "@" + bot.username())
                .collect(Collectors.joining("\n")));
    }

    private static String externalLines(List<InstalledBot> externals) {
        return BotCommands.boundContent(externals.stream()
                .map(bot -> "@" + bot.username())
                .collect(Collectors.joining("\n")));
    }

    private static Notice notice(Source source, String content) {
        String bounded = BotCommands.boundContent(content);
        UUID key = UUID.nameUUIDFromBytes(("nexachat:bot-routing-notice:"
                + source.messageId() + ":" + bounded).getBytes(StandardCharsets.UTF_8));
        return new Notice(bounded, source.actorId(), source.messageId(), key);
    }
}
