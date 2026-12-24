package com.nexachat.rag;

import com.nexachat.summary.llm.support.Redactor;
import java.util.UUID;
import com.nexachat.rag.config.RagProperties;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.service.RagEmbeddingService;
import com.nexachat.rag.service.RagRetrievalService;
import com.nexachat.rag.support.RagEmbeddingProviders;
import com.nexachat.rag.support.RagStats;
import com.nexachat.rag.support.VectorCache;
/** Construction helpers shared by RAG unit tests. */
public final class RagTestSupport {

    private RagTestSupport() {
    }

    public static RagRetrievalService retrieval(InMemoryRagMessageIndex index, RagProperties properties) {
        RagStats stats = new RagStats();
        RagEmbeddingProviders providers = new RagEmbeddingProviders(properties);
        RagEmbeddingService embeddings = new RagEmbeddingService(
                providers, index, new VectorCache(1024), properties, stats, new Redactor());
        return new RagRetrievalService(index, embeddings, properties);
    }

    public static RagMessage message(UUID conversationId, UUID id, long seq, UUID senderId,
                              String senderName, String content) {
        return new RagMessage(id, conversationId, seq, senderId, senderName, content,
                java.time.Instant.now(), null, null);
    }
}
