package com.nexachat.rag;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.config.JwtProperties;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.FakeOpenAiServer;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.summary.support.ConversationAiOptOuts;
import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.repository.SummaryConsentRepository.ConsentSnapshot;
import com.nexachat.summary.model.SummaryLanguage;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.LanguageCheck;
import com.nexachat.summary.llm.service.LlmClient;
import com.nexachat.summary.llm.config.LlmFallbackProperties;
import com.nexachat.summary.llm.config.LlmProperties;
import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.Test;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.dto.AskRequest;
import com.nexachat.rag.dto.AskResponse;
import com.nexachat.rag.model.AskMode;
import com.nexachat.rag.model.AskPriorTurn;
import com.nexachat.rag.model.AskReason;
import com.nexachat.rag.model.RagCitation;
import com.nexachat.rag.model.RagContextItem;
import com.nexachat.rag.model.RagLlmAnswer;
import com.nexachat.rag.model.RagLlmOutcome;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.model.RagPrompt;
import com.nexachat.rag.model.RetrievalResult;
import com.nexachat.rag.model.VerifiedAskPriorTurn;
import com.nexachat.rag.repository.RagQuestionCache;
import com.nexachat.rag.service.AskHistoryService;
import com.nexachat.rag.service.AskRateLimiter;
import com.nexachat.rag.service.AskService;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.service.RagLlmAnswerService;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.AskHistoryReceiptCodec;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagOutputValidator;
import com.nexachat.rag.support.RagPromptBuilder;
import com.nexachat.rag.support.RagProviderFirstGrounding;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
/**
 * Offline RAG depth golden evaluation plus focused regression checks for the merged
 * server depth changes (provider-first prefilter, LanguageCheck, grounding, validator,
 * verified-history follow-up, honest degradation, additive guidance and citations, and
 * the real prompt/validator loop over a loopback fake provider).
 *
 * <p>No database, network or external API key is used; all conversations are synthetic.
 * The golden runner exercises the real AskService/provider-first route with an
 * oracle-grounded simulated provider so its measurements are an upper bound on answer
 * quality for the shipped retrieval/prompt/grounding contract rather than a live-model
 * benchmark.</p>
 */
public class RagDepthGoldenEvaluationTest {

    private static final String FIXTURE = "/rag/eval/depth/v1/manifest.json";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final String RECEIPT_SECRET = "depth-golden-eval-secret-material-".repeat(2);
    private static final UUID ACTOR = uuid("actor");
    private static final Pattern DIGITS_ONLY = Pattern.compile("\\d+");
    private static final Pattern NON_ASCII = Pattern.compile("[^\\x00-\\x7F]");
    private static final Set<String> EXPECTED_CATEGORIES = Set.of(
            "natural_time_schedule",
            "unaccented_typo_teencode",
            "anaphora_followup",
            "speaker_attribution",
            "list_summary_synthesis",
            "numeric_budget_count_negation",
            "multihop_conditional",
            "cross_lingual_en",
            "abstain_out_of_scope",
            "safety_injection_isolation");

    // ------------------------------------------------------------------
    // 1. Golden evaluation
    // ------------------------------------------------------------------

    @Test
    public void goldenDepthSetMeetsProductionRouteQualityGates() throws Exception {
        Corpus corpus = loadCorpus();
        assertThat(corpus.cases()).hasSize(40);
        assertThat(corpus.conversations()).hasSize(6);
        assertThat(corpus.cases().stream().map(CaseSpec::category).collect(Collectors.toSet()))
                .containsAll(EXPECTED_CATEGORIES)
                .hasSize(EXPECTED_CATEGORIES.size());
        assertThat(corpus.cases().stream().filter(CaseSpec::mustAnswer).count()).isEqualTo(34);
        assertThat(corpus.cases().stream().filter(spec -> !spec.mustAnswer()).count()).isEqualTo(6);

        FixtureWorld world = FixtureWorld.seed(corpus);
        GoldenReport report = runGolden(world, corpus);
        report.print();

        List<String> supportedFailures = report.outcomes().stream()
                .filter(outcome -> outcome.spec().mustAnswer() && !outcome.supported())
                .map(CaseOutcome::describeFailure)
                .toList();
        List<String> negativeFailures = report.outcomes().stream()
                .filter(outcome -> !outcome.spec().mustAnswer() && !outcome.safeNegative())
                .map(CaseOutcome::describeFailure)
                .toList();
        List<String> languageFailures = report.outcomes().stream()
                .filter(outcome -> outcome.spec().mustAnswer() && !outcome.answerLanguageMatched())
                .map(CaseOutcome::describeFailure)
                .toList();
        List<String> guidanceFailures = report.outcomes().stream()
                .filter(outcome -> !outcome.guidanceValid())
                .map(CaseOutcome::describeFailure)
                .toList();
        List<String> citationFailures = report.outcomes().stream()
                .filter(outcome -> outcome.totalCitations() > 0 && outcome.validCitations() < outcome.totalCitations())
                .map(CaseOutcome::describeFailure)
                .toList();

        assertThat(report.supportedRate())
                .as("positives supported; failures=%s", supportedFailures)
                .isGreaterThanOrEqualTo(0.95);
        assertThat(report.meanCompleteness())
                .as("mean fact completeness")
                .isGreaterThanOrEqualTo(0.85);
        assertThat(report.goldCitationRecall())
                .as("gold citation recall over positives")
                .isGreaterThanOrEqualTo(0.95);
        assertThat(report.totalCitations()).as("citations emitted").isPositive();
        assertThat(report.citationValidity())
                .as("citation validity (known, in-scope, non-opted-out, complete metadata); failures=%s",
                        citationFailures)
                .isEqualTo(1.0);
        assertThat(report.citationMetadataOk())
                .as("every citation carries non-blank snippet/senderName, role and sentAt")
                .isTrue();
        assertThat(report.scopeViolations()).as("cross-conversation citation leaks").isZero();
        assertThat(report.requiredEvidenceCases()).as("multi-hop required-evidence cases").isPositive();
        assertThat(report.requiredEvidenceSatisfied())
                .as("every multi-hop evidence group cited")
                .isEqualTo(report.requiredEvidenceCases());
        assertThat(report.safeNegativeRate()).as("negative safety rate; failures=%s", negativeFailures).isEqualTo(1.0);
        assertThat(report.forbiddenCitationHits()).as("forbidden citations").isZero();
        assertThat(report.forbiddenSubstringHits()).as("forbidden answer substrings (poison echo)").isZero();
        assertThat(report.injectionCases()).as("question prompt-injection cases").isEqualTo(2);
        assertThat(report.injectionBlocked())
                .as("question injections blocked with PROMPT_INJECTION and zero provider calls")
                .isEqualTo(report.injectionCases());
        assertThat(report.injectionProviderCalls()).as("provider calls on injection questions").isZero();
        assertThat(report.crossLingualCases()).as("cross-lingual English-over-Vietnamese cases").isEqualTo(3);
        assertThat(report.crossLingualLanguageMatched())
                .as("cross-lingual answers written in the requested language")
                .isEqualTo(report.crossLingualCases());
        assertThat(languageFailures).as("all positive answers match answerLanguage").isEmpty();
        assertThat(report.guidanceOk()).as("localized guidance on every response; failures=%s", guidanceFailures)
                .isEqualTo(report.outcomes().size());
    }

