package com.nexachat.bot.repository;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.bot.service.BotSourceAdmission;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Durable, ordered per-bot update queue and source capability storage.
 *
 * <p>IDs are allocated from {@code bots.next_update_id} while the bot row
 * lock taken before the conversation lock is still held, so a later-committing
 * transaction can never publish a lower ID after a higher one committed. The
 * queue never stores a plaintext snapshot: rows carry only source references,
 * revision, installation and requester membership epochs and TTL. ACK, retry
 * and reset operations are fenced by lease UUID, claim generation and the
 * bot's current delivery generation.</p>
 */
@Repository
public class BotUpdateRepository {

    public static final int CLEANUP_LIMIT_MAX = 200;

    public enum EnqueueStatus {
        ENQUEUED,
        DUPLICATE,
        QUEUE_FULL,
        NOT_ELIGIBLE
    }

    public record EnqueueResult(EnqueueStatus status, long updateId) {
        public boolean enqueued() {
            return status == EnqueueStatus.ENQUEUED;
        }
    }

    public record ClaimedUpdate(UUID botId, long updateId, UUID sourceMessageId,
                                UUID conversationId, UUID sourceSenderId,
                                long sourceRevision, UUID installationEpoch,
                                UUID requesterMembershipEpoch, int attempts,
                                UUID leaseId, Instant leaseUntil, long claimGeneration,
                                Instant expiresAt) {
    }

    public record ClaimedWebhook(UUID botId, long updateId, UUID leaseId, long claimGeneration,
                                 int attempts, long credentialGeneration, long deliveryGeneration,
                                 String url, Instant leaseUntil, Instant expiresAt) {
    }

    public record UpdateRow(UUID botId, long updateId, UUID sourceMessageId,
                            UUID conversationId, UUID sourceSenderId, long sourceRevision,
                            UUID installationEpoch, UUID requesterMembershipEpoch,
                            String state, int attempts, UUID leaseId, Instant leaseUntil,
                            long claimGeneration, String dropReason, Instant createdAt,
                            Instant expiresAt) {
    }

    private record BotAvailability(String kind, boolean enabled, boolean deleted,
                                   UUID ownerId, String ownerKind, boolean ownerDeleted,
                                   boolean ownerSuspended) {
    }

    private record ConversationState(String type, String directKey, boolean e2eeEnabled) {
    }

    private record WebhookEligibility(long credentialGeneration, long deliveryGeneration,
                                      String url) {
    }

    private record Head(long updateId, String state, boolean readyDue, boolean leaseExpired) {
    }

    private record ClaimRow(int attempts, long claimGeneration, Instant leaseUntil,
                            Instant expiresAt) {
    }

    private record SourceEligibility(UUID conversationId, UUID senderId, String type,
                                     String encryption, boolean peerSuppressed,
                                     boolean deleted, boolean expired, long changeVersion,
                                     String senderKind, boolean senderDeleted,
                                     String content) {
    }

    private final JdbcTemplate jdbc;

    public BotUpdateRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Enqueues one ordered update for the source message in the caller's source
     * transaction. Revalidates the current bot/owner/install/source/block/E2EE
     * state and the 10,000 pending cap. A full queue returns
     * {@link EnqueueStatus#QUEUE_FULL} without incrementing the counter so the
     * human source stays committed and a deterministic busy notice can follow.
     */
    @Transactional
    public EnqueueResult enqueue(UUID botId, UUID conversationId, UUID sourceMessageId,
                                 UUID sourceSenderId, long sourceRevision,
                                 UUID installationEpoch, UUID requesterMembershipEpoch,
                                 Instant sourceExpiresAt) {
        if (botId == null || conversationId == null || sourceMessageId == null
                || sourceSenderId == null || installationEpoch == null
                || requesterMembershipEpoch == null) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }
        // Same lock mode as the source transaction's target-bot row lock.
        List<UUID> locked = jdbc.query("""
                SELECT b.id FROM bots b
                WHERE b.id = ?
                FOR NO KEY UPDATE OF b
                """, (rs, rowNum) -> rs.getObject("id", UUID.class), botId);
        if (locked.isEmpty()) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }
        List<Long> existing = jdbc.query("""
                SELECT update_id FROM bot_updates
                WHERE bot_id = ? AND source_message_id = ?
                """, (rs, rowNum) -> rs.getLong(1), botId, sourceMessageId);
        if (!existing.isEmpty()) {
            return new EnqueueResult(EnqueueStatus.DUPLICATE, existing.getFirst());
        }

