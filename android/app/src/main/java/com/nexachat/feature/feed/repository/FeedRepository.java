package com.nexachat.feature.feed.repository;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import java.util.List;
/**
 * Public feed: posts, flat comments, post reactions, author profiles, and image/video uploads.
 * Every call is caller-scoped; the server filters blocked authors in both directions.
 */
public interface FeedRepository {

    /** Public author identity; never carries phone or email. */
    record Author(@Nullable String id, @Nullable String displayName, @Nullable String avatarUrl) { }

    /** Pairwise friendship reported by the author profile and friend-request routes. */
    enum Friendship { UNKNOWN, NONE, OUTGOING_PENDING, INCOMING_PENDING, FRIENDS, SELF }

    record AuthorProfile(
            @NonNull String userId,
            @Nullable String displayName,
            @Nullable String avatarUrl,
            @Nullable String bio,
            @Nullable String coverUrl,
            long postCount,
            @NonNull Friendship friendship) {
        public AuthorProfile(
                @NonNull String userId,
                @Nullable String displayName,
                @Nullable String avatarUrl,
                @Nullable String bio,
                @Nullable String coverUrl,
                long postCount) {
            this(userId, displayName, avatarUrl, bio, coverUrl, postCount, Friendship.UNKNOWN);
        }
    }

    record SocialConfig(boolean webEnabled, boolean videoUploadsEnabled, boolean mapsEnabled) { }

    record Image(@Nullable String url, int width, int height, @Nullable String mimeType) { }

    record Video(@Nullable String url, @Nullable String mimeType, @Nullable Integer durationMs) {
        public Video(@Nullable String url, @Nullable String mimeType) {
            this(url, mimeType, null);
        }
    }

    record Reaction(@NonNull String emoji, int count, boolean mine) { }

    record Post(
            @NonNull String id,
            @NonNull Author author,
            @Nullable String body,
            @Nullable Image image,
            @NonNull List<Image> images,
            @Nullable Video video,
            @Nullable String createdAt,
            @Nullable String editedAt,
            int commentCount,
            @NonNull List<Reaction> reactions,
            boolean mine,
            @Nullable String audience) {

        /** Compatibility constructor for payloads without a wire audience (legacy or tests). */
        public Post(
                @NonNull String id,
                @NonNull Author author,
                @Nullable String body,
                @Nullable Image image,
                @NonNull List<Image> images,
                @Nullable Video video,
                @Nullable String createdAt,
                @Nullable String editedAt,
                int commentCount,
                @NonNull List<Reaction> reactions,
                boolean mine) {
            this(id, author, body, image, images, video, createdAt, editedAt, commentCount,
                    reactions, mine, null);
        }

        public Post(
                @NonNull String id,
                @NonNull Author author,
                @Nullable String body,
                @Nullable Image image,
                @Nullable String createdAt,
                int commentCount,
                @NonNull List<Reaction> reactions,
                boolean mine) {
            this(id, author, body, image, image == null ? List.of() : List.of(image),
                    null, createdAt, null, commentCount, reactions, mine);
        }

        public Post(
                @NonNull String id,
                @NonNull Author author,
                @Nullable String body,
                @Nullable Image image,
                @Nullable Video video,
                @Nullable String createdAt,
                @Nullable String editedAt,
                int commentCount,
                @NonNull List<Reaction> reactions,
                boolean mine) {
            this(id, author, body, image, image == null ? List.of() : List.of(image),
                    video, createdAt, editedAt, commentCount, reactions, mine);
        }

        @NonNull
        public List<Image> resolvedImages() {
            if (images != null && !images.isEmpty()) {
                return images;
            }
            return image == null ? List.of() : List.of(image);
        }

        /** Copies the post with a new reaction tally while preserving every other field. */
        @NonNull
        public Post withReactions(@NonNull List<Reaction> nextReactions) {
            return new Post(id, author, body, image, images, video, createdAt, editedAt,
                    commentCount, nextReactions, mine, audience);
        }

        /** Copies the post with a new comment count while preserving every other field. */
        @NonNull
        public Post withCommentCount(int nextCommentCount) {
            return new Post(id, author, body, image, images, video, createdAt, editedAt,
                    nextCommentCount, reactions, mine, audience);
        }
    }

    record Comment(
            @NonNull String id,
            @NonNull String postId,
            @NonNull Author author,
            @Nullable String body,
            @Nullable String createdAt,
            @Nullable String editedAt,
            boolean mine,
            @Nullable String parentCommentId,
            @Nullable String parentAuthorName,
            @NonNull List<Reaction> reactions) {

        public Comment(String id, String postId, Author author, String body, String createdAt,
                       String editedAt, boolean mine) {
            this(id, postId, author, body, createdAt, editedAt, mine, null, null, List.of());
        }

        public Comment withReactions(List<Reaction> next) {
            return new Comment(id, postId, author, body, createdAt, editedAt, mine,
                    parentCommentId, parentAuthorName, List.copyOf(next));
        }

        public Comment(
                @NonNull String id,
                @NonNull String postId,
                @NonNull Author author,
                @Nullable String body,
                @Nullable String createdAt,
                boolean mine) {
            this(id, postId, author, body, createdAt, null, mine);
        }
    }

