package com.nexachat.bot.repository;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable bot delivery configuration, exclusive polling lease and offset ACK
 * SQL. The authoritative delivery generation lives only on {@code bots};
 * polling holds a short, UUID-fenced lease on {@code bot_dispatch_config} so even a
 * timeout-0 request is exclusive, and every selection rechecks the current
 * credential/owner, mode and generation before publishing updates.
 */
@Repository
public class BotDeliveryRepository {

    public static final int LEASE_GRACE_SECONDS = 10;
    public static final int MAX_POLL_WAITERS = 100;
    public static final int CLEANUP_LIMIT = 200;

    public record PollLease(UUID botId, UUID leaseId, long credentialGeneration,
                            long deliveryGeneration, long effectiveOffset,
                            long nextUpdateId) {
    }

    public record PollCandidate(long updateId, UUID conversationId, UUID sourceSenderId,
                                String conversationType, String directKey) {
    }

    public record FinalPollState(long deliveryGeneration, String mode) {
    }

    /** Locked delivery row carrying only mode, URL and whether secret material exists. */
    public record WebhookConfig(String mode, String url, boolean secretConfigured,
                                Integer keyVersion) {
    }

    /** Result of an authoritative optimistic-free generation bump on the bot row. */
    public record BumpedGeneration(long generation) {
    }

    /** Due webhook head (bot id + oldest pending update id) captured before locks. */
    public record WebhookHead(UUID botId, long updateId) {
    }

    /** Locked current webhook material needed for one publication attempt. */
    public record WebhookPublicationConfig(String url, byte[] ciphertext, byte[] nonce,
                                           int keyVersion) {
        public WebhookPublicationConfig {
            ciphertext = ciphertext == null ? null : ciphertext.clone();
            nonce = nonce == null ? null : nonce.clone();
        }

        @Override
        public byte[] ciphertext() {
            return ciphertext == null ? null : ciphertext.clone();
        }

        @Override
        public byte[] nonce() {
            return nonce == null ? null : nonce.clone();
        }

        @Override
        public String toString() {
            return "WebhookPublicationConfig[url=" + url
                    + ", secret=<redacted>, keyVersion=" + keyVersion + "]";
        }
    }

    private record BotPollRow(String kind, boolean enabled, boolean deleted,
                              boolean tokenActive, long credentialGeneration,
                              long deliveryGeneration, long nextUpdateId, long pollAckOffset,
                              UUID ownerId, String ownerKind, boolean ownerDeleted,
                              boolean ownerSuspended) {
    }

    private record DeliveryRow(String mode, UUID pollLeaseId, boolean leaseActive) {
    }

    private record FinalBotRow(String kind, boolean enabled, boolean deleted,
                               boolean tokenActive, long credentialGeneration,
                               long deliveryGeneration, UUID ownerId, String ownerKind,
                               boolean ownerDeleted, boolean ownerSuspended,
                               String mode, UUID pollLeaseId, boolean leaseActive) {
    }

    private final JdbcTemplate jdbc;

    public BotDeliveryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Non-locking pre-read of the bot owner used only to size the sorted user
     * parent locks before the bot row lock.
     */
    public UUID ownerIdForBot(UUID botId) {
        List<UUID> owners = jdbc.query("SELECT owner_id FROM bots WHERE id = ?",
                (rs, rowNum) -> rs.getObject("owner_id", UUID.class), botId);
        return owners.isEmpty() ? null : owners.getFirst();
    }

