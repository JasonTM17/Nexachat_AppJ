package com.nexachat.admin;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.GlobalExceptionHandler;
import com.nexachat.testutil.PostgresTestDatabase;
import com.nexachat.user.entity.User;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.nexachat.admin.controller.SafetySignalController;
import com.nexachat.admin.repository.SafetySignalRepository;
/**
 * ADMIN-only paged reference-only message safety signals: visibility mirrors
 * the alert preview (seven days, current edit, live plaintext/non-E2EE/no
 * opt-out), filters/pagination work, and no message id, sender or content is
 * ever returned.
 */
class SafetySignalsEndpointTest {

    private static final AtomicInteger PHONE_SEQ = new AtomicInteger(0);

    private static PostgresTestDatabase database;
    private static JdbcTemplate jdbc;
    private static SafetySignalRepository repository;
    private static MockMvc mockMvc;
    private static UUID adminId;
    private static UUID moderatorId;
    private static UUID auditorId;
    private static UUID regularId;

    private UUID eligibleRecentRef;
    private UUID eligibleOtherRef;
    private Instant now;

    @BeforeAll
    static void startDatabase() {
        database = PostgresTestDatabase.create("safety-signals-page");
        DataSource dataSource = database.dataSource();
        Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(dataSource);
        repository = new SafetySignalRepository(jdbc);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new SafetySignalController(repository))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        adminId = createUser("Signals Admin", "ADMIN");
        moderatorId = createUser("Signals Mod", "MODERATOR");
        auditorId = createUser("Signals Auditor", "AUDITOR");
        regularId = createUser("Signals User", "USER");
    }

    @AfterAll
    static void stopDatabase() {
        if (database != null) {
            database.close();
        }
    }

    @BeforeEach
    void seedSignals() {
        jdbc.update("DELETE FROM safety_signals");
        jdbc.update("DELETE FROM conversation_ai_opt_outs");
        jdbc.update("DELETE FROM message_alerts");
        jdbc.update("DELETE FROM messages");
        jdbc.update("DELETE FROM conversations");
        now = Instant.now();

        UUID chat = createConversation(false);
        UUID e2eeChat = createConversation(true);
        UUID optedOutChat = createConversation(false);
        jdbc.update("INSERT INTO conversation_ai_opt_outs (conversation_id, user_id) VALUES (?, ?)",
                optedOutChat, regularId);

        UUID recentMessage = insertMessage(chat, "TEXT", "send the code now", now.minus(1, ChronoUnit.HOURS),
                null, false, null);
        eligibleRecentRef = insertSignal(recentMessage, "SCAM_PHISHING", null, now.minus(1, ChronoUnit.HOURS));

        UUID olderMessage = insertMessage(chat, "TEXT", "threat text", now.minus(3, ChronoUnit.HOURS),
                null, false, null);
        eligibleOtherRef = insertSignal(olderMessage, "SELF_HARM", null, now.minus(3, ChronoUnit.HOURS));

        // Stale edit: the message changed after the signal was recorded.
        UUID staleMessage = insertMessage(chat, "TEXT", "edited text", now.minus(2, ChronoUnit.HOURS),
                null, false, null);
        jdbc.update("UPDATE messages SET edited_at = ? WHERE id = ?",
                Timestamp.from(now.minus(30, ChronoUnit.MINUTES)), staleMessage);
        insertSignal(staleMessage, "SCAM_PHISHING", now.minus(1, ChronoUnit.HOURS),
                now.minus(2, ChronoUnit.HOURS));

        // Older than the seven-day window.
        UUID oldMessage = insertMessage(chat, "TEXT", "old text", now.minus(8, ChronoUnit.DAYS),
                null, false, null);
        insertSignal(oldMessage, "SCAM_PHISHING", null, now.minus(8, ChronoUnit.DAYS));

        // Excluded privacy/state guards.
        UUID e2eeMessage = insertMessage(e2eeChat, "TEXT", "e2ee text", now.minus(1, ChronoUnit.HOURS),
                null, false, null);
        insertSignal(e2eeMessage, "SCAM_PHISHING", null, now.minus(1, ChronoUnit.HOURS));
        UUID optedOutMessage = insertMessage(optedOutChat, "TEXT", "opted out text",
                now.minus(1, ChronoUnit.HOURS), null, false, null);
        insertSignal(optedOutMessage, "SCAM_PHISHING", null, now.minus(1, ChronoUnit.HOURS));
        UUID deletedMessage = insertMessage(chat, "TEXT", "deleted text", now.minus(1, ChronoUnit.HOURS),
                now.minus(30, ChronoUnit.MINUTES), false, null);
        insertSignal(deletedMessage, "SCAM_PHISHING", null, now.minus(1, ChronoUnit.HOURS));
        UUID suppressedMessage = insertMessage(chat, "TEXT", "suppressed text",
                now.minus(1, ChronoUnit.HOURS), null, true, null);
        insertSignal(suppressedMessage, "SCAM_PHISHING", null, now.minus(1, ChronoUnit.HOURS));
        UUID encryptedMessage = insertMessage(e2eeChat, "TEXT", "cipher", now.minus(1, ChronoUnit.HOURS),
                null, false, "E2EE_V1");
        insertSignal(encryptedMessage, "SCAM_PHISHING", null, now.minus(1, ChronoUnit.HOURS));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void adminGetsPagedMetadataWithoutMessageIdentifiersOrContent() throws Exception {
        signIn(adminId, "ADMIN");
        MvcResult result = mockMvc.perform(get("/api/v1/admin/safety-signals"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control",
                        org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(25))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.items.length()").value(2))
                .andReturn();

        String body = result.getResponse().getContentAsString();
        JsonNode page = new ObjectMapper().readTree(body);
        JsonNode first = page.path("items").get(0);
        assertThat(first.size()).isEqualTo(4);
        assertThat(first.path("reference").asText()).isEqualTo(eligibleRecentRef.toString());
        assertThat(first.path("category").asText()).isEqualTo("SCAM_PHISHING");
        assertThat(first.path("createdAt").asText()).isNotBlank();
        assertThat(first.path("expiresAt").asText()).isNotBlank();
        assertThat(page.path("items").get(1).path("reference").asText())
                .isEqualTo(eligibleOtherRef.toString());
        assertThat(body)
                .doesNotContain("send the code now", "threat text", "edited text",
                        "messageId", "senderId", "conversationId", "content");
    }

    @Test
    void filtersByCategoryRangeAndPaginationWithClampedBounds() throws Exception {
        signIn(adminId, "ADMIN");
        mockMvc.perform(get("/api/v1/admin/safety-signals").param("category", "self_harm"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].reference").value(eligibleOtherRef.toString()));

        mockMvc.perform(get("/api/v1/admin/safety-signals")
                        .param("from", now.minus(2, ChronoUnit.HOURS).toString())
                        .param("to", now.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].reference").value(eligibleRecentRef.toString()));

        mockMvc.perform(get("/api/v1/admin/safety-signals")
                        .param("page", "1").param("size", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(1))
                .andExpect(jsonPath("$.total").value(2))
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.items[0].reference").value(eligibleOtherRef.toString()));

        mockMvc.perform(get("/api/v1/admin/safety-signals").param("page", "-5").param("size", "1000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(100));

        mockMvc.perform(get("/api/v1/admin/safety-signals").param("category", "BOGUS"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @Test
    void onlyAdminCanReadReferenceOnlySignals() throws Exception {
        String path = "/api/v1/admin/safety-signals";
        mockMvc.perform(get(path)).andExpect(status().isUnauthorized());

        signIn(moderatorId, "MODERATOR");
        mockMvc.perform(get(path))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        signIn(auditorId, "AUDITOR");
        mockMvc.perform(get(path))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_ADMIN"));
        signIn(regularId, "USER");
        mockMvc.perform(get(path))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    private static UUID createUser(String displayName, String role) {
        return jdbc.queryForObject("""
                INSERT INTO users (phone, password_hash, display_name, role)
                VALUES (?, 'x', ?, ?) RETURNING id
                """, UUID.class, "+8490009" + String.format("%04d", PHONE_SEQ.incrementAndGet()),
                displayName, role);
    }

    private static UUID createConversation(boolean e2ee) {
        if (e2ee) {
            return jdbc.queryForObject("""
                    INSERT INTO conversations (type, direct_key, created_by, e2ee_enabled)
                    VALUES ('DIRECT', ?, ?, TRUE) RETURNING id
                    """, UUID.class, "signals-e2ee-" + UUID.randomUUID(), adminId);
        }
        return jdbc.queryForObject("""
                INSERT INTO conversations (type, created_by, e2ee_enabled)
                VALUES ('GROUP', ?, FALSE) RETURNING id
                """, UUID.class, adminId);
    }

    private static UUID insertMessage(UUID conversationId, String type, String content,
                                      Instant createdAt, Instant deletedAt, boolean suppressed,
                                      String encryption) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type,
                                      content, created_at, deleted_at, peer_suppressed, encryption,
                                      e2ee_envelopes)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                """, id, conversationId, regularId, UUID.randomUUID(), type, content,
                Timestamp.from(createdAt), deletedAt == null ? null : Timestamp.from(deletedAt),
                suppressed, encryption, encryption == null ? null : "{}");
        return id;
    }

    private static UUID insertSignal(UUID messageId, String category, Instant editedAt,
                                     Instant createdAt) {
        UUID reference = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO safety_signals (message_id, reference, category, edited_at, created_at)
                VALUES (?, ?, ?, ?, ?)
                """, messageId, reference, category,
                editedAt == null ? null : Timestamp.from(editedAt),
                Timestamp.from(createdAt));
        return reference;
    }

    private static void signIn(UUID userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(new JwtPrincipal(userId), null,
                        List.of(() -> "ROLE_" + role)));
    }
}