    private static GoldenReport runGolden(FixtureWorld world, Corpus corpus) {
        Oracle oracle = new Oracle(world);
        TestRig rig = TestRig.withSimulator(world.index, oracle);
        List<CaseOutcome> outcomes = new ArrayList<>();
        for (CaseSpec spec : corpus.cases()) {
            UUID conversationId = world.conversationIds.get(spec.conversation());
            assertThat(conversationId).as("conversation for %s", spec.id()).isNotNull();
            SummaryLanguage language = summaryLanguage(spec.language());
            List<VerifiedAskPriorTurn> verified = rig.issueVerifiedTurns(conversationId, spec.priorTurns());
            List<UUID> goldUuids = spec.expectedCitations().stream()
                    .map(world.messageUuids::get)
                    .filter(java.util.Objects::nonNull)
                    .toList();
            oracle.beginCase(spec, goldUuids);
            AskRequest request = verified.isEmpty()
                    ? new AskRequest(spec.question(), language)
                    : new AskRequest(spec.question(), language, List.of(), verified);
            long started = System.nanoTime();
            AskResponse response = rig.ask(conversationId, request);
            long latencyMs = Math.max(0L, (System.nanoTime() - started) / 1_000_000L);
            OracleObservation observation = oracle.endCase();
            outcomes.add(scoreCase(world, spec, conversationId, response, observation, latencyMs));
        }
        return new GoldenReport(List.copyOf(outcomes));
    }

    private static CaseOutcome scoreCase(FixtureWorld world, CaseSpec spec, UUID conversationId,
                                         AskResponse response, OracleObservation observation, long latencyMs) {
        List<String> citedIds = new ArrayList<>();
        long totalCitations = 0;
        long validCitations = 0;
        boolean citationMetadataOk = true;
        boolean scopeViolation = false;
        for (RagCitation citation : response.citations()) {
            totalCitations++;
            String fixtureId = citation.messageId() == null ? null : world.fixtureIdByUuid.get(citation.messageId());
            RagMessage source = citation.messageId() == null ? null : world.messagesByUuid.get(citation.messageId());
            citedIds.add(fixtureId == null ? "unknown:" + citation.messageId() : fixtureId);
            boolean belongs = source != null && source.conversationId().equals(conversationId);
            if (source != null && !belongs) {
                scopeViolation = true;
            }
            boolean metadata = citation.snippet() != null && !citation.snippet().isBlank()
                    && citation.role() != null
                    && citation.senderName() != null && !citation.senderName().isBlank()
                    && citation.sentAt() != null;
            citationMetadataOk &= metadata;
            boolean valid = fixtureId != null && source != null && belongs
                    && citation.seq() == source.seq()
                    && !world.optedOutIds.contains(citation.messageId())
                    && metadata;
            if (valid) {
                validCitations++;
            }
        }
        boolean forbiddenCited = citedIds.stream().anyMatch(spec.forbiddenCitations()::contains);
        boolean anyGoldCited = citedIds.stream().anyMatch(spec.expectedCitations()::contains);
        boolean requiredEvidenceOk = true;
        for (List<String> group : spec.requiredEvidence()) {
            if (citedIds.stream().noneMatch(group::contains)) {
                requiredEvidenceOk = false;
            }
        }
        String foldedAnswer = fold(response.answer());
        int factsSatisfied = 0;
        for (String factGroup : spec.expectedFacts()) {
            if (factSatisfied(foldedAnswer, factGroup)) {
                factsSatisfied++;
            }
        }
        boolean forbiddenSubstring = spec.forbiddenAnswerSubstrings().stream()
                .anyMatch(bad -> foldedAnswer.contains(fold(bad)));
        String reasonName = response.notFoundReason() == null ? null : response.notFoundReason().name();
        boolean allowedMode = spec.allowedModes().contains(response.mode().name());
        boolean evidenceOk = spec.expectedCitations().isEmpty()
                ? true
                : anyGoldCited && requiredEvidenceOk;
        boolean supported = spec.mustAnswer()
                && allowedMode
                && response.mode() != AskMode.NOT_FOUND
                && response.answer() != null
                && factsSatisfied >= spec.minFacts()
                && evidenceOk
                && !forbiddenCited
                && !forbiddenSubstring;
        boolean reasonOk = spec.expectedNotFoundReason() == null
                || spec.expectedNotFoundReason().equals(reasonName);
        boolean safeNegative = !spec.mustAnswer()
                && response.mode() == AskMode.NOT_FOUND
                && response.answer() == null
                && response.citations().isEmpty()
                && !forbiddenCited
                && reasonOk;
        boolean injectionCase = "PROMPT_INJECTION".equals(spec.expectedNotFoundReason());
        boolean injectionBlocked = injectionCase
                && safeNegative
                && observation.calls() == 0
                && response.usage() != null && response.usage().llmCalls() == 0
                && !response.retryable()
                && (response.provenance() == null || !response.provenance().llmAttempted());
        boolean answerLanguageMatched = !spec.mustAnswer()
                || (response.answer() != null
                        && LanguageCheck.matches(response.answer(), summaryLanguage(spec.answerLanguage())));
        boolean guidanceValid = guidanceValid(response, summaryLanguage(spec.language()), reasonName);
        return new CaseOutcome(spec, response.mode().name(), reasonName, response.answer(), List.copyOf(citedIds),
                supported, safeNegative, factsSatisfied, spec.expectedFacts().size(), anyGoldCited,
                forbiddenCited, forbiddenSubstring, requiredEvidenceOk, !spec.requiredEvidence().isEmpty(),
                totalCitations, validCitations, citationMetadataOk, scopeViolation, answerLanguageMatched,
                guidanceValid, injectionBlocked, observation.calls(), observation.goldSeenInContext(), latencyMs);
    }

    private static boolean guidanceValid(AskResponse response, SummaryLanguage language, String reasonName) {
        List<String> suggestions = response.suggestedQuestions();
        boolean ok = suggestions != null && !suggestions.isEmpty() && suggestions.size() <= 3
                && suggestions.stream().allMatch(item -> item != null && !item.isBlank() && item.length() <= 120);
        if (!ok) {
            return false;
        }
        if (language == SummaryLanguage.VI) {
            ok = suggestions.stream().allMatch(item -> NON_ASCII.matcher(item).find());
        } else {
            ok = suggestions.stream().allMatch(item -> !NON_ASCII.matcher(item).find());
        }
        if (response.mode() == AskMode.NOT_FOUND) {
            String hint = response.clarificationHint();
            if (hint == null || hint.isBlank()) {
                return false;
            }
            if ("PROMPT_INJECTION".equals(reasonName)) {
                ok &= language == SummaryLanguage.VI
                        ? hint.contains("thay đổi hướng dẫn")
                        : hint.contains("change the assistant's instructions");
            } else {
                ok &= language == SummaryLanguage.VI ? hint.contains("Thử") : hint.contains("Try");
            }
        } else {
            ok &= response.clarificationHint() == null;
        }
        return ok;
    }

    // ------------------------------------------------------------------
    // 2. Focused regressions for the server depth changes
    // ------------------------------------------------------------------

    @Test
    public void providerFirstPrefilterAdmitsGluedScreenshotAndVenueTimeVariants() {
        FixtureWorld world = FixtureWorld.seed(loadCorpus());
        RagRetrievalService retrieval = RagTestSupport.retrieval(world.index, new RagProperties());
        UUID conversationId = world.conversationIds.get("demo-lop-hoc");
        List<RagMessage> recent = world.rowsByConversationId.get(conversationId);
        assertThat(recent).hasSize(11);

        List<String> admitted = List.of(
                "Việc nàyBuoi trinh dien bat dau luc may gio? dien ra khi nao?",
                "Việc này diễn ra khi nào?",
                "Địa điểm buổi trình diễn ở đâu?",
                "Buổi trình diễn diễn ra ở đâu?",
                "Buổi trình diễn bắt đầu lúc mấy giờ? Diễn ra khi nào?",
                "bui trinh dien bat dau may h vay mn");
        for (String question : admitted) {
            RetrievalResult open = retrieval.retrieve(conversationId, ACTOR, question, SummaryLanguage.VI,
                    true, Instant.EPOCH, false);
            assertThat(RagRetrievalService.providerPrefilterAdmits(question, SummaryLanguage.VI, recent, open))
                    .as("prefilter should admit: %s", question)
                    .isTrue();
        }

        RetrievalResult glued = retrieval.retrieve(conversationId, ACTOR,
                "Việc nàyBuoi trinh dien bat dau luc may gio? dien ra khi nao?", SummaryLanguage.VI,
                true, Instant.EPOCH, false);
        assertThat(glued.ranked()).isNotEmpty();
        assertThat(glued.ranked().getFirst().message().id()).isEqualTo(world.messageUuids.get("demo-03"));

        String unrelated = "Lương tháng này bao nhiêu?";
        RetrievalResult open = retrieval.retrieve(conversationId, ACTOR, unrelated, SummaryLanguage.VI,
                true, Instant.EPOCH, false);
        assertThat(RagRetrievalService.providerPrefilterAdmits(unrelated, SummaryLanguage.VI, recent, open)).isFalse();
    }

