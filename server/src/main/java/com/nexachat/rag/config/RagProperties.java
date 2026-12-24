package com.nexachat.rag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
/**
 * Operator knobs for the conversation RAG layer. Every value has an offline
 * default so the feature works with no external key: lexical embeddings,
 * lexical retrieval and extractive answers only.
 */
@Component
@ConfigurationProperties(prefix = "nexachat.rag")
public class RagProperties {

    private boolean enabled = true;
    /** LLM-assisted lexical query expansion for long cross-lingual or low-overlap asks. */
    private boolean queryExpansionEnabled = true;
    private final Embedding embedding = new Embedding();
    private final Retrieval retrieval = new Retrieval();
    private final Index index = new Index();
    private final Ask ask = new Ask();
    private final Llm llm = new Llm();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isQueryExpansionEnabled() {
        return queryExpansionEnabled;
    }

    public void setQueryExpansionEnabled(boolean queryExpansionEnabled) {
        this.queryExpansionEnabled = queryExpansionEnabled;
    }

    public Embedding getEmbedding() {
        return embedding;
    }

    public Retrieval getRetrieval() {
        return retrieval;
    }

    public Index getIndex() {
        return index;
    }

    public Ask getAsk() {
        return ask;
    }

    public Llm getLlm() {
        return llm;
    }

    public static class Embedding {
        /** lexical | openai-compatible */
        private String provider = "lexical";
        /** openai-compatible | gemini */
        private String mode = "openai-compatible";
        private String baseUrl = "";
        private String model = "gemini-embedding-001";
        private String apiKey = "";
        private int dim = 256;
        private int timeoutMs = 20_000;
        private int batchSize = 32;

        public String getProvider() {
            return provider;
        }

        public void setProvider(String provider) {
            this.provider = provider;
        }

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public int getDim() {
            return dim;
        }

        public void setDim(int dim) {
            this.dim = dim;
        }

        public int getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(int timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }
    }

    public static class Retrieval {
        private int maxCandidateMessages = 5_000;
        private int lexicalCandidateLimit = 300;
        private int lexicalTermLimit = 8;
        private int vectorCandidateLimit = 200;
        private int neighborRadius = 2;
        private int maxContextChars = 3_000;
        private int broadMaxContextChars = 12_000;
        private int mmrLimit = 12;
        private double mmrLambda = 0.72;
        private int rrfK = 60;
        private double notFoundThreshold = 0.18;
        private double extractiveThreshold = 0.62;
        private double lexicalAnswerMinCoverage = 1.0;
        private double vectorAnswerThreshold = 0.60;
        private double semanticCacheThreshold = 0.92;
        private int maxSnippetChars = 280;

        public int getMaxCandidateMessages() {
            return maxCandidateMessages;
        }

        public void setMaxCandidateMessages(int maxCandidateMessages) {
            this.maxCandidateMessages = maxCandidateMessages;
        }

        public int getLexicalCandidateLimit() {
            return lexicalCandidateLimit;
        }

        public void setLexicalCandidateLimit(int lexicalCandidateLimit) {
            this.lexicalCandidateLimit = lexicalCandidateLimit;
        }

        public int getLexicalTermLimit() {
            return lexicalTermLimit;
        }

        public void setLexicalTermLimit(int lexicalTermLimit) {
            this.lexicalTermLimit = lexicalTermLimit;
        }

        public int getVectorCandidateLimit() {
            return vectorCandidateLimit;
        }

        public void setVectorCandidateLimit(int vectorCandidateLimit) {
            this.vectorCandidateLimit = vectorCandidateLimit;
        }

        public int getNeighborRadius() {
            return neighborRadius;
        }

        public void setNeighborRadius(int neighborRadius) {
            this.neighborRadius = neighborRadius;
        }

        public int getMaxContextChars() {
            return maxContextChars;
        }

        public void setMaxContextChars(int maxContextChars) {
            this.maxContextChars = maxContextChars;
        }

        public int getBroadMaxContextChars() {
            return broadMaxContextChars;
        }

