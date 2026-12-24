package com.nexachat.rag.service;

import com.nexachat.summary.repository.SummaryConsentRepository;
import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.Redactor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.exception.AskDeadlineExceededException;
import com.nexachat.rag.exception.EmbeddingProviderException;
import com.nexachat.rag.model.RagBackfillState;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.support.AskDeadline;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagHashes;
import com.nexachat.rag.support.RagMessageIndex;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
/**
 * Computes and stores embeddings. Retrieval always degrades to the offline
 * lexical provider when the caller has not consented to external AI processing,
 * when requester consent is revoked before an external call, or when an external
 * call fails, so the ask endpoint never leaks data or becomes unavailable
 * because an embedding vendor is down.
 */
@Service
@Profile("!test")
public class RagEmbeddingService {

    private static final Duration BACKFILL_WATERMARK_OVERLAP = Duration.ofSeconds(60);

    private final RagEmbeddingProviders providers;
    private final RagMessageIndex index;
    private final VectorCache cache;
    private final RagProperties properties;
    private final RagStats stats;
    private final Redactor redactor;
    private final CircuitBreaker circuitBreaker;
    private final SummaryConsentRepository consentRepository;
    private final Clock clock;

    public RagEmbeddingService(
            RagEmbeddingProviders providers,
            RagMessageIndex index,
            VectorCache cache,
            RagProperties properties,
            RagStats stats,
            Redactor redactor) {
        this(providers, index, cache, properties, stats, redactor,
                new CircuitBreaker(Clock.systemUTC()), null, Clock.systemUTC());
    }

    public RagEmbeddingService(
            RagEmbeddingProviders providers,
            RagMessageIndex index,
            VectorCache cache,
            RagProperties properties,
            RagStats stats,
            Redactor redactor,
            @Qualifier("ragEmbeddingCircuitBreaker") CircuitBreaker circuitBreaker) {
        this(providers, index, cache, properties, stats, redactor, circuitBreaker, null, Clock.systemUTC());
    }

    @Autowired
    public RagEmbeddingService(
            RagEmbeddingProviders providers,
            RagMessageIndex index,
            VectorCache cache,
            RagProperties properties,
            RagStats stats,
            Redactor redactor,
            @Qualifier("ragEmbeddingCircuitBreaker") CircuitBreaker circuitBreaker,
            @Autowired(required = false) SummaryConsentRepository consentRepository) {
        this(providers, index, cache, properties, stats, redactor, circuitBreaker, consentRepository,
                Clock.systemUTC());
    }

    public RagEmbeddingService(
            RagEmbeddingProviders providers,
            RagMessageIndex index,
            VectorCache cache,
            RagProperties properties,
            RagStats stats,
            Redactor redactor,
            CircuitBreaker circuitBreaker,
            SummaryConsentRepository consentRepository,
            Clock clock) {
        this.providers = providers;
        this.index = index;
        this.cache = cache;
        this.properties = properties;
        this.stats = stats;
        this.redactor = redactor;
        this.circuitBreaker = circuitBreaker;
        this.consentRepository = consentRepository;
        this.clock = clock == null ? Clock.systemUTC() : clock;
    }

    /**
     * Resolves the embedding model id that {@link #embedQuestion} would use at
     * this consent level without calling the provider, so exact-cache lookups
     * can skip embedding entirely on a hit.
     */
    public String modelForConsent(boolean consented) {
        return runtimeProvider(consented).id();
    }

    public EmbeddingOutcome embedQuestion(String question, boolean consented) {
        return embedQuestion(null, question, consented);
    }

    public EmbeddingOutcome embedQuestion(UUID userId, String question, boolean consented) {
        return embedQuestion(userId, question, consented, null);
    }

    public EmbeddingOutcome embedQuestion(UUID userId, String question, boolean consented, AskDeadline deadline) {
        check(deadline);
        EmbeddingProvider provider = runtimeProvider(consented);
        try {
            float[] vector = embed(userId, provider, inputFor(question, provider), deadline);
            return new EmbeddingOutcome(vector, provider.id());
        } catch (EmbeddingProviderException exception) {
            check(deadline);
            float[] vector = embed(null, providers.local(), question == null ? "" : question, deadline);
            return new EmbeddingOutcome(vector, providers.local().id());
        }
    }

