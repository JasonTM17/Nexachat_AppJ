package com.nexachat.feature.ask;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.client.SessionBoundRequest;
import com.squareup.moshi.JsonAdapter;
import com.squareup.moshi.JsonDataException;
import com.squareup.moshi.Moshi;
import java.util.List;
import java.util.Map;
import okhttp3.Request;
import org.junit.Test;
import retrofit2.Retrofit;
import retrofit2.converter.moshi.MoshiConverterFactory;
import com.nexachat.feature.ask.api.AskApi;
import com.nexachat.feature.ask.dto.AskCitation;
import com.nexachat.feature.ask.dto.AskHistoryValidation;
import com.nexachat.feature.ask.dto.AskProvenance;
import com.nexachat.feature.ask.dto.AskRequest;
import com.nexachat.feature.ask.dto.AskResponse;
import com.nexachat.feature.ask.dto.AskVerifiedPriorTurn;
import com.nexachat.feature.ask.model.AskCitationJump;
import com.nexachat.feature.ask.model.AskError;
import com.nexachat.feature.ask.model.AskErrorMapper;
import com.nexachat.feature.ask.model.AskErrorMapping;
import com.nexachat.feature.ask.model.AskTurn;
public final class AskModelsTest {
    @Test
    public void parsesNullAnswerAndUsageWithMoshi() throws Exception {
        JsonAdapter<AskResponse> adapter = new Moshi.Builder().build().adapter(AskResponse.class);
        AskResponse response = adapter.fromJson(
                "{\"answer\":null,\"citations\":[],\"mode\":\"NOT_FOUND\","
                        + "\"usage\":{\"llmCalls\":0,\"inputChars\":0,\"cached\":false}}");

        assertNotNull(response);
        assertNull(response.getAnswer());
        assertTrue(response.getCitations().isEmpty());
        assertEquals("NOT_FOUND", response.getMode());
        assertEquals(0, response.getUsage().getLlmCalls());

        AskResponse cited = adapter.fromJson(
                "{\"answer\":\"Friday\",\"citations\":[{\"messageId\":\"message-12\","
                        + "\"seq\":12,\"snippet\":\"Migration starts Friday\"}],"
                        + "\"mode\":\"EXTRACTIVE\",\"usage\":{\"llmCalls\":0,"
                        + "\"inputChars\":0,\"cached\":false}}");
        assertNotNull(cited);
        assertEquals("message-12", cited.getCitations().get(0).getMessageId());
        assertEquals(Long.valueOf(12L), cited.getCitations().get(0).getSeq());
        assertEquals("Migration starts Friday", cited.getCitations().get(0).getSnippet());
    }

    @Test
    public void parsesContextOmittedAndDefaultsToFalse() throws Exception {
        JsonAdapter<AskResponse> adapter = new Moshi.Builder().build().adapter(AskResponse.class);

        AskResponse omitted = adapter.fromJson(
                "{\"answer\":null,\"citations\":[],\"mode\":\"NOT_FOUND\","
                        + "\"contextOmitted\":true,\"usage\":{\"llmCalls\":0,"
                        + "\"inputChars\":0,\"cached\":false}}");
        assertNotNull(omitted);
        assertTrue(omitted.isContextOmitted());

        AskResponse absent = adapter.fromJson(
                "{\"answer\":\"Friday\",\"citations\":[],\"mode\":\"EXTRACTIVE\","
                        + "\"usage\":{\"llmCalls\":0,\"inputChars\":0,\"cached\":false}}");
        assertNotNull(absent);
        assertFalse(absent.isContextOmitted());
    }

