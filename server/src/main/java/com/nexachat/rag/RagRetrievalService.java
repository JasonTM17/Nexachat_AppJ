package com.nexachat.rag;

import com.nexachat.summary.SummaryLanguage;
import com.nexachat.summary.engine.Mmr;
import com.nexachat.summary.engine.SummaryCandidate;
import com.nexachat.summary.engine.SummaryMessage;
import com.nexachat.summary.engine.SummarySignals;
import com.nexachat.summary.engine.SummaryWindow;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Hybrid retrieval: pg_trgm lexical candidates plus vector cosine, fused with
 * reciprocal-rank fusion, diversified with MMR and expanded into a budgeted
 * prompt context.
 */
@Service
@Profile("!test")
public class RagRetrievalService {

    /** Recent messages sampled to detect the conversation's language for provider-first asks. */
    private static final int PROVIDER_CONVERSATION_LANGUAGE_WINDOW = 50;

    private final RagMessageIndex index;
    private final RagEmbeddingService embeddings;
    private final RagProperties properties;
    private final HardeningP5Properties p5Properties;
    private final HybridRagRetriever hybridRetriever;
    private final RagQueryExpansion queryExpansion;

    public RagRetrievalService(
            RagMessageIndex index,
            RagEmbeddingService embeddings,
            RagProperties properties) {
        this(index, embeddings, properties, (HardeningP5Properties) null,
                (HybridRagRetriever) null, (RagQueryExpansion) null);
    }

    RagRetrievalService(
            RagMessageIndex index,
            RagEmbeddingService embeddings,
            RagProperties properties,
            HardeningP5Properties p5Properties) {
        this(index, embeddings, properties, p5Properties, null, null);
    }

    RagRetrievalService(
            RagMessageIndex index,
            RagEmbeddingService embeddings,
            RagProperties properties,
            HardeningP5Properties p5Properties,
            HybridRagRetriever hybridRetriever) {
        this(index, embeddings, properties, p5Properties, hybridRetriever, null);
    }

    RagRetrievalService(
            RagMessageIndex index,
            RagEmbeddingService embeddings,
            RagProperties properties,
            HardeningP5Properties p5Properties,
            HybridRagRetriever hybridRetriever,
            RagQueryExpansion queryExpansion) {
        this.index = index;
        this.embeddings = embeddings;
        this.properties = properties;
        this.p5Properties = p5Properties != null ? p5Properties : new HardeningP5Properties();
        this.hybridRetriever = hybridRetriever;
        this.queryExpansion = queryExpansion;
    }

    @Autowired
    public RagRetrievalService(
            RagMessageIndex index,
            RagEmbeddingService embeddings,
            RagProperties properties,
            ObjectProvider<HardeningP5Properties> p5Properties,
            ObjectProvider<HybridRagRetriever> hybridRetrieverProvider,
            ObjectProvider<RagQueryExpansion> queryExpansionProvider) {
        this(index, embeddings, properties,
                p5Properties != null ? p5Properties.getIfAvailable(HardeningP5Properties::new) : null,
                hybridRetrieverProvider != null ? hybridRetrieverProvider.getIfAvailable() : null,
                queryExpansionProvider != null ? queryExpansionProvider.getIfAvailable() : null);
    }

    public RetrievalResult retrieve(
            UUID conversationId, String question, SummaryLanguage language, boolean consented) {
        return retrieve(conversationId, question, language, consented, null);
    }

    /**
     * Retrieves only messages created at or after {@code admittedFrom}, the asking member's
     * admission time, so an answer never draws on content from before they joined. Null means
     * no bound.
     */
    public RetrievalResult retrieve(
            UUID conversationId, String question, SummaryLanguage language, boolean consented,
            java.time.Instant admittedFrom) {
        return retrieve(conversationId, question, language, consented, admittedFrom, false);
    }

    /**
     * When {@code requireAnswerEvidence} is true, rank or vector evidence alone is not
     * enough: the essential question terms must co-occur in one candidate. Bounded fuzzy
     * matching protects typo/diacritic variants, while vector similarity can support a
     * fuzzy candidate but cannot manufacture answerability by itself.
     */
    public RetrievalResult retrieve(
            UUID conversationId, String question, SummaryLanguage language, boolean consented,
            java.time.Instant admittedFrom, boolean requireAnswerEvidence) {
        return retrieve(conversationId, null, question, language, consented, admittedFrom, requireAnswerEvidence);
    }

    /** User-aware overload so external embedding calls re-check live requester consent. */
    public RetrievalResult retrieve(
            UUID conversationId, UUID userId, String question, SummaryLanguage language, boolean consented,
            java.time.Instant admittedFrom, boolean requireAnswerEvidence) {
        return retrieve(conversationId, userId, question, language, consented,
                admittedFrom, requireAnswerEvidence, null);
    }

    /** Deadline-aware variant used by the synchronous ask path. */
    public RetrievalResult retrieve(
            UUID conversationId, UUID userId, String question, SummaryLanguage language, boolean consented,
            java.time.Instant admittedFrom, boolean requireAnswerEvidence, AskDeadline deadline) {
        return retrieve(conversationId, userId, question, language, consented, admittedFrom,
                requireAnswerEvidence, deadline, null);
    }

    UUID findSpeaker(UUID conversationId, Instant admittedFrom, String name) {
        List<UUID> candidates = index.findEligibleSpeakerIds(conversationId, admittedFrom, name);
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }

    boolean speakerUnchanged(UUID conversationId, AskSpeakerLookup.Binding binding) {
        return binding.senderId().equals(findSpeaker(conversationId, binding.admittedFrom(), binding.name()));
    }

    RetrievalResult retrieveRecentBySpeaker(
            UUID conversationId, AskSpeakerLookup.Binding speaker, AskDeadline deadline) {
        return retrieveRecentBySpeaker(conversationId, speaker, "", SummaryLanguage.AUTO, deadline);
    }

