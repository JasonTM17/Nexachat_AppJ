package com.nexachat.feed.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.UUID;

/**
 * {@code POST /feed/posts}. {@code clientPostId} is the idempotency key: a
 * retried create returns the row the first attempt stored. {@code body} may be
 * absent only when {@code imageId} or {@code imageIds} is present; a {@code videoId}
 * post always needs text and cannot also carry images.
 */
public record CreatePostRequest(
        @Size(max = 1000, message = "body must be at most 1000 characters")
        String body,

        UUID imageId,

        @NotNull(message = "clientPostId is required")
        UUID clientPostId,

        UUID videoId,

        @Size(max = 10, message = "at most 10 images allowed per post")
        List<UUID> imageIds,

        String audience
) {
    public CreatePostRequest(String body, UUID imageId, UUID clientPostId, UUID videoId, List<UUID> imageIds) {
        this(body, imageId, clientPostId, videoId, imageIds, null);
    }

    public CreatePostRequest(String body, UUID imageId, UUID clientPostId) {
        this(body, imageId, clientPostId, null, null);
    }

    public CreatePostRequest(String body, UUID imageId, UUID clientPostId, UUID videoId) {
        this(body, imageId, clientPostId, videoId, null);
    }
}
