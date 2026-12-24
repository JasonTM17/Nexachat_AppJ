package com.nexachat.feature.feed;

import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.subjects.CompletableSubject;
import io.reactivex.rxjava3.subjects.SingleSubject;
import java.util.ArrayList;
import java.util.List;
import com.nexachat.feature.feed.repository.FeedRepository;
/** Hand-driven {@link FeedRepository}: every call returns a subject the test completes. */
public final class FakeFeedRepository implements FeedRepository {

    public final List<SingleSubject<PostPage>> listPostsCalls = new ArrayList<>();
    public final List<String> listPostsCursors = new ArrayList<>();
    public final List<String> listPostsAuthorIds = new ArrayList<>();
    public final List<String> listPostsQueries = new ArrayList<>();
    public final List<SingleSubject<AuthorProfile>> getAuthorProfileCalls = new ArrayList<>();
    public final List<SingleSubject<Friendship>> requestFriendCalls = new ArrayList<>();
    public final List<String> requestFriendIds = new ArrayList<>();
    public final List<SingleSubject<Post>> getPostCalls = new ArrayList<>();
    public final List<SingleSubject<Post>> createPostCalls = new ArrayList<>();
    public final List<String> createPostBodies = new ArrayList<>();
    public final List<String> createPostImageIds = new ArrayList<>();
    public final List<String> createPostVideoIds = new ArrayList<>();
    public final List<String> createPostClientIds = new ArrayList<>();
    public final List<SingleSubject<Post>> editPostCalls = new ArrayList<>();
    public final List<String> editPostIds = new ArrayList<>();
    public final List<String> editPostBodies = new ArrayList<>();
    public final List<CompletableSubject> deletePostCalls = new ArrayList<>();
    public final List<SingleSubject<List<Reaction>>> setReactionCalls = new ArrayList<>();
    public final List<String> setReactionEmoji = new ArrayList<>();
    public final List<Boolean> setReactionActive = new ArrayList<>();
    public final List<SingleSubject<CommentPage>> listCommentsCalls = new ArrayList<>();
    public final List<String> listCommentsCursors = new ArrayList<>();
    public final List<SingleSubject<Comment>> addCommentCalls = new ArrayList<>();
    public final List<String> parents = new ArrayList<>();
    public final List<SingleSubject<List<Reaction>>> commentReactions = new ArrayList<>();
    public final List<String> addCommentBodies = new ArrayList<>();
    public final List<String> addCommentClientIds = new ArrayList<>();
    public final List<SingleSubject<Comment>> editCommentCalls = new ArrayList<>();
    public final List<String> editCommentIds = new ArrayList<>();
    public final List<String> editCommentBodies = new ArrayList<>();
    public final List<CompletableSubject> deleteCommentCalls = new ArrayList<>();
    public final List<SingleSubject<UploadedImage>> uploadImageCalls = new ArrayList<>();
    public final List<SingleSubject<UploadedVideo>> uploadVideoCalls = new ArrayList<>();
    public final List<SingleSubject<SocialConfig>> getSocialConfigCalls = new ArrayList<>();

    @Override
    public Single<PostPage> listPosts(
            int limit,
            @Nullable String cursor,
            @Nullable String authorId,
            @Nullable String q) {
        SingleSubject<PostPage> call = SingleSubject.create();
        listPostsCalls.add(call);
        listPostsCursors.add(cursor);
        listPostsAuthorIds.add(authorId);
        listPostsQueries.add(q);
        return call;
    }

    public final List<String> listShortVideoCursors = new ArrayList<>();
    public final List<Boolean> listShortVideoFollowing = new ArrayList<>();

    @Override
    public Single<PostPage> listShortVideos(int limit, @Nullable String cursor) {
        return listShortVideos(limit, cursor, false);
    }

    @Override
    public Single<PostPage> listShortVideos(int limit, @Nullable String cursor, boolean followingOnly) {
        listShortVideoCursors.add(cursor);
        listShortVideoFollowing.add(followingOnly);
        return listPosts(limit, cursor, null, null);
    }

    @Override
    public Single<AuthorProfile> getAuthorProfile(@NonNull String authorId) {
        SingleSubject<AuthorProfile> call = SingleSubject.create();
        getAuthorProfileCalls.add(call);
        return call;
    }

