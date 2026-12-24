package com.nexachat.admin;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.testutil.PostgresTestDatabase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.admin.controller.ModerationQueueController;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.ModerationQueueService;
/**
 * Unified moderation queue over real PostgreSQL: normalized source
 * projection, metadata-only summaries, source/status/assignee/date/overdue
 * filters, pagination clamps, no-store controller and staff auth boundary.
 */
class ModerationQueueTest {

    private static final AtomicInteger PHONE_SEQ = new AtomicInteger(0);

    private static PostgresTestDatabase database;
    private static JdbcTemplate jdbc;
    private static ModerationQueueService service;
    private static MockMvc mockMvc;
    private static UUID adminId;
    private static UUID moderatorId;
    private static UUID regularId;
    private static UUID conversationId;

    private Instant seedNow;
    private UUID safetyReportId;
    private UUID feedReportId;
    private UUID resolvedReportId;
    private UUID oldAlertId;
    private UUID freshAlertId;
    private UUID closedAlertId;
    private UUID contentPostOldRef;
    private UUID contentPostRef;
    private UUID contentCommentRef;
    private UUID hiddenPostRef;
    private UUID hiddenCommentRef;

    @BeforeAll
    static void startDatabase() {
        database = PostgresTestDatabase.create("moderation-queue");
        DataSource dataSource = database.dataSource();
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        service = new ModerationQueueService(jdbc);
        adminId = createUser("Queue Admin", "ADMIN");
        moderatorId = createUser("Queue Mod", "MODERATOR");
        regularId = createUser("Queue User", "USER");
        conversationId = jdbc.queryForObject("""
                INSERT INTO conversations (type, created_by) VALUES ('GROUP', ?) RETURNING id
                """, UUID.class, adminId);
        mockMvc = MockMvcBuilders.standaloneSetup(new ModerationQueueController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterAll
    static void stopDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @BeforeEach
    void seedQueue() {
        jdbc.update("DELETE FROM content_safety_signals");
        jdbc.update("DELETE FROM reports");
        jdbc.update("DELETE FROM message_alerts");
        jdbc.update("DELETE FROM account_notes");
        jdbc.update("DELETE FROM public_comments");
        jdbc.update("DELETE FROM public_posts");
        jdbc.update("DELETE FROM messages WHERE conversation_id = ?", conversationId);
        seedNow = Instant.now();

        safetyReportId = insertReport("MESSAGE", UUID.randomUUID(), "HARASSMENT", "OPEN",
                seedNow.minus(30, ChronoUnit.HOURS), moderatorId, "RAW SECRET SAFETY DETAILS",
                "RAW SECRET MESSAGE BODY");
        feedReportId = insertReport("POST", UUID.randomUUID(), "SPAM", "OPEN",
                seedNow.minus(150, ChronoUnit.MINUTES), null, "RAW SECRET FEED DETAILS",
                "RAW SECRET POST SNAPSHOT");
        resolvedReportId = insertReport("CONVERSATION", UUID.randomUUID(), "OTHER", "DISMISSED",
                seedNow.minus(50, ChronoUnit.HOURS), moderatorId, "RAW SECRET CLOSED DETAILS", null);

        oldAlertId = insertAlert("OPEN", "THREAT_VIOLENCE", "HIGH",
                seedNow.minus(30, ChronoUnit.HOURS), seedNow.minus(29, ChronoUnit.HOURS),
                adminId, "RAW SECRET ALERT SNIPPET");
        freshAlertId = insertAlert("ACKNOWLEDGED", "SCAM_PHISHING", "MEDIUM",
                seedNow.minus(1, ChronoUnit.HOURS), seedNow.minus(50, ChronoUnit.MINUTES),
                null, "RAW SECRET FRESH ALERT");
        closedAlertId = insertAlert("RESOLVED", "SELF_HARM", "CRITICAL",
                seedNow.minus(40, ChronoUnit.HOURS), seedNow.minus(39, ChronoUnit.HOURS),
                null, "RAW SECRET CLOSED ALERT");

        UUID oldPostId = insertPost(seedNow.minus(30, ChronoUnit.HOURS), null, "RAW SECRET OLD POST");
        contentPostOldRef = insertSignal("POST", oldPostId, "SCAM_PHISHING",
                seedNow.minus(30, ChronoUnit.HOURS));
        UUID postId = insertPost(seedNow.minus(5, ChronoUnit.HOURS), null, "RAW SECRET NEW POST");
        contentPostRef = insertSignal("POST", postId, "THREAT_VIOLENCE",
                seedNow.minus(5, ChronoUnit.HOURS));
        UUID commentId = insertComment(postId, seedNow.minus(1, ChronoUnit.HOURS), null,
                "RAW SECRET COMMENT");
        contentCommentRef = insertSignal("COMMENT", commentId, "HARASSMENT",
                seedNow.minus(1, ChronoUnit.HOURS));

        UUID hiddenPostId = insertPost(seedNow.minus(1, ChronoUnit.HOURS),
                seedNow.minus(30, ChronoUnit.MINUTES), "RAW SECRET HIDDEN POST");
        hiddenPostRef = insertSignal("POST", hiddenPostId, "SCAM_PHISHING",
                seedNow.minus(1, ChronoUnit.HOURS));
        UUID hiddenCommentId = insertComment(postId, seedNow.minus(1, ChronoUnit.HOURS),
                seedNow.minus(30, ChronoUnit.MINUTES), "RAW SECRET HIDDEN COMMENT");
        hiddenCommentRef = insertSignal("COMMENT", hiddenCommentId, "SCAM_PHISHING",
                seedNow.minus(1, ChronoUnit.HOURS));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void projectsAllSourcesWithNormalizedMetadataAndSafeSummaries() {
        var page = service.queue(null, null, null, false, null, null, null, 24, 0, 25);

        assertThat(page.total()).isEqualTo(9);
        assertThat(page.items()).hasSize(9);
        assertThat(page.hasMore()).isFalse();
        assertThat(page.items()).extracting(ModerationQueueService.QueueItem::source)
                .contains("SAFETY_REPORT", "FEED_REPORT", "ALERT", "CONTENT_SAFETY");
        assertThat(page.items()).extracting(ModerationQueueService.QueueItem::id)
                .doesNotContain(hiddenPostRef, hiddenCommentRef);

        // Newest-first ordering across the union.
        for (int i = 1; i < page.items().size(); i++) {
            assertThat(page.items().get(i - 1).createdAt())
                    .isAfterOrEqualTo(page.items().get(i).createdAt());
        }

        ModerationQueueService.QueueItem safety = item(page, "SAFETY_REPORT", safetyReportId);
        assertThat(safety.kind()).isEqualTo("MESSAGE");
        assertThat(safety.status()).isEqualTo("OPEN");
        assertThat(safety.category()).isEqualTo("HARASSMENT");
        assertThat(safety.assigneeId()).isEqualTo(moderatorId);
        assertThat(safety.assigneeName()).isEqualTo("Queue Mod");
        assertThat(safety.overdue()).isTrue();
        assertThat(safety.summary()).isEqualTo("MESSAGE report: HARASSMENT");

        ModerationQueueService.QueueItem feed = item(page, "FEED_REPORT", feedReportId);
        assertThat(feed.kind()).isEqualTo("POST");
        assertThat(feed.summary()).isEqualTo("POST report: SPAM");
        assertThat(feed.overdue()).isFalse();
        assertThat(feed.assigneeId()).isNull();

        ModerationQueueService.QueueItem alert = item(page, "ALERT", oldAlertId);
        assertThat(alert.kind()).isEqualTo("MESSAGE");
        assertThat(alert.severity()).isEqualTo("HIGH");
        assertThat(alert.category()).isEqualTo("THREAT_VIOLENCE");
        assertThat(alert.assigneeName()).isEqualTo("Queue Admin");
        assertThat(alert.overdue()).isTrue();
        assertThat(alert.summary()).isEqualTo("Alert: THREAT_VIOLENCE (HIGH)");
        assertThat(alert.updatedAt()).isAfter(alert.createdAt());

        ModerationQueueService.QueueItem signal = item(page, "CONTENT_SAFETY", contentPostRef);
        assertThat(signal.kind()).isEqualTo("POST");
        assertThat(signal.status()).isEqualTo("OPEN");
        assertThat(signal.summary()).isEqualTo("POST content signal: THREAT_VIOLENCE");
        assertThat(signal.assigneeId()).isNull();
        assertThat(signal.overdue()).isFalse();

        ModerationQueueService.QueueItem comment =
                item(page, "CONTENT_SAFETY", contentCommentRef);
        assertThat(comment.kind()).isEqualTo("COMMENT");
        assertThat(comment.category()).isEqualTo("HARASSMENT");

        // Closed rows are never overdue, even when old.
        assertThat(item(page, "ALERT", closedAlertId).overdue()).isFalse();
        assertThat(item(page, "SAFETY_REPORT", resolvedReportId).overdue()).isFalse();
        assertThat(item(page, "SAFETY_REPORT", resolvedReportId).status()).isEqualTo("DISMISSED");

        // No raw body, snippet, details or snapshot text crosses the summary field.
        for (ModerationQueueService.QueueItem entry : page.items()) {
            assertThat(entry.summary()).doesNotContain("RAW SECRET");
        }
    }

    @Test
    void filtersBySourceStatusAssigneeAndDate() {
        assertThat(service.queue(List.of("ALERT"), null, null, false, null, null, null, 24, 0, 25)
                .items()).extracting(ModerationQueueService.QueueItem::id)
                .containsExactlyInAnyOrder(oldAlertId, freshAlertId, closedAlertId);
        assertThat(service.queue(List.of("SAFETY_REPORT,FEED_REPORT"), null, null, false,
                null, null, null, 24, 0, 25).total()).isEqualTo(3);
        assertThat(service.queue(List.of("CONTENT_SAFETY"), null, null, false, null, null, null,
                24, 0, 25).total()).isEqualTo(3);

        assertThat(service.queue(null, "OPEN", null, false, null, null, null, 24, 0, 25).total())
                .isEqualTo(6);
        assertThat(service.queue(null, "DISMISSED", null, false, null, null, null, 24, 0, 25)
                .items()).extracting(ModerationQueueService.QueueItem::id)
                .containsExactly(resolvedReportId);
        assertThat(service.queue(null, "ACKNOWLEDGED", null, false, null, null, null, 24, 0, 25)
                .items()).extracting(ModerationQueueService.QueueItem::id)
                .containsExactly(freshAlertId);
        assertThat(service.queue(null, "RESOLVED", null, false, null, null, null, 24, 0, 25)
                .items()).extracting(ModerationQueueService.QueueItem::id)
                .containsExactly(closedAlertId);
        assertThat(service.queue(null, "REVIEWED", null, false, null, null, null, 24, 0, 25)
                .total()).isZero();

        assertThat(service.queue(null, null, adminId, false, null, null, null, 24, 0, 25)
                .items()).extracting(ModerationQueueService.QueueItem::id)
                .containsExactly(oldAlertId);
        assertThat(service.queue(null, null, moderatorId, false, null, null, null, 24, 0, 25)
                .total()).isEqualTo(2);
        var unassigned = service.queue(null, null, null, true, null, null, null, 24, 0, 25);
        assertThat(unassigned.total()).isEqualTo(6);
        assertThat(unassigned.items()).extracting(ModerationQueueService.QueueItem::assigneeId)
                .containsOnlyNulls();

        var dateRange = service.queue(null, null, null, false,
                seedNow.minus(35, ChronoUnit.HOURS), seedNow.minus(20, ChronoUnit.HOURS),
                null, 24, 0, 25);
        assertThat(dateRange.items()).extracting(ModerationQueueService.QueueItem::id)
                .containsExactlyInAnyOrder(safetyReportId, oldAlertId, contentPostOldRef);

        ApiException badSource = catchThrowableOfType(() -> service.queue(List.of("NOPE"), null,
                null, false, null, null, null, 24, 0, 25), ApiException.class);
        assertThat(badSource.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        ApiException badStatus = catchThrowableOfType(() -> service.queue(null, "BOGUS", null,
                false, null, null, null, 24, 0, 25), ApiException.class);
        assertThat(badStatus.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
    }

    @Test
    void appliesOverdueSlaAndClampsPagination() {
        var overdue = service.queue(null, null, null, false, null, null, true, 24, 0, 25);
        assertThat(overdue.items()).extracting(ModerationQueueService.QueueItem::id)
                .containsExactlyInAnyOrder(safetyReportId, oldAlertId, contentPostOldRef);

        var onTimeOrClosed = service.queue(null, null, null, false, null, null, false, 24, 0, 25);
        assertThat(onTimeOrClosed.total()).isEqualTo(6);

        // A 2h SLA also marks the 2.5h report and 5h post signal overdue.
        var shortSla = service.queue(null, null, null, false, null, null, true, 2, 0, 25);
        assertThat(shortSla.items()).extracting(ModerationQueueService.QueueItem::id)
                .contains(safetyReportId, oldAlertId, contentPostOldRef, feedReportId, contentPostRef);
        assertThat(shortSla.total()).isEqualTo(5);
        assertThat(shortSla.items()).allMatch(ModerationQueueService.QueueItem::overdue);

        var firstPage = service.queue(null, null, null, false, null, null, null, 24, 0, 3);
        assertThat(firstPage.page()).isZero();
        assertThat(firstPage.size()).isEqualTo(3);
        assertThat(firstPage.total()).isEqualTo(9);
        assertThat(firstPage.items()).hasSize(3);
        assertThat(firstPage.hasMore()).isTrue();
        var lastPage = service.queue(null, null, null, false, null, null, null, 24, 2, 3);
        assertThat(lastPage.items()).hasSize(3);
        assertThat(lastPage.hasMore()).isFalse();

        var clamped = service.queue(null, null, null, false, null, null, null, 24, -5, 1000);
        assertThat(clamped.page()).isZero();
        assertThat(clamped.size()).isEqualTo(100);
        var defaultSize = service.queue(null, null, null, false, null, null, null, 24, 0, 0);
        assertThat(defaultSize.size()).isEqualTo(25);
    }

    @Test
    void controllerReturnsNoStoreAppliesFiltersAndEnforcesStaffBoundary() throws Exception {
        signIn(moderatorId, "MODERATOR");
        mockMvc.perform(get("/api/v1/admin/moderation/queue")
                        .param("source", "ALERT")
                        .param("status", "OPEN")
                        .param("overdue", "true")
                        .param("slaHours", "24")
                        .param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(oldAlertId.toString()))
                .andExpect(jsonPath("$.items[0].source").value("ALERT"))
                .andExpect(jsonPath("$.items[0].overdue").value(true));

        mockMvc.perform(get("/api/v1/admin/moderation/queue").param("assignee", "ME"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        mockMvc.perform(get("/api/v1/admin/moderation/queue").param("assignee", "UNASSIGNED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(6));
        mockMvc.perform(get("/api/v1/admin/moderation/queue")
                        .param("assignee", moderatorId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(2));
        mockMvc.perform(get("/api/v1/admin/moderation/queue").param("assignee", "bogus"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mockMvc.perform(get("/api/v1/admin/moderation/queue").param("source", "UNKNOWN"))
                .andExpect(status().isBadRequest());

        SecurityContextHolder.clearContext();
        mockMvc.perform(get("/api/v1/admin/moderation/queue"))
                .andExpect(status().isUnauthorized());
        signIn(regularId, "USER");
        mockMvc.perform(get("/api/v1/admin/moderation/queue"))
                .andExpect(status().isForbidden());
    }

    private static ModerationQueueService.QueueItem item(
            AdminAuditService.Page<ModerationQueueService.QueueItem> page, String source, UUID id) {
        return page.items().stream()
                .filter(entry -> entry.source().equals(source) && entry.id().equals(id))
                .findFirst().orElseThrow();
    }

    private static UUID createUser(String displayName, String role) {
        return jdbc.queryForObject("""
                INSERT INTO users (phone, password_hash, display_name, role)
                VALUES (?, 'x', ?, ?) RETURNING id
                """, UUID.class, "+8490020" + String.format("%04d", PHONE_SEQ.incrementAndGet()),
                displayName, role);
    }

    private static UUID insertReport(String targetType, UUID targetId, String reason, String status,
                                     Instant createdAt, UUID assigneeId, String details,
                                     String snapshot) {
        return jdbc.queryForObject("""
                INSERT INTO reports (reporter_id, target_type, target_id, reason, details,
                                     message_snapshot, status, created_at, assignee_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, regularId, targetType, targetId, reason, details, snapshot,
                status, Timestamp.from(createdAt), assigneeId);
    }

    private static UUID insertAlert(String status, String category, String severity,
                                    Instant createdAt, Instant updatedAt, UUID assigneeId,
                                    String snippet) {
        UUID messageId = jdbc.queryForObject("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content)
                VALUES (?, ?, ?, 'TEXT', 'fixture message') RETURNING id
                """, UUID.class, conversationId, regularId, UUID.randomUUID());
        return jdbc.queryForObject("""
                INSERT INTO message_alerts
                    (message_id, conversation_id, sender_id, message_seq, category, severity,
                     matched_rule_ids, snippet, status, assignee_id, created_at, updated_at)
                VALUES (?, ?, ?, 1, ?, ?, '{}'::uuid[], ?, ?, ?, ?, ?) RETURNING id
                """, UUID.class, messageId, conversationId, regularId, category, severity,
                snippet, status, assigneeId, Timestamp.from(createdAt), Timestamp.from(updatedAt));
    }

    private static UUID insertPost(Instant createdAt, Instant hiddenAt, String body) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_posts (id, author_id, client_post_id, body, created_at, hidden_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, regularId, UUID.randomUUID(), body, Timestamp.from(createdAt),
                hiddenAt == null ? null : Timestamp.from(hiddenAt));
        return id;
    }

    private static UUID insertComment(UUID postId, Instant createdAt, Instant hiddenAt, String body) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_comments (id, post_id, author_id, client_comment_id, body,
                                             created_at, hidden_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, postId, regularId, UUID.randomUUID(), body, Timestamp.from(createdAt),
                hiddenAt == null ? null : Timestamp.from(hiddenAt));
        return id;
    }

    private static UUID insertSignal(String sourceType, UUID sourceId, String category,
                                     Instant createdAt) {
        UUID reference = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO content_safety_signals
                    (reference, source_type, source_id, user_id, category, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, reference, sourceType, sourceId, regularId, category, Timestamp.from(createdAt));
        return reference;
    }

    private static void signIn(UUID userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null,
                        List.of(() -> "ROLE_" + role)));
    }
}
