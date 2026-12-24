package com.nexachat.admin.service;

import com.nexachat.bot.service.BotTokenService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * ADMIN-only registry oversight for built-in and external bots.
 *
 * <p>Reads return only registry metadata, owner identity, real command/install
 * counts and safe delivery health; token hashes and webhook secrets never leave
 * the database, and webhook URLs are reduced to scheme/host/path (no query,
 * userinfo or fragment). Mutations require step-up re-authentication at the
 * controller, re-check the live ADMIN role under lock and run in canonical
 * users-then-bot lock order. Administrative quarantine is stored separately
 * from the owner's enabled switch so an owner cannot clear it through
 * {@code PATCH /api/v1/bots/me/{id}}.</p>
 */
@Service
public class AdminBotService {

    public static final int DEFAULT_PAGE_SIZE = 25;
    public static final int MAX_PAGE_SIZE = 100;
    public static final int MAX_QUERY_LENGTH = 64;
    public static final int MAX_REASON_LENGTH = 500;

    private static final Set<String> KINDS = Set.of("BUILTIN", "EXTERNAL");
    private static final Set<String> STATUSES =
            Set.of("ACTIVE", "DISABLED", "ADMIN_DISABLED", "DELETED");
    private static final Set<String> DELIVERIES = Set.of("POLLING", "WEBHOOK", "ERROR");

    private final JdbcTemplate jdbc;
    private final AdminAuthorityService authority;
    private final AdminAuditService audit;
    private final BotTokenService tokens;

    public AdminBotService(JdbcTemplate jdbc, AdminAuthorityService authority,
                           AdminAuditService audit, BotTokenService tokens) {
        this.jdbc = jdbc;
        this.authority = authority;
        this.audit = audit;
        this.tokens = tokens;
    }

    public record Summary(long total, long builtin, long external, long enabled, long disabled,
                          long adminDisabled, long deleted, long webhook, long polling,
                          long pendingUpdates, long inFlightUpdates, long deliveryErrors) {
    }

    public record Delivery(String mode, String webhookEndpoint, boolean secretConfigured,
                           long pendingUpdateCount, long inFlightUpdateCount,
                           Instant lastSuccessAt, Instant lastErrorAt, String lastErrorCode,
                           Instant nextRetryAt, long generation) {
    }

    public record Command(String command, String description, String usageSuffix, int position) {
    }

    public record Item(UUID id, String username, String displayName, String description, String kind,
                       boolean enabled, boolean adminDisabled, boolean deleted,
                       Instant adminDisabledAt, String adminDisabledReason,
                       UUID ownerId, String ownerDisplayName, String ownerEmail,
                       Instant createdAt, long commandCount, long installCount,
                       boolean credentialActive, long credentialGeneration, Delivery delivery) {
    }

    public record Detail(Item bot, UUID adminDisabledBy, String adminDisabledByName,
                         long metadataVersion, List<Command> commands) {
    }

    public record Page(List<Item> items, int page, int size, long total, boolean hasMore,
                       Summary summary) {
    }

    private record Row(Item item, UUID adminDisabledBy, String adminDisabledByName,
                       long metadataVersion) {
    }

    private record LockedBot(UUID id, UUID ownerId, String kind, String username,
                             boolean deleted, boolean adminDisabled, boolean credentialActive,
                             long credentialGeneration) {
    }

