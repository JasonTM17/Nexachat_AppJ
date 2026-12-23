package com.nexachat.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.QuotaStore;
import com.nexachat.feed.ContentSafetyEvent;
import com.nexachat.feed.admin.AdminFeedService;
import com.nexachat.testutil.PostgresTestDatabase;
import com.nexachat.user.User;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Staff unhide restores a hidden feed row and hands a ContentSafetyEvent to
 * the existing after-commit listener so content whose signal was deleted at
 * hide time is scanned again; idempotent/blank unhide emits nothing.
 */
class FeedUnhideRescanTest {

    private static final AtomicInteger PHONE_SEQ = new AtomicInteger(0);

    private static PostgresTestDatabase database;
    private static JdbcTemplate jdbc;
    private static UUID adminId;
    private static UUID authorId;

    private List<Object> events;
    private AdminFeedService service;

    @BeforeAll
    static void startDatabase() {
        database = PostgresTestDatabase.create("feed-unhide-rescan");
        DataSource dataSource = database.dataSource();
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        adminId = createUser("Unhide Admin", "ADMIN");
        authorId = createUser("Unhide Author", "USER");
    }

    @AfterAll
    static void stopDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE admin_audit_log");
        jdbc.update("DELETE FROM public_comments");
        jdbc.update("DELETE FROM public_posts");
        events = new ArrayList<>();
        ApplicationEventPublisher publisher = events::add;
        service = new AdminFeedService(jdbc, new AdminAuditService(jdbc, new ObjectMapper()),
                mock(QuotaStore.class), new AdminAuthorityService(jdbc), publisher);
    }

    @Test
    void unhidePostPublishesOneContentSafetyEventAndAuditsOnlyOnChange() {
        UUID postId = insertPost("SCAM public post body", Instant.now());
        jdbc.update("UPDATE public_posts SET hidden_at = now(), hidden_by = ?, hidden_reason = 'probe' WHERE id = ?",
                adminId, postId);

        service.unhidePost(adminId, User.Role.ADMIN, postId, "restored on appeal", "127.0.0.1");

        assertThat(jdbc.queryForObject("SELECT hidden_at FROM public_posts WHERE id = ?",
                Timestamp.class, postId)).isNull();
        assertThat(events).hasSize(1);
        ContentSafetyEvent event = (ContentSafetyEvent) events.getFirst();
        assertThat(event.sourceType()).isEqualTo(ContentSafetyEvent.SourceType.POST);
        assertThat(event.sourceId()).isEqualTo(postId);
        assertThat(event.authorId()).isEqualTo(authorId);
        assertThat(event.content()).isEqualTo("SCAM public post body");
        assertThat(auditCount("FEED_POST_UNHIDE", postId)).isEqualTo(1);

        // Idempotent unhide: already visible, no second audit or event.
        service.unhidePost(adminId, User.Role.ADMIN, postId, null, "127.0.0.1");
        assertThat(events).hasSize(1);
        assertThat(auditCount("FEED_POST_UNHIDE", postId)).isEqualTo(1);
    }

    @Test
    void unhideCommentRestoresCountAndPublishesContentSafetyEvent() {
        UUID postId = insertPost("host post", Instant.now());
        UUID commentId = insertComment(postId, "SCAM comment body", Instant.now());
        jdbc.update("UPDATE public_posts SET comment_count = 0 WHERE id = ?", postId);
        jdbc.update("UPDATE public_comments SET hidden_at = now(), hidden_by = ?, hidden_reason = 'probe' WHERE id = ?",
                adminId, commentId);

        service.unhideComment(adminId, User.Role.MODERATOR, commentId, "restored", "127.0.0.1");

        assertThat(jdbc.queryForObject("SELECT comment_count FROM public_posts WHERE id = ?",
                Integer.class, postId)).isEqualTo(1);
        assertThat(events).hasSize(1);
        ContentSafetyEvent event = (ContentSafetyEvent) events.getFirst();
        assertThat(event.sourceType()).isEqualTo(ContentSafetyEvent.SourceType.COMMENT);
        assertThat(event.sourceId()).isEqualTo(commentId);
        assertThat(event.authorId()).isEqualTo(authorId);
        assertThat(event.content()).isEqualTo("SCAM comment body");
        assertThat(auditCount("FEED_COMMENT_UNHIDE", commentId)).isEqualTo(1);

        service.unhideComment(adminId, User.Role.MODERATOR, commentId, null, "127.0.0.1");
        assertThat(events).hasSize(1);
        assertThat(auditCount("FEED_COMMENT_UNHIDE", commentId)).isEqualTo(1);
    }

    @Test
    void unhideOfBlankPostDoesNotPublishOrQueueAScan() {
        UUID imageId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_images (id, owner_id, storage_key, mime_type, size_bytes)
                VALUES (?, ?, ?, 'image/png', 1)
                """, imageId, authorId, "unhide-rescan-" + imageId);
        UUID postId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_posts (id, author_id, client_post_id, body, image_id, created_at, hidden_at)
                VALUES (?, ?, ?, NULL, ?, now(), now())
                """, postId, authorId, UUID.randomUUID(), imageId);

        service.unhidePost(adminId, User.Role.ADMIN, postId, "image only", "127.0.0.1");

        assertThat(events).isEmpty();
        assertThat(auditCount("FEED_POST_UNHIDE", postId)).isEqualTo(1);
    }

    private static UUID createUser(String displayName, String role) {
        return jdbc.queryForObject("""
                INSERT INTO users (phone, password_hash, display_name, role)
                VALUES (?, 'x', ?, ?) RETURNING id
                """, UUID.class, "+8490010" + String.format("%04d", PHONE_SEQ.incrementAndGet()),
                displayName, role);
    }

    private static UUID insertPost(String body, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_posts (id, author_id, client_post_id, body, created_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, authorId, UUID.randomUUID(), body, Timestamp.from(createdAt));
        return id;
    }

    private static UUID insertComment(UUID postId, String body, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_comments (id, post_id, author_id, client_comment_id, body, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, postId, authorId, UUID.randomUUID(), body, Timestamp.from(createdAt));
        return id;
    }

    private static int auditCount(String action, UUID targetId) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE action = ? AND target_id = ?
                """, Integer.class, action, targetId.toString());
        return count == null ? 0 : count;
    }
}
