package com.nexachat.feed.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * An author editing a comment after losing access receives null post and parent
 * fields and an empty reaction list. Visible threads include the usual context.
 */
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
