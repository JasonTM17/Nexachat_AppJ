package com.nexachat.rag.support;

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
    private final LongAdder totalLatencyMs = new LongAdder();
    private final LongAdder totalChunksRetrieved = new LongAdder();
    private final LongAdder providerFirstRequests = new LongAdder();
    private final LongAdder providerFirstRejected = new LongAdder();
    private final LongAdder providerFirstAbstained = new LongAdder();
    private final LongAdder providerFirstGroundingRejected = new LongAdder();
    private final LongAdder providerFirstDegraded = new LongAdder();
    private final LongAdder promptInjectionBlocked = new LongAdder();
    private final LongAdder queryExpansionCalls = new LongAdder();
    private final LongAdder queryExpansionFailures = new LongAdder();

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

    public void recordAskMetrics(long latencyMs, int chunksRetrieved) {
        if (latencyMs > 0) {
            totalLatencyMs.add(latencyMs);
        }
        if (chunksRetrieved > 0) {
            totalChunksRetrieved.add(chunksRetrieved);
        }
    }

    public void recordProviderFirstRequest() {
        providerFirstRequests.increment();
    }

    public void recordProviderFirstRejected() {
        providerFirstRejected.increment();
    }

    public void recordProviderFirstAbstained() {
        providerFirstAbstained.increment();
    }

    public void recordProviderFirstGroundingRejected() {
        providerFirstGroundingRejected.increment();
    }

    public void recordProviderFirstDegraded() {
        providerFirstDegraded.increment();
    }

    public void recordPromptInjectionBlocked() {
        promptInjectionBlocked.increment();
    }

    public void recordQueryExpansionCall() {
        queryExpansionCalls.increment();
    }

    public void recordQueryExpansionFailure() {
        queryExpansionFailures.increment();
    }

    public Snapshot snapshot() {
        long totalRequests = requests.sum();
        long calls = llmCalls.sum();
        double meanInputChars = calls == 0 ? 0.0 : (double) inputChars.sum() / calls;
        long prompt = promptTokens.sum();
        long completion = completionTokens.sum();
        long latencySum = totalLatencyMs.sum();
        long chunksSum = totalChunksRetrieved.sum();
        double meanLatencyMs = totalRequests == 0 ? 0.0 : (double) latencySum / totalRequests;
        double meanChunksRetrieved = totalRequests == 0 ? 0.0 : (double) chunksSum / totalRequests;
        return new Snapshot(
                totalRequests,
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
                prompt + completion,
                latencySum,
                meanLatencyMs,
                chunksSum,
                meanChunksRetrieved,
                providerFirstRequests.sum(),
                providerFirstRejected.sum(),
                providerFirstAbstained.sum(),
                providerFirstGroundingRejected.sum(),
                providerFirstDegraded.sum(),
                promptInjectionBlocked.sum(),
                queryExpansionCalls.sum(),
                queryExpansionFailures.sum());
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
        totalLatencyMs.reset();
        totalChunksRetrieved.reset();
        providerFirstRequests.reset();
        providerFirstRejected.reset();
        providerFirstAbstained.reset();
        providerFirstGroundingRejected.reset();
        providerFirstDegraded.reset();
        promptInjectionBlocked.reset();
        queryExpansionCalls.reset();
        queryExpansionFailures.reset();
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
            long totalTokens,
            long totalLatencyMs,
            double meanLatencyMs,
            long totalChunksRetrieved,
            double meanChunksRetrieved,
            long providerFirstRequests,
            long providerFirstRejected,
            long providerFirstAbstained,
            long providerFirstGroundingRejected,
            long providerFirstDegraded,
            long promptInjectionBlocked,
            long queryExpansionCalls,
            long queryExpansionFailures) {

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
                long indexedMessages,
                long promptTokens,
                long completionTokens,
                long totalTokens) {
            this(requests, cacheHits, notFound, extractive, llmCalls, llmFallbackCalls,
                    llmFailures, llmBulkheadRejections, inputChars, meanInputChars,
                    embeddingCalls, embeddingFailures, indexedMessages,
                    promptTokens, completionTokens, totalTokens, 0L, 0.0, 0L, 0.0,
                    0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
        }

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
                    embeddingCalls, embeddingFailures, indexedMessages, 0L, 0L, 0L, 0L, 0.0, 0L, 0.0,
                    0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L);
        }
    }
}
