package com.nexachat.feed.support;

import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.dto.AuthorResponse;
import com.nexachat.feed.dto.ReactionSummary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.feed.service.FeedImageService;
/**
 * SQL for the public feed. Reads are one query per page plus one reaction
 * aggregate for the whole page, so a feed screen never issues a query per
 * post.
 *
 * <p><b>Visibility</b> is the same predicate everywhere: the row is not
 * soft-deleted, not staff-hidden, its author is not deleted, and no block edge
 * exists in either direction between the caller and the author. A row that
 * fails it is indistinguishable from a missing one.
 */
@Component
public class FeedStore {

    /** One post joined with its author and image. */
    public record PostRow(UUID id, UUID authorId, String authorName, String avatarUrl, String body,
                   UUID imageId, String imageKey, String imageMime, Integer imageWidth,
                   Integer imageHeight, Integer videoDurationMs, int commentCount, Instant createdAt, Instant editedAt,
                   String audience) {
    }

    /** One comment joined with its author. */
    public record CommentRow(UUID id, UUID postId, UUID authorId, String authorName, String avatarUrl,
                      String body, Instant createdAt, Instant editedAt,
                      UUID parentId, String parentName) {
    }

    /** One author profile visible to the caller. */
    public record AuthorProfileRow(UUID userId, String displayName, String avatarUrl, String bio, long postCount,
                            long followerCount, long followingCount, boolean following,
                            boolean followedBy, String friendshipStatus, String coverUrl) {
        public AuthorProfileRow(UUID userId, String displayName, String avatarUrl, String bio, long postCount) {
            this(userId, displayName, avatarUrl, bio, postCount, 0L, 0L, false, false, "NONE", null);
        }
    }

    /** One uploaded feed image. */
    public record ImageRow(UUID id, UUID ownerId, String storageKey, String mimeType, long sizeBytes,
                    Integer width, Integer height, Instant boundAt, String audience) {
        public ImageRow(UUID id, UUID ownerId, String storageKey, String mimeType, long sizeBytes,
                 Integer width, Integer height, Instant boundAt) {
            this(id, ownerId, storageKey, mimeType, sizeBytes, width, height, boundAt, null);
        }

        public ImageRow withAudience(String value) {
            return new ImageRow(id, ownerId, storageKey, mimeType, sizeBytes, width, height, boundAt, value);
        }
    }

    /** One reaction aggregate row. */
    public record ReactionRow(UUID postId, String emoji, int count, boolean mine) {
    }

    /** One ordered carousel image attached to a post. */
    public record PostImageRow(UUID postId, UUID imageId, String imageMime, Integer width, Integer height, int position) {
    }

    private static final String POST_COLUMNS = """
            SELECT p.id, p.author_id, u.display_name, u.avatar_url, p.body, p.image_id,
                   i.storage_key AS image_key, i.mime_type AS image_mime,
                   i.width AS image_width, i.height AS image_height, i.video_duration_ms,
                   p.comment_count, p.created_at, p.edited_at, p.audience
            FROM public_posts p
            JOIN users u ON u.id = p.author_id
            LEFT JOIN public_images i ON i.id = p.image_id
            """;

    // Share the clip rule across feeds, direct links and alternate media URLs.
    private static final String SHORT_VIDEO_VISIBLE = """
              AND (COALESCE((SELECT short_videos_visible FROM social_settings WHERE id = 1), FALSE)
                   OR NOT EXISTS (
                       SELECT 1 FROM public_images short_video
                       WHERE short_video.id = p.image_id AND short_video.mime_type = 'video/mp4'
                         AND short_video.video_duration_ms BETWEEN 1 AND %d))
            """.formatted(FeedImageService.MAX_SHORT_VIDEO_DURATION_MS);

    // Re-evaluate reciprocal contacts on every read, including direct media and comment URLs.
    private static final String AUDIENCE_VISIBLE = """
              AND (p.author_id = :viewer OR p.audience = 'EVERYONE'
                   OR (p.audience = 'FRIENDS' AND EXISTS (
                       SELECT 1 FROM contacts mine
                       JOIN contacts theirs ON theirs.owner_id = mine.contact_user_id
                                           AND theirs.contact_user_id = mine.owner_id
                       WHERE mine.owner_id = :viewer AND mine.contact_user_id = p.author_id)))
            """;

    private static final String POST_VISIBLE_INCLUDING_PAUSED = """
            WHERE p.deleted_at IS NULL AND p.hidden_at IS NULL AND u.deleted_at IS NULL AND u.suspended_at IS NULL
              AND NOT EXISTS (
                    SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = :viewer AND b.blocked_id = p.author_id)
                       OR (b.blocker_id = p.author_id AND b.blocked_id = :viewer))
            """ + AUDIENCE_VISIBLE;

    private static final String POST_VISIBLE = POST_VISIBLE_INCLUDING_PAUSED + SHORT_VIDEO_VISIBLE;