    /**
     * Short initial transaction: applies explicit offset ACK monotonically,
     * validates the current credential/owner/mode/offset and acquires the
     * exclusive poll lease (including timeout 0). Throws the typed Bot API
     * error for conflicts/stale credentials; the caller's transaction rolls
     * back so an ACK never commits when the lease conflicts.
     */
    @Transactional
    public PollLease acquirePollLease(UUID botId, long expectedCredentialGeneration,
                                      Long offset, int timeoutSeconds) {
        if (botId == null) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        UUID ownerId = ownerIdForBot(botId);
        List<UUID> parentUsers = new ArrayList<>();
        parentUsers.add(botId);
        if (ownerId != null) {
            parentUsers.add(ownerId);
        }
        lockUsersForShare(parentUsers);
        List<BotPollRow> bots = jdbc.query("""
                SELECT b.kind, b.enabled, b.deleted_at IS NOT NULL AS deleted,
                       (b.token_hash IS NOT NULL) AS token_active,
                       b.credential_generation, b.delivery_generation,
                       b.next_update_id, b.poll_ack_offset, b.owner_id,
                       o.account_kind AS owner_kind,
                       o.deleted_at IS NOT NULL AS owner_deleted,
                       o.suspended_at IS NOT NULL AS owner_suspended
                FROM bots b
                LEFT JOIN users o ON o.id = b.owner_id
                WHERE b.id = ?
                FOR NO KEY UPDATE OF b
                """, (rs, rowNum) -> new BotPollRow(
                rs.getString("kind"), rs.getBoolean("enabled"), rs.getBoolean("deleted"),
                rs.getBoolean("token_active"), rs.getLong("credential_generation"),
                rs.getLong("delivery_generation"), rs.getLong("next_update_id"),
                rs.getLong("poll_ack_offset"), rs.getObject("owner_id", UUID.class),
                rs.getString("owner_kind"), rs.getBoolean("owner_deleted"),
                rs.getBoolean("owner_suspended")), botId);
        if (bots.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        BotPollRow bot = bots.getFirst();
        if (!BotCatalog.KIND_EXTERNAL.equals(bot.kind()) || bot.deleted()
                || !bot.tokenActive() || bot.credentialGeneration() != expectedCredentialGeneration) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        if (!bot.enabled() || bot.ownerId() == null || !"HUMAN".equals(bot.ownerKind())
                || bot.ownerDeleted() || bot.ownerSuspended()) {
            throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE, "Bot is unavailable");
        }

        DeliveryRow delivery = lockDelivery(botId);
        if ("WEBHOOK".equals(delivery.mode())) {
            throw ApiException.of(ApiErrorCode.BOT_WEBHOOK_ACTIVE,
                    "Bot is in webhook mode; polling is not available");
        }
        if (delivery.leaseActive()) {
            throw ApiException.of(ApiErrorCode.BOT_POLL_CONFLICT,
                    "Another poll is already active for this bot");
        }

        long nextUpdateId = bot.nextUpdateId();
        long maxOffset = nextUpdateId == Long.MAX_VALUE ? Long.MAX_VALUE : nextUpdateId + 1;
        if (offset != null && (offset < 0 || offset > maxOffset)) {
            throw ApiException.of(ApiErrorCode.BOT_OFFSET_INVALID,
                    "offset must be between 0 and the next update id");
        }
        long ackOffset = bot.pollAckOffset();
        if (offset != null && offset > 0) {
            jdbc.update("""
                    UPDATE bot_updates
                    SET state = 'ACKED', lease_id = NULL, lease_until = NULL
                    WHERE bot_id = ? AND update_id < ? AND state IN ('READY', 'CLAIMED')
                    """, botId, offset);
            if (offset > ackOffset) {
                jdbc.update("UPDATE bots SET poll_ack_offset = ? WHERE id = ?", offset, botId);
                ackOffset = offset;
            }
        }
        long effectiveOffset = Math.max(ackOffset, offset == null ? 0L : offset);

        UUID leaseId = UUID.randomUUID();
        int grace = timeoutSeconds + LEASE_GRACE_SECONDS;
        int acquired = jdbc.update("""
                UPDATE bot_dispatch_config
                SET poll_lease_id = ?,
                    poll_lease_until = now() + CAST(? AS integer) * INTERVAL '1 second',
                    updated_at = now()
                WHERE bot_id = ?
                """, leaseId, grace, botId);
        if (acquired != 1) {
            throw ApiException.of(ApiErrorCode.BOT_POLL_CONFLICT,
                    "Poll lease could not be acquired");
        }
        return new PollLease(botId, leaseId, bot.credentialGeneration(),
                bot.deliveryGeneration(), effectiveOffset, nextUpdateId);
    }