    private static final String ITEM_SELECT = """
            SELECT b.id, b.username, u.display_name, b.description, b.kind,
                   b.enabled, (b.admin_disabled_at IS NOT NULL) AS admin_disabled,
                   (b.deleted_at IS NOT NULL) AS deleted, b.admin_disabled_at,
                   b.admin_disabled_reason, b.owner_id,
                   o.display_name AS owner_display_name, o.email AS owner_email,
                   adm.display_name AS admin_disabled_by_name, b.created_at, b.metadata_version,
                   b.admin_disabled_by, b.credential_generation,
                   (b.token_hash IS NOT NULL) AS credential_active,
                   COALESCE(d.mode, 'POLLING') AS delivery_mode, d.webhook_url,
                   COALESCE(d.mode = 'WEBHOOK' AND d.webhook_secret_ciphertext IS NOT NULL,
                            FALSE) AS secret_configured,
                   COALESCE(up.pending_count, 0) AS pending_count,
                   COALESCE(up.in_flight_count, 0) AS in_flight_count,
                   d.last_success_at, d.last_error_at, d.last_error_code, d.next_retry_at,
                   b.delivery_generation,
                   (SELECT count(*) FROM bot_commands c WHERE c.bot_id = b.id) AS command_count,
                   (SELECT count(*) FROM conversation_bots cb WHERE cb.bot_id = b.id) AS install_count
            FROM bots b
            JOIN users u ON u.id = b.id
            LEFT JOIN users o ON o.id = b.owner_id
            LEFT JOIN users adm ON adm.id = b.admin_disabled_by
            LEFT JOIN bot_dispatch_config d ON d.bot_id = b.id
            LEFT JOIN LATERAL (
                SELECT count(*) FILTER (
                           WHERE u.state IN ('READY', 'CLAIMED') AND u.expires_at > now()
                       ) AS pending_count,
                       count(*) FILTER (
                           WHERE u.state = 'CLAIMED' AND u.expires_at > now()
                             AND u.lease_until > now()
                       ) AS in_flight_count
                FROM bot_updates u
                WHERE u.bot_id = b.id
            ) up ON TRUE
            """;

    private static final String DELIVERY_ERROR_PREDICATE = """
            b.deleted_at IS NULL AND COALESCE(d.mode, 'POLLING') = 'WEBHOOK'
            AND d.last_error_at IS NOT NULL
            AND (d.last_success_at IS NULL OR d.last_error_at > d.last_success_at)
            """;

    @Transactional
    public Page list(UUID actorId, String rawQuery, String rawKind, String rawStatus,
                     String rawDelivery, int page, int size) {
        authority.lockActiveStaff(actorId, User.Role.ADMIN);
        String query = normalizeQuery(rawQuery);
        String kind = parseFilter("kind", rawKind, KINDS);
        String status = parseFilter("status", rawStatus, STATUSES);
        String delivery = parseFilter("delivery", rawDelivery, DELIVERIES);
        int pageNumber = Math.max(0, page);
        int pageSize = size < 1 ? DEFAULT_PAGE_SIZE : Math.min(size, MAX_PAGE_SIZE);

        StringBuilder where = new StringBuilder(" WHERE TRUE");
        List<Object> args = new ArrayList<>();
        if (query != null) {
            String lowered = query.toLowerCase(Locale.ROOT);
            where.append("""
                     AND (STRPOS(LOWER(b.username), ?) > 0
                          OR STRPOS(LOWER(u.display_name), ?) > 0
                          OR STRPOS(LOWER(COALESCE(o.display_name, '')), ?) > 0
                          OR STRPOS(LOWER(COALESCE(o.email, '')), ?) > 0
                          OR CAST(b.id AS TEXT) = ?)
                    """);
            args.add(lowered);
            args.add(lowered);
            args.add(lowered);
            args.add(lowered);
            args.add(lowered);
        }
        if (kind != null) {
            where.append(" AND b.kind = ?");
            args.add(kind);
        }
        if (status != null) {
            where.append(switch (status) {
                case "ACTIVE" -> " AND b.deleted_at IS NULL AND b.enabled AND b.admin_disabled_at IS NULL";
                case "DISABLED" -> " AND b.deleted_at IS NULL AND NOT b.enabled AND b.admin_disabled_at IS NULL";
                case "ADMIN_DISABLED" -> " AND b.deleted_at IS NULL AND b.admin_disabled_at IS NOT NULL";
                default -> " AND b.deleted_at IS NOT NULL";
            });
        }
        if (delivery != null) {
            where.append(switch (delivery) {
                case "POLLING" -> " AND b.deleted_at IS NULL AND COALESCE(d.mode, 'POLLING') = 'POLLING'";
                case "WEBHOOK" -> " AND b.deleted_at IS NULL AND COALESCE(d.mode, 'POLLING') = 'WEBHOOK'";
                default -> " AND " + DELIVERY_ERROR_PREDICATE;
            });
        }

        String from = """
                FROM bots b
                JOIN users u ON u.id = b.id
                LEFT JOIN users o ON o.id = b.owner_id
                LEFT JOIN users adm ON adm.id = b.admin_disabled_by
                LEFT JOIN bot_dispatch_config d ON d.bot_id = b.id
                LEFT JOIN LATERAL (
                    SELECT count(*) FILTER (
                               WHERE u.state IN ('READY', 'CLAIMED') AND u.expires_at > now()
                           ) AS pending_count,
                           count(*) FILTER (
                               WHERE u.state = 'CLAIMED' AND u.expires_at > now()
                                 AND u.lease_until > now()
                           ) AS in_flight_count
                    FROM bot_updates u
                    WHERE u.bot_id = b.id
                ) up ON TRUE
                """;
        Long counted = jdbc.queryForObject(
                "SELECT count(*) " + from + where, Long.class, args.toArray());
        long total = counted == null ? 0 : counted;

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize);
        pageArgs.add((long) pageNumber * pageSize);
        List<Item> items = jdbc.query(
                ITEM_SELECT + where
                        + " ORDER BY (b.deleted_at IS NOT NULL) ASC, b.created_at DESC, b.id DESC"
                        + " LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapRow(rs).item(), pageArgs.toArray());

        return new Page(items, pageNumber, pageSize, total,
                (long) (pageNumber + 1) * pageSize < total, summary());
    }