    private static final String COMMENT_COLUMNS = """
            SELECT c.id, c.post_id, c.author_id, u.display_name, u.avatar_url, c.body,
                   c.created_at, c.edited_at, reply.id AS parent_id, reply.display_name AS parent_name
            FROM public_comments c
            JOIN users u ON u.id = c.author_id
            LEFT JOIN LATERAL (
                SELECT parent.id, actor.display_name
                FROM public_comments parent JOIN users actor ON actor.id = parent.author_id
                WHERE parent.id = c.parent_comment_id AND parent.post_id = c.post_id
                  AND parent.deleted_at IS NULL AND parent.hidden_at IS NULL
                  AND actor.deleted_at IS NULL AND actor.suspended_at IS NULL
                  AND NOT EXISTS (
                    SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = :viewer AND b.blocked_id = actor.id)
                       OR (b.blocker_id = actor.id AND b.blocked_id = :viewer))
            ) reply ON true
            """;

    private static final String COMMENT_VISIBLE = """
            WHERE c.deleted_at IS NULL AND c.hidden_at IS NULL AND u.deleted_at IS NULL AND u.suspended_at IS NULL
              AND NOT EXISTS (
                    SELECT 1 FROM user_blocks b
                    WHERE (b.blocker_id = :viewer AND b.blocked_id = c.author_id)
                       OR (b.blocker_id = c.author_id AND b.blocked_id = :viewer))
            """;

    private static final String LIVE_PARENT_POST = """
              AND EXISTS (
                    SELECT 1 FROM public_posts p
                    JOIN users pu ON pu.id = p.author_id
                    WHERE p.id = c.post_id
                      AND p.deleted_at IS NULL AND p.hidden_at IS NULL
                      AND pu.deleted_at IS NULL AND pu.suspended_at IS NULL
                      AND NOT EXISTS (
                            SELECT 1 FROM user_blocks b
                            WHERE (b.blocker_id = :viewer AND b.blocked_id = p.author_id)
                               OR (b.blocker_id = p.author_id AND b.blocked_id = :viewer))
            """;

    private static final String PARENT_POST_VISIBLE =
            LIVE_PARENT_POST + AUDIENCE_VISIBLE + SHORT_VIDEO_VISIBLE + ")\n";

    // Former friends may manage only their own comment. Keep block, moderation,
    // author state and paused-video checks on both lookup and mutation.
    private static final String PARENT_POST_FOR_OWN_COMMENT = LIVE_PARENT_POST + """
                      AND (p.author_id = :viewer OR p.audience IN ('EVERYONE', 'FRIENDS'))
            """ + SHORT_VIDEO_VISIBLE + ")\n";

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;