    public VectorOutcome ensureVectors(List<RagMessage> messages, int limit, boolean consented) {
        return ensureVectors(null, messages, limit, consented);
    }

    public VectorOutcome ensureVectors(UUID userId, List<RagMessage> messages, int limit, boolean consented) {
        EmbeddingProvider provider = runtimeProvider(consented);
        try {
            return ensureVectorsWith(userId, provider, messages, limit);
        } catch (EmbeddingProviderException exception) {
            return ensureVectorsWith(null, providers.local(), messages, limit);
        }
    }

    /**
     * Embeds the question and the candidate messages with one provider so the
     * question vector and the message vectors always share the same model.
     */
    public RetrievalEmbeddings embedForRetrieval(
            String question, List<RagMessage> candidates, int limit, boolean consented) {
        return embedForRetrieval(null, question, candidates, limit, consented);
    }

    public RetrievalEmbeddings embedForRetrieval(
            UUID userId, String question, List<RagMessage> candidates, int limit, boolean consented) {
        return embedForRetrieval(userId, question, candidates, limit, consented, null);
    }

    public RetrievalEmbeddings embedForRetrieval(
            UUID userId, String question, List<RagMessage> candidates, int limit, boolean consented,
            AskDeadline deadline) {
        check(deadline);
        EmbeddingProvider provider = runtimeProvider(consented);
        try {
            float[] questionVector = embed(userId, provider, inputFor(question, provider), deadline);
            int vectorBudget = provider == providers.external()
                    ? Math.min(limit, Math.max(0, properties.getIndex().getExternalLazyLimit()))
                    : limit;
            check(deadline);
            VectorOutcome vectors = ensureVectorsWith(userId, provider, candidates, vectorBudget, deadline);
            return new RetrievalEmbeddings(questionVector, vectors.vectors(), provider.id());
        } catch (EmbeddingProviderException exception) {
            check(deadline);
            float[] questionVector = embed(null, providers.local(), question == null ? "" : question, deadline);
            VectorOutcome vectors = ensureVectorsWith(null, providers.local(), candidates, limit, deadline);
            return new RetrievalEmbeddings(questionVector, vectors.vectors(), providers.local().id());
        }
    }

    /**
     * Background backfill: returns the number of messages indexed this run.
     * Always indexes with the local provider so scheduled work never sends
     * message text to an external provider.
     *
     * <p>Each tick resumes a persisted pass instead of re-running the
     * newest-first full-table anti-join from scratch: a completed sweep is
     * followed by cheap bounded incremental scans for newly created messages
     * and edited messages, and a full sweep wraps around only at the
     * configured interval. A batch's cursor is persisted only after its
     * vectors were stored, so a provider/database failure mid-batch resumes
     * from the same place on the next tick.</p>
     */
    public int backfill() {
        if (!properties.isEnabled() || !properties.getIndex().isBackfillEnabled()) {
            return 0;
        }
        EmbeddingProvider provider = backfillProvider();
        String model = provider.id();
        int budget = Math.max(1, properties.getIndex().getBackfillRatePerMinute());
        int batchSize = Math.max(1, Math.min(properties.getEmbedding().getBatchSize(), budget));
        int indexed = 0;
        int iterations = 0;
        int maxIterations = Math.max(4, budget * 2);
        RagBackfillState state = index.loadBackfillState(model);
        if (state == null) {
            state = RagBackfillState.empty();
        }
        EnumSet<RagBackfillState.Pass> completedThisTick =
                EnumSet.noneOf(RagBackfillState.Pass.class);
        while (indexed < budget && iterations < maxIterations) {
            iterations++;
            Instant now = clock.instant();
            if (state.activePass() == null) {
                RagBackfillState started = startNextPass(state, now, completedThisTick);
                if (started == null) {
                    break;
                }
                state = started;
                index.saveBackfillState(model, state);
            }
            RagBackfillState.Pass pass = state.activePass();
            int limit = Math.min(batchSize, budget - indexed);
            List<RagMessage> batch = fetchBackfillBatch(model, state, limit);
            if (batch == null || batch.isEmpty()) {
                state = state.complete(now);
                completedThisTick.add(pass);
                index.saveBackfillState(model, state);
                continue;
            }
            RagMessage last = batch.getLast();
            Instant lastCursorAt = pass == RagBackfillState.Pass.EDITS
                    ? last.editedAt() : last.createdAt();
            if (lastCursorAt == null) {
                break;
            }
            if (lastCursorAt.equals(state.activeCursorAt())
                    && Objects.equals(last.id(), state.activeCursorId())) {
                break;
            }
            try {
                VectorOutcome outcome = ensureVectorsWith(null, provider, batch, batch.size(), true);
                indexed += outcome.vectors().size();
            } catch (EmbeddingProviderException exception) {
                break;
            }
            boolean passFinished = batch.size() < limit;
            state = state.withCursor(lastCursorAt, last.id());
            if (passFinished) {
                state = state.complete(clock.instant());
                completedThisTick.add(pass);
            }
            index.saveBackfillState(model, state);
        }
        return indexed;
    }

