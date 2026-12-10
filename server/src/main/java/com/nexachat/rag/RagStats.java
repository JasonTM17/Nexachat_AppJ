package com.nexachat.rag;

import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.LongAdder;

/**
 * Aggregate counters for the RAG layer. Counts only: no message text, no
 * questions, no vectors and no user identifiers are retained.
 */
@Component
public class RagStats {

    private final LongAdder requests = new LongAdder();
    private final LongAdder cacheHits = new LongAdder();
    private final LongAdder notFound = new LongAdder();
    private final LongAdder extractive = new LongAdder();
    private final LongAdder llmCalls = new LongAdder();
    private final LongAdder llmFallbackCalls = new LongAdder();
    private final LongAdder llmFailures = new LongAdder();
    private final LongAdder llmBulkheadRejections = new LongAdder();
    private final LongAdder inputChars = new LongAdder();
    private final LongAdder embeddingCalls = new LongAdder();
    private final LongAdder embeddingFailures = new LongAdder();
    private final LongAdder indexedMessages = new LongAdder();
    private final LongAdder promptTokens = new LongAdder();
    private final LongAdder completionTokens = new LongAdder();

    public void recordRequest() {
        requests.increment();
    }

    public void recordCacheHit() {
        cacheHits.increment();
    }

    public void recordNotFound() {
        notFound.increment();
    }

    public void recordExtractive() {
        extractive.increment();
    }

    public void recordLlmCall(int chars) {
        recordLlmCall(chars, false);
    }

    public void recordLlmCall(int chars, boolean fallback) {
        llmCalls.increment();
        if (fallback) {
            llmFallbackCalls.increment();
        }
        inputChars.add(Math.max(0, chars));
    }

    public void recordLlmFailure() {
        llmFailures.increment();
    }

    public void recordLlmBulkheadRejection() {
        llmBulkheadRejections.increment();
    }

    public void recordEmbeddingCall(int count) {
        embeddingCalls.add(Math.max(0, count));
    }

    public void recordEmbeddingFailure() {
        embeddingFailures.increment();
    }

    public void recordIndexedMessages(int count) {
        indexedMessages.add(Math.max(0, count));
    }

    public void recordTokenUsage(Integer prompt, Integer completion) {
        if (prompt != null && prompt > 0) {
            promptTokens.add(prompt);
        }
        if (completion != null && completion > 0) {
            completionTokens.add(completion);
        }
    }

    public Snapshot snapshot() {
        long calls = llmCalls.sum();
        double meanInputChars = calls == 0 ? 0.0 : (double) inputChars.sum() / calls;
        long prompt = promptTokens.sum();
        long completion = completionTokens.sum();
        return new Snapshot(
                requests.sum(),
                cacheHits.sum(),
                notFound.sum(),
                extractive.sum(),
                calls,
                llmFallbackCalls.sum(),
                llmFailures.sum(),
                llmBulkheadRejections.sum(),
                inputChars.sum(),
                meanInputChars,
                embeddingCalls.sum(),
                embeddingFailures.sum(),
                indexedMessages.sum(),
                prompt,
                completion,
                prompt + completion);
    }

    public void reset() {
        requests.reset();
        cacheHits.reset();
        notFound.reset();
        extractive.reset();
        llmCalls.reset();
        llmFallbackCalls.reset();
        llmFailures.reset();
        llmBulkheadRejections.reset();
        inputChars.reset();
        embeddingCalls.reset();
        embeddingFailures.reset();
        indexedMessages.reset();
        promptTokens.reset();
        completionTokens.reset();
    }

    public record Snapshot(
            long requests,
            long cacheHits,
            long notFound,
            long extractive,
            long llmCalls,
            long llmFallbackCalls,
            long llmFailures,
            long llmBulkheadRejections,
            long inputChars,
            double meanInputChars,
            long embeddingCalls,
            long embeddingFailures,
            long indexedMessages,
            long promptTokens,
            long completionTokens,
            long totalTokens) {

        public Snapshot(
                long requests,
                long cacheHits,
                long notFound,
                long extractive,
                long llmCalls,
                long llmFallbackCalls,
                long llmFailures,
                long llmBulkheadRejections,
                long inputChars,
                double meanInputChars,
                long embeddingCalls,
                long embeddingFailures,
                long indexedMessages) {
            this(requests, cacheHits, notFound, extractive, llmCalls, llmFallbackCalls,
                    llmFailures, llmBulkheadRejections, inputChars, meanInputChars,
                    embeddingCalls, embeddingFailures, indexedMessages, 0L, 0L, 0L);
        }
    }
}
