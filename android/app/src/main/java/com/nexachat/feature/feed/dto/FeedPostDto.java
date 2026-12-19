package com.nexachat.feature.feed.dto;

import androidx.annotation.Nullable;
import java.util.List;

/** One public post. {@code mine} is the server's answer for the caller. */
public final class FeedPostDto {
    @Nullable private final String id;
    @Nullable private final FeedAuthorDto author;
    @Nullable private final String body;
    @Nullable private final FeedImageRefDto image;
    @Nullable private final List<FeedImageRefDto> images;
    @Nullable private final FeedVideoRefDto video;
    @Nullable private final String createdAt;
    @Nullable private final String editedAt;
    @Nullable private final Integer commentCount;
    @Nullable private final List<FeedReactionDto> reactions;
    @Nullable private final Boolean mine;
    /** EVERYONE, FRIENDS, or ONLY_ME; null on payloads from a server before V80. */
    @Nullable private final String audience;

    public FeedPostDto() {
        this(null, null, null, null, null, null, null, null, null, null, null);
    }

    public FeedPostDto(
            @Nullable String id,
            @Nullable FeedAuthorDto author,
            @Nullable String body,
            @Nullable FeedImageRefDto image,
            @Nullable String createdAt,
            @Nullable Integer commentCount,
            @Nullable List<FeedReactionDto> reactions,
            @Nullable Boolean mine) {
        this(id, author, body, image, null, null, createdAt, null, commentCount, reactions, mine);
    }

    public FeedPostDto(
            @Nullable String id,
            @Nullable FeedAuthorDto author,
            @Nullable String body,
            @Nullable FeedImageRefDto image,
            @Nullable FeedVideoRefDto video,
            @Nullable String createdAt,
            @Nullable String editedAt,
            @Nullable Integer commentCount,
            @Nullable List<FeedReactionDto> reactions,
            @Nullable Boolean mine) {
        this(id, author, body, image, null, video, createdAt, editedAt, commentCount, reactions, mine);
    }

    public FeedPostDto(
            @Nullable String id,
            @Nullable FeedAuthorDto author,
            @Nullable String body,
            @Nullable FeedImageRefDto image,
            @Nullable List<FeedImageRefDto> images,
            @Nullable FeedVideoRefDto video,
            @Nullable String createdAt,
            @Nullable String editedAt,
            @Nullable Integer commentCount,
            @Nullable List<FeedReactionDto> reactions,
            @Nullable Boolean mine) {
        this(id, author, body, image, images, video, createdAt, editedAt, commentCount, reactions, mine, null);
    }

    public FeedPostDto(
            @Nullable String id,
            @Nullable FeedAuthorDto author,
            @Nullable String body,
            @Nullable FeedImageRefDto image,
            @Nullable List<FeedImageRefDto> images,
            @Nullable FeedVideoRefDto video,
            @Nullable String createdAt,
            @Nullable String editedAt,
            @Nullable Integer commentCount,
            @Nullable List<FeedReactionDto> reactions,
            @Nullable Boolean mine,
            @Nullable String audience) {
        this.id = id;
        this.author = author;
        this.body = body;
        this.image = image;
        this.images = images;
        this.video = video;
        this.createdAt = createdAt;
        this.editedAt = editedAt;
        this.commentCount = commentCount;
        this.reactions = reactions;
        this.mine = mine;
        this.audience = audience;
    }

    @Nullable public String getId() { return id; }

    @Nullable public FeedAuthorDto getAuthor() { return author; }

    @Nullable public String getBody() { return body; }

    @Nullable public FeedImageRefDto getImage() { return image; }

    public List<FeedImageRefDto> getImages() {
        return images == null ? List.of() : images;
    }

    @Nullable public FeedVideoRefDto getVideo() { return video; }

    @Nullable public String getCreatedAt() { return createdAt; }

    @Nullable public String getEditedAt() { return editedAt; }

    public int resolvedCommentCount() {
        return commentCount == null ? 0 : Math.max(0, commentCount);
    }

    public List<FeedReactionDto> getReactions() {
        return reactions == null ? List.of() : reactions;
    }

    public boolean isMine() { return Boolean.TRUE.equals(mine); }

    /** EVERYONE, FRIENDS, or ONLY_ME; null or blank when the payload predates V80. */
    @Nullable public String getAudience() {
        return audience == null || audience.isBlank() ? null : audience;
    }
}
