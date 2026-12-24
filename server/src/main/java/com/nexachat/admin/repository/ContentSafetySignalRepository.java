package com.nexachat.admin.repository;

import com.nexachat.feed.event.ContentSafetyEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import com.nexachat.admin.support.ActivityText;
/**
 * Reference-only RAG safety findings for public feed posts and comments.
 *
 * <p>No content is stored here: the table keeps an opaque reference, the
 * source coordinates, the author and a closed category. Alert and activity
 * reads join the live public row for a bounded snippet and visibility, so
 * deleted or hidden content is never shown as an active signal.
 */
@Repository
public class ContentSafetySignalRepository {

    /** Public alert projection: exactly these eight fields cross the staff API. */
    public record ContentSignal(UUID reference, String category, Instant createdAt, String sourceType,
                                UUID sourceId, UUID userId, String userName, String snippet) {
    }

    private final JdbcTemplate jdbc;

    public ContentSafetySignalRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Applies one scan result after re-checking the live public source row and
     * the exact scanned text. A null category removes an existing signal for
     * the same live content. Returns rows inserted, updated or deleted.
     */
    public int apply(ContentSafetyEvent event, String category) {
        if (event == null || event.sourceId() == null || event.authorId() == null
                || event.content() == null || event.content().isBlank()) {
            return 0;
        }
        if (event.sourceType() == ContentSafetyEvent.SourceType.POST) {
            if (category == null) {
                return jdbc.update("""
                        DELETE FROM content_safety_signals s
                        WHERE s.source_type = 'POST' AND s.source_id = ?
                          AND EXISTS (
                              SELECT 1 FROM public_posts p
                              WHERE p.id = s.source_id AND p.author_id = ? AND p.body = ?
                                AND p.deleted_at IS NULL AND p.hidden_at IS NULL)
                        """, event.sourceId(), event.authorId(), event.content());
            }
            return jdbc.update("""
                    INSERT INTO content_safety_signals
                        (reference, source_type, source_id, user_id, category)
                    SELECT ?, 'POST', p.id, p.author_id, ?
                    FROM public_posts p
                    WHERE p.id = ? AND p.author_id = ? AND p.body = ?
                      AND p.deleted_at IS NULL AND p.hidden_at IS NULL
                    ON CONFLICT (source_type, source_id) DO UPDATE
                    SET category = EXCLUDED.category,
                        user_id = EXCLUDED.user_id,
                        created_at = now(),
                        reference = EXCLUDED.reference
                    WHERE content_safety_signals.category IS DISTINCT FROM EXCLUDED.category
                    """, UUID.randomUUID(), category, event.sourceId(), event.authorId(),
                    event.content());
        }
        if (category == null) {
            return jdbc.update("""
                    DELETE FROM content_safety_signals s
                    WHERE s.source_type = 'COMMENT' AND s.source_id = ?
                      AND EXISTS (
                          SELECT 1 FROM public_comments c
                          JOIN public_posts p ON p.id = c.post_id
                          WHERE c.id = s.source_id AND c.author_id = ? AND c.body = ?
                            AND c.deleted_at IS NULL AND c.hidden_at IS NULL
                            AND p.deleted_at IS NULL AND p.hidden_at IS NULL)
                    """, event.sourceId(), event.authorId(), event.content());
        }
        return jdbc.update("""
                INSERT INTO content_safety_signals
                    (reference, source_type, source_id, user_id, category)
                SELECT ?, 'COMMENT', c.id, c.author_id, ?
                FROM public_comments c
                JOIN public_posts p ON p.id = c.post_id
                WHERE c.id = ? AND c.author_id = ? AND c.body = ?
                  AND c.deleted_at IS NULL AND c.hidden_at IS NULL
                  AND p.deleted_at IS NULL AND p.hidden_at IS NULL
                ON CONFLICT (source_type, source_id) DO UPDATE
                SET category = EXCLUDED.category,
                    user_id = EXCLUDED.user_id,
                    created_at = now(),
                    reference = EXCLUDED.reference
                WHERE content_safety_signals.category IS DISTINCT FROM EXCLUDED.category
                """, UUID.randomUUID(), category, event.sourceId(), event.authorId(),
                event.content());
    }

    /** Latest 50 visible public-content signals from the past seven days. */
    public List<ContentSignal> recent() {
        return jdbc.query("""
                SELECT s.reference, s.category, s.created_at, s.source_type, s.source_id,
                       s.user_id, u.display_name,
                       CASE WHEN s.source_type = 'POST' THEN p.body ELSE c.body END AS body
                FROM content_safety_signals s
                JOIN users u ON u.id = s.user_id
                LEFT JOIN public_posts p ON s.source_type = 'POST' AND p.id = s.source_id
                LEFT JOIN public_comments c ON s.source_type = 'COMMENT' AND c.id = s.source_id
                LEFT JOIN public_posts cp ON s.source_type = 'COMMENT' AND cp.id = c.post_id
                WHERE s.created_at > now() - interval '7 days'
                  AND (
                      (s.source_type = 'POST' AND p.id IS NOT NULL
                       AND p.deleted_at IS NULL AND p.hidden_at IS NULL)
                      OR (s.source_type = 'COMMENT' AND c.id IS NOT NULL
                          AND c.deleted_at IS NULL AND c.hidden_at IS NULL
                          AND cp.id IS NOT NULL AND cp.deleted_at IS NULL AND cp.hidden_at IS NULL)
                  )
                ORDER BY s.created_at DESC, s.reference
                LIMIT 50
                """, (rs, rowNum) -> new ContentSignal(
                rs.getObject("reference", UUID.class),
                rs.getString("category"),
                instant(rs, "created_at"),
                rs.getString("source_type"),
                rs.getObject("source_id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getString("display_name"),
                ActivityText.snippet(rs.getString("body"))));
    }

    /** Signals reference no content; aging rows out bounds the table. */
    @Scheduled(initialDelay = 3600000, fixedDelay = 3600000)
    public void expire() {
        jdbc.update("DELETE FROM content_safety_signals WHERE created_at <= now() - interval '7 days'");
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
