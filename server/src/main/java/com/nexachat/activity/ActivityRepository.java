package com.nexachat.activity;

import com.nexachat.activity.ActivityModels.ActivityItem;
import com.nexachat.activity.ActivityModels.ActivityKind;
import com.nexachat.activity.ActivityModels.CursorPosition;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Repository
public class ActivityRepository {

    private static final String VISIBLE_ACTOR_PREDICATE = """
            AND actor.deleted_at IS NULL
            AND actor.suspended_at IS NULL
            AND NOT EXISTS (
                SELECT 1 FROM user_blocks b
                WHERE (b.blocker_id = :recipientId AND b.blocked_id = n.actor_id)
                   OR (b.blocker_id = n.actor_id AND b.blocked_id = :recipientId)
            )
            """;

    private final ObjectProvider<NamedParameterJdbcTemplate> namedProvider;

    public ActivityRepository(ObjectProvider<NamedParameterJdbcTemplate> namedProvider) {
        this.namedProvider = namedProvider;
    }

    private NamedParameterJdbcTemplate named() {
        return namedProvider.getObject();
    }

    public void insert(UUID id,
                       UUID recipientId,
                       UUID actorId,
                       ActivityKind kind,
                       UUID targetId,
                       UUID secondaryId,
                       String snippet,
                       Instant createdAt) {
        named().update("""
                        INSERT INTO activity_notifications
                            (id, recipient_id, actor_id, kind, target_id, secondary_id, snippet, created_at)
                        VALUES (:id, :recipientId, :actorId, :kind, :targetId, :secondaryId, :snippet, :createdAt)
                        """,
                new MapSqlParameterSource("id", id)
                        .addValue("recipientId", recipientId)
                        .addValue("actorId", actorId)
                        .addValue("kind", kind.name())
                        .addValue("targetId", targetId)
                        .addValue("secondaryId", secondaryId)
                        .addValue("snippet", snippet)
                        .addValue("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC)));
    }

    public List<ActivityItem> listPage(UUID recipientId, CursorPosition cursor, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT n.id, n.kind, n.actor_id, actor.display_name, actor.avatar_url,
                       n.target_id, n.secondary_id, n.snippet, n.read_at, n.created_at
                FROM activity_notifications n
                JOIN users actor ON actor.id = n.actor_id
                WHERE n.recipient_id = :recipientId
                """).append(VISIBLE_ACTOR_PREDICATE);
        MapSqlParameterSource params = new MapSqlParameterSource("recipientId", recipientId)
                .addValue("limit", limit);
        if (cursor != null) {
            sql.append("  AND (n.created_at, n.id) < (:cursorCreatedAt, :cursorId)\n");
            params.addValue("cursorCreatedAt", OffsetDateTime.ofInstant(cursor.createdAt(), ZoneOffset.UTC))
                    .addValue("cursorId", cursor.id());
        }
        sql.append("ORDER BY n.created_at DESC, n.id DESC LIMIT :limit");
        return named().query(sql.toString(), params, rowMapper());
    }

    public long unreadCount(UUID recipientId) {
        Long count = named().queryForObject("""
                        SELECT count(*)
                        FROM activity_notifications n
                        JOIN users actor ON actor.id = n.actor_id
                        WHERE n.recipient_id = :recipientId
                          AND n.read_at IS NULL
                        """ + VISIBLE_ACTOR_PREDICATE,
                new MapSqlParameterSource("recipientId", recipientId),
                Long.class);
        return count == null ? 0L : count;
    }

    public void removeFriendRequest(UUID recipientId, UUID senderId) {
        named().update("""
                        DELETE FROM activity_notifications
                        WHERE recipient_id = :recipientId AND actor_id = :senderId AND kind = 'FRIEND_REQUEST'
                        """,
                new MapSqlParameterSource("recipientId", recipientId).addValue("senderId", senderId));
    }

    public void removeUserFollow(UUID recipientId, UUID actorId) {
        named().update("""
                        DELETE FROM activity_notifications
                        WHERE recipient_id = :recipientId AND actor_id = :actorId AND kind = 'USER_FOLLOWED'
                        """,
                new MapSqlParameterSource("recipientId", recipientId).addValue("actorId", actorId));
    }

    public int markAllRead(UUID recipientId, Instant now) {
        return named().update("""
                        UPDATE activity_notifications
                        SET read_at = :now
                        WHERE recipient_id = :recipientId AND read_at IS NULL
                        """,
                new MapSqlParameterSource("recipientId", recipientId)
                        .addValue("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC)));
    }

    public int markReadIds(UUID recipientId, List<UUID> ids, Instant now) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        return named().update("""
                        UPDATE activity_notifications
                        SET read_at = :now
                        WHERE recipient_id = :recipientId
                          AND id IN (:ids)
                          AND read_at IS NULL
                        """,
                new MapSqlParameterSource("recipientId", recipientId)
                        .addValue("ids", ids)
                        .addValue("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC)));
    }

    private static RowMapper<ActivityItem> rowMapper() {
        return (rs, rowNum) -> {
            OffsetDateTime created = rs.getObject("created_at", OffsetDateTime.class);
            OffsetDateTime readAt = rs.getObject("read_at", OffsetDateTime.class);
            return new ActivityItem(
                    rs.getObject("id", UUID.class),
                    ActivityKind.valueOf(rs.getString("kind")),
                    rs.getObject("actor_id", UUID.class),
                    rs.getString("display_name"),
                    rs.getString("avatar_url"),
                    rs.getObject("target_id", UUID.class),
                    rs.getObject("secondary_id", UUID.class),
                    rs.getString("snippet"),
                    readAt != null,
                    created == null ? null : created.toInstant());
        };
    }
}
