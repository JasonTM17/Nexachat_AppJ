package com.nexachat.rag;

import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.RagBackfillState;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.service.EmbeddingProvider;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.support.LocalLexicalEmbedding;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagMessageIndex;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
/** Regressions for the resumable RAG embedding backfill checkpoint (audit M3). */
class RagBackfillCheckpointTest {

    private static final String MODEL = LocalLexicalEmbedding.ID;
    private static final Instant BASE = Instant.parse("2026-12-22T10:00:00Z");

    @Test
    void steadyStateEmptyScanDoesNotFullRescanFromNewest() {
        MutableClock clock = new MutableClock(BASE);
        RagProperties properties = properties(50, 10, 86_400_000L);
        CountingIndex index = new CountingIndex();
        for (int i = 0; i < 3; i++) {
            index.add(message(BASE.minus(Duration.ofHours(3)).plusSeconds(i), "Old message " + i));
        }
        RagEmbeddingService service = service(properties, index, clock);

        assertThat(service.backfill()).isEqualTo(3);
        assertThat(index.count("findUnindexed")).isEqualTo(1);
        assertThat(index.loadBackfillState(MODEL).lastSweepCompletedAt()).isEqualTo(BASE);
        index.resetCounts();

        clock.advance(Duration.ofMinutes(2));
        assertThat(service.backfill()).isZero();

        assertThat(index.count("findUnindexed")).as("no unbounded sweep in steady state").isZero();
        assertThat(index.count("findUnindexedNext")).isZero();
        assertThat(index.count("findUnindexedSince")).isEqualTo(1);
        assertThat(index.count("findUnindexedEditedSince")).isEqualTo(1);
        assertThat(index.lastCreatedFloor()).isEqualTo(BASE.minusSeconds(60));
        assertThat(index.lastEditedFloor()).isEqualTo(BASE.minusSeconds(60));
        RagBackfillState state = index.loadBackfillState(MODEL);
        assertThat(state.activePass()).isNull();
        assertThat(state.highWaterAt()).isEqualTo(BASE.plus(Duration.ofMinutes(2)));
        assertThat(state.editHighWaterAt()).isEqualTo(BASE.plus(Duration.ofMinutes(2)));
    }

    @Test
    void newRowsAfterCompletionArePickedUpAfterRestartWithoutFullSweep() {
        MutableClock clock = new MutableClock(BASE);
        RagProperties properties = properties(50, 10, 86_400_000L);
        CountingIndex index = new CountingIndex();
        RagMessage oldMessage = message(BASE.minus(Duration.ofHours(2)), "Old indexed message");
        index.add(oldMessage);
        UUID oldId = oldMessage.id();
        RagEmbeddingService firstProcess = service(properties, index, clock);
        assertThat(firstProcess.backfill()).isEqualTo(1);
        assertThat(index.loadVectors(MODEL, List.of(oldId))).containsKey(oldId);
        index.resetCounts();

        clock.advance(Duration.ofMinutes(2));
        RagMessage fresh = message(BASE.plus(Duration.ofMinutes(1)).minusSeconds(30), "New message");
        index.add(fresh);

        // A new service instance represents a process restart; only the persisted
        // checkpoint is carried over.
        RagEmbeddingService restartedProcess = service(properties, index, clock);
        assertThat(restartedProcess.backfill()).isEqualTo(1);

        assertThat(index.loadVectors(MODEL, List.of(fresh.id()))).containsKey(fresh.id());
        assertThat(index.loadVectors(MODEL, List.of(oldId))).containsKey(oldId);
        assertThat(index.count("findUnindexed")).isZero();
        assertThat(index.count("findUnindexedSince")).isEqualTo(1);
    }

    @Test
    void editedOlderMessageIsRePickedByTheEditCatchUpPass() {
        MutableClock clock = new MutableClock(BASE);
        RagProperties properties = properties(50, 10, 86_400_000L);
        CountingIndex index = new CountingIndex();
        RagMessage original = message(BASE.minus(Duration.ofHours(3)), "Original content");
        index.add(original);
        UUID messageId = original.id();
        RagEmbeddingService service = service(properties, index, clock);

        assertThat(service.backfill()).isEqualTo(1);
        assertThat(index.loadVectors(MODEL, List.of(messageId))).containsKey(messageId);
        index.resetCounts();

        Instant editedAt = BASE.plus(Duration.ofMinutes(1));
        index.editMessage(messageId, "Replacement content", editedAt);
        index.deleteEmbeddingsForMessage(messageId);
        assertThat(index.loadVectors(MODEL, List.of(messageId))).isEmpty();
        clock.advance(Duration.ofMinutes(2));

        assertThat(service.backfill()).isEqualTo(1);

        assertThat(index.loadVectors(MODEL, List.of(messageId))).containsKey(messageId);
        assertThat(index.count("findUnindexed")).isZero();
        assertThat(index.count("findUnindexedEditedSince")).isEqualTo(1);
        assertThat(index.lastEditedFloor()).isEqualTo(BASE.minusSeconds(60));
    }

