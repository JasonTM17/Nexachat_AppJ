package com.nexachat.rag.config;

import com.nexachat.summary.llm.support.CircuitBreaker;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.time.Clock;
import com.nexachat.rag.support.VectorCache;
@Configuration
public class RagConfiguration {

    @Bean
    public VectorCache ragVectorCache(RagProperties properties) {
        return new VectorCache(properties.getIndex().getCacheMaxVectors());
    }

    @Bean
    public CircuitBreaker ragCircuitBreaker(Clock clock) {
        return new CircuitBreaker(clock);
    }

    @Bean
    public CircuitBreaker ragEmbeddingCircuitBreaker(Clock clock) {
        return new CircuitBreaker(clock);
    }
}
