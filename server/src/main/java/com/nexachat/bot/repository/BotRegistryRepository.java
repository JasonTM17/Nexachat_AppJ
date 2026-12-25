package com.nexachat.bot.repository;


import com.nexachat.bot.support.BotCatalog;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * JDBC projections over the V100 dynamic bot registry, its authoritative
 * commands, installed conversation snapshots and current delivery status.
 * Every count comes from real rows (never a fabricated zero/status), and no
 * query reads token hashes or webhook secret material.
 */
@Repository
public class BotRegistryRepository {

    public static final int MAX_PAGE_LIMIT = 50;
    public static final int MAX_QUERY_LENGTH = 32;
    public static final int MAX_CURSOR_LENGTH = 512;

    private static final String PROFILE_COLUMNS = """
            b.id, b.owner_id, b.kind, b.username, u.display_name, b.description,
            b.enabled, (b.deleted_at IS NOT NULL) AS deleted, b.metadata_version,
            (b.token_hash IS NOT NULL) AS credential_active, b.credential_generation,
            b.delivery_generation, b.next_update_id, b.poll_ack_offset, b.created_at,
            (b.admin_disabled_at IS NOT NULL) AS admin_disabled, b.admin_disabled_reason
            """;

    private static final String AVAILABLE_PREDICATE = """
            b.deleted_at IS NULL AND b.enabled
            AND u.account_kind = 'BOT' AND u.deleted_at IS NULL
            AND (b.kind = 'BUILTIN'
                 OR EXISTS (SELECT 1 FROM users o
                            WHERE o.id = b.owner_id
                              AND o.account_kind = 'HUMAN'
                              AND o.deleted_at IS NULL
                              AND o.suspended_at IS NULL))
            """;

    private final JdbcTemplate jdbc;

    public BotRegistryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record BotProfile(UUID id, UUID ownerId, String kind, String username,
                             String displayName, String description, boolean enabled,
                             boolean deleted, long metadataVersion, boolean credentialActive,
                             long credentialGeneration, long deliveryGeneration,
                             long nextUpdateId, long pollAckOffset, Instant createdAt,
                             boolean adminDisabled, String adminDisabledReason) {
    }

    public record StoredCommand(String command, String description, String usageSuffix, int position) {
    }

    public record InstalledBot(BotProfile profile, UUID installationEpoch) {
    }

    public record DeliverySnapshot(String mode, String url, boolean secretConfigured,
                                   long pendingUpdateCount, long inFlightCount,
                                   Instant lastSuccessAt, Instant lastErrorAt,
                                   String lastErrorCode, Instant nextRetryAt, long generation) {
    }

    public record DiscoveryPage(List<BotProfile> items, String nextCursor) {
    }

    private record CursorValue(String username, UUID id) {
    }

    private final RowMapper<BotProfile> profileMapper = this::mapProfile;

    public Optional<BotProfile> findById(UUID botId) {
        return jdbc.query("SELECT " + PROFILE_COLUMNS
                        + " FROM bots b JOIN users u ON u.id = b.id WHERE b.id = ?",
                profileMapper, botId).stream().findFirst();
    }

    /** Owner-isolated active lookup: built-ins, tombstones and other owners are invisible. */
    public Optional<BotProfile> findOwned(UUID ownerId, UUID botId) {
        return jdbc.query("SELECT " + PROFILE_COLUMNS
                        + " FROM bots b JOIN users u ON u.id = b.id"
                        + " WHERE b.id = ? AND b.owner_id = ?"
                        + " AND b.kind = 'EXTERNAL' AND b.deleted_at IS NULL",
                profileMapper, botId, ownerId).stream().findFirst();
    }

    /** Owner keyset page over active EXTERNAL bots ordered by (created_at, id). */
    public List<BotProfile> listOwned(UUID ownerId, Instant afterCreatedAt, UUID afterId, int limit) {
        if (limit < 1 || limit > MAX_PAGE_LIMIT + 1) {
            throw new IllegalArgumentException("limit must be between 1 and " + (MAX_PAGE_LIMIT + 1));
        }
        String sql = "SELECT " + PROFILE_COLUMNS
                + " FROM bots b JOIN users u ON u.id = b.id"
                + " WHERE b.owner_id = ? AND b.kind = 'EXTERNAL' AND b.deleted_at IS NULL";
        List<Object> args = new ArrayList<>();
        args.add(ownerId);
        if (afterCreatedAt != null && afterId != null) {
            sql += " AND (b.created_at, b.id) > (?, ?)";
            args.add(OffsetDateTime.ofInstant(afterCreatedAt, ZoneOffset.UTC));
            args.add(afterId);
        }
        sql += " ORDER BY b.created_at, b.id LIMIT ?";
        args.add(limit);
        return jdbc.query(sql, profileMapper, args.toArray());
    }