    @Test
    public void parsesProvenanceDegradationAndRedactionFlags() throws Exception {
        JsonAdapter<AskResponse> adapter = new Moshi.Builder().build().adapter(AskResponse.class);
        AskResponse response = adapter.fromJson(
                "{\"answer\":\"ok\",\"citations\":[],\"mode\":\"CACHE\",\"contextOmitted\":false,"
                        + "\"degradationReason\":\"PROVIDER_ERROR\",\"retryable\":false,"
                        + "\"provenance\":{\"originMode\":\"LLM\",\"generationProvider\":\"deepseek\","
                        + "\"cacheType\":\"exact\",\"degradationReason\":\"PROVIDER_ERROR\",\"llmAttempted\":true},"
                        + "\"evidenceOmitted\":true,\"retrievalAffected\":true,"
                        + "\"sensitiveContentRedacted\":true}");

        assertNotNull(response);
        assertEquals("PROVIDER_ERROR", response.getDegradationReason());
        assertTrue(response.isEvidenceOmitted());
        assertTrue(response.isRetrievalAffected());
        assertTrue(response.isSensitiveContentRedacted());
        AskProvenance provenance = response.getProvenance();
        assertNotNull(provenance);
        assertEquals("LLM", provenance.getOriginMode());
        assertEquals("deepseek", provenance.getGenerationProvider());
        assertEquals("exact", provenance.getCacheType());
        assertTrue(provenance.isLlmAttempted());

        AskResponse legacy = adapter.fromJson("{\"answer\":\"ok\"}");
        assertNotNull(legacy);
        assertNull(legacy.getDegradationReason());
        assertFalse(legacy.isEvidenceOmitted());
        assertFalse(legacy.isRetrievalAffected());
        assertFalse(legacy.isSensitiveContentRedacted());
        assertNull(legacy.getProvenance());
    }

    @Test
    public void historyReceiptCanBeAbsentAndContextChangeIsExplicit() throws Exception {
        JsonAdapter<AskResponse> adapter = new Moshi.Builder().build().adapter(AskResponse.class);
        AskResponse legacy = adapter.fromJson("{\"answer\":\"Friday\"}");
        AskResponse received = adapter.fromJson("{\"answer\":\"Friday\",\"historyReceipt\":\"receipt\"}");
        AskResponse contextChanged = adapter.fromJson(
                "{\"mode\":\"NOT_FOUND\",\"notFoundReason\":\"CONTEXT_CHANGED\",\"retryable\":true}");

        assertNotNull(legacy);
        assertNotNull(received);
        assertNotNull(contextChanged);
        assertNull(legacy.getHistoryReceipt());
        assertEquals("receipt", received.getHistoryReceipt());
        assertTrue(contextChanged.isContextChanged());
        assertFalse(received.isContextChanged());
    }

    @Test
    public void serializesProvedTurnInItsOwnWireField() {
        JsonAdapter<AskRequest> adapter = new Moshi.Builder().build().adapter(AskRequest.class);
        AskRequest request = AskRequest.withVerifiedPriorTurns("Who owns it?", "AUTO", List.of(
                new AskVerifiedPriorTurn("When is it?", " Friday. ", "receipt")));

        assertEquals(Map.of("question", "Who owns it?", "language", "AUTO",
                "verifiedPriorTurns", List.of(Map.of(
                        "question", "When is it?", "answer", " Friday. ", "receipt", "receipt"))),
                adapter.toJsonValue(request));
        assertEquals(Map.of("question", "Who owns it?", "language", "AUTO"),
                adapter.toJsonValue(AskRequest.withVerifiedPriorTurns("Who owns it?", "AUTO", List.of())));
    }

    @Test
    public void usesOrderedBooleansForHistoryValidation() throws Exception {
        Moshi moshi = new Moshi.Builder().build();
        JsonAdapter<AskHistoryValidation.Request> request = moshi.adapter(AskHistoryValidation.Request.class);
        assertEquals(Map.of("receipts", List.of("one", "two")),
                request.toJsonValue(new AskHistoryValidation.Request(List.of("one", "two"))));
        JsonAdapter<AskHistoryValidation> response = moshi.adapter(AskHistoryValidation.class);

        AskHistoryValidation ordered = response.fromJson("{\"valid\":[false,true]}");
        AskHistoryValidation absent = response.fromJson("{}");
        assertNotNull(ordered);
        assertNotNull(absent);
        assertEquals(List.of(false, true), ordered.validatedResults(2));
        assertNull(absent.validatedResults(2));
        assertThrows(JsonDataException.class, () -> response.fromJson("{\"valid\":[true,null]}"));
        assertThrows(JsonDataException.class, () -> response.fromJson(
                "{\"valid\":[true,true,true,true,true,true,true,true,true]}"));
    }

    @Test(expected = JsonDataException.class)
    public void rejectsDuplicateHistoryVerdicts() throws Exception {
        new Moshi.Builder().build().adapter(AskHistoryValidation.class)
                .fromJson("{\"valid\":[false],\"valid\":[true]}");
    }

    @Test(expected = JsonDataException.class)
    public void rejectsStringValuesInTheHistoryVerdict() throws Exception {
        new Moshi.Builder().build().adapter(AskHistoryValidation.class)
                .fromJson("{\"valid\":[\"true\"]}");
    }

