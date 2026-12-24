package com.nexachat.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.feed.event.ContentSafetyEvent;
import com.nexachat.testutil.PostgresTestDatabase;
import com.nexachat.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.controller.ContentSafetyRescanController;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.admin.service.ContentSafetyRescanService;
import com.nexachat.admin.support.AlertScanQueue;
import com.nexachat.admin.support.ContentSafetyScanQueue;
/**
 * Content-safety rescan endpoint: staff auth boundary, target/reason
 * validation, queue hand-off to the existing scan pipelines, and audit.
 */
class ContentSafetyRescanTest {

    private static final AtomicInteger PHONE_SEQ = new AtomicInteger(0);

    private static PostgresTestDatabase database;
    private static JdbcTemplate jdbc;
    private static ContentSafetyScanQueue contentQueue;
    private static AlertScanQueue alertQueue;
    private static QuotaStore quotaStore;
    private static ContentSafetyRescanService service;
    private static MockMvc mockMvc;
    private static UUID adminId;
    private static UUID moderatorId;
    private static UUID regularId;
    private static UUID auditorId;
    private static UUID supportId;
    private static UUID postId;
    private static UUID hiddenPostId;
    private static UUID deletedPostId;
    private static UUID imageOnlyPostId;
    private static UUID commentId;
    private static UUID hiddenCommentId;
    private static UUID deletedCommentId;
    private static UUID messageId;
    private static UUID deletedMessageId;
    private static UUID suppressedMessageId;
    private static UUID systemMessageId;
    private static UUID e2eeMessageId;
    private static UUID optedOutMessageId;
    private static UUID conversationId;
    private static UUID optOutConversationId;

    @BeforeAll
    static void startDatabase() {
        database = PostgresTestDatabase.create("content-rescan");
        DataSource dataSource = database.dataSource();
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        contentQueue = mock(ContentSafetyScanQueue.class);
        alertQueue = mock(AlertScanQueue.class);
        quotaStore = mock(QuotaStore.class);
        AdminProperties enabled = new AdminProperties(null, null, null, null);
        AdminAuditService audit = new AdminAuditService(jdbc, new ObjectMapper());
        service = new ContentSafetyRescanService(jdbc, contentQueue, alertQueue, audit, enabled,
                new AdminAuthorityService(jdbc), quotaStore);
        ClientIpResolver ipResolver = mock(ClientIpResolver.class);
        when(ipResolver.rateLimitClientIp(any(HttpServletRequest.class))).thenReturn("127.0.0.1");
        mockMvc = MockMvcBuilders
                .standaloneSetup(new ContentSafetyRescanController(service, ipResolver))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        adminId = createUser("Rescan Admin", "ADMIN");
        moderatorId = createUser("Rescan Mod", "MODERATOR");
        regularId = createUser("Rescan User", "USER");
        auditorId = createUser("Rescan Auditor", "AUDITOR");
        supportId = createUser("Rescan Support", "SUPPORT");
        conversationId = createConversation("GROUP", null, false);
        optOutConversationId = createConversation("GROUP", null, false);

        Instant now = Instant.now();
        postId = insertPost(regularId, "SCAM public post", null, null, null, now);
        hiddenPostId = insertPost(regularId, "hidden post", null, now, null, now);
        deletedPostId = insertPost(regularId, "deleted post", null, null, now, now);
        UUID imageId = jdbc.queryForObject("""
                INSERT INTO public_images (id, owner_id, storage_key, mime_type, size_bytes, created_at)
                VALUES (?, ?, ?, 'image/png', 1, now()) RETURNING id
                """, UUID.class, UUID.randomUUID(), regularId, "rescan-test-image-" + UUID.randomUUID());
        imageOnlyPostId = insertPost(regularId, null, imageId, null, null, now);

        commentId = insertComment(postId, "SCAM comment", null, null, now);
        hiddenCommentId = insertComment(postId, "hidden comment", now, null, now);
        deletedCommentId = insertComment(postId, "deleted comment", null, now, now);

        messageId = insertMessage(conversationId, regularId, "TEXT", "send me the code 482913",
                null, false, now);
        deletedMessageId = insertMessage(conversationId, regularId, "TEXT", "deleted message",
                now, false, now);
        suppressedMessageId = insertMessage(conversationId, regularId, "TEXT", "suppressed",
                null, true, now);
        systemMessageId = insertMessage(conversationId, regularId, "SYSTEM", "system text",
                null, false, now);
        UUID e2eeConversationId = createConversation("DIRECT", "rescan-e2ee-" + UUID.randomUUID(), true);
        e2eeMessageId = insertMessage(e2eeConversationId, regularId, "TEXT", "e2ee plaintext",
                null, false, now);
        jdbc.update("""
                INSERT INTO conversation_ai_opt_outs (conversation_id, user_id) VALUES (?, ?)
                """, optOutConversationId, regularId);
        optedOutMessageId = insertMessage(optOutConversationId, regularId, "TEXT", "opted out",
                null, false, now);
    }