    private RagBackfillState startNextPass(
            RagBackfillState state, Instant now, EnumSet<RagBackfillState.Pass> completedThisTick) {
        long sweepIntervalMs = Math.max(0L, properties.getIndex().getBackfillSweepIntervalMs());
        boolean sweepDue = state.lastSweepCompletedAt() == null
                || state.highWaterAt() == null
                || !now.isBefore(state.lastSweepCompletedAt().plusMillis(sweepIntervalMs));
        if (sweepDue && !completedThisTick.contains(RagBackfillState.Pass.SWEEP)) {
            return state.start(RagBackfillState.Pass.SWEEP, now, null);
        }
        if (state.highWaterAt() != null
                && !completedThisTick.contains(RagBackfillState.Pass.INCREMENTAL)) {
            return state.start(RagBackfillState.Pass.INCREMENTAL, now,
                    overlapFloor(state.highWaterAt()));
        }
        if (state.editHighWaterAt() != null
                && !completedThisTick.contains(RagBackfillState.Pass.EDITS)) {
            return state.start(RagBackfillState.Pass.EDITS, now,
                    overlapFloor(state.editHighWaterAt()));
        }
        return null;
    }

    private List<RagMessage> fetchBackfillBatch(String model, RagBackfillState state, int limit) {
        return switch (state.activePass()) {
            case SWEEP -> state.activeCursorAt() == null || state.activeCursorId() == null
                    ? index.findUnindexed(model, limit)
                    : index.findUnindexedNext(
                            model, state.activeCursorAt(), state.activeCursorId(), limit);
            case INCREMENTAL -> index.findUnindexedSince(
                    model, state.activeFloorAt(), state.activeCursorAt(), state.activeCursorId(), limit);
            case EDITS -> index.findUnindexedEditedSince(
                    model, state.activeFloorAt(), state.activeCursorAt(), state.activeCursorId(), limit);
        };
    }

    private static Instant overlapFloor(Instant watermark) {
        Instant floor = watermark.minus(BACKFILL_WATERMARK_OVERLAP);
        return floor.isBefore(Instant.EPOCH) ? Instant.EPOCH : floor;
    }

    /**
     * Background backfill always uses the local provider: it has no requesting
     * user whose account consent could gate an external embedding call, so it
     * never transmits message text to an external provider.
     */
    public EmbeddingProvider backfillProvider() {
        return providers.local();
    }

    private VectorOutcome ensureVectorsWith(
            UUID userId, EmbeddingProvider provider, List<RagMessage> messages, int limit) {
        return ensureVectorsWith(userId, provider, messages, limit, provider == providers.primary(), null);
    }

