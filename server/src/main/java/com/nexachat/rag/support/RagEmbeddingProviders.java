package com.nexachat.rag.support;

import com.nexachat.summary.llm.support.LlmBulkhead;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.net.URISyntaxException;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.service.EmbeddingProvider;
import com.nexachat.rag.service.OpenAiCompatibleEmbeddingProvider;
/**
 * Owns the embedding provider instances. The local provider is always present;
 * the external provider exists only when the operator configured a usable
 * base URL, model and key. Loopback HTTP endpoints (for example a local
 * Ollama-style server) may omit the key; every non-loopback host requires a
 * non-blank key. An invalid external configuration degrades to the local
 * provider instead of failing application startup.
 */
@Component
public class RagEmbeddingProviders {

    private final LocalLexicalEmbedding local = new LocalLexicalEmbedding();
    private final OpenAiCompatibleEmbeddingProvider external;

    public RagEmbeddingProviders(RagProperties properties) {
        this(properties, (LlmBulkhead) null);
    }

    @Autowired
    public RagEmbeddingProviders(RagProperties properties, ObjectProvider<LlmBulkhead> sharedBulkheadProvider) {
        this(properties, sharedBulkheadProvider != null ? sharedBulkheadProvider.getIfAvailable() : null);
    }

    public RagEmbeddingProviders(RagProperties properties, LlmBulkhead sharedBulkhead) {
        OpenAiCompatibleEmbeddingProvider built = null;
        RagProperties.Embedding config = properties.getEmbedding();
        boolean keyPresent = config.getApiKey() != null && !config.getApiKey().isBlank();
        if ("openai-compatible".equalsIgnoreCase(config.getProvider())
                && (keyPresent || isLoopbackBaseUrl(config.getBaseUrl()))) {
            try {
                built = new OpenAiCompatibleEmbeddingProvider(
                        config.getBaseUrl(),
                        config.getModel(),
                        config.getApiKey(),
                        config.getDim(),
                        config.getTimeoutMs(),
                        "gemini".equalsIgnoreCase(config.getMode()),
                        config.getBatchSize(),
                        sharedBulkhead);
            } catch (RuntimeException exception) {
                built = null;
            }
        }
        this.external = built;
    }

    private static boolean isLoopbackBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        try {
            String host = new URI(baseUrl.trim()).getHost();
            return host != null && OpenAiCompatibleEmbeddingProvider.isLoopback(host);
        } catch (URISyntaxException exception) {
            return false;
        }
    }

    public LocalLexicalEmbedding local() {
        return local;
    }

    public OpenAiCompatibleEmbeddingProvider external() {
        return external;
    }

    public boolean externalUsable() {
        return external != null;
    }

    /** The provider whose vectors are persisted. */
    public EmbeddingProvider primary() {
        return external != null ? external : local;
    }
}
