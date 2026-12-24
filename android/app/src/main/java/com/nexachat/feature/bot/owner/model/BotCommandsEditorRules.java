package com.nexachat.feature.bot.owner.model;


import com.nexachat.feature.bot.owner.dto.OwnerBotDtos;
import androidx.annotation.Nullable;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsRequest;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.Moshi;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure ordered command-editor rules. Validation is atomic: an invalid draft
 * never yields a request. Serialized UTF-8 JSON bytes (including escaping and
 * whitespace produced by the wire adapter) are measured against the 512 KiB
 * command-body limit accepted by the server.
 */
public final class BotCommandsEditorRules {
    public static final int MAX_COMMANDS = OwnerBotDtos.MAX_COMMANDS;
    public static final int MAX_NAME_CODE_POINTS = OwnerBotDtos.MAX_COMMAND_NAME_LENGTH;
    public static final int MAX_DESCRIPTION_CODE_POINTS =
            OwnerBotDtos.MAX_COMMAND_DESCRIPTION_CODE_POINTS;
    public static final int MAX_USAGE_SUFFIX_CODE_POINTS =
            OwnerBotDtos.MAX_USAGE_SUFFIX_CODE_POINTS;
    public static final int MAX_BODY_BYTES = OwnerBotDtos.MAX_COMMAND_BODY_BYTES;

    private static final Moshi MOSHI = new Moshi.Builder().build();
    private static final JsonAdapter<CommandsRequest> ADAPTER =
            MOSHI.adapter(CommandsRequest.class);

    private BotCommandsEditorRules() { }

    /** One editable native row; suffix is optional and never part of the name. */
    public record Row(@Nullable String command, @Nullable String description,
                      @Nullable String usageSuffix) {
        @Nullable public String getCommand() { return command; }
        @Nullable public String getDescription() { return description; }
        @Nullable public String getUsageSuffix() { return usageSuffix; }
    }

    /** Exact editor field path plus a stable validation code. */
    public record FieldError(String field, String code, int index) {
        public String getField() { return field; }
        public String getCode() { return code; }
        public int getIndex() { return index; }
    }

    public record Result(boolean valid, List<FieldError> errors,
                         @Nullable CommandsRequest request, int serializedBytes) {
        public Result {
            errors = List.copyOf(errors);
        }

        public boolean isValid() { return valid; }
        public List<FieldError> getErrors() { return errors; }
        @Nullable public CommandsRequest getRequest() { return request; }
        public int getSerializedBytes() { return serializedBytes; }
    }

    /**
     * Validates every row and only then serializes the complete ordered request.
     * Any invalid row (including duplicate names or count overflow) keeps the
     * whole draft unsaved and reports field paths for every offending row.
     */
    public static Result validate(@Nullable List<Row> rows) {
        List<FieldError> errors = new ArrayList<>();
        if (rows == null) {
            errors.add(new FieldError("commands", "required", -1));
            return new Result(false, errors, null, 0);
        }
        if (rows.size() > MAX_COMMANDS) {
            errors.add(new FieldError("commands", "count", -1));
        }
        Set<String> names = new HashSet<>();
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (row == null) {
                errors.add(new FieldError("commands[" + i + "]", "required", i));
                continue;
            }
            String name = row.command();
            if (name == null || name.isEmpty()) {
                errors.add(new FieldError("commands[" + i + "].command", "required", i));
            } else if (name.length() > MAX_NAME_CODE_POINTS || !isAsciiCommandName(name)) {
                errors.add(new FieldError("commands[" + i + "].command", "invalid", i));
            } else if (!names.add(name)) {
                errors.add(new FieldError("commands[" + i + "].command", "duplicate", i));
            }
            String description = row.description();
            int descriptionLength = codePointCount(description);
            if (description == null || description.isBlank() || descriptionLength < 1) {
                errors.add(new FieldError("commands[" + i + "].description", "required", i));
            } else if (descriptionLength > MAX_DESCRIPTION_CODE_POINTS
                    || containsNul(description)) {
                errors.add(new FieldError("commands[" + i + "].description", "invalid", i));
            }
            String suffix = row.usageSuffix();
            if (suffix != null && (codePointCount(suffix) > MAX_USAGE_SUFFIX_CODE_POINTS
                    || containsNul(suffix))) {
                errors.add(new FieldError("commands[" + i + "].usageSuffix", "invalid", i));
            }
        }
        if (!errors.isEmpty()) {
            return new Result(false, errors, null, 0);
        }
        CommandsRequest request = toRequest(rows);
        String json = toJson(request);
        if (json == null) {
            errors.add(new FieldError("body", "serialization", -1));
            return new Result(false, errors, null, 0);
        }
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_BODY_BYTES) {
            errors.add(new FieldError("body", "PAYLOAD_TOO_LARGE", -1));
            return new Result(false, errors, null, bytes);
        }
        return new Result(true, List.of(), request, bytes);
    }

    /** Builds the immutable wire request from validated draft rows. */
    public static CommandsRequest toRequest(@Nullable List<Row> rows) {
        List<CommandRequest> commands = new ArrayList<>();
        if (rows != null) {
            for (Row row : rows) {
                if (row == null) continue;
                String suffix = row.usageSuffix();
                if (suffix != null && suffix.isEmpty()) suffix = null;
                commands.add(new CommandRequest(row.command(), row.description(), suffix));
            }
        }
        return new CommandsRequest(commands);
    }

    @Nullable
    public static String toJson(@Nullable CommandsRequest request) {
        if (request == null) return null;
        try {
            return ADAPTER.toJson(request);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public static int serializedBytes(@Nullable CommandsRequest request) {
        String json = toJson(request);
        return json == null ? -1 : json.getBytes(StandardCharsets.UTF_8).length;
    }

    public static boolean exceedsBodyLimit(@Nullable CommandsRequest request) {
        int bytes = serializedBytes(request);
        return bytes > MAX_BODY_BYTES;
    }

    /**
     * Derives the editable optional suffix from the authoritative usage string
     * {@code "/command@username" + suffix}; an unmatched usage yields no suffix.
     */
    public static Row fromCommand(@Nullable String username, @Nullable CommandDto command) {
        if (command == null) return new Row(null, null, null);
        String name = command.getCommand();
        String usage = command.getUsage();
        String suffix = null;
        if (username != null && name != null && usage != null) {
            String prefix = "/" + name + "@" + username;
            if (usage.startsWith(prefix)) {
                String rest = usage.substring(prefix.length());
                suffix = rest.isEmpty() ? null : rest;
            }
        }
        return new Row(name, command.getDescription(), suffix);
    }

    private static boolean isAsciiCommandName(String name) {
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
            if (!ok) return false;
        }
        return true;
    }

    private static int codePointCount(@Nullable String value) {
        return value == null ? -1 : value.codePointCount(0, value.length());
    }

    private static boolean containsNul(@Nullable String value) {
        return value != null && value.indexOf('\u0000') >= 0;
    }
}
