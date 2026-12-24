package com.nexachat.rag;

import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.RagBackfillState;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.support.LocalLexicalEmbedding;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagMessageIndex;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
/** Repository-boundary regression: a completed checkpoint never triggers a full sweep. */
class RagBackfillRepositoryBoundaryTest {

    private static final String MODEL = LocalLexicalEmbedding.ID;
    private static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");

    @Test
    void completedCheckpointUsesOnlyBoundedIncrementalAndEditQueries() {
        RagMessageIndex index = mock(RagMessageIndex.class);
        RagBackfillState checkpoint = new RagBackfillState(
                null, null, null, null, null,
                NOW.minusSeconds(300), NOW.minusSeconds(300), NOW.minusSeconds(120));
        when(index.loadBackfillState(MODEL)).thenReturn(checkpoint);
        when(index.findUnindexedSince(eq(MODEL), eq(NOW.minusSeconds(360)), isNull(), isNull(), eq(32)))
                .thenReturn(List.of());
        when(index.findUnindexedEditedSince(eq(MODEL), eq(NOW.minusSeconds(360)), isNull(), isNull(), eq(32)))
                .thenReturn(List.of());

        RagProperties properties = new RagProperties();
        properties.setEnabled(true);
        properties.getIndex().setBackfillEnabled(true);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        RagEmbeddingService service = new RagEmbeddingService(
                new RagEmbeddingProviders(properties), index, new VectorCache(128), properties,
                new RagStats(), new Redactor(), new CircuitBreaker(clock), null, clock);

        assertThat(service.backfill()).isZero();

        verify(index, never()).findUnindexed(anyString(), anyInt());
        verify(index, never()).findUnindexedNext(anyString(), any(), any(), anyInt());
        verify(index).findUnindexedSince(MODEL, NOW.minusSeconds(360), null, null, 32);
        verify(index).findUnindexedEditedSince(MODEL, NOW.minusSeconds(360), null, null, 32);

        ArgumentCaptor<RagBackfillState> saved = ArgumentCaptor.forClass(RagBackfillState.class);
        verify(index, atLeast(2)).saveBackfillState(eq(MODEL), saved.capture());
        RagBackfillState last = saved.getAllValues().getLast();
        assertThat(last.activePass()).isNull();
        assertThat(last.highWaterAt()).isEqualTo(NOW);
        assertThat(last.editHighWaterAt()).isEqualTo(NOW);
        assertThat(last.lastSweepCompletedAt()).isEqualTo(NOW.minusSeconds(120));
    }
}
