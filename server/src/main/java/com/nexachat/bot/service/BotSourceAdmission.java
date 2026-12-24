package com.nexachat.bot.service;


import com.nexachat.bot.support.BotCatalog;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Bounded parent capture, canonical sorted locks and fresh current-source
 * capability admission for external bot dispatch and replies.
 *
 * <p>Lock order (API contract): sorted user parents (readers FOR SHARE) -&gt;
 * sender/client advisory (send only) -&gt; sorted bot rows -&gt; conversation.
 * Installed bot rows are captured before locks; after the conversation lock
 * the current installed set and installation epochs are compared and any
 * change aborts the admission without ever locking a newly discovered bot.
 * Reply/materializer guards run under current locks instead of trusting a
 * stored snapshot: current token generation/owner, bot availability, source
 * revision/plain eligibility/recall/expiry, original membership epoch,
 * installation epoch, DIRECT blocks and E2EE off.</p>
 */
@Component
public class BotSourceAdmission {

    public static final int MAX_INSTALLED_BOTS = 32;
    public static final int MAX_QUEUE_PER_BOT = 10_000;

    /** Internal signal: the installed set changed between capture and C lock. */
    public static final class AdmissionSetChangedException extends RuntimeException {
        public AdmissionSetChangedException() {
            super("Installed bot set changed between bounded capture and conversation lock");
        }
    }

    public record InstalledBotState(UUID botId, String kind, String username, String displayName,
                                    String description, UUID ownerId, boolean enabled,
                                    boolean deleted, boolean ownerActive, String ownerKind,
                                    UUID installationEpoch, long metadataVersion) {
        public boolean builtin() {
            return BotCatalog.KIND_BUILTIN.equals(kind);
        }

        public boolean dispatchableExternal() {
            return BotCatalog.KIND_EXTERNAL.equals(kind) && !deleted && enabled
                    && ownerId != null && ownerActive && "HUMAN".equals(ownerKind);
        }
    }

    public record SourceCapture(UUID conversationId, String conversationType, String directKey,
                                boolean e2eeEnabled, UUID senderId,
                                List<UUID> parentUserIds, List<UUID> externalBotIds,
                                List<InstalledBotState> installed) {
        public SourceCapture {
            parentUserIds = List.copyOf(parentUserIds);
            externalBotIds = List.copyOf(externalBotIds);
            installed = List.copyOf(installed);
        }

        public InstalledBotState installedBot(UUID botId) {
            if (botId == null) {
                return null;
            }
            return installed.stream().filter(bot -> botId.equals(bot.botId())).findFirst().orElse(null);
        }
    }

    /** Bounded non-locking pre-read used to size parent locks before reply admission. */
    public record ReplyCapture(UUID botId, long updateId, UUID conversationId,
                               UUID sourceMessageId, UUID sourceSenderId,
                               String conversationType, String directKey,
                               List<UUID> parentUserIds) {
        public ReplyCapture {
            parentUserIds = List.copyOf(parentUserIds);
        }
    }

    /** Fresh locked capability valid for one external reply. */
    public record ReplyCapability(UUID botId, UUID ownerId, String botUsername,
                                  String botDisplayName, UUID sourceMessageId,
                                  UUID conversationId, UUID sourceSenderId,
                                  String sourceSenderDisplayName, String sourceText,
                                  String conversationType, Instant sourceCreatedAt,
                                  Instant updateExpiresAt, UUID installationEpoch,
                                  UUID requesterMembershipEpoch, long sourceRevision) {
    }

    private record ConversationRow(String type, String directKey, boolean e2eeEnabled) {
    }

    private record UpdateRef(UUID conversationId, UUID sourceMessageId, UUID sourceSenderId,
                             String conversationType, String directKey) {
    }

    private record BotAuth(String kind, String username, String displayName, UUID ownerId,
                           boolean enabled, boolean deleted, long credentialGeneration,
                           boolean tokenActive, String ownerKind, boolean ownerDeleted,
                           boolean ownerSuspended) {
    }

    private record UpdateRow(UUID sourceMessageId, UUID conversationId, UUID sourceSenderId,
                             long sourceRevision, UUID installationEpoch,
                             UUID requesterMembershipEpoch, String state, boolean live,
                             Instant expiresAt) {
    }