    private VectorOutcome ensureVectorsWith(
            UUID userId, EmbeddingProvider provider, List<RagMessage> messages, int limit, AskDeadline deadline) {
        return ensureVectorsWith(userId, provider, messages, limit, provider == providers.primary(), deadline);
    }

    private VectorOutcome ensureVectorsWith(
            UUID userId, EmbeddingProvider provider, List<RagMessage> messages, int limit, boolean persist) {
        return ensureVectorsWith(userId, provider, messages, limit, persist, null);
    }

    private VectorOutcome ensureVectorsWith(
            UUID userId, EmbeddingProvider provider, List<RagMessage> messages, int limit, boolean persist,
            AskDeadline deadline) {
        if (messages == null || messages.isEmpty()) {
            return new VectorOutcome(Map.of(), provider.id());
        }
        String model = provider.id();
        Map<UUID, RagMessage> unique = new LinkedHashMap<>();
        for (RagMessage message : messages) {
            if (message != null && message.id() != null) {
                unique.putIfAbsent(message.id(), message);
            }
        }
        if (unique.isEmpty()) {
            return new VectorOutcome(Map.of(), provider.id());
        }
        // Re-check shared-source eligibility before building the embedding batch.
        java.util.Set<UUID> excluded = index.excludedEmbeddingMessageIds(unique.keySet());
        if (!excluded.isEmpty()) {
            unique.keySet().removeAll(excluded);
            if (unique.isEmpty()) {
                return new VectorOutcome(Map.of(), provider.id());
            }
        }
        List<UUID> ids = List.copyOf(unique.keySet());
        Map<UUID, String> storedHashes = index.loadContentHashes(model, ids);
        Map<UUID, float[]> result = new HashMap<>();
        List<RagMessage> missing = new ArrayList<>();
        List<UUID> coldStoredIds = new ArrayList<>();
        for (RagMessage message : unique.values()) {
            String inputHash = RagHashes.embeddingInputHash(inputFor(message.content(), provider));
            if (inputHash.equals(storedHashes.get(message.id()))) {
                float[] cached = cache.get(model, message.id());
                if (cached != null) {
                    result.put(message.id(), cached);
                    continue;
                }
                coldStoredIds.add(message.id());
            }
            missing.add(message);
        }
        // Persisted hashes still gate every cache hit. Load large vector payloads only
        // for matching rows absent from the in-memory cache; never fetch stale rows.
        if (!coldStoredIds.isEmpty()) {
            Map<UUID, float[]> storedVectors = index.loadVectors(model, coldStoredIds);
            for (UUID id : coldStoredIds) {
                float[] loaded = storedVectors.get(id);
                if (loaded != null && loaded.length == provider.dimension()) {
                    cache.put(model, id, loaded);
                    result.put(id, loaded);
                }
            }
            // Preserve the original candidate order for the lazy embedding budget.
            missing.removeIf(message -> result.containsKey(message.id()));
        }

        int budget = Math.max(0, limit);
        List<RagMessage> batch = missing.size() > budget
                ? List.copyOf(missing.subList(missing.size() - budget, missing.size()))
                : missing;
        if (!batch.isEmpty()) {
            check(deadline);
            List<String> inputs = batch.stream()
                    .map(message -> inputFor(message.content(), provider))
                    .toList();
            List<float[]> vectors = embedAll(userId, provider, inputs, deadline);
            check(deadline);
            // Re-check exclusions after the HTTP embedding call so concurrent opt-outs,
            // deletes, or E2EE upgrades never populate in-memory or database caches.
            List<UUID> batchIds = batch.stream().map(RagMessage::id).toList();
            java.util.Set<UUID> newlyExcluded = index.excludedEmbeddingMessageIds(batchIds);
            List<RagMessage> persistable = newlyExcluded == null || newlyExcluded.isEmpty()
                    ? batch
                    : new ArrayList<>(batch.size());
            Map<UUID, float[]> savedVectors = new HashMap<>();
            Map<UUID, String> savedHashes = new HashMap<>();
            for (int position = 0; position < batch.size(); position++) {
                RagMessage message = batch.get(position);
                if (newlyExcluded != null && newlyExcluded.contains(message.id())) {
                    continue;
                }
                if (persistable != batch) {
                    persistable.add(message);
                }
                float[] vector = vectors.get(position);
                String hash = RagHashes.embeddingInputHash(inputs.get(position));
                savedVectors.put(message.id(), vector);
                savedHashes.put(message.id(), hash);
                cache.put(model, message.id(), vector);
                result.put(message.id(), vector);
            }
            if (persist && !persistable.isEmpty()) {
                index.saveVectors(model, provider.dimension(), persistable, savedVectors, savedHashes);
                stats.recordIndexedMessages(persistable.size());
            }
        }
        return new VectorOutcome(result, model);
    }

