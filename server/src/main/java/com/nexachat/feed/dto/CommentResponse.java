package com.nexachat.feed.dto;

import java.time.Instant;
import java.util.UUID;

/** Visible reply context and aggregate reactions only. */
public record CommentResponse(
        UUID id,
        UUID postId,
        AuthorResponse author,
        String body,
        Instant createdAt,
        Instant editedAt,
        boolean mine,
        UUID parentCommentId,
        String parentAuthorName,
        java.util.List<ReactionSummary> reactions
) {
}
