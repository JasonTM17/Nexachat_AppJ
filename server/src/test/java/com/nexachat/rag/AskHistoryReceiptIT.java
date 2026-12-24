package com.nexachat.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.testutil.FeatureItSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
public class AskHistoryReceiptIT extends FeatureItSupport {
    private static final FakeOpenAiServer LLM = startServer();
    private static final String QUESTION = "When is the server migration scheduled?";
    private static final String BROAD_QUESTION = "Please summarize the budget approval and the project value "
            + "from the team discussion, including the release plan, review status, rollout timing "
            + "and every other relevant milestone we discussed together.";
    private static final String TOKEN_ENDPOINT = "/ask/history/validate";

    @DynamicPropertySource
    public static void providerProperties(DynamicPropertyRegistry registry) {
        registry.add("nexachat.summary.llm.enabled", () -> true);
        registry.add("nexachat.summary.llm.api-key", () -> "test-only-key");
        registry.add("nexachat.summary.llm.base-url", LLM::baseUrl);
        registry.add("nexachat.summary.llm.model", () -> "test-model");
        registry.add("nexachat.summary.llm.timeout-ms", () -> 5_000);
    }

    @Autowired
    private ConversationRepository conversationRepository;
    @MockitoSpyBean
    private Clock clock;

    private final List<UUID> ownedConversations = new ArrayList<>();
    private Actor caller;
    private Actor peer;
    private Actor outsider;
    private UUID conversationId;
    private UUID citedId;
    private UUID uncitedId;

    @BeforeEach
    public void createFixture() {
        caller = newUser("Ask history caller");
        peer = newUser("Ask history peer");
        outsider = newUser("Ask history outsider");
        conversationId = newConversation();
        citedId = addText(caller, "The server migration is scheduled for March 14 at 02:00.");
        uncitedId = addText(peer, "Lunch for the workshop is in the west room.");
    }

    @AfterEach
    public void removeFixture() {
        for (UUID id : ownedConversations) {
            jdbcTemplate.update("DELETE FROM conversations WHERE id = ?", id);
        }
        for (Actor actor : new Actor[] {caller, peer, outsider}) {
            if (actor != null) {
                jdbcTemplate.update("DELETE FROM users WHERE id = ?", actor.id());
            }
        }
    }

    @AfterAll
    public static void closeProvider() {
        LLM.close();
    }

