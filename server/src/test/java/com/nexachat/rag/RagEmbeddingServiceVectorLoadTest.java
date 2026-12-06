package com.nexachat.rag;

import com.nexachat.summary.llm.Redactor;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RagEmbeddingServiceVectorLoadTest {

    private final TrackingIndex index = new TrackingIndex();
    private final VectorCache cache = new VectorCache(32);
    private final RagProperties properties = new RagProperties();
    private final RagEmbeddingProviders providers = new RagEmbeddingProviders(properties);
    private final RagEmbeddingService embeddings = new RagEmbeddingService(
            providers, index, cache, properties, new RagStats(), new Redactor());
    private final UUID conversationId = UUID.randomUUID();
    private final UUID senderId = UUID.randomUUID();

    @Test
    void warmVectorsSkipPersistedVectorQuery() {
        RagMessage first = message(1, "Migration begins on Monday.");
        RagMessage second = message(2, "Final review is on Friday.");
        List<RagMessage> messages = List.of(first, second);
        RagEmbeddingService.VectorOutcome initial = embeddings.ensureVectors(messages, 10, false);
        index.clearReads();

        RagEmbeddingService.VectorOutcome repeated = embeddings.ensureVectors(messages, 0, false);

        assertThat(repeated.model()).isEqualTo(initial.model());
        assertThat(repeated.vectors()).containsOnlyKeys(first.id(), second.id());
        assertThat(repeated.vectors().get(first.id())).containsExactly(initial.vectors().get(first.id()));
        assertThat(repeated.vectors().get(second.id())).containsExactly(initial.vectors().get(second.id()));
        assertThat(index.hashReads).containsExactly(List.of(first.id(), second.id()));
        assertThat(index.vectorReads).as("warm vectors must not read persisted vectors").isEmpty();
    }

    @Test
    void mixedCacheLoadsOnlyMatchingColdVectors() {
        RagMessage hot = message(1, "The meeting starts at nine.");
        RagMessage cold = message(2, "Review the deployment checklist.");
        RagMessage stale = message(3, "The release is on Monday.");
        RagMessage excluded = message(5, "This author later opted out.");
        RagEmbeddingService.VectorOutcome initial =
                embeddings.ensureVectors(List.of(hot, cold, stale, excluded), 10, false);

        cache.clear();
        cache.put(initial.model(), hot.id(), initial.vectors().get(hot.id()));
        cache.put(initial.model(), stale.id(), initial.vectors().get(stale.id()));
        cache.put(initial.model(), excluded.id(), initial.vectors().get(excluded.id()));
        index.optOutMessage(excluded.id());
        RagMessage edited = RagTestSupport.message(conversationId, stale.id(), 3, senderId,
                "User", "Production rollback is scheduled.");
        RagMessage fresh = message(4, "New item: update the runbook.");
        index.clearReads();

        RagEmbeddingService.VectorOutcome mixed =
                embeddings.ensureVectors(List.of(hot, cold, edited, fresh, excluded), 2, false);

        assertThat(mixed.vectors()).containsOnlyKeys(hot.id(), cold.id(), edited.id(), fresh.id());
        assertThat(mixed.vectors().get(hot.id())).containsExactly(initial.vectors().get(hot.id()));
        assertThat(mixed.vectors().get(cold.id())).containsExactly(initial.vectors().get(cold.id()));
        assertThat(mixed.vectors().get(edited.id())).containsExactly(providers.local().embed(edited.content()));
        assertThat(mixed.vectors().get(fresh.id())).containsExactly(providers.local().embed(fresh.content()));
        assertThat(index.hashReads).containsExactly(List.of(hot.id(), cold.id(), edited.id(), fresh.id()));
        assertThat(index.vectorReads).as("only hash-matching cold vectors should be loaded")
                .containsExactly(List.of(cold.id()));
    }

    private RagMessage message(long seq, String content) {
        RagMessage message = RagTestSupport.message(
                conversationId, UUID.randomUUID(), seq, senderId, "User", content);
        index.add(message);
        return message;
    }

    private static final class TrackingIndex extends InMemoryRagMessageIndex {
        private final List<List<UUID>> hashReads = new ArrayList<>();
        private final List<List<UUID>> vectorReads = new ArrayList<>();

        @Override
        public Map<UUID, String> loadContentHashes(String model, Collection<UUID> ids) {
            hashReads.add(List.copyOf(ids));
            return super.loadContentHashes(model, ids);
        }

        @Override
        public Map<UUID, float[]> loadVectors(String model, Collection<UUID> ids) {
            vectorReads.add(List.copyOf(ids));
            return super.loadVectors(model, ids);
        }

        private void clearReads() {
            hashReads.clear();
            vectorReads.clear();
        }
    }
}
