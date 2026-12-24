package com.nexachat.feed.support;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
/** JDBC store for directional user follows with block-aware visibility. */
@Component
public class FollowStore {

    public record Counts(long followerCount, long followingCount, boolean following) {
    }

    public record ConnectionRow(UUID userId, String displayName, String avatarUrl, String bio,
                         boolean following, Instant followedAt) {
    }

    private static final String VISIBLE_USER = """
            u.deleted_at IS NULL
            AND u.suspended_at IS NULL
            AND NOT EXISTS (
                SELECT 1 FROM user_blocks b
                WHERE (b.blocker_id = :viewer AND b.blocked_id = u.id)
                   OR (b.blocker_id = u.id AND b.blocked_id = :viewer)
            )
            """;

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public FollowStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
    }

    // Conflict with the ordered key-share locks in UserBlockService. The next
    // statement reads any block committed while this transaction was waiting.
    public boolean lockActivePair(UUID viewerId, UUID targetId) {
        return jdbc.queryForList("""
                SELECT id FROM users
                WHERE id IN (?, ?) AND deleted_at IS NULL AND suspended_at IS NULL
                ORDER BY id FOR UPDATE
                """, UUID.class, viewerId, targetId).size() == 2;
    }

    public boolean isVisibleUser(UUID viewerId, UUID targetId) {
        Boolean visible = named.query("""
                        SELECT TRUE FROM users u
                        WHERE u.id = :targetId
                          AND\s""" + VISIBLE_USER + "\nLIMIT 1",
                new MapSqlParameterSource("viewer", viewerId).addValue("targetId", targetId),
                rs -> rs.next() ? Boolean.TRUE : Boolean.FALSE);
        return Boolean.TRUE.equals(visible);
    }

    public int insertFollow(UUID followerId, UUID followeeId, Instant createdAt) {
        return named.update("""
                        INSERT INTO user_follows (follower_id, followee_id, created_at)
                        SELECT :viewer, :followee, :createdAt
                        WHERE EXISTS (
                            SELECT 1 FROM users u
                            WHERE u.id = :followee
                              AND\s""" + VISIBLE_USER + """
                        )
                          AND EXISTS (
                            SELECT 1 FROM users me
                            WHERE me.id = :viewer AND me.deleted_at IS NULL AND me.suspended_at IS NULL
                        )
                        ON CONFLICT (follower_id, followee_id) DO NOTHING
                        """,
                new MapSqlParameterSource("viewer", followerId)
                        .addValue("followee", followeeId)
                        .addValue("createdAt", OffsetDateTime.ofInstant(createdAt, ZoneOffset.UTC)));
    }

    public int deleteFollow(UUID followerId, UUID followeeId) {
        return jdbc.update(
                "DELETE FROM user_follows WHERE follower_id = ? AND followee_id = ?",
                followerId, followeeId);
    }

    public void deleteEitherDirection(UUID a, UUID b) {
        jdbc.update("""
                DELETE FROM user_follows
                WHERE (follower_id = ? AND followee_id = ?)
                   OR (follower_id = ? AND followee_id = ?)
                """, a, b, b, a);
    }

    public Counts countsFor(UUID viewerId, UUID targetId) {
        Counts counts = named.query("""
                        SELECT (SELECT count(*) FROM user_follows uf
                                JOIN users u ON u.id = uf.follower_id
                                WHERE uf.followee_id = :targetId
                                  AND\s""" + VISIBLE_USER + ") AS follower_count,\n" +
                        "       (SELECT count(*) FROM user_follows uf\n" +
                        "        JOIN users u ON u.id = uf.followee_id\n" +
                        "        WHERE uf.follower_id = :targetId AND " + VISIBLE_USER + ") AS following_count,\n" +
                        "       EXISTS (SELECT 1 FROM user_follows vf\n" +
                        "               WHERE vf.follower_id = :viewer AND vf.followee_id = :targetId) AS is_following\n",
                new MapSqlParameterSource("viewer", viewerId).addValue("targetId", targetId),
                (ResultSetExtractor<Counts>) rs -> rs.next()
                        ? new Counts(
                                rs.getLong("follower_count"),
                                rs.getLong("following_count"),
                                rs.getBoolean("is_following"))
                        : new Counts(0L, 0L, false));
        return counts != null ? counts : new Counts(0L, 0L, false);
    }

    public List<ConnectionRow> listConnections(UUID viewerId, UUID targetId, boolean followers,
                                        FeedCursor.Position cursor, int limit) {
        String join = followers
                ? "JOIN user_follows uf ON uf.follower_id = u.id WHERE uf.followee_id = :targetId"
                : "JOIN user_follows uf ON uf.followee_id = u.id WHERE uf.follower_id = :targetId";
        StringBuilder sql = new StringBuilder("""
                SELECT u.id, u.display_name, u.avatar_url, u.bio, uf.created_at AS followed_at,
                       EXISTS (SELECT 1 FROM user_follows vf
                               WHERE vf.follower_id = :viewer AND vf.followee_id = u.id) AS is_following
                FROM users u
                """).append(join).append(" AND ").append(VISIBLE_USER).append('\n');
        MapSqlParameterSource params = new MapSqlParameterSource("viewer", viewerId)
                .addValue("targetId", targetId)
                .addValue("limit", limit);
        if (cursor != null) {
            sql.append("  AND (uf.created_at, u.id) < (:cursorCreatedAt, :cursorId)\n");
            params.addValue("cursorCreatedAt", OffsetDateTime.ofInstant(cursor.createdAt(), ZoneOffset.UTC))
                    .addValue("cursorId", cursor.id());
        }
        sql.append("ORDER BY uf.created_at DESC, u.id DESC LIMIT :limit");
        return named.query(sql.toString(), params, (rs, rowNum) -> {
            OffsetDateTime followedAt = rs.getObject("followed_at", OffsetDateTime.class);
            return new ConnectionRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("display_name"),
                    rs.getString("avatar_url"),
                    rs.getString("bio"),
                    rs.getBoolean("is_following"),
                    followedAt == null ? null : followedAt.toInstant());
        });
    }
}
