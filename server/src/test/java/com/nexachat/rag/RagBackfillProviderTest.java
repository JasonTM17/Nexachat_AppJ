package com.nexachat.rag;

import com.nexachat.summary.llm.CircuitBreaker;
import com.nexachat.summary.llm.Redactor;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RagBackfillProviderTest {

    @Test
    void backfillProviderStaysLocalByDefaultAndSwitchesToExternalOnlyWhenOptedIn() {
        RagProperties ragProps = new RagProperties();
        ragProps.getEmbedding().setProvider("openai-compatible");
        ragProps.getEmbedding().setBaseUrl("https://api.example.com/v1");
        ragProps.getEmbedding().setModel("text-embedding-3-small");
        ragProps.getEmbedding().setApiKey("test-key");
        ragProps.getEmbedding().setDim(8);

        RagEmbeddingProviders providers = new RagEmbeddingProviders(ragProps);
        assertThat(providers.externalUsable()).isTrue();

        RagMessageIndex index = mock(RagMessageIndex.class);
        VectorCache cache = new VectorCache(16);
        RagStats stats = new RagStats();
        Redactor redactor = new Redactor();
        CircuitBreaker breaker = new CircuitBreaker(Clock.systemUTC());

        HardeningP8Properties defaultP8 = new HardeningP8Properties();
        RagEmbeddingService defaultService = new RagEmbeddingService(
                providers, index, cache, ragProps, stats, redactor, breaker, null, defaultP8);
        assertThat(defaultService.backfillProvider()).isSameAs(providers.local());

        HardeningP8Properties externalP8 = new HardeningP8Properties();
        externalP8.setBackfillExternalEnabled(true);
        RagEmbeddingService externalService = new RagEmbeddingService(
                providers, index, cache, ragProps, stats, redactor, breaker, null, externalP8);
        assertThat(externalService.backfillProvider()).isSameAs(providers.external());
        assertThat(externalService.backfillProvider().id()).startsWith("openai-compatible:");

        // Bounded backfill skips when disabled
        ragProps.getIndex().setBackfillEnabled(false);
        assertThat(externalService.backfill()).isZero();

        // When enabled with local provider and 2 messages within rate budget, indexes cleanly
        ragProps.getIndex().setBackfillEnabled(true);
        ragProps.getIndex().setBackfillRatePerMinute(2);
        UUID convId = UUID.randomUUID();
        UUID uId = UUID.randomUUID();
        List<RagMessage> msgs = List.of(
                new RagMessage(UUID.randomUUID(), convId, 1, uId, "An", "Msg 1", Instant.EPOCH, null, null),
                new RagMessage(UUID.randomUUID(), convId, 2, uId, "An", "Msg 2", Instant.EPOCH.plusSeconds(1), null, null));
        when(index.findUnindexed(anyString(), anyInt())).thenReturn(msgs);
        assertThat(defaultService.backfill()).isEqualTo(2);
    }
}
