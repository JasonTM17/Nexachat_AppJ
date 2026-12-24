package com.nexachat.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.lang.reflect.RecordComponent;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.model.AskProvenance;
/**
 * Contract pin for {@link AskResponse#contextOmitted()}: the flag is a neutral
 * caller-facing boolean — not-found responses can carry {@code true}, the
 * compatibility constructor keeps it {@code false}, and the flag never
 * identifies which member opted out of AI processing.
 */
public class AskResponseContextOmittedContractTest {

    @Test
    public void notFoundCanCarryContextOmittedTrue() {
        AskResponse response = AskResponse.notFound(true);

        assertThat(response.contextOmitted()).isTrue();
        assertThat(response.mode()).isEqualTo(AskMode.NOT_FOUND);
        assertThat(response.answer()).isNull();
    }

    @Test
    public void compatibilityConstructorKeepsContextOmittedFalse() {
        AskResponse response = new AskResponse("answer", List.of(), AskMode.EXTRACTIVE,
                new AskResponse.Usage(0, 0, false));

        assertThat(response.contextOmitted()).isFalse();
    }

    @Test
    public void flagDoesNotIdentifyAMember() throws Exception {
        RecordComponent[] components = AskResponse.class.getRecordComponents();
        assertThat(components).isNotNull();
        Set<String> names = java.util.Arrays.stream(components)
                .map(RecordComponent::getName)
                .collect(Collectors.toSet());
        assertThat(names).containsExactlyInAnyOrder(
                "answer", "citations", "mode", "contextOmitted", "usage",
                "notFoundReason", "degradationReason", "retryable", "retryAfterSeconds",
                "provenance", "evidenceOmitted", "retrievalAffected",
                "sensitiveContentRedacted", "extraction", "historyReceipt",
                "suggestedQuestions", "clarificationHint");
        for (RecordComponent component : components) {
            assertThat(component.getType()).isNotEqualTo(UUID.class);
        }

        JsonNode json = new ObjectMapper().valueToTree(AskResponse.notFound(true));
        Set<String> fields = new java.util.HashSet<>();
        json.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyInAnyOrder(
                "answer", "citations", "mode", "contextOmitted", "usage",
                "notFoundReason", "degradationReason", "retryable", "retryAfterSeconds",
                "provenance", "evidenceOmitted", "retrievalAffected",
                "sensitiveContentRedacted", "extraction", "suggestedQuestions", "clarificationHint");
        assertThat(json.get("contextOmitted").isBoolean()).isTrue();
        assertThat(json.get("contextOmitted").asBoolean()).isTrue();
        assertThat(json.get("notFoundReason").asText()).isEqualTo("NO_EVIDENCE");
        assertThat(json.get("provenance").get("llmAttempted").asBoolean()).isFalse();
        assertThat(json.get("suggestedQuestions").isArray()).isTrue();
        assertThat(json.get("clarificationHint").isNull()).isTrue();
    }

    @Test
    public void guidanceFieldsAreAdditiveAndPreservedAcrossMetadataUpdates() {
        AskResponse base = AskResponse.notFound(true);
        AskResponse guided = base.withGuidance(
                List.of("one", "two", "three", "four"), "Thử nêu tên người gửi hoặc sự kiện.");
        assertThat(guided.suggestedQuestions()).containsExactly("one", "two", "three");
        assertThat(guided.suggestedQuestions()).allSatisfy(question ->
                assertThat(question.length()).isLessThanOrEqualTo(120));
        assertThat(guided.clarificationHint()).contains("Thử nêu tên người gửi");
        assertThat(guided.withProvenance(AskProvenance.attemptOnly(true)).suggestedQuestions())
                .containsExactly("one", "two", "three");
        assertThat(guided.withHistoryReceipt("receipt").clarificationHint())
                .isEqualTo(guided.clarificationHint());
        assertThat(base.withGuidance(List.of(), null).clarificationHint()).isNull();
    }
}