        public void setBroadMaxContextChars(int broadMaxContextChars) {
            this.broadMaxContextChars = broadMaxContextChars;
        }

        public int getMmrLimit() {
            return mmrLimit;
        }

        public void setMmrLimit(int mmrLimit) {
            this.mmrLimit = mmrLimit;
        }

        public double getMmrLambda() {
            return mmrLambda;
        }

        public void setMmrLambda(double mmrLambda) {
            this.mmrLambda = mmrLambda;
        }

        public int getRrfK() {
            return rrfK;
        }

        public void setRrfK(int rrfK) {
            this.rrfK = rrfK;
        }

        public double getNotFoundThreshold() {
            return notFoundThreshold;
        }

        public void setNotFoundThreshold(double notFoundThreshold) {
            this.notFoundThreshold = notFoundThreshold;
        }

        public double getExtractiveThreshold() {
            return extractiveThreshold;
        }

        public void setExtractiveThreshold(double extractiveThreshold) {
            this.extractiveThreshold = extractiveThreshold;
        }

        public double getLexicalAnswerMinCoverage() {
            return lexicalAnswerMinCoverage;
        }

        public void setLexicalAnswerMinCoverage(double lexicalAnswerMinCoverage) {
            this.lexicalAnswerMinCoverage = lexicalAnswerMinCoverage;
        }

        public double getVectorAnswerThreshold() {
            return vectorAnswerThreshold;
        }

        public void setVectorAnswerThreshold(double vectorAnswerThreshold) {
            this.vectorAnswerThreshold = vectorAnswerThreshold;
        }

        public double getSemanticCacheThreshold() {
            return semanticCacheThreshold;
        }

        public void setSemanticCacheThreshold(double semanticCacheThreshold) {
            this.semanticCacheThreshold = semanticCacheThreshold;
        }

        public int getMaxSnippetChars() {
            return maxSnippetChars;
        }

        public void setMaxSnippetChars(int maxSnippetChars) {
            this.maxSnippetChars = maxSnippetChars;
        }
    }

    public static class Index {
        private int lazyLimit = 500;
        private int externalLazyLimit = 32;
        private int backfillRatePerMinute = 200;
        private int cacheMaxVectors = 4_096;
        private boolean backfillEnabled = true;
        private long backfillIntervalMs = 60_000;
        /**
         * How often the resumable full sweep wraps around to catch edits,
         * opt-out changes, and older rows that incremental scans cannot see.
         */
        private long backfillSweepIntervalMs = 3_600_000L;

        public int getLazyLimit() {
            return lazyLimit;
        }

        public void setLazyLimit(int lazyLimit) {
            this.lazyLimit = lazyLimit;
        }

        public int getExternalLazyLimit() {
            return externalLazyLimit;
        }

        public void setExternalLazyLimit(int externalLazyLimit) {
            if (externalLazyLimit < 0 || externalLazyLimit > 500) {
                throw new IllegalArgumentException("externalLazyLimit must be between 0 and 500");
            }
            this.externalLazyLimit = externalLazyLimit;
        }

        public int getBackfillRatePerMinute() {
            return backfillRatePerMinute;
        }

        public void setBackfillRatePerMinute(int backfillRatePerMinute) {
            this.backfillRatePerMinute = backfillRatePerMinute;
        }

        public int getCacheMaxVectors() {
            return cacheMaxVectors;
        }

        public void setCacheMaxVectors(int cacheMaxVectors) {
            this.cacheMaxVectors = cacheMaxVectors;
        }

        public boolean isBackfillEnabled() {
            return backfillEnabled;
        }

        public void setBackfillEnabled(boolean backfillEnabled) {
            this.backfillEnabled = backfillEnabled;
        }

        public long getBackfillIntervalMs() {
            return backfillIntervalMs;
        }

        public void setBackfillIntervalMs(long backfillIntervalMs) {
            this.backfillIntervalMs = backfillIntervalMs;
        }

        public long getBackfillSweepIntervalMs() {
            return backfillSweepIntervalMs;
        }