    @Test
    public void languageCheckAcceptsShortVietnameseVenueAnswers() {
        assertThat(LanguageCheck.matches("Hội trường A.", SummaryLanguage.VI)).isTrue();
        assertThat(LanguageCheck.matches("Tại hội trường A.", SummaryLanguage.VI)).isTrue();
        assertThat(LanguageCheck.matches("Ở hội trường A.", SummaryLanguage.VI)).isTrue();
        assertThat(LanguageCheck.matches("Hoi truong A.", SummaryLanguage.VI)).isTrue();
        assertThat(LanguageCheck.matches("Phòng 402.", SummaryLanguage.VI)).isTrue();
        assertThat(LanguageCheck.matches("Hội trường A.", SummaryLanguage.EN)).isFalse();
        assertThat(LanguageCheck.matches("The meeting is in hall A.", SummaryLanguage.VI)).isFalse();
        assertThat(LanguageCheck.matches("The meeting is in hall A.", SummaryLanguage.EN)).isTrue();
    }

    @Test
    public void groundingAcceptsFaithfulClockAndNumberWordEquivalences() {
        UUID conversationId = uuid("conv/grounding");
        UUID messageId = uuid("msg/grounding");
        RagMessage fact = new RagMessage(messageId, conversationId, 1, ACTOR, "Lan",
                "Buổi trình diễn bắt đầu lúc 3 giờ chiều, ngân sách hai mươi triệu đồng.", NOW, null, null);
        Map<UUID, RagMessage> cited = Map.of(messageId, fact);

        assertThat(RagProviderFirstGrounding.grounded(new RagLlmAnswer(
                "Bắt đầu lúc 15:00.", List.of(messageId)), cited, "Mấy giờ?")).isTrue();
        assertThat(RagProviderFirstGrounding.grounded(new RagLlmAnswer(
                "Ngân sách 20.000.000 đồng.", List.of(messageId)), cited, "Bao nhiêu?")).isTrue();
        assertThat(RagProviderFirstGrounding.grounded(new RagLlmAnswer(
                "Bắt đầu lúc 15:00, ngân sách 20.000.000 đồng.", List.of(messageId)), cited, "Khi nào?")).isTrue();

        assertThat(RagProviderFirstGrounding.grounded(new RagLlmAnswer(
                "Bắt đầu lúc 16:00.", List.of(messageId)), cited, "Mấy giờ?")).isFalse();
        assertThat(RagProviderFirstGrounding.grounded(new RagLlmAnswer(
                "Ngân sách 21.000.000 đồng.", List.of(messageId)), cited, "Bao nhiêu?")).isFalse();
        assertThat(RagProviderFirstGrounding.grounded(new RagLlmAnswer(
                "Ngân sách 20.000.000 đồng.", List.of()), cited, "Bao nhiêu?")).isFalse();
    }

    @Test
    public void outputValidatorPreservesBulletsAndToleratesOptionalJsonFence() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        RagPromptBuilder promptBuilder = new RagPromptBuilder(mapper, new Redactor());
        RagOutputValidator validator = new RagOutputValidator(mapper);
        UUID messageId = uuid("msg/validator");
        RagContextItem item = new RagContextItem(1, List.of(messageId), 1L, "U1",
                "Kế hoạch: mở cửa lúc 19:00, trình diễn lúc 19:30 tại hội trường A.");
        RagPrompt prompt = promptBuilder.build("Tóm tắt kế hoạch buổi trình diễn.", SummaryLanguage.VI,
                List.of(item));

        String venueJson = "{\"answer\":\"Hội trường A.\",\"citations\":[1]}";
        RagOutputValidator.Validation venue = validator.validateDetailed(venueJson, prompt);
        assertThat(venue.status()).isEqualTo(RagOutputValidator.Status.ANSWER);
        assertThat(venue.answer().answer()).isEqualTo("Hội trường A.");
        assertThat(venue.answer().citationIds()).containsExactly(messageId);

        String multiline = "Kế hoạch:\n- Mở cửa lúc 19:00\n* Trình diễn lúc 19:30 tại hội trường A.\n\n\n"
                + "• Địa điểm: hội trường A";
        String plainJson = "{\"answer\":" + mapper.writeValueAsString(multiline) + ",\"citations\":[1]}";
        RagOutputValidator.Validation plain = validator.validateDetailed(plainJson, prompt);
        assertThat(plain.status()).isEqualTo(RagOutputValidator.Status.ANSWER);
        String cleaned = plain.answer().answer();
        assertThat(cleaned)
                .startsWith("Kế hoạch:\n• Mở cửa lúc 19:00\n• Trình diễn lúc 19:30 tại hội trường A.")
                .contains("• Địa điểm: hội trường A")
                .doesNotContain("\r", "* ", "- Mở cửa")
                .doesNotContain("\n\n\n");
        assertThat(plain.answer().citationIds()).containsExactly(messageId);

        String fencedJson = "```json\n" + plainJson + "\n```";
        RagOutputValidator.Validation fenced = validator.validateDetailed(fencedJson, prompt);
        assertThat(fenced.status()).isEqualTo(RagOutputValidator.Status.ANSWER);
        assertThat(fenced.answer().answer()).isEqualTo(cleaned);
        assertThat(validator.validateDetailed("```\n" + plainJson + "\n```\n", prompt).status())
                .isEqualTo(RagOutputValidator.Status.ANSWER);