    /** Conditional lease release: only the owning lease UUID can clear it. */
    @Transactional
    public boolean releasePollLease(UUID botId, UUID leaseId) {
        if (botId == null || leaseId == null) {
            return false;
        }
        return jdbc.update("""
                UPDATE bot_dispatch_config
                SET poll_lease_id = NULL, poll_lease_until = NULL, updated_at = now()
                WHERE bot_id = ? AND poll_lease_id = ?
                """, botId, leaseId) == 1;
    }

    /**
     * Locks the per-bot delivery row for a webhook mode mutation, creating the
     * default POLLING row only if it is genuinely absent. Callers already hold
     * the bot row lock, keeping the users -> bot -> delivery lock order.
     */
    @Transactional
    public WebhookConfig lockWebhookConfig(UUID botId) {
        jdbc.update("""
                INSERT INTO bot_dispatch_config (bot_id, mode) VALUES (?, 'POLLING')
                ON CONFLICT (bot_id) DO NOTHING
                """, botId);
        List<WebhookConfig> rows = jdbc.query("""
                SELECT mode, webhook_url,
                       (webhook_secret_ciphertext IS NOT NULL
                        AND webhook_secret_nonce IS NOT NULL
                        AND webhook_key_version IS NOT NULL) AS secret_configured,
                       webhook_key_version
                FROM bot_dispatch_config
                WHERE bot_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new WebhookConfig(
                rs.getString("mode"),
                rs.getString("webhook_url"),
                rs.getBoolean("secret_configured"),
                rs.getObject("webhook_key_version") == null
                        ? null : rs.getInt("webhook_key_version")), botId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_DELIVERY_CHANGED,
                    "Bot delivery configuration is unavailable");
        }
        return rows.getFirst();
    }

    /** Writes WEBHOOK mode with a fresh encrypted secret and fences any poll lease. */
    @Transactional
    public void writeWebhookConfigWithSecret(UUID botId, String url, byte[] ciphertext,
                                             byte[] nonce, int keyVersion) {
        jdbc.update("""
                UPDATE bot_dispatch_config
                SET mode = 'WEBHOOK', webhook_url = ?, webhook_secret_ciphertext = ?,
                    webhook_secret_nonce = ?, webhook_key_version = ?,
                    last_error_at = NULL, last_error_code = NULL, next_retry_at = NULL,
                    poll_lease_id = NULL, poll_lease_until = NULL, updated_at = now()
                WHERE bot_id = ?
                """, url, ciphertext, nonce, keyVersion, botId);
    }

    /** Writes WEBHOOK mode keeping the existing encrypted secret unchanged. */
    @Transactional
    public void writeWebhookConfigKeepSecret(UUID botId, String url) {
        jdbc.update("""
                UPDATE bot_dispatch_config
                SET mode = 'WEBHOOK', webhook_url = ?,
                    last_error_at = NULL, last_error_code = NULL, next_retry_at = NULL,
                    poll_lease_id = NULL, poll_lease_until = NULL, updated_at = now()
                WHERE bot_id = ?
                """, url, botId);
    }

    /** Writes WEBHOOK mode with an explicitly cleared secret. */
    @Transactional
    public void writeWebhookConfigWithoutSecret(UUID botId, String url) {
        jdbc.update("""
                UPDATE bot_dispatch_config
                SET mode = 'WEBHOOK', webhook_url = ?,
                    webhook_secret_ciphertext = NULL, webhook_secret_nonce = NULL,
                    webhook_key_version = NULL,
                    last_error_at = NULL, last_error_code = NULL, next_retry_at = NULL,
                    poll_lease_id = NULL, poll_lease_until = NULL, updated_at = now()
                WHERE bot_id = ?
                """, url, botId);
    }

    /** Returns a bot to POLLING and clears URL, secret material, stale webhook status and any poll lease. */
    @Transactional
    public void clearWebhookConfig(UUID botId) {
        jdbc.update("""
                UPDATE bot_dispatch_config
                SET mode = 'POLLING', webhook_url = NULL,
                    webhook_secret_ciphertext = NULL, webhook_secret_nonce = NULL,
                    webhook_key_version = NULL,
                    last_success_at = NULL, last_error_at = NULL,
                    last_error_code = NULL, next_retry_at = NULL,
                    poll_lease_id = NULL, poll_lease_until = NULL, updated_at = now()
                WHERE bot_id = ?
                """, botId);
    }

    /**
     * Non-locking due-head capture for the webhook worker. Only the oldest live
     * pending row per eligible bot is considered: a younger READY row is never
     * exposed while the head is in backoff or an active CLAIMED lease. Eligibility
     * requires current external HUMAN ownership, active token, WEBHOOK mode, URL
     * and complete encrypted secret material.
     */
    public List<WebhookHead> captureDueWebhookHeads(int limit) {
        int bounded = Math.max(1, Math.min(limit, 32));
        return jdbc.query("""
                SELECT b.id AS bot_id, head.update_id
                FROM bots b
                JOIN users o ON o.id = b.owner_id
                JOIN bot_dispatch_config d ON d.bot_id = b.id
                JOIN LATERAL (
                    SELECT u.update_id, u.state, u.next_attempt_at, u.lease_until
                    FROM bot_updates u
                    WHERE u.bot_id = b.id AND u.state IN ('READY', 'CLAIMED')
                      AND u.expires_at > now()
                    ORDER BY u.update_id
                    LIMIT 1
                ) head ON TRUE
                WHERE b.kind = 'EXTERNAL' AND b.deleted_at IS NULL AND b.enabled
                  AND b.token_hash IS NOT NULL
                  AND o.account_kind = 'HUMAN' AND o.deleted_at IS NULL
                  AND o.suspended_at IS NULL
                  AND d.mode = 'WEBHOOK' AND d.webhook_url IS NOT NULL
                  AND d.webhook_secret_ciphertext IS NOT NULL
                  AND d.webhook_secret_nonce IS NOT NULL
                  AND d.webhook_key_version IS NOT NULL
                  AND ((head.state = 'READY' AND head.next_attempt_at <= now())
                       OR (head.state = 'CLAIMED' AND head.lease_until IS NOT NULL
                           AND head.lease_until <= now()))
                ORDER BY COALESCE(head.lease_until, head.next_attempt_at), head.update_id, b.id
                LIMIT ?
                """, (rs, rowNum) -> new WebhookHead(
                rs.getObject("bot_id", UUID.class), rs.getLong("update_id")), bounded);
    }

    /**
     * Locks and returns the current webhook publication config only when the
     * bot is still in WEBHOOK mode with a complete secret and the expected
     * authoritative delivery generation. Callers already hold the bot row share
     * lock (users -> bot -> delivery lock order).
     */
    public Optional<WebhookPublicationConfig> currentWebhookForPublication(
            UUID botId, long expectedDeliveryGeneration) {
        if (botId == null) {
            return Optional.empty();
        }
        List<WebhookPublicationConfig> rows = jdbc.query("""
                SELECT d.webhook_url, d.webhook_secret_ciphertext,
                       d.webhook_secret_nonce, d.webhook_key_version
                FROM bot_dispatch_config d
                JOIN bots b ON b.id = d.bot_id
                WHERE d.bot_id = ? AND d.mode = 'WEBHOOK' AND d.webhook_url IS NOT NULL
                  AND d.webhook_secret_ciphertext IS NOT NULL
                  AND d.webhook_secret_nonce IS NOT NULL
                  AND d.webhook_key_version IS NOT NULL
                  AND b.delivery_generation = ?
                FOR SHARE OF d
                """, (rs, rowNum) -> new WebhookPublicationConfig(
                rs.getString("webhook_url"),
                rs.getBytes("webhook_secret_ciphertext"),
                rs.getBytes("webhook_secret_nonce"),
                rs.getInt("webhook_key_version")), botId, expectedDeliveryGeneration);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** Fenced success status update for the current webhook generation. */
    @Transactional
    public void markSuccess(UUID botId, long deliveryGeneration) {
        jdbc.update("""
                UPDATE bot_dispatch_config d
                SET last_success_at = now(), last_error_at = NULL, last_error_code = NULL,
                    next_retry_at = NULL, updated_at = now()
                FROM bots b
                WHERE d.bot_id = b.id AND d.bot_id = ? AND d.mode = 'WEBHOOK'
                  AND b.delivery_generation = ?
                """, botId, deliveryGeneration);
    }

    /** Fenced failure status/backoff update for the current webhook generation. */
    @Transactional
    public void markFailure(UUID botId, long deliveryGeneration, String errorCode,
                            java.time.Instant nextRetryAt) {
        String code = safeErrorCode(errorCode);
        jdbc.update("""
                UPDATE bot_dispatch_config d
                SET last_error_at = now(), last_error_code = ?, next_retry_at = ?,
                    updated_at = now()
                FROM bots b
                WHERE d.bot_id = b.id AND d.bot_id = ? AND d.mode = 'WEBHOOK'
                  AND b.delivery_generation = ?
                """, code,
                nextRetryAt == null ? null : java.time.OffsetDateTime.ofInstant(
                        nextRetryAt, java.time.ZoneOffset.UTC),
                botId, deliveryGeneration);
    }

    /** Increments the authoritative delivery generation on the locked bot row. */
    @Transactional
    public long bumpDeliveryGeneration(UUID botId) {
        Long generation = jdbc.queryForObject("""
                UPDATE bots SET delivery_generation = delivery_generation + 1
                WHERE id = ?
                RETURNING delivery_generation
                """, Long.class, botId);
        if (generation == null) {
            throw ApiException.of(ApiErrorCode.BOT_DELIVERY_CHANGED,
                    "Bot delivery configuration is unavailable");
        }
        return generation;
    }

    /**
     * Bounded non-locking candidate capture used to size parent locks before
     * the final selection transaction. READY, live and due rows only.
     */
    public List<PollCandidate> captureCandidates(UUID botId, long floorOffset, int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 100));
        return jdbc.query("""
                SELECT u.update_id, u.conversation_id, u.source_sender_id,
                       c.type AS conversation_type, c.direct_key
                FROM bot_updates u
                JOIN conversations c ON c.id = u.conversation_id
                WHERE u.bot_id = ? AND u.state = 'READY' AND u.update_id >= ?
                  AND u.expires_at > now() AND u.next_attempt_at <= now()
                ORDER BY u.update_id
                LIMIT ?
                """, (rs, rowNum) -> new PollCandidate(
                rs.getLong("update_id"),
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("source_sender_id", UUID.class),
                rs.getString("conversation_type"),
                rs.getString("direct_key")), botId, floorOffset, boundedLimit);
    }

    /** Locks the captured conversations FOR SHARE in sorted UUID order. */
    public void lockConversationsForShare(Collection<UUID> conversationIds) {
        List<UUID> sorted = conversationIds == null ? List.of()
                : conversationIds.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (sorted.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(sorted.size(), "?"));
        jdbc.query("SELECT id FROM conversations WHERE id IN (" + placeholders
                + ") ORDER BY id FOR SHARE", rs -> {
        }, sorted.toArray());
    }

    /**
     * Final current-state recheck for poll publication after the captured user
     * parents (FOR SHARE) and bot row (FOR SHARE) are locked. Credential/owner
     * staleness wins over mode/generation; webhook mode and generation changes
     * are distinct 409 conflicts, and a lost lease cannot publish.
     */
    public FinalPollState finalCheck(UUID botId, long expectedCredentialGeneration,
                                     long expectedDeliveryGeneration, UUID leaseId) {
        List<FinalBotRow> rows = jdbc.query("""
                SELECT b.kind, b.enabled, b.deleted_at IS NOT NULL AS deleted,
                       (b.token_hash IS NOT NULL) AS token_active,
                       b.credential_generation, b.delivery_generation, b.owner_id,
                       o.account_kind AS owner_kind,
                       o.deleted_at IS NOT NULL AS owner_deleted,
                       o.suspended_at IS NOT NULL AS owner_suspended,
                       COALESCE(d.mode, 'POLLING') AS mode,
                       d.poll_lease_id,
                       (d.poll_lease_id IS NOT NULL AND d.poll_lease_until > now()) AS lease_active
                FROM bots b
                LEFT JOIN users o ON o.id = b.owner_id
                LEFT JOIN bot_dispatch_config d ON d.bot_id = b.id
                WHERE b.id = ?
                """, (rs, rowNum) -> new FinalBotRow(
                rs.getString("kind"), rs.getBoolean("enabled"), rs.getBoolean("deleted"),
                rs.getBoolean("token_active"), rs.getLong("credential_generation"),
                rs.getLong("delivery_generation"), rs.getObject("owner_id", UUID.class),
                rs.getString("owner_kind"), rs.getBoolean("owner_deleted"),
                rs.getBoolean("owner_suspended"), rs.getString("mode"),
                rs.getObject("poll_lease_id", UUID.class),
                rs.getBoolean("lease_active")), botId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        FinalBotRow row = rows.getFirst();
        if (!BotCatalog.KIND_EXTERNAL.equals(row.kind()) || row.deleted()
                || !row.tokenActive() || row.credentialGeneration() != expectedCredentialGeneration) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        if (!row.enabled() || row.ownerId() == null || !"HUMAN".equals(row.ownerKind())
                || row.ownerDeleted() || row.ownerSuspended()) {
            throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE, "Bot is unavailable");
        }
        if ("WEBHOOK".equals(row.mode())) {
            throw ApiException.of(ApiErrorCode.BOT_WEBHOOK_ACTIVE,
                    "Bot is in webhook mode; polling is not available");
        }
        if (row.deliveryGeneration() != expectedDeliveryGeneration) {
            throw ApiException.of(ApiErrorCode.BOT_DELIVERY_CHANGED,
                    "Bot delivery configuration changed while polling");
        }
        if (!row.leaseActive() || row.pollLeaseId() == null
                || !row.pollLeaseId().equals(leaseId)) {
            throw ApiException.of(ApiErrorCode.BOT_POLL_CONFLICT,
                    "This poll no longer owns the active poll lease");
        }
        return new FinalPollState(row.deliveryGeneration(), row.mode());
    }

    /** Current conversation wire type ({@code direct} or {@code group}). */
    public String chatType(UUID conversationId) {
        List<String> types = jdbc.query("SELECT type FROM conversations WHERE id = ?",
                (rs, rowNum) -> rs.getString("type"), conversationId);
        if (types.isEmpty()) {
            return null;
        }
        return "DIRECT".equals(types.getFirst()) ? "direct" : "group";
    }

    private DeliveryRow lockDelivery(UUID botId) {
        List<DeliveryRow> rows = queryDelivery(botId);
        if (rows.isEmpty()) {
            jdbc.update("""
                    INSERT INTO bot_dispatch_config (bot_id, mode) VALUES (?, 'POLLING')
                    ON CONFLICT (bot_id) DO NOTHING
                    """, botId);
            rows = queryDelivery(botId);
        }
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_DELIVERY_CHANGED,
                    "Bot delivery configuration is unavailable");
        }
        return rows.getFirst();
    }

    private List<DeliveryRow> queryDelivery(UUID botId) {
        return jdbc.query("""
                SELECT mode, poll_lease_id,
                       (poll_lease_id IS NOT NULL AND poll_lease_until > now()) AS lease_active
                FROM bot_dispatch_config
                WHERE bot_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new DeliveryRow(
                rs.getString("mode"),
                rs.getObject("poll_lease_id", UUID.class),
                rs.getBoolean("lease_active")), botId);
    }

    private static String safeErrorCode(String raw) {
        String value = raw == null ? "" : raw.trim().toUpperCase(java.util.Locale.ROOT);
        StringBuilder safe = new StringBuilder(value.length());
        for (int i = 0; i < value.length() && safe.length() < 64; i++) {
            char ch = value.charAt(i);
            boolean allowed = (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-';
            safe.append(allowed ? ch : '_');
        }
        return safe.length() == 0 ? "DELIVERY_FAILED" : safe.toString();
    }

    private void lockUsersForShare(Collection<UUID> userIds) {
        List<UUID> sorted = userIds.stream().filter(Objects::nonNull).distinct().sorted().toList();
        if (sorted.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(sorted.size(), "?"));
        jdbc.query("SELECT id FROM users WHERE id IN (" + placeholders
                + ") ORDER BY id FOR SHARE", rs -> {
        }, sorted.toArray());
    }
}