    @Test
    public void checksEachReceiptInOrderWithoutReturningTheAnswer() throws Exception {
        String receipt = currentReceipt();
        int providerCalls = LLM.requestCount();

        assertValidation(caller, conversationId, List.of(receipt, "unknown-receipt", receipt),
                List.of(true, false, true));
        assertValidation(peer, conversationId, List.of(receipt), List.of(false));
        assertValidation(caller, newConversation(), List.of(receipt), List.of(false));
        validate(outsider, conversationId, List.of(receipt))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));

        assertThat(LLM.requestCount()).isEqualTo(providerCalls);
    }

    @Test
    public void rejectsAnOversizedValidationBatch() throws Exception {
        validate(caller, conversationId, Collections.nCopies(100, "unknown-receipt"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }

    @ParameterizedTest
    @EnumSource(SourceChange.class)
    public void invalidatesHistoryWhenAnUncitedSourceOrItsPermissionChanges(SourceChange change) throws Exception {
        String receipt = currentReceipt();
        assertValidation(caller, conversationId, List.of(receipt), List.of(true));

        switch (change) {
            case EDIT -> jdbcTemplate.update("UPDATE messages SET content = ? WHERE id = ?",
                    "Lunch moved to the east room.", uncitedId);
            case RECALL -> jdbcTemplate.update("UPDATE messages SET deleted_at = now() WHERE id = ?", uncitedId);
            case OPT_OUT -> putAs(peer, conversationPath(conversationId) + "/ai-opt-out")
                    .andExpect(status().isOk());
            case OPT_OUT_THEN_CLEAR -> {
                putAs(peer, conversationPath(conversationId) + "/ai-opt-out").andExpect(status().isOk());
                deleteAs(peer, conversationPath(conversationId) + "/ai-opt-out").andExpect(status().isOk());
            }
        }

        assertValidation(caller, conversationId, List.of(receipt), List.of(false));
    }

    @Test
    public void restoringTheSameConsentValueDoesNotRestoreOldHistory() throws Exception {
        setConsent(true);
        String receipt = currentReceipt();
        assertValidation(caller, conversationId, List.of(receipt), List.of(true));

        setConsent(false);
        assertValidation(caller, conversationId, List.of(receipt), List.of(false));
        setConsent(true);
        assertValidation(caller, conversationId, List.of(receipt), List.of(false));
    }

    @Test
    public void rejoiningDoesNotRestoreHistoryFromEarlierAdmission() throws Exception {
        String receipt = currentReceipt();
        jdbcTemplate.update("DELETE FROM conversation_members WHERE conversation_id = ? AND user_id = ?",
                conversationId, caller.id());
        validate(caller, conversationId, List.of(receipt))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("NOT_MEMBER"));
        jdbcTemplate.update("INSERT INTO conversation_members (conversation_id, user_id) VALUES (?, ?)",
                conversationId, caller.id());

        assertValidation(caller, conversationId, List.of(receipt), List.of(false));
    }

    @Test
    public void anUncitedSourceCanExpireBeforeAnyDatabaseCleanup() throws Exception {
        Instant expiresAt = Instant.now().plusSeconds(300).truncatedTo(ChronoUnit.MILLIS);
        jdbcTemplate.update("UPDATE messages SET expires_at = ? WHERE id = ?",
                OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC), uncitedId);
        String receipt = currentReceipt();
        assertValidation(caller, conversationId, List.of(receipt), List.of(true));

        doReturn(expiresAt).when(clock).instant();

        assertValidation(caller, conversationId, List.of(receipt), List.of(false));
        assertThat(countRows("SELECT COUNT(*) FROM messages WHERE id = ? AND deleted_at IS NULL", uncitedId))
                .isEqualTo(1);
    }

    @Test
    public void switchingToEndToEndEncryptionInvalidatesAnEarlierReceipt() throws Exception {
        String directKey = java.util.stream.Stream.of(caller.id(), peer.id()).map(UUID::toString)
                .sorted().collect(java.util.stream.Collectors.joining(":"));
        jdbcTemplate.update("UPDATE conversations SET type = 'DIRECT', direct_key = ? WHERE id = ?",
                directKey, conversationId);
        String receipt = currentReceipt();
        assertValidation(caller, conversationId, List.of(receipt), List.of(true));

        jdbcTemplate.update("UPDATE conversations SET e2ee_enabled = TRUE WHERE id = ?", conversationId);

        assertValidation(caller, conversationId, List.of(receipt), List.of(false));
    }

    @Test
    public void verifiedFollowUpUsesItsProvedPriorTurnWhileLegacyTextIsOmitted() throws Exception {
        addText(caller, "The budget was approved for the release plan and project milestones.");
        addText(peer, "The secret project value is alpha-bravo. The review and rollout are ready.");
        setConsent(true);
        String exactQuestion = "\u2003" + QUESTION + "\u2003";
        JsonNode answer = lookupAnswer(exactQuestion);
        assertThat(answer.path("historyReceipt").asText()).isNotBlank();
        int initialCalls = LLM.requestCount();
        String budgetReply = "{\"answer\":\"The budget was approved.\",\"citations\":[1]}";
        LLM.handle((exchange, body, authorization) ->
                FakeOpenAiServer.respond(exchange, 200, FakeOpenAiServer.jsonResponse(budgetReply)));

        Map<String, String> verifiedTurn = Map.of("question", exactQuestion,
                "answer", answer.path("answer").asText(),
                "receipt", answer.path("historyReceipt").asText());
        ask(Map.of("question", BROAD_QUESTION, "verifiedPriorTurns", List.of(verifiedTurn)))
                .andExpect(jsonPath("$.mode").value("LLM"));
        JsonNode verifiedPrompt = providerPrompt(initialCalls);
        assertThat(verifiedPrompt.path("priorTurns").get(0).path("question").asText()).isEqualTo(exactQuestion);
        assertThat(verifiedPrompt.path("priorTurns").get(0).path("answer").asText()).contains("March 14");
        assertThat(verifiedPrompt.toString()).doesNotContain(verifiedTurn.get("receipt"));

        ask(Map.of("question", BROAD_QUESTION, "priorTurns", List.of(
                        Map.of("question", "Legacy fixture question", "answer", "Legacy fixture answer"))))
                .andExpect(jsonPath("$.mode").value("LLM"));
        JsonNode legacyPrompt = providerPrompt(initialCalls + 1);
        assertThat(legacyPrompt.has("priorTurns")).isFalse();
        assertThat(legacyPrompt.toString()).doesNotContain("Legacy fixture");
    }

    @Test
    public void invalidatedFollowUpDoesNotReachTheProvider() throws Exception {
        setConsent(true);
        JsonNode answer = lookupAnswer();
        Map<String, String> turn = Map.of("question", QUESTION, "answer", answer.path("answer").asText(),
                "receipt", answer.path("historyReceipt").asText());
        jdbcTemplate.update("UPDATE messages SET deleted_at = now() WHERE id = ?", uncitedId);
        int providerCalls = LLM.requestCount();

        ask(Map.of("question", BROAD_QUESTION, "verifiedPriorTurns", List.of(turn)))
                .andExpect(jsonPath("$.mode").value("NOT_FOUND"))
                .andExpect(jsonPath("$.notFoundReason").value("CONTEXT_CHANGED"));

        assertThat(LLM.requestCount()).isEqualTo(providerCalls);
    }

    private String currentReceipt() throws Exception {
        String receipt = lookupAnswer().path("historyReceipt").asText();
        assertThat(receipt).isNotBlank();
        return receipt;
    }

    private JsonNode lookupAnswer() throws Exception {
        return lookupAnswer(QUESTION);
    }

    private JsonNode lookupAnswer(String question) throws Exception {
        return json(ask(Map.of("question", question))
                .andExpect(jsonPath("$.mode").value("EXTRACTIVE"))
                .andExpect(jsonPath("$.answer").value(containsString("March 14")))
                .andExpect(jsonPath("$.citations[0].messageId").value(citedId.toString())));
    }

    private ResultActions ask(Object body) throws Exception {
        return postAs(caller, conversationPath(conversationId) + "/ask", body).andExpect(status().isOk());
    }

    private ResultActions validate(Actor actor, UUID targetConversation, List<String> receipts) throws Exception {
        return postAs(actor, conversationPath(targetConversation) + TOKEN_ENDPOINT, Map.of("receipts", receipts));
    }

    private void assertValidation(Actor actor, UUID targetConversation, List<String> receipts, List<Boolean> expected)
            throws Exception {
        JsonNode result = json(validate(actor, targetConversation, receipts)
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store"))));
        assertThat(result.size()).isEqualTo(2);
        assertThat(result.get("valid")).isEqualTo(objectMapper.valueToTree(expected));
        JsonNode reasons = result.get("reasons");
        assertThat(reasons.isArray()).isTrue();
        assertThat(reasons.size()).isEqualTo(expected.size());
        for (int i = 0; i < expected.size(); i++) {
            String reason = reasons.get(i).asText();
            if (expected.get(i)) {
                assertThat(reason).isEqualTo("VALID");
            } else {
                assertThat(reason).isIn("STALE", "REVOKED");
            }
        }
    }

    private JsonNode providerPrompt(int index) throws IOException {
        assertThat(LLM.requestCount()).isEqualTo(index + 1);
        String message = objectMapper.readTree(LLM.requests().get(index).body())
                .path("messages").get(1).path("content").asText();
        return objectMapper.readTree(message);
    }

    private void setConsent(boolean allowed) throws Exception {
        patchAs(caller, "/api/v1/users/me/settings", Map.of("aiSummaryConsent", allowed))
                .andExpect(status().isOk());
    }

    private UUID newConversation() {
        UUID id = conversationRepository.saveAndFlush(Conversation.group(
                userRepository.findById(caller.id()).orElseThrow(), "Ask history fixture")).getId();
        ownedConversations.add(id);
        for (Actor member : List.of(caller, peer)) {
            jdbcTemplate.update("INSERT INTO conversation_members (conversation_id, user_id, joined_at) VALUES (?, ?, ?)",
                    id, member.id(), OffsetDateTime.ofInstant(Instant.EPOCH, ZoneOffset.UTC));
        }
        return id;
    }

    private UUID addText(Actor author, String content) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO messages (id, conversation_id, sender_id, client_message_id, type, content)
                VALUES (?, ?, ?, ?, 'TEXT', ?)
                """, id, conversationId, author.id(), UUID.randomUUID(), content);
        return id;
    }

    private static String conversationPath(UUID id) {
        return "/api/v1/conversations/" + id;
    }

    private static FakeOpenAiServer startServer() {
        try {
            return new FakeOpenAiServer();
        } catch (IOException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    public enum SourceChange { EDIT, RECALL, OPT_OUT, OPT_OUT_THEN_CLEAR }
}