    @Override
    public Single<Friendship> requestFriend(@NonNull String userId) {
        SingleSubject<Friendship> call = SingleSubject.create();
        requestFriendCalls.add(call);
        requestFriendIds.add(userId);
        return call;
    }

    @Override
    public Single<Post> getPost(@NonNull String postId) {
        SingleSubject<Post> call = SingleSubject.create();
        getPostCalls.add(call);
        return call;
    }

    @Override
    public Single<Post> createPost(
            @Nullable String body,
            @Nullable String imageId,
            @Nullable String videoId,
            @NonNull String clientPostId) {
        SingleSubject<Post> call = SingleSubject.create();
        createPostCalls.add(call);
        createPostBodies.add(body);
        createPostImageIds.add(imageId);
        createPostVideoIds.add(videoId);
        createPostClientIds.add(clientPostId);
        return call;
    }

    public final List<Audience> audiences = new ArrayList<>();

    @Override
    public Single<Post> publishPost(
            @Nullable String body, @Nullable String imageId, @Nullable List<String> imageIds,
            @Nullable String videoId, @NonNull String clientPostId, @NonNull Audience audience) {
        audiences.add(audience);
        return createPost(body, imageId, imageIds, videoId, clientPostId);
    }

    @Override
    public Single<Post> editPost(@NonNull String postId, @NonNull String body) {
        SingleSubject<Post> call = SingleSubject.create();
        editPostCalls.add(call);
        editPostIds.add(postId);
        editPostBodies.add(body);
        return call;
    }

    @Override
    public Completable deletePost(@NonNull String postId) {
        CompletableSubject call = CompletableSubject.create();
        deletePostCalls.add(call);
        return call;
    }

    @Override
    public Single<List<Reaction>> setReaction(
            @NonNull String postId, @NonNull String emoji, boolean active) {
        SingleSubject<List<Reaction>> call = SingleSubject.create();
        setReactionCalls.add(call);
        setReactionEmoji.add(emoji);
        setReactionActive.add(active);
        return call;
    }

    @Override
    public Single<ReactionPeople> reactionPeople(
            @NonNull String postId, @NonNull String emoji, @Nullable String cursor) {
        return Single.just(new ReactionPeople(List.of(), null));
    }

    @Override
    public Single<CommentPage> listComments(
            @NonNull String postId, int limit, @Nullable String cursor) {
        SingleSubject<CommentPage> call = SingleSubject.create();
        listCommentsCalls.add(call);
        listCommentsCursors.add(cursor);
        return call;
    }

    @Override
    public Single<List<Reaction>> setCommentReaction(String id, String emoji, boolean active) {
        var call = SingleSubject.<List<Reaction>>create();
        commentReactions.add(call);
        return call;
    }

    @Override
    public Single<Comment> addComment(
            @NonNull String postId, @NonNull String body, @NonNull String clientCommentId, String parent) {
        parents.add(parent);
        SingleSubject<Comment> call = SingleSubject.create();
        addCommentCalls.add(call);
        addCommentBodies.add(body);
        addCommentClientIds.add(clientCommentId);
        return call;
    }

    @Override
    public Single<Comment> editComment(@NonNull String commentId, @NonNull String body) {
        SingleSubject<Comment> call = SingleSubject.create();
        editCommentCalls.add(call);
        editCommentIds.add(commentId);
        editCommentBodies.add(body);
        return call;
    }

    @Override
    public Completable deleteComment(@NonNull String commentId) {
        CompletableSubject call = CompletableSubject.create();
        deleteCommentCalls.add(call);
        return call;
    }

    @Override
    public Single<UploadedImage> uploadImage(@NonNull Uri uri) {
        SingleSubject<UploadedImage> call = SingleSubject.create();
        uploadImageCalls.add(call);
        return call;
    }

    @Override
    public Single<UploadedVideo> uploadVideo(@NonNull Uri uri) {
        SingleSubject<UploadedVideo> call = SingleSubject.create();
        uploadVideoCalls.add(call);
        return call;
    }

    @Override
    public Single<SocialConfig> getSocialConfig() {
        SingleSubject<SocialConfig> call = SingleSubject.create();
        getSocialConfigCalls.add(call);
        return call;
    }
}