        public void setBackfillSweepIntervalMs(long backfillSweepIntervalMs) {
            if (backfillSweepIntervalMs < 0) {
                throw new IllegalArgumentException("backfillSweepIntervalMs must not be negative");
            }
            this.backfillSweepIntervalMs = backfillSweepIntervalMs;
        }
    }

    public static class Llm {
        /** Maximum simultaneous answer-generation calls across all users in this JVM. */
        private int maxConcurrent = 8;
        /** Maximum time a request waits for an answer-generation permit before degrading. */
        private long bulkheadWaitMs = 500;

        public int getMaxConcurrent() {
            return maxConcurrent;
        }

        public void setMaxConcurrent(int maxConcurrent) {
            this.maxConcurrent = Math.clamp(maxConcurrent, 1, 256);
        }

        public long getBulkheadWaitMs() {
            return bulkheadWaitMs;
        }

        public void setBulkheadWaitMs(long bulkheadWaitMs) {
            this.bulkheadWaitMs = Math.clamp(bulkheadWaitMs, 0L, 10_000L);
        }
    }

    public static class Ask {
        private int rateLimitPerMinute = 20;
        private int rateLimitPerDay = 200;
        private int cacheTtlHours = 24;
        /**
         * Short TTL for cached unanswerable outcomes (NO_EVIDENCE / LOW_SCORE).
         * Negative rows are also capped by the context expiry and invalidated by
         * the same context revision/sequence checks as positive answers.
         */
        private int negativeCacheTtlMinutes = 10;
        private long singleFlightWaitMs = 100_000L;
        /** End-to-end server budget for one ask, deliberately below Android's 130-second read timeout. */
        private long deadlineMs = 110_000L;
        /** Maximum missing message vectors computed synchronously for one retrieval. */
        private int maxInlineEmbeddingComputations = 500;
        /** Consented asks answer straight from bounded retrieved context via the provider. */
        private boolean providerFirstEnabled = false;

        public boolean isProviderFirstEnabled() {
            return providerFirstEnabled;
        }

        public void setProviderFirstEnabled(boolean providerFirstEnabled) {
            this.providerFirstEnabled = providerFirstEnabled;
        }

        public long getSingleFlightWaitMs() {
            return singleFlightWaitMs;
        }

        public void setSingleFlightWaitMs(long singleFlightWaitMs) {
            // Leave headroom under Android's 130-second AI read timeout.
            this.singleFlightWaitMs = Math.clamp(singleFlightWaitMs, 1L, 110_000L);
        }

        public long getDeadlineMs() {
            return deadlineMs;
        }

        public void setDeadlineMs(long deadlineMs) {
            this.deadlineMs = Math.clamp(deadlineMs, 1L, 120_000L);
        }

        public int getMaxInlineEmbeddingComputations() {
            return maxInlineEmbeddingComputations;
        }

        public void setMaxInlineEmbeddingComputations(int maxInlineEmbeddingComputations) {
            this.maxInlineEmbeddingComputations = Math.clamp(maxInlineEmbeddingComputations, 0, 500);
        }

        public int getRateLimitPerMinute() {
            return rateLimitPerMinute;
        }

        public void setRateLimitPerMinute(int rateLimitPerMinute) {
            this.rateLimitPerMinute = rateLimitPerMinute;
        }

        public int getRateLimitPerDay() {
            return rateLimitPerDay;
        }

        public void setRateLimitPerDay(int rateLimitPerDay) {
            this.rateLimitPerDay = rateLimitPerDay;
        }

        public int getCacheTtlHours() {
            return cacheTtlHours;
        }

        public void setCacheTtlHours(int cacheTtlHours) {
            this.cacheTtlHours = cacheTtlHours;
        }

        public int getNegativeCacheTtlMinutes() {
            return negativeCacheTtlMinutes;
        }

        public void setNegativeCacheTtlMinutes(int negativeCacheTtlMinutes) {
            this.negativeCacheTtlMinutes = Math.clamp(negativeCacheTtlMinutes, 1, 60);
        }
    }
}
