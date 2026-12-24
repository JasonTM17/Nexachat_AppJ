package com.nexachat.activity.repository;

import com.nexachat.activity.dto.ActivityModels.ActivityItem;
import com.nexachat.activity.dto.ActivityModels.ActivityKind;
import com.nexachat.activity.dto.ActivityModels.CursorPosition;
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
            AND (
                (n.kind = 'POST_REACTION' AND EXISTS (
                    SELECT 1 FROM public_posts p
                    WHERE p.id = n.target_id AND p.deleted_at IS NULL AND p.hidden_at IS NULL))
                OR (n.kind = 'POST_COMMENT' AND EXISTS (
                    SELECT 1 FROM public_posts p
                    WHERE p.id = n.target_id AND p.deleted_at IS NULL AND p.hidden_at IS NULL)
                    AND EXISTS (
                    SELECT 1 FROM public_comments c
                    WHERE c.id = n.secondary_id AND c.post_id = n.target_id
                      AND c.deleted_at IS NULL AND c.hidden_at IS NULL))
                OR (n.kind = 'NOTE_REPLY' AND NOT n.superseded AND EXISTS (
                    SELECT 1 FROM account_notes note
                    WHERE note.id = n.secondary_id AND note.author_id = n.recipient_id
                      AND note.expires_at > now() AND note.hidden_at IS NULL))
                OR (n.kind = 'USER_FOLLOWED' AND EXISTS (
                    SELECT 1 FROM user_follows f
                    WHERE f.follower_id = n.actor_id AND f.followee_id = n.recipient_id))
                OR n.kind IN ('CONTACT_ADDED', 'FRIEND_REQUEST', 'FRIEND_ACCEPTED')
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

    /** Result of a coalescing write: the stable row id and whether it (re)notified. */
    public record Recorded(UUID id, boolean refreshed) {
    }

    /**
     * Upserts the single POST_REACTION row for (recipient, actor, target). The
     * snippet always follows the latest emoji, but created_at/read_at only move
     * outside the notification cooldown so toggling cannot spam pushes.
     */
    public Recorded upsertReaction(UUID id, UUID recipientId, UUID actorId, UUID targetId,
                                   String snippet, Instant createdAt, Instant cooldownBefore) {
        return named().query("""
                        INSERT INTO activity_notifications
                            (id, recipient_id, actor_id, kind, target_id, secondary_id, snippet, created_at)
                        VALUES (:id, :recipientId, :actorId, 'POST_REACTION', :targetId, NULL, :snippet, :createdAt)
                        ON CONFLICT (recipient_id, actor_id, target_id) WHERE kind = 'POST_REACTION' AND NOT superseded
                        DO UPDATE SET
                            snippet = EXCLUDED.snippet,
                            created_at = CASE WHEN activity_notifications.created_at <= :cooldownBefore
                                              THEN EXCLUDED.created_at
                                              ELSE activity_notifications.created_at END,
                            read_at = CASE WHEN activity_notifications.created_at <= :cooldownBefore
                                           THEN NULL ELSE activity_notifications.read_at END
                        RETURNING id, created_at
                        """,
                        new MapSqlParameterSource("id", id)
                                .addValue("recipientId", recipientId)
                                .addValue("actorId", actorId)
                                .addValue("targetId", targetId)
                                .addValue("snippet", snippet)
                                .addValue("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                                .addValue("cooldownBefore", OffsetDateTime.ofInstant(cooldownBefore, ZoneOffset.UTC)),
                        (rs, rowNum) -> recorded(rs, createdAt))
                .stream().findFirst().orElse(new Recorded(id, true));
    }

    /** Upserts the single USER_FOLLOWED row for (recipient, actor). */
    public Recorded upsertFollow(UUID id, UUID recipientId, UUID actorId,
                                 Instant createdAt, Instant cooldownBefore) {
        return named().query("""
                        INSERT INTO activity_notifications
                            (id, recipient_id, actor_id, kind, target_id, secondary_id, snippet, created_at)
                        VALUES (:id, :recipientId, :actorId, 'USER_FOLLOWED', :actorId, NULL, NULL, :createdAt)
                        ON CONFLICT (recipient_id, actor_id, target_id) WHERE kind = 'USER_FOLLOWED' AND NOT superseded
                        DO UPDATE SET
                            created_at = CASE WHEN activity_notifications.created_at <= :cooldownBefore
                                              THEN EXCLUDED.created_at
                                              ELSE activity_notifications.created_at END,
                            read_at = CASE WHEN activity_notifications.created_at <= :cooldownBefore
                                           THEN NULL ELSE activity_notifications.read_at END
                        RETURNING id, created_at
                        """,
                        new MapSqlParameterSource("id", id)
                                .addValue("recipientId", recipientId)
                                .addValue("actorId", actorId)
                                .addValue("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                                .addValue("cooldownBefore", OffsetDateTime.ofInstant(cooldownBefore, ZoneOffset.UTC)),
                        (rs, rowNum) -> recorded(rs, createdAt))
                .stream().findFirst().orElse(new Recorded(id, true));
    }

    /**
     * Upserts one NOTE_REPLY row per (recipient, actor, conversation, note).
     * {@code secondaryId} stores the note id so stale replies can be removed
     * when the note is deleted, hidden or expires.
     */
    public Recorded upsertNoteReply(UUID id, UUID recipientId, UUID actorId, UUID conversationId,
                                    UUID noteId, String snippet, Instant createdAt, Instant cooldownBefore) {
        return named().query("""
                        INSERT INTO activity_notifications
                            (id, recipient_id, actor_id, kind, target_id, secondary_id, snippet, created_at)
                        VALUES (:id, :recipientId, :actorId, 'NOTE_REPLY', :targetId, :noteId, :snippet, :createdAt)
                        ON CONFLICT (recipient_id, actor_id, target_id, secondary_id) WHERE kind = 'NOTE_REPLY' AND NOT superseded
                        DO UPDATE SET
                            snippet = EXCLUDED.snippet,
                            created_at = CASE WHEN activity_notifications.created_at <= :cooldownBefore
                                              THEN EXCLUDED.created_at
                                              ELSE activity_notifications.created_at END,
                            read_at = CASE WHEN activity_notifications.created_at <= :cooldownBefore
                                           THEN NULL ELSE activity_notifications.read_at END
                        RETURNING id, created_at
                        """,
                        new MapSqlParameterSource("id", id)
                                .addValue("recipientId", recipientId)
                                .addValue("actorId", actorId)
                                .addValue("targetId", conversationId)
                                .addValue("noteId", noteId)
                                .addValue("snippet", snippet)
                                .addValue("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC))
                                .addValue("cooldownBefore", OffsetDateTime.ofInstant(cooldownBefore, ZoneOffset.UTC)),
                        (rs, rowNum) -> recorded(rs, createdAt))
                .stream().findFirst().orElse(new Recorded(id, true));
    }

    private static Recorded recorded(java.sql.ResultSet rs, Instant createdAt) throws java.sql.SQLException {
        OffsetDateTime stored = rs.getObject("created_at", OffsetDateTime.class);
        return new Recorded(rs.getObject("id", UUID.class),
                stored == null || !stored.toInstant().isBefore(createdAt));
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

    /** Drops reaction/comment activity once its post is deleted or hidden. */
    public int removePostActivity(UUID postId) {
        return named().update("""
                        DELETE FROM activity_notifications
                        WHERE target_id = :postId AND kind IN ('POST_REACTION', 'POST_COMMENT')
                        """,
                new MapSqlParameterSource("postId", postId));
    }

    /** Drops the activity row of a deleted or hidden comment. */
    public int removeCommentActivity(UUID commentId) {
        return named().update("""
                        DELETE FROM activity_notifications
                        WHERE kind = 'POST_COMMENT' AND secondary_id = :commentId
                        """,
                new MapSqlParameterSource("commentId", commentId));
    }

    /** Drops the reaction activity when its actor removes the reaction. */
    public int removeReactionActivity(UUID recipientId, UUID actorId, UUID postId) {
        return named().update("""
                        DELETE FROM activity_notifications
                        WHERE recipient_id = :recipientId AND actor_id = :actorId
                          AND kind = 'POST_REACTION' AND target_id = :postId
                        """,
                new MapSqlParameterSource("recipientId", recipientId)
                        .addValue("actorId", actorId).addValue("postId", postId));
    }

    /** Drops note-reply activity for a deleted/hidden note. */
    public int removeNoteReplies(UUID noteId) {
        return named().update("""
                        DELETE FROM activity_notifications
                        WHERE kind = 'NOTE_REPLY' AND NOT superseded AND secondary_id = :noteId
                        """,
                new MapSqlParameterSource("noteId", noteId));
    }

    /** Removes note-reply rows whose note expired or was moderation-hidden. */
    public int removeExpiredNoteReplies(Instant now) {
        return named().update("""
                        DELETE FROM activity_notifications n
                        WHERE n.kind = 'NOTE_REPLY' AND NOT n.superseded
                          AND EXISTS (
                              SELECT 1 FROM account_notes note
                              WHERE note.id = n.secondary_id
                                AND (note.expires_at <= :now OR note.hidden_at IS NOT NULL)
                          )
                        """,
                new MapSqlParameterSource("now", OffsetDateTime.ofInstant(now, ZoneOffset.UTC)));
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
