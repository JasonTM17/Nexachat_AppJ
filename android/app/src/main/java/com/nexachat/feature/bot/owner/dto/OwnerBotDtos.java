package com.nexachat.feature.bot.owner.dto;

import androidx.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reflective Moshi owner beans matching the current camelCase owner API. Stable
 * owner/delivery models never carry raw tokens, token hashes, ciphertext or
 * webhook secrets; the one-time credential response is
 * {@link FreshBotCredentialDto}.
 */
public final class OwnerBotDtos {
    private OwnerBotDtos() { }

    /** General owner request body limit (64 KiB). */
    public static final int MAX_GENERAL_BODY_BYTES = 64 * 1024;
    /** Only PUT commands may serialize raw UTF-8 JSON up to 512 KiB. */
    public static final int MAX_COMMAND_BODY_BYTES = 512 * 1024;
    public static final int MAX_COMMANDS = 100;
    public static final int MAX_COMMAND_NAME_LENGTH = 32;
    public static final int MAX_COMMAND_DESCRIPTION_CODE_POINTS = 256;
    public static final int MAX_USAGE_SUFFIX_CODE_POINTS = 128;
    public static final int MAX_DISPLAY_NAME_CODE_POINTS = 60;
    public static final int MAX_DESCRIPTION_CODE_POINTS = 512;
    public static final int MAX_WEBHOOK_SECRET_LENGTH = 256;
    public static final String SECRET_ACTION_KEEP = "KEEP";
    public static final String SECRET_ACTION_REPLACE = "REPLACE";
    public static final String SECRET_ACTION_CLEAR = "CLEAR";

    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-z][a-z0-9_]{4,31}$");
    private static final Pattern COMMAND_PATTERN = Pattern.compile("^[a-z0-9_]{1,32}$");
    private static final Pattern WEBHOOK_SECRET_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,256}$");

    public static int codePointCount(@Nullable String value) {
        return value == null ? -1 : value.codePointCount(0, value.length());
    }

    public static boolean isValidUsername(@Nullable String username) {
        return username != null && username.endsWith("bot")
                && USERNAME_PATTERN.matcher(username).matches();
    }

    public static boolean isValidDisplayName(@Nullable String displayName) {
        if (blank(displayName)) return false;
        int length = codePointCount(displayName);
        return length >= 1 && length <= MAX_DISPLAY_NAME_CODE_POINTS
                && !containsNul(displayName);
    }

    public static boolean isValidDescription(@Nullable String description) {
        if (description == null) return true;
        return codePointCount(description) <= MAX_DESCRIPTION_CODE_POINTS
                && !containsNul(description);
    }

    public static boolean isValidWebhookSecret(@Nullable String secret) {
        return secret != null && WEBHOOK_SECRET_PATTERN.matcher(secret).matches();
    }

    /** Mirrors server field bounds; the server remains the authority for uniqueness/quota. */
    public static boolean isValidCommandsRequest(@Nullable CommandsRequest request) {
        if (request == null || request.getCommands() == null
                || request.getCommands().size() > MAX_COMMANDS) return false;
        Set<String> names = new LinkedHashSet<>();
        for (CommandRequest command : request.getCommands()) {
            if (command == null) return false;
            String name = command.getCommand();
            if (name == null || !COMMAND_PATTERN.matcher(name).matches() || !names.add(name)) {
                return false;
            }
            String description = command.getDescription();
            int descriptionLength = codePointCount(description);
            if (blank(description) || descriptionLength < 1
                    || descriptionLength > MAX_COMMAND_DESCRIPTION_CODE_POINTS
                    || containsNul(description)) return false;
            String suffix = command.getUsageSuffix();
            if (suffix != null && (codePointCount(suffix) > MAX_USAGE_SUFFIX_CODE_POINTS
                    || containsNul(suffix))) return false;
        }
        return true;
    }

    private static boolean containsNul(@Nullable String value) {
        return value != null && value.indexOf('\u0000') >= 0;
    }

    private static boolean blank(@Nullable String value) {
        return value == null || value.isBlank();
    }

    // ------------------------------------------------------------- requests

    public static final class CreateBotRequest {
        @Nullable private final String username;
        @Nullable private final String displayName;
        @Nullable private final String description;

        public CreateBotRequest() { this(null, null, null); }

        public CreateBotRequest(String username, String displayName, String description) {
            this.username = username;
            this.displayName = displayName;
            this.description = description;
        }

        @Nullable public String getUsername() { return username; }
        @Nullable public String getDisplayName() { return displayName; }
        @Nullable public String getDescription() { return description; }
    }

    public static final class PatchBotRequest {
        @Nullable private final String displayName;
        @Nullable private final String description;
        @Nullable private final Boolean enabled;

        public PatchBotRequest() { this(null, null, null); }

        public PatchBotRequest(@Nullable String displayName, @Nullable String description,
                               @Nullable Boolean enabled) {
            this.displayName = displayName;
            this.description = description;
            this.enabled = enabled;
        }

        @Nullable public String getDisplayName() { return displayName; }
        @Nullable public String getDescription() { return description; }
        @Nullable public Boolean getEnabled() { return enabled; }
    }

    public static final class CommandRequest {
        @Nullable private final String command;
        @Nullable private final String description;
        @Nullable private final String usageSuffix;

        public CommandRequest() { this(null, null, null); }

        public CommandRequest(String command, String description, @Nullable String usageSuffix) {
            this.command = command;
            this.description = description;
            this.usageSuffix = usageSuffix;
        }

        @Nullable public String getCommand() { return command; }
        @Nullable public String getDescription() { return description; }
        @Nullable public String getUsageSuffix() { return usageSuffix; }
    }

    public static final class CommandsRequest {
        @Nullable private final List<CommandRequest> commands;

        public CommandsRequest() { this(null); }

        public CommandsRequest(List<CommandRequest> commands) {
            this.commands = commands == null ? null : List.copyOf(commands);
        }

        @Nullable public List<CommandRequest> getCommands() { return commands; }
    }

    /** Owner PUT webhook body; {@code secretToken} is redacted and clearable. */
    public static final class WebhookRequest {
        @Nullable private final String url;
        @Nullable private final String secretAction;
        @Nullable private String secretToken;
        @Nullable private final Boolean dropPendingUpdates;

        public WebhookRequest() { this(null, null, null, null); }

        public WebhookRequest(String url, String secretAction, @Nullable String secretToken,
                              @Nullable Boolean dropPendingUpdates) {
            this.url = url;
            this.secretAction = secretAction;
            this.secretToken = secretToken;
            this.dropPendingUpdates = dropPendingUpdates;
        }

        @Nullable public String getUrl() { return url; }
        @Nullable public String getSecretAction() { return secretAction; }
        @Nullable public synchronized String getSecretToken() { return secretToken; }
        @Nullable public Boolean getDropPendingUpdates() { return dropPendingUpdates; }

        /** Clears the transient secret reference after completion or cancellation. */
        public synchronized void clearSecret() { this.secretToken = null; }

        @Override public synchronized String toString() {
            return "WebhookRequest[url=" + url + ", secretAction=" + secretAction
                    + ", secretToken=" + (secretToken == null ? "null" : "<redacted>")
                    + ", dropPendingUpdates=" + dropPendingUpdates + "]";
        }
    }

    // ------------------------------------------------------------ responses

    public static final class CommandDto {
        @Nullable private final String command;
        @Nullable private final String description;
        @Nullable private final String usage;

        public CommandDto() { this(null, null, null); }

        public CommandDto(String command, String description, String usage) {
            this.command = command;
            this.description = description;
            this.usage = usage;
        }

        @Nullable public String getCommand() { return command; }
        @Nullable public String getDescription() { return description; }
        @Nullable public String getUsage() { return usage; }

        @Nullable public CommandDto verifiedCopy() {
            if (blank(command) || description == null || blank(usage)) return null;
            return new CommandDto(command, description, usage);
        }
    }

    public static final class DeliveryDto {
        @Nullable private final String mode;
        @Nullable private final String url;
        @Nullable private final Boolean secretConfigured;
        @Nullable private final Long pendingUpdateCount;
        @Nullable private final Long inFlightCount;
        @Nullable private final String lastSuccessAt;
        @Nullable private final String lastErrorAt;
        @Nullable private final String lastErrorCode;
        @Nullable private final String nextRetryAt;
        @Nullable private final Long generation;

        public DeliveryDto() {
            this(null, null, null, null, null, null, null, null, null, null);
        }

        public DeliveryDto(@Nullable String mode, @Nullable String url,
                           @Nullable Boolean secretConfigured,
                           @Nullable Long pendingUpdateCount, @Nullable Long inFlightCount,
                           @Nullable String lastSuccessAt, @Nullable String lastErrorAt,
                           @Nullable String lastErrorCode, @Nullable String nextRetryAt,
                           @Nullable Long generation) {
            this.mode = mode;
            this.url = url;
            this.secretConfigured = secretConfigured;
            this.pendingUpdateCount = pendingUpdateCount;
            this.inFlightCount = inFlightCount;
            this.lastSuccessAt = lastSuccessAt;
            this.lastErrorAt = lastErrorAt;
            this.lastErrorCode = lastErrorCode;
            this.nextRetryAt = nextRetryAt;
            this.generation = generation;
        }

        @Nullable public String getMode() { return mode; }
        @Nullable public String getUrl() { return url; }
        @Nullable public Boolean getSecretConfigured() { return secretConfigured; }
        public boolean isSecretConfigured() { return Boolean.TRUE.equals(secretConfigured); }
        @Nullable public Long getPendingUpdateCount() { return pendingUpdateCount; }
        @Nullable public Long getInFlightCount() { return inFlightCount; }
        @Nullable public String getLastSuccessAt() { return lastSuccessAt; }
        @Nullable public String getLastErrorAt() { return lastErrorAt; }
        @Nullable public String getLastErrorCode() { return lastErrorCode; }
        @Nullable public String getNextRetryAt() { return nextRetryAt; }
        @Nullable public Long getGeneration() { return generation; }

        @Nullable public DeliveryDto verifiedCopy() {
            if (blank(mode) || secretConfigured == null || pendingUpdateCount == null
                    || inFlightCount == null || generation == null
                    || pendingUpdateCount < 0 || inFlightCount < 0 || generation < 0) {
                return null;
            }
            if (!"POLLING".equals(mode) && !"WEBHOOK".equals(mode)) return null;
            if ("POLLING".equals(mode) && url != null) return null;
            if ("WEBHOOK".equals(mode) && blank(url)) return null;
            return new DeliveryDto(mode, url, secretConfigured, pendingUpdateCount,
                    inFlightCount, lastSuccessAt, lastErrorAt, lastErrorCode, nextRetryAt,
                    generation);
        }
    }

    /** Safe outcome of an explicit owner webhook ping test (never leaks body or secret). */
    public static final class WebhookTestResultDto {
        @Nullable private final Boolean reachable;
        @Nullable private final Integer statusCode;
        @Nullable private final String errorCode;
        @Nullable private final Long durationMs;
        @Nullable private final String testedAt;

        public WebhookTestResultDto() { this(null, null, null, null, null); }

        public WebhookTestResultDto(@Nullable Boolean reachable, @Nullable Integer statusCode,
                                    @Nullable String errorCode, @Nullable Long durationMs,
                                    @Nullable String testedAt) {
            this.reachable = reachable;
            this.statusCode = statusCode;
            this.errorCode = errorCode;
            this.durationMs = durationMs;
            this.testedAt = testedAt;
        }

        public boolean isReachable() { return Boolean.TRUE.equals(reachable); }
        @Nullable public Boolean getReachable() { return reachable; }
        public int getStatusCode() { return statusCode == null ? 0 : statusCode; }
        @Nullable public String getErrorCode() { return errorCode; }
        public long getDurationMs() { return durationMs == null ? 0L : Math.max(0L, durationMs); }
        @Nullable public String getTestedAt() { return testedAt; }

        @Nullable public WebhookTestResultDto verifiedCopy() {
            if (reachable == null || statusCode == null || durationMs == null || durationMs < 0) {
                return null;
            }
            return new WebhookTestResultDto(reachable, statusCode, errorCode, durationMs, testedAt);
        }
    }

    public static final class OwnerBotDto {
        @Nullable private final String id;
        @Nullable private final String username;
        @Nullable private final String displayName;
        @Nullable private final String description;
        @Nullable private final Boolean enabled;
        @Nullable private final List<CommandDto> commands;
        @Nullable private final Long metadataVersion;
        @Nullable private final Boolean credentialActive;
        @Nullable private final Long credentialGeneration;
        @Nullable private final String createdAt;
        @Nullable private final DeliveryDto delivery;
        @Nullable private final Boolean adminDisabled;
        @Nullable private final String adminDisabledReason;

        public OwnerBotDto() {
            this(null, null, null, null, null, null, null, null, null, null, null, null, null);
        }

        public OwnerBotDto(String id, String username, String displayName, String description,
                           Boolean enabled, List<CommandDto> commands, Long metadataVersion,
                           Boolean credentialActive, Long credentialGeneration, String createdAt,
                           DeliveryDto delivery) {
            this(id, username, displayName, description, enabled, commands, metadataVersion,
                    credentialActive, credentialGeneration, createdAt, delivery, false, null);
        }

        public OwnerBotDto(String id, String username, String displayName, String description,
                           Boolean enabled, List<CommandDto> commands, Long metadataVersion,
                           Boolean credentialActive, Long credentialGeneration, String createdAt,
                           DeliveryDto delivery, @Nullable Boolean adminDisabled,
                           @Nullable String adminDisabledReason) {
            this.id = id;
            this.username = username;
            this.displayName = displayName;
            this.description = description;
            this.enabled = enabled;
            this.commands = commands == null ? null : List.copyOf(commands);
            this.metadataVersion = metadataVersion;
            this.credentialActive = credentialActive;
            this.credentialGeneration = credentialGeneration;
            this.createdAt = createdAt;
            this.delivery = delivery;
            this.adminDisabled = adminDisabled;
            this.adminDisabledReason = adminDisabledReason;
        }

        @Nullable public String getId() { return id; }
        @Nullable public String getUsername() { return username; }
        @Nullable public String getDisplayName() { return displayName; }
        @Nullable public String getDescription() { return description; }
        @Nullable public Boolean getEnabled() { return enabled; }
        public boolean isEnabled() { return Boolean.TRUE.equals(enabled); }
        @Nullable public List<CommandDto> getCommands() { return commands; }
        @Nullable public Long getMetadataVersion() { return metadataVersion; }
        @Nullable public Boolean getCredentialActive() { return credentialActive; }
        public boolean isCredentialActive() { return Boolean.TRUE.equals(credentialActive); }
        @Nullable public Long getCredentialGeneration() { return credentialGeneration; }
        @Nullable public String getCreatedAt() { return createdAt; }
        @Nullable public DeliveryDto getDelivery() { return delivery; }
        @Nullable public Boolean getAdminDisabled() { return adminDisabled; }
        public boolean isAdminDisabled() { return Boolean.TRUE.equals(adminDisabled); }
        @Nullable public String getAdminDisabledReason() { return adminDisabledReason; }

        @Nullable public OwnerBotDto verifiedCopy() {
            if (blank(id) || blank(username) || blank(displayName)
                    || enabled == null || commands == null || metadataVersion == null
                    || credentialActive == null || credentialGeneration == null
                    || blank(createdAt) || delivery == null) {
                return null;
            }
            DeliveryDto verifiedDelivery = delivery.verifiedCopy();
            if (verifiedDelivery == null) return null;
            List<CommandDto> copy = new ArrayList<>();
            for (CommandDto command : commands) {
                CommandDto verified = command == null ? null : command.verifiedCopy();
                if (verified == null) return null;
                copy.add(verified);
            }
            return new OwnerBotDto(id, username, displayName, description, enabled, copy,
                    metadataVersion, credentialActive, credentialGeneration, createdAt,
                    verifiedDelivery, Boolean.TRUE.equals(adminDisabled), adminDisabledReason);
        }
    }

    public static final class OwnerBotPageDto {
        @Nullable private final List<OwnerBotDto> items;
        @Nullable private final String nextCursor;

        public OwnerBotPageDto() { this(null, null); }

        public OwnerBotPageDto(List<OwnerBotDto> items, @Nullable String nextCursor) {
            this.items = items == null ? null : List.copyOf(items);
            this.nextCursor = nextCursor;
        }

        @Nullable public List<OwnerBotDto> getItems() { return items; }
        @Nullable public String getNextCursor() { return nextCursor; }

        @Nullable public OwnerBotPageDto verifiedCopy() {
            if (items == null) return null;
            List<OwnerBotDto> copy = new ArrayList<>();
            for (OwnerBotDto item : items) {
                OwnerBotDto verified = item == null ? null : item.verifiedCopy();
                if (verified == null) return null;
                copy.add(verified);
            }
            return new OwnerBotPageDto(copy, nextCursor);
        }
    }

    public static final class CommandsDto {
        @Nullable private final List<CommandDto> commands;
        @Nullable private final Long metadataVersion;

        public CommandsDto() { this(null, null); }

        public CommandsDto(List<CommandDto> commands, Long metadataVersion) {
            this.commands = commands == null ? null : List.copyOf(commands);
            this.metadataVersion = metadataVersion;
        }

        @Nullable public List<CommandDto> getCommands() { return commands; }
        @Nullable public Long getMetadataVersion() { return metadataVersion; }

        @Nullable public CommandsDto verifiedCopy() {
            if (commands == null || metadataVersion == null) return null;
            List<CommandDto> copy = new ArrayList<>();
            for (CommandDto command : commands) {
                CommandDto verified = command == null ? null : command.verifiedCopy();
                if (verified == null) return null;
                copy.add(verified);
            }
            return new CommandsDto(copy, metadataVersion);
        }
    }
}
