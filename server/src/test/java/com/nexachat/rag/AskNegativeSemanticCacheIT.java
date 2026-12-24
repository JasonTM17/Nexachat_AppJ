package com.nexachat.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.service.JwtService;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.testutil.ItPhoneRanges;
import com.nexachat.user.entity.User;
import com.nexachat.user.repository.UserRepository;
import com.nexachat.user.service.UserSettingsService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import java.io.IOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
/**
 * End-to-end RAG cache evidence on real PostgreSQL with a fake LLM: short-TTL
 * negative cache replay/invalidation, and semantic skeleton paraphrase replay
 * under the default local lexical embedding.
 */
@SpringBootTest
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("it")
public class AskNegativeSemanticCacheIT {

    private static final FakeOpenAiServer LLM = startServer();
    private static final AtomicInteger LLM_CALLS = new AtomicInteger();
    private static final AtomicReference<String> RESPONSE_KIND = new AtomicReference<>("abstain");
    private static final Pattern PROMPT_ITEM = Pattern.compile("\"i\":(\\d+),\"sender\"");

    @DynamicPropertySource
    public static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url",
                () -> env("IT_DB_URL", "jdbc:postgresql://localhost:5433/nexachat_test"));
        registry.add("spring.datasource.username", () -> env("IT_DB_USER", "nexachat"));
        registry.add("spring.datasource.password", () -> env("IT_DB_PASSWORD", "nexachat"));
        registry.add("nexachat.summary.llm.enabled", () -> true);
        registry.add("nexachat.summary.llm.api-key", () -> "test-only-key");
        registry.add("nexachat.summary.llm.base-url", LLM::baseUrl);
        registry.add("nexachat.summary.llm.model", () -> "test-model");
        registry.add("nexachat.summary.llm.timeout-ms", () -> 5_000);
    }

    @AfterAll
    public static void closeServer() {
        LLM.close();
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
    private UserSettingsService userSettingsService;
    @Autowired
    private JwtService jwtService;

    private User caller;
    private User peer;
    private UUID conversationId;
    private UUID budgetMessageId;
    private UUID scheduleMessageId;

    @BeforeEach
    public void createFixture() {
        LLM_CALLS.set(0);
        RESPONSE_KIND.set("abstain");
        LLM.handle((exchange, body, authorization) -> {
            LLM_CALLS.incrementAndGet();
            String kind = RESPONSE_KIND.get();
            if ("abstain".equals(kind)) {
                FakeOpenAiServer.respond(exchange, 200,
                        FakeOpenAiServer.jsonResponse("{\"answer\":null,\"citations\":[]}"));
                return;
            }
            String answer = "en".equals(kind)
                    ? "The budget was approved for the release plan."
                    : "Ngân sách đã được phê duyệt cho kế hoạch phát hành.";
            String content = "{\"answer\":" + FakeOpenAiServer.quote(answer)
                    + ",\"citations\":[" + promptIndex(body) + "]}";
            FakeOpenAiServer.respond(exchange, 200, FakeOpenAiServer.jsonResponse(content));
        });

        caller = createUser("Ask cache caller");
        peer = createUser("Ask cache peer");
        jdbcTemplate.update("UPDATE users SET ai_summary_consent = TRUE WHERE id = ?", caller.getId());
        Conversation conversation = conversationRepository.save(
                Conversation.group(caller, "Ask negative semantic cache fixture"));
        conversationId = conversation.getId();
        addMember(caller.getId());
        addMember(peer.getId());
        budgetMessageId = addMessage(peer.getId(),
                "Ngân sách đã được phê duyệt cho kế hoạch phát hành trong quý tới.");
        scheduleMessageId = addMessage(caller.getId(),
                "Lịch họp tổng kết dự kiến diễn ra vào chiều thứ Sáu.");
    }

    @AfterEach
    public void removeFixture() {
        if (conversationId != null) {
            jdbcTemplate.update("DELETE FROM conversations WHERE id = ?", conversationId);
        }
        for (User user : new User[]{caller, peer}) {
            if (user != null) {
                jdbcTemplate.update("DELETE FROM users WHERE id = ?", user.getId());
            }
        }
    }

    @Test
    public void abstainedAnswerReplaysFromShortLivedNegativeCacheAndCountsRateLimit() throws Exception {
        String question = "Summarize the quarterly marketing budget for next year.";

        JsonNode first = ask(caller, question, "EN");
        assertThat(first.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(first.path("notFoundReason").asText()).isEqualTo("NO_EVIDENCE");
        assertThat(first.path("usage").path("cached").asBoolean()).isFalse();
        assertThat(first.path("provenance").path("llmAttempted").asBoolean()).isTrue();
        assertThat(first.path("provenance").path("cacheType").isMissingNode()).isTrue();
        assertThat(LLM_CALLS.get()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT count(*) FROM rag_ask_cache
                WHERE conversation_id = ? AND payload_json->>'mode' = 'NOT_FOUND'
                """, Integer.class, conversationId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT expires_at > now() + interval '9 minutes'
                   AND expires_at < now() + interval '11 minutes'
                FROM rag_ask_cache WHERE conversation_id = ?
                """, Boolean.class, conversationId)).isTrue();

        JsonNode replay = ask(caller, question, "EN");
        assertThat(replay.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(replay.path("notFoundReason").asText()).isEqualTo("NO_EVIDENCE");
        assertThat(replay.path("answer").isNull()).isTrue();
        assertThat(replay.path("citations").isEmpty()).isTrue();
        assertThat(replay.path("retryable").asBoolean()).isFalse();
        assertThat(replay.path("usage").path("cached").asBoolean()).isTrue();
        assertThat(replay.path("usage").path("llmCalls").asInt()).isZero();
        assertThat(replay.path("provenance").path("originMode").asText()).isEqualTo("NOT_FOUND");
        assertThat(replay.path("provenance").path("cacheType").asText()).isEqualTo("negative");
        assertThat(replay.path("provenance").path("llmAttempted").asBoolean()).isTrue();
        assertThat(replay.path("clarificationHint").asText()).isNotBlank();
        assertThat(replay.path("suggestedQuestions").size()).isBetween(1, 3);
        assertThat(LLM_CALLS.get()).isEqualTo(1);

        // Rate limits still count cached negative replays.
        assertThat(jdbcTemplate.queryForObject("""
                SELECT request_count FROM rag_ask_request_limits
                WHERE user_id = ? AND window_type = 'DAY'
                ORDER BY window_start DESC LIMIT 1
                """, Integer.class, caller.getId())).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT request_count FROM rag_ask_request_limits
                WHERE user_id = ? AND window_type = 'MINUTE'
                ORDER BY window_start DESC LIMIT 1
                """, Integer.class, caller.getId())).isEqualTo(2);

        // A new message advances the context sequence and invalidates the negative row.
        addMessage(peer.getId(), "Một tin nhắn mới làm thay đổi ngữ cảnh.");
        JsonNode afterAppend = ask(caller, question, "EN");
        assertThat(afterAppend.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(afterAppend.path("usage").path("cached").asBoolean()).isFalse();
        assertThat(afterAppend.path("provenance").path("cacheType").isMissingNode()).isTrue();
        assertThat(LLM_CALLS.get()).isEqualTo(2);
    }

    @Test
    public void optOutPurgesTheNegativeCacheRow() throws Exception {
        String question = "Summarize the quarterly marketing budget for next year.";
        assertThat(ask(caller, question, "EN").path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(ask(caller, question, "EN").path("usage").path("cached").asBoolean()).isTrue();
        assertThat(LLM_CALLS.get()).isEqualTo(1);

        mockMvc.perform(put("/api/v1/conversations/" + conversationId + "/ai-opt-out")
                        .header("Authorization", bearer(peer)))
                .andExpect(status().isOk());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM rag_ask_cache WHERE conversation_id = ?",
                Integer.class, conversationId)).isZero();

        JsonNode afterOptOut = ask(caller, question, "EN");
        assertThat(afterOptOut.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(afterOptOut.path("usage").path("cached").asBoolean()).isFalse();
        assertThat(LLM_CALLS.get()).isEqualTo(2);
    }

    @Test
    public void recallPurgesTheNegativeCacheRow() throws Exception {
        String question = "Summarize the quarterly marketing budget for next year.";
        assertThat(ask(caller, question, "EN").path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(ask(caller, question, "EN").path("usage").path("cached").asBoolean()).isTrue();
        assertThat(LLM_CALLS.get()).isEqualTo(1);

        mockMvc.perform(delete("/api/v1/conversations/{c}/messages/{m}", conversationId, scheduleMessageId)
                        .header("Authorization", bearer(caller)))
                .andExpect(status().isNoContent());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM rag_ask_cache WHERE conversation_id = ?",
                Integer.class, conversationId)).isZero();

        JsonNode afterRecall = ask(caller, question, "EN");
        assertThat(afterRecall.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(afterRecall.path("usage").path("cached").asBoolean()).isFalse();
        assertThat(LLM_CALLS.get()).isEqualTo(2);
    }

    @Test
    public void consentRevocationAndReEnableUseANewConsentEpochForNegativeRows() throws Exception {
        String question = "Summarize the quarterly marketing budget for next year.";
        assertThat(ask(caller, question, "EN").path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(ask(caller, question, "EN").path("usage").path("cached").asBoolean()).isTrue();
        assertThat(LLM_CALLS.get()).isEqualTo(1);

        userSettingsService.updateSettings(caller.getId(), null, null, false);
        JsonNode withoutConsent = ask(caller, question, "EN");
        assertThat(withoutConsent.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(withoutConsent.path("usage").path("cached").asBoolean()).isFalse();
        assertThat(LLM_CALLS.get()).isEqualTo(1);

        userSettingsService.updateSettings(caller.getId(), null, null, true);
        JsonNode afterReEnable = ask(caller, question, "EN");
        assertThat(afterReEnable.path("mode").asText()).isEqualTo("NOT_FOUND");
        assertThat(afterReEnable.path("usage").path("cached").asBoolean()).isFalse();
        assertThat(afterReEnable.path("provenance").path("cacheType").isMissingNode()).isTrue();
        assertThat(LLM_CALLS.get()).isEqualTo(2);

        JsonNode replay = ask(caller, question, "EN");
        assertThat(replay.path("usage").path("cached").asBoolean()).isTrue();
        assertThat(replay.path("provenance").path("cacheType").asText()).isEqualTo("negative");
        assertThat(LLM_CALLS.get()).isEqualTo(2);
    }

    @Test
    public void semanticSkeletonReplaysSummaryParaphraseAndDistinctQuestionsMiss() throws Exception {
        RESPONSE_KIND.set("vi");
        String canonical = "Tóm tắt nội dung chính của cuộc trò chuyện";
        JsonNode first = ask(caller, canonical, "VI");
        assertThat(first.path("mode").asText()).isEqualTo("LLM");
        assertThat(first.path("answer").asText()).contains("Ngân sách");
        assertThat(first.path("citations").size()).isPositive();
        assertThat(LLM_CALLS.get()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT payload_json->>'questionSkeleton' FROM rag_ask_cache WHERE conversation_id = ?
                """, String.class, conversationId)).isEqualTo("summarize");

        // P4 variant: cosine ~0.68 with the local lexical embedding, so only the skeleton matches.
        JsonNode paraphrase = ask(caller, "Tóm tắt cuộc trò chuyện giúp mình", "VI");
        assertThat(paraphrase.path("mode").asText()).isEqualTo("CACHE");
        assertThat(paraphrase.path("provenance").path("cacheType").asText()).isEqualTo("semantic");
        assertThat(paraphrase.path("answer").asText()).isEqualTo(first.path("answer").asText());
        assertThat(LLM_CALLS.get()).isEqualTo(1);

        // A different subject must not replay the summary.
        JsonNode budgetOnly = ask(caller, "Tóm tắt nội dung chính của cuộc trò chuyện về ngân sách", "VI");
        assertThat(budgetOnly.path("mode").asText()).isEqualTo("LLM");
        assertThat(LLM_CALLS.get()).isEqualTo(2);

        // Contradictory action lists keep "đã" vs "chưa" distinct.
        JsonNode done = ask(caller, "Tóm tắt những việc đã làm", "VI");
        assertThat(done.path("mode").asText()).isEqualTo("LLM");
        assertThat(LLM_CALLS.get()).isEqualTo(3);
        JsonNode notDone = ask(caller, "Tóm tắt những việc chưa làm", "VI");
        assertThat(notDone.path("mode").asText()).isEqualTo("LLM");
        assertThat(LLM_CALLS.get()).isEqualTo(4);

        // English paraphrase: cosine ~0.46, skeleton "summarize" matches in the same language.
        RESPONSE_KIND.set("en");
        JsonNode english = ask(caller, "Summarize the main points of this chat", "EN");
        assertThat(english.path("mode").asText()).isEqualTo("LLM");
        assertThat(LLM_CALLS.get()).isEqualTo(5);
        JsonNode englishParaphrase = ask(caller, "Catch me up on this conversation", "EN");
        assertThat(englishParaphrase.path("mode").asText()).isEqualTo("CACHE");
        assertThat(englishParaphrase.path("provenance").path("cacheType").asText()).isEqualTo("semantic");
        assertThat(LLM_CALLS.get()).isEqualTo(5);
    }

    private JsonNode ask(User user, String question, String language) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of("question", question, "language", language));
        String response = mockMvc.perform(post("/api/v1/conversations/" + conversationId + "/ask")
                        .header("Authorization", bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response);
    }

    private static int promptIndex(String requestBody) {
        Matcher matcher = PROMPT_ITEM.matcher(requestBody);
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : 1;
    }

    private String bearer(User user) {
        return "Bearer " + jwtService.generateAccessToken(user);
    }

    private User createUser(String displayName) {
        String phone = ItPhoneRanges.nextPhone(AskNegativeSemanticCacheIT.class);
        return userRepository.save(User.create(phone, "x".repeat(60), displayName));
    }

    private void addMember(UUID userId) {
        // Keep admission strictly before the Java-timestamped fixture messages so the
        // context snapshot and cache replay path are deterministic.
        jdbcTemplate.update("INSERT INTO conversation_members (conversation_id, user_id, joined_at, last_read_seq)"
                + " VALUES (?, ?, now() - interval '5 minutes', 0)", conversationId, userId);
    }

    private UUID addMessage(UUID senderId, String content) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO messages
                    (id, conversation_id, sender_id, client_message_id, type, content, created_at)
                VALUES (?, ?, ?, ?, 'TEXT', CAST(? AS text), ?)
                """, id, conversationId, senderId, UUID.randomUUID(), content,
                OffsetDateTime.ofInstant(Instant.now(), ZoneOffset.UTC));
        return id;
    }

    private static FakeOpenAiServer startServer() {
        try {
            return new FakeOpenAiServer();
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return (value == null || value.isBlank()) ? fallback : value;
    }
}
