package com.nexachat.bot.service;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.repository.BotRegistryRepository;
import com.nexachat.bot.dto.BotOwnerDtos.CommandsDto;
import com.nexachat.bot.dto.BotOwnerDtos.CommandsRequest;
import com.nexachat.bot.dto.BotOwnerDtos.CreateBotRequest;
import com.nexachat.bot.dto.BotOwnerDtos.DeliveryDto;
import com.nexachat.bot.dto.BotOwnerDtos.FreshBotCredential;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerBotDto;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerBotPage;
import com.nexachat.bot.dto.BotOwnerDtos.OwnerCommandRequest;
import com.nexachat.bot.dto.BotOwnerDtos.PatchBotRequest;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.ConstraintNames;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Owner-scoped bot registry, profile, persistent command and credential
 * lifecycle service. Ownership is always re-checked against the current
 * database row inside the transaction; other owners, built-ins and tombstones
 * are indistinguishable from missing bots (404 BOT_NOT_FOUND).
 *
 * <p>Lock order: current HUMAN owner / bot user parents (sorted UUIDs) first,
 * then the bot row. No SHARE-to-UPDATE upgrade happens after the bot lock.</p>
 */
@Service
public class BotOwnerService {

    public static final int MAX_BOTS_PER_OWNER = 20;
    public static final int MAX_COMMANDS = 100;
    public static final int DEFAULT_PAGE_LIMIT = 20;
    public static final int MAX_PAGE_LIMIT = 50;

    static final Pattern USERNAME_PATTERN = Pattern.compile("^[a-z][a-z0-9_]{4,31}$");
    static final Pattern COMMAND_PATTERN = Pattern.compile("^[a-z0-9_]{1,32}$");

    private static final String OPERATION_CREATE = "CREATE";
    private static final String OPERATION_ROTATE = "ROTATE";

    private final JdbcTemplate jdbc;
    private final BotRegistryRepository registry;
    private final BotTokenService tokens;

    public BotOwnerService(JdbcTemplate jdbc, BotRegistryRepository registry, BotTokenService tokens) {
        this.jdbc = jdbc;
        this.registry = registry;
        this.tokens = tokens;
    }

    /** Stored idempotency record; never contains the raw token or its digest. */
    record StoredOperation(String operation, byte[] fingerprint, UUID botId, long generation) {
    }

    record ValidCommand(String command, String description, String usageSuffix) {
    }

    private record OwnerState(String accountKind, boolean deleted, boolean suspended) {
    }

    private record LockedBot(UUID id, UUID ownerId, String username, String displayName,
                             String description, boolean enabled, long metadataVersion,
                             long credentialGeneration, long deliveryGeneration,
                             java.time.Instant adminDisabledAt) {
    }

    private record ApiBotRow(String kind, boolean enabled, boolean deleted, boolean tokenActive,
                             long credentialGeneration, UUID ownerId, String ownerKind,
                             boolean ownerDeleted, boolean ownerSuspended) {
    }


    private record CursorValue(Instant createdAt, UUID id) {
    }

    // ------------------------------------------------------------ owner API

    @Transactional
    public OwnerBotPage listOwnBots(UUID ownerId, int limit, String cursor) {
        if (limit < 1 || limit > MAX_PAGE_LIMIT) {
            throw validation("limit must be between 1 and " + MAX_PAGE_LIMIT, "limit");
        }
        lockUsers(List.of(ownerId), false);
        requireActiveHumanOwner(ownerId);
        CursorValue decoded = decodeCursor(cursor);
        List<BotRegistryRepository.BotProfile> rows = registry.listOwned(ownerId,
                decoded == null ? null : decoded.createdAt(),
                decoded == null ? null : decoded.id(),
                limit + 1);
        boolean hasMore = rows.size() > limit;
        List<BotRegistryRepository.BotProfile> page = hasMore ? rows.subList(0, limit) : rows;
        List<OwnerBotDto> items = page.stream().map(this::toOwnerBot).toList();
        String nextCursor = hasMore ? encodeCursor(page.get(page.size() - 1)) : null;
        return new OwnerBotPage(items, nextCursor);
    }

