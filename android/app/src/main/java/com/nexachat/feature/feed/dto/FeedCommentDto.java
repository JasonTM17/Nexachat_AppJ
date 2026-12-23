package com.nexachat.feature.feed.dto;

import androidx.annotation.Nullable;

/** One comment with optional viewer-visible parent context. */
public final class FeedCommentDto {
    @Nullable private final String id;
    @Nullable private final String postId;
    @Nullable private final FeedAuthorDto author;
    @Nullable private final String body;
    @Nullable private final String createdAt;
    @Nullable private final String editedAt;
    @Nullable private final Boolean mine;

    @Nullable private String parentCommentId;
    @Nullable private String parentAuthorName;
    @Nullable private java.util.List<FeedReactionDto> reactions;

    @Nullable public String getParentCommentId() { return parentCommentId; }
    @Nullable public String getParentAuthorName() { return parentAuthorName; }
    public java.util.List<FeedReactionDto> getReactions() {
        return reactions == null ? java.util.List.of() : reactions;
    }

    public FeedCommentDto() {
        this(null, null, null, null, null, null, null);
    }

    public FeedCommentDto(
            @Nullable String id,
            @Nullable String postId,
            @Nullable FeedAuthorDto author,
            @Nullable String body,
            @Nullable String createdAt,
            @Nullable Boolean mine) {
        this(id, postId, author, body, createdAt, null, mine);
    }

    public FeedCommentDto(
            @Nullable String id,
            @Nullable String postId,
            @Nullable FeedAuthorDto author,
            @Nullable String body,
            @Nullable String createdAt,
            @Nullable String editedAt,
            @Nullable Boolean mine) {
        this.id = id;
        this.postId = postId;
        this.author = author;
        this.body = body;
        this.createdAt = createdAt;
        this.editedAt = editedAt;
        this.mine = mine;
    }

    @Nullable public String getId() { return id; }

    @Nullable public String getPostId() { return postId; }

    @Nullable public FeedAuthorDto getAuthor() { return author; }

    @Nullable public String getBody() { return body; }

    @Nullable public String getCreatedAt() { return createdAt; }

    @Nullable public String getEditedAt() { return editedAt; }

    public boolean isMine() { return Boolean.TRUE.equals(mine); }
}