    private EmbeddingProvider runtimeProvider(boolean consented) {
        return consented && providers.externalUsable() ? providers.external() : providers.local();
    }

    private String inputFor(String text, EmbeddingProvider provider) {
        if (provider == providers.local()) {
            return text == null ? "" : text;
        }
        return redactor.redact(text);
    }

    private void requireConsentIfExternal(EmbeddingProvider provider, UUID userId) {
        // Re-read consent right before an external HTTP call so a mid-request revocation
        // aborts before text leaves the boundary and falls back to lexical without
        // penalizing the external provider circuit breaker.
        if (provider != providers.local()
                && userId != null
                && consentRepository != null
                && !consentRepository.isConsented(userId)) {
            throw new EmbeddingConsentRevokedException();
        }
    }

    private float[] embed(UUID userId, EmbeddingProvider provider, String input, AskDeadline deadline) {
        return executeEmbeddingCall(userId, provider, 1, "embedding request failed",
                () -> provider.embed(input, networkBudget(deadline)), deadline);
    }

    private List<float[]> embedAll(
            UUID userId, EmbeddingProvider provider, List<String> inputs, AskDeadline deadline) {
        return executeEmbeddingCall(userId, provider, inputs.size(), "embedding batch failed",
                () -> provider.embedAll(inputs, networkBudget(deadline)), deadline);
    }

    private static long networkBudget(AskDeadline deadline) {
        return deadline == null ? Long.MAX_VALUE : deadline.networkBudgetMs();
    }

    private static void check(AskDeadline deadline) {
        if (deadline != null) {
            deadline.check();
        }
    }

    private <T> T executeEmbeddingCall(
            UUID userId,
            EmbeddingProvider provider,
            int inputCount,
            String failureMessage,
            Supplier<T> call,
            AskDeadline deadline) {
        requireConsentIfExternal(provider, userId);
        check(deadline);
        if (provider != providers.local() && !circuitBreaker.allowRequest()) {
            throw new EmbeddingProviderException("embedding circuit breaker is open");
        }
        try {
            T result = call.get();
            check(deadline);
            if (provider != providers.local()) {
                stats.recordEmbeddingCall(inputCount);
                circuitBreaker.recordSuccess();
            }
            return result;
        } catch (RuntimeException exception) {
            if (exception instanceof AskDeadlineExceededException deadlineExceeded) {
                throw deadlineExceeded;
            }
            if (provider != providers.local()) {
                stats.recordEmbeddingFailure();
                circuitBreaker.recordFailure();
            }
            if (exception instanceof EmbeddingProviderException providerException) {
                throw providerException;
            }
            throw new EmbeddingProviderException(failureMessage, exception);
        }
    }

    private static final class EmbeddingConsentRevokedException extends EmbeddingProviderException {
        private EmbeddingConsentRevokedException() {
            super("AI consent revoked");
        }
    }

    public record EmbeddingOutcome(float[] vector, String model) {
    }

    public record VectorOutcome(Map<UUID, float[]> vectors, String model) {
    }

    public record RetrievalEmbeddings(float[] questionVector, Map<UUID, float[]> vectors, String model) {
    }
}