    RetrievalResult retrieveRecentBySpeaker(
            UUID conversationId, AskSpeakerLookup.Binding speaker, String question,
            SummaryLanguage language, AskDeadline deadline) {
        check(deadline);
        RagProperties.Retrieval config = properties.getRetrieval();
        int limit = Math.max(8, Math.min(25, config.getMmrLimit() * 3));
        List<RagMessage> recent = index.recentMessagesBySpeaker(
                conversationId, speaker.senderId(), limit, speaker.admittedFrom());
        List<String> mediaTerms = RagMessageText.mediaTermsForQuestion(question);
        List<RagMessage> mediaHits = mediaTerms.isEmpty() ? List.of()
                : index.lexicalCandidatesBySpeaker(
                        conversationId, speaker.senderId(), mediaTerms, limit, speaker.admittedFrom());
        Map<UUID, RagMessage> mergedById = new LinkedHashMap<>();
        // Prioritize media messages matching what the user asked about ("gửi ảnh gì"), then recent speech.
        for (RagMessage hit : mediaHits) {
            mergedById.put(hit.id(), hit);
        }
        for (int i = recent.size() - 1; i >= 0; i--) {
            RagMessage message = recent.get(i);
            mergedById.putIfAbsent(message.id(), message);
        }
        List<RagMessage> combined = List.copyOf(mergedById.values());
        if (combined.isEmpty()) {
            return empty(false);
        }
        List<ScoredMessage> scored = new ArrayList<>(combined.size());
        for (RagMessage message : combined) {
            scored.add(new ScoredMessage(message, 1.0));
        }
        List<RagMessage> chronological = new ArrayList<>(combined);
        chronological.sort(Comparator.comparingLong(RagMessage::seq));
        RagContextBuilder.ContextResult contextResult = RagContextBuilder.buildSpeakerContext(
                scored, chronological, config, speaker.admittedFrom());
        return new RetrievalResult(
                List.copyOf(scored),
                combined.getFirst(),
                contextResult.context(),
                1.0,
                contextResult.inputChars(),
                contextResult.messages(),
                false,
                chronological,
                List.copyOf(scored),
                false,
                true);
    }

    RetrievalResult retrieveForSpeaker(
            UUID conversationId, UUID userId, String question, SummaryLanguage language, boolean consented,
            AskSpeakerLookup.Binding speaker, AskDeadline deadline) {
        return retrieve(conversationId, userId, question, language, consented, speaker.admittedFrom(),
                true, deadline, speaker.senderId());
    }

    /**
     * Provider-first retrieval: open retrieval (no evidence gate, consented) followed by a
     * bounded answerability pre-check. A question in the conversation's language must share
     * its salient terms with the admitted pool; a question in a different language skips
     * that check. Either way the provider receives the union of the fused hits plus the
     * freshest admitted tail under the same context budget, because paraphrased and
     * cross-lingual evidence rarely survives lexical ranking while the provider itself
     * arbitrates answerability. The evidence gate stays off — the not-found score floor
     * never applies here.
     */
    public RetrievalResult retrieveForProvider(
            UUID conversationId, UUID userId, String question, SummaryLanguage language,
            Instant admittedFrom, AskDeadline deadline) {
        return retrieveForProvider(conversationId, userId, question, language, admittedFrom, deadline, false);
    }

    /**
     * Provider-first retrieval. A broad aggregation or recap question is about the whole
     * admitted context rather than a single fact, so it must not be rejected by a lexical
     * pre-check looking for question terms inside message text.
     */
    public RetrievalResult retrieveForProvider(
            UUID conversationId, UUID userId, String question, SummaryLanguage language,
            Instant admittedFrom, AskDeadline deadline, boolean broadAggregation) {
        return retrieveForProvider(conversationId, userId, question, language, admittedFrom,
                deadline, broadAggregation, question);
    }