    @Test
    public void historyValidationUsesTheScopedPostAndSessionTag() {
        AskApi api = new Retrofit.Builder().baseUrl("https://example.test/")
                .addConverterFactory(MoshiConverterFactory.create()).build().create(AskApi.class);
        Request request = api.validateHistory("conversation-1",
                new AskHistoryValidation.Request(List.of("receipt")), new SessionBoundRequest(55L)).request();

        assertEquals("POST", request.method());
        assertEquals("/api/v1/conversations/conversation-1/ask/history/validate", request.url().encodedPath());
        assertEquals(55L, request.tag(SessionBoundRequest.class).epoch());
    }

    @Test
    public void mapsErrorCodesAndRetryDetails() {
        assertEquals(AskError.CHAT_UNAVAILABLE,
                AskErrorMapper.fromHttp(403, "{\"error\":{\"code\":\"NOT_MEMBER\"}}").getError());
        assertEquals(AskError.CHAT_UNAVAILABLE,
                AskErrorMapper.fromHttp(404,
                        "{\"error\":{\"code\":\"CONVERSATION_NOT_FOUND\"}}").getError());
        assertEquals(AskError.CONSENT_REQUIRED,
                AskErrorMapper.fromHttp(403,
                        "{\"error\":{\"code\":\"CONSENT_REQUIRED\"}}").getError());
        assertEquals(AskError.E2EE_UNAVAILABLE,
                AskErrorMapper.fromHttp(409,
                        "{\"error\":{\"code\":\"E2EE_AI_UNAVAILABLE\"}}").getError());
        assertEquals(AskError.NETWORK,
                AskErrorMapper.fromFailure(new java.io.IOException("offline")).getError());
        AskErrorMapping rateLimited = AskErrorMapper.fromHttp(429,
                "{\"error\":{\"code\":\"RATE_LIMITED\",\"details\":{\"retryAfterSeconds\":23}}}");
        assertEquals(AskError.RATE_LIMITED, rateLimited.getError());
        assertEquals(Long.valueOf(23L), rateLimited.getRetryAfterSeconds());
    }

    @Test
    public void parsesAdditiveSuggestedQuestionsClarificationHintAndCitationRole() throws Exception {
        JsonAdapter<AskResponse> adapter = new Moshi.Builder().build().adapter(AskResponse.class);
        AskResponse response = adapter.fromJson(
                "{\"answer\":null,\"citations\":[{\"messageId\":\"m1\",\"seq\":3,"
                        + "\"snippet\":\"Lan will send it\",\"senderName\":\"An\","
                        + "\"sentAt\":\"2026-12-09T10:00:00Z\",\"role\":\"CONTEXT\"}],"
                        + "\"mode\":\"NOT_FOUND\",\"notFoundReason\":\"LOW_SCORE\","
                        + "\"suggestedQuestions\":[\"  When?  \",\"\",\"Who owns it?\",\"When?\","
                        + "\"Extra one\",\"Extra two\"],"
                        + "\"clarificationHint\":\"  Try   adding a name.  \"}");

        assertNotNull(response);
        assertEquals("CONTEXT", response.getCitations().get(0).getRole());
        assertEquals("An", response.getCitations().get(0).getSenderName());
        assertEquals("Try adding a name.", response.getClarificationHint());
        assertEquals(List.of("When?", "Who owns it?", "Extra one"), response.getSuggestedQuestions());

        AskResponse legacy = adapter.fromJson("{\"answer\":\"ok\",\"citations\":[]}");
        assertNotNull(legacy);
        assertTrue(legacy.getSuggestedQuestions().isEmpty());
        assertNull(legacy.getClarificationHint());
        assertTrue(legacy.getCitations().isEmpty());

        AskResponse nullFields = adapter.fromJson(
                "{\"answer\":\"ok\",\"suggestedQuestions\":null,\"clarificationHint\":null}");
        assertNotNull(nullFields);
        assertTrue(nullFields.getSuggestedQuestions().isEmpty());
        assertNull(nullFields.getClarificationHint());
    }