    public FeedStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
    }

    // ------------------------------------------------------------------- posts

    public List<PostRow> listPosts(UUID viewerId, UUID authorId, String likePattern,
                            FeedCursor.Position cursor, int limit) {
        return listPosts(viewerId, authorId, likePattern, cursor, limit, false, false);
    }

    public List<PostRow> listPosts(UUID viewerId, UUID authorId, String likePattern,
                            FeedCursor.Position cursor, int limit, boolean followingOnly) {
        return listPosts(viewerId, authorId, likePattern, cursor, limit, false, followingOnly);
    }

    public List<PostRow> listShortVideos(UUID viewerId, UUID authorId, String likePattern,
                                  FeedCursor.Position cursor, int limit) {
        return listPosts(viewerId, authorId, likePattern, cursor, limit, true, false);
    }

    public List<PostRow> listShortVideos(UUID viewerId, UUID authorId, String likePattern,
                                  FeedCursor.Position cursor, int limit, boolean followingOnly) {
        return listPosts(viewerId, authorId, likePattern, cursor, limit, true, followingOnly);
    }

    private List<PostRow> listPosts(UUID viewerId, UUID authorId, String likePattern,
                                    FeedCursor.Position cursor, int limit,
                                    boolean shortVideosOnly, boolean followingOnly) {
        StringBuilder sql = new StringBuilder(POST_COLUMNS).append(POST_VISIBLE);
        MapSqlParameterSource params = new MapSqlParameterSource("viewer", viewerId)
                .addValue("limit", limit);
        if (shortVideosOnly) {
            sql.append("  AND i.mime_type = :videoType AND i.video_duration_ms <= :maxDuration\n");
            params.addValue("videoType", FeedImageService.VIDEO_MIME)
                    .addValue("maxDuration", FeedImageService.MAX_SHORT_VIDEO_DURATION_MS);
        }
        if (followingOnly) {
            sql.append("""
                      AND EXISTS (
                            SELECT 1 FROM user_follows f
                            WHERE f.follower_id = :viewer AND f.followee_id = p.author_id
                      )
                    """);
        }
        if (authorId != null) {
            sql.append("  AND p.author_id = :authorId\n");
            params.addValue("authorId", authorId);
        }
        if (likePattern != null) {
            sql.append("  AND p.body IS NOT NULL AND public.f_unaccent(p.body) ILIKE public.f_unaccent(:pattern) ESCAPE chr(92)\n");
            params.addValue("pattern", likePattern);
        }
        if (cursor != null) {
            sql.append("  AND (p.created_at, p.id) < (:cursorCreatedAt, :cursorId)\n");
            params.addValue("cursorCreatedAt", timestamp(cursor.createdAt()))
                    .addValue("cursorId", cursor.id());
        }
        sql.append("""
                ORDER BY p.created_at DESC, p.id DESC
                LIMIT :limit
                """);
        return named.query(sql.toString(), params, postMapper());
    }

    public Optional<PostRow> findVisiblePost(UUID viewerId, UUID postId) {
        return Optional.ofNullable(named.query(POST_COLUMNS + POST_VISIBLE + " AND p.id = :postId",
                new MapSqlParameterSource("viewer", viewerId).addValue("postId", postId),
                single(postMapper())));
    }

    /** The author's own row for an idempotent create replay; hidden/deleted rows are gone. */
    public Optional<PostRow> findOwnPostByClientId(UUID authorId, UUID clientPostId) {
        return Optional.ofNullable(named.query(POST_COLUMNS + POST_VISIBLE_INCLUDING_PAUSED + """
                          AND p.author_id = :authorId AND p.client_post_id = :clientPostId
                        """,
                new MapSqlParameterSource("viewer", authorId)
                        .addValue("authorId", authorId)
                        .addValue("clientPostId", clientPostId),
                single(postMapper())));
    }

    public boolean existsDeadPostByClientId(UUID authorId, UUID clientPostId) {
        Boolean found = jdbc.query("""
                        SELECT TRUE FROM public_posts
                        WHERE author_id = ? AND client_post_id = ?
                          AND (deleted_at IS NOT NULL OR hidden_at IS NOT NULL)
                        LIMIT 1
                        """,
                rs -> rs.next() ? Boolean.TRUE : Boolean.FALSE,
                authorId, clientPostId);
        return Boolean.TRUE.equals(found);
    }

    public int insertPost(UUID id, UUID authorId, UUID clientPostId, String body, UUID imageId,
                   Instant createdAt, String audience) {
        return named.update("""
                        INSERT INTO public_posts
                            (id, author_id, client_post_id, body, image_id, created_at, audience)
                        VALUES (:id, :authorId, :clientPostId, :body, :imageId, :createdAt, :audience)
                        ON CONFLICT (author_id, client_post_id) DO NOTHING
                        """,
                new MapSqlParameterSource("id", id)
                        .addValue("authorId", authorId)
                        .addValue("clientPostId", clientPostId)
                        .addValue("body", body)
                        .addValue("imageId", imageId)
                        .addValue("audience", audience)
                        .addValue("createdAt", timestamp(createdAt)));
    }

    public void insertPostImages(UUID postId, List<UUID> imageIds) {
        if (imageIds == null || imageIds.isEmpty()) {
            return;
        }
        for (int pos = 0; pos < imageIds.size(); pos++) {
            jdbc.update("""
                            INSERT INTO public_post_images (post_id, image_id, position)
                            VALUES (?, ?, ?)
                            ON CONFLICT DO NOTHING
                            """,
                    postId, imageIds.get(pos), pos);
        }
    }

    public Map<UUID, List<PostImageRow>> imagesFor(Collection<UUID> postIds) {
        if (postIds == null || postIds.isEmpty()) {
            return Map.of();
        }
        Map<UUID, List<PostImageRow>> result = new HashMap<>();
        named.query("""
                        SELECT pi.post_id, pi.image_id, pi.position, i.mime_type, i.width, i.height
                        FROM public_post_images pi
                        JOIN public_images i ON i.id = pi.image_id
                        WHERE pi.post_id IN (:postIds)
                        ORDER BY pi.post_id, pi.position ASC
                        """,
                new MapSqlParameterSource("postIds", postIds),
                rs -> {
                    UUID postId = rs.getObject("post_id", UUID.class);
                    result.computeIfAbsent(postId, ignored -> new java.util.ArrayList<>())
                            .add(new PostImageRow(
                                    postId,
                                    rs.getObject("image_id", UUID.class),
                                    rs.getString("mime_type"),
                                    rs.getObject("width", Integer.class),
                                    rs.getObject("height", Integer.class),
                                    rs.getInt("position")));
                });
        return result;
    }

    /** The visible author of a post, or empty when it is gone, hidden or blocked. */
    public Optional<UUID> findVisiblePostAuthor(UUID viewerId, UUID postId) {
        return Optional.ofNullable(named.query("""
                        SELECT p.author_id FROM public_posts p
                        JOIN users u ON u.id = p.author_id
                        """ + POST_VISIBLE + " AND p.id = :postId",
                new MapSqlParameterSource("viewer", viewerId).addValue("postId", postId),
                rs -> rs.next() ? rs.getObject("author_id", UUID.class) : null));
    }

    public int updatePostBody(UUID postId, UUID authorId, String body, Instant editedAt) {
        return jdbc.update("""
                        UPDATE public_posts SET body = ?, edited_at = ?
                        WHERE id = ? AND author_id = ? AND deleted_at IS NULL AND hidden_at IS NULL
                        """,
                body, timestamp(editedAt), postId, authorId);
    }

    public int softDeletePost(UUID postId, UUID authorId, Instant now) {
        int updated = jdbc.update("""
                        UPDATE public_posts SET deleted_at = ?
                        WHERE id = ? AND author_id = ? AND deleted_at IS NULL AND hidden_at IS NULL
                        """,
                timestamp(now), postId, authorId);
        if (updated == 1) {
            jdbc.update("""
                    DELETE FROM content_safety_signals
                    WHERE (source_type = 'POST' AND source_id = ?)
                       OR (source_type = 'COMMENT' AND source_id IN
                           (SELECT id FROM public_comments WHERE post_id = ?))
                    """, postId, postId);
        }
        return updated;
    }

    public Optional<AuthorProfileRow> findVisibleAuthorProfile(UUID viewerId, UUID authorId) {
        return Optional.ofNullable(named.query("""
                        SELECT u.id, u.display_name, u.avatar_url, u.bio, u.cover_url,
                               (SELECT count(*) FROM public_posts p
                                WHERE p.author_id = u.id
                                  AND p.deleted_at IS NULL
                                  AND p.hidden_at IS NULL
                        """ + AUDIENCE_VISIBLE + SHORT_VIDEO_VISIBLE + """
                               ) AS post_count,
                               (SELECT count(*) FROM user_follows uf
                                JOIN users fu ON fu.id = uf.follower_id
                                WHERE uf.followee_id = u.id
                                  AND fu.deleted_at IS NULL
                                  AND fu.suspended_at IS NULL
                                  AND NOT EXISTS (
                                        SELECT 1 FROM user_blocks fb
                                        WHERE (fb.blocker_id = :viewer AND fb.blocked_id = fu.id)
                                           OR (fb.blocker_id = fu.id AND fb.blocked_id = :viewer))
                               ) AS follower_count,
                               (SELECT count(*) FROM user_follows uf
                                JOIN users fu ON fu.id = uf.followee_id
                                WHERE uf.follower_id = u.id
                                  AND fu.deleted_at IS NULL
                                  AND fu.suspended_at IS NULL
                                  AND NOT EXISTS (
                                        SELECT 1 FROM user_blocks fb
                                        WHERE (fb.blocker_id = :viewer AND fb.blocked_id = fu.id)
                                           OR (fb.blocker_id = fu.id AND fb.blocked_id = :viewer))
                               ) AS following_count,
                               EXISTS (
                                    SELECT 1 FROM user_follows vf
                                    WHERE vf.follower_id = :viewer AND vf.followee_id = u.id
                               ) AS is_following,
                               EXISTS (
                                    SELECT 1 FROM user_follows vf
                                    WHERE vf.follower_id = u.id AND vf.followee_id = :viewer
                               ) AS is_followed_by,
                               CASE
                                    WHEN u.id = :viewer THEN 'SELF'
                                    WHEN EXISTS (
                                        SELECT 1 FROM contacts mine
                                        JOIN contacts theirs
                                          ON theirs.owner_id = mine.contact_user_id
                                         AND theirs.contact_user_id = mine.owner_id
                                        WHERE mine.owner_id = :viewer AND mine.contact_user_id = u.id
                                    ) THEN 'FRIENDS'
                                    WHEN EXISTS (
                                        SELECT 1 FROM friend_requests r
                                        WHERE r.sender_id = :viewer AND r.recipient_id = u.id AND r.closed_at IS NULL
                                    ) THEN 'OUTGOING_PENDING'
                                    WHEN EXISTS (
                                        SELECT 1 FROM friend_requests r
                                        WHERE r.sender_id = u.id AND r.recipient_id = :viewer AND r.closed_at IS NULL
                                    ) THEN 'INCOMING_PENDING'
                                    ELSE 'NONE'
                               END AS friendship_status
                        FROM users u
                        WHERE u.id = :authorId
                          AND u.deleted_at IS NULL
                          AND u.suspended_at IS NULL
                          AND NOT EXISTS (
                                SELECT 1 FROM user_blocks b
                                WHERE (b.blocker_id = :viewer AND b.blocked_id = u.id)
                                   OR (b.blocker_id = u.id AND b.blocked_id = :viewer))
                        """,
                new MapSqlParameterSource("viewer", viewerId).addValue("authorId", authorId),
                single((rs, rowNum) -> new AuthorProfileRow(
                        rs.getObject("id", UUID.class),
                        rs.getString("display_name"),
                        rs.getString("avatar_url"),
                        rs.getString("bio"),
                        rs.getLong("post_count"),
                        rs.getLong("follower_count"),
                        rs.getLong("following_count"),
                        rs.getBoolean("is_following"),
                        rs.getBoolean("is_followed_by"),
                        rs.getString("friendship_status"), rs.getString("cover_url")))));
    }

    // ---------------------------------------------------------------- comments

    public List<CommentRow> listCommentsFirst(UUID viewerId, UUID postId, int limit) {
        return named.query(COMMENT_COLUMNS + COMMENT_VISIBLE + PARENT_POST_VISIBLE + """
                          AND c.post_id = :postId
                        ORDER BY c.created_at ASC, c.id ASC
                        LIMIT :limit
                        """,
                new MapSqlParameterSource("viewer", viewerId)
                        .addValue("postId", postId)
                        .addValue("limit", limit),
                commentMapper());
    }

    public List<CommentRow> listCommentsAfter(UUID viewerId, UUID postId, FeedCursor.Position cursor,
                                       int limit) {
        return named.query(COMMENT_COLUMNS + COMMENT_VISIBLE + PARENT_POST_VISIBLE + """
                          AND c.post_id = :postId
                          AND (c.created_at, c.id) > (:cursorCreatedAt, :cursorId)
                        ORDER BY c.created_at ASC, c.id ASC
                        LIMIT :limit
                        """,
                new MapSqlParameterSource("viewer", viewerId)
                        .addValue("postId", postId)
                        .addValue("cursorCreatedAt", timestamp(cursor.createdAt()))
                        .addValue("cursorId", cursor.id())
                        .addValue("limit", limit),
                commentMapper());
    }

    public Optional<CommentRow> findVisibleComment(UUID viewerId, UUID commentId) {
        return Optional.ofNullable(named.query(
                COMMENT_COLUMNS + COMMENT_VISIBLE + PARENT_POST_VISIBLE + " AND c.id = :commentId",
                new MapSqlParameterSource("viewer", viewerId).addValue("commentId", commentId),
                single(commentMapper())));
    }

    /** Own comment on a live, unblocked post, including after loss of mutual contact. */
    public Optional<CommentRow> findOwnLiveComment(UUID authorId, UUID commentId) {
        return Optional.ofNullable(named.query(
                COMMENT_COLUMNS + COMMENT_VISIBLE + PARENT_POST_FOR_OWN_COMMENT + """
                          AND c.id = :commentId AND c.author_id = :authorId
                        """,
                new MapSqlParameterSource("viewer", authorId)
                        .addValue("authorId", authorId)
                        .addValue("commentId", commentId),
                single(commentMapper())));
    }

    public Optional<CommentRow> findOwnCommentByClientId(UUID authorId, UUID postId, UUID clientCommentId) {
        return Optional.ofNullable(named.query(COMMENT_COLUMNS + COMMENT_VISIBLE + PARENT_POST_VISIBLE + """
                          AND c.author_id = :authorId AND c.post_id = :postId
                          AND c.client_comment_id = :clientCommentId
                        """,
                new MapSqlParameterSource("viewer", authorId)
                        .addValue("authorId", authorId)
                        .addValue("postId", postId)
                        .addValue("clientCommentId", clientCommentId),
                single(commentMapper())));
    }

    public boolean existsDeadOrCrossPostCommentByClientId(UUID authorId, UUID postId, UUID clientCommentId) {
        Boolean found = jdbc.query("""
                        SELECT TRUE FROM public_comments
                        WHERE author_id = ? AND client_comment_id = ?
                          AND (deleted_at IS NOT NULL OR hidden_at IS NOT NULL OR post_id <> ?)
                        LIMIT 1
                        """,
                rs -> rs.next() ? Boolean.TRUE : Boolean.FALSE,
                authorId, clientCommentId, postId);
        return Boolean.TRUE.equals(found);
    }

    public int insertComment(UUID id, UUID postId, UUID authorId, UUID clientCommentId, String body,
                      Instant createdAt, UUID parentId) {
        return named.update("""
                        INSERT INTO public_comments
                            (id, post_id, author_id, client_comment_id, body, created_at, parent_comment_id)
                        VALUES (:id, :postId, :authorId, :clientCommentId, :body, :createdAt, :parentId)
                        ON CONFLICT (author_id, client_comment_id) DO NOTHING
                        """,
                new MapSqlParameterSource("id", id)
                        .addValue("postId", postId)
                        .addValue("authorId", authorId)
                        .addValue("clientCommentId", clientCommentId)
                        .addValue("body", body)
                        .addValue("parentId", parentId)
                        .addValue("createdAt", timestamp(createdAt)));
    }

    public void incrementCommentCount(UUID postId) {
        jdbc.update("UPDATE public_posts SET comment_count = comment_count + 1 WHERE id = ?", postId);
    }

    public void decrementCommentCount(UUID postId) {
        jdbc.update("""
                UPDATE public_posts SET comment_count = GREATEST(comment_count - 1, 0) WHERE id = ?
                """, postId);
    }

    public Optional<UUID> findVisibleCommentAuthor(UUID viewerId, UUID commentId) {
        return Optional.ofNullable(named.query("""
                        SELECT c.author_id FROM public_comments c
                        JOIN users u ON u.id = c.author_id
                        """ + COMMENT_VISIBLE + PARENT_POST_VISIBLE + " AND c.id = :commentId",
                new MapSqlParameterSource("viewer", viewerId).addValue("commentId", commentId),
                rs -> rs.next() ? rs.getObject("author_id", UUID.class) : null));
    }

    public Optional<UUID> findCommentPostId(UUID commentId) {
        return jdbc.query("SELECT post_id FROM public_comments WHERE id = ?",
                rs -> rs.next() ? Optional.of(rs.getObject("post_id", UUID.class))
                        : Optional.empty(), commentId);
    }

    public int updateCommentBody(UUID commentId, UUID authorId, String body, Instant editedAt) {
        return named.update("""
                        UPDATE public_comments c SET body = :body, edited_at = :editedAt
                        WHERE c.id = :commentId AND c.author_id = :authorId
                          AND c.deleted_at IS NULL AND c.hidden_at IS NULL
                        """ + PARENT_POST_FOR_OWN_COMMENT,
                new MapSqlParameterSource("body", body)
                        .addValue("editedAt", timestamp(editedAt))
                        .addValue("commentId", commentId)
                        .addValue("viewer", authorId)
                        .addValue("authorId", authorId));
    }

    public int softDeleteComment(UUID commentId, UUID authorId, Instant now) {
        int updated = named.update("""
                        UPDATE public_comments c SET deleted_at = :now
                        WHERE c.id = :commentId AND c.author_id = :authorId
                          AND c.deleted_at IS NULL AND c.hidden_at IS NULL
                        """ + PARENT_POST_FOR_OWN_COMMENT,
                new MapSqlParameterSource("now", timestamp(now))
                        .addValue("commentId", commentId)
                        .addValue("viewer", authorId)
                        .addValue("authorId", authorId));
        if (updated == 1) {
            jdbc.update("DELETE FROM content_safety_signals WHERE source_type = 'COMMENT' AND source_id = ?",
                    commentId);
        }
        return updated;
    }

    // --------------------------------------------------------------- reactions

    // Count and name the same audience, including blocks in either direction.
    private static final String ACTIVE_REACTOR = """
            JOIN users u ON u.id = r.user_id
            WHERE u.deleted_at IS NULL AND u.suspended_at IS NULL
              AND NOT EXISTS (
                  SELECT 1 FROM user_blocks b
                  WHERE (b.blocker_id = :viewer AND b.blocked_id = r.user_id)
                     OR (b.blocker_id = r.user_id AND b.blocked_id = :viewer))
            """;

    private static final String VISIBLE_REACTORS = " FROM public_post_reactions r " + ACTIVE_REACTOR;

    // Match deletion's user-before-comment order. Replies also need the post owner
    // for the activity FK, so take both locks in UUID order before locking a parent.
    public void lockCommentParticipants(UUID writer, UUID recipient) {
        var active = jdbc.queryForList("""
                SELECT id FROM users
                WHERE id IN (?, ?) AND deleted_at IS NULL AND suspended_at IS NULL
                ORDER BY id FOR SHARE
                """, UUID.class, writer, recipient);
        if (!active.contains(writer)) throw ApiException.of(ApiErrorCode.UNAUTHORIZED);
        if (!active.contains(recipient)) throw ApiException.of(ApiErrorCode.POST_NOT_FOUND);
    }

    public Optional<CommentRow> lockComment(UUID viewer, UUID commentId) {
        var locked = named.query(COMMENT_COLUMNS + COMMENT_VISIBLE + PARENT_POST_VISIBLE
                        + " AND c.id = :id FOR UPDATE OF c",
                Map.of("viewer", viewer, "id", commentId), commentMapper());
        // READ COMMITTED can wait on c with a stale snapshot of users, post or blocks.
        return locked.isEmpty() ? Optional.empty() : findVisibleComment(viewer, commentId);
    }

    /** Locks a comment row by id alone so own-reaction retraction can be re-evaluated after waiting. */
    public Optional<UUID> lockCommentRow(UUID commentId) {
        return jdbc.query("SELECT id FROM public_comments WHERE id = ? FOR UPDATE",
                rs -> rs.next() ? Optional.of(rs.getObject("id", UUID.class)) : Optional.empty(),
                commentId);
    }

    public boolean hasCommentReaction(UUID commentId, UUID userId) {
        Boolean found = jdbc.query("""
                        SELECT TRUE FROM public_comment_reactions
                        WHERE comment_id = ? AND user_id = ? LIMIT 1
                        """,
                rs -> rs.next() ? Boolean.TRUE : Boolean.FALSE,
                commentId, userId);
        return Boolean.TRUE.equals(found);
    }

    public void reactToComment(UUID comment, UUID viewer, String emoji, boolean add) {
        if (add) {
            jdbc.update("""
                    INSERT INTO public_comment_reactions(comment_id, user_id, emoji) VALUES (?, ?, ?)
                    ON CONFLICT (comment_id, user_id) DO UPDATE SET emoji = EXCLUDED.emoji
                    WHERE public_comment_reactions.emoji <> EXCLUDED.emoji
                    """, comment, viewer, emoji);
        } else {
            jdbc.update("DELETE FROM public_comment_reactions WHERE comment_id=? AND user_id=? AND emoji=?",
                    comment, viewer, emoji);
        }
    }

    public Map<UUID, List<ReactionSummary>> commentReactions(Collection<UUID> ids, UUID viewer) {
        Map<UUID, List<ReactionSummary>> result = new HashMap<>();
        if (ids.isEmpty()) return result;
        named.query("""
                SELECT r.comment_id, r.emoji, count(*), bool_or(r.user_id = :viewer)
                FROM public_comment_reactions r
                """ + ACTIVE_REACTOR + """
                AND r.comment_id IN (:ids)
                GROUP BY r.comment_id, r.emoji ORDER BY r.comment_id, r.emoji
                """, Map.of("viewer", viewer, "ids", ids), rs -> {
                    result.computeIfAbsent(rs.getObject(1, UUID.class), id -> new java.util.ArrayList<>())
                            .add(new ReactionSummary(rs.getString(2), rs.getInt(3), rs.getBoolean(4)));
                });
        return result;
    }

    public List<AuthorResponse> reactionPeople(UUID viewerId, UUID postId, String emoji, UUID cursor, int limit) {
        String after = cursor == null ? "" : " AND r.user_id > :cursor";
        return named.query("SELECT r.user_id, u.display_name, u.avatar_url " + VISIBLE_REACTORS
                        + " AND r.post_id = :postId AND r.emoji = :emoji" + after
                        + " ORDER BY r.user_id LIMIT :limit",
                new MapSqlParameterSource("viewer", viewerId).addValue("postId", postId)
                        .addValue("emoji", emoji).addValue("cursor", cursor).addValue("limit", limit),
                (rs, index) -> new AuthorResponse(rs.getObject("user_id", UUID.class),
                        rs.getString("display_name"), rs.getString("avatar_url")));
    }

    public Map<UUID, List<ReactionRow>> reactionsFor(Collection<UUID> postIds, UUID viewerId) {
        Map<UUID, List<ReactionRow>> result = new HashMap<>();
        if (postIds.isEmpty()) {
            return result;
        }
        named.query("""
                        SELECT r.post_id, r.emoji, count(*) AS reaction_count,
                               bool_or(r.user_id = :viewer) AS mine
                        """ + VISIBLE_REACTORS + """
                        AND r.post_id IN (:postIds)
                        GROUP BY r.post_id, r.emoji
                        ORDER BY r.post_id, r.emoji
                        """,
                new MapSqlParameterSource("viewer", viewerId).addValue("postIds", postIds),
                rs -> {
                    result.computeIfAbsent(rs.getObject("post_id", UUID.class),
                                    ignored -> new java.util.ArrayList<>())
                            .add(new ReactionRow(rs.getObject("post_id", UUID.class),
                                    rs.getString("emoji"), rs.getInt("reaction_count"),
                                    rs.getBoolean("mine")));
                });
        return result;
    }

    public List<ReactionRow> reactionsFor(UUID postId, UUID viewerId) {
        return reactionsFor(List.of(postId), viewerId).getOrDefault(postId, List.of());
    }

    /**
     * Sets the caller's single reaction on the post, replacing any previous
     * emoji. The advisory lock serializes concurrent sets by the same user on
     * the same post; the V67 unique {@code (post_id, user_id)} constraint is
     * the final guard. Returns {@code 1} when the stored reaction changed and
     * {@code 0} when the same emoji was already active.
     */
    public int setReaction(UUID postId, UUID userId, String emoji) {
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(? || ':' || ?, 0)) IS NOT NULL",
                Boolean.class, postId.toString(), userId.toString());
        List<String> current = jdbc.query(
                "SELECT emoji FROM public_post_reactions WHERE post_id = ? AND user_id = ?",
                (rs, rowNum) -> rs.getString("emoji"), postId, userId);
        if (current.size() == 1 && emoji.equals(current.get(0))) {
            return 0;
        }
        jdbc.update("DELETE FROM public_post_reactions WHERE post_id = ? AND user_id = ?",
                postId, userId);
        jdbc.update("""
                INSERT INTO public_post_reactions (post_id, user_id, emoji)
                VALUES (?, ?, ?)
                """, postId, userId, emoji);
        return 1;
    }

    public int removeReaction(UUID postId, UUID userId, String emoji) {
        return jdbc.update("""
                DELETE FROM public_post_reactions
                WHERE post_id = ? AND user_id = ? AND emoji = ?
                """, postId, userId, emoji);
    }

    public boolean hasReaction(UUID postId, UUID userId) {
        Boolean found = jdbc.query("""
                        SELECT TRUE FROM public_post_reactions
                        WHERE post_id = ? AND user_id = ? LIMIT 1
                        """,
                rs -> rs.next() ? Boolean.TRUE : Boolean.FALSE,
                postId, userId);
        return Boolean.TRUE.equals(found);
    }

    /** The post author for reaction activity cleanup, independent of viewer visibility. */
    public Optional<UUID> findPostAuthorId(UUID postId) {
        return jdbc.query("SELECT author_id FROM public_posts WHERE id = ?",
                rs -> rs.next() ? Optional.of(rs.getObject("author_id", UUID.class)) : Optional.empty(),
                postId);
    }

    // ------------------------------------------------------------------ images

    public void insertImage(UUID id, UUID ownerId, String storageKey, String mimeType, long sizeBytes,
                     Integer width, Integer height, Integer videoDurationMs, Instant createdAt) {
        insertImage(id, ownerId, storageKey, mimeType, sizeBytes, width, height, videoDurationMs, createdAt, null);
    }

    public void insertImage(UUID id, UUID ownerId, String storageKey, String mimeType, long sizeBytes,
                     Integer width, Integer height, Integer videoDurationMs, Instant createdAt, UUID presignUploadId) {
        jdbc.update("""
                        INSERT INTO public_images
                            (id, owner_id, storage_key, mime_type, size_bytes, width, height,
                             video_duration_ms, created_at, presign_upload_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                id, ownerId, storageKey, mimeType, sizeBytes, width, height, videoDurationMs, timestamp(createdAt),
                presignUploadId);
    }

    public Optional<ImageRow> findImageByPresignUploadId(UUID uploadId) {
        return Optional.ofNullable(jdbc.query("""
                        SELECT id, owner_id, storage_key, mime_type, size_bytes, width, height,
                               bound_at
                        FROM public_images WHERE presign_upload_id = ?
                        """, single(imageMapper()), uploadId));
    }

    public Optional<ImageRow> findImage(UUID imageId) {
        return Optional.ofNullable(jdbc.query("""
                        SELECT id, owner_id, storage_key, mime_type, size_bytes, width, height,
                               bound_at
                        FROM public_images WHERE id = ?
                        """, single(imageMapper()), imageId));
    }

    public Optional<ImageRow> findImageForUpdate(UUID imageId) {
        return Optional.ofNullable(jdbc.query("""
                        SELECT id, owner_id, storage_key, mime_type, size_bytes, width, height,
                               bound_at
                        FROM public_images WHERE id = ? FOR UPDATE
                        """, single(imageMapper()), imageId));
    }

    public Optional<ImageRow> findImageByStorageKey(String storageKey) {
        return Optional.ofNullable(jdbc.query("""
                        SELECT id, owner_id, storage_key, mime_type, size_bytes, width, height,
                               bound_at
                        FROM public_images WHERE storage_key = ?
                        """, single(imageMapper()), storageKey));
    }

    /** Serializes unbound-image budget checks per owner to close upload TOCTOU races. */
    public void lockUnboundImageQuota(UUID ownerId) {
        jdbc.query("SELECT pg_advisory_xact_lock(hashtext(?))",
                rs -> null, "feed_unbound:" + ownerId);
    }

    /** How many uploaded images still wait to be bound to a post. */
    public int countUnboundImages(UUID ownerId) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM public_images WHERE owner_id = ? AND bound_at IS NULL
                """, Integer.class, ownerId);
        return count == null ? 0 : count;
    }

    /** Binds an unbound upload to the post that just referenced it. */
    public int bindImage(UUID imageId, UUID ownerId) {
        return jdbc.update("""
                UPDATE public_images SET bound_at = now()
                WHERE id = ? AND owner_id = ? AND bound_at IS NULL
                """, imageId, ownerId);
    }

    /** Whether the image is attached to a post (cover or carousel item) the viewer can see. */
    public boolean isImageVisibleTo(UUID imageId, UUID viewerId) {
        return visibleImageAudience(imageId, viewerId).isPresent();
    }

    public Optional<String> visibleImageAudience(UUID imageId, UUID viewerId) {
        return Optional.ofNullable(named.query("""
                        SELECT p.audience
                        FROM public_images i
                        JOIN public_posts p ON p.image_id = i.id
                           OR EXISTS (
                                SELECT 1 FROM public_post_images pi
                                WHERE pi.post_id = p.id AND pi.image_id = i.id)
                        JOIN users u ON u.id = p.author_id
                        """ + POST_VISIBLE + """
                          AND i.id = :imageId
                        LIMIT 1
                        """,
                new MapSqlParameterSource("imageId", imageId).addValue("viewer", viewerId),
                rs -> rs.next() ? rs.getString("audience") : null));
    }

    // ------------------------------------------------------- report snapshots

    /** Evidence is only available for comments whose parent is still visible. */
    public Optional<String> visibleCommentBody(UUID viewerId, UUID commentId) {
        return findVisibleComment(viewerId, commentId).map(CommentRow::body);
    }

    // ----------------------------------------------------------------- mapping

    private static RowMapper<PostRow> postMapper() {
        return (rs, rowNum) -> new PostRow(
                rs.getObject("id", UUID.class),
                rs.getObject("author_id", UUID.class),
                rs.getString("display_name"),
                rs.getString("avatar_url"),
                rs.getString("body"),
                rs.getObject("image_id", UUID.class),
                rs.getString("image_key"),
                rs.getString("image_mime"),
                rs.getObject("image_width", Integer.class),
                rs.getObject("image_height", Integer.class),
                rs.getObject("video_duration_ms", Integer.class),
                rs.getInt("comment_count"),
                instant(rs, "created_at"),
                instant(rs, "edited_at"),
                rs.getString("audience"));
    }

    private static RowMapper<CommentRow> commentMapper() {
        return (rs, rowNum) -> new CommentRow(
                rs.getObject("id", UUID.class),
                rs.getObject("post_id", UUID.class),
                rs.getObject("author_id", UUID.class),
                rs.getString("display_name"),
                rs.getString("avatar_url"),
                rs.getString("body"),
                instant(rs, "created_at"),
                instant(rs, "edited_at"), rs.getObject("parent_id", UUID.class),
                rs.getString("parent_name"));
    }

    private static RowMapper<ImageRow> imageMapper() {
        return (rs, rowNum) -> {
            OffsetDateTime boundAt = rs.getObject("bound_at", OffsetDateTime.class);
            return new ImageRow(
                    rs.getObject("id", UUID.class),
                    rs.getObject("owner_id", UUID.class),
                    rs.getString("storage_key"),
                    rs.getString("mime_type"),
                    rs.getLong("size_bytes"),
                    rs.getObject("width", Integer.class),
                    rs.getObject("height", Integer.class),
                    boundAt == null ? null : boundAt.toInstant());
        };
    }

    private static <T> ResultSetExtractor<T> single(RowMapper<T> mapper) {
        return rs -> rs.next() ? mapper.mapRow(rs, 0) : null;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