    // Only the current question may go to the expansion model. The retrieval query
    // can include terms from prior turns whose receipts may no longer be valid.
    RetrievalResult retrieveForProvider(
            UUID conversationId, UUID userId, String question, SummaryLanguage language,
            Instant admittedFrom, AskDeadline deadline, boolean broadAggregation, String currentQuestion) {
        RagProperties.Retrieval config = properties.getRetrieval();
        List<RagMessage> recent = index.recentMessages(
                conversationId, config.getMaxCandidateMessages(), admittedFrom);
        SummaryLanguage conversationLanguage = providerConversationLanguage(recent);
        boolean crossLanguage = conversationLanguage != null && conversationLanguage != language;
        int budget = broadAggregation
                ? Math.max(1, Math.max(config.getMaxContextChars(), config.getBroadMaxContextChars()))
                : Math.max(1, config.getMaxContextChars());
        boolean followUpRewrite = currentQuestion != null && !question.equals(currentQuestion);
        boolean longConversation = recent.stream()
                .mapToLong(message -> codePoints(message.content())).sum() > budget;
        String retrievalQuestion = question;
        SummaryLanguage retrievalLanguage = language;
        boolean expansionTried = false;
        boolean expansionApplied = false;
        if (queryExpansion != null && longConversation && !broadAggregation && !followUpRewrite) {
            expansionTried = true;
            RagQueryExpansion.Expansion expansion = expandQuery(
                    userId, currentQuestion, language, conversationLanguage, deadline);
            if (expansion != null) {
                retrievalQuestion = expansion.retrievalText(question);
                retrievalLanguage = conversationLanguage != null ? conversationLanguage : language;
                expansionApplied = true;
            }
        }
        int termLimit = expansionApplied
                ? Math.max(config.getLexicalTermLimit(), 16)
                : config.getLexicalTermLimit();
        RetrievalResult open = retrieve(conversationId, userId, retrievalQuestion, retrievalLanguage, true,
                admittedFrom, false, deadline, null, termLimit);
        if (open.isEmpty() && recent.isEmpty()) {
            return RetrievalResult.providerEmpty(open.optedOutEvidenceOverlap());
        }
        boolean prefilterApplies = !broadAggregation && !expansionApplied
                && (conversationLanguage == null || conversationLanguage == language);
        if (prefilterApplies && !providerPrefilterAdmits(question, language, recent, open)
                && queryExpansion != null && !expansionTried && !followUpRewrite) {
            expansionTried = true;
            RagQueryExpansion.Expansion expansion = expandQuery(
                    userId, currentQuestion, language, conversationLanguage, deadline);
            if (expansion != null) {
                retrievalQuestion = expansion.retrievalText(question);
                retrievalLanguage = conversationLanguage != null ? conversationLanguage : language;
                expansionApplied = true;
                // The first pass already had the per-ask external embedding allowance.
                // Re-rank the expanded terms with the local provider only.
                open = retrieve(conversationId, userId, retrievalQuestion, retrievalLanguage, false,
                        admittedFrom, false, deadline, null, Math.max(config.getLexicalTermLimit(), 16));
                if (open.isEmpty() && recent.isEmpty()) {
                    return RetrievalResult.providerEmpty(open.optedOutEvidenceOverlap());
                }
            }
        }
        if (prefilterApplies && !expansionApplied
                && !providerPrefilterAdmits(question, language, recent, open)) {
            return RetrievalResult.providerEmpty(open.optedOutEvidenceOverlap());
        }
        check(deadline);
        Map<UUID, RagMessage> union = new LinkedHashMap<>();
        for (ScoredMessage scored : open.ranked()) {
            RagMessage message = scored.message();
            if (message != null && message.id() != null) {
                union.put(message.id(), message);
            }
        }
        int used = union.values().stream()
                .mapToInt(message -> codePoints(message.content())).sum();
        // When query and messages use different languages, lexical matches can
        // be scarce. Keep the newest half of the remaining budget and prefer
        // distinct topics over repeated status templates for the rest.
        boolean crossLanguageForUnion = crossLanguage && !expansionApplied;
        int freshBudget = used + Math.max(0, budget - used) / 2;
        Set<List<String>> seen = new HashSet<>();
        List<RagMessage> deferred = new ArrayList<>();
        for (int position = recent.size() - 1; position >= 0 && used < budget; position--) {
            RagMessage message = recent.get(position);
            if (message == null || union.containsKey(message.id())) continue;
            int chars = codePoints(message.content());
            if (used + chars > budget) continue;
            if (crossLanguageForUnion) {
                if (position % 64 == 0) check(deadline);
                List<String> terms = RagQuestionTerms.contentTerms(message.content(), conversationLanguage);
                boolean distinct = !terms.isEmpty() && seen.add(terms);
                if (!distinct && used >= freshBudget) {
                    deferred.add(message);
                    continue;
                }
            }
            union.put(message.id(), message);
            used += chars;
        }
        // Numeric variations and short updates may still matter. Fill any
        // remaining room in recency order, retaining original content and IDs.
        for (RagMessage message : deferred) {
            int chars = codePoints(message.content());
            if (used + chars <= budget) {
                union.put(message.id(), message);
                used += chars;
            }
        }
        List<RagMessage> unionRecent = union.values().stream()
                .sorted(Comparator.comparingLong(RagMessage::seq))
                .toList();
        // The context builder only includes primaries and their near neighbors, so the
        // union tail must be passed as primaries itself: fused hits first in rank order,
        // then the freshest admitted tail in recency order. The builder budget-caps the
        // result either way and serializes it chronologically.
        Set<UUID> hitIds = new HashSet<>();
        List<ScoredMessage> primaries = new ArrayList<>(open.ranked().size() + unionRecent.size());
        for (ScoredMessage scored : open.ranked()) {
            if (scored.message() != null && hitIds.add(scored.message().id())) {
                primaries.add(scored);
            }
        }
        for (int position = unionRecent.size() - 1; position >= 0; position--) {
            RagMessage message = unionRecent.get(position);
            if (hitIds.add(message.id())) {
                primaries.add(new ScoredMessage(message, 0.0));
            }
        }
        RagContextBuilder.ContextResult contextResult = RagContextBuilder.buildProviderContext(
                primaries, unionRecent, index, config, admittedFrom, budget);
        return new RetrievalResult(primaries, open.topMessage() != null ? open.topMessage()
                : unionRecent.isEmpty() ? null : unionRecent.get(unionRecent.size() - 1),
                contextResult.context(), open.bestScore(), contextResult.inputChars(),
                contextResult.messages(), open.optedOutEvidenceOverlap(), List.of(), List.of(), false, true);
    }