    private record SourceRow(UUID conversationId, UUID senderId, String type, String content,
                             String encryption, boolean peerSuppressed, boolean deleted,
                             boolean expired, long changeVersion, Instant createdAt,
                             String senderDisplayName, String senderKind, boolean senderDeleted) {
    }

    private final JdbcTemplate jdbc;

    public BotSourceAdmission(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Bounded non-locking source pre-read: conversation, DIRECT peer, installed
     * bots (max 32), bot users and bot owners. The returned parent list is
     * sorted so the caller acquires users -> advisory -> bots -> conversation.
     */
    public SourceCapture capture(UUID conversationId, UUID senderId) {
        List<ConversationRow> conversations = jdbc.query(
                "SELECT type, direct_key, e2ee_enabled FROM conversations WHERE id = ?",
                (rs, rowNum) -> new ConversationRow(
                        rs.getString("type"), rs.getString("direct_key"),
                        rs.getBoolean("e2ee_enabled")), conversationId);
        if (conversations.isEmpty()) {
            throw ApiException.of(ApiErrorCode.CONVERSATION_NOT_FOUND, "Conversation not found");
        }
        ConversationRow conversation = conversations.getFirst();
        List<InstalledBotState> installed = currentInstalled(conversationId);
        List<UUID> parents = new ArrayList<>();
        parents.add(senderId);
        UUID peer = directPeer(conversation.type(), conversation.directKey(), senderId);
        if (peer != null) {
            parents.add(peer);
        }
        List<UUID> externalBotIds = new ArrayList<>();
        for (InstalledBotState bot : installed) {
            parents.add(bot.botId());
            if (bot.ownerId() != null) {
                parents.add(bot.ownerId());
            }
            if (!bot.builtin()) {
                externalBotIds.add(bot.botId());
            }
        }
        return new SourceCapture(conversationId, conversation.type(), conversation.directKey(),
                conversation.e2eeEnabled(), senderId, sortedDistinct(parents),
                sortedDistinct(externalBotIds), installed);
    }

    /** Bounded current installed snapshot (bounded to the 32-install contract). */
    public List<InstalledBotState> currentInstalled(UUID conversationId) {
        List<InstalledBotState> rows = jdbc.query("""
                SELECT cb.bot_id, b.kind, b.username, u.display_name, b.description, b.owner_id,
                       b.enabled, b.deleted_at IS NOT NULL AS deleted,
                       (o.id IS NOT NULL AND o.account_kind = 'HUMAN' AND o.deleted_at IS NULL
                        AND o.suspended_at IS NULL) AS owner_active,
                       o.account_kind AS owner_kind, cb.installation_epoch, b.metadata_version
                FROM conversation_bots cb
                JOIN bots b ON b.id = cb.bot_id
                JOIN users u ON u.id = b.id
                LEFT JOIN users o ON o.id = b.owner_id
                WHERE cb.conversation_id = ?
                ORDER BY cb.bot_id
                LIMIT 33
                """, (rs, rowNum) -> new InstalledBotState(
                rs.getObject("bot_id", UUID.class),
                rs.getString("kind"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getString("description"),
                rs.getObject("owner_id", UUID.class),
                rs.getBoolean("enabled"),
                rs.getBoolean("deleted"),
                rs.getBoolean("owner_active"),
                rs.getString("owner_kind"),
                rs.getObject("installation_epoch", UUID.class),
                rs.getLong("metadata_version")), conversationId);
        if (rows.size() > MAX_INSTALLED_BOTS) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR,
                    "Installed bot set exceeds the bounded cap");
        }
        return List.copyOf(rows);
    }

    /**
     * Revalidates the installed set after the conversation lock. A new/removed
     * bot or changed installation epoch/availability is never repaired by
     * locking a newly discovered bot after C; callers roll back or fall back.
     */
    public void revalidateInstalledSet(SourceCapture capture) {
        List<InstalledBotState> current = currentInstalled(capture.conversationId());
        if (current.size() != capture.installed().size()) {
            throw new AdmissionSetChangedException();
        }
        for (int index = 0; index < current.size(); index++) {
            InstalledBotState left = current.get(index);
            InstalledBotState right = capture.installed().get(index);
            if (!left.botId().equals(right.botId())
                    || !Objects.equals(left.installationEpoch(), right.installationEpoch())
                    || left.enabled() != right.enabled()
                    || left.deleted() != right.deleted()
                    || left.ownerActive() != right.ownerActive()
                    || !Objects.equals(left.ownerId(), right.ownerId())) {
                throw new AdmissionSetChangedException();
            }
        }
    }