    public Optional<BotProfile> findByUsername(String username) {
        if (username == null) {
            return Optional.empty();
        }
        return jdbc.query("SELECT " + PROFILE_COLUMNS
                        + " FROM bots b JOIN users u ON u.id = b.id WHERE b.username = ?",
                profileMapper, username.toLowerCase(Locale.ROOT)).stream().findFirst();
    }

    /**
     * Bounded legacy catalog: available built-ins guaranteed first (stable
     * built-in id order, helper_bot then dice_bot) followed by available
     * external profiles in (username, id) order.
     */
    public List<BotProfile> listAvailable(int limit) {
        if (limit < 1 || limit > MAX_PAGE_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE_LIMIT);
        }
        return jdbc.query("SELECT " + PROFILE_COLUMNS
                        + " FROM bots b JOIN users u ON u.id = b.id WHERE " + AVAILABLE_PREDICATE
                        + " ORDER BY CASE WHEN b.kind = 'BUILTIN' THEN 0 ELSE 1 END,"
                        + " CASE WHEN b.kind = 'BUILTIN' THEN b.id END, b.username, b.id"
                        + " LIMIT ?",
                profileMapper, limit);
    }

    /** Available built-in profiles in stable id order (helper_bot then dice_bot). */
    public List<BotProfile> availableBuiltins() {
        return jdbc.query("SELECT " + PROFILE_COLUMNS
                        + " FROM bots b JOIN users u ON u.id = b.id WHERE " + AVAILABLE_PREDICATE
                        + " AND b.kind = 'BUILTIN' ORDER BY b.id",
                profileMapper);
    }

    /** Current available profile by id: enabled, not tombstoned and owner active. */
    public Optional<BotProfile> findAvailableById(UUID botId) {
        return jdbc.query("SELECT " + PROFILE_COLUMNS
                        + " FROM bots b JOIN users u ON u.id = b.id WHERE " + AVAILABLE_PREDICATE
                        + " AND b.id = ?",
                profileMapper, botId).stream().findFirst();
    }

    /**
     * Sorted row lock on the referenced bot registry rows. Install/remove use
     * this before locking the conversation so owner lifecycle writers (which
     * lock users then the bot row) cannot interleave and the canonical
     * users -> bots -> conversation order is preserved.
     */
    public void lockForShareSorted(Collection<UUID> botIds) {
        List<UUID> sorted = botIds.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (sorted.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(sorted.size(), "?"));
        jdbc.query("SELECT id FROM bots WHERE id IN (" + placeholders + ") ORDER BY id FOR SHARE",
                (java.sql.ResultSet rs) -> {
                }, sorted.toArray());
    }

    /**
     * Username-prefix discovery keyset page. The cursor is bound to the
     * normalized query; a cursor from a different q is rejected.
     */
    public DiscoveryPage discover(String rawQuery, int limit, String cursor) {
        if (limit < 1 || limit > MAX_PAGE_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_PAGE_LIMIT);
        }
        String query = normalizeQuery(rawQuery);
        CursorValue decoded = decodeCursor(cursor, query);
        String sql = "SELECT " + PROFILE_COLUMNS
                + " FROM bots b JOIN users u ON u.id = b.id WHERE " + AVAILABLE_PREDICATE
                + " AND b.username LIKE ? ESCAPE '\\'";
        List<Object> args = new ArrayList<>();
        args.add(escapeLike(query) + "%");
        if (decoded != null) {
            sql += " AND (b.username, b.id) > (?, ?)";
            args.add(decoded.username());
            args.add(decoded.id());
        }
        sql += " ORDER BY b.username, b.id LIMIT ?";
        args.add(limit + 1);

        List<BotProfile> rows = jdbc.query(sql, profileMapper, args.toArray());
        boolean hasMore = rows.size() > limit;
        List<BotProfile> items = hasMore ? rows.subList(0, limit) : rows;
        String nextCursor = hasMore ? encodeCursor(query, items.get(items.size() - 1)) : null;
        return new DiscoveryPage(List.copyOf(items), nextCursor);
    }

    public List<StoredCommand> commands(UUID botId) {
        return jdbc.query("""
                SELECT command, description, usage_suffix, position
                FROM bot_commands
                WHERE bot_id = ?
                ORDER BY position, command
                """, (rs, rowNum) -> new StoredCommand(
                rs.getString("command"),
                rs.getString("description"),
                rs.getString("usage_suffix"),
                rs.getInt("position")), botId);
    }

    /** Batch-loads stored commands for multiple bots in a single query. */
    public java.util.Map<UUID, List<StoredCommand>> commandsByBotIds(Collection<UUID> botIds) {
        List<UUID> distinct = botIds == null ? List.of()
                : botIds.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return java.util.Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(distinct.size(), "?"));
        java.util.Map<UUID, List<StoredCommand>> byBot = new java.util.LinkedHashMap<>();
        jdbc.query("""
                SELECT bot_id, command, description, usage_suffix, position
                FROM bot_commands
                WHERE bot_id IN (""" + placeholders + """
                )
                ORDER BY bot_id, position, command
                """, rs -> {
            UUID botId = rs.getObject("bot_id", UUID.class);
            byBot.computeIfAbsent(botId, ignored -> new ArrayList<>())
                    .add(new StoredCommand(
                            rs.getString("command"),
                            rs.getString("description"),
                            rs.getString("usage_suffix"),
                            rs.getInt("position")));
        }, distinct.toArray());
        return byBot;
    }

    /** Wire command DTOs derived from stored rows: "/command@username" + suffix. */
    public List<BotCatalog.BotCommandDto> commandDtos(String username, List<StoredCommand> commands) {
        return commands.stream()
                .map(command -> new BotCatalog.BotCommandDto(
                        command.command(),
                        command.description(),
                        "/" + command.command() + "@" + username
                                + (command.usageSuffix() == null ? "" : command.usageSuffix())))
                .toList();
    }

    public List<BotCatalog.BotCommandDto> commandDtos(UUID botId) {
        BotProfile profile = findById(botId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown bot: " + botId));
        return commandDtos(profile.username(), commands(botId));
    }

    /** Complete installed snapshot for one conversation, including epochs. */
    public List<InstalledBot> installed(UUID conversationId) {
        return jdbc.query("SELECT cb.installation_epoch, " + PROFILE_COLUMNS
                        + " FROM conversation_bots cb"
                        + " JOIN bots b ON b.id = cb.bot_id"
                        + " JOIN users u ON u.id = b.id"
                        + " WHERE cb.conversation_id = ?"
                        + " ORDER BY b.id",
                (rs, rowNum) -> new InstalledBot(
                        mapProfile(rs, rowNum),
                        rs.getObject("installation_epoch", UUID.class)),
                conversationId);
    }

    /**
     * Bounded sorted parent user IDs for a conversation's installed bots
     * (bot users plus their HUMAN owners).
     */
    public List<UUID> installedParentUserIds(UUID conversationId) {
        return jdbc.query("""
                SELECT DISTINCT id FROM (
                    SELECT cb.bot_id AS id
                    FROM conversation_bots cb
                    WHERE cb.conversation_id = ?
                    UNION
                    SELECT b.owner_id AS id
                    FROM conversation_bots cb
                    JOIN bots b ON b.id = cb.bot_id
                    WHERE cb.conversation_id = ? AND b.owner_id IS NOT NULL
                ) parents
                ORDER BY id
                """, (rs, rowNum) -> rs.getObject("id", UUID.class), conversationId, conversationId);
    }

    /**
     * Current delivery projection with real READY/CLAIMED TTL counts and
     * in-flight lease validity. The delivery generation is read only from
     * {@code bots.delivery_generation}.
     */
    public Optional<DeliverySnapshot> currentDelivery(UUID botId) {
        return jdbc.query("""
                SELECT COALESCE(d.mode, 'POLLING') AS mode,
                       CASE WHEN COALESCE(d.mode, 'POLLING') = 'WEBHOOK'
                            THEN d.webhook_url ELSE NULL END AS url,
                       CASE WHEN COALESCE(d.mode, 'POLLING') = 'WEBHOOK'
                            THEN COALESCE(d.webhook_secret_ciphertext IS NOT NULL, FALSE)
                            ELSE FALSE END AS secret_configured,
                       (SELECT count(*) FROM bot_updates u
                        WHERE u.bot_id = b.id
                          AND u.state IN ('READY', 'CLAIMED')
                          AND u.expires_at > now()) AS pending_count,
                       (SELECT count(*) FROM bot_updates u
                        WHERE u.bot_id = b.id
                          AND u.state = 'CLAIMED'
                          AND u.expires_at > now()
                          AND u.lease_until > now()) AS in_flight_count,
                       d.last_success_at, d.last_error_at, d.last_error_code, d.next_retry_at,
                       b.delivery_generation
                FROM bots b
                LEFT JOIN bot_dispatch_config d ON d.bot_id = b.id
                WHERE b.id = ?
                """, (rs, rowNum) -> new DeliverySnapshot(
                rs.getString("mode"),
                rs.getString("url"),
                rs.getBoolean("secret_configured"),
                rs.getLong("pending_count"),
                rs.getLong("in_flight_count"),
                instant(rs, "last_success_at"),
                instant(rs, "last_error_at"),
                rs.getString("last_error_code"),
                instant(rs, "next_retry_at"),
                rs.getLong("delivery_generation")), botId).stream().findFirst();
    }

    public static BotCatalog.BotDto toDto(BotProfile profile, boolean installed,
                                          List<BotCatalog.BotCommandDto> commands) {
        return new BotCatalog.BotDto(profile.id(), profile.username(), profile.displayName(),
                profile.description(), installed, commands, profile.kind(), profile.enabled(),
                profile.metadataVersion());
    }

    /**
     * Idempotently seed the immutable built-in profiles, commands and polling
     * delivery rows (used after IT fixtures truncate users CASCADE).
     */
    @Transactional
    public void seedBuiltins() {
        for (BotCatalog.Bot bot : BotCatalog.all()) {
            jdbc.update("""
                    INSERT INTO users (id, display_name, show_presence, show_seen,
                                       suspended_at, suspended_reason, account_kind)
                    VALUES (?, ?, FALSE, FALSE, now(), 'Built-in bot identity', 'BOT')
                    ON CONFLICT (id) DO NOTHING
                    """, bot.id(), bot.displayName());
            jdbc.update("""
                    INSERT INTO bots (id, owner_id, kind, username, description, enabled, metadata_version)
                    VALUES (?, NULL, 'BUILTIN', ?, ?, TRUE, ?)
                    ON CONFLICT (id) DO NOTHING
                    """, bot.id(), bot.username(), bot.description(), BotCatalog.BUILTIN_METADATA_VERSION);
            jdbc.update("""
                    INSERT INTO bot_dispatch_config (bot_id, mode)
                    VALUES (?, 'POLLING')
                    ON CONFLICT (bot_id) DO NOTHING
                    """, bot.id());
            List<BotCatalog.BotCommandDto> commands = bot.commands();
            for (int position = 0; position < commands.size(); position++) {
                BotCatalog.BotCommandDto command = commands.get(position);
                jdbc.update("""
                        INSERT INTO bot_commands (bot_id, command, description, usage_suffix, position)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (bot_id, command) DO NOTHING
                        """, bot.id(), command.command(), command.description(),
                        BotCatalog.usageSuffix(bot, command), position);
            }
        }
    }

    private BotProfile mapProfile(ResultSet rs, int rowNum) throws SQLException {
        return new BotProfile(
                rs.getObject("id", UUID.class),
                rs.getObject("owner_id", UUID.class),
                rs.getString("kind"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("description"),
                rs.getBoolean("enabled"),
                rs.getBoolean("deleted"),
                rs.getLong("metadata_version"),
                rs.getBoolean("credential_active"),
                rs.getLong("credential_generation"),
                rs.getLong("delivery_generation"),
                rs.getLong("next_update_id"),
                rs.getLong("poll_ack_offset"),
                instant(rs, "created_at"),
                rs.getBoolean("admin_disabled"),
                rs.getString("admin_disabled_reason"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static String normalizeQuery(String rawQuery) {
        String normalized = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > MAX_QUERY_LENGTH) {
            throw new IllegalArgumentException("q must be at most " + MAX_QUERY_LENGTH + " characters");
        }
        if (normalized.indexOf('\u0000') >= 0) {
            throw new IllegalArgumentException("q contains an unsupported character");
        }
        return normalized;
    }

    private static String escapeLike(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static String encodeCursor(String query, BotProfile last) {
        String raw = query.length() + ":" + query + last.username() + "\n" + last.id();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static CursorValue decodeCursor(String cursor, String expectedQuery) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        if (cursor.length() > MAX_CURSOR_LENGTH) {
            throw new IllegalArgumentException("Invalid discovery cursor");
        }
        String raw;
        try {
            raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid discovery cursor");
        }
        int colon = raw.indexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException("Invalid discovery cursor");
        }
        int queryLength;
        try {
            queryLength = Integer.parseInt(raw.substring(0, colon));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid discovery cursor");
        }
        int queryStart = colon + 1;
        if (queryLength < 0 || queryStart + queryLength > raw.length()) {
            throw new IllegalArgumentException("Invalid discovery cursor");
        }
        String query = raw.substring(queryStart, queryStart + queryLength);
        if (!query.equals(expectedQuery)) {
            throw new IllegalArgumentException("Discovery cursor does not match query");
        }
        int newline = raw.indexOf('\n', queryStart + queryLength);
        if (newline < 0) {
            throw new IllegalArgumentException("Invalid discovery cursor");
        }
        String username = raw.substring(queryStart + queryLength, newline);
        UUID id;
        try {
            id = UUID.fromString(raw.substring(newline + 1));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid discovery cursor");
        }
        return new CursorValue(username, id);
    }
}
