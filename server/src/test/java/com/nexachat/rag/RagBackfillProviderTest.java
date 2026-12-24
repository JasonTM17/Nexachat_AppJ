package com.nexachat.rag;

import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.support.LocalLexicalEmbedding;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagMessageIndex;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
public class RagBackfillProviderTest {

    @Test
    public void backfillProviderAlwaysUsesLocalEvenWhenExternalIsConfigured() {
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
        RagEmbeddingService service = new RagEmbeddingService(
                providers, index, cache, ragProps, stats, redactor);

        assertThat(service.backfillProvider()).isSameAs(providers.local());

        // Bounded backfill skips when disabled
        ragProps.getIndex().setBackfillEnabled(false);
        assertThat(service.backfill()).isZero();

        // When enabled, the external provider is configured but backfill still indexes with local.
        ragProps.getIndex().setBackfillEnabled(true);
        ragProps.getIndex().setBackfillRatePerMinute(2);
        UUID convId = UUID.randomUUID();
        UUID uId = UUID.randomUUID();
        List<RagMessage> msgs = List.of(
                new RagMessage(UUID.randomUUID(), convId, 1, uId, "An", "Msg 1", Instant.EPOCH, null, null),
                new RagMessage(UUID.randomUUID(), convId, 2, uId, "An", "Msg 2", Instant.EPOCH.plusSeconds(1), null, null));
        when(index.findUnindexed(anyString(), anyInt())).thenReturn(msgs);
        assertThat(service.backfill()).isEqualTo(2);
        verify(index).findUnindexed(eq(LocalLexicalEmbedding.ID), anyInt());
    }
}
