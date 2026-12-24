package com.nexachat.feature.feed.dto;

import com.squareup.moshi.Json;
/** {@code POST /feed/posts/{id}/comments} body; the client id makes a retry idempotent. */
public final class FeedCreateCommentRequest {
    @Json(name = "body") private final String body;
    @Json(name = "clientCommentId") private final String clientCommentId;

    @Json(name = "parentCommentId") private final String parentCommentId;

    public FeedCreateCommentRequest(String body, String clientCommentId) {
        this(body, clientCommentId, null);
    }

    public FeedCreateCommentRequest(String body, String clientCommentId, String parentCommentId) {
        this.parentCommentId = parentCommentId;
        this.body = body;
        this.clientCommentId = clientCommentId;
    }
}
