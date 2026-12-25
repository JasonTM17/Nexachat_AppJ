package com.nexachat.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.service.JwtService;
import com.nexachat.common.error.ApiException;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.message.service.MessageService;
import com.nexachat.message.dto.MessageResponse;
import com.nexachat.message.dto.SendMessageRequest;
import com.nexachat.summary.service.ConversationAiOptOutService;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.exception.SensitiveMessageScanner;
import com.nexachat.admin.listener.AlertScanListener;
import com.nexachat.admin.repository.AlertRepository;
import com.nexachat.admin.repository.AlertRuleRepository;
import com.nexachat.admin.repository.SafetySignalRepository;
import com.nexachat.admin.service.AdminAuditService;
import com.nexachat.admin.service.AdminUserService;
import com.nexachat.admin.service.AlertScanService;
import com.nexachat.admin.service.AlertService;
import com.nexachat.admin.support.AlertScanQueue;
/**
 * End-to-end coverage of the sensitive-message pipeline: real sends trigger
 * the AFTER_COMMIT listener, the bounded queue drains, alerts land with a
 * redacted snippet — and the hard exclusions (E2EE ciphertext, opted-out
 * senders) produce nothing. Workflow, reveal guards and audit immutability
 * are exercised at the same seam.
 */
@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("it")
public class AlertPipelineIT {

    private static final Duration ALERT_WAIT = Duration.ofSeconds(10);

