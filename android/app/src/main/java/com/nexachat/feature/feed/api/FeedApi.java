package com.nexachat.feature.feed.api;

import androidx.annotation.Nullable;
import com.nexachat.core.network.dto.FeedMediaFinalizeDto;
import com.nexachat.core.network.dto.FinalizeUploadRequest;
import com.nexachat.core.network.dto.PresignUploadRequest;
import com.nexachat.core.network.dto.PresignUploadResponse;
import com.nexachat.feature.feed.dto.FeedAuthorProfileDto;
import com.nexachat.feature.feed.dto.FeedCommentDto;
import com.nexachat.feature.feed.dto.FeedCommentPageDto;
import com.nexachat.feature.feed.dto.FeedImageUploadDto;
import com.nexachat.feature.feed.dto.FeedPostDto;
import com.nexachat.feature.feed.dto.FeedPostPageDto;
import com.nexachat.feature.feed.dto.FeedReactionPeopleDto;
import com.nexachat.feature.feed.dto.FeedReactionsDto;
import com.nexachat.feature.feed.dto.FeedSocialConfigDto;
import com.nexachat.feature.feed.dto.FeedVideoUploadDto;
import okhttp3.MultipartBody;
import okhttp3.ResponseBody;
import retrofit2.Call;
import retrofit2.http.Body;
import retrofit2.http.DELETE;
import retrofit2.http.GET;
import retrofit2.http.Multipart;
import retrofit2.http.PATCH;
import retrofit2.http.POST;
import retrofit2.http.PUT;
import retrofit2.http.Part;
import retrofit2.http.Path;
import retrofit2.http.Query;
import com.nexachat.feature.feed.dto.FeedCreateCommentRequest;
import com.nexachat.feature.feed.dto.FeedCreatePostRequest;
import com.nexachat.feature.feed.dto.FeedEditCommentRequest;
import com.nexachat.feature.feed.dto.FeedEditPostRequest;
/**
 * Authenticated Retrofit contract for the public feed. Every call goes through the auth
 * interceptor; the server decides visibility (blocked authors are filtered server-side).
 */
public interface FeedApi {

    @GET("api/v1/feed/posts")
    Call<FeedPostPageDto> listPosts(
            @Query("limit") int limit,
            @Query("cursor") @Nullable String cursor,
            @Query("authorId") @Nullable String authorId,
            @Query("q") @Nullable String q);

    @GET("api/v1/feed/posts?media=SHORT_VIDEO")
    Call<FeedPostPageDto> listShortVideos(
            @Query("limit") int limit,
            @Query("cursor") @Nullable String cursor,
            @Query("following") @Nullable Boolean following);

    @GET("api/v1/feed/authors/{id}")
    Call<FeedAuthorProfileDto> getAuthorProfile(@Path("id") String authorId);

    @POST("api/v1/friends/{userId}/request")
    Call<Void> requestFriend(@Path("userId") String userId);

    @POST("api/v1/feed/posts")
    Call<FeedPostDto> createPost(@Body FeedCreatePostRequest body);

    @POST("api/v1/feed/posts/restricted")
    Call<FeedPostDto> createRestrictedPost(@Body FeedCreatePostRequest body);

    @GET("api/v1/feed/posts/{id}")
    Call<FeedPostDto> getPost(@Path("id") String postId);

    @PATCH("api/v1/feed/posts/{id}")
    Call<FeedPostDto> editPost(
            @Path("id") String postId, @Body FeedEditPostRequest body);

    @DELETE("api/v1/feed/posts/{id}")
    Call<ResponseBody> deletePost(@Path("id") String postId);

    @GET("api/v1/feed/posts/{id}/reactions/{emoji}")
    Call<FeedReactionPeopleDto> reactionPeople(
            @Path("id") String postId, @Path("emoji") String emoji,
            @Query("limit") int limit, @Query("cursor") @Nullable String cursor);

    @PUT("api/v1/feed/comments/{id}/reactions/{emoji}")
    Call<FeedReactionsDto> addCommentReaction(
            @retrofit2.http.Tag com.nexachat.core.network.client.SessionBoundRequest session, @Path("id") String commentId, @Path("emoji") String emoji);

    @DELETE("api/v1/feed/comments/{id}/reactions/{emoji}")
    Call<FeedReactionsDto> removeCommentReaction(
            @retrofit2.http.Tag com.nexachat.core.network.client.SessionBoundRequest session, @Path("id") String commentId, @Path("emoji") String emoji);

    @PUT("api/v1/feed/posts/{id}/reactions/{emoji}")
    Call<FeedReactionsDto> addReaction(
            @Path("id") String postId, @Path("emoji") String emoji);

    @DELETE("api/v1/feed/posts/{id}/reactions/{emoji}")
    Call<FeedReactionsDto> removeReaction(
            @Path("id") String postId, @Path("emoji") String emoji);

    @GET("api/v1/feed/posts/{id}/comments")
    Call<FeedCommentPageDto> listComments(
            @Path("id") String postId,
            @Query("limit") int limit,
            @Query("cursor") @Nullable String cursor);

    @POST("api/v1/feed/posts/{id}/comments")
    Call<FeedCommentDto> createComment(
            @retrofit2.http.Tag com.nexachat.core.network.client.SessionBoundRequest session,
            @Path("id") String postId, @Body FeedCreateCommentRequest body);

    @PATCH("api/v1/feed/comments/{id}")
    Call<FeedCommentDto> editComment(
            @Path("id") String commentId, @Body FeedEditCommentRequest body);

    @DELETE("api/v1/feed/comments/{id}")
    Call<ResponseBody> deleteComment(@Path("id") String commentId);

    @Multipart
    @POST("api/v1/feed/images")
    Call<FeedImageUploadDto> uploadImage(@Part MultipartBody.Part file);

    @Multipart
    @POST("api/v1/feed/videos")
    Call<FeedVideoUploadDto> uploadVideo(@Part MultipartBody.Part file);

    @POST("api/v1/feed/media/presign")
    Call<PresignUploadResponse> presignMedia(@Body PresignUploadRequest body);

    @POST("api/v1/feed/media/{id}/finalize")
    Call<FeedMediaFinalizeDto> finalizeMedia(
            @Path("id") String uploadId,
            @Body FinalizeUploadRequest body);

    @GET("api/social/v1/config")
    Call<FeedSocialConfigDto> getSocialConfig();
}
