package com.nexachat.feature.feed.dto;

import androidx.annotation.Nullable;
import com.squareup.moshi.Json;
import java.util.List;
import com.nexachat.feature.feed.repository.FeedRepository;
/**
 * {@code POST /feed/posts} body. {@code clientPostId} makes a retry idempotent: the server
 * returns the row it already stored for the same author and id.
 */
public final class FeedCreatePostRequest {
    @Json(name = "audience") @Nullable private final String audience;
    @Json(name = "body") @Nullable private final String body;
    @Json(name = "imageId") @Nullable private final String imageId;
    @Json(name = "imageIds") @Nullable private final List<String> imageIds;
    @Json(name = "videoId") @Nullable private final String videoId;
    @Json(name = "clientPostId") private final String clientPostId;

    public FeedCreatePostRequest(
            @Nullable String body, @Nullable String imageId, String clientPostId) {
        this(body, imageId, null, null, clientPostId);
    }

    public FeedCreatePostRequest(
            @Nullable String body,
            @Nullable String imageId,
            @Nullable String videoId,
            String clientPostId) {
        this(body, imageId, null, videoId, clientPostId);
    }

    public FeedCreatePostRequest(
            @Nullable String body,
            @Nullable String imageId,
            @Nullable List<String> imageIds,
            @Nullable String videoId,
            String clientPostId) {
        this(body, imageId, imageIds, videoId, clientPostId, FeedRepository.Audience.EVERYONE);
    }

    public FeedCreatePostRequest(
            @Nullable String body, @Nullable String imageId, @Nullable List<String> imageIds,
            @Nullable String videoId, String clientPostId, FeedRepository.Audience audience) {
        this.audience = audience == FeedRepository.Audience.EVERYONE ? null : audience.name();
        this.body = body;
        this.imageId = imageId;
        this.imageIds = imageIds;
        this.videoId = videoId;
        this.clientPostId = clientPostId;
    }
}