    @Transactional
    public Detail detail(UUID actorId, UUID botId) {
        authority.lockActiveStaff(actorId, User.Role.ADMIN);
        return requireDetail(botId);
    }

    @Transactional
    public Detail disable(UUID actorId, UUID botId, String rawReason, String ip) {
        String reason = requireReason(rawReason);
        User.Role liveRole = authority.lockActiveStaffWithUser(
                actorId, botId, true, User.Role.ADMIN);
        LockedBot bot = lockBot(botId);
        if (bot == null || bot.deleted()) {
            throw ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found");
        }
        requireExternal(bot, "Built-in bots cannot be disabled");
        if (bot.adminDisabled()) {
            return requireDetail(botId);
        }
        jdbc.update("""
                UPDATE bots
                SET enabled = FALSE, admin_disabled_at = now(), admin_disabled_by = ?,
                    admin_disabled_reason = ?, metadata_version = metadata_version + 1,
                    delivery_generation = delivery_generation + 1
                WHERE id = ?
                """, actorId, reason, botId);
        long dropped = fenceAndDropPending(botId, "ADMIN_DISABLED");
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", bot.username());
        detail.put("ownerId", bot.ownerId() == null ? null : bot.ownerId().toString());
        detail.put("pendingDropped", dropped);
        audit.record(actorId, liveRole, "BOT_DISABLE", "BOT", botId.toString(), reason, detail, ip);
        return requireDetail(botId);
    }

