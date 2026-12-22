package com.nexachat.feature.bot;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/** Reflective Moshi bean; verified copies have immutable command metadata. */
public final class BotDto {
    @Nullable private final String id;
    @Nullable private final String username;
    @Nullable private final String displayName;
    @Nullable private final String description;
    @Nullable private final Boolean installed;
    @Nullable private final List<Command> commands;

    public BotDto() { this(null, null, null, null, null, null); }

    public BotDto(String id, String username, String displayName, String description,
                  Boolean installed, List<Command> commands) {
        this.id = id;
        this.username = username;
        this.displayName = displayName;
        this.description = description;
        this.installed = installed;
        this.commands = commands == null ? null : List.copyOf(commands);
    }

    @Nullable public String getId() { return id; }
    @Nullable public String getUsername() { return username; }
    @Nullable public String getDisplayName() { return displayName; }
    @Nullable public String getDescription() { return description; }
    public boolean isInstalled() { return Boolean.TRUE.equals(installed); }
    public List<Command> getCommands() { return commands == null ? List.of() : commands; }

    @Nullable
    BotDto verifiedCopy() {
        if (blank(id) || blank(username) || blank(displayName) || description == null
                || installed == null || commands == null) return null;
        List<Command> copy = new ArrayList<>();
        for (Command command : commands) {
            if (command == null || blank(command.command) || command.description == null
                    || blank(command.usage)) return null;
            copy.add(new Command(command.command, command.description, command.usage));
        }
        return new BotDto(id, username, displayName, description, installed, copy);
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }

    public static final class Command {
        @Nullable private final String command;
        @Nullable private final String description;
        @Nullable private final String usage;

        public Command() { this(null, null, null); }
        public Command(String command, String description, String usage) {
            this.command = command;
            this.description = description;
            this.usage = usage;
        }
        @Nullable public String getCommand() { return command; }
        @Nullable public String getDescription() { return description; }
        @Nullable public String getUsage() { return usage; }
    }
}