    @AfterAll
    static void stopDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @BeforeEach
    void resetMocksAndAudit() {
        reset(contentQueue, alertQueue, quotaStore);
        when(contentQueue.enqueue(any())).thenReturn(true);
        when(alertQueue.enqueue(any())).thenReturn(true);
        when(quotaStore.tryConsume(anyString(), anyLong(), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(true, 0));
        jdbc.execute("TRUNCATE admin_audit_log");
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void rejectsAnonymousAndNonStaffCallers() throws Exception {
        String body = payload("POST", postId, "staff check");
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        signIn(regularId, "USER");
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        // Read-only staff roles are not rescan operators even if they pass
        // the outer Bearer filter's staff check.
        signIn(auditorId, "AUDITOR");
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        signIn(supportId, "SUPPORT");
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        verifyNoInteractions(contentQueue, alertQueue);
        assertThat(auditCount()).isZero();

        signIn(moderatorId, "MODERATOR");
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
    }

    @Test
    void rejectsDemotedSuspendedAndRateLimitedActorsBeforeQueueingOrAudit() {
        // A stale MODERATOR claim whose live row is a plain user is refused.
        ApiException demoted = catchThrowableOfType(
                () -> service.rescan("POST", postId, "stale role probe", regularId,
                        User.Role.MODERATOR, "127.0.0.1"), ApiException.class);
        assertThat(demoted.getCode()).isEqualTo(ApiErrorCode.NOT_ADMIN);

        // A suspended moderator is refused by the live actor lock.
        UUID suspendedId = createUser("Rescan Suspended", "MODERATOR");
        jdbc.update("UPDATE users SET suspended_at = now() WHERE id = ?", suspendedId);
        ApiException suspended = catchThrowableOfType(
                () -> service.rescan("POST", postId, "suspended probe", suspendedId,
                        User.Role.MODERATOR, "127.0.0.1"), ApiException.class);
        assertThat(suspended.getCode()).isEqualTo(ApiErrorCode.FORBIDDEN);

        // Durable quota refusal returns 429 without enqueueing or auditing.
        when(quotaStore.tryConsume(anyString(), anyLong(), any(Duration.class)))
                .thenReturn(new RateLimitService.Consumption(false, 17));
        ApiException limited = catchThrowableOfType(
                () -> service.rescan("POST", postId, "quota probe", moderatorId,
                        User.Role.MODERATOR, "127.0.0.1"), ApiException.class);
        assertThat(limited.getCode()).isEqualTo(ApiErrorCode.RATE_LIMITED);
        assertThat(limited.getDetails()).containsEntry("retryAfterSeconds", 17L);

        verifyNoInteractions(contentQueue, alertQueue);
        assertThat(auditCount()).isZero();
    }

    @Test
    void rejectsMissingReasonBadTypesAndIneligibleTargets() throws Exception {
        signIn(moderatorId, "MODERATOR");

        // Reason validation.
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetType\":\"POST\",\"targetId\":\"" + postId + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("POST", postId, "   ")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("POST", postId, "x".repeat(501))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetType\":\"POST\",\"targetId\":\"" + postId
                                + "\",\"reason\":\"bad\\u0000reason\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // Unsupported / unknown target types.
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("NOTE", UUID.randomUUID(), "note rescan")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("STORY", UUID.randomUUID(), "unknown type")))
                .andExpect(status().isBadRequest());

        // Missing targets.
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("POST", UUID.randomUUID(), "missing post")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("POST_NOT_FOUND"));
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("COMMENT", UUID.randomUUID(), "missing comment")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("COMMENT_NOT_FOUND"));
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("MESSAGE", UUID.randomUUID(), "missing message")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("MESSAGE_NOT_FOUND"));

        // Ineligible public content.
        for (UUID target : List.of(hiddenPostId, deletedPostId, imageOnlyPostId)) {
            mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload("POST", target, "ineligible post")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }
        for (UUID target : List.of(hiddenCommentId, deletedCommentId)) {
            mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload("COMMENT", target, "ineligible comment")))
                    .andExpect(status().isBadRequest());
        }
        for (UUID target : List.of(deletedMessageId, suppressedMessageId, systemMessageId,
                e2eeMessageId, optedOutMessageId)) {
            mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload("MESSAGE", target, "ineligible message")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }

        verifyNoInteractions(contentQueue, alertQueue);
        assertThat(auditCount()).isZero();
    }

    @Test
    void queuesPostCommentAndMessageRescansAndAuditsEach() throws Exception {
        signIn(moderatorId, "MODERATOR");
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("post", postId, "  rescan public post  ")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.targetType").value("POST"))
                .andExpect(jsonPath("$.targetId").value(postId.toString()));
        ArgumentCaptor<ContentSafetyEvent> postEvent = ArgumentCaptor.forClass(ContentSafetyEvent.class);
        verify(contentQueue).enqueue(postEvent.capture());
        assertThat(postEvent.getValue().sourceType()).isEqualTo(ContentSafetyEvent.SourceType.POST);
        assertThat(postEvent.getValue().sourceId()).isEqualTo(postId);
        assertThat(postEvent.getValue().authorId()).isEqualTo(regularId);
        assertThat(postEvent.getValue().content()).isEqualTo("SCAM public post");
        assertAudit("POST", postId, moderatorId, "rescan public post");

        signIn(adminId, "ADMIN");
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("COMMENT", commentId, "comment rescan")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.targetType").value("COMMENT"));
        ArgumentCaptor<ContentSafetyEvent> commentEvent = ArgumentCaptor.forClass(ContentSafetyEvent.class);
        verify(contentQueue, org.mockito.Mockito.times(2)).enqueue(commentEvent.capture());
        ContentSafetyEvent secondEvent = commentEvent.getAllValues().get(1);
        assertThat(secondEvent.sourceType()).isEqualTo(ContentSafetyEvent.SourceType.COMMENT);
        assertThat(secondEvent.sourceId()).isEqualTo(commentId);
        assertThat(secondEvent.authorId()).isEqualTo(regularId);
        assertThat(secondEvent.content()).isEqualTo("SCAM comment");
        assertAudit("COMMENT", commentId, adminId, "comment rescan");

        signIn(moderatorId, "MODERATOR");
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("MESSAGE", messageId, "message rescan")))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.targetType").value("MESSAGE"));
        ArgumentCaptor<AlertScanQueue.ScanTask> task = ArgumentCaptor.forClass(AlertScanQueue.ScanTask.class);
        verify(alertQueue).enqueue(task.capture());
        assertThat(task.getValue().messageId()).isEqualTo(messageId);
        assertThat(task.getValue().conversationId()).isEqualTo(conversationId);
        assertThat(task.getValue().senderId()).isEqualTo(regularId);
        assertThat(task.getValue().seq()).isEqualTo(jdbc.queryForObject(
                "SELECT seq FROM messages WHERE id = ?", Long.class, messageId));
        assertThat(task.getValue().content()).isEqualTo("send me the code 482913");
        assertThat(task.getValue().rescan()).isTrue();
        assertAudit("MESSAGE", messageId, moderatorId, "message rescan");
        verify(contentQueue, org.mockito.Mockito.times(2)).enqueue(any());
        assertThat(auditCount()).isEqualTo(3);
    }

    @Test
    void reportsBusyQueueAndDisabledPipelineWithoutAudit() throws Exception {
        signIn(moderatorId, "MODERATOR");
        when(contentQueue.enqueue(any())).thenReturn(false);
        mockMvc.perform(post("/api/v1/admin/content-safety/rescan")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload("POST", postId, "queue full probe")))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
        verify(contentQueue).enqueue(any());
        verify(alertQueue, never()).enqueue(any());
        assertThat(auditCount()).isZero();

        AdminProperties disabled = new AdminProperties(null,
                new AdminProperties.Alerts(false, false, 100, 4, 500, 120, 3, 10, null, true), null, null);
        ContentSafetyRescanService muted = new ContentSafetyRescanService(jdbc, contentQueue,
                alertQueue, new AdminAuditService(jdbc, new ObjectMapper()), disabled,
                new AdminAuthorityService(jdbc), quotaStore);
        reset(contentQueue, alertQueue);
        ApiException failure = catchThrowableOfType(() -> muted.rescan("POST", postId,
                "disabled probe", moderatorId, User.Role.MODERATOR, "127.0.0.1"), ApiException.class);
        assertThat(failure).isNotNull();
        assertThat(failure.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);
        verifyNoInteractions(contentQueue, alertQueue);
        assertThat(auditCount()).isZero();
    }

    private static void assertAudit(String targetType, UUID targetId, UUID actorId, String reason) {
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT actor_id, actor_role, action, target_type, target_id, reason
                FROM admin_audit_log
                WHERE action = 'CONTENT_SAFETY_RESCAN' AND target_type = ? AND target_id = ?
                ORDER BY id DESC LIMIT 1
                """, targetType, targetId.toString());
        assertThat(row.get("actor_id")).isEqualTo(actorId);
        assertThat(row.get("action")).isEqualTo("CONTENT_SAFETY_RESCAN");
        assertThat(row.get("reason")).isEqualTo(reason);
    }

    private static int auditCount() {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM admin_audit_log WHERE action = 'CONTENT_SAFETY_RESCAN'",
                Integer.class);
        return count == null ? 0 : count;
    }

    private static String payload(String targetType, UUID targetId, String reason) throws Exception {
        return new ObjectMapper().writeValueAsString(Map.of(
                "targetType", targetType,
                "targetId", targetId.toString(),
                "reason", reason));
    }

    private static UUID createUser(String displayName, String role) {
        return jdbc.queryForObject("""
                INSERT INTO users (phone, password_hash, display_name, role)
                VALUES (?, 'x', ?, ?) RETURNING id
                """, UUID.class, "+8490030" + String.format("%04d", PHONE_SEQ.incrementAndGet()),
                displayName, role);
    }

    private static UUID createConversation(String type, String directKey, boolean e2ee) {
        return jdbc.queryForObject("""
                INSERT INTO conversations (type, direct_key, created_by, e2ee_enabled)
                VALUES (?, ?, ?, ?) RETURNING id
                """, UUID.class, type, directKey, adminId, e2ee);
    }

    private static UUID insertPost(UUID authorId, String body, UUID imageId, Instant hiddenAt,
                                   Instant deletedAt, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_posts (id, author_id, client_post_id, body, image_id,
                                          created_at, hidden_at, deleted_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, id, authorId, UUID.randomUUID(), body, imageId, Timestamp.from(createdAt),
                hiddenAt == null ? null : Timestamp.from(hiddenAt),
                deletedAt == null ? null : Timestamp.from(deletedAt));
        return id;
    }

    private static UUID insertComment(UUID postId, String body, Instant hiddenAt,
                                      Instant deletedAt, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public_comments (id, post_id, author_id, client_comment_id, body,
                                             created_at, hidden_at, deleted_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, id, postId, regularId, UUID.randomUUID(), body, Timestamp.from(createdAt),
                hiddenAt == null ? null : Timestamp.from(hiddenAt),
                deletedAt == null ? null : Timestamp.from(deletedAt));
        return id;
    }

    private static UUID insertMessage(UUID conversationId, UUID senderId, String type,
                                      String content, Instant deletedAt, boolean suppressed,
                                      Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type,
                                      content, created_at, deleted_at, peer_suppressed)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, conversationId, senderId, UUID.randomUUID(), type, content,
                Timestamp.from(createdAt), deletedAt == null ? null : Timestamp.from(deletedAt),
                suppressed);
        return id;
    }

    private static void signIn(UUID userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null,
                        List.of(() -> "ROLE_" + role)));
    }
}