    @Transactional
    public Detail enable(UUID actorId, UUID botId, String rawReason, String ip) {
        String reason = requireReason(rawReason);
        User.Role liveRole = authority.lockActiveStaffWithUser(
                actorId, botId, true, User.Role.ADMIN);
        LockedBot bot = lockBot(botId);
        if (bot == null || bot.deleted()) {
            throw ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found");
        }
        requireExternal(bot, "Built-in bots cannot be changed");
        if (!bot.adminDisabled()) {
            // Idempotent: an owner-paused bot is not force-enabled by this route.
            return requireDetail(botId);
        }
        jdbc.update("""
                UPDATE bots
                SET enabled = TRUE, admin_disabled_at = NULL, admin_disabled_by = NULL,
                    admin_disabled_reason = NULL, metadata_version = metadata_version + 1,
                    delivery_generation = delivery_generation + 1
                WHERE id = ?
                """, botId);
        tokens.fenceDeliveryLeases(botId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", bot.username());
        detail.put("ownerId", bot.ownerId() == null ? null : bot.ownerId().toString());
        audit.record(actorId, liveRole, "BOT_ENABLE", "BOT", botId.toString(), reason, detail, ip);
        return requireDetail(botId);
    }

    @Transactional
    public Detail revokeCredentials(UUID actorId, UUID botId, String rawReason, String ip) {
        String reason = requireReason(rawReason);
        User.Role liveRole = authority.lockActiveStaffWithUser(
                actorId, botId, true, User.Role.ADMIN);
        LockedBot bot = lockBot(botId);
        if (bot == null || bot.deleted()) {
            throw ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found");
        }
        requireExternal(bot, "Built-in bots have no credentials");
        if (!bot.credentialActive()) {
            return requireDetail(botId);
        }
        long newCredentialGeneration = bot.credentialGeneration() + 1;
        jdbc.update("""
                UPDATE bots
                SET token_hash = NULL, credential_generation = ?,
                    delivery_generation = delivery_generation + 1
                WHERE id = ?
                """, newCredentialGeneration, botId);
        long dropped = fenceAndDropPending(botId, "ADMIN_CREDENTIAL_REVOKE");
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("username", bot.username());
        detail.put("ownerId", bot.ownerId() == null ? null : bot.ownerId().toString());
        detail.put("credentialGeneration", newCredentialGeneration);
        detail.put("pendingDropped", dropped);
        audit.record(actorId, liveRole, "BOT_CREDENTIAL_REVOKE", "BOT", botId.toString(),
                reason, detail, ip);
        return requireDetail(botId);
    }

    // ------------------------------------------------------------ internals

    private Summary summary() {
        return jdbc.queryForObject("""
                SELECT count(*) AS total,
                       count(*) FILTER (WHERE b.kind = 'BUILTIN') AS builtin,
                       count(*) FILTER (WHERE b.kind = 'EXTERNAL') AS external,
                       count(*) FILTER (WHERE b.deleted_at IS NULL AND b.enabled
                                              AND b.admin_disabled_at IS NULL) AS enabled,
                       count(*) FILTER (WHERE b.deleted_at IS NULL AND NOT b.enabled
                                              AND b.admin_disabled_at IS NULL) AS disabled,
                       count(*) FILTER (WHERE b.deleted_at IS NULL
                                              AND b.admin_disabled_at IS NOT NULL) AS admin_disabled,
                       count(*) FILTER (WHERE b.deleted_at IS NOT NULL) AS deleted,
                       count(*) FILTER (WHERE b.deleted_at IS NULL
                                              AND COALESCE(d.mode, 'POLLING') = 'WEBHOOK') AS webhook,
                       count(*) FILTER (WHERE b.deleted_at IS NULL
                                              AND COALESCE(d.mode, 'POLLING') = 'POLLING') AS polling,
                       COALESCE(SUM(CASE WHEN b.deleted_at IS NULL
                                         THEN COALESCE(up.pending_count, 0) ELSE 0 END), 0) AS pending_updates,
                       COALESCE(SUM(CASE WHEN b.deleted_at IS NULL
                                         THEN COALESCE(up.in_flight_count, 0) ELSE 0 END), 0) AS in_flight,
                       count(*) FILTER (WHERE %s) AS delivery_errors
                FROM bots b
                LEFT JOIN bot_dispatch_config d ON d.bot_id = b.id
                LEFT JOIN LATERAL (
                    SELECT count(*) FILTER (
                               WHERE u.state IN ('READY', 'CLAIMED') AND u.expires_at > now()
                           ) AS pending_count,
                           count(*) FILTER (
                               WHERE u.state = 'CLAIMED' AND u.expires_at > now()
                                 AND u.lease_until > now()
                           ) AS in_flight_count
                    FROM bot_updates u
                    WHERE u.bot_id = b.id
                ) up ON TRUE
                """.formatted(DELIVERY_ERROR_PREDICATE),
                (rs, rowNum) -> new Summary(
                        rs.getLong("total"),
                        rs.getLong("builtin"),
                        rs.getLong("external"),
                        rs.getLong("enabled"),
                        rs.getLong("disabled"),
                        rs.getLong("admin_disabled"),
                        rs.getLong("deleted"),
                        rs.getLong("webhook"),
                        rs.getLong("polling"),
                        rs.getLong("pending_updates"),
                        rs.getLong("in_flight"),
                        rs.getLong("delivery_errors")));
    }

    private Detail requireDetail(UUID botId) {
        List<Row> rows = jdbc.query(ITEM_SELECT + " WHERE b.id = ?",
                (rs, rowNum) -> mapRow(rs), botId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_NOT_FOUND, "Bot not found");
        }
        Row row = rows.getFirst();
        List<Command> commands = jdbc.query("""
                SELECT command, description, usage_suffix, position
                FROM bot_commands WHERE bot_id = ?
                ORDER BY position, command
                """, (rs, rowNum) -> new Command(
                rs.getString("command"),
                rs.getString("description"),
                rs.getString("usage_suffix"),
                rs.getInt("position")), botId);
        return new Detail(row.item(), row.adminDisabledBy(), row.adminDisabledByName(),
                row.metadataVersion(), commands);
    }

