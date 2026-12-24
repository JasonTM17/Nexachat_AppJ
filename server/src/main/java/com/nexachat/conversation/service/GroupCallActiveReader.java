package com.nexachat.conversation.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.sql.Array;
import java.sql.Connection;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
/**
 * Batched reader for live group-call snapshots on the inbox query path.
 * Uses the exact same liveness and either-direction block rules as
 * {@link GroupCallController#active}.
 */
@Component
public class GroupCallActiveReader {

    public record Snapshot(int participants, boolean video) {
    }

    private final JdbcTemplate db;

    public GroupCallActiveReader(JdbcTemplate db) {
        this.db = db;
    }

    public Map<UUID, Snapshot> findActiveCalls(UUID viewerId, Collection<UUID> groupConversationIds) {
        if (viewerId == null || groupConversationIds == null || groupConversationIds.isEmpty()) {
            return Map.of();
        }
        UUID[] ids = groupConversationIds.toArray(UUID[]::new);
        Map<UUID, Snapshot> out = new HashMap<>();
        db.query(
                con -> {
                    Array pgArray = createUuidArray(con, ids);
                    var ps = con.prepareStatement("""
                            SELECT s.conversation_id, count(*), COALESCE(bool_or(s.video), false)
                            FROM group_call_sessions s
                            JOIN users u ON u.id = s.user_id
                            WHERE s.conversation_id = ANY(?)
                              AND s.expires_at > now()
                              AND u.deleted_at IS NULL AND u.suspended_at IS NULL
                              AND NOT EXISTS (
                                  SELECT 1 FROM user_blocks b
                                  WHERE (b.blocker_id = ? AND b.blocked_id = s.user_id)
                                     OR (b.blocker_id = s.user_id AND b.blocked_id = ?)
                              )
                            GROUP BY s.conversation_id
                            """);
                    ps.setArray(1, pgArray);
                    ps.setObject(2, viewerId);
                    ps.setObject(3, viewerId);
                    return ps;
                },
                rs -> {
                    UUID convId = rs.getObject(1, UUID.class);
                    int participants = rs.getInt(2);
                    boolean video = rs.getBoolean(3);
                    if (participants > 0) {
                        out.put(convId, new Snapshot(participants, video));
                    }
                });
        return out;
    }

    private static Array createUuidArray(Connection con, UUID[] ids) throws java.sql.SQLException {
        return con.createArrayOf("uuid", ids);
    }
}
