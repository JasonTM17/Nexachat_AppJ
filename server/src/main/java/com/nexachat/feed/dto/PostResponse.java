package com.nexachat.feed.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One feed post as the caller sees it. {@code mine} marks the caller's own
 * post; {@code reactions} is ordered by emoji; {@code video} is present only on
 * video posts; {@code images} is present when 2+ images form a carousel while
 * {@code image} preserves the primary still image for older clients.
 */
public record PostResponse(
        UUID id,
        AuthorResponse author,
        String body,
        ImageResponse image,
        Instant createdAt,
        Instant editedAt,
        int commentCount,
        List<ReactionSummary> reactions,
        boolean mine,

        @JsonInclude(JsonInclude.Include.NON_NULL)
        VideoResponse video,

        @JsonInclude(JsonInclude.Include.NON_NULL)
        List<ImageResponse> images,
        String audience
) {
    public PostResponse(
            UUID id,
            AuthorResponse author,
            String body,
            ImageResponse image,
            Instant createdAt,
            Instant editedAt,
            int commentCount,
            List<ReactionSummary> reactions,
            boolean mine,
            VideoResponse video) {
        this(id, author, body, image, createdAt, editedAt, commentCount, reactions, mine, video, null, "EVERYONE");
    }
}