    /** One page of posts, newest first; {@code nextCursor} is null on the last page. */
    record PostPage(@NonNull List<Post> items, @Nullable String nextCursor) { }

    /** One page of comments, oldest first. */
    record CommentPage(@NonNull List<Comment> items, @Nullable String nextCursor) { }

    record UploadedImage(
            @NonNull String imageId,
            @Nullable String url,
            int width,
            int height,
            @Nullable String mimeType) { }

    record UploadedVideo(
            @NonNull String videoId,
            @Nullable String url,
            @Nullable String mimeType) { }

    default Single<PostPage> listPosts(int limit, @Nullable String cursor) {
        return listPosts(limit, cursor, null, null);
    }

    Single<PostPage> listPosts(
            int limit,
            @Nullable String cursor,
            @Nullable String authorId,
            @Nullable String q);

    Single<PostPage> listShortVideos(int limit, @Nullable String cursor);

    /**
     * Lists short videos; {@code followingOnly} restricts the feed to authors the caller
     * follows ({@code following=true} on the wire). The default keeps legacy implementations
     * compiling and refuses Following rather than silently returning the For You feed.
     */
    default Single<PostPage> listShortVideos(int limit, @Nullable String cursor, boolean followingOnly) {
        if (followingOnly) {
            return Single.error(new UnsupportedOperationException("Following short videos unsupported"));
        }
        return listShortVideos(limit, cursor);
    }

    Single<AuthorProfile> getAuthorProfile(@NonNull String authorId);

    /**
     * Sends (or retries) a pairwise friend request. Resolves to the honest relationship the
     * server reports: {@code OUTGOING_PENDING} on 204, {@code FRIENDS} on 409
     * {@code ALREADY_CONTACT}, and {@code INCOMING_PENDING} on 409
     * {@code FRIEND_REQUEST_PENDING}. Other failures keep the status and code in
     * {@link FeedApiException}.
     */
    Single<Friendship> requestFriend(@NonNull String userId);

    Single<Post> getPost(@NonNull String postId);

    default Single<Post> createPost(
            @Nullable String body, @Nullable String imageId, @NonNull String clientPostId) {
        return createPost(body, imageId, null, clientPostId);
    }

    /** {@code clientPostId} makes a retry return the row the server already stored. */
    Single<Post> createPost(
            @Nullable String body,
            @Nullable String imageId,
            @Nullable String videoId,
            @NonNull String clientPostId);

    default Single<Post> createPost(
            @Nullable String body,
            @Nullable String imageId,
            @Nullable List<String> imageIds,
            @Nullable String videoId,
            @NonNull String clientPostId) {
        if (imageIds != null && imageIds.size() > 1) {
            return Single.error(new UnsupportedOperationException("Multi-image upload unsupported"));
        }
        String singleId = imageId != null ? imageId : (imageIds != null && !imageIds.isEmpty() ? imageIds.get(0) : null);
        return createPost(body, singleId, videoId, clientPostId);
    }

    enum Audience { EVERYONE, FRIENDS, ONLY_ME }

    default Single<Post> publishPost(
            @Nullable String body, @Nullable String imageId, @Nullable List<String> imageIds,
            @Nullable String videoId, @NonNull String clientPostId, @NonNull Audience audience) {
        if (audience != Audience.EVERYONE) {
            return Single.error(new UnsupportedOperationException("Restricted posts unsupported"));
        }
        return createPost(body, imageId, imageIds, videoId, clientPostId);
    }

    Single<Post> editPost(@NonNull String postId, @NonNull String body);

    Completable deletePost(@NonNull String postId);

    record ReactionPeople(@NonNull List<Author> items, @Nullable String nextCursor) {}

    Single<ReactionPeople> reactionPeople(
            @NonNull String postId, @NonNull String emoji, @Nullable String cursor);

    /** Adds or removes the caller's reaction and returns the new tally. */
    Single<List<Reaction>> setReaction(@NonNull String postId, @NonNull String emoji, boolean active);

    Single<CommentPage> listComments(@NonNull String postId, int limit, @Nullable String cursor);

    default Single<Comment> addComment(String postId, String body, String clientCommentId) {
        return addComment(postId, body, clientCommentId, null);
    }

    Single<Comment> addComment(@NonNull String postId, @NonNull String body,
                               @NonNull String clientCommentId, @Nullable String parentCommentId);

    Single<List<Reaction>> setCommentReaction(String commentId, String emoji, boolean active);

    Single<Comment> editComment(@NonNull String commentId, @NonNull String body);

    Completable deleteComment(@NonNull String commentId);

    /** Uploads one picked image; the result is unbound until a post references it. */
    Single<UploadedImage> uploadImage(@NonNull Uri uri);

    default Single<UploadedImage> uploadImage(
            @NonNull Uri uri, @Nullable java.util.function.Consumer<Float> onProgress) {
        return uploadImage(uri);
    }

    default Single<UploadedVideo> uploadVideo(@NonNull Uri uri) {
        return Single.error(new UnsupportedOperationException());
    }

    /** Uploads one picked MP4 video with determinate 0f..1f progress updates. */
    default Single<UploadedVideo> uploadVideo(
            @NonNull Uri uri, @Nullable java.util.function.Consumer<Float> onProgress) {
        return uploadVideo(uri);
    }

    Single<SocialConfig> getSocialConfig();
}