        List<BotAvailability> bots = jdbc.query("""
                SELECT b.kind, b.enabled, b.deleted_at IS NOT NULL AS deleted,
                       b.owner_id, o.account_kind AS owner_kind,
                       o.deleted_at IS NOT NULL AS owner_deleted,
                       o.suspended_at IS NOT NULL AS owner_suspended
                FROM bots b
                LEFT JOIN users o ON o.id = b.owner_id
                WHERE b.id = ?
                """, (rs, rowNum) -> new BotAvailability(
                rs.getString("kind"), rs.getBoolean("enabled"), rs.getBoolean("deleted"),
                rs.getObject("owner_id", UUID.class), rs.getString("owner_kind"),
                rs.getBoolean("owner_deleted"), rs.getBoolean("owner_suspended")), botId);
        if (bots.isEmpty()) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }
        BotAvailability bot = bots.getFirst();
        if (!BotCatalog.KIND_EXTERNAL.equals(bot.kind()) || bot.deleted() || !bot.enabled()
                || bot.ownerId() == null || !"HUMAN".equals(bot.ownerKind())
                || bot.ownerDeleted() || bot.ownerSuspended()) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }

        List<SourceEligibility> sources = jdbc.query("""
                SELECT m.conversation_id, m.sender_id, m.type, m.encryption, m.peer_suppressed,
                       m.deleted_at IS NOT NULL AS deleted,
                       (m.expires_at IS NOT NULL AND m.expires_at <= now()) AS expired,
                       m.change_version, u.account_kind AS sender_kind,
                       u.deleted_at IS NOT NULL AS sender_deleted, m.content
                FROM messages m
                JOIN users u ON u.id = m.sender_id
                WHERE m.id = ?
                FOR SHARE OF m
                """, (rs, rowNum) -> new SourceEligibility(
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("sender_id", UUID.class),
                rs.getString("type"), rs.getString("encryption"), rs.getBoolean("peer_suppressed"),
                rs.getBoolean("deleted"), rs.getBoolean("expired"), rs.getLong("change_version"),
                rs.getString("sender_kind"), rs.getBoolean("sender_deleted"),
                rs.getString("content")), sourceMessageId);
        if (sources.isEmpty()) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }
        SourceEligibility source = sources.getFirst();
        if (!conversationId.equals(source.conversationId())
                || !sourceSenderId.equals(source.senderId())
                || !"TEXT".equals(source.type()) || source.content() == null
                || source.encryption() != null || source.peerSuppressed()
                || source.deleted() || source.expired()
                || source.changeVersion() != sourceRevision
                || !"HUMAN".equals(source.senderKind()) || source.senderDeleted()) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }

        List<ConversationState> conversations = jdbc.query("""
                SELECT type, direct_key, e2ee_enabled FROM conversations WHERE id = ?
                """, (rs, rowNum) -> new ConversationState(
                rs.getString("type"), rs.getString("direct_key"), rs.getBoolean("e2ee_enabled")),
                conversationId);
        if (conversations.isEmpty() || conversations.getFirst().e2eeEnabled()) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }
        ConversationState conversation = conversations.getFirst();
        if ("DIRECT".equals(conversation.type())
                && directBlockedEitherDirection(conversation.directKey())) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }

        List<UUID> installations = jdbc.query("""
                SELECT installation_epoch FROM conversation_bots
                WHERE conversation_id = ? AND bot_id = ?
                """, (rs, rowNum) -> rs.getObject("installation_epoch", UUID.class),
                conversationId, botId);
        if (installations.isEmpty()
                || !installations.getFirst().equals(installationEpoch)) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }

        List<UUID> memberships = jdbc.query("""
                SELECT membership_epoch FROM conversation_members
                WHERE conversation_id = ? AND user_id = ?
                """, (rs, rowNum) -> rs.getObject("membership_epoch", UUID.class),
                conversationId, sourceSenderId);
        if (memberships.isEmpty()
                || !memberships.getFirst().equals(requesterMembershipEpoch)) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }

        Integer pending = jdbc.queryForObject("""
                SELECT count(*) FROM bot_updates
                WHERE bot_id = ? AND state IN ('READY', 'CLAIMED') AND expires_at > now()
                """, Integer.class, botId);
        if (pending != null && pending >= BotSourceAdmission.MAX_QUEUE_PER_BOT) {
            return new EnqueueResult(EnqueueStatus.QUEUE_FULL, 0);
        }

        List<Long> nextIds = jdbc.query("""
                UPDATE bots SET next_update_id = next_update_id + 1
                WHERE id = ?
                RETURNING next_update_id
                """, (rs, rowNum) -> rs.getLong(1), botId);
        if (nextIds.isEmpty()) {
            return new EnqueueResult(EnqueueStatus.NOT_ELIGIBLE, 0);
        }
        long updateId = nextIds.getFirst();
        OffsetDateTime sourceExpiry = sourceExpiresAt == null
                ? null : OffsetDateTime.ofInstant(sourceExpiresAt, ZoneOffset.UTC);
        List<Long> inserted = jdbc.query("""
                INSERT INTO bot_updates
                    (bot_id, update_id, source_message_id, conversation_id, source_sender_id,
                     source_revision, installation_epoch, requester_membership_epoch,
                     state, attempts, next_attempt_at, claim_generation, created_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'READY', 0, now(), 0, now(),
                        LEAST(COALESCE(CAST(? AS timestamptz), now() + interval '24 hours'),
                              now() + interval '24 hours'))
                ON CONFLICT (bot_id, source_message_id) DO NOTHING
                RETURNING update_id
                """, (rs, rowNum) -> rs.getLong(1), botId, updateId, sourceMessageId,
                conversationId, sourceSenderId, sourceRevision, installationEpoch,
                requesterMembershipEpoch, sourceExpiry);
        if (inserted.isEmpty()) {
            List<Long> duplicate = jdbc.query("""
                    SELECT update_id FROM bot_updates
                    WHERE bot_id = ? AND source_message_id = ?
                    """, (rs, rowNum) -> rs.getLong(1), botId, sourceMessageId);
            return new EnqueueResult(EnqueueStatus.DUPLICATE,
                    duplicate.isEmpty() ? 0 : duplicate.getFirst());
        }
        return new EnqueueResult(EnqueueStatus.ENQUEUED, updateId);
    }

    /** Claims the oldest due READY update for one bot (no skipping younger rows). */
    @Transactional
    public Optional<ClaimedUpdate> claimNext(UUID botId, UUID leaseId, Instant leaseUntil) {
        if (botId == null || leaseId == null || leaseUntil == null) {
            return Optional.empty();
        }
        jdbc.query("SELECT id FROM bots WHERE id = ? FOR NO KEY UPDATE", rs -> {
        }, botId);
        List<ClaimedUpdate> candidates = jdbc.query("""
                SELECT update_id, source_message_id, conversation_id, source_sender_id,
                       source_revision, installation_epoch, requester_membership_epoch,
                       attempts, claim_generation, expires_at
                FROM bot_updates
                WHERE bot_id = ? AND state = 'READY' AND expires_at > now()
                  AND next_attempt_at <= now()
                ORDER BY update_id
                LIMIT 1
                FOR UPDATE
                """, (rs, rowNum) -> new ClaimedUpdate(
                botId,
                rs.getLong("update_id"),
                rs.getObject("source_message_id", UUID.class),
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("source_sender_id", UUID.class),
                rs.getLong("source_revision"),
                rs.getObject("installation_epoch", UUID.class),
                rs.getObject("requester_membership_epoch", UUID.class),
                rs.getInt("attempts"),
                null, null,
                rs.getLong("claim_generation"),
                instant(rs, "expires_at")), botId);
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        ClaimedUpdate candidate = candidates.getFirst();
        long nextGeneration = candidate.claimGeneration() + 1;
        int nextAttempts = candidate.attempts() + 1;
        List<Long> updated = jdbc.query("""
                UPDATE bot_updates
                SET state = 'CLAIMED', lease_id = ?, lease_until = ?, attempts = ?,
                    claim_generation = ?
                WHERE bot_id = ? AND update_id = ? AND state = 'READY'
                RETURNING update_id
                """, (rs, rowNum) -> rs.getLong(1), leaseId,
                OffsetDateTime.ofInstant(leaseUntil, ZoneOffset.UTC), nextAttempts,
                nextGeneration, botId, candidate.updateId());
        if (updated.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ClaimedUpdate(candidate.botId(), candidate.updateId(),
                candidate.sourceMessageId(), candidate.conversationId(),
                candidate.sourceSenderId(), candidate.sourceRevision(),
                candidate.installationEpoch(), candidate.requesterMembershipEpoch(),
                nextAttempts, leaseId, leaseUntil, nextGeneration, candidate.expiresAt()));
    }

    /**
     * Ordered webhook head claim: reserves only the bot row (SKIP LOCKED) and
     * the oldest live pending row. A younger READY row is never published while
     * an older READY row is in backoff or an older CLAIMED row still holds an
     * active lease. An expired CLAIMED lease is reclaimed with a new lease UUID
     * and incremented claim generation; a still-running old worker can no
     * longer ACK or retry because every fence predicate fails.
     */
    @Transactional
    public Optional<ClaimedWebhook> claimOldestWebhook(UUID botId, long expectedUpdateId,
                                                       UUID leaseId, int leaseSeconds) {
        if (botId == null || leaseId == null || leaseSeconds < 1) {
            return Optional.empty();
        }
        List<WebhookEligibility> bots = jdbc.query("""
                SELECT b.credential_generation, b.delivery_generation, d.webhook_url
                FROM bots b
                JOIN users o ON o.id = b.owner_id
                JOIN bot_dispatch_config d ON d.bot_id = b.id
                WHERE b.id = ? AND b.kind = 'EXTERNAL' AND b.deleted_at IS NULL
                  AND b.enabled AND b.token_hash IS NOT NULL
                  AND o.account_kind = 'HUMAN' AND o.deleted_at IS NULL
                  AND o.suspended_at IS NULL
                  AND d.mode = 'WEBHOOK' AND d.webhook_url IS NOT NULL
                  AND char_length(d.webhook_url) > 0
                  AND d.webhook_secret_ciphertext IS NOT NULL
                  AND d.webhook_secret_nonce IS NOT NULL
                  AND d.webhook_key_version IS NOT NULL
                FOR NO KEY UPDATE OF b SKIP LOCKED
                """, (rs, rowNum) -> new WebhookEligibility(
                rs.getLong("credential_generation"),
                rs.getLong("delivery_generation"),
                rs.getString("webhook_url")), botId);
        if (bots.isEmpty()) {
            return Optional.empty();
        }
        WebhookEligibility eligible = bots.getFirst();
        List<Head> heads = jdbc.query("""
                SELECT update_id, state,
                       (next_attempt_at <= now()) AS ready_due,
                       (lease_until IS NOT NULL AND lease_until <= now()) AS lease_expired
                FROM bot_updates
                WHERE bot_id = ? AND state IN ('READY', 'CLAIMED') AND expires_at > now()
                ORDER BY update_id
                LIMIT 1
                FOR UPDATE
                """, (rs, rowNum) -> new Head(
                rs.getLong("update_id"), rs.getString("state"),
                rs.getBoolean("ready_due"), rs.getBoolean("lease_expired")), botId);
        if (heads.isEmpty()) {
            return Optional.empty();
        }
        Head head = heads.getFirst();
        if (head.updateId() != expectedUpdateId) {
            return Optional.empty();
        }
        if ("READY".equals(head.state()) && !head.readyDue()) {
            return Optional.empty();
        }
        if ("CLAIMED".equals(head.state()) && !head.leaseExpired()) {
            return Optional.empty();
        }
        List<ClaimRow> claimed = jdbc.query("""
                UPDATE bot_updates
                SET state = 'CLAIMED', lease_id = ?,
                    lease_until = now() + CAST(? AS integer) * INTERVAL '1 second',
                    attempts = attempts + 1, claim_generation = claim_generation + 1
                WHERE bot_id = ? AND update_id = ?
                  AND expires_at > now()
                  AND ((state = 'READY' AND next_attempt_at <= now())
                       OR (state = 'CLAIMED' AND lease_until IS NOT NULL
                           AND lease_until <= now()))
                RETURNING attempts, claim_generation, lease_until, expires_at
                """, (rs, rowNum) -> new ClaimRow(
                rs.getInt("attempts"), rs.getLong("claim_generation"),
                instant(rs, "lease_until"), instant(rs, "expires_at")),
                leaseId, leaseSeconds, botId, head.updateId());
        if (claimed.isEmpty()) {
            return Optional.empty();
        }
        ClaimRow row = claimed.getFirst();
        return Optional.of(new ClaimedWebhook(botId, head.updateId(), leaseId,
                row.claimGeneration(), row.attempts(), eligible.credentialGeneration(),
                eligible.deliveryGeneration(), eligible.url(), row.leaseUntil(),
                row.expiresAt()));
    }

    /** Fenced drop of the currently claimed update; stale lease/generation is a no-op. */
    @Transactional
    public int dropClaimed(UUID botId, long updateId, UUID leaseId, long claimGeneration,
                           long deliveryGeneration, String reason) {
        if (botId == null || leaseId == null) {
            return 0;
        }
        return jdbc.update("""
                UPDATE bot_updates u
                SET state = 'DROPPED', drop_reason = ?, lease_id = NULL, lease_until = NULL
                FROM bots b
                WHERE u.bot_id = b.id AND u.bot_id = ? AND u.update_id = ?
                  AND u.state = 'CLAIMED' AND u.lease_id = ? AND u.claim_generation = ?
                  AND b.delivery_generation = ?
                """, boundedReason(reason), botId, updateId, leaseId, claimGeneration,
                deliveryGeneration);
    }

    /** Fenced ACK: only the current lease/claim and delivery generation can ACK. */
    @Transactional
    public int ack(UUID botId, long updateId, UUID leaseId, long claimGeneration,
                   long deliveryGeneration) {
        return jdbc.update("""
                UPDATE bot_updates u
                SET state = 'ACKED', lease_id = NULL, lease_until = NULL
                FROM bots b
                WHERE u.bot_id = b.id AND u.bot_id = ? AND u.update_id = ?
                  AND u.state = 'CLAIMED' AND u.lease_id = ? AND u.claim_generation = ?
                  AND b.delivery_generation = ?
                """, botId, updateId, leaseId, claimGeneration, deliveryGeneration);
    }

    /** Fenced retry: returns the update to READY with its next attempt time. */
    @Transactional
    public int retry(UUID botId, long updateId, UUID leaseId, long claimGeneration,
                     long deliveryGeneration, Instant nextAttemptAt) {
        if (nextAttemptAt == null) {
            return 0;
        }
        return jdbc.update("""
                UPDATE bot_updates u
                SET state = 'READY', lease_id = NULL, lease_until = NULL, next_attempt_at = ?
                FROM bots b
                WHERE u.bot_id = b.id AND u.bot_id = ? AND u.update_id = ?
                  AND u.state = 'CLAIMED' AND u.lease_id = ? AND u.claim_generation = ?
                  AND b.delivery_generation = ?
                """, OffsetDateTime.ofInstant(nextAttemptAt, ZoneOffset.UTC),
                botId, updateId, leaseId, claimGeneration, deliveryGeneration);
    }

    /** Resets unacknowledged CLAIMED rows to READY after a generation/config change. */
    @Transactional
    public int resetUnackedClaims(UUID botId) {
        return jdbc.update("""
                UPDATE bot_updates
                SET state = 'READY', lease_id = NULL, lease_until = NULL
                WHERE bot_id = ? AND state = 'CLAIMED'
                """, botId);
    }

    /**
     * Clears retry backoff on READY updates after a webhook URL/secret change
     * so a repaired endpoint is retried on the next worker tick instead of
     * waiting up to 300 seconds in the previous endpoint's backoff window.
     */
    @Transactional
    public int resetBackoff(UUID botId) {
        return jdbc.update("""
                UPDATE bot_updates
                SET next_attempt_at = now()
                WHERE bot_id = ? AND state = 'READY' AND next_attempt_at > now()
                """, botId);
    }

    /** Drops one READY update that is no longer eligible (e.g. deleted source or disabled chat). */
    @Transactional
    public int dropReady(UUID botId, long updateId, String reason) {
        return jdbc.update("""
                UPDATE bot_updates
                SET state = 'DROPPED', drop_reason = ?, lease_id = NULL, lease_until = NULL
                WHERE bot_id = ? AND update_id = ? AND state = 'READY'
                """, boundedReason(reason), botId, updateId);
    }

    /** Drops one non-terminal update (terminal ACKED rows stay until TTL). */
    @Transactional
    public int drop(UUID botId, long updateId, String reason) {
        return jdbc.update("""
                UPDATE bot_updates
                SET state = 'DROPPED', drop_reason = ?, lease_id = NULL, lease_until = NULL
                WHERE bot_id = ? AND update_id = ? AND state IN ('READY', 'CLAIMED')
                """, boundedReason(reason), botId, updateId);
    }

    /** Drops all pending updates for a bot (explicit dropPendingUpdates flag). */
    @Transactional
    public int dropPending(UUID botId, String reason) {
        return jdbc.update("""
                UPDATE bot_updates
                SET state = 'DROPPED', drop_reason = ?, lease_id = NULL, lease_until = NULL
                WHERE bot_id = ? AND state IN ('READY', 'CLAIMED')
                """, boundedReason(reason), botId);
    }

    /** Bounded TTL cleanup: deletes at most 200 expired rows per tick. */
    @Transactional
    public int cleanupExpired(int limit) {
        int bounded = Math.max(1, Math.min(limit, CLEANUP_LIMIT_MAX));
        return jdbc.update("""
                DELETE FROM bot_updates
                WHERE (bot_id, update_id) IN (
                    SELECT bot_id, update_id FROM bot_updates
                    WHERE expires_at <= now()
                    ORDER BY expires_at
                    LIMIT ?
                )
                """, bounded);
    }

    public Optional<UpdateRow> find(UUID botId, long updateId) {
        List<UpdateRow> rows = jdbc.query("""
                SELECT bot_id, update_id, source_message_id, conversation_id, source_sender_id,
                       source_revision, installation_epoch, requester_membership_epoch, state,
                       attempts, lease_id, lease_until, claim_generation, drop_reason,
                       created_at, expires_at
                FROM bot_updates
                WHERE bot_id = ? AND update_id = ?
                """, (rs, rowNum) -> new UpdateRow(
                rs.getObject("bot_id", UUID.class),
                rs.getLong("update_id"),
                rs.getObject("source_message_id", UUID.class),
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("source_sender_id", UUID.class),
                rs.getLong("source_revision"),
                rs.getObject("installation_epoch", UUID.class),
                rs.getObject("requester_membership_epoch", UUID.class),
                rs.getString("state"),
                rs.getInt("attempts"),
                rs.getObject("lease_id", UUID.class),
                instant(rs, "lease_until"),
                rs.getLong("claim_generation"),
                rs.getString("drop_reason"),
                instant(rs, "created_at"),
                instant(rs, "expires_at")), botId, updateId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    private boolean directBlockedEitherDirection(String directKey) {
        if (directKey == null) {
            return false;
        }
        String[] parts = directKey.split(":", -1);
        if (parts.length != 2) {
            return false;
        }
        UUID first;
        UUID second;
        try {
            first = UUID.fromString(parts[0]);
            second = UUID.fromString(parts[1]);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        Integer blocked = jdbc.queryForObject("""
                SELECT count(*) FROM user_blocks
                WHERE (blocker_id = ? AND blocked_id = ?)
                   OR (blocker_id = ? AND blocked_id = ?)
                """, Integer.class, first, second, second, first);
        return blocked != null && blocked > 0;
    }

    private static String boundedReason(String reason) {
        if (reason == null || reason.isBlank()) {
            return "dropped";
        }
        return reason.length() <= 64 ? reason : reason.substring(0, 64);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
