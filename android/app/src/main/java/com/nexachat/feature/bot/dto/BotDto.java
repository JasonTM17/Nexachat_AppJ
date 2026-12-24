package com.nexachat.feature.bot.dto;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Reflective Moshi bean; verified copies have immutable verified bot/command metadata. */
public final class BotDto {
    public static final String KIND_BUILTIN = "BUILTIN";
    public static final String KIND_EXTERNAL = "EXTERNAL";
    public static final long INITIAL_METADATA_VERSION = 1L;
    public static final int MAX_COMMANDS = 100;

    private static final Pattern COMMAND_NAME = Pattern.compile("[a-z0-9_]{1,32}");

    @Nullable private final String id;
    @Nullable private final String username;
    @Nullable private final String displayName;
    @Nullable private final String description;
    @Nullable private final Boolean installed;
    @Nullable private final List<Command> commands;
    @Nullable private final String kind;
    @Nullable private final Boolean enabled;
    @Nullable private final Long metadataVersion;

    public BotDto() {
        this.id = null;
        this.username = null;
        this.displayName = null;
        this.description = null;
        this.installed = null;
        this.commands = null;
        this.kind = null;
        this.enabled = null;
        this.metadataVersion = null;
    }

    /** Legacy constructor kept source-compatible; project as a built-in metadata-v1 profile. */
    public BotDto(String id, String username, String displayName, String description,
                  Boolean installed, List<Command> commands) {
        this(id, username, displayName, description, installed, commands,
                KIND_BUILTIN, Boolean.TRUE, INITIAL_METADATA_VERSION);
    }

    public BotDto(String id, String username, String displayName, String description,
                  Boolean installed, List<Command> commands, String kind, Boolean enabled,
                  Long metadataVersion) {
        this.id = id;
        this.username = username;
        this.displayName = displayName;
        this.description = description;
        this.installed = installed;
        this.commands = commands == null ? null : List.copyOf(commands);
        this.kind = kind;
        this.enabled = enabled;
        this.metadataVersion = metadataVersion;
    }

    @Nullable public String getId() { return id; }
    @Nullable public String getUsername() { return username; }
    @Nullable public String getDisplayName() { return displayName; }
    @Nullable public String getDescription() { return description; }
    public boolean isInstalled() { return Boolean.TRUE.equals(installed); }
    @Nullable public String getKind() { return kind; }
    public boolean isEnabled() { return Boolean.TRUE.equals(enabled); }
    @Nullable public Long getMetadataVersion() { return metadataVersion; }
    public List<Command> getCommands() { return commands == null ? List.of() : commands; }

    /** Copy with the confirmed installation flag only; all other metadata is preserved. */
    public BotDto withInstalled(boolean installed) {
        return new BotDto(id, username, displayName, description, installed, commands,
                kind, enabled, metadataVersion);
    }

    @Nullable
    public BotDto verifiedCopy() {
        if (blank(id) || blank(username) || blank(displayName) || description == null
                || installed == null || commands == null || commands.size() > MAX_COMMANDS
                || !validKind(kind) || enabled == null || metadataVersion == null
                || metadataVersion < INITIAL_METADATA_VERSION) return null;
        List<Command> copy = new ArrayList<>();
        for (Command command : commands) {
            if (command == null || blank(command.command) || command.description == null
                    || blank(command.description) || blank(command.usage)
                    || !COMMAND_NAME.matcher(command.command).matches()) return null;
            copy.add(new Command(command.command, command.description, command.usage));
        }
        return new BotDto(id, username, displayName, description, installed, copy,
                kind, enabled, metadataVersion);
    }

    private static boolean validKind(@Nullable String value) {
        return KIND_BUILTIN.equals(value) || KIND_EXTERNAL.equals(value);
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