    @Test
    void providerFailureMidBatchLeavesCursorInPlaceAndNextTickResumes() {
        MutableClock clock = new MutableClock(BASE);
        RagProperties properties = properties(10, 2, 86_400_000L);
        CountingIndex index = new CountingIndex();
        for (int i = 0; i < 5; i++) {
            index.add(message(BASE.minus(Duration.ofHours(2)).plusSeconds(i),
                    "Resumable message " + i));
        }
        FailingOnceProvider provider = new FailingOnceProvider(new LocalLexicalEmbedding());
        RagEmbeddingService service = service(properties, index, clock, provider);

        assertThat(service.backfill()).isEqualTo(2);
        assertThat(index.loadVectors(MODEL, allIds(index))).hasSize(2);
        RagBackfillState afterFailure = index.loadBackfillState(MODEL);
        assertThat(afterFailure.activePass()).isEqualTo(RagBackfillState.Pass.SWEEP);
        assertThat(afterFailure.activeCursorAt()).isNotNull();
        assertThat(afterFailure.activeCursorId()).isNotNull();

        assertThat(service.backfill()).isEqualTo(3);

        assertThat(index.loadVectors(MODEL, allIds(index))).hasSize(5);
        assertThat(index.loadBackfillState(MODEL).activePass()).isNull();
        assertThat(index.count("findUnindexed")).as("resume continues the same sweep").isEqualTo(1);
    }

    private static List<UUID> allIds(CountingIndex index) {
        return index.ids();
    }

    private static RagProperties properties(int rate, int batchSize, long sweepIntervalMs) {
        RagProperties properties = new RagProperties();
        properties.setEnabled(true);
        properties.getIndex().setBackfillEnabled(true);
        properties.getIndex().setBackfillRatePerMinute(rate);
        properties.getIndex().setBackfillSweepIntervalMs(sweepIntervalMs);
        properties.getEmbedding().setBatchSize(batchSize);
        return properties;
    }

    private static RagEmbeddingService service(
            RagProperties properties, RagMessageIndex index, Clock clock) {
        RagEmbeddingProviders providers = new RagEmbeddingProviders(properties);
        return new RagEmbeddingService(providers, index, new VectorCache(1024), properties,
                new RagStats(), new Redactor(), new CircuitBreaker(clock), null, clock);
    }

    private static RagEmbeddingService service(
            RagProperties properties, RagMessageIndex index, Clock clock, EmbeddingProvider backfillProvider) {
        RagEmbeddingProviders providers = new RagEmbeddingProviders(properties);
        return new RagEmbeddingService(providers, index, new VectorCache(1024), properties,
                new RagStats(), new Redactor(), new CircuitBreaker(clock), null, clock) {
            @Override
            public EmbeddingProvider backfillProvider() {
                return backfillProvider;
            }
        };
    }

    private static RagMessage message(Instant createdAt, String content) {
        return new RagMessage(UUID.randomUUID(), UUID.randomUUID(), 1L, UUID.randomUUID(),
                "Sender", content, createdAt, null, null);
    }

    private static final class CountingIndex extends InMemoryRagMessageIndex {

        private final Map<String, Integer> calls = new HashMap<>();
        private Instant lastCreatedFloor;
        private Instant lastEditedFloor;

        void resetCounts() {
            calls.clear();
            lastCreatedFloor = null;
            lastEditedFloor = null;
        }

        int count(String method) {
            return calls.getOrDefault(method, 0);
        }

        Instant lastCreatedFloor() {
            return lastCreatedFloor;
        }

        Instant lastEditedFloor() {
            return lastEditedFloor;
        }

        List<UUID> ids() {
            return snapshotMessages().stream().map(RagMessage::id).toList();
        }

        @Override
        public List<RagMessage> findUnindexed(String model, int limit) {
            calls.merge("findUnindexed", 1, Integer::sum);
            return super.findUnindexed(model, limit);
        }

        @Override
        public List<RagMessage> findUnindexedNext(
                String model, Instant cursorCreatedAt, UUID cursorId, int limit) {
            calls.merge("findUnindexedNext", 1, Integer::sum);
            return super.findUnindexedNext(model, cursorCreatedAt, cursorId, limit);
        }

        @Override
        public List<RagMessage> findUnindexedSince(
                String model, Instant floorCreatedAt, Instant cursorCreatedAt, UUID cursorId, int limit) {
            calls.merge("findUnindexedSince", 1, Integer::sum);
            lastCreatedFloor = floorCreatedAt;
            return super.findUnindexedSince(model, floorCreatedAt, cursorCreatedAt, cursorId, limit);
        }

        @Override
        public List<RagMessage> findUnindexedEditedSince(
                String model, Instant floorEditedAt, Instant cursorEditedAt, UUID cursorId, int limit) {
            calls.merge("findUnindexedEditedSince", 1, Integer::sum);
            lastEditedFloor = floorEditedAt;
            return super.findUnindexedEditedSince(model, floorEditedAt, cursorEditedAt, cursorId, limit);
        }
    }

    private static final class FailingOnceProvider implements EmbeddingProvider {

        private final EmbeddingProvider delegate;
        private int calls;

        FailingOnceProvider(EmbeddingProvider delegate) {
            this.delegate = delegate;
        }

        @Override
        public String id() {
            return delegate.id();
        }

        @Override
        public int dimension() {
            return delegate.dimension();
        }

        @Override
        public float[] embed(String text) {
            return delegate.embed(text);
        }

        @Override
        public float[] embed(String text, long timeoutMs) {
            return delegate.embed(text, timeoutMs);
        }

        @Override
        public List<float[]> embedAll(List<String> texts, long timeoutMs) {
            calls++;
            if (calls == 2) {
                throw new IllegalStateException("simulated embedding provider failure");
            }
            return delegate.embedAll(texts, timeoutMs);
        }
    }

    private static final class MutableClock extends Clock {

        private Instant instant;
        private final ZoneId zone;

        MutableClock(Instant instant) {
            this(instant, ZoneOffset.UTC);
        }

        private MutableClock(Instant instant, ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void advance(Duration duration) {
            instant = instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }
}