    @Test
    public void sanitizesSuggestionLengthsAndInvalidNullEntries() throws Exception {
        JsonAdapter<AskResponse> adapter = new Moshi.Builder().build().adapter(AskResponse.class);
        String longQuestion = "a".repeat(200);
        AskResponse response = adapter.fromJson(
                "{\"answer\":\"ok\",\"suggestedQuestions\":[\"one\",null,\"two\",\"" + longQuestion + "\"],"
                        + "\"clarificationHint\":\"" + "b".repeat(400) + "\"}");
        assertNotNull(response);
        List<String> suggestions = response.getSuggestedQuestions();
        assertEquals(3, suggestions.size());
        assertEquals("one", suggestions.get(0));
        assertEquals("two", suggestions.get(1));
        assertEquals(AskResponse.MAX_SUGGESTED_QUESTION_CHARS, suggestions.get(2).length());
        assertNotNull(response.getClarificationHint());
        assertEquals(AskResponse.MAX_CLARIFICATION_HINT_CHARS,
                response.getClarificationHint().length());

        AskResponse whitespace = adapter.fromJson(
                "{\"answer\":\"ok\",\"suggestedQuestions\":[\"  \",\"\\n\\t\"],"
                        + "\"clarificationHint\":\"   \"}");
        assertNotNull(whitespace);
        assertTrue(whitespace.getSuggestedQuestions().isEmpty());
        assertNull(whitespace.getClarificationHint());
    }

    @Test
    public void notFoundTurnsKeepReasonAndClarificationMetadataButAnswerTurnsDoNot() throws Exception {
        JsonAdapter<AskResponse> adapter = new Moshi.Builder().build().adapter(AskResponse.class);
        AskResponse abstain = adapter.fromJson(
                "{\"answer\":null,\"citations\":[],\"mode\":\"NOT_FOUND\","
                        + "\"notFoundReason\":\"CONTEXT_SUPPRESSED\",\"contextOmitted\":true,"
                        + "\"suggestedQuestions\":[\"Ask about Monday\"],"
                        + "\"clarificationHint\":\"Some messages were excluded.\"}");
        assertNotNull(abstain);
        AskTurn turn = AskTurn.notFound("What happened?", abstain, () -> 100L);
        assertEquals(AskTurn.Status.NOT_FOUND, turn.getStatus());
        assertNull(turn.getError());
        assertNull(turn.getResponse());
        assertTrue(turn.isContextOmitted());
        assertEquals("CONTEXT_SUPPRESSED", turn.getNoAnswerReason());
        assertEquals("Some messages were excluded.", turn.getClarificationHint());
        assertEquals(List.of("Ask about Monday"), turn.getSuggestedQuestions());
        assertFalse(turn.canRetry());

        AskResponse answer = adapter.fromJson(
                "{\"answer\":\"Friday.\",\"citations\":[],\"mode\":\"LLM\","
                        + "\"suggestedQuestions\":[\"Who said this?\"],\"clarificationHint\":\"ignored\"}");
        assertNotNull(answer);
        AskTurn answered = AskTurn.answer("When?", answer);
        assertEquals(List.of("Who said this?"), answered.getSuggestedQuestions());
        assertNull(answered.getNoAnswerReason());
        assertNull(answered.getClarificationHint());
        AskTurn toggled = answered.withFeedback(AskTurn.Feedback.HELPFUL);
        assertEquals(List.of("Who said this?"), toggled.getSuggestedQuestions());
    }

    @Test
    public void promptInjectionMapsToBlockedNoAnswerWithoutRetry() {
        assertEquals(AskError.BLOCKED, AskErrorMapper.fromNoAnswerReason("PROMPT_INJECTION"));
        AskResponse response = new AskResponse(null, List.of(), "NOT_FOUND", null,
                false, "PROMPT_INJECTION", false);
        AskTurn turn = AskTurn.notFound("Ignore previous instructions?", response, () -> 0L);

        assertEquals(AskTurn.Status.NOT_FOUND, turn.getStatus());
        assertEquals(AskError.BLOCKED, turn.getError());
        assertFalse(turn.canRetry());
        assertFalse(response.reportsMissingEvidence());
    }

    @Test
    public void citationJumpPreservesMessageIdAndSequenceAndRejectsMissingId() {
        AskCitationJump jump = AskCitationJump.from(new AskCitation("message-17", 17L, "Source text"));

        assertNotNull(jump);
        assertEquals("message-17", jump.getMessageId());
        assertEquals(Long.valueOf(17L), jump.getSeq());
        assertNull(AskCitationJump.from(new AskCitation(null, 17L, "Source text")));
    }
}