    /** Locks only external installed bot rows for the counter increment, sorted by UUID. */
    public void lockExternalBotsForUpdate(List<UUID> externalBotIds) {
        List<UUID> sorted = sortedDistinct(externalBotIds);
        if (sorted.isEmpty()) {
            return;
        }
        String placeholders = String.join(",", Collections.nCopies(sorted.size(), "?"));
        jdbc.query("SELECT id FROM bots WHERE id IN (" + placeholders + ")"
                + " ORDER BY id FOR NO KEY UPDATE", rs -> {
        }, sorted.toArray());
    }

    /** Locks a single bot row FOR SHARE for reply/materializer admission. */
    public void lockBotForShare(UUID botId) {
        jdbc.query("SELECT id FROM bots WHERE id = ? FOR SHARE", rs -> {
        }, botId);
    }

    public UUID currentMembershipEpoch(UUID conversationId, UUID userId) {
        List<UUID> rows = jdbc.query("""
                SELECT membership_epoch FROM conversation_members
                WHERE conversation_id = ? AND user_id = ?
                """, (rs, rowNum) -> rs.getObject("membership_epoch", UUID.class),
                conversationId, userId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /**
     * Bounded non-locking reply pre-read used to size parent locks: bot,
     * owner, original sender and DIRECT peer. Returns {@code null} when the
     * update row does not exist.
     */
    public ReplyCapture captureReplyParents(UUID botId, long updateId) {
        List<UpdateRef> updates = jdbc.query("""
                SELECT u.conversation_id, u.source_message_id, u.source_sender_id,
                       c.type, c.direct_key
                FROM bot_updates u
                JOIN conversations c ON c.id = u.conversation_id
                WHERE u.bot_id = ? AND u.update_id = ?
                """, (rs, rowNum) -> new UpdateRef(
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("source_message_id", UUID.class),
                rs.getObject("source_sender_id", UUID.class),
                rs.getString("type"), rs.getString("direct_key")), botId, updateId);
        if (updates.isEmpty()) {
            return null;
        }
        UpdateRef update = updates.getFirst();
        List<UUID> parents = new ArrayList<>();
        parents.add(botId);
        parents.add(update.sourceSenderId());
        List<UUID> owners = jdbc.query("SELECT owner_id FROM bots WHERE id = ?",
                (rs, rowNum) -> rs.getObject("owner_id", UUID.class), botId);
        if (!owners.isEmpty() && owners.getFirst() != null) {
            parents.add(owners.getFirst());
        }
        UUID peer = directPeer(update.conversationType(), update.directKey(), update.sourceSenderId());
        if (peer != null) {
            parents.add(peer);
        }
        return new ReplyCapture(botId, updateId, update.conversationId(),
                update.sourceMessageId(), update.sourceSenderId(), update.conversationType(),
                update.directKey(), sortedDistinct(parents));
    }

    /**
     * Fresh locked capability admission for {@code sendMessage} and public
     * publication. Callers hold sorted user parents FOR SHARE, the bot row and
     * the conversation write lock (reply) or shared conversation/install
     * locks (materializer). Throws the public typed bot error for any stale
     * state; guards always run before dedup replay.
     */
    public ReplyCapability validateReplyCapability(UUID botId, Long expectedCredentialGeneration,
                                                   long updateId, UUID chatId,
                                                   UUID replyToMessageId) {
        List<BotAuth> bots = jdbc.query("""
                SELECT b.kind, b.username, u.display_name, b.owner_id, b.enabled,
                       b.deleted_at IS NOT NULL AS deleted, b.credential_generation,
                       (b.token_hash IS NOT NULL) AS token_active,
                       o.account_kind AS owner_kind,
                       o.deleted_at IS NOT NULL AS owner_deleted,
                       o.suspended_at IS NOT NULL AS owner_suspended
                FROM bots b
                JOIN users u ON u.id = b.id
                LEFT JOIN users o ON o.id = b.owner_id
                WHERE b.id = ?
                """, (rs, rowNum) -> new BotAuth(
                rs.getString("kind"),
                rs.getString("username"),
                rs.getString("display_name"),
                rs.getObject("owner_id", UUID.class),
                rs.getBoolean("enabled"),
                rs.getBoolean("deleted"),
                rs.getLong("credential_generation"),
                rs.getBoolean("token_active"),
                rs.getString("owner_kind"),
                rs.getBoolean("owner_deleted"),
                rs.getBoolean("owner_suspended")), botId);
        if (bots.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE, "Bot is unavailable");
        }
        BotAuth bot = bots.getFirst();
        if (!BotCatalog.KIND_EXTERNAL.equals(bot.kind()) || bot.deleted() || !bot.enabled()
                || bot.ownerId() == null || !"HUMAN".equals(bot.ownerKind())
                || bot.ownerDeleted() || bot.ownerSuspended()) {
            throw ApiException.of(ApiErrorCode.BOT_UNAVAILABLE, "Bot is unavailable");
        }
        if (expectedCredentialGeneration != null
                && (!bot.tokenActive()
                || bot.credentialGeneration() != expectedCredentialGeneration)) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }

        List<UpdateRow> updates = jdbc.query("""
                SELECT source_message_id, conversation_id, source_sender_id, source_revision,
                       installation_epoch, requester_membership_epoch, state,
                       (expires_at > now()) AS live, expires_at
                FROM bot_updates
                WHERE bot_id = ? AND update_id = ?
                """, (rs, rowNum) -> new UpdateRow(
                rs.getObject("source_message_id", UUID.class),
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("source_sender_id", UUID.class),
                rs.getLong("source_revision"),
                rs.getObject("installation_epoch", UUID.class),
                rs.getObject("requester_membership_epoch", UUID.class),
                rs.getString("state"),
                rs.getBoolean("live"),
                instant(rs, "expires_at")), botId, updateId);
        if (updates.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_SOURCE_NOT_FOUND, "Bot update source not found");
        }
        UpdateRow update = updates.getFirst();
        if ("DROPPED".equals(update.state()) || !update.live()
                || !Set.of("READY", "CLAIMED", "ACKED").contains(update.state())) {
            throw ApiException.of(ApiErrorCode.BOT_SOURCE_NOT_FOUND, "Bot update source is no longer eligible");
        }
        if (chatId == null || !chatId.equals(update.conversationId())) {
            throw ApiException.of(ApiErrorCode.BOT_CHAT_UNAVAILABLE, "Chat is not available for this bot update");
        }
        if (replyToMessageId == null || !replyToMessageId.equals(update.sourceMessageId())) {
            throw ApiException.of(ApiErrorCode.BOT_SOURCE_NOT_FOUND, "Reply must reference the update source message");
        }

