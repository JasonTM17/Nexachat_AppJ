package com.nexachat.translate.dto;

import java.util.List;

/**
 * Envelope for {@code POST /api/v1/conversations/{conversationId}/translate-batch}.
 * {@code partial} is {@code true} when execution stopped early at the batch deadline.
 */
public record TranslateBatchResult(List<TranslateBatchItem> results, boolean partial) {
}
