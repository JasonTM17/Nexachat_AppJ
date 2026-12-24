package com.nexachat.rag.model;

/** A message with its normalized fused retrieval score in [0, 1]. */
public record ScoredMessage(RagMessage message, double score) {
}