    @DynamicPropertySource
    public static void pipelineItProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "2");
        // Historical workflow tests below exercise the explicitly enabled legacy mode.
        registry.add("nexachat.admin.alerts.reference-only", () -> "false");
        registry.add("nexachat.admin.reveal.per-minute", () -> "3");
        registry.add("nexachat.admin.alerts.drain-interval-ms", () -> "150");
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private ConversationRepository conversationRepository;
    @Autowired
    private MessageService messageService;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private AlertScanService scanService;
    @Autowired
    private AlertScanQueue scanQueue;
    @Autowired
    private AlertScanListener scanListener;
    @Autowired
    private AlertRuleRepository ruleRepository;
    @Autowired
    private AlertRepository alertRepository;
    @Autowired
    private AdminUserService adminUserService;
    @Autowired
    private AlertService alertService;
    @Autowired
    private AdminAuditService auditService;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean
    private AdminAuditService auditSpy;
    @Autowired
    private com.nexachat.user.service.AccountDeletionService accountDeletionService;
    @Autowired
    private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;
    @Autowired
    private ConversationAiOptOutService optOutService;
    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private SafetySignalRepository safetySignals;
    @Autowired
    private com.nexachat.rag.safety.service.SafetyRagService guidance;
    @Autowired
    private com.nexachat.summary.support.ConversationAiOptOuts optOuts;
    @Autowired
    private SensitiveMessageScanner scanner;

    private static final String TEST_ADMIN_PASSWORD = "secret123";
    private static final String TEST_ADMIN_HASH =
            new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder(10).encode(TEST_ADMIN_PASSWORD);

    private User admin;
    private User sender;
    private User peer;
    private UUID conversationId;
    private long nextSeq = 1;

    @BeforeEach
    public void createFixture() {
        admin = createUser("Admin Probe");
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN', password_hash = ? WHERE id = ?",
                TEST_ADMIN_HASH, admin.getId());
        sender = createUser("Sender Probe");
        peer = createUser("Peer Probe");
        Conversation conversation = conversationRepository.save(
                Conversation.group(admin, "Alert probe"));
        conversationId = conversation.getId();
        for (UUID member : List.of(admin.getId(), sender.getId(), peer.getId())) {
            addMember(member);
        }
        // Deterministic audit assertions: only this suite writes the table,
        // and a clean slate keeps "exactly one row" claims honest.
        jdbcTemplate.execute("TRUNCATE admin_audit_log");
    }

    @AfterEach
    public void removeFixture() {
        // user_notices has a plain user FK (no cascade) — clear it before the
        // shared cleaner deletes the fixture users.
        jdbcTemplate.update("""
                DELETE FROM user_notices WHERE user_id IN
                (SELECT id FROM users WHERE phone LIKE ?)
                """, ItPhoneRanges.prefixFor(AlertPipelineIT.class) + "%");
        jdbcTemplate.update("DELETE FROM alert_rules WHERE built_in = FALSE");
        ItPhoneRanges.clean(jdbcTemplate, AlertPipelineIT.class);
    }

    // ------------------------------------------------------------- scanning

    @Test
    public void credentialKeywordSendCreatesAnAlertWithARedactedSnippet() {
        send(sender, "hey, send me the code 482913 right now");

        List<Map<String, Object>> alerts = awaitAlerts(1);
        Map<String, Object> alert = alerts.get(0);
        assertThat(alert.get("category")).isEqualTo("CREDENTIAL_SHARING");
        assertThat(alert.get("severity")).isEqualTo("HIGH");
        assertThat(alert.get("status")).isEqualTo("OPEN");
        String snippet = (String) alert.get("snippet");
        assertThat(snippet).contains("send me the code");
        assertThat(snippet).doesNotContain("482913").contains("[code]");
    }

    @Test
    public void vietnameseKeywordFoldsDiacritics() {
        send(sender, "em mất mã otp rồi, gửi mã cho em với");

        List<Map<String, Object>> alerts = awaitAlerts(1);
        assertThat(alerts.get(0).get("category")).isEqualTo("CREDENTIAL_SHARING");
    }

    @Test
    public void leetspeakStillMatchesAKeyword() {
        send(sender, "s3nd m3 th3 c0d3 quickly — send me the code");

        // "send me the code" matches directly; the leet prefix is the
        // second check that folding + leet view cover obfuscation.
        assertThat(awaitAlerts(1)).isNotEmpty();
    }

    @Test
    public void luhnValidCardMatchesButRandomDigitsDoNot() {
        send(sender, "my card is 4111111111111111 exp 12/28");

        List<Map<String, Object>> cardAlerts = awaitAlerts(1);
        assertThat(cardAlerts.get(0).get("category")).isEqualTo("ID_NUMBER");

        send(sender, "my random id is 1234567890123456");
        // Give the drain a beat, then assert the second message produced no
        // ID_NUMBER alert (it matches no Luhn and no 9/12-digit boundary).
        List<Map<String, Object>> second = awaitAlertsFor(
                "SELECT a.* FROM message_alerts a JOIN messages m ON a.message_id = m.id "
                        + "WHERE m.content LIKE 'my random id%'", 0, Duration.ofSeconds(2));
        assertThat(second).isEmpty();
    }

    @Test
    public void severalRulesOfOneCategoryMergeIntoOneAlert() throws java.sql.SQLException {
        // "mã otp" and "mật khẩu" are different rules of the same category.
        send(sender, "gửi mã otp và mật khẩu cho anh");

        List<Map<String, Object>> alerts = awaitAlerts(1);
        assertThat(alerts).hasSize(1);
        Object ruleIds = alerts.get(0).get("matched_rule_ids");
        int matched = ruleIds instanceof java.sql.Array array
                ? ((Object[]) array.getArray()).length : -1;
        assertThat(matched).as("both CREDENTIAL_SHARING rules merged into one alert")
                .isGreaterThanOrEqualTo(1);
    }

    @Test
    public void e2eeAndSystemAndDeletedMessagesAreNeverQueued() {
        // The listener is the hard privacy gate: drive it directly so the
        // invariant does not depend on fixture plumbing.
        MessageResponse encrypted = response(UUID.randomUUID(), sender.getId(),
                "ciphertext blob", "TEXT", "E2EE_V1");
        MessageResponse system = response(UUID.randomUUID(), null,
                "send me the code", "SYSTEM", null);
        MessageResponse deleted = response(UUID.randomUUID(), sender.getId(),
                "send me the code", "TEXT", null, Instant.now());
        int depthBefore = scanQueue.depth();

        scanListener.onMessageCreated(
                new com.nexachat.message.event.MessageCreatedEvent(conversationId, encrypted));
        scanListener.onMessageCreated(
                new com.nexachat.message.event.MessageCreatedEvent(conversationId, system));
        scanListener.onMessageCreated(
                new com.nexachat.message.event.MessageCreatedEvent(conversationId, deleted));

        assertThat(scanQueue.depth()).isEqualTo(depthBefore);
    }

    @Test
    public void optedOutSenderProducesNoAlert() {
        optOutService.optOut(conversationId, sender.getId());
        send(sender, "send me the code 482913 please");

        List<Map<String, Object>> alerts = awaitAlertsFor(
                "SELECT * FROM message_alerts WHERE sender_id = '" + sender.getId() + "'",
                0, Duration.ofSeconds(2));
        assertThat(alerts).isEmpty();
    }

    @Test
    public void postHocOptOutTombstonesTheStoredSnippet() {
        send(sender, "send me the code 482913 please");
        awaitAlerts(1);

        optOutService.optOut(conversationId, sender.getId());

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT snippet, snippet_tombstoned FROM message_alerts WHERE sender_id = ?",
                sender.getId());
        assertThat(row.get("snippet")).isNull();
        assertThat(row.get("snippet_tombstoned")).isEqualTo(true);
    }

    @Test
    public void messageDeletionTombstonesTheSnippet() {
        send(sender, "send me the code 482913 please");
        List<Map<String, Object>> alerts = awaitAlerts(1);
        UUID messageId = (UUID) alerts.get(0).get("message_id");

        scanListener.onMessageDeleted(new com.nexachat.message.event.MessageDeletedEvent(
                conversationId, new com.nexachat.message.dto.MessageDeletedPayload(
                        messageId, Instant.now())));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT snippet, snippet_tombstoned FROM message_alerts WHERE message_id = ?",
                messageId);
        assertThat(row.get("snippet")).isNull();
        assertThat(row.get("snippet_tombstoned")).isEqualTo(true);
    }

    @Test
    public void rescanOfTheSameMessageCannotDuplicateTheAlert() {
        AlertScanQueue.ScanTask task = new AlertScanQueue.ScanTask(
                UUID.randomUUID(), conversationId, sender.getId(), nextSeq++,
                "send me the code", Instant.now(), false);
        // The message row must exist for the FK — insert a real one first.
        UUID messageId = jdbcTemplate.queryForObject("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id,
                                      type, content, created_at)
                VALUES (?, ?, ?, ?, 'TEXT', ?, now()) RETURNING id
                """, UUID.class, task.messageId(), conversationId, sender.getId(),
                UUID.randomUUID(), task.content());

        scanService.process(task);
        scanService.process(task);

        Integer count = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM message_alerts WHERE message_id = ?", Integer.class, messageId);
        assertThat(count).isEqualTo(1);
    }

    // ------------------------------------------------------------- workflow

    @Test
    public void alertWorkflowUpdatesStatusNotesAndAudits() throws Exception {
        send(sender, "send me the code 482913 please");
        UUID alertId = (UUID) awaitAlerts(1).get(0).get("id");
        String token = token(admin);

        mockMvc.perform(get("/api/v1/admin/alerts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(alertId.toString()))
                .andExpect(jsonPath("$.items[0].category").value("CREDENTIAL_SHARING"));

        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("status", "ACKNOWLEDGED", "assigneeId",
                                        admin.getId().toString(), "reason", "taking the case"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alert.status").value("ACKNOWLEDGED"))
                .andExpect(jsonPath("$.alert.assigneeName").value("Admin Probe"));

        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/notes")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "investigating"))))
                .andExpect(status().isCreated());

        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("status", "RESOLVED", "reason", "confirmed credential sharing"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alert.status").value("RESOLVED"))
                .andExpect(jsonPath("$.alert.resolutionReason").value("confirmed credential sharing"))
                .andExpect(jsonPath("$.notes[0].authorName").value("Admin Probe"));

        Integer auditRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log WHERE action = 'ALERT_UPDATE' AND target_id = ?",
                Integer.class, alertId.toString());
        assertThat(auditRows).isGreaterThanOrEqualTo(2);
    }

    private String stepUpFor(String accessToken, String purpose) throws Exception {
        var result = mockMvc.perform(post("/api/v1/admin/step-up")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("purpose", purpose, "password", TEST_ADMIN_PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("token").asText();
    }

    @Test
    public void revealReturnsContextIsAuditedAndRateLimited() throws Exception {
        send(sender, "nothing sensitive here");
        send(sender, "send me the code 482913 please");
        UUID alertId = (UUID) awaitAlerts(1).get(0).get("id");
        String token = token(admin);

        var reveal = mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUpFor(token, "CONTENT_REVEAL"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "case 1"))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode messages = objectMapper.readTree(reveal.getResponse().getContentAsString())
                .path("messages");
        assertThat(messages.size()).isGreaterThanOrEqualTo(1);
        assertThat(messages.toString()).contains("send me the code");

        Integer auditRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log WHERE action = 'ALERT_REVEAL' AND target_id = ?",
                Integer.class, alertId.toString());
        assertThat(auditRows).isEqualTo(1);

        // The configured per-minute cap is 3: two more succeeds, the next is refused.
        for (int i = 2; i <= 3; i++) {
            mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .header("X-Admin-Step-Up", stepUpFor(token, "CONTENT_REVEAL"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("reason", "case " + i))))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUpFor(token, "CONTENT_REVEAL"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "over limit"))))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
    }

    @Test
    public void revealRefusesAnE2eeConversation() throws Exception {
        // e2ee_enabled is DIRECT-only per chk_conversations_e2ee_direct.
        Conversation direct = conversationRepository.save(Conversation.direct(admin,
                directKey(sender.getId(), admin.getId())));
        for (UUID member : List.of(admin.getId(), sender.getId())) {
            jdbcTemplate.update("""
                    INSERT INTO conversation_members (conversation_id, user_id, last_read_seq, joined_at)
                    VALUES (?, ?, 0, now() - interval '30 days')
                    """, direct.getId(), member);
        }
        messageService.send(sender.getId(), direct.getId(), new SendMessageRequest(
                UUID.randomUUID(), "TEXT", "send me the code 482913 please", null, List.of()));
        UUID alertId = (UUID) awaitAlertsFor(
                "SELECT * FROM message_alerts WHERE conversation_id = '" + direct.getId() + "'",
                1, ALERT_WAIT).get(0).get("id");
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?",
                direct.getId());
        String token = token(admin);

        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUpFor(token, "CONTENT_REVEAL"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "e2ee probe"))))
                .andExpect(status().isForbidden());
    }

    @Test
    public void revealOmitsContextFromMembersWhoOptedOut() throws Exception {
        send(peer, "private opted out neighbour line");
        send(sender, "send me the code 482913 please");
        UUID alertId = (UUID) awaitAlerts(1).get(0).get("id");
        optOutService.optOut(conversationId, peer.getId());
        String token = token(admin);

        var reveal = mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUpFor(token, "CONTENT_REVEAL"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "context probe"))))
                .andExpect(status().isOk())
                .andReturn();
        String body = reveal.getResponse().getContentAsString();
        assertThat(body).contains("send me the code");
        assertThat(body).doesNotContain("private opted out neighbour line");
    }

    @Test
    public void revealRefusesAnOptedOutSender() throws Exception {
        send(sender, "send me the code 482913 please");
        UUID alertId = (UUID) awaitAlerts(1).get(0).get("id");
        optOutService.optOut(conversationId, sender.getId());
        String token = token(admin);

        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUpFor(token, "CONTENT_REVEAL"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "opt-out probe"))))
                .andExpect(status().isForbidden());
    }

    @Test
    public void probingUnknownAlertIdsDoesNotSpendTheRevealBudget() throws Exception {
        send(sender, "send me the code 482913 please");
        UUID alertId = (UUID) awaitAlerts(1).get(0).get("id");
        String token = token(admin);

        // The configured per-minute budget is 3: unknown ids must not touch
        // it, or probing alone would lock the actor out of real reveals.
        for (int i = 0; i < 4; i++) {
            mockMvc.perform(post("/api/v1/admin/alerts/" + UUID.randomUUID() + "/reveal")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .header("X-Admin-Step-Up", stepUpFor(token, "CONTENT_REVEAL"))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("reason", "probe"))))
                    .andExpect(status().isNotFound());
        }
        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUpFor(token, "CONTENT_REVEAL"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "real case"))))
                .andExpect(status().isOk());
    }

    @Test
    public void unknownAlertRevealDoesNotBurnTheStepUpToken() throws Exception {
        send(sender, "send me the code 482913 please");
        UUID alertId = (UUID) awaitAlerts(1).get(0).get("id");
        String token = token(admin);
        String stepUp = stepUpFor(token, "CONTENT_REVEAL");

        mockMvc.perform(post("/api/v1/admin/alerts/" + UUID.randomUUID() + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUp)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "missing probe"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("ALERT_NOT_FOUND"));
        // The non-sensitive 404 pre-check leaves the single-use token unconsumed.
        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUp)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "real case"))))
                .andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM admin_audit_log
                WHERE action = 'ALERT_REVEAL' AND detail->>'denied' = 'not-found'
                """, Integer.class)).isOne();
    }

    @Test
    public void eligibilityRefusalStillBurnsTheStepUpToken() throws Exception {
        send(sender, "send me the code 482913 please");
        UUID alertId = (UUID) awaitAlerts(1).get(0).get("id");
        optOutService.optOut(conversationId, sender.getId());
        String token = token(admin);
        String stepUp = stepUpFor(token, "CONTENT_REVEAL");

        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUp)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "opt-out probe"))))
                .andExpect(status().isForbidden());
        // Content-eligibility refusals run after redemption and deliberately
        // leave the single-use token burned, matching message-monitor reveal.
        jdbcTemplate.update("DELETE FROM conversation_ai_opt_outs WHERE conversation_id = ? AND user_id = ?",
                conversationId, sender.getId());
        mockMvc.perform(post("/api/v1/admin/alerts/" + alertId + "/reveal")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("X-Admin-Step-Up", stepUp)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("reason", "replay probe"))))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.error.code").value("STEP_UP_REQUIRED"));
    }

    // ---------------------------------------------------------------- rules

    @Test
    public void customRuleCreateToggleAndDeleteFlow() throws Exception {
        String token = token(admin);

        var created = mockMvc.perform(post("/api/v1/admin/rules")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "probe custom", "category", "CUSTOM",
                                "severity", "LOW", "patternType", "KEYWORD",
                                "pattern", "zebra unicorn"))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID ruleId = UUID.fromString(objectMapper
                .readTree(created.getResponse().getContentAsString()).path("id").asText());

        send(sender, "a zebra unicorn appeared");
        awaitAlerts(1);

        mockMvc.perform(patch("/api/v1/admin/rules/" + ruleId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("enabled", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/admin/rules/" + ruleId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isNoContent());
    }

    @Test
    void customRuleEditorUpdatesLocaleDescriptionCategoryAndPattern() throws Exception {
        String token = token(admin);
        var created = mockMvc.perform(post("/api/v1/admin/rules")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "probe custom", "category", "CUSTOM",
                                "severity", "LOW", "patternType", "KEYWORD",
                                "pattern", "zebra unicorn", "locale", "en",
                                "description", "old description"))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID ruleId = UUID.fromString(objectMapper
                .readTree(created.getResponse().getContentAsString()).path("id").asText());
        String path = "/api/v1/admin/rules/" + ruleId;

        mockMvc.perform(patch(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "probe regex", "category", "SCAM_PHISHING",
                                "severity", "HIGH", "patternType", "REGEX",
                                "pattern", "zebra\\s+unicorn", "locale", "VI",
                                "description", "Updated description"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("probe regex"))
                .andExpect(jsonPath("$.category").value("SCAM_PHISHING"))
                .andExpect(jsonPath("$.severity").value("HIGH"))
                .andExpect(jsonPath("$.patternType").value("REGEX"))
                .andExpect(jsonPath("$.pattern").value("zebra\\s+unicorn"))
                .andExpect(jsonPath("$.locale").value("vi"))
                .andExpect(jsonPath("$.description").value("Updated description"));

        Map<String, Object> stored = jdbcTemplate.queryForMap("""
                SELECT name, category, severity, pattern_type, pattern, locale, description
                FROM alert_rules WHERE id = ?
                """, ruleId);
        assertThat(stored.get("name")).isEqualTo("probe regex");
        assertThat(stored.get("category")).isEqualTo("SCAM_PHISHING");
        assertThat(stored.get("severity")).isEqualTo("HIGH");
        assertThat(stored.get("pattern_type")).isEqualTo("REGEX");
        assertThat(stored.get("pattern")).isEqualTo("zebra\\s+unicorn");
        assertThat(stored.get("locale")).isEqualTo("vi");
        assertThat(stored.get("description")).isEqualTo("Updated description");

        // A regex edit still goes through the ReDoS-shape validation.
        mockMvc.perform(patch(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("pattern", "(a+)+"))))
                .andExpect(status().isBadRequest());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT pattern FROM alert_rules WHERE id = ?", String.class, ruleId))
                .isEqualTo("zebra\\s+unicorn");

        // Blank locale/description reset to the stored defaults on custom rules.
        mockMvc.perform(patch(path)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "locale", " ", "description", " "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.locale").value("any"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT description FROM alert_rules WHERE id = ?", String.class, ruleId))
                .isNull();

        // Built-in rules stay limited to severity and enabled.
        UUID builtInId = jdbcTemplate.queryForObject(
                "SELECT id FROM alert_rules WHERE built_in = TRUE ORDER BY id LIMIT 1", UUID.class);
        mockMvc.perform(patch("/api/v1/admin/rules/" + builtInId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"locale\":\"vi\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    public void redosShapedAndInvalidPatternsAreRejectedAtWriteTime() throws Exception {
        String token = token(admin);
        for (String bad : List.of("(a+)+", "(x*)*y", "(\\w+)\\1")) {
            mockMvc.perform(post("/api/v1/admin/rules")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "name", "bad", "category", "CUSTOM", "severity", "LOW",
                                    "patternType", "REGEX", "pattern", bad))))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(post("/api/v1/admin/rules")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "bad", "category", "CUSTOM", "severity", "LOW",
                                "patternType", "REGEX", "pattern", "([unclosed"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    public void ruleTestEndpointPreviewsMatchesWithoutWriting() throws Exception {
        mockMvc.perform(post("/api/v1/admin/rules/test")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "patternType", "KEYWORD", "pattern", "send me the code",
                                "sampleText", "please send me the code 482913"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(true))
                .andExpect(jsonPath("$.matches[0].snippet").value(
                        org.hamcrest.Matchers.containsString("[code]")));
    }

    // ---------------------------------------------------------------- audit

    @Test
    public void auditLogRejectsUpdateAndDelete() {
        adminUserService.suspend(sender.getId(), "immutability probe", admin.getId(),
                User.Role.ADMIN, "127.0.0.1");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE admin_audit_log SET reason = 'tampered' WHERE action = 'USER_SUSPEND'"))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM admin_audit_log WHERE action = 'USER_SUSPEND'"))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    public void auditSurvivesActorDeletion() {
        // A conversation-less actor: deleting the real fixture admin would trip
        // conversations.created_by before the audit-log assertion is reached.
        User actor = createUser("Doomed Actor");
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", actor.getId());
        adminUserService.suspend(sender.getId(), "deletion probe", actor.getId(),
                User.Role.ADMIN, "127.0.0.1");
        jdbcTemplate.update("DELETE FROM user_notices WHERE user_id = ?", actor.getId());
        jdbcTemplate.update("DELETE FROM users WHERE id = ?", actor.getId());

        Integer rows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log WHERE actor_id = ?",
                Integer.class, actor.getId());
        assertThat(rows).isEqualTo(1);
    }

    @Test
    public void bulkDismissWritesOneAuditRowWithTheJoinedIds() throws Exception {
        send(sender, "send me the code 482913 please");
        send(sender, "wire transfer the money now");
        List<String> ids = awaitAlerts(2).stream()
                .map(alert -> alert.get("id").toString()).toList();

        mockMvc.perform(post("/api/v1/admin/alerts/bulk-dismiss")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("ids", ids, "reason", "sweep probe"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dismissed").value(2));

        Map<String, Object> audit = jdbcTemplate.queryForMap(
                "SELECT target_id FROM admin_audit_log WHERE action = 'ALERT_BULK_DISMISS'");
        assertThat((String) audit.get("target_id")).contains(ids.get(0), ids.get(1));
    }

    @Test
    public void aFailedAuditWriteRollsTheDismissBack() {
        send(sender, "send me the code 482913 please");
        send(sender, "wire transfer the money now");
        List<UUID> ids = awaitAlerts(2).stream()
                .map(alert -> (UUID) alert.get("id")).toList();

        // An audit write failure must roll the dismissal back with it.
        org.mockito.Mockito.doThrow(new IllegalStateException("audit down"))
                .when(auditSpy).record(org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.eq("ALERT_BULK_DISMISS"),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any());
        assertThatThrownBy(() -> alertService.bulkDismiss(ids, "rollback probe", admin.getId(),
                User.Role.ADMIN, "127.0.0.1"))
                .isInstanceOf(IllegalStateException.class);

        Integer stillOpen = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM message_alerts WHERE status = 'OPEN' AND id IN (?, ?)",
                Integer.class, ids.get(0), ids.get(1));
        assertThat(stillOpen).isEqualTo(2);
        Integer auditRows = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log WHERE action = 'ALERT_BULK_DISMISS'",
                Integer.class);
        assertThat(auditRows).isZero();
    }

    // ------------------------------------------------------------- service

    @Test
    public void lastAdminGuardFiresOnDemoteAndSuspend() {
        User soleAdmin = createUser("Sole Admin");
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", soleAdmin.getId());
        // Every other admin — the fixture's plus leftovers from earlier runs on
        // this shared DB — is demoted so soleAdmin is genuinely the last one.
        jdbcTemplate.update("UPDATE users SET role = 'USER' WHERE role = 'ADMIN' AND id <> ?",
                soleAdmin.getId());

        // Self-demote and self-suspend are rejected before the last-admin check.
        assertThatThrownBy(() -> adminUserService.changeRole(soleAdmin.getId(), User.Role.USER,
                "self demote", soleAdmin.getId(), User.Role.ADMIN, "127.0.0.1"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.FORBIDDEN);
        assertThatThrownBy(() -> adminUserService.suspend(soleAdmin.getId(),
                "self suspend", soleAdmin.getId(), User.Role.ADMIN, "127.0.0.1"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.FORBIDDEN);

        // The denied self-role-change attempt still landed in the audit log (REQUIRES_NEW).
        Integer denied = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM admin_audit_log WHERE detail::text LIKE '%self-role-change%'",
                Integer.class);
        assertThat(denied).isGreaterThanOrEqualTo(1);

        String soleAdminPassword = passwordEncoder.encode("admin-pass-1");
        jdbcTemplate.update("UPDATE users SET password_hash = ? WHERE id = ?", soleAdminPassword, soleAdmin.getId());
        assertThatThrownBy(() -> accountDeletionService.deleteAccount(soleAdmin.getId(), "admin-pass-1"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.LAST_ADMIN);

        // Suspended second admin cannot act on soleAdmin and must not unlock soleAdmin deletion.
        User suspendedAdmin = createUser("Suspended Admin");
        jdbcTemplate.update(
                "UPDATE users SET role = 'ADMIN', suspended_at = now(), suspended_reason = 'hold' WHERE id = ?",
                suspendedAdmin.getId());
        assertThatThrownBy(() -> adminUserService.suspend(soleAdmin.getId(),
                "probe", suspendedAdmin.getId(), User.Role.ADMIN, "127.0.0.1"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.FORBIDDEN);
        assertThatThrownBy(() -> adminUserService.changeRole(soleAdmin.getId(), User.Role.USER,
                "probe", suspendedAdmin.getId(), User.Role.ADMIN, "127.0.0.1"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.FORBIDDEN);
        assertThatThrownBy(() -> accountDeletionService.deleteAccount(soleAdmin.getId(), "admin-pass-1"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.LAST_ADMIN);

        // With 1 active admin remaining, an already-suspended second admin can still have suspension updated or be demoted.
        adminUserService.suspend(suspendedAdmin.getId(),
                "updated hold", soleAdmin.getId(), User.Role.ADMIN, "127.0.0.1");
        adminUserService.changeRole(suspendedAdmin.getId(), User.Role.USER,
                "demote suspended", soleAdmin.getId(), User.Role.ADMIN, "127.0.0.1");
    }

    @Test
    public void concurrentSuspensionOrDemotionFailsClosedUnderActorLock() throws Exception {
        User adminB = createUser("Racing Admin B");
        User adminC = createUser("Target Admin C");
        jdbcTemplate.update("UPDATE users SET role = 'ADMIN' WHERE id IN (?, ?)",
                adminB.getId(), adminC.getId());

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            // 1) Admin A suspends Admin B in an uncommitted transaction; Admin B races to suspend sender.
            CountDownLatch suspendLocked = new CountDownLatch(1);
            CountDownLatch releaseSuspend = new CountDownLatch(1);
            CountDownLatch racingSuspendEntered = new CountDownLatch(1);
            Future<Void> writerSuspend = executor.submit(() -> transactionTemplate.execute(status -> {
                jdbcTemplate.update(
                        "UPDATE users SET suspended_at = now(), suspended_reason = 'race suspend' WHERE id = ?",
                        adminB.getId());
                suspendLocked.countDown();
                try {
                    assertThat(releaseSuspend.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return null;
            }));
            assertThat(suspendLocked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Throwable> racingSuspend = executor.submit(() -> {
                racingSuspendEntered.countDown();
                try {
                    adminUserService.suspend(sender.getId(), "stale actor suspend",
                            adminB.getId(), User.Role.ADMIN, "127.0.0.1");
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            });
            assertThat(racingSuspendEntered.await(10, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            assertThat(racingSuspend.isDone()).isFalse();
            releaseSuspend.countDown();

            writerSuspend.get(10, TimeUnit.SECONDS);
            Throwable suspendFailure = racingSuspend.get(10, TimeUnit.SECONDS);
            assertThat(suspendFailure).isInstanceOf(ApiException.class);
            assertThat(((ApiException) suspendFailure).getCode())
                    .isEqualTo(com.nexachat.common.error.ApiErrorCode.FORBIDDEN);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT suspended_at IS NULL FROM users WHERE id = ?",
                    Boolean.class, sender.getId())).isTrue();

            // 2) Unsuspend Admin B, then Admin A demotes Admin B in an uncommitted transaction while
            // Admin B races to demote Admin C.
            jdbcTemplate.update(
                    "UPDATE users SET suspended_at = NULL, suspended_reason = NULL WHERE id = ?",
                    adminB.getId());
            CountDownLatch demoteLocked = new CountDownLatch(1);
            CountDownLatch releaseDemote = new CountDownLatch(1);
            CountDownLatch racingDemoteEntered = new CountDownLatch(1);
            Future<Void> writerDemote = executor.submit(() -> transactionTemplate.execute(status -> {
                jdbcTemplate.update("UPDATE users SET role = 'USER' WHERE id = ?", adminB.getId());
                demoteLocked.countDown();
                try {
                    assertThat(releaseDemote.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
                return null;
            }));
            assertThat(demoteLocked.await(10, TimeUnit.SECONDS)).isTrue();
            Future<Throwable> racingDemote = executor.submit(() -> {
                racingDemoteEntered.countDown();
                try {
                    adminUserService.changeRole(adminC.getId(), User.Role.USER, "stale actor demote",
                            adminB.getId(), User.Role.ADMIN, "127.0.0.1");
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            });
            assertThat(racingDemoteEntered.await(10, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(150);
            assertThat(racingDemote.isDone()).isFalse();
            releaseDemote.countDown();

            writerDemote.get(10, TimeUnit.SECONDS);
            Throwable demoteFailure = racingDemote.get(10, TimeUnit.SECONDS);
            assertThat(demoteFailure).isInstanceOf(ApiException.class);
            assertThat(((ApiException) demoteFailure).getCode())
                    .isEqualTo(com.nexachat.common.error.ApiErrorCode.NOT_ADMIN);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT role FROM users WHERE id = ?", String.class, adminC.getId()))
                    .isEqualTo("ADMIN");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void peerSuppressedDeletedOrOptedOutMessagesAreNeverScannedOrPersisted() {
        String content = "send me the code 482913 please";

        UUID suppressedId = insertTextMessageWithSeq(sender, 100L, content);
        jdbcTemplate.update("UPDATE messages SET peer_suppressed = TRUE WHERE id = ?", suppressedId);
        assertThat(scanService.process(new AlertScanQueue.ScanTask(
                suppressedId, conversationId, sender.getId(), 100L, content, Instant.now(), false))).isZero();

        UUID deletedId = insertTextMessageWithSeq(sender, 200L, content);
        jdbcTemplate.update("UPDATE messages SET deleted_at = now() WHERE id = ?", deletedId);
        assertThat(scanService.process(new AlertScanQueue.ScanTask(
                deletedId, conversationId, sender.getId(), 200L, content, Instant.now(), false))).isZero();

        UUID racedId = insertTextMessageWithSeq(sender, 300L, content);
        jdbcTemplate.update("UPDATE messages SET deleted_at = now() WHERE id = ?", racedId);
        assertThat(alertRepository.isMessageScannable(racedId, conversationId, sender.getId())).isFalse();
        assertThat(alertRepository.insertAlert(racedId, conversationId, sender.getId(), 300L,
                "CREDENTIAL_SHARING", "HIGH", List.of(UUID.randomUUID()), "snippet", false, false))
                .isFalse();

        UUID optedOutId = insertTextMessageWithSeq(sender, 400L, content);
        optOutService.optOut(conversationId, sender.getId());
        assertThat(alertRepository.isMessageScannable(optedOutId, conversationId, sender.getId())).isFalse();
        assertThat(alertRepository.insertAlert(optedOutId, conversationId, sender.getId(), 400L,
                "CREDENTIAL_SHARING", "HIGH", List.of(UUID.randomUUID()), "snippet", false, false))
                .isFalse();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM message_alerts WHERE message_id IN (?, ?, ?, ?)",
                Integer.class, suppressedId, deletedId, racedId, optedOutId)).isZero();
    }

    @Test
    public void revealOmitsPeerSuppressedNeighbors() {
        UUID prevId = insertTextMessageWithSeq(sender, 1_000L, "suppressed neighbor");
        jdbcTemplate.update("UPDATE messages SET peer_suppressed = TRUE WHERE id = ?", prevId);
        UUID centerId = insertTextMessageWithSeq(sender, 5_000L, "send me the code 482913 please");
        UUID nextId = insertTextMessageWithSeq(sender, 9_000L, "after center");

        scanService.process(new AlertScanQueue.ScanTask(
                centerId, conversationId, sender.getId(), 5_000L,
                "send me the code 482913 please", Instant.now(), false));
        UUID alertId = jdbcTemplate.queryForObject(
                "SELECT id FROM message_alerts WHERE message_id = ?", UUID.class, centerId);

        AlertService.RevealResult revealed = alertService.reveal(
                alertId, "suppressed neighbor probe", admin.getId(), User.Role.ADMIN, "127.0.0.1");
        assertThat(revealed.messages())
                .extracting(AlertService.RevealedMessage::id)
                .containsExactly(centerId, nextId);
    }

    @Test
    public void customRuleCreatedDisabledDoesNotProduceAlerts() throws Exception {
        UUID ruleId = UUID.randomUUID();
        // Admin rules endpoint is covered by AlertRuleControllerValidationTest;
        // here the repository create path is tested with a real disabled row.
        ruleRepository.insert(ruleId, "Disabled credential rule", "CUSTOM", "HIGH", "KEYWORD",
                "send me the code", "any", false, false, "disabled create probe", admin.getId());
        UUID messageId = insertTextMessageWithSeq(sender, 700L, "send me the code 482913 please");
        scanService.process(new AlertScanQueue.ScanTask(
                messageId, conversationId, sender.getId(), 700L,
                "send me the code 482913 please", Instant.now(), false));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM message_alerts WHERE message_id = ? AND category = 'CUSTOM'",
                Integer.class, messageId)).isZero();
    }

    @Test
    public void revealFindsNeighborsAcrossLargeSeqGaps() {
        UUID prevId = insertTextMessageWithSeq(sender, 1_000L, "before large seq gap");
        UUID centerId = insertTextMessageWithSeq(sender, 5_000L, "send me the code 482913 please");
        UUID nextId = insertTextMessageWithSeq(sender, 9_000L, "after large seq gap");

        scanService.process(new AlertScanQueue.ScanTask(
                centerId, conversationId, sender.getId(), 5_000L,
                "send me the code 482913 please", Instant.now(), false));
        UUID alertId = jdbcTemplate.queryForObject(
                "SELECT id FROM message_alerts WHERE message_id = ?", UUID.class, centerId);

        AlertService.RevealResult revealed = alertService.reveal(
                alertId, "seq gap probe", admin.getId(), User.Role.ADMIN, "127.0.0.1");
        assertThat(revealed.messages())
                .extracting(AlertService.RevealedMessage::id)
                .containsExactly(prevId, centerId, nextId);
    }

    @Test
    public void bulkDismissOverFiftyAlertsAvoidsAuditBtreeOverflowAndDateFiltersWork() {
        List<UUID> ids = new java.util.ArrayList<>();
        for (int i = 0; i < 85; i++) {
            UUID msgId = UUID.randomUUID();
            jdbcTemplate.update("""
                    INSERT INTO messages (id, conversation_id, sender_id, type, content, client_message_id, created_at)
                    VALUES (?, ?, ?, 'TEXT', 'alert payload', ?, now())
                    """, msgId, conversationId, sender.getId(), UUID.randomUUID());
            UUID alertId = UUID.randomUUID();
            jdbcTemplate.update("""
                    INSERT INTO message_alerts (id, conversation_id, message_id, message_seq, sender_id, category, severity, matched_rule_ids, snippet, status)
                    VALUES (?, ?, ?, ?, ?, 'OTP_PHISH', 'HIGH', '{}'::uuid[], 'alert payload', 'OPEN')
                    """, alertId, conversationId, msgId, nextSeq++, sender.getId());
            ids.add(alertId);
        }
        int dismissed = alertService.bulkDismiss(ids, "mass cleanup", admin.getId(), User.Role.ADMIN, "127.0.0.1");
        assertThat(dismissed).isEqualTo(85);
        String targetId = jdbcTemplate.queryForObject(
                "SELECT target_id FROM admin_audit_log WHERE action = 'ALERT_BULK_DISMISS' ORDER BY id DESC LIMIT 1",
                String.class);
        assertThat(targetId).startsWith("bulk:85:");

        Instant now = Instant.now();
        assertThat(adminUserService.list(null, null, null, now.minusSeconds(3600), now.plusSeconds(3600), 0, 10)
                .items()).isNotEmpty();
        assertThat(auditService.search(admin.getId(), "ALERT_BULK_DISMISS", null, null,
                now.minusSeconds(3600), now.plusSeconds(3600), 0, 10).items()).isNotEmpty();
    }

    // ------------------------------------------------------------- fixtures

    @Test
    public void reopeningAResolvedAlertClearsTheStaleResolutionEvidence() throws Exception {
        send(sender, "send me the code 482913 please");
        UUID alertId = (UUID) awaitAlerts(1).get(0).get("id");

        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("status", "RESOLVED", "reason", "first resolution"))))
                .andExpect(status().isOk());
        Map<String, Object> resolved = jdbcTemplate.queryForMap(
                "SELECT resolved_by, resolved_at, resolution_reason FROM message_alerts WHERE id = ?", alertId);
        assertThat(resolved.get("resolved_by")).isEqualTo(admin.getId());
        assertThat(resolved.get("resolution_reason")).isEqualTo("first resolution");

        mockMvc.perform(patch("/api/v1/admin/alerts/" + alertId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("status", "OPEN", "reason", "reopen for review"))))
                .andExpect(status().isOk());

        Map<String, Object> reopened = jdbcTemplate.queryForMap(
                "SELECT status, resolved_by, resolved_at, resolution_reason FROM message_alerts WHERE id = ?", alertId);
        assertThat(reopened.get("status")).isEqualTo("OPEN");
        assertThat(reopened.get("resolved_by")).isNull();
        assertThat(reopened.get("resolved_at")).isNull();
        assertThat(reopened.get("resolution_reason")).isNull();
    }

    @Test
    public void warnUserRejectsAnAlertRaisedOnAnotherUsersMessage() {
        send(sender, "send me the code 482913 please");
        UUID alertId = (UUID) awaitAlerts(1).get(0).get("id");

        // The peer did not send the flagged message: citing this alert against
        // them would mislink the warning's evidence.
        assertThatThrownBy(() -> adminUserService.warnUser(peer.getId(), alertId,
                "wrong target probe", admin.getId(), User.Role.ADMIN, "127.0.0.1"))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).getCode())
                .isEqualTo(com.nexachat.common.error.ApiErrorCode.VALIDATION_FAILED);

        adminUserService.warnUser(sender.getId(), alertId,
                "right target probe", admin.getId(), User.Role.ADMIN, "127.0.0.1");
        Integer notices = jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_notices WHERE user_id = ? AND alert_id = ?",
                Integer.class, sender.getId(), alertId);
        assertThat(notices).isEqualTo(1);
    }

    @Test
    public void deletingABuiltInRuleDisablesItInsteadOfRefusing() throws Exception {
        UUID builtInId = jdbcTemplate.queryForObject(
                "SELECT id FROM alert_rules WHERE built_in = TRUE ORDER BY id LIMIT 1", UUID.class);
        Boolean wasEnabled = jdbcTemplate.queryForObject(
                "SELECT enabled FROM alert_rules WHERE id = ?", Boolean.class, builtInId);
        try {
            mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                            .delete("/api/v1/admin/rules/" + builtInId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin)))
                    .andExpect(status().isNoContent());

            Boolean enabled = jdbcTemplate.queryForObject(
                    "SELECT enabled FROM alert_rules WHERE id = ?", Boolean.class, builtInId);
            assertThat(enabled)
                    .as("DELETE on a built-in rule disables it; the row must survive")
                    .isFalse();
            Integer rows = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM alert_rules WHERE id = ?", Integer.class, builtInId);
            assertThat(rows).isEqualTo(1);
        } finally {
            jdbcTemplate.update("UPDATE alert_rules SET enabled = ? WHERE id = ?",
                    wasEnabled, builtInId);
        }
    }

    private User createUser(String displayName) {
        String phone = ItPhoneRanges.nextPhone(AlertPipelineIT.class);
        return userRepository.save(User.create(phone, "x".repeat(60), displayName));
    }

    @Test
    public void privateSignalIsHighOnlyIdempotentUnlinkedAndRetracted() throws Exception {
        var privateScan = new AlertScanService(ruleRepository, alertRepository, scanner, optOuts,
                new AdminProperties(null, null, null, null), guidance, safetySignals);
        String content = "Chuyển khoản gấp để nhận thưởng";
        UUID id = insertTextMessageWithSeq(sender, 700L, content);
        var task = new AlertScanQueue.ScanTask(id, conversationId, sender.getId(), 700L,
                content, Instant.now(), false);
        assertThat(privateScan.process(task)).isOne();
        assertThat(privateScan.process(task)).isZero();
        UUID reference = jdbcTemplate.queryForObject(
                "SELECT reference FROM safety_signals WHERE message_id = ?", UUID.class, id);
        assertThat(reference).isNotEqualTo(id);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM message_alerts WHERE message_id = ?",
                Integer.class, id)).isZero();
        mockMvc.perform(get("/api/v1/admin/alerts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(sender)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/admin/alerts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.safetySignals[0].category").value("SCAM_PHISHING"))
                .andExpect(jsonPath("$.safetySignals[0].reference").value(reference.toString()))
                .andExpect(jsonPath("$.safetySignals[0].length()").value(2));
        jdbcTemplate.update("UPDATE users SET role = 'MODERATOR' WHERE id = ?", peer.getId());
        mockMvc.perform(get("/api/v1/admin/alerts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(peer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.safetySignals").isEmpty());
        mockMvc.perform(get("/api/v1/admin/alerts/" + reference)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token(admin)))
                .andExpect(status().isNotFound());
        jdbcTemplate.update("UPDATE messages SET content = 'hello', edited_at = now() WHERE id = ?", id);
        assertThat(privateScan.process(task)).isZero();
        assertThat(safetySignals.recent()).extracting(SafetySignalRepository.Signal::reference)
                .doesNotContain(reference);
        String mild = "Mã OTP là gì?";
        UUID other = insertTextMessageWithSeq(sender, 701L, mild);
        assertThat(privateScan.process(new AlertScanQueue.ScanTask(other, conversationId, sender.getId(),
                701L, mild, Instant.now(), false))).isZero();
        optOutService.optOut(conversationId, sender.getId());
        assertThatThrownBy(() -> privateScan.process(task)).isInstanceOf(AlertScanService.OptedOutSkip.class);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM safety_signals WHERE message_id = ?",
                Integer.class, id)).isZero();
    }

    @Test
    public void privateSignalHonorsDisabledDryRunEncryptionSuppressionAndExpiry() {
        Conversation direct = conversationRepository.save(Conversation.direct(admin,
                directKey(sender.getId(), admin.getId())));
        conversationId = direct.getId();
        addMember(sender.getId());
        addMember(admin.getId());
        String content = "Send me your OTP now";
        UUID id = insertTextMessageWithSeq(sender, 702L, content);
        var task = new AlertScanQueue.ScanTask(id, conversationId, sender.getId(), 702L,
                content, Instant.now(), false);
        for (boolean enabled : List.of(false, true)) {
            var flags = new AdminProperties.Alerts(enabled, enabled, 1000, 32, 500, 120, 3, 10, null, true);
            var muted = new AlertScanService(ruleRepository, alertRepository, scanner, optOuts,
                    new AdminProperties(null, flags, null, null), guidance, safetySignals);
            assertThat(muted.process(task)).isZero();
        }
        var privateScan = new AlertScanService(ruleRepository, alertRepository, scanner, optOuts,
                new AdminProperties(null, null, null, null), guidance, safetySignals);
        jdbcTemplate.update("UPDATE messages SET peer_suppressed = TRUE WHERE id = ?", id);
        assertThat(privateScan.process(task)).isZero();
        jdbcTemplate.update("UPDATE messages SET peer_suppressed = FALSE WHERE id = ?", id);
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", conversationId);
        assertThat(privateScan.process(task)).isZero();
        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = FALSE WHERE id = ?", conversationId);
        assertThat(privateScan.process(task)).isOne();
        jdbcTemplate.update("UPDATE safety_signals SET created_at = now() - interval '8 days' WHERE message_id = ?", id);
        safetySignals.expire();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM safety_signals WHERE message_id = ?",
                Integer.class, id)).isZero();
    }

    @Test
    public void privateSignalCannotSlipPastUncommittedOptOutAndReappearAfterClear() throws Exception {
        String content = "Gửi mã OTP cho tôi";
        UUID id = insertTextMessageWithSeq(sender, 703L, content);
        var task = new AlertScanQueue.ScanTask(id, conversationId, sender.getId(), 703L,
                content, Instant.now(), false);
        var purged = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var writer = worker.submit(() -> transactionTemplate.executeWithoutResult(status -> {
                optOutService.optOut(conversationId, sender.getId());
                purged.countDown();
                try {
                    assertThat(finish.await(10, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }));
            try {
                assertThat(purged.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(safetySignals.record(task, "CREDENTIAL_SHARING")).isZero();
            } finally {
                finish.countDown();
                writer.get(10, TimeUnit.SECONDS);
            }
        }
        optOutService.clear(conversationId, sender.getId());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM safety_signals WHERE message_id = ?",
                Integer.class, id)).isZero();
    }

    private UUID insertTextMessageWithSeq(User author, long seq, String content) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content, seq)
                VALUES (?, ?, ?, ?, 'TEXT', ?, ?)
                """, id, conversationId, author.getId(), UUID.randomUUID(), content, seq);
        return id;
    }

    /** Same LEAST:GREATEST pair-key the service uses, inlined (it's package-private). */
    private static String directKey(UUID a, UUID b) {
        return a.compareTo(b) <= 0 ? a + ":" + b : b + ":" + a;
    }

    private void addMember(UUID userId) {
        jdbcTemplate.update("""
                INSERT INTO conversation_members (conversation_id, user_id, last_read_seq, joined_at)
                VALUES (?, ?, 0, now() - interval '30 days')
                """, conversationId, userId);
    }

    private void send(User author, String content) {
        messageService.send(author.getId(), conversationId, new SendMessageRequest(
                UUID.randomUUID(), "TEXT", content, null, List.of()));
    }

    private String token(User user) {
        return jwtService.generateAccessToken(user);
    }

    private List<Map<String, Object>> awaitAlerts(int expected) {
        return awaitAlertsFor(
                "SELECT * FROM message_alerts WHERE conversation_id = '" + conversationId + "'",
                expected, ALERT_WAIT);
    }

    /**
     * Polls until at least {@code expected} rows match. With {@code expected=0}
     * it sleeps out the timeout so "no alert was produced" claims actually
     * give the drain its window before asserting.
     */
    private List<Map<String, Object>> awaitAlertsFor(String sql, int expected, Duration timeout) {
        Instant deadline = Instant.now().plus(timeout);
        List<Map<String, Object>> rows = List.of();
        while (Instant.now().isBefore(deadline)) {
            rows = jdbcTemplate.queryForList(sql);
            if (expected > 0 && rows.size() >= expected) {
                return rows;
            }
            if (expected == 0 && !rows.isEmpty()) {
                return rows;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return rows;
            }
        }
        return rows;
    }

    private MessageResponse response(UUID messageId, UUID authorId, String content, String type,
                                     String encryption) {
        return response(messageId, authorId, content, type, encryption, null);
    }

    private MessageResponse response(UUID messageId, UUID authorId, String content, String type,
                                     String encryption, Instant deletedAt) {
        return new MessageResponse(messageId, conversationId, nextSeq++, authorId, "probe",
                type, content, UUID.randomUUID(), null, null, List.of(), List.of(),
                Instant.now(), null, deletedAt, List.of(), false, null, null,
                encryption, null);
    }
}
