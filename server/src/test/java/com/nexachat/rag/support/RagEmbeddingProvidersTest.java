package com.nexachat.rag.support;

import com.nexachat.summary.llm.support.CircuitBreaker;
import com.nexachat.summary.llm.support.Redactor;
import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.service.RagEmbeddingService;
public class RagEmbeddingProvidersTest {

    @Test
    public void nonLoopbackHostWithoutKeyDegradesToLocalLexical() {
        RagProperties properties = externalProperties("https://api.example.com/v1", "   ");
        RagEmbeddingProviders providers = new RagEmbeddingProviders(properties);

        assertThat(providers.externalUsable()).isFalse();
        assertThat(providers.external()).isNull();
        assertThat(providers.primary()).isSameAs(providers.local());

        RagEmbeddingService embeddings = new RagEmbeddingService(
                providers, mock(RagMessageIndex.class), new VectorCache(16), properties,
                new RagStats(), new Redactor(), new CircuitBreaker(Clock.systemUTC()), null);
        assertThat(embeddings.embedQuestion(null, "What did we decide?", true).model())
                .isEqualTo(LocalLexicalEmbedding.ID);
        assertThat(embeddings.backfillProvider()).isSameAs(providers.local());
    }

    @Test
    public void nonLoopbackHostWithKeyStaysUsable() {
        RagProperties properties = externalProperties("https://api.example.com/v1", "test-key");
        RagEmbeddingProviders providers = new RagEmbeddingProviders(properties);

        assertThat(providers.externalUsable()).isTrue();
        assertThat(providers.primary()).isSameAs(providers.external());
    }

    @Test
    public void loopbackHostsWithoutKeyStayUsable() {
        for (String baseUrl : List.of(
                "http://127.0.0.1:11434/v1", "http://localhost:8080", "http://[::1]:8080/v1")) {
            RagProperties properties = externalProperties(baseUrl, "");
            RagEmbeddingProviders providers = new RagEmbeddingProviders(properties);

            assertThat(providers.externalUsable())
                    .as("loopback endpoint %s may omit the key", baseUrl)
                    .isTrue();
            assertThat(providers.primary()).isSameAs(providers.external());
        }
    }

    private static RagProperties externalProperties(String baseUrl, String apiKey) {
        RagProperties properties = new RagProperties();
        properties.getEmbedding().setProvider("openai-compatible");
        properties.getEmbedding().setBaseUrl(baseUrl);
        properties.getEmbedding().setModel("text-embedding-3-small");
        properties.getEmbedding().setApiKey(apiKey);
        properties.getEmbedding().setDim(8);
        return properties;
    }
}
