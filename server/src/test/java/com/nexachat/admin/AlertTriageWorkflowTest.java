package com.nexachat.admin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.config.support.ClientIpResolver;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.testutil.PostgresTestDatabase;
import com.nexachat.user.entity.User;
import jakarta.servlet.http.HttpServletRequest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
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
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.controller.AlertController;
import com.nexachat.admin.repository.AlertRepository;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.admin.repository.ContentSafetySignalRepository;
import com.nexachat.admin.repository.SafetySignalRepository;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminAuthorityService;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.admin.service.AdminUserService;
import com.nexachat.admin.service.AlertService;
/**
 * Alert triage completion against real PostgreSQL: date-range filtering,
 * staff assignee picker + revision-guarded assignment/unassignment, required
 * transition reasons persisted to resolution_reason, and note author names.
 */
class AlertTriageWorkflowTest {

    private static PostgresTestDatabase database;
    private static JdbcTemplate jdbc;
    private static MockMvc mockMvc;
    private static AlertService alertService;
    private static AdminProperties properties;
    private static UUID adminId;
    private static UUID moderatorId;
    private static UUID regularId;
    private static UUID suspendedStaffId;
    private static UUID conversationId;

    @BeforeAll
    static void startDatabase() {
        database = PostgresTestDatabase.create("alert-triage");
        DataSource dataSource = database.dataSource();
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .load()
                .migrate();
        jdbc = new JdbcTemplate(dataSource);
        properties = new AdminProperties(null, null, null, null);
        adminId = createUser("Triage Admin", "ADMIN");
        moderatorId = createUser("Triage Mod", "MODERATOR");
        regularId = createUser("Regular User", "USER");
        suspendedStaffId = createUser("Suspended Mod", "MODERATOR");
        jdbc.update("UPDATE users SET suspended_at = now(), suspended_reason = 'test hold' WHERE id = ?",
                suspendedStaffId);
        conversationId = jdbc.queryForObject("""
                INSERT INTO conversations (type, created_by) VALUES ('GROUP', ?) RETURNING id
                """, UUID.class, adminId);

        AlertRepository alertRepository = new AlertRepository(jdbc);
        AdminAuditService auditService = new AdminAuditService(jdbc, new ObjectMapper());
        com.nexachat.auth.support.QuotaStore quotaStore = mock(com.nexachat.auth.support.QuotaStore.class);
        when(quotaStore.tryConsume(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenReturn(new com.nexachat.auth.service.RateLimitService.Consumption(true, 0));
        alertService = new AlertService(alertRepository,
                new AlertRuleRepository(jdbc, properties), auditService, mock(AdminUserService.class),
                mock(ConversationRepository.class), jdbc, properties,
                new AdminAuthorityService(jdbc), quotaStore);
        ClientIpResolver ipResolver = mock(ClientIpResolver.class);
        when(ipResolver.rateLimitClientIp(any(HttpServletRequest.class))).thenReturn("127.0.0.1");
        mockMvc = MockMvcBuilders
                .standaloneSetup(new AlertController(alertService, mock(AdminStepUpService.class), ipResolver,
                        new SafetySignalRepository(jdbc), new ContentSafetySignalRepository(jdbc),
                        properties))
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
    void cleanState() {
        jdbc.update("DELETE FROM alert_notes");
        jdbc.update("DELETE FROM message_alerts");
        jdbc.update("DELETE FROM messages WHERE conversation_id = ?", conversationId);
        jdbc.execute("TRUNCATE admin_audit_log");
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void dateRangeFilterSelectsAlertsBetweenIsoInstants() throws Exception {
        Instant now = Instant.now();
        UUID oldAlert = seedAlert("OPEN", now.minus(5, ChronoUnit.DAYS), "old snippet");
        UUID middleAlert = seedAlert("OPEN", now.minus(2, ChronoUnit.DAYS), "middle snippet");
        UUID freshAlert = seedAlert("OPEN", now.minus(5, ChronoUnit.MINUTES), "fresh snippet");
        signIn(adminId, "ADMIN");

        String from = now.minus(4, ChronoUnit.DAYS).toString();
        String to = now.minus(1, ChronoUnit.DAYS).toString();
        mockMvc.perform(get("/api/v1/admin/alerts")
                        .param("from", from)
                        .param("to", to))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(middleAlert.toString()));

        mockMvc.perform(get("/api/v1/admin/alerts").param("from", now.minus(1, ChronoUnit.DAYS).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(freshAlert.toString()));

        mockMvc.perform(get("/api/v1/admin/alerts").param("to", now.minus(4, ChronoUnit.DAYS).toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(oldAlert.toString()));
    }

    @Test
    void assigneeFilterAppliesServerSideToPagesAndTotals() throws Exception {
        Instant now = Instant.now();
        UUID mineFirst = seedAlert("OPEN", now.minusSeconds(50), "mine 1", adminId);
        UUID mineSecond = seedAlert("OPEN", now.minusSeconds(40), "mine 2", adminId);
        UUID mineThird = seedAlert("OPEN", now.minusSeconds(30), "mine 3", adminId);
        UUID moderatorAlert = seedAlert("OPEN", now.minusSeconds(20), "mod", moderatorId);
        UUID unassignedAlert = seedAlert("OPEN", now.minusSeconds(10), "open", null);
        signIn(adminId, "ADMIN");

        // ME resolves to the signed-in actor and only counts matching rows.
        mockMvc.perform(get("/api/v1/admin/alerts")
                        .param("assignee", "ME").param("size", "2").param("page", "0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value(mineThird.toString()))
                .andExpect(jsonPath("$.items[1].id").value(mineSecond.toString()));
        mockMvc.perform(get("/api/v1/admin/alerts")
                        .param("assignee", "ME").param("size", "2").param("page", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value(mineFirst.toString()));
        mockMvc.perform(get("/api/v1/admin/alerts").param("assignee", "me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3));

        // UNASSIGNED is trimmed and case-insensitive like the moderation queue.
        mockMvc.perform(get("/api/v1/admin/alerts").param("assignee", " unassigned "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(unassignedAlert.toString()));

        // A canonical staff UUID filters to that assignee.
        mockMvc.perform(get("/api/v1/admin/alerts").param("assignee", moderatorId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(moderatorAlert.toString()));

        // Blank means no filter; malformed or non-canonical values are rejected.
        mockMvc.perform(get("/api/v1/admin/alerts").param("assignee", " "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(5));
        for (String invalid : List.of("nobody", "{" + adminId + "}",
                adminId.toString().replace("-", ""))) {
            mockMvc.perform(get("/api/v1/admin/alerts").param("assignee", invalid))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        }
    }

    @Test
    void assigneePickerAssignmentRevisionGuardUnassignAndAudit() throws Exception {
        UUID alertId = seedAlert("OPEN", Instant.now(), "snippet");
        signIn(adminId, "ADMIN");

        var assigneesResponse = mockMvc.perform(get("/api/v1/admin/alerts/assignees"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andReturn();
        var assigneesJson = new ObjectMapper().readTree(
                assigneesResponse.getResponse().getContentAsString());
        assertThat(assigneesJson.size()).isEqualTo(2);
        assertThat(assigneesJson.toString()).contains("Triage Admin", "Triage Mod",
                adminId.toString(), moderatorId.toString());
        assertThat(assigneesJson.toString()).doesNotContain(regularId.toString(),
                suspendedStaffId.toString(), "Regular User", "Suspended Mod");

        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId + "/assignment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("assigneeId", moderatorId.toString(),
                                "expectedRevision", 0, "reason", "claiming"))))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/admin/alerts/" + alertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alert.assigneeId").value(moderatorId.toString()))
                .andExpect(jsonPath("$.alert.assigneeName").value("Triage Mod"))
                .andExpect(jsonPath("$.alert.assignmentRevision").value(1));

        Map<String, Object> stored = jdbc.queryForMap(
                "SELECT assignee_id, assignment_revision, assigned_at FROM message_alerts WHERE id = ?",
                alertId);
        assertThat(stored.get("assignee_id")).isEqualTo(moderatorId);
        assertThat(stored.get("assignment_revision")).isEqualTo(1L);
        assertThat(stored.get("assigned_at")).isNotNull();
        Map<String, Object> assignAudit = jdbc.queryForMap("""
                SELECT actor_id, reason, detail::text AS detail FROM admin_audit_log
                WHERE action = 'ALERT_ASSIGN' AND target_id = ?
                """, alertId.toString());
        assertThat(assignAudit.get("actor_id")).isEqualTo(adminId);
        assertThat(assignAudit.get("reason")).isEqualTo("claiming");
        assertThat((String) assignAudit.get("detail")).contains(moderatorId.toString());

        // Stale revision is a conflict, not a silent overwrite.
        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId + "/assignment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("assigneeId", adminId.toString(), "expectedRevision", 0))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("REPORT_ASSIGNMENT_CONFLICT"));
        assertThat(jdbc.queryForObject(
                "SELECT assignee_id FROM message_alerts WHERE id = ?", UUID.class, alertId))
                .isEqualTo(moderatorId);

        // Non-staff assignees are rejected.
        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId + "/assignment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("assigneeId", regularId.toString(), "expectedRevision", 1))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));

        // Moderators share the assignee picker and may release the alert.
        signIn(moderatorId, "MODERATOR");
        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId + "/assignment")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assigneeId\": null, \"expectedRevision\": 1}"))
                .andExpect(status().isNoContent());
        mockMvc.perform(get("/api/v1/admin/alerts/" + alertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alert.assigneeId").doesNotExist())
                .andExpect(jsonPath("$.alert.assigneeName").doesNotExist())
                .andExpect(jsonPath("$.alert.assignmentRevision").value(2));
        Map<String, Object> released = jdbc.queryForMap(
                "SELECT assignee_id, assigned_at, assignment_revision FROM message_alerts WHERE id = ?", alertId);
        assertThat(released.get("assignee_id")).isNull();
        assertThat(released.get("assigned_at")).isNull();
        assertThat(released.get("assignment_revision")).isEqualTo(2L);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM admin_audit_log WHERE action = 'ALERT_ASSIGN' AND target_id = ?
                """, Integer.class, alertId.toString())).isEqualTo(2);
    }

    @Test
    void statusTransitionsRequireReasonAndPersistResolutionReason() throws Exception {
        UUID alertId = seedAlert("OPEN", Instant.now(), "snippet");
        signIn(adminId, "ADMIN");

        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("status", "ACKNOWLEDGED"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("status", "ACKNOWLEDGED", "reason", "   "))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("status", "ACKNOWLEDGED", "reason", "x".repeat(501)))))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject(
                "SELECT status FROM message_alerts WHERE id = ?", String.class, alertId))
                .isEqualTo("OPEN");

        // Direct service calls enforce the same ceiling/NUL boundary.
        ApiException tooLong = catchThrowableOfType(() -> alertService.update(alertId,
                "ACKNOWLEDGED", null, "x".repeat(501), adminId, User.Role.ADMIN, "127.0.0.1"),
                ApiException.class);
        assertThat(tooLong).isNotNull();
        assertThat(tooLong.getCode()).isEqualTo(ApiErrorCode.VALIDATION_FAILED);

        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("status", "ACKNOWLEDGED", "reason", "  triage start  "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alert.status").value("ACKNOWLEDGED"))
                .andExpect(jsonPath("$.alert.resolutionReason").value("triage start"));

        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("status", "RESOLVED", "reason", "handled"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alert.status").value("RESOLVED"))
                .andExpect(jsonPath("$.alert.resolutionReason").value("handled"));
        Map<String, Object> resolved = jdbc.queryForMap("""
                SELECT status, resolved_by, resolved_at, resolution_reason
                FROM message_alerts WHERE id = ?
                """, alertId);
        assertThat(resolved.get("resolved_by")).isEqualTo(adminId);
        assertThat(resolved.get("resolved_at")).isNotNull();
        assertThat(resolved.get("resolution_reason")).isEqualTo("handled");
        assertThat(jdbc.queryForObject("""
                SELECT reason FROM admin_audit_log
                WHERE action = 'ALERT_UPDATE' AND target_id = ? ORDER BY id DESC LIMIT 1
                """, String.class, alertId.toString())).isEqualTo("handled");

        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("status", "OPEN", "reason", "reopen for review"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alert.status").value("OPEN"))
                .andExpect(jsonPath("$.alert.resolutionReason").doesNotExist());
        Map<String, Object> reopened = jdbc.queryForMap("""
                SELECT resolved_by, resolved_at, resolution_reason FROM message_alerts WHERE id = ?
                """, alertId);
        assertThat(reopened.get("resolved_by")).isNull();
        assertThat(reopened.get("resolved_at")).isNull();
        assertThat(reopened.get("resolution_reason")).isNull();

        // ESCALATE is a status transition (OPEN -> ACKNOWLEDGED) through actions too.
        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/actions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("action", "ESCALATE", "reason", " "))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/actions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("action", "ESCALATE", "reason", "senior review"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alert.status").value("ACKNOWLEDGED"))
                .andExpect(jsonPath("$.alert.escalated").value(true))
                .andExpect(jsonPath("$.alert.resolutionReason").value("senior review"));
    }

    @Test
    void alertNotesIncludeAuthorDisplayNameInOldestFirstOrder() throws Exception {
        UUID alertId = seedAlert("OPEN", Instant.now(), "snippet");
        signIn(adminId, "ADMIN");
        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/notes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("body", "first note"))))
                .andExpect(status().isCreated());
        signIn(moderatorId, "MODERATOR");
        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/notes")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("body", "second note"))))
                .andExpect(status().isCreated());

        signIn(adminId, "ADMIN");
        mockMvc.perform(get("/api/v1/admin/alerts/" + alertId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.notes.length()").value(2))
                .andExpect(jsonPath("$.notes[0].authorId").value(adminId.toString()))
                .andExpect(jsonPath("$.notes[0].authorName").value("Triage Admin"))
                .andExpect(jsonPath("$.notes[0].body").value("first note"))
                .andExpect(jsonPath("$.notes[1].authorId").value(moderatorId.toString()))
                .andExpect(jsonPath("$.notes[1].authorName").value("Triage Mod"))
                .andExpect(jsonPath("$.notes[1].body").value("second note"));
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM alert_notes WHERE alert_id = ? AND author_id = ?",
                Integer.class, alertId, moderatorId)).isEqualTo(1);
    }

    private static final java.util.concurrent.atomic.AtomicInteger PHONE_SEQ =
            new java.util.concurrent.atomic.AtomicInteger(0);

    private static UUID createUser(String displayName, String role) {
        return jdbc.queryForObject("""
                INSERT INTO users (phone, password_hash, display_name, role)
                VALUES (?, 'x', ?, ?) RETURNING id
                """, UUID.class, "+8490010" + String.format("%04d", PHONE_SEQ.incrementAndGet()),
                displayName, role);
    }

    private static UUID seedAlert(String status, Instant createdAt, String snippet) {
        return seedAlert(status, createdAt, snippet, null);
    }

    private static UUID seedAlert(String status, Instant createdAt, String snippet,
                                  UUID assigneeId) {
        UUID messageId = jdbc.queryForObject("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id, type, content)
                VALUES (?, ?, ?, 'TEXT', 'fixture message') RETURNING id
                """, UUID.class, conversationId, regularId, UUID.randomUUID());
        return jdbc.queryForObject("""
                INSERT INTO message_alerts
                    (message_id, conversation_id, sender_id, message_seq, category, severity,
                     matched_rule_ids, snippet, status, created_at, updated_at, assignee_id,
                     assigned_at)
                VALUES (?, ?, ?, 1, 'CREDENTIAL_SHARING', 'HIGH', '{}'::uuid[], ?, ?, ?, ?, ?,
                        CASE WHEN ?::uuid IS NULL THEN NULL ELSE now() END)
                RETURNING id
                """, UUID.class, messageId, conversationId, regularId, snippet, status,
                Timestamp.from(createdAt), Timestamp.from(createdAt), assigneeId, assigneeId);
    }

    private static String json(Object value) throws Exception {
        return new ObjectMapper().writeValueAsString(value);
    }

    private static void signIn(UUID userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null,
                        List.of(() -> "ROLE_" + role)));
    }
}
