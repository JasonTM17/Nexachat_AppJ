package com.nexachat.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.feed.event.ContentSafetyEvent;
import com.nexachat.feed.admin.service.AdminFeedService;
import com.nexachat.testutil.PostgresTestDatabase;
import com.nexachat.user.entity.User;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.admin.listener.ContentSafetyScanListener;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.admin.support.ContentSafetyScanQueue;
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
    void unhidePostRePublishesLiveCommentRescanEventsAndSkipsHiddenDeletedBlank() {
        UUID postId = insertPost("host post", Instant.now());
        Instant now = Instant.now();
        UUID liveComment = insertComment(postId, "SCAM comment body", now.minus(2, ChronoUnit.MINUTES));
        insertContentSignal("POST", postId, "SCAM_PHISHING");
        insertContentSignal("COMMENT", liveComment, "SCAM_PHISHING");
        UUID hiddenComment = insertComment(postId, "hidden flagged comment", now.minus(1, ChronoUnit.MINUTES));
        jdbc.update("UPDATE public_comments SET hidden_at = now() WHERE id = ?", hiddenComment);
        UUID deletedComment = insertComment(postId, "deleted flagged comment", now.minus(30, ChronoUnit.SECONDS));
        jdbc.update("UPDATE public_comments SET deleted_at = now() WHERE id = ?", deletedComment);
        UUID blankComment = insertComment(postId, "   ", now);

        service.hidePost(adminId, User.Role.ADMIN, postId, "hide probe", "127.0.0.1");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM content_safety_signals WHERE source_id IN (?, ?)",
                Integer.class, postId, liveComment)).isZero();
        assertThat(events).isEmpty();

        service.unhidePost(adminId, User.Role.ADMIN, postId, "restored", "127.0.0.1");

        assertThat(events).hasSize(2);
        ContentSafetyEvent postEvent = (ContentSafetyEvent) events.get(0);
        assertThat(postEvent.sourceType()).isEqualTo(ContentSafetyEvent.SourceType.POST);
        assertThat(postEvent.sourceId()).isEqualTo(postId);
        ContentSafetyEvent commentEvent = (ContentSafetyEvent) events.get(1);
        assertThat(commentEvent.sourceType()).isEqualTo(ContentSafetyEvent.SourceType.COMMENT);
        assertThat(commentEvent.sourceId()).isEqualTo(liveComment);
        assertThat(commentEvent.authorId()).isEqualTo(authorId);
        assertThat(commentEvent.content()).isEqualTo("SCAM comment body");
        assertThat(events).extracting(event -> ((ContentSafetyEvent) event).sourceId())
                .doesNotContain(hiddenComment, deletedComment, blankComment);
        assertThat(auditCount("FEED_POST_HIDE", postId)).isEqualTo(1);
        assertThat(auditCount("FEED_POST_UNHIDE", postId)).isEqualTo(1);

        // Idempotent unhide: already visible, no duplicate comment rescans.
        service.unhidePost(adminId, User.Role.ADMIN, postId, null, "127.0.0.1");
        assertThat(events).hasSize(2);
        assertThat(auditCount("FEED_POST_UNHIDE", postId)).isEqualTo(1);
    }

    @Test
    void unhidePostDeliversPostAndCommentEventsToContentSafetyListener() {
        UUID postId = insertPost("host post", Instant.now());
        UUID commentId = insertComment(postId, "SCAM comment for listener", Instant.now());
        jdbc.update("UPDATE public_posts SET hidden_at = now() WHERE id = ?", postId);
        ContentSafetyScanQueue queue = mock(ContentSafetyScanQueue.class);
        when(queue.enqueue(any())).thenReturn(true);
        ContentSafetyScanListener listener = new ContentSafetyScanListener(queue);
        AdminFeedService wired = new AdminFeedService(jdbc, new AdminAuditService(jdbc, new ObjectMapper()),
                mock(QuotaStore.class), new AdminAuthorityService(jdbc),
                event -> listener.onContentChanged((ContentSafetyEvent) event));

        wired.unhidePost(adminId, User.Role.ADMIN, postId, "restore for scan", "127.0.0.1");

        ArgumentCaptor<ContentSafetyEvent> enqueued = ArgumentCaptor.forClass(ContentSafetyEvent.class);
        verify(queue, times(2)).enqueue(enqueued.capture());
        assertThat(enqueued.getAllValues())
                .extracting(ContentSafetyEvent::sourceType, ContentSafetyEvent::sourceId)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(ContentSafetyEvent.SourceType.POST, postId),
                        org.assertj.core.groups.Tuple.tuple(ContentSafetyEvent.SourceType.COMMENT, commentId));
    }

    @Test
    void unhidePostCommentRescanIsBoundedToNewestLiveComments() {
        UUID postId = insertPost("busy host post", Instant.now());
        jdbc.update("UPDATE public_posts SET hidden_at = now() WHERE id = ?", postId);
        Instant base = Instant.now();
        List<UUID> commentIds = new ArrayList<>();
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < 205; i++) {
            UUID id = UUID.randomUUID();
            commentIds.add(id);
            rows.add(new Object[]{id, postId, authorId, UUID.randomUUID(), "comment " + i,
                    Timestamp.from(base.plusSeconds(i))});
        }
        jdbc.batchUpdate("""
                INSERT INTO public_comments (id, post_id, author_id, client_comment_id, body, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, rows);

        service.unhidePost(adminId, User.Role.ADMIN, postId, "bounded restore", "127.0.0.1");

        assertThat(events).hasSize(1 + 200);
        List<UUID> rescannedComments = events.stream()
                .filter(event -> ((ContentSafetyEvent) event).sourceType() == ContentSafetyEvent.SourceType.COMMENT)
                .map(event -> ((ContentSafetyEvent) event).sourceId())
                .toList();
        assertThat(rescannedComments).hasSize(200);
        assertThat(rescannedComments).containsAll(commentIds.subList(5, 205));
        assertThat(rescannedComments).doesNotContainAnyElementsOf(commentIds.subList(0, 5));

        service.unhidePost(adminId, User.Role.ADMIN, postId, null, "127.0.0.1");
        assertThat(events).hasSize(1 + 200);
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

    private static void insertContentSignal(String sourceType, UUID sourceId, String category) {
        jdbc.update("""
                INSERT INTO content_safety_signals
                    (reference, source_type, source_id, user_id, category)
                VALUES (?, ?, ?, ?, ?)
                """, UUID.randomUUID(), sourceType, sourceId, authorId, category);
    }

    private static int auditCount(String action, UUID targetId) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE action = ? AND target_id = ?
                """, Integer.class, action, targetId.toString());
        return count == null ? 0 : count;
    }
}