    private RagQueryExpansion.Expansion expandQuery(
            UUID userId, String question, SummaryLanguage language,
            SummaryLanguage conversationLanguage, AskDeadline deadline) {
        if (queryExpansion == null) {
            return null;
        }
        SummaryLanguage target = conversationLanguage != null ? conversationLanguage : language;
        try {
            return queryExpansion.expand(userId, question, language, target, deadline).orElse(null);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static SummaryLanguage providerConversationLanguage(List<RagMessage> recent) {
        int languageWindow = Math.min(recent.size(), PROVIDER_CONVERSATION_LANGUAGE_WINDOW);
        List<SummaryMessage> languageSample = new ArrayList<>(languageWindow);
        for (int position = recent.size() - languageWindow; position < recent.size(); position++) {
            RagMessage message = recent.get(position);
            languageSample.add(new SummaryMessage(
                    String.valueOf(message.id()), message.seq(),
                    String.valueOf(message.senderId()), "", message.content()));
        }
        com.nexachat.summary.engine.SummaryLanguage detected = languageSample.isEmpty() ? null
                : com.nexachat.summary.engine.LanguageDetector.detect(new SummaryWindow(languageSample));
        return detected == null ? null : SummaryLanguage.valueOf(detected.name());
    }

    private static int codePoints(String content) {
        return content == null ? 0 : content.trim().codePointCount(0, content.trim().length());
    }

    /**
     * Salient-term cost gate for same-language provider asks: at least one question term
     * that could name a fact must appear in the admitted pool, tolerating two misses.
     * Paraphrased evidence often rewords one or two question terms ("chuyển tiền" in the
     * question versus "chuyển khoản" in the message), so a single-miss tolerance rejects
     * answerable questions; the provider itself arbitrates answerability with grounded
     * abstention, while this gate only keeps clearly out-of-scope questions cheap. An
     * empty salient set passes — there is nothing lexical to disprove.
     */
    static boolean providerPrefilterAdmits(
            String question, SummaryLanguage language, List<RagMessage> recent,
            RetrievalResult retrieval) {
        List<String> salient = RagQuestionTerms.answerTerms(question, language, Integer.MAX_VALUE, false)
                .stream()
                .filter(term -> !RagQuestionTerms.PROVIDER_FIRST_QUESTION_WORDS.contains(term))
                .toList();
        if (salient.isEmpty()) {
            return true;
        }
        Set<String> pool = new HashSet<>();
        for (RagMessage message : recent) {
            pool.addAll(RagQuestionTerms.contentTerms(message.content(), language));
            pool.addAll(RagQuestionTerms.contentTerms(message.senderName(), language));
        }
        for (ScoredMessage scored : retrieval.ranked()) {
            if (scored.message() != null) {
                pool.addAll(RagQuestionTerms.contentTerms(scored.message().content(), language));
                pool.addAll(RagQuestionTerms.contentTerms(scored.message().senderName(), language));
            }
        }
        for (RagMessage message : retrieval.messages().values()) {
            pool.addAll(RagQuestionTerms.contentTerms(message.content(), language));
            pool.addAll(RagQuestionTerms.contentTerms(message.senderName(), language));
        }
        if (!recent.isEmpty() && AskService.isBroadOverviewQuestion(question)) {
            return true;
        }
        int present = 0;
        int absent = 0;
        for (String term : salient) {
            if (RagMessageText.poolMatchesTermWithMediaSynonyms(pool, term)) {
                present++;
            } else {
                absent++;
            }
        }
        // A correct paraphrase can leave more than two question terms absent ("cuộc họp"
        // versus "Chốt lịch họp" leaves three absent but five present). Accept a strong
        // majority overlap (at least four present and two more present than absent) as
        // well as the strict low-miss rule; the provider still arbitrates answerability.
        return present >= 1 && (absent <= 2 || (present >= 4 && present - absent >= 2));
    }

    private RetrievalResult retrieve(
            UUID conversationId, UUID userId, String question, SummaryLanguage language, boolean consented,
            Instant admittedFrom, boolean requireAnswerEvidence, AskDeadline deadline, UUID senderId) {
        return retrieve(conversationId, userId, question, language, consented, admittedFrom,
                requireAnswerEvidence, deadline, senderId, properties.getRetrieval().getLexicalTermLimit());
    }

    private RetrievalResult retrieve(
            UUID conversationId, UUID userId, String question, SummaryLanguage language, boolean consented,
            Instant admittedFrom, boolean requireAnswerEvidence, AskDeadline deadline, UUID senderId,
            int lexicalTermLimit) {
        check(deadline);
        RagProperties.Retrieval config = properties.getRetrieval();
        List<RagMessage> recent = senderId == null
                ? index.recentMessages(conversationId, config.getMaxCandidateMessages(), admittedFrom)
                : index.recentMessagesBySpeaker(conversationId, senderId, config.getMaxCandidateMessages(), admittedFrom);
        List<String> terms = requireAnswerEvidence
                ? RagQuestionTerms.answerTerms(question, language, lexicalTermLimit, senderId != null)
                : RagQuestionTerms.extract(question, language, lexicalTermLimit);
        List<String> queryTerms = RagMessageText.expandQueryTerms(terms, Math.max(lexicalTermLimit * 2, terms.size() + 6));
        List<RagMessage> lexicalCandidates = senderId == null
                ? index.lexicalCandidates(conversationId, queryTerms, config.getLexicalCandidateLimit(), admittedFrom)
                : index.lexicalCandidatesBySpeaker(conversationId, senderId, queryTerms, config.getLexicalCandidateLimit(), admittedFrom);
        List<ScoredMessage> ftsRanked = hybridRetriever != null && hybridRetriever.isEnabled()
                ? hybridRetriever.retrieveFtsCandidates(conversationId, userId, queryTerms, admittedFrom, senderId)
                : List.of();
        boolean optedOutEvidenceOverlap = requireAnswerEvidence
                ? index.hasOptedOutLexicalCandidates(conversationId, queryTerms, admittedFrom)
                : index.hasOptedOutMessages(conversationId, admittedFrom);
        if (recent.isEmpty() && ftsRanked.isEmpty()) {
            return empty(optedOutEvidenceOverlap);
        }

        Map<UUID, RagMessage> mergedLexicalMap = new LinkedHashMap<>();
        for (RagMessage message : lexicalCandidates) {
            mergedLexicalMap.put(message.id(), message);
        }
        for (ScoredMessage scored : ftsRanked) {
            mergedLexicalMap.putIfAbsent(scored.message().id(), scored.message());
        }
        List<RagMessage> allTextCandidates = List.copyOf(mergedLexicalMap.values());

        Map<UUID, RagMessage> vectorCandidateMap = new LinkedHashMap<>();
        int recentWindow = Math.min(config.getVectorCandidateLimit(), recent.size());
        for (int position = recent.size() - recentWindow; position < recent.size(); position++) {
            RagMessage message = recent.get(position);
            vectorCandidateMap.put(message.id(), message);
        }
        for (RagMessage message : allTextCandidates) {
            vectorCandidateMap.put(message.id(), message);
        }
        List<RagMessage> vectorCandidates = List.copyOf(vectorCandidateMap.values());

        check(deadline);
        int inlineEmbeddingBudget = Math.min(
                properties.getIndex().getLazyLimit(),
                properties.getAsk().getMaxInlineEmbeddingComputations());
        RagEmbeddingService.RetrievalEmbeddings embedded = embeddings.embedForRetrieval(
                userId, question, vectorCandidates, inlineEmbeddingBudget, consented, deadline);
        check(deadline);
        List<ScoredMessage> lexicalRanked = RagScorer.lexicalRank(allTextCandidates, question, language);
        List<ScoredMessage> vectorRanked = RagScorer.vectorRank(
                vectorCandidates, embedded.vectors(), embedded.questionVector());
        List<ScoredMessage> fused = hybridRetriever != null && hybridRetriever.isEnabled() && !ftsRanked.isEmpty()
                ? hybridRetriever.fuseHybrid(ftsRanked, lexicalRanked, vectorRanked)
                : RagScorer.fuse(lexicalRanked, vectorRanked, config.getRrfK());
        if (fused.isEmpty()) {
            if (p5Properties.isCoverageGate() && !requireAnswerEvidence && !recent.isEmpty()) {
                double floorScore = Math.max(config.getNotFoundThreshold(), 0.25);
                int limit = Math.min(config.getMmrLimit(), recent.size());
                List<ScoredMessage> fallback = new ArrayList<>(limit);
                for (int i = recent.size() - 1; i >= recent.size() - limit; i--) {
                    fallback.add(new ScoredMessage(recent.get(i), floorScore));
                }
                fused = List.copyOf(fallback);
            } else {
                return empty(optedOutEvidenceOverlap);
            }
        }
        fused = RagReranker.rerank(fused, question, language);
        List<ScoredMessage> fusedPool = new ArrayList<>(fused);
        List<ScoredMessage> answerCandidates = requireAnswerEvidence ? findAnswerCandidates(
                question, language, allTextCandidates, recent, fusedPool, embedded, config,
                senderId != null, deadline) : List.of();
        fused = List.copyOf(fusedPool);
        if (requireAnswerEvidence) {
            if (answerCandidates.isEmpty()) {
                return empty(optedOutEvidenceOverlap);
            }
            String locationSubject = senderId == null && language == SummaryLanguage.VI
                    ? RagQuestionTerms.boundLocationSubject(question, language, false) : null;
            if (locationSubject != null) {
                Set<UUID> withdrawn = RagLocationWithdrawal.withdrawn(locationSubject, answerCandidates, recent, deadline);
                if (!withdrawn.isEmpty()) {
                    List<ScoredMessage> confirmed = answerCandidates.stream()
                            .filter(candidate -> !withdrawn.contains(candidate.message().id())).toList();
                    if (confirmed.isEmpty()) {
                        return empty(optedOutEvidenceOverlap);
                    }
                    // Neighbour expansion could reintroduce a withdrawn source into a prompt.
                    // Only an independent bound assertion may answer this lookup locally.
                    ScoredMessage best = confirmed.getFirst();
                    List<RagMessage> remainingClaims = fused.stream().map(ScoredMessage::message)
                            .filter(candidate -> !withdrawn.contains(candidate.id())).toList();
                    return new RetrievalResult(confirmed, best.message(), List.of(), best.score(), 0,
                            Map.of(), optedOutEvidenceOverlap, remainingClaims, confirmed, true);
                }
            }
        }

        Map<String, RagMessage> messagesById = new LinkedHashMap<>();
        for (ScoredMessage scored : fused) {
            messagesById.put(scored.message().id().toString(), scored.message());
        }
        List<SummaryCandidate> mmrInput = fused.stream()
                .map(scored -> toSummaryCandidate(scored, language))
                .toList();
        List<SummaryCandidate> selected = Mmr.select(
                mmrInput, config.getMmrLimit(), config.getMmrLambda());
        List<ScoredMessage> ranked = selected.stream()
                .map(candidate -> new ScoredMessage(
                        messagesById.get(candidate.message().id()), candidate.score()))
                .filter(scored -> scored.message() != null)
                .toList();
        if (ranked.isEmpty()) {
            return empty(optedOutEvidenceOverlap);
        }

        check(deadline);
        // Named lookups need complete, separately citable statements by just that speaker.
        // Unrestricted neighbors or reply parents would defeat that boundary.
        RagContextBuilder.ContextResult contextResult = senderId == null
                ? RagContextBuilder.build(ranked, recent, index, config, admittedFrom)
                : RagContextBuilder.buildSpeakerContext(ranked, recent, config, admittedFrom);
        check(deadline);
        return new RetrievalResult(
                ranked,
                ranked.get(0).message(),
                contextResult.context(),
                ranked.get(0).score(),
                contextResult.inputChars(),
                contextResult.messages(),
                optedOutEvidenceOverlap,
                // MMR deduplicates similar language, including claims that differ in their value.
                // Keep the bounded, admitted pool for the local lookup check only.
                requireAnswerEvidence ? fused.stream().map(ScoredMessage::message).toList() : List.of(),
                answerCandidates, false);
    }

    private static RetrievalResult empty(boolean optedOutEvidenceOverlap) {
        if (!optedOutEvidenceOverlap) {
            return RetrievalResult.empty();
        }
        return new RetrievalResult(List.of(), null, List.of(), 0.0, 0, Map.of(), true);
    }

    private static void check(AskDeadline deadline) {
        if (deadline != null) {
            deadline.check();
        }
    }

    private List<ScoredMessage> findAnswerCandidates(
            String question,
            SummaryLanguage language,
            List<RagMessage> lexicalCandidates,
            List<RagMessage> recent,
            List<ScoredMessage> fused,
            RagEmbeddingService.RetrievalEmbeddings embedded,
            RagProperties.Retrieval config,
            boolean namedSpeaker,
            AskDeadline deadline) {
        // The SQL shortlist is budgeted, while evidence must still cover a modifier
        // near the end of a long request, such as a direction or version.
        List<String> questionTerms = RagQuestionTerms.answerTerms(
                question, language, Integer.MAX_VALUE, namedSpeaker);
        if (questionTerms.isEmpty()) {
            return List.of();
        }
        Set<UUID> lexicalCandidateIds = new HashSet<>();
        for (RagMessage candidate : lexicalCandidates) {
            lexicalCandidateIds.add(candidate.id());
        }
        RagRelationLookup relation = RagRelationLookup.parse(question, language);
        boolean needsSettledEvidence = RagExtractiveAnswerer.needsSettledEvidence(question, language);
        RagVietnameseDateLookup dateLookup = RagVietnameseDateLookup.parse(question, language);
        boolean dated = dateLookup != null || namedSpeaker && RagExtractiveAnswerer.asksForVietnameseDate(question, language);
        RagVietnamesePlaceLookup placeLookup = RagVietnamesePlaceLookup.parse(question, language, namedSpeaker);
        var valueEvidence = RagExtractiveAnswerer.valueEvidence(question, language, namedSpeaker, questionTerms);
        double requiredCoverage = config.getLexicalAnswerMinCoverage();
        boolean openingLocation = RagQuestionTerms.asksWhereSomethingOpens(question, language);
        boolean seatingCapacity = RagQuestionTerms.asksSeatingCapacity(question, language);
        boolean shortFuzzy = p5Properties.isCoverageGate();
        List<ScoredMessage> eligible = new ArrayList<>();
        for (ScoredMessage scored : fused) {
            check(deadline);
            RagMessage candidate = scored.message();
            boolean hasRetrievalEvidence = lexicalCandidateIds.contains(candidate.id())
                    || vectorCosine(candidate, embedded) >= config.getVectorAnswerThreshold();
            if (!hasRetrievalEvidence) {
                continue;
            }
            if (relation != null) {
                if (RagExtractiveAnswerer.relationStatements(candidate.content()).stream().anyMatch(relation::affirms)) {
                    eligible.add(scored);
                }
                continue;
            }
            List<String> statements = namedSpeaker || dated
                    ? RagExtractiveAnswerer.attributedStatements(candidate.content(), dated, dateLookup)
                    : RagExtractiveAnswerer.answerStatements(candidate.content(), needsSettledEvidence);
            if (!namedSpeaker && !dated && !needsSettledEvidence && statements.size() > 1) {
                // Groups of assertions can inform the provider while the local extractor still
                // requires one supporting sentence. A question cannot supply missing terms.
                statements = List.of(String.join(" ", statements));
            }
            boolean covered = statements.stream().filter(valueEvidence).anyMatch(text -> placeLookup != null
                    ? !placeLookup.places(text).isEmpty()
                    : dateLookup != null && dateLookup.inspect(text).directlyBound()
                        || hasCoverage(text, language, questionTerms, requiredCoverage,
                                openingLocation, seatingCapacity, shortFuzzy));
            if (covered) {
                eligible.add(scored);
            }
        }
        if (!eligible.isEmpty() || !p5Properties.isCoverageGate() || relation != null || placeLookup != null) {
            return eligible;
        }

        // Build a conversation-wide term set to prevent matching cross-fact distractors when
        // applying graded coverage or adjacent QA-window recovery.
        Map<UUID, ScoredMessage> fusedById = new LinkedHashMap<>();
        Map<UUID, RagMessage> poolById = new LinkedHashMap<>();
        for (RagMessage message : recent) {
            poolById.put(message.id(), message);
        }
        for (ScoredMessage scored : fused) {
            fusedById.put(scored.message().id(), scored);
            poolById.putIfAbsent(scored.message().id(), scored.message());
        }
        Map<UUID, Set<String>> messageTermMap = new LinkedHashMap<>();
        for (RagMessage message : poolById.values()) {
            messageTermMap.put(message.id(), new HashSet<>(RagQuestionTerms.contentTerms(message.content(), language)));
        }

        double gradedThreshold = p5Properties.getCoverageThreshold();
        boolean closedSlotWord = com.nexachat.summary.engine.Tokenizer.foldForMatching(question)
                .matches("(?s).*\\b(?:nao|dau|may|bao nhieu|which|where)\\b.*");
        boolean closedFactoidLookup = namedSpeaker
                || dated
                || relation != null
                || placeLookup != null
                || openingLocation
                || seatingCapacity
                || closedSlotWord
                || RagCapacityLookup.parse(question, language) != null
                || !RagNumberedSubject.in(question, language).isEmpty()
                || RagQuestionTerms.boundLocationSubject(question, language, namedSpeaker) != null
                || RagQuestionTerms.hasVietnamesePlaceCue(question)
                || !RagExtractiveAnswerer.requestedValueTypes(question).isEmpty();
        if (!closedFactoidLookup && questionTerms.size() >= 4) {
            for (ScoredMessage scored : fused) {
                check(deadline);
                RagMessage candidate = scored.message();
                boolean hasRetrievalEvidence = lexicalCandidateIds.contains(candidate.id())
                        || vectorCosine(candidate, embedded) >= config.getVectorAnswerThreshold();
                if (!hasRetrievalEvidence) {
                    continue;
                }
                List<String> statements = namedSpeaker || dated
                        ? RagExtractiveAnswerer.attributedStatements(candidate.content(), dated, dateLookup)
                        : RagExtractiveAnswerer.answerStatements(candidate.content(), needsSettledEvidence);
                if (!namedSpeaker && !dated && !needsSettledEvidence && statements.size() > 1) {
                    statements = List.of(String.join(" ", statements));
                }
                boolean gradedMatch = statements.stream().filter(valueEvidence).anyMatch(text ->
                        hasGradedCoverage(text, candidate.id(), language, questionTerms, gradedThreshold,
                                openingLocation, seatingCapacity, messageTermMap, poolById, shortFuzzy));
                if (gradedMatch) {
                    eligible.add(scored);
                }
            }
            if (!eligible.isEmpty()) {
                return eligible;
            }
        }

        // Adjacent QA / reply window recovery: e.g. "Họp dự án Alpha thế nào?" followed by "Thứ 5 lúc 3h".
        List<RagMessage> chronological = new ArrayList<>(poolById.values());
        chronological.sort(Comparator.comparingLong(RagMessage::seq));
        Set<UUID> addedIds = new HashSet<>();
        for (int i = 0; i < chronological.size(); i++) {
            check(deadline);
            RagMessage anchor = chronological.get(i);
            String anchorContent = anchor.content() == null ? "" : anchor.content();
            for (int j = i + 1; j < chronological.size(); j++) {
                RagMessage followUp = chronological.get(j);
                long seqGap = followUp.seq() - anchor.seq();
                boolean directReply = anchor.id().equals(followUp.replyToId());
                if (!directReply && seqGap > 2) {
                    break;
                }
                if (!isConversationalPair(anchor, followUp, directReply)) {
                    continue;
                }
                String followUpContent = followUp.content() == null ? "" : followUp.content().strip();
                if (followUpContent.isEmpty() || followUpContent.endsWith("?")
                        || RagExtractiveAnswerer.answerStatements(followUpContent, needsSettledEvidence).isEmpty()) {
                    continue;
                }
                boolean questionOrReplyAnchor = anchorContent.contains("?") || directReply;
                if (!questionOrReplyAnchor && valueEvidence.test(anchorContent)) {
                    continue;
                }
                String combined = anchorContent + " " + followUpContent;
                if (!valueEvidence.test(combined)) {
                    continue;
                }
                boolean windowMatched = hasCoverage(combined, language, questionTerms, requiredCoverage,
                        openingLocation, seatingCapacity, shortFuzzy)
                        || (!closedFactoidLookup && questionTerms.size() >= 4
                        && hasGradedPairCoverage(combined, anchor.id(), followUp.id(),
                        language, questionTerms, gradedThreshold, openingLocation, seatingCapacity,
                        messageTermMap, poolById, shortFuzzy));
                if (windowMatched) {
                    double baseScore = Math.max(config.getNotFoundThreshold() + 0.05,
                            Math.max(fusedScore(fusedById, anchor), fusedScore(fusedById, followUp)));
                    if (addedIds.add(followUp.id())) {
                        ScoredMessage followUpScored = fusedById.getOrDefault(
                                followUp.id(), new ScoredMessage(followUp, baseScore));
                        eligible.add(followUpScored);
                        if (!fusedById.containsKey(followUp.id())) {
                            fused.add(followUpScored);
                            fusedById.put(followUp.id(), followUpScored);
                        }
                    }
                    if (addedIds.add(anchor.id())) {
                        ScoredMessage anchorScored = fusedById.getOrDefault(
                                anchor.id(), new ScoredMessage(anchor, baseScore * 0.95));
                        if (!fusedById.containsKey(anchor.id())) {
                            fused.add(anchorScored);
                            fusedById.put(anchor.id(), anchorScored);
                        }
                    }
                }
            }
        }
        return eligible;
    }

    private static double fusedScore(Map<UUID, ScoredMessage> fusedById, RagMessage message) {
        ScoredMessage scored = fusedById.get(message.id());
        return scored == null ? 0.0 : scored.score();
    }

    private static boolean isConversationalPair(RagMessage anchor, RagMessage followUp, boolean directReply) {
        if (directReply) {
            return true;
        }
        String anchorText = anchor.content() == null ? "" : anchor.content();
        if (anchorText.contains("?")) {
            return true;
        }
        return !Objects.equals(anchor.senderId(), followUp.senderId());
    }

    private static boolean hasGradedCoverage(
            String text, UUID primaryMessageId, SummaryLanguage language, List<String> questionTerms,
            double threshold, boolean openingLocation, boolean seatingCapacity,
            Map<UUID, Set<String>> messageTermMap, Map<UUID, RagMessage> poolById, boolean shortFuzzy) {
        return hasGradedPairCoverage(text, primaryMessageId, null, language, questionTerms, threshold,
                openingLocation, seatingCapacity, messageTermMap, poolById, shortFuzzy);
    }

    private static boolean hasGradedPairCoverage(
            String text, UUID messageA, UUID messageB, SummaryLanguage language, List<String> questionTerms,
            double threshold, boolean openingLocation, boolean seatingCapacity,
            Map<UUID, Set<String>> messageTermMap, Map<UUID, RagMessage> poolById, boolean shortFuzzy) {
        Set<String> messageTerms = new HashSet<>(RagQuestionTerms.contentTerms(text, language));
        int matched = 0;
        int unmatchedElsewhere = 0;
        int unmatchedAbsent = 0;
        for (String term : questionTerms) {
            if (containsMatchingTerm(messageTerms, term, shortFuzzy)
                    || openingLocation && term.equals("open") && messageTerms.contains("opens")
                    || seatingCapacity && term.equals("seat") && messageTerms.contains("seats")) {
                matched++;
            } else {
                boolean presentInOtherMessage = false;
                for (Map.Entry<UUID, Set<String>> entry : messageTermMap.entrySet()) {
                    UUID otherId = entry.getKey();
                    if (otherId.equals(messageA) || otherId.equals(messageB)) {
                        continue;
                    }
                    if (containsMatchingTerm(entry.getValue(), term, shortFuzzy)) {
                        presentInOtherMessage = true;
                        break;
                    }
                }
                if (presentInOtherMessage) {
                    unmatchedElsewhere++;
                } else {
                    unmatchedAbsent++;
                }
            }
        }
        return matched >= Math.min(2, questionTerms.size())
                && (double) matched / questionTerms.size() + 1.0e-7 >= threshold
                && unmatchedElsewhere == 0
                && unmatchedAbsent <= 1;
    }

    private static boolean hasCoverage(
            String text, SummaryLanguage language, List<String> questionTerms, double requiredCoverage,
            boolean openingLocation, boolean seatingCapacity, boolean shortFuzzy) {
        Set<String> messageTerms = new HashSet<>(RagQuestionTerms.contentTerms(text, language));
        int matched = 0;
        for (String term : questionTerms) {
            if (containsMatchingTerm(messageTerms, term, shortFuzzy)
                    || openingLocation && term.equals("open") && messageTerms.contains("opens")
                    || seatingCapacity && term.equals("seat") && messageTerms.contains("seats")) {
                matched++;
            }
        }
        return (double) matched / questionTerms.size() + 0.0000001 >= requiredCoverage;
    }

    private static double vectorCosine(
            RagMessage candidate, RagEmbeddingService.RetrievalEmbeddings embedded) {
        if (embedded == null || embedded.questionVector() == null || embedded.vectors() == null) {
            return 0.0;
        }
        float[] vector = embedded.vectors().get(candidate.id());
        return vector == null ? 0.0 : VectorCodec.cosine(embedded.questionVector(), vector);
    }

    private static boolean containsMatchingTerm(
            Set<String> messageTerms, String questionTerm, boolean shortFuzzy) {
        if (messageTerms.contains(questionTerm)) {
            return true;
        }
        if (questionTerm.length() < 5) {
            if (!shortFuzzy || questionTerm.length() < 3) {
                return false;
            }
            for (String messageTerm : messageTerms) {
                if (messageTerm.length() >= 3 && messageTerm.length() <= 5
                        && (isAdjacentTransposition(questionTerm, messageTerm)
                            || isCollapsedRepeatedChar(questionTerm, messageTerm))) {
                    return true;
                }
            }
            return false;
        }
        for (String messageTerm : messageTerms) {
            if (messageTerm.length() < 5) {
                continue;
            }
            if (Math.abs(messageTerm.length() - questionTerm.length()) <= 3
                    && (messageTerm.startsWith(questionTerm) || questionTerm.startsWith(messageTerm))) {
                return true;
            }
            int maximumDistance = questionTerm.length() >= 8 ? 2 : 1;
            if (Math.abs(messageTerm.length() - questionTerm.length()) <= maximumDistance
                    && editDistanceAtMost(questionTerm, messageTerm, maximumDistance)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAdjacentTransposition(String first, String second) {
        if (first.length() != second.length() || first.length() < 3) {
            return false;
        }
        int diffs = 0;
        int firstDiff = -1;
        int secondDiff = -1;
        for (int i = 0; i < first.length(); i++) {
            if (first.charAt(i) != second.charAt(i)) {
                diffs++;
                if (diffs == 1) {
                    firstDiff = i;
                } else if (diffs == 2) {
                    secondDiff = i;
                } else {
                    return false;
                }
            }
        }
        return diffs == 2
                && secondDiff == firstDiff + 1
                && first.charAt(firstDiff) == second.charAt(secondDiff)
                && first.charAt(secondDiff) == second.charAt(firstDiff);
    }

    private static boolean isCollapsedRepeatedChar(String first, String second) {
        String longer = first.length() >= second.length() ? first : second;
        String shorter = first.length() >= second.length() ? second : first;
        if (longer.length() - shorter.length() != 1 || shorter.length() < 3) {
            return false;
        }
        int i = 0;
        int j = 0;
        boolean skippedDuplicate = false;
        while (i < longer.length() && j < shorter.length()) {
            if (longer.charAt(i) == shorter.charAt(j)) {
                i++;
                j++;
            } else if (!skippedDuplicate && i > 0 && longer.charAt(i) == longer.charAt(i - 1)) {
                skippedDuplicate = true;
                i++;
            } else {
                return false;
            }
        }
        return j == shorter.length()
                && (i == longer.length()
                    || (!skippedDuplicate && i == longer.length() - 1 && longer.charAt(i) == longer.charAt(i - 1)));
    }

    private static boolean editDistanceAtMost(String first, String second, int maximumDistance) {
        int[] previous = new int[second.length() + 1];
        int[] current = new int[second.length() + 1];
        for (int column = 0; column <= second.length(); column++) {
            previous[column] = column;
        }
        for (int row = 1; row <= first.length(); row++) {
            current[0] = row;
            int rowMinimum = current[0];
            for (int column = 1; column <= second.length(); column++) {
                int substitution = previous[column - 1]
                        + (first.charAt(row - 1) == second.charAt(column - 1) ? 0 : 1);
                current[column] = Math.min(substitution,
                        Math.min(previous[column] + 1, current[column - 1] + 1));
                rowMinimum = Math.min(rowMinimum, current[column]);
            }
            if (rowMinimum > maximumDistance) {
                return false;
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[second.length()] <= maximumDistance;
    }

    /**
     * True when the conversation holds content from before {@code admittedFrom}. Answers cached
     * for the conversation may draw on that content, so such a member must not be served them.
     */
    public boolean hasContentBeforeAdmission(UUID conversationId, java.time.Instant admittedFrom) {
        return index.hasMessagesBefore(conversationId, admittedFrom);
    }
    private static SummaryCandidate toSummaryCandidate(ScoredMessage scored, SummaryLanguage language) {
        RagMessage message = scored.message();
        SummaryMessage summaryMessage = new SummaryMessage(
                message.id().toString(),
                message.seq(),
                message.senderId() == null ? null : message.senderId().toString(),
                message.senderName(),
                message.content(),
                message.createdAt(),
                message.editedAt(),
                SummarySignals.none());
        List<String> terms = RagQuestionTerms.contentTerms(message.content(), language);
        return new SummaryCandidate(summaryMessage, terms, terms, scored.score());
    }
}