        List<SourceRow> sources = jdbc.query("""
                SELECT m.conversation_id, m.sender_id, m.type, m.content, m.encryption,
                       m.peer_suppressed, m.deleted_at IS NOT NULL AS deleted,
                       (m.expires_at IS NOT NULL AND m.expires_at <= now()) AS expired,
                       m.change_version, m.created_at,
                       u.display_name AS sender_display_name,
                       u.account_kind AS sender_kind,
                       u.deleted_at IS NOT NULL AS sender_deleted
                FROM messages m
                JOIN users u ON u.id = m.sender_id
                WHERE m.id = ?
                """, (rs, rowNum) -> new SourceRow(
                rs.getObject("conversation_id", UUID.class),
                rs.getObject("sender_id", UUID.class),
                rs.getString("type"),
                rs.getString("content"),
                rs.getString("encryption"),
                rs.getBoolean("peer_suppressed"),
                rs.getBoolean("deleted"),
                rs.getBoolean("expired"),
                rs.getLong("change_version"),
                instant(rs, "created_at"),
                rs.getString("sender_display_name"),
                rs.getString("sender_kind"),
                rs.getBoolean("sender_deleted")), update.sourceMessageId());
        if (sources.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_SOURCE_NOT_FOUND, "Bot update source not found");
        }
        SourceRow source = sources.getFirst();
        if (!update.conversationId().equals(source.conversationId())
                || !update.sourceSenderId().equals(source.senderId())
                || !"TEXT".equals(source.type()) || source.content() == null
                || source.encryption() != null || source.peerSuppressed()
                || source.deleted() || source.expired()
                || source.changeVersion() != update.sourceRevision()
                || !"HUMAN".equals(source.senderKind()) || source.senderDeleted()) {
            throw ApiException.of(ApiErrorCode.BOT_SOURCE_NOT_FOUND, "Bot update source changed or is ineligible");
        }

        List<ConversationRow> conversations = jdbc.query(
                "SELECT type, direct_key, e2ee_enabled FROM conversations WHERE id = ?",
                (rs, rowNum) -> new ConversationRow(
                        rs.getString("type"), rs.getString("direct_key"),
                        rs.getBoolean("e2ee_enabled")), update.conversationId());
        if (conversations.isEmpty()) {
            throw ApiException.of(ApiErrorCode.BOT_CHAT_UNAVAILABLE, "Chat is not available");
        }
        ConversationRow conversation = conversations.getFirst();
        if (conversation.e2eeEnabled()) {
            throw ApiException.of(ApiErrorCode.BOT_CHAT_UNAVAILABLE, "Chat is not available");
        }
        if ("DIRECT".equals(conversation.type()) && directBlockedEitherDirection(conversation.directKey())) {
            throw ApiException.of(ApiErrorCode.BOT_CHAT_UNAVAILABLE, "Chat is not available");
        }

        List<UUID> installations = jdbc.query("""
                SELECT installation_epoch FROM conversation_bots
                WHERE conversation_id = ? AND bot_id = ?
                """, (rs, rowNum) -> rs.getObject("installation_epoch", UUID.class),
                update.conversationId(), botId);
        if (installations.isEmpty()
                || !Objects.equals(installations.getFirst(), update.installationEpoch())) {
            throw ApiException.of(ApiErrorCode.BOT_CHAT_UNAVAILABLE, "Chat is not available for this bot installation");
        }

        List<UUID> memberships = jdbc.query("""
                SELECT membership_epoch FROM conversation_members
                WHERE conversation_id = ? AND user_id = ?
                """, (rs, rowNum) -> rs.getObject("membership_epoch", UUID.class),
                update.conversationId(), update.sourceSenderId());
        if (memberships.isEmpty()
                || !Objects.equals(memberships.getFirst(), update.requesterMembershipEpoch())) {
            throw ApiException.of(ApiErrorCode.BOT_SOURCE_NOT_FOUND, "Bot update requester membership is no longer current");
        }

        return new ReplyCapability(botId, bot.ownerId(), bot.username(), bot.displayName(),
                update.sourceMessageId(), update.conversationId(), update.sourceSenderId(),
                source.senderDisplayName(), source.content(), conversation.type(),
                source.createdAt(), update.expiresAt(), update.installationEpoch(),
                update.requesterMembershipEpoch(), update.sourceRevision());
    }

    private boolean directBlockedEitherDirection(String directKey) {
        UUID[] peers = directPeers(directKey);
        if (peers == null) {
            return false;
        }
        Integer blocked = jdbc.queryForObject("""
                SELECT count(*) FROM user_blocks
                WHERE (blocker_id = ? AND blocked_id = ?)
                   OR (blocker_id = ? AND blocked_id = ?)
                """, Integer.class, peers[0], peers[1], peers[1], peers[0]);
        return blocked != null && blocked > 0;
    }

    private static UUID directPeer(String type, String directKey, UUID senderId) {
        if (!"DIRECT".equals(type)) {
            return null;
        }
        UUID[] peers = directPeers(directKey);
        if (peers == null || senderId == null) {
            return null;
        }
        if (senderId.equals(peers[0])) {
            return peers[1];
        }
        return senderId.equals(peers[1]) ? peers[0] : null;
    }

    private static UUID[] directPeers(String directKey) {
        if (directKey == null) {
            return null;
        }
        String[] parts = directKey.split(":", -1);
        if (parts.length != 2) {
            return null;
        }
        try {
            return new UUID[]{UUID.fromString(parts[0]), UUID.fromString(parts[1])};
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static List<UUID> sortedDistinct(List<UUID> ids) {
        if (ids == null) {
            return List.of();
        }
        return ids.stream().filter(Objects::nonNull).distinct().sorted().toList();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