    @Transactional
    public FreshBotCredential createBot(UUID ownerId, UUID operationId, CreateBotRequest request) {
        if (operationId == null) {
            throw validation("Idempotency-Key must be a UUID", "Idempotency-Key");
        }
        if (request == null) {
            throw validation("Request body is required", "body");
        }
        String username = normalizeUsername(request.username());
        String displayName = validateDisplayName(request.displayName());
        String description = validateDescription(request.description());
        byte[] fingerprint = tokens.fingerprint(OPERATION_CREATE, username, displayName, description);

        lockUsers(List.of(ownerId), true);
        requireActiveHumanOwner(ownerId);
        StoredOperation existing = findOperation(ownerId, operationId);
        checkOperationReplay(existing, OPERATION_CREATE, fingerprint);

        Integer activeOwned = jdbc.queryForObject(
                "SELECT count(*) FROM bots WHERE owner_id = ? AND deleted_at IS NULL",
                Integer.class, ownerId);
        if (activeOwned != null && activeOwned >= MAX_BOTS_PER_OWNER) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Bot quota exceeded",
                    Map.of("field", "bots", "reason", "quota", "limit", MAX_BOTS_PER_OWNER));
        }
        Integer usernameTaken = jdbc.queryForObject(
                "SELECT count(*) FROM bots WHERE username = ?", Integer.class, username);
        if (usernameTaken != null && usernameTaken > 0) {
            throw ApiException.of(ApiErrorCode.BOT_USERNAME_TAKEN, "Bot username is already taken",
                    Map.of("field", "username"));
        }

        UUID botId = UUID.randomUUID();
        BotTokenService.IssuedToken token = tokens.generate(botId);
        try {
            jdbc.update("""
                    INSERT INTO users (id, display_name, show_presence, show_seen,
                                       suspended_at, suspended_reason, account_kind)
                    VALUES (?, ?, FALSE, FALSE, now(), 'Bot identity', 'BOT')
                    """, botId, displayName);
            jdbc.update("""
                    INSERT INTO bots (id, owner_id, kind, username, description, enabled,
                                      metadata_version, token_hash, credential_generation,
                                      delivery_generation, created_at)
                    VALUES (?, ?, 'EXTERNAL', ?, ?, TRUE, 1, ?, 1, 0, now())
                    """, botId, ownerId, username, description, token.digest());
        } catch (DataIntegrityViolationException violation) {
            if (isUsernameConflict(violation)) {
                throw ApiException.of(ApiErrorCode.BOT_USERNAME_TAKEN, "Bot username is already taken",
                        Map.of("field", "username"));
            }
            throw violation;
        }
        jdbc.update("INSERT INTO bot_dispatch_config (bot_id, mode) VALUES (?, 'POLLING')", botId);
        jdbc.update("""
                INSERT INTO bot_credential_operations
                    (owner_id, operation_id, operation, fingerprint, bot_id, generation)
                VALUES (?, ?, 'CREATE', ?, ?, 1)
                """, ownerId, operationId, fingerprint, botId);

        OwnerBotDto bot = requireOwnerBotDto(ownerId, botId);
        return new FreshBotCredential(bot, token.rawToken(), 1L);
    }

    @Transactional
    public OwnerBotDto getOwnBot(UUID ownerId, UUID botId) {
        lockUsers(List.of(ownerId), false);
        requireActiveHumanOwner(ownerId);
        return requireOwnerBotDto(ownerId, botId);
    }

    @Transactional
    public OwnerBotDto updateBot(UUID ownerId, UUID botId, PatchBotRequest request) {
        PatchBotRequest patch = request == null ? new PatchBotRequest(null, null, null) : request;
        String newDisplayName = patch.displayName() == null
                ? null : validateDisplayName(patch.displayName());
        String newDescription = patch.description() == null
                ? null : validateDescription(patch.description());
        boolean descriptionPresent = patch.description() != null;
        Boolean newEnabled = patch.enabled();

        requireActiveHumanOwner(ownerId);
        requireOwnedBotExists(ownerId, botId);
        lockUsers(List.of(ownerId, botId), true);
        requireActiveHumanOwner(ownerId);
        LockedBot bot = lockOwnedBotForUpdate(ownerId, botId);
        if (Boolean.TRUE.equals(newEnabled) && bot.adminDisabledAt() != null) {
            // An administrative quarantine is not owner-reversible; only an
            // administrator can clear it through /api/v1/admin/bots.
            throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE,
                    "Bot is disabled by an administrator");
        }

        boolean changed = false;
        if (newDisplayName != null && !newDisplayName.equals(bot.displayName())) {
            jdbc.update("UPDATE users SET display_name = ? WHERE id = ?", newDisplayName, botId);
            changed = true;
        }
        String resultingDescription = descriptionPresent ? newDescription : bot.description();
        boolean resultingEnabled = newEnabled == null ? bot.enabled() : newEnabled;
        if (descriptionPresent && !Objects.equals(newDescription, bot.description())) {
            changed = true;
        }
        if (newEnabled != null && newEnabled != bot.enabled()) {
            changed = true;
        }
        if (changed) {
            jdbc.update("""
                    UPDATE bots
                    SET description = ?, enabled = ?, metadata_version = metadata_version + 1
                    WHERE id = ?
                    """, resultingDescription, resultingEnabled, botId);
        }
        return requireOwnerBotDto(ownerId, botId);
    }

    @Transactional
    public CommandsDto replaceCommands(UUID ownerId, UUID botId, CommandsRequest request) {
        if (request == null) {
            throw validation("Request body is required", "body");
        }
        List<ValidCommand> commands = validateCommands(request.commands());
        requireActiveHumanOwner(ownerId);
        requireOwnedBotExists(ownerId, botId);
        lockUsers(List.of(ownerId, botId), true);
        requireActiveHumanOwner(ownerId);
        lockOwnedBotForUpdate(ownerId, botId);

        long version = writeCommandsAndBump(botId, commands);
        BotRegistryRepository.BotProfile profile = registry.findOwned(ownerId, botId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found"));
        List<BotCatalog.BotCommandDto> dtos =
                registry.commandDtos(profile.username(), registry.commands(botId));
        return new CommandsDto(dtos, version);
    }

    /**
     * Bot API setMyCommands: exact same current locked atomic command
     * replacement as the owner route, revalidating the current credential
     * generation, bot availability and active HUMAN owner under the sorted
     * users -> bot lock order (no HUMAN/JWT bypass).
     */
    @Transactional
    public void replaceCommandsForBot(UUID botId, long credentialGeneration,
                                      CommandsRequest request) {
        if (request == null) {
            throw validation("Request body is required", "body");
        }
        List<ValidCommand> commands = validateCommands(request.commands());
        lockApiBot(botId, credentialGeneration, true);
        writeCommandsAndBump(botId, commands);
    }

    /** Bot API deleteMyCommands: atomic replace with the empty command list. */
    @Transactional
    public void deleteCommandsForBot(UUID botId, long credentialGeneration) {
        lockApiBot(botId, credentialGeneration, true);
        writeCommandsAndBump(botId, List.of());
    }

    /** Bot API getMyCommands: current locked read of the authoritative rows. */
    @Transactional
    public List<BotRegistryRepository.StoredCommand> commandsForBot(UUID botId,
                                                                     long credentialGeneration) {
        lockApiBot(botId, credentialGeneration, false);
        return registry.commands(botId);
    }

    @Transactional
    public FreshBotCredential rotateToken(UUID ownerId, UUID botId, UUID operationId) {
        if (operationId == null) {
            throw validation("Idempotency-Key must be a UUID", "Idempotency-Key");
        }
        byte[] fingerprint = tokens.fingerprint(OPERATION_ROTATE, botId.toString());
        requireActiveHumanOwner(ownerId);
        requireOwnedBotExists(ownerId, botId);
        lockUsers(List.of(ownerId, botId), true);
        requireActiveHumanOwner(ownerId);
        LockedBot bot = lockOwnedBotForUpdate(ownerId, botId);

        StoredOperation existing = findOperation(ownerId, operationId);
        checkOperationReplay(existing, OPERATION_ROTATE, fingerprint);

        BotTokenService.IssuedToken token = tokens.generate(botId);
        long newCredentialGeneration = bot.credentialGeneration() + 1;
        long newDeliveryGeneration = bot.deliveryGeneration() + 1;
        jdbc.update("""
                UPDATE bots
                SET token_hash = ?, credential_generation = ?, delivery_generation = ?
                WHERE id = ?
                """, token.digest(), newCredentialGeneration, newDeliveryGeneration, botId);
        tokens.fenceDeliveryLeases(botId);
        jdbc.update("""
                INSERT INTO bot_credential_operations
                    (owner_id, operation_id, operation, fingerprint, bot_id, generation)
                VALUES (?, ?, 'ROTATE', ?, ?, ?)
                """, ownerId, operationId, fingerprint, botId, newCredentialGeneration);

        OwnerBotDto dto = requireOwnerBotDto(ownerId, botId);
        return new FreshBotCredential(dto, token.rawToken(), newCredentialGeneration);
    }

    @Transactional
    public OwnerBotDto revokeToken(UUID ownerId, UUID botId) {
        requireActiveHumanOwner(ownerId);
        requireOwnedBotExists(ownerId, botId);
        lockUsers(List.of(ownerId, botId), true);
        requireActiveHumanOwner(ownerId);
        LockedBot bot = lockOwnedBotForUpdate(ownerId, botId);

        long newCredentialGeneration = bot.credentialGeneration() + 1;
        long newDeliveryGeneration = bot.deliveryGeneration() + 1;
        jdbc.update("""
                UPDATE bots
                SET token_hash = NULL, credential_generation = ?, delivery_generation = ?
                WHERE id = ?
                """, newCredentialGeneration, newDeliveryGeneration, botId);
        tokens.fenceDeliveryLeases(botId);
        return requireOwnerBotDto(ownerId, botId);
    }

    @Transactional
    public void deleteBot(UUID ownerId, UUID botId) {
        requireActiveHumanOwner(ownerId);
        requireOwnedBotExists(ownerId, botId);
        lockUsers(List.of(ownerId, botId), true);
        requireActiveHumanOwner(ownerId);
        LockedBot bot = lockOwnedBotForUpdate(ownerId, botId);

        jdbc.update("DELETE FROM bot_updates WHERE bot_id = ?", botId);
        jdbc.update("DELETE FROM bot_dispatch_config WHERE bot_id = ?", botId);
        jdbc.update("""
                UPDATE bots
                SET deleted_at = now(), enabled = FALSE, token_hash = NULL,
                    credential_generation = ?, delivery_generation = ?
                WHERE id = ?
                """, bot.credentialGeneration() + 1, bot.deliveryGeneration() + 1, botId);
    }

    /**
     * Fresh read for Bot API getMe: current EXTERNAL bot, enabled/not-deleted
     * and current HUMAN owner active. Used after the filter's token admission.
     */
    @Transactional(readOnly = true)
    public BotRegistryRepository.BotProfile requireAvailableBotForApi(UUID botId) {
        BotRegistryRepository.BotProfile profile = registry.findById(botId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.BOT_UNAVAILABLE, "Bot is unavailable"));
        if (!"EXTERNAL".equals(profile.kind()) || profile.deleted() || !profile.enabled()
                || profile.ownerId() == null || !ownerActive(profile.ownerId())) {
            throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE, "Bot is unavailable");
        }
        return profile;
    }

    // -------------------------------------------------------- persistence

    private StoredOperation findOperation(UUID ownerId, UUID operationId) {
        return jdbc.query("""
                SELECT operation, fingerprint, bot_id, generation
                FROM bot_credential_operations
                WHERE owner_id = ? AND operation_id = ?
                """, (rs, rowNum) -> new StoredOperation(
                rs.getString("operation"),
                rs.getBytes("fingerprint"),
                rs.getObject("bot_id", UUID.class),
                rs.getLong("generation")), ownerId, operationId).stream().findFirst().orElse(null);
    }

    /**
     * Same operation id + same fingerprint never rotates/reveals a token again;
     * a mismatched operation or fingerprint is a distinct conflict.
     */
    static void checkOperationReplay(StoredOperation existing, String operation, byte[] fingerprint) {
        if (existing == null) {
            return;
        }
        boolean sameFingerprint = existing.fingerprint() != null && fingerprint != null
                && existing.fingerprint().length == fingerprint.length
                && MessageDigest.isEqual(existing.fingerprint(), fingerprint);
        if (operation.equals(existing.operation()) && sameFingerprint) {
            throw ApiException.of(ApiErrorCode.TOKEN_ALREADY_ISSUED,
                    "Bot credential was already issued for this operation",
                    Map.of("botId", existing.botId().toString()));
        }
        throw ApiException.of(ApiErrorCode.BOT_IDEMPOTENCY_CONFLICT,
                "Idempotency key was reused for a different operation");
    }

    private void lockUsers(java.util.Collection<UUID> ids, boolean write) {
        List<UUID> sorted = ids.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (sorted.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(sorted.size(), "?"));
        String sql = "SELECT id FROM users WHERE id IN (" + placeholders + ") ORDER BY id FOR "
                + (write ? "NO KEY UPDATE" : "SHARE");
        jdbc.query(sql, (java.sql.ResultSet rs) -> {
        }, sorted.toArray());
    }

    private void requireActiveHumanOwner(UUID ownerId) {
        List<OwnerState> rows = jdbc.query("""
                SELECT account_kind, deleted_at IS NOT NULL AS deleted,
                       suspended_at IS NOT NULL AS suspended
                FROM users WHERE id = ?
                """, (rs, rowNum) -> new OwnerState(
                rs.getString("account_kind"), rs.getBoolean("deleted"),
                rs.getBoolean("suspended")), ownerId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.TOKEN_INVALID, "Access token is not valid");
        }
        OwnerState state = rows.getFirst();
        if (state.deleted()) {
            throw ApiException.of(ApiErrorCode.TOKEN_INVALID, "Access token is not valid");
        }
        if (!"HUMAN".equals(state.accountKind()) || state.suspended()) {
            throw ApiException.of(ApiErrorCode.ACCOUNT_SUSPENDED, "Account is suspended");
        }
    }

    private boolean ownerActive(UUID ownerId) {
        List<Boolean> rows = jdbc.query("""
                SELECT (account_kind = 'HUMAN' AND deleted_at IS NULL AND suspended_at IS NULL)
                FROM users WHERE id = ?
                """, (rs, rowNum) -> rs.getBoolean(1), ownerId);
        return !rows.isEmpty() && rows.getFirst();
    }

    private void requireOwnedBotExists(UUID ownerId, UUID botId) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM bots
                WHERE id = ? AND owner_id = ? AND kind = 'EXTERNAL' AND deleted_at IS NULL
                """, Integer.class, botId, ownerId);
        if (count == null || count == 0) {
            throw ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found");
        }
    }

    private LockedBot lockOwnedBotForUpdate(UUID ownerId, UUID botId) {
        return jdbc.query("""
                SELECT b.id, b.owner_id, b.username, u.display_name, b.description,
                       b.enabled, b.metadata_version, b.credential_generation, b.delivery_generation,
                       b.admin_disabled_at
                FROM bots b
                JOIN users u ON u.id = b.id
                WHERE b.id = ? AND b.owner_id = ? AND b.kind = 'EXTERNAL'
                  AND b.deleted_at IS NULL
                FOR UPDATE OF b
                """, (rs, rowNum) -> new LockedBot(
                rs.getObject("id", UUID.class),
                rs.getObject("owner_id", UUID.class),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("description"),
                rs.getBoolean("enabled"),
                rs.getLong("metadata_version"),
                rs.getLong("credential_generation"),
                rs.getLong("delivery_generation"),
                rs.getObject("admin_disabled_at", java.time.OffsetDateTime.class) == null
                        ? null : rs.getObject("admin_disabled_at", java.time.OffsetDateTime.class).toInstant()),
                botId, ownerId).stream().findFirst()
                .orElseThrow(() -> ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found"));
    }

    private long writeCommandsAndBump(UUID botId, List<ValidCommand> commands) {
        jdbc.update("DELETE FROM bot_commands WHERE bot_id = ?", botId);
        for (int position = 0; position < commands.size(); position++) {
            ValidCommand command = commands.get(position);
            jdbc.update("""
                    INSERT INTO bot_commands (bot_id, command, description, usage_suffix, position)
                    VALUES (?, ?, ?, ?, ?)
                    """, botId, command.command(), command.description(),
                    command.usageSuffix(), position);
        }
        Long version = jdbc.queryForObject(
                "UPDATE bots SET metadata_version = metadata_version + 1 WHERE id = ? RETURNING metadata_version",
                Long.class, botId);
        return version == null ? 0L : version;
    }

    /**
     * Bot API current-state lock + recheck. The sorted user parents are locked
     * first in the same users -> bot order as the owner routes, then the bot
     * row is locked FOR UPDATE (write) or FOR SHARE (read). Stale or missing
     * credentials are a generic 401; disabled/suspended/tombstoned bots are 403.
     */
    private void lockApiBot(UUID botId, long expectedCredentialGeneration, boolean write) {
        if (botId == null) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        List<UUID> ownerIds = jdbc.query("SELECT owner_id FROM bots WHERE id = ?",
                (rs, rowNum) -> rs.getObject("owner_id", UUID.class), botId);
        UUID ownerId = ownerIds.isEmpty() ? null : ownerIds.getFirst();
        List<UUID> ids = new ArrayList<>();
        ids.add(botId);
        if (ownerId != null) {
            ids.add(ownerId);
        }
        lockUsers(ids, write);
        String lockClause = write ? "FOR UPDATE OF b" : "FOR SHARE OF b";
        List<ApiBotRow> rows = jdbc.query("""
                SELECT b.kind, b.enabled, b.deleted_at IS NOT NULL AS deleted,
                       (b.token_hash IS NOT NULL) AS token_active, b.credential_generation,
                       b.owner_id, o.account_kind AS owner_kind,
                       o.deleted_at IS NOT NULL AS owner_deleted,
                       o.suspended_at IS NOT NULL AS owner_suspended
                FROM bots b
                LEFT JOIN users o ON o.id = b.owner_id
                WHERE b.id = ?
                """ + lockClause, (rs, rowNum) -> new ApiBotRow(
                rs.getString("kind"), rs.getBoolean("enabled"), rs.getBoolean("deleted"),
                rs.getBoolean("token_active"), rs.getLong("credential_generation"),
                rs.getObject("owner_id", UUID.class), rs.getString("owner_kind"),
                rs.getBoolean("owner_deleted"), rs.getBoolean("owner_suspended")), botId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        ApiBotRow row = rows.getFirst();
        if (!"EXTERNAL".equals(row.kind()) || row.deleted() || !row.tokenActive()
                || row.credentialGeneration() != expectedCredentialGeneration) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        if (!row.enabled() || row.ownerId() == null || !"HUMAN".equals(row.ownerKind())
                || row.ownerDeleted() || row.ownerSuspended()) {
            throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE, "Bot is unavailable");
        }
    }

    private OwnerBotDto requireOwnerBotDto(UUID ownerId, UUID botId) {
        BotRegistryRepository.BotProfile profile = registry.findOwned(ownerId, botId)
                .orElseThrow(() -> ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found"));
        return toOwnerBot(profile);
    }

    OwnerBotDto toOwnerBot(BotRegistryRepository.BotProfile profile) {
        List<BotCatalog.BotCommandDto> commands =
                registry.commandDtos(profile.username(), registry.commands(profile.id()));
        BotRegistryRepository.DeliverySnapshot snapshot = registry.currentDelivery(profile.id())
                .orElse(new BotRegistryRepository.DeliverySnapshot(
                        "POLLING", null, false, 0, 0, null, null, null, null,
                        profile.deliveryGeneration()));
        DeliveryDto delivery = new DeliveryDto(
                snapshot.mode(), snapshot.url(), snapshot.secretConfigured(),
                snapshot.pendingUpdateCount(), snapshot.inFlightCount(),
                snapshot.lastSuccessAt(), snapshot.lastErrorAt(),
                snapshot.lastErrorCode(), snapshot.nextRetryAt(), snapshot.generation());
        return new OwnerBotDto(profile.id(), profile.username(), profile.displayName(),
                profile.description(), profile.enabled(), commands, profile.metadataVersion(),
                profile.credentialActive(), profile.credentialGeneration(),
                profile.createdAt(), delivery, profile.adminDisabled(),
                profile.adminDisabledReason());
    }

    // --------------------------------------------------------- validation

    static String normalizeUsername(String raw) {
        if (raw == null) {
            throw validation("username is required", "username");
        }
        String normalized = raw.toLowerCase(Locale.ROOT);
        if (normalized.length() < 5 || normalized.length() > 32
                || !USERNAME_PATTERN.matcher(normalized).matches()
                || !normalized.endsWith("bot")) {
            throw validation("username must be 5-32 lowercase ASCII letters, digits or underscore ending in bot",
                    "username");
        }
        return normalized;
    }

    static String validateDisplayName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw validation("displayName is required", "displayName");
        }
        rejectNul(raw, "displayName");
        int length = raw.codePointCount(0, raw.length());
        if (length < 1 || length > 60) {
            throw validation("displayName must be 1-60 characters", "displayName");
        }
        return raw;
    }

    static String validateDescription(String raw) {
        if (raw == null) {
            return null;
        }
        rejectNul(raw, "description");
        if (raw.codePointCount(0, raw.length()) > 512) {
            throw validation("description must be at most 512 characters", "description");
        }
        return raw;
    }

    static List<ValidCommand> validateCommands(List<OwnerCommandRequest> requests) {
        if (requests == null) {
            throw validation("commands is required", "commands");
        }
        if (requests.size() > MAX_COMMANDS) {
            throw validation("commands must contain at most " + MAX_COMMANDS + " entries", "commands");
        }
        Set<String> names = new HashSet<>();
        List<ValidCommand> validated = new ArrayList<>(requests.size());
        for (OwnerCommandRequest request : requests) {
            if (request == null) {
                throw validation("command entry must not be null", "commands");
            }
            String command = request.command();
            if (command == null || command.length() > 32
                    || !COMMAND_PATTERN.matcher(command).matches()) {
                throw validation("command must be 1-32 lowercase ASCII letters, digits or underscore",
                        "commands");
            }
            if (!names.add(command)) {
                throw validation("command names must be unique", "commands");
            }
            String description = request.description();
            if (description == null || description.isBlank()) {
                throw validation("command description is required", "commands");
            }
            rejectNul(description, "commands");
            int descriptionLength = description.codePointCount(0, description.length());
            if (descriptionLength < 1 || descriptionLength > 256) {
                throw validation("command description must be 1-256 characters", "commands");
            }
            String suffix = request.usageSuffix() == null ? "" : request.usageSuffix();
            rejectNul(suffix, "commands");
            if (suffix.codePointCount(0, suffix.length()) > 128) {
                throw validation("command usageSuffix must be at most 128 characters", "commands");
            }
            validated.add(new ValidCommand(command, description, suffix));
        }
        return List.copyOf(validated);
    }

    private static void rejectNul(String value, String field) {
        if (value.indexOf('\u0000') >= 0) {
            throw validation(field + " contains an unsupported character", field);
        }
    }

    private static ApiException validation(String message, String field) {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED, message, Map.of("field", field));
    }

    // ------------------------------------------------------------ cursor

    private static String encodeCursor(BotRegistryRepository.BotProfile last) {
        String raw = last.createdAt().toString() + "\n" + last.id();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static CursorValue decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        if (cursor.length() > 512) {
            throw validation("Invalid cursor", "cursor");
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            int newline = raw.indexOf('\n');
            if (newline <= 0 || newline == raw.length() - 1) {
                throw new IllegalArgumentException("Invalid cursor");
            }
            return new CursorValue(Instant.parse(raw.substring(0, newline)),
                    UUID.fromString(raw.substring(newline + 1)));
        } catch (RuntimeException invalid) {
            throw validation("Invalid cursor", "cursor");
        }
    }

    private static boolean isUsernameConflict(DataIntegrityViolationException failure) {
        if ("bots_username_key".equals(ConstraintNames.of(failure))) {
            return true;
        }
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql
                    && "23505".equals(sql.getSQLState())
                    && sql.getMessage() != null
                    && sql.getMessage().contains("bots_username_key")) {
                return true;
            }
        }
        return false;
    }
}
