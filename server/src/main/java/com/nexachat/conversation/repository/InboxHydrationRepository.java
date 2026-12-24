package com.nexachat.conversation.repository;


import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.dto.InboxLastMessageRow;
import com.nexachat.conversation.dto.InboxMemberHydration;
import com.nexachat.message.entity.Message;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Batched JDBC read model for the inbox page. Replaces the serial per-concern
 * reads (members, unread counts, blocks, direct-peer presence rows, labels,
 * AI opt-outs, last-message rows and encrypted ids) with two queries for the
 * whole page while preserving each projection's exact semantics:
 *
 * <ul>
 *   <li>members: same columns/order as {@code findInboxMemberViews} (u.id),</li>
 *   <li>unread count: same predicates as {@code countUnreadByConversation}
 *       (watermark + admission + suppress/expiry/deleted rules),</li>
 *   <li>blocks: either-direction block edge between the caller and each member
 *       (same set as {@code findRelatedIdsEitherDirection}),</li>
 *   <li>presence source: the direct peer's {@code show_presence}/{@code last_seen_at},</li>
 *   <li>labels: caller-owned label ids per conversation ordered by label id,</li>
 *   <li>AI opt-out: caller's own row in {@code conversation_ai_opt_outs},</li>
 *   <li>last messages: preview fields plus {@code encryption IS NOT NULL}.</li>
 * </ul>
 */
@Repository
public class InboxHydrationRepository {

    private final JdbcTemplate db;

    public InboxHydrationRepository(JdbcTemplate db) {
        this.db = db;
    }

    public List<InboxMemberHydration> findMemberHydration(UUID viewerId, Collection<UUID> conversationIds) {
        if (viewerId == null || conversationIds == null || conversationIds.isEmpty()) {
            return List.of();
        }
        UUID[] ids = conversationIds.toArray(UUID[]::new);
        return db.query(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    WITH unread AS (
                        SELECT cm.conversation_id, count(msg.id) AS unread_count
                        FROM conversation_members cm
                        JOIN messages msg ON msg.conversation_id = cm.conversation_id
                          AND msg.seq > cm.last_read_seq
                          AND msg.deleted_at IS NULL
                          AND (msg.expires_at IS NULL OR msg.expires_at > now())
                          AND (msg.peer_suppressed = false OR msg.sender_id = ?)
                          AND msg.created_at >= cm.joined_at
                        WHERE cm.user_id = ? AND cm.conversation_id = ANY(?)
                        GROUP BY cm.conversation_id
                    ),
                    labels AS (
                        SELECT a.conversation_id,
                               string_agg(a.label_id::text, ',' ORDER BY a.label_id) AS label_ids
                        FROM conversation_label_assignments a
                        WHERE a.user_id = ? AND a.conversation_id = ANY(?)
                        GROUP BY a.conversation_id
                    ),
                    optouts AS (
                        SELECT o.conversation_id
                        FROM conversation_ai_opt_outs o
                        WHERE o.user_id = ? AND o.conversation_id = ANY(?)
                    )
                    SELECT cm.conversation_id, c.type AS conversation_type,
                           u.id AS user_id,
                           COALESCE(NULLIF(btrim(contact_alias.alias_name), ''), u.display_name) AS display_name,
                           u.avatar_url, cm.role,
                           cm.last_read_seq, cm.last_delivered_seq, u.show_seen,
                           u.show_presence, u.last_seen_at,
                           EXISTS (SELECT 1 FROM user_blocks b
                                   WHERE (b.blocker_id = ? AND b.blocked_id = u.id)
                                      OR (b.blocker_id = u.id AND b.blocked_id = ?)) AS blocked,
                           COALESCE(unread.unread_count, 0) AS unread_count,
                           labels.label_ids,
                           (optouts.conversation_id IS NOT NULL) AS ai_opt_out
                    FROM conversation_members cm
                    JOIN users u ON u.id = cm.user_id
                    JOIN conversations c ON c.id = cm.conversation_id
                    LEFT JOIN contacts contact_alias
                      ON contact_alias.owner_id = ? AND contact_alias.contact_user_id = u.id
                    LEFT JOIN unread ON unread.conversation_id = cm.conversation_id
                    LEFT JOIN labels ON labels.conversation_id = cm.conversation_id
                    LEFT JOIN optouts ON optouts.conversation_id = cm.conversation_id
                    WHERE cm.conversation_id = ANY(?)
                    ORDER BY cm.conversation_id, u.id
                    """);
            Array idArray = connection.createArrayOf("uuid", ids);
            ps.setObject(1, viewerId);
            ps.setObject(2, viewerId);
            ps.setArray(3, idArray);
            ps.setObject(4, viewerId);
            ps.setArray(5, idArray);
            ps.setObject(6, viewerId);
            ps.setArray(7, idArray);
            ps.setObject(8, viewerId);
            ps.setObject(9, viewerId);
            // The alias join placeholder sits after the SELECT-list block
            // predicates and before the main WHERE array parameter.
            ps.setObject(10, viewerId);
            ps.setArray(11, idArray);
            return ps;
        }, InboxHydrationRepository::mapMember);
    }

    public List<InboxLastMessageRow> findLastMessages(Collection<UUID> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return List.of();
        }
        UUID[] ids = messageIds.toArray(UUID[]::new);
        return db.query(connection -> {
            PreparedStatement ps = connection.prepareStatement("""
                    SELECT m.id, m.conversation_id, m.seq, m.sender_id, m.type, m.content,
                           m.created_at, m.deleted_at, m.expires_at,
                           (m.encryption IS NOT NULL) AS encrypted
                    FROM messages m
                    WHERE m.id = ANY(?)
                    """);
            ps.setArray(1, connection.createArrayOf("uuid", ids));
            return ps;
        }, InboxHydrationRepository::mapLastMessage);
    }

    private static InboxMemberHydration mapMember(ResultSet rs, int rowNumber) throws SQLException {
        return new InboxMemberHydration(
                rs.getObject("conversation_id", UUID.class),
                Conversation.Type.valueOf(rs.getString("conversation_type")),
                rs.getObject("user_id", UUID.class),
                rs.getString("display_name"),
                rs.getString("avatar_url"),
                ConversationMember.Role.valueOf(rs.getString("role")),
                rs.getLong("last_read_seq"),
                rs.getLong("last_delivered_seq"),
                rs.getBoolean("show_seen"),
                rs.getBoolean("show_presence"),
                instant(rs, "last_seen_at"),
                rs.getBoolean("blocked"),
                rs.getLong("unread_count"),
                parseLabelIds(rs.getString("label_ids")),
                rs.getBoolean("ai_opt_out"));
    }

    private static InboxLastMessageRow mapLastMessage(ResultSet rs, int rowNumber) throws SQLException {
        return new InboxLastMessageRow(
                rs.getObject("id", UUID.class),
                rs.getObject("conversation_id", UUID.class),
                rs.getLong("seq"),
                rs.getObject("sender_id", UUID.class),
                Message.Type.valueOf(rs.getString("type")),
                rs.getString("content"),
                instant(rs, "created_at"),
                instant(rs, "deleted_at"),
                instant(rs, "expires_at"),
                rs.getBoolean("encrypted"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static List<UUID> parseLabelIds(String joined) {
        if (joined == null || joined.isEmpty()) {
            return List.of();
        }
        String[] parts = joined.split(",");
        List<UUID> ids = new ArrayList<>(parts.length);
        for (String part : parts) {
            ids.add(UUID.fromString(part));
        }
        return List.copyOf(ids);
    }
}
