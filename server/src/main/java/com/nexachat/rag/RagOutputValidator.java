package com.nexachat.rag;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.nexachat.summary.llm.LanguageCheck;
import com.nexachat.summary.llm.LlmOutputValidator;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Validates LLM ask output. Every citation must map to a message in the
 * retrieved context; unknown indexes are dropped and an answer left without a
 * valid citation is rejected.
 */
@Component
public final class RagOutputValidator {

    private static final int MAX_OUTPUT_CHARS = 16_000;
    private static final int MAX_ANSWER_CHARS = 2_000;
    private static final int MAX_CITATIONS = 20;
    private static final Pattern MARKDOWN_LINK = Pattern.compile("\\[([^\\]]+)]\\([^)]*\\)");
    private static final Pattern URL = LlmOutputValidator.URL;
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]*>");
    private static final Pattern MARKUP = Pattern.compile("[`*_~>#]+");
    private static final Pattern REDACTION_PLACEHOLDER = Pattern.compile(
            "\\[REDACTED_(?:EMAIL|PHONE|NUMBER|TOKEN|URL)]");

    private final ObjectReader providerResponseReader;

    public RagOutputValidator(ObjectMapper objectMapper) {
        this.providerResponseReader = objectMapper.reader().with(
                DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    }

    public RagLlmAnswer validate(String rawOutput, RagPrompt prompt) {
        Validation validation = validateDetailed(rawOutput, prompt);
        return validation.status() == Status.ANSWER ? validation.answer() : null;
    }

    /**
     * Classifies provider output. A protocol-valid null answer is a successful
     * abstention, not malformed output, so callers must not count it as provider
     * or circuit-breaker failure evidence.
     */
    public Validation validateDetailed(String rawOutput, RagPrompt prompt) {
        if (rawOutput == null || rawOutput.isBlank() || rawOutput.length() > MAX_OUTPUT_CHARS) {
            return Validation.invalid();
        }
        JsonNode root;
        try {
            root = providerResponseReader.readTree(rawOutput);
        } catch (JsonProcessingException | RuntimeException exception) {
            return Validation.invalid();
        }
        if (root == null || !root.isObject() || root.size() != 2) {
            return Validation.invalid();
        }
        JsonNode answerNode = root.get("answer");
        if (answerNode == null || !(answerNode.isNull() || answerNode.isTextual())) {
            return Validation.invalid();
        }
        JsonNode citationsNode = root.get("citations");
        if (citationsNode == null || !citationsNode.isArray() || citationsNode.size() > MAX_CITATIONS) {
            return Validation.invalid();
        }
        if (answerNode.isNull()) {
            return citationsNode.isEmpty() ? Validation.abstain() : Validation.invalid();
        }
        boolean speakerQuote = !prompt.quoteSources().isEmpty();
        if (speakerQuote && !isSpeakerQuote(answerNode.textValue(), citationsNode, prompt)) {
            return Validation.invalid();
        }
        CleanedText cleaned = cleanText(answerNode.textValue());
        String answer = cleaned.text();
        if (answer == null || answer.isBlank()) {
            return Validation.invalid();
        }
        Set<UUID> citationIds = new LinkedHashSet<>();
        for (JsonNode citation : citationsNode) {
            Integer citationIndex = citationIndex(citation);
            if (citationIndex == null) {
                return Validation.invalid();
            }
            List<UUID> mapped = prompt.messageIdsByIndex().get(citationIndex);
            if (mapped != null) {
                citationIds.addAll(mapped);
            }
        }
        if (citationIds.isEmpty()) {
            return Validation.invalid();
        }
        if (!speakerQuote && !LanguageCheck.matches(answer, prompt.language())) {
            return Validation.rejectedLanguage();
        }
        return Validation.answer(new RagLlmAnswer(answer, List.copyOf(citationIds)), cleaned.sensitiveContentRedacted());
    }

    /**
     * Reads one citation entry. Providers are instructed to return bare indexes
     * but some echo the message object instead; an object carrying an integral
     * {@code i} field unambiguously means that index.
     */
    private static Integer citationIndex(JsonNode citation) {
        if (citation.isIntegralNumber() && citation.canConvertToInt()) {
            return citation.intValue();
        }
        if (citation.isObject()) {
            JsonNode index = citation.get("i");
            if (index != null && index.isIntegralNumber() && index.canConvertToInt()) {
                return index.intValue();
            }
        }
        return null;
    }

    private static boolean isSpeakerQuote(String answer, JsonNode citations, RagPrompt prompt) {
        Integer firstIndex = citations.size() == 1 ? citationIndex(citations.get(0)) : null;
        if (firstIndex == null) {
            return false;
        }
        int index = firstIndex;
        String source = prompt.quoteSources().get(index);
        return source != null && prompt.messageIdsByIndex().getOrDefault(index, List.of()).size() == 1
                && RagExtractiveAnswerer.attributedStatements(source).contains(answer.strip());
    }

    public enum Status {
        ANSWER,
        ABSTAIN,
        INVALID
    }

    public record Validation(Status status, RagLlmAnswer answer, boolean sensitiveContentRedacted, boolean languageMismatch) {
        public Validation(Status status, RagLlmAnswer answer, boolean sensitiveContentRedacted) {
            this(status, answer, sensitiveContentRedacted, false);
        }

        private static Validation answer(RagLlmAnswer answer, boolean sensitiveContentRedacted) {
            return new Validation(Status.ANSWER, answer, sensitiveContentRedacted, false);
        }

        private static Validation rejectedLanguage() {
            return new Validation(Status.INVALID, null, false, true);
        }

        private static Validation abstain() {
            return new Validation(Status.ABSTAIN, null, false);
        }

        private static Validation invalid() {
            return new Validation(Status.INVALID, null, false);
        }
    }

    private static CleanedText cleanText(String input) {
        boolean sensitiveRedacted = input != null && REDACTION_PLACEHOLDER.matcher(input).find();
        String cleaned = MARKDOWN_LINK.matcher(input).replaceAll("$1");
        cleaned = HTML_TAG.matcher(cleaned).replaceAll(" ");
        if (URL.matcher(cleaned).find()) {
            sensitiveRedacted = true;
            cleaned = URL.matcher(cleaned).replaceAll(" ");
        }
        cleaned = MARKUP.matcher(cleaned).replaceAll("");
        cleaned = cleaned.replaceAll("[\\p{Cntrl}&&[^\\r\\n\\t]]", " ")
                .replaceAll("\\s+", " ").trim();
        int codePoints = cleaned.codePointCount(0, cleaned.length());
        if (codePoints > MAX_ANSWER_CHARS) {
            cleaned = cleaned.substring(0, cleaned.offsetByCodePoints(0, MAX_ANSWER_CHARS)).trim();
        }
        if (REDACTION_PLACEHOLDER.matcher(cleaned).find()) {
            sensitiveRedacted = true;
        }
        return new CleanedText(cleaned, sensitiveRedacted);
    }

    private record CleanedText(String text, boolean sensitiveContentRedacted) {
    }
}