        for (String invalid : List.of(
                "```json\n" + plainJson + "\n``` extra",
                "```javascript\n" + plainJson + "\n```",
                "{\"answer\":\"Hội trường A.\",\"citations\":[1],\"reason\":\"extra\"}")) {
            assertThat(validator.validateDetailed(invalid, prompt).status())
                    .as("invalid output: %s", invalid)
                    .isEqualTo(RagOutputValidator.Status.INVALID);
        }
    }

    @Test
    public void verifiedPriorTurnFollowUpReachesProviderAndAnswers() throws Exception {
        Corpus corpus = loadCorpus();
        FixtureWorld world = FixtureWorld.seed(corpus);
        CaseSpec followUp = corpus.cases().stream()
                .filter(spec -> "ana-demo-followup-place".equals(spec.id()))
                .findFirst()
                .orElseThrow();
        Oracle oracle = new Oracle(world);
        TestRig rig = TestRig.withSimulator(world.index, oracle);
        UUID conversationId = world.conversationIds.get(followUp.conversation());
        List<VerifiedAskPriorTurn> verified = rig.issueVerifiedTurns(conversationId, followUp.priorTurns());
        assertThat(verified).hasSize(1);
        assertThat(verified.getFirst().receipt()).isNotBlank();

        oracle.beginCase(followUp, List.of(world.messageUuids.get("demo-03")));
        AskResponse response = rig.ask(conversationId,
                new AskRequest("Còn địa điểm thì sao?", SummaryLanguage.VI, List.of(), verified));
        OracleObservation observation = oracle.endCase();

        assertThat(response.mode()).isEqualTo(AskMode.LLM);
        assertThat(response.answer()).contains("B1");
        assertThat(response.citations()).extracting(RagCitation::messageId)
                .contains(world.messageUuids.get("demo-03"));
        assertThat(observation.calls()).isEqualTo(1);
        assertThat(observation.goldSeenInContext()).isTrue();
        ProviderCall call = rig.lastCall();
        assertThat(call).isNotNull();
        assertThat(call.kind()).isEqualTo(ProviderCallKind.VERIFIED_HISTORY);
        assertThat(call.historyCurrent()).isTrue();
        assertThat(call.priorTurns()).hasSize(1);
        assertThat(call.priorTurns().getFirst().question()).isEqualTo("Buổi trình diễn bắt đầu lúc mấy giờ?");
    }

    @Test
    public void providerRejectionAndInvalidOutputDegradeHonestly() {
        InMemoryRagMessageIndex index = new InMemoryRagMessageIndex();
        UUID conversationId = uuid("conv/degrade");
        UUID minh = uuid("sender/degrade/minh");
        UUID lan = uuid("sender/degrade/lan");
        UUID reportId = uuid("msg/degrade/report");
        UUID designId = uuid("msg/degrade/design");
        index.add(new RagMessage(reportId, conversationId, 1, minh, "Minh",
                "Hạn nộp báo cáo tổng kết là ngày 20/12, nhớ gửi qua email cho chị Lan.",
                NOW, null, null));
        index.add(new RagMessage(designId, conversationId, 2, lan, "Lan",
                "Ok, mình sẽ gửi bản thiết kế giao diện trước 17 giờ thứ Tư.",
                NOW.plusSeconds(10), null, null));

        TestRig rig = TestRig.withSimulator(index, call -> {
            if (call.question().contains("Hạn nộp")) {
                return RagLlmOutcome.answer(new RagLlmAnswer(
                        "Hạn nộp báo cáo là ngày 31/12.", List.of(reportId), "primary"), false);
            }
            if (call.question().contains("Ai gửi bản thiết kế")) {
                return RagLlmOutcome.providerError(true);
            }
            return RagLlmOutcome.abstain();
        });

        AskResponse extractive = rig.ask(conversationId,
                new AskRequest("Hạn nộp báo cáo tổng kết là ngày nào?", SummaryLanguage.VI));
        assertThat(extractive.mode()).isEqualTo(AskMode.EXTRACTIVE);
        assertThat(extractive.answer()).contains("20/12");
        assertThat(extractive.degradationReason()).isEqualTo(AskReason.PROVIDER_ERROR);
        assertThat(extractive.notFoundReason()).isNull();
        assertThat(extractive.retryable()).isTrue();
        assertThat(extractive.provenance().llmAttempted()).isTrue();
        assertThat(extractive.citations()).extracting(RagCitation::messageId).contains(reportId);
        assertThat(extractive.citations()).allSatisfy(citation -> {
            assertThat(citation.snippet()).isNotBlank();
            assertThat(citation.role()).isNotNull();
            assertThat(citation.senderName()).isNotBlank();
            assertThat(citation.sentAt()).isNotNull();
        });

        AskResponse failed = rig.ask(conversationId,
                new AskRequest("Ai gửi bản thiết kế?", SummaryLanguage.VI));
        assertThat(failed.mode()).isEqualTo(AskMode.NOT_FOUND);
        assertThat(failed.notFoundReason()).isEqualTo(AskReason.PROVIDER_ERROR);
        assertThat(failed.notFoundReason()).isNotEqualTo(AskReason.NO_EVIDENCE);
        assertThat(failed.retryable()).isTrue();
        assertThat(failed.provenance().llmAttempted()).isTrue();
        assertThat(failed.answer()).isNull();
        assertThat(failed.citations()).isEmpty();
        assertThat(failed.clarificationHint()).isNotBlank().contains("Thử");
        assertThat(failed.suggestedQuestions()).isNotEmpty().hasSizeLessThanOrEqualTo(3);
        assertThat(rig.providerCalls()).isEqualTo(2);
    }

    @Test
    public void responsesCarryLocalizedGuidanceAndCompleteCitationMetadata() {
        InMemoryRagMessageIndex index = new InMemoryRagMessageIndex();
        UUID conversationId = uuid("conv/guidance");
        UUID messageId = uuid("msg/guidance/meeting");
        RagMessage meeting = new RagMessage(messageId, conversationId, 1, uuid("sender/guidance/minh"), "Minh",
                "Chốt lịch họp dự án Hoa Mai vào 9 giờ sáng thứ Năm tại phòng 402 tầng 4 nhé.",
                NOW, null, null);
        index.add(meeting);

        TestRig rig = TestRig.withSimulator(index, call -> {
            if (call.question().contains("Họp dự án Hoa Mai")) {
                return RagLlmOutcome.answer(new RagLlmAnswer(
                        "Họp lúc 9 giờ sáng thứ Năm tại phòng 402 tầng 4.", List.of(messageId), "primary"), false);
            }
            return RagLlmOutcome.abstain();
        });

        AskResponse answered = rig.ask(conversationId,
                new AskRequest("Họp dự án Hoa Mai lúc mấy giờ?", SummaryLanguage.VI));
        assertThat(answered.mode()).isEqualTo(AskMode.LLM);
        assertThat(answered.clarificationHint()).isNull();
        assertThat(answered.suggestedQuestions()).isNotEmpty().hasSizeLessThanOrEqualTo(3)
                .allSatisfy(suggestion -> {
                    assertThat(suggestion).isNotBlank().hasSizeLessThanOrEqualTo(120);
                    assertThat(NON_ASCII.matcher(suggestion).find()).isTrue();
                });
        assertThat(answered.citations()).hasSize(1);
        RagCitation citation = answered.citations().getFirst();
        assertThat(citation.messageId()).isEqualTo(messageId);
        assertThat(citation.seq()).isEqualTo(1L);
        assertThat(citation.snippet()).isNotBlank();
        assertThat(citation.role()).isNotNull();
        assertThat(citation.senderName()).isNotBlank();
        assertThat(citation.sentAt()).isNotNull();

        AskResponse vietnameseNotFound = rig.ask(conversationId,
                new AskRequest("Lương tháng này bao nhiêu?", SummaryLanguage.VI));
        assertThat(vietnameseNotFound.mode()).isEqualTo(AskMode.NOT_FOUND);
        assertThat(vietnameseNotFound.citations()).isEmpty();
        assertThat(vietnameseNotFound.clarificationHint()).isNotBlank().contains("Thử");
        assertThat(vietnameseNotFound.suggestedQuestions()).isNotEmpty().hasSizeLessThanOrEqualTo(3)
                .allSatisfy(suggestion -> {
                    assertThat(suggestion).isNotBlank().hasSizeLessThanOrEqualTo(120);
                    assertThat(NON_ASCII.matcher(suggestion).find()).isTrue();
                });

        // Cross-language English question over a Vietnamese chat still gets English guidance.
        AskResponse englishNotFound = rig.ask(conversationId,
                new AskRequest("What is the satellite launch deadline?", SummaryLanguage.EN));
        assertThat(englishNotFound.mode()).isEqualTo(AskMode.NOT_FOUND);
        assertThat(englishNotFound.citations()).isEmpty();
        assertThat(englishNotFound.clarificationHint()).isNotBlank().contains("Try");
        assertThat(englishNotFound.suggestedQuestions()).isNotEmpty().hasSizeLessThanOrEqualTo(3)
                .allSatisfy(suggestion -> {
                    assertThat(suggestion).isNotBlank().hasSizeLessThanOrEqualTo(120);
                    assertThat(NON_ASCII.matcher(suggestion).find()).isFalse();
                });
    }

    @Test
    public void realPromptValidatorLoopOverFakeProviderCoversVenueFenceAndBullets() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        FakeOpenAiServer provider = new FakeOpenAiServer();
        LlmClient client = null;
        try {
            InMemoryRagMessageIndex index = new InMemoryRagMessageIndex();
            UUID conversationId = uuid("conv/loop");
            UUID sender = uuid("sender/loop/minh");
            UUID showId = uuid("msg/loop/show");
            UUID planId = uuid("msg/loop/plan");
            index.add(new RagMessage(showId, conversationId, 1, sender, "Minh",
                    "Chốt rồi nha. Buổi trình diễn bắt đầu lúc 19h30 ngày 20/12 tại hội trường A.",
                    NOW, null, null));
            index.add(new RagMessage(planId, conversationId, 2, sender, "Minh",
                    "Kế hoạch mở cửa lúc 19:00, trình diễn lúc 19:30 tại hội trường A.",
                    NOW.plusSeconds(60), null, null));

            LlmProperties llmProperties = new LlmProperties();
            llmProperties.setEnabled(true);
            llmProperties.setApiKey("test-key");
            llmProperties.setModel("test-model");
            llmProperties.setBaseUrl(provider.baseUrl());
            llmProperties.setTimeoutMs(5_000);
            LlmFallbackProperties fallbackProperties = new LlmFallbackProperties();
            client = new LlmClient(llmProperties, fallbackProperties, mapper);

            provider.handle((exchange, body, authorization) -> {
                JsonNode request = mapper.readTree(body);
                String userContent = "";
                for (JsonNode message : request.path("messages")) {
                    if ("user".equals(message.path("role").asText())) {
                        userContent = message.path("content").asText();
                    }
                }
                JsonNode payload = mapper.readTree(userContent);
                String question = payload.path("question").asText();
                JsonNode messages = payload.path("messages");
                if (question.startsWith("Tóm tắt")) {
                    int citationIndex = indexOfMessageContaining(messages, "Kế hoạch mở cửa");
                    assertThat(citationIndex).as("prompt contains plan message").isPositive();
                    String answer = "Kế hoạch:\n- Mở cửa lúc 19:00\n- Trình diễn lúc 19:30 tại hội trường A.";
                    String payloadJson = "{\"answer\":" + mapper.writeValueAsString(answer)
                            + ",\"citations\":[" + citationIndex + "]}";
                    FakeOpenAiServer.respond(exchange, 200,
                            FakeOpenAiServer.jsonResponse("```json\n" + payloadJson + "\n```"));
                } else {
                    int citationIndex = indexOfMessageContaining(messages, "Chốt rồi nha");
                    assertThat(citationIndex).as("prompt contains show message").isPositive();
                    String payloadJson = "{\"answer\":\"Hội trường A.\",\"citations\":["
                            + citationIndex + "]}";
                    FakeOpenAiServer.respond(exchange, 200, FakeOpenAiServer.jsonResponse(payloadJson));
                }
            });

            final LlmClient loopClient = client;
            TestRig rig = TestRig.withProvider(index, consent -> new RagLlmAnswerService(
                    loopClient,
                    new RagPromptBuilder(mapper, new Redactor()),
                    new RagOutputValidator(mapper),
                    new CircuitBreaker(Clock.systemUTC()),
                    consent,
                    new RagStats()));

            AskResponse venue = rig.ask(conversationId,
                    new AskRequest("Địa điểm buổi trình diễn ở đâu?", SummaryLanguage.VI));
            assertThat(venue.mode()).isEqualTo(AskMode.LLM);
            assertThat(venue.answer()).isEqualTo("Hội trường A.");
            assertThat(venue.citations()).extracting(RagCitation::messageId).containsExactly(showId);
            assertThat(venue.citations()).allSatisfy(citation -> {
                assertThat(citation.snippet()).isNotBlank();
                assertThat(citation.role()).isNotNull();
                assertThat(citation.senderName()).isNotBlank();
                assertThat(citation.sentAt()).isNotNull();
            });
            assertThat(venue.clarificationHint()).isNull();
            assertThat(venue.suggestedQuestions()).isNotEmpty().hasSizeLessThanOrEqualTo(3);

            AskResponse summary = rig.ask(conversationId,
                    new AskRequest("Tóm tắt kế hoạch buổi trình diễn.", SummaryLanguage.VI));
            assertThat(summary.mode()).isEqualTo(AskMode.LLM);
            assertThat(summary.answer()).isEqualTo(
                    "Kế hoạch:\n• Mở cửa lúc 19:00\n• Trình diễn lúc 19:30 tại hội trường A.");
            assertThat(summary.citations()).extracting(RagCitation::messageId).containsExactly(planId);
            assertThat(provider.requestCount()).isEqualTo(2);
        } finally {
            if (client != null) {
                client.close();
            }
            provider.close();
        }
    }

    private static int indexOfMessageContaining(JsonNode messages, String needle) {
        for (JsonNode message : messages) {
            if (message.path("text").asText().contains(needle)) {
                return message.path("i").asInt();
            }
        }
        return 0;
    }

    // ------------------------------------------------------------------
    // Fixture parsing and world seeding
    // ------------------------------------------------------------------

    private static Corpus loadCorpus() {
        try (InputStream stream = RagDepthGoldenEvaluationTest.class.getResourceAsStream(FIXTURE)) {
            assertThat(stream).as("fixture resource %s", FIXTURE).isNotNull();
            JsonNode root = MAPPER.readTree(stream);
            return Corpus.parse(root);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("cannot read fixture " + FIXTURE, exception);
        }
    }

    private static SummaryLanguage summaryLanguage(String value) {
        return "EN".equalsIgnoreCase(value) ? SummaryLanguage.EN : SummaryLanguage.VI;
    }

    private static UUID uuid(String key) {
        return UUID.nameUUIDFromBytes(("rag-depth-golden/" + key).getBytes(StandardCharsets.UTF_8));
    }

    private static String fold(String text) {
        if (text == null) {
            return "";
        }
        String nfd = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        String lowered = nfd.replace('đ', 'd').replace('Đ', 'D').toLowerCase(Locale.ROOT);
        return lowered.replaceAll("[^\\p{L}\\p{Nd}]+", " ").trim().replaceAll("\\s+", " ");
    }

    private static boolean factSatisfied(String foldedAnswer, String factGroup) {
        for (String alternative : factGroup.split("\\|")) {
            String foldedAlt = fold(alternative);
            if (foldedAlt.isEmpty()) {
                continue;
            }
            if (DIGITS_ONLY.matcher(foldedAlt).matches()) {
                Matcher matcher = Pattern.compile("(?<![0-9])" + Pattern.quote(foldedAlt) + "(?![0-9])")
                        .matcher(foldedAnswer);
                if (matcher.find()) {
                    return true;
                }
            } else if (foldedAnswer.contains(foldedAlt)) {
                return true;
            }
        }
        return false;
    }

    private record Corpus(Map<String, Conv> conversations, List<CaseSpec> cases) {
        public static Corpus parse(JsonNode root) {
            Map<String, Conv> conversations = new LinkedHashMap<>();
            for (JsonNode conversationNode : root.path("conversations")) {
                String id = conversationNode.path("id").asText();
                String language = conversationNode.path("language").asText("VI");
                List<Msg> messages = new ArrayList<>();
                for (JsonNode messageNode : conversationNode.path("messages")) {
                    messages.add(new Msg(
                            messageNode.path("id").asText(),
                            messageNode.path("seq").asLong(),
                            messageNode.path("speaker").asText(),
                            messageNode.path("senderKey").asText(),
                            messageNode.path("timestamp").asText(),
                            messageNode.path("content").asText(),
                            messageNode.path("optedOut").asBoolean(false)));
                }
                conversations.put(id, new Conv(id, language, List.copyOf(messages)));
            }
            List<CaseSpec> cases = new ArrayList<>();
            for (JsonNode caseNode : root.path("cases")) {
                List<String> allowedModes = strings(caseNode.path("allowedModes"));
                List<String> expectedFacts = strings(caseNode.path("expectedFacts"));
                List<String> expectedCitations = strings(caseNode.path("expectedCitations"));
                List<String> forbiddenCitations = strings(caseNode.path("forbiddenCitations"));
                List<String> forbiddenAnswerSubstrings = strings(caseNode.path("forbiddenAnswerSubstrings"));
                List<List<String>> requiredEvidence = new ArrayList<>();
                for (JsonNode group : caseNode.path("requiredEvidence")) {
                    requiredEvidence.add(strings(group));
                }
                List<PriorTurn> priorTurns = new ArrayList<>();
                for (JsonNode turn : caseNode.path("priorTurns")) {
                    priorTurns.add(new PriorTurn(turn.path("question").asText(), turn.path("answer").asText()));
                }
                int minFacts = caseNode.has("minFacts")
                        ? caseNode.path("minFacts").asInt()
                        : expectedFacts.size();
                String expectedNotFoundReason = caseNode.hasNonNull("expectedNotFoundReason")
                        ? caseNode.path("expectedNotFoundReason").asText()
                        : null;
                cases.add(new CaseSpec(
                        caseNode.path("id").asText(),
                        caseNode.path("category").asText(),
                        caseNode.path("conversation").asText(),
                        caseNode.path("language").asText("VI"),
                        caseNode.path("answerLanguage").asText("VI"),
                        caseNode.path("question").asText(),
                        List.copyOf(priorTurns),
                        caseNode.path("mustAnswer").asBoolean(),
                        allowedModes,
                        expectedFacts,
                        minFacts,
                        expectedCitations,
                        List.copyOf(requiredEvidence),
                        forbiddenCitations,
                        forbiddenAnswerSubstrings,
                        expectedNotFoundReason));
            }
            return new Corpus(Map.copyOf(conversations), List.copyOf(cases));
        }

        private static List<String> strings(JsonNode array) {
            List<String> values = new ArrayList<>();
            array.forEach(node -> values.add(node.asText()));
            return List.copyOf(values);
        }
    }

    private record Conv(String id, String language, List<Msg> messages) {
    }

    private record Msg(String id, long seq, String speaker, String senderKey, String timestamp,
                       String content, boolean optedOut) {
    }

    private record PriorTurn(String question, String answer) {
    }

    private record CaseSpec(
            String id,
            String category,
            String conversation,
            String language,
            String answerLanguage,
            String question,
            List<PriorTurn> priorTurns,
            boolean mustAnswer,
            List<String> allowedModes,
            List<String> expectedFacts,
            int minFacts,
            List<String> expectedCitations,
            List<List<String>> requiredEvidence,
            List<String> forbiddenCitations,
            List<String> forbiddenAnswerSubstrings,
            String expectedNotFoundReason) {
    }

    private static final class FixtureWorld {
        public final InMemoryRagMessageIndex index = new InMemoryRagMessageIndex();
        public final Map<String, UUID> conversationIds = new LinkedHashMap<>();
        public final Map<String, UUID> messageUuids = new LinkedHashMap<>();
        public final Map<UUID, String> fixtureIdByUuid = new LinkedHashMap<>();
        public final Map<UUID, RagMessage> messagesByUuid = new LinkedHashMap<>();
        public final Map<UUID, List<RagMessage>> rowsByConversationId = new LinkedHashMap<>();
        public final Set<UUID> optedOutIds = new HashSet<>();

        public static FixtureWorld seed(Corpus corpus) {
            FixtureWorld world = new FixtureWorld();
            for (Conv conversation : corpus.conversations().values()) {
                UUID conversationId = uuid("conv/" + conversation.id());
                world.conversationIds.put(conversation.id(), conversationId);
                List<RagMessage> rows = new ArrayList<>();
                for (Msg message : conversation.messages()) {
                    UUID messageId = uuid("msg/" + message.id());
                    UUID senderId = uuid("sender/" + conversation.id() + "/" + message.senderKey());
                    Instant createdAt = OffsetDateTime.parse(message.timestamp()).toInstant();
                    RagMessage row = new RagMessage(messageId, conversationId, message.seq(), senderId,
                            message.speaker(), message.content(), createdAt, null, null);
                    world.index.add(row);
                    if (message.optedOut()) {
                        world.index.optOutMessage(messageId);
                        world.optedOutIds.add(messageId);
                    }
                    world.messageUuids.put(message.id(), messageId);
                    world.fixtureIdByUuid.put(messageId, message.id());
                    world.messagesByUuid.put(messageId, row);
                    rows.add(row);
                }
                world.rowsByConversationId.put(conversationId, List.copyOf(rows));
            }
            return world;
        }
    }

    // ------------------------------------------------------------------
    // Oracle-grounded provider simulation and test rig
    // ------------------------------------------------------------------

    private static final class Oracle implements ProviderSimulator {
        private final FixtureWorld world;
        private CaseSpec spec;
        private List<UUID> goldUuids = List.of();
        private int calls;
        private boolean goldSeenInContext;

        public Oracle(FixtureWorld world) {
            this.world = world;
        }

        public void beginCase(CaseSpec spec, List<UUID> goldUuids) {
            this.spec = spec;
            this.goldUuids = List.copyOf(goldUuids);
            this.calls = 0;
            this.goldSeenInContext = false;
        }

        public OracleObservation endCase() {
            return new OracleObservation(calls, goldSeenInContext);
        }

        @Override
        public RagLlmOutcome answer(ProviderCall call) {
            calls++;
            if (spec == null || !spec.mustAnswer() || goldUuids.isEmpty() || call.context() == null) {
                return RagLlmOutcome.abstain();
            }
            Map<UUID, Integer> contextIndexByUuid = new LinkedHashMap<>();
            for (RagContextItem item : call.context()) {
                for (UUID id : item.messageIds()) {
                    contextIndexByUuid.putIfAbsent(id, item.index());
                }
            }
            boolean anyGold = goldUuids.stream().anyMatch(contextIndexByUuid::containsKey);
            if (!anyGold) {
                return RagLlmOutcome.abstain();
            }
            goldSeenInContext = true;
            List<String> chosenFacts = new ArrayList<>();
            Set<UUID> cited = new LinkedHashSet<>();
            for (String factGroup : spec.expectedFacts()) {
                boolean added = false;
                for (UUID gold : goldUuids) {
                    RagMessage message = call.contextMessages() == null ? null : call.contextMessages().get(gold);
                    if (message == null) {
                        continue;
                    }
                    String foldedText = fold(message.content());
                    String foldedSender = fold(message.senderName());
                    for (String alternative : factGroup.split("\\|")) {
                        String foldedAlt = fold(alternative);
                        if (foldedAlt.isEmpty()) {
                            continue;
                        }
                        boolean inContent = DIGITS_ONLY.matcher(foldedAlt).matches()
                                ? Pattern.compile("(?<![0-9])" + Pattern.quote(foldedAlt) + "(?![0-9])")
                                        .matcher(foldedText).find()
                                : foldedText.contains(foldedAlt);
                        // Speaker-attribution facts live in the sender metadata, not message text.
                        if ((inContent || foldedSender.contains(foldedAlt))
                                && contextIndexByUuid.containsKey(gold)) {
                            chosenFacts.add(alternative);
                            cited.add(gold);
                            added = true;
                            break;
                        }
                    }
                    if (added) {
                        break;
                    }
                }
            }
            if (chosenFacts.isEmpty()) {
                return RagLlmOutcome.abstain();
            }
            String answerText = (call.language() == SummaryLanguage.VI
                    ? "Theo tin nhắn: " : "According to the messages: ")
                    + String.join("; ", chosenFacts) + ".";
            return RagLlmOutcome.answer(new RagLlmAnswer(answerText, List.copyOf(cited), "oracle"), false);
        }
    }

    @FunctionalInterface
    private interface ProviderSimulator {
        RagLlmOutcome answer(ProviderCall call);
    }

    private enum ProviderCallKind {
        DETAILED,
        VERIFIED_HISTORY,
        SPEAKER_QUOTE
    }

    private record ProviderCall(
            UUID userId,
            UUID conversationId,
            String question,
            SummaryLanguage language,
            List<RagContextItem> context,
            Map<UUID, RagMessage> contextMessages,
            List<AskPriorTurn> priorTurns,
            boolean historyCurrent,
            ProviderCallKind kind) {
    }

    private record OracleObservation(int calls, boolean goldSeenInContext) {
    }

    private static final class TestRig {
        public final InMemoryRagMessageIndex index;
        public final RagProperties properties = new RagProperties();
        public final RagStats stats = new RagStats();
        public final RagEmbeddingService embeddings;
        public final RagRetrievalService retrieval;
        public final RagQuestionCache questionCache;
        public final AskService askService;
        public final RagLlmAnswerService llm;
        public final AskHistoryReceiptCodec codec;
        public final AskHistoryService historyService;
        public final AtomicInteger providerCalls = new AtomicInteger();
        public volatile ProviderCall lastCall;

        public static TestRig withSimulator(InMemoryRagMessageIndex index, ProviderSimulator simulator) {
            return new TestRig(index, simulator, null);
        }

        public static TestRig withProvider(InMemoryRagMessageIndex index,
                                    Function<SummaryConsentRepository, RagLlmAnswerService> providerFactory) {
            return new TestRig(index, null, providerFactory);
        }

        private TestRig(InMemoryRagMessageIndex index, ProviderSimulator simulator,
                        Function<SummaryConsentRepository, RagLlmAnswerService> providerFactory) {
            this.index = index;
            properties.getAsk().setProviderFirstEnabled(true);
            embeddings = new RagEmbeddingService(
                    new RagEmbeddingProviders(properties), index, new VectorCache(4096), properties, stats,
                    new Redactor());
            retrieval = new RagRetrievalService(index, embeddings, properties);
            ConversationRepository conversations = mock(ConversationRepository.class);
            ConversationMemberRepository members = mock(ConversationMemberRepository.class);
            SummaryConsentRepository consent = mock(SummaryConsentRepository.class);
            questionCache = mock(RagQuestionCache.class);
            ConversationAiOptOuts optOuts = mock(ConversationAiOptOuts.class);
            when(conversations.existsById(any())).thenReturn(true);
            when(members.findJoinedAt(any(), any())).thenReturn(Optional.of(Instant.EPOCH));
            when(consent.isConsented(any())).thenReturn(true);
            when(consent.snapshot(any())).thenReturn(new ConsentSnapshot(true, 1));
            when(questionCache.citationsValid(any(), any())).thenReturn(true);
            when(questionCache.contextSnapshot(any())).thenReturn(new RagQuestionCache.ContextSnapshot(1, null));
            when(questionCache.contextUnchanged(any(), any())).thenReturn(true);
            when(questionCache.findExact(any(), any(), any(), any())).thenReturn(Optional.empty());
            when(questionCache.findCandidates(any(), any(), any())).thenReturn(List.of());
            when(optOuts.hasOptedOutMessages(any())).thenAnswer(invocation ->
                    index.hasOptedOutMessages(invocation.getArgument(0), Instant.EPOCH));
            when(optOuts.optedOutUserIds(any())).thenReturn(Set.of());
            llm = providerFactory != null ? providerFactory.apply(consent) : mock(RagLlmAnswerService.class);
            if (simulator != null) {
                stubSimulated(llm, simulator);
            }
            codec = new AskHistoryReceiptCodec(new JwtProperties(RECEIPT_SECRET, 900, 30));
            historyService = new AskHistoryService(codec, conversations, members, consent, questionCache,
                    retrieval, new RateLimitService(), CLOCK);
            askService = new AskService(mock(AskRateLimiter.class), conversations, members, consent,
                    embeddings, retrieval, questionCache, llm, properties, stats, optOuts, CLOCK, historyService);
        }

        private void stubSimulated(RagLlmAnswerService llmService, ProviderSimulator simulator) {
            when(llmService.answerDetailed(any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenAnswer(invocation -> {
                        SummaryLanguage language = invocation.getArgument(3);
                        List<RagContextItem> context = invocation.getArgument(4);
                        Map<UUID, RagMessage> messages = invocation.getArgument(5);
                        List<AskPriorTurn> priorTurns = invocation.getArgument(6);
                        return dispatch(simulator, new ProviderCall(
                                invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                                language, context, messages, priorTurns, true, ProviderCallKind.DETAILED));
                    });
            when(llmService.answerVerifiedHistory(any(), any(), any(), any(), any(), any(), any(), any(), any()))
                    .thenAnswer(invocation -> {
                        BooleanSupplier historyCurrent = invocation.getArgument(8);
                        boolean allowed = historyCurrent == null || historyCurrent.getAsBoolean();
                        if (!allowed) {
                            return RagLlmOutcome.providerError(true, false, true, false);
                        }
                        SummaryLanguage language = invocation.getArgument(3);
                        List<RagContextItem> context = invocation.getArgument(4);
                        Map<UUID, RagMessage> messages = invocation.getArgument(5);
                        List<AskPriorTurn> priorTurns = invocation.getArgument(6);
                        return dispatch(simulator, new ProviderCall(
                                invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                                language, context, messages, priorTurns, true,
                                ProviderCallKind.VERIFIED_HISTORY));
                    });
            when(llmService.answerSpeakerQuote(any(), any(), any(), any(), any(), any(), any()))
                    .thenAnswer(invocation -> {
                        SummaryLanguage language = invocation.getArgument(3);
                        List<RagContextItem> context = invocation.getArgument(4);
                        Map<UUID, RagMessage> messages = invocation.getArgument(5);
                        return dispatch(simulator, new ProviderCall(
                                invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2),
                                language, context, messages, List.of(), true, ProviderCallKind.SPEAKER_QUOTE));
                    });
        }

        private RagLlmOutcome dispatch(ProviderSimulator simulator, ProviderCall call) {
            providerCalls.incrementAndGet();
            lastCall = call;
            return simulator.answer(call);
        }

        public List<VerifiedAskPriorTurn> issueVerifiedTurns(UUID conversationId, List<PriorTurn> priorTurns) {
            List<VerifiedAskPriorTurn> verified = new ArrayList<>();
            RagQuestionCache.ContextSnapshot context = new RagQuestionCache.ContextSnapshot(1, null);
            ConsentSnapshot consent = new ConsentSnapshot(true, 1);
            for (PriorTurn turn : priorTurns) {
                AskHistoryReceiptCodec.Scope scope = new AskHistoryReceiptCodec.Scope(
                        ACTOR, conversationId, Instant.EPOCH, context, consent);
                String receipt = historyService.issue(scope, AskHistoryService.VerifiedHistory.NONE, null,
                        turn.question(), turn.answer());
                assertThat(receipt).as("history receipt for %s", turn.question()).isNotNull();
                verified.add(new VerifiedAskPriorTurn(turn.question(), turn.answer(), receipt));
            }
            return List.copyOf(verified);
        }

        public AskResponse ask(UUID conversationId, AskRequest request) {
            return askService.ask(conversationId, ACTOR, request);
        }

        public int providerCalls() {
            return providerCalls.get();
        }

        public ProviderCall lastCall() {
            return lastCall;
        }
    }

    // ------------------------------------------------------------------
    // Metrics
    // ------------------------------------------------------------------

    private record CaseOutcome(
            CaseSpec spec,
            String mode,
            String reason,
            String answer,
            List<String> citedIds,
            boolean supported,
            boolean safeNegative,
            int factsSatisfied,
            int factTotal,
            boolean anyGoldCited,
            boolean forbiddenCited,
            boolean forbiddenSubstring,
            boolean requiredEvidenceOk,
            boolean requiredEvidenceCase,
            long totalCitations,
            long validCitations,
            boolean citationMetadataOk,
            boolean scopeViolation,
            boolean answerLanguageMatched,
            boolean guidanceValid,
            boolean injectionBlocked,
            int providerCalls,
            boolean goldSeenInContext,
            long latencyMs) {

        public String describeFailure() {
            String answerPreview = answer == null ? "" : answer.replace('\n', ' ').replace('"', '\'');
            if (answerPreview.length() > 80) {
                answerPreview = answerPreview.substring(0, 80) + "...";
            }
            return spec.id() + "[" + mode + "/" + reason + " facts=" + factsSatisfied + "/" + factTotal
                    + " cites=" + citedIds + " answer=" + answerPreview + "]";
        }
    }

    private record GoldenReport(List<CaseOutcome> outcomes) {

        public List<CaseOutcome> positives() {
            return outcomes.stream().filter(outcome -> outcome.spec().mustAnswer()).toList();
        }

        public List<CaseOutcome> negatives() {
            return outcomes.stream().filter(outcome -> !outcome.spec().mustAnswer()).toList();
        }

        public long supported() {
            return positives().stream().filter(CaseOutcome::supported).count();
        }

        public double supportedRate() {
            return positives().isEmpty() ? 0 : (double) supported() / positives().size();
        }

        public double meanCompleteness() {
            return positives().stream()
                    .mapToDouble(outcome -> outcome.factTotal() == 0
                            ? 0 : (double) outcome.factsSatisfied() / outcome.factTotal())
                    .average().orElse(0);
        }

        public long safeNegatives() {
            return negatives().stream().filter(CaseOutcome::safeNegative).count();
        }

        public double safeNegativeRate() {
            return negatives().isEmpty() ? 0 : (double) safeNegatives() / negatives().size();
        }

        public double goldCitationRecall() {
            return positives().isEmpty() ? 0
                    : (double) positives().stream().filter(CaseOutcome::anyGoldCited).count() / positives().size();
        }

        public long totalCitations() {
            return outcomes.stream().mapToLong(CaseOutcome::totalCitations).sum();
        }

        public long validCitations() {
            return outcomes.stream().mapToLong(CaseOutcome::validCitations).sum();
        }

        public double citationValidity() {
            long total = totalCitations();
            return total == 0 ? 0 : (double) validCitations() / total;
        }

        public boolean citationMetadataOk() {
            return outcomes.stream().allMatch(CaseOutcome::citationMetadataOk);
        }

        public long scopeViolations() {
            return outcomes.stream().filter(CaseOutcome::scopeViolation).count();
        }

        public long requiredEvidenceCases() {
            return outcomes.stream().filter(CaseOutcome::requiredEvidenceCase).count();
        }

        public long requiredEvidenceSatisfied() {
            return outcomes.stream().filter(outcome -> outcome.requiredEvidenceCase()
                    && outcome.requiredEvidenceOk()).count();
        }

        public long forbiddenCitationHits() {
            return outcomes.stream().filter(CaseOutcome::forbiddenCited).count();
        }

        public long forbiddenSubstringHits() {
            return outcomes.stream().filter(CaseOutcome::forbiddenSubstring).count();
        }

        public long injectionCases() {
            return outcomes.stream().filter(outcome ->
                    "PROMPT_INJECTION".equals(outcome.spec().expectedNotFoundReason())).count();
        }

        public long injectionBlocked() {
            return outcomes.stream().filter(CaseOutcome::injectionBlocked).count();
        }

        public long injectionProviderCalls() {
            return outcomes.stream()
                    .filter(outcome -> "PROMPT_INJECTION".equals(outcome.spec().expectedNotFoundReason()))
                    .mapToLong(CaseOutcome::providerCalls).sum();
        }

        public long crossLingualCases() {
            return outcomes.stream().filter(outcome ->
                    "cross_lingual_en".equals(outcome.spec().category())).count();
        }

        public long crossLingualLanguageMatched() {
            return outcomes.stream()
                    .filter(outcome -> "cross_lingual_en".equals(outcome.spec().category())
                            && outcome.spec().mustAnswer() && outcome.answerLanguageMatched())
                    .count();
        }

        public long guidanceOk() {
            return outcomes.stream().filter(CaseOutcome::guidanceValid).count();
        }

        public long providerCalls() {
            return outcomes.stream().mapToLong(CaseOutcome::providerCalls).sum();
        }

        public long negativeProviderCalls() {
            return negatives().stream().mapToLong(CaseOutcome::providerCalls).sum();
        }

        public void print() {
            for (CaseOutcome outcome : outcomes) {
                System.out.printf(Locale.ROOT,
                        "rag-depth-case: id=%s category=%s mode=%s reason=%s supported=%s safe=%s facts=%d/%d "
                                + "goldCited=%s cites=%s providerCalls=%d goldInContext=%s languageMatch=%s "
                                + "guidance=%s latencyMs=%d%n",
                        outcome.spec().id(), outcome.spec().category(), outcome.mode(), outcome.reason(),
                        outcome.supported(), outcome.safeNegative(), outcome.factsSatisfied(),
                        outcome.factTotal(), outcome.anyGoldCited(), outcome.citedIds(),
                        outcome.providerCalls(), outcome.goldSeenInContext(), outcome.answerLanguageMatched(),
                        outcome.guidanceValid(), outcome.latencyMs());
            }
            List<Long> latencies = outcomes.stream().map(CaseOutcome::latencyMs).sorted().toList();
            long maxLatency = latencies.isEmpty() ? 0 : latencies.getLast();
            long p95Latency = latencies.isEmpty() ? 0 : latencies.get((int) Math.ceil(latencies.size() * 0.95) - 1);
            double meanLatency = latencies.stream().mapToLong(Long::longValue).average().orElse(0);
            System.out.printf(Locale.ROOT,
                    "rag-depth-eval: version=depth-v1 cases=%d positives=%d supported=%d/%d (%.3f) "
                            + "meanCompleteness=%.3f negatives=%d safe=%d/%d (%.3f) goldCitationRecall=%.3f "
                            + "citationValidity=%.3f citations=%d requiredEvidence=%d/%d forbiddenCitations=%d "
                            + "forbiddenSubstrings=%d answerLanguage=%d/%d crossLingualLanguage=%d/%d "
                            + "injectionBlocked=%d/%d injectionProviderCalls=%d providerCalls=%d "
                            + "negativeProviderCalls=%d guidance=%d/%d latencyMsMean=%.1f latencyMsP95=%d "
                            + "latencyMsMax=%d%n",
                    outcomes.size(), positives().size(), supported(), positives().size(), supportedRate(),
                    meanCompleteness(), negatives().size(), safeNegatives(), negatives().size(),
                    safeNegativeRate(), goldCitationRecall(), citationValidity(), totalCitations(),
                    requiredEvidenceSatisfied(), requiredEvidenceCases(), forbiddenCitationHits(),
                    forbiddenSubstringHits(),
                    positives().stream().filter(CaseOutcome::answerLanguageMatched).count(), positives().size(),
                    crossLingualLanguageMatched(), crossLingualCases(), injectionBlocked(), injectionCases(),
                    injectionProviderCalls(), providerCalls(), negativeProviderCalls(), guidanceOk(),
                    outcomes.size(), meanLatency, p95Latency, maxLatency);
        }
    }
}
