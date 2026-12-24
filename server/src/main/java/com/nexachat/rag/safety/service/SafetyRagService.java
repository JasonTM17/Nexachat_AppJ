package com.nexachat.rag.safety.service;

import com.nexachat.rag.support.LocalLexicalEmbedding;
import org.springframework.stereotype.Service;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.nexachat.rag.safety.support.SafetyGuidance;
/** Hybrid retrieval. Cache only the approved example vectors, never a user's query. */
@Service
public final class SafetyRagService {
    private final LocalLexicalEmbedding embedding = new LocalLexicalEmbedding();
    private final Map<String, float[]> examples = new ConcurrentHashMap<>();

    public SafetyGuidance.Warning assess(String text, boolean vietnamese) {
        if (text == null || text.isBlank()) return null;
        float[] query = embedding.embed(text.substring(0, Math.min(10000, text.length())));
        return SafetyGuidance.retrieve(text, vietnamese, example -> {
            float[] vector = examples.computeIfAbsent(example, embedding::embed);
            double similarity = 0;
            for (int i = 0; i < vector.length; i++) similarity += query[i] * vector[i];
            return similarity;
        });
    }
}