    private Row mapRow(ResultSet rs) throws SQLException {
        Delivery delivery = new Delivery(
                rs.getString("delivery_mode"),
                sanitizeWebhookEndpoint(rs.getString("webhook_url")),
                rs.getBoolean("secret_configured"),
                rs.getLong("pending_count"),
                rs.getLong("in_flight_count"),
                instant(rs, "last_success_at"),
                instant(rs, "last_error_at"),
                rs.getString("last_error_code"),
                instant(rs, "next_retry_at"),
                rs.getLong("delivery_generation"));
        Item item = new Item(
                rs.getObject("id", UUID.class),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("description"),
                rs.getString("kind"),
                rs.getBoolean("enabled"),
                rs.getBoolean("admin_disabled"),
                rs.getBoolean("deleted"),
                instant(rs, "admin_disabled_at"),
                rs.getString("admin_disabled_reason"),
                rs.getObject("owner_id", UUID.class),
                rs.getString("owner_display_name"),
                rs.getString("owner_email"),
                instant(rs, "created_at"),
                rs.getLong("command_count"),
                rs.getLong("install_count"),
                rs.getBoolean("credential_active"),
                rs.getLong("credential_generation"),
                delivery);
        return new Row(item, rs.getObject("admin_disabled_by", UUID.class),
                rs.getString("admin_disabled_by_name"), rs.getLong("metadata_version"));
    }

    private LockedBot lockBot(UUID botId) {
        return jdbc.query("""
                SELECT id, owner_id, kind, username,
                       (deleted_at IS NOT NULL) AS deleted,
                       (admin_disabled_at IS NOT NULL) AS admin_disabled,
                       (token_hash IS NOT NULL) AS credential_active,
                       credential_generation
                FROM bots WHERE id = ? FOR UPDATE
                """, (rs, rowNum) -> new LockedBot(
                rs.getObject("id", UUID.class),
                rs.getObject("owner_id", UUID.class),
                rs.getString("kind"),
                rs.getString("username"),
                rs.getBoolean("deleted"),
                rs.getBoolean("admin_disabled"),
                rs.getBoolean("credential_active"),
                rs.getLong("credential_generation")), botId).stream().findFirst().orElse(null);
    }

    /**
     * Fence active people/worker leases first, then settle every remaining
     * READY/CLAIMED row as DROPPED so no queued update can be delivered after
     * an administrative action.
     */
    private long fenceAndDropPending(UUID botId, String dropReason) {
        tokens.fenceDeliveryLeases(botId);
        return jdbc.update("""
                UPDATE bot_updates
                SET state = 'DROPPED', drop_reason = ?, lease_id = NULL, lease_until = NULL
                WHERE bot_id = ? AND state IN ('READY', 'CLAIMED')
                """, dropReason, botId);
    }

    private static void requireExternal(LockedBot bot, String message) {
        if (!"EXTERNAL".equals(bot.kind())) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, message);
        }
    }

    private static String normalizeQuery(String raw) {
        if (raw == null) {
            return null;
        }
        String clean = raw.strip();
        if (clean.isEmpty()) {
            return null;
        }
        if (clean.codePointCount(0, clean.length()) > MAX_QUERY_LENGTH || clean.indexOf('\0') >= 0) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "q must be at most " + MAX_QUERY_LENGTH + " characters");
        }
        return clean;
    }

    private static String parseFilter(String field, String raw, Set<String> allowed) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String clean = raw.strip().toUpperCase(Locale.ROOT);
        if (!allowed.contains(clean)) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "Unknown " + field + " filter", Map.of("field", field));
        }
        return clean;
    }

    private static String requireReason(String raw) {
        if (raw == null) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        String clean = raw.strip();
        if (clean.isEmpty() || clean.indexOf('\0') >= 0
                || clean.codePointCount(0, clean.length()) > MAX_REASON_LENGTH) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED,
                    "A reason between 1 and 500 characters is required");
        }
        return clean;
    }

    /**
     * Safe endpoint display: scheme, host, port and path only. Query strings,
     * fragments and userinfo often carry webhook bearer secrets and are removed.
     */
    static String sanitizeWebhookEndpoint(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            URI uri = URI.create(raw.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return null;
            }
            StringBuilder out = new StringBuilder(scheme).append("://").append(host);
            if (uri.getPort() != -1) {
                out.append(':').append(uri.getPort());
            }
            String path = uri.getRawPath();
            if (path != null && !path.isEmpty()) {
                out.append(path);
            }
            return out.length() > 200 ? out.substring(0, 199) + "…" : out.toString();
        } catch (RuntimeException invalid) {
            return null;
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
