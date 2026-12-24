package com.nexachat.feature.feed.repository;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import com.nexachat.core.media.ImageCompressor;
import com.nexachat.core.media.UploadVideoFixture;
import com.nexachat.core.media.VideoCompressor;
import com.nexachat.core.network.client.PresignDirectUploader;
import com.nexachat.core.network.dto.FeedMediaFinalizeDto;
import com.nexachat.core.network.dto.FinalizeUploadRequest;
import com.nexachat.core.network.dto.PresignUploadRequest;
import com.nexachat.core.network.dto.PresignUploadResponse;
import com.nexachat.data.support.SessionOperationTracker;
import com.nexachat.feature.feed.dto.FeedAuthorProfileDto;
import com.nexachat.feature.feed.dto.FeedCommentDto;
import com.nexachat.feature.feed.dto.FeedCommentPageDto;
import com.nexachat.feature.feed.dto.FeedImageUploadDto;
import com.nexachat.feature.feed.dto.FeedPostDto;
import com.nexachat.feature.feed.dto.FeedPostPageDto;
import com.nexachat.feature.feed.dto.FeedReactionDto;
import com.nexachat.feature.feed.dto.FeedReactionPeopleDto;
import com.nexachat.feature.feed.dto.FeedReactionsDto;
import com.nexachat.feature.feed.dto.FeedSocialConfigDto;
import com.nexachat.feature.feed.dto.FeedVideoUploadDto;
import com.squareup.moshi.Moshi;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.ResponseBody;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import retrofit2.Call;
import retrofit2.Response;
import com.nexachat.feature.feed.api.FeedApi;
import com.nexachat.feature.feed.dto.FeedCreateCommentRequest;
import com.nexachat.feature.feed.dto.FeedCreatePostRequest;
import com.nexachat.feature.feed.model.FeedApiException;
import com.nexachat.feature.feed.model.FeedFriendRules;
import com.nexachat.feature.feed.model.FeedRules;
public final class RetrofitFeedRepositoryTest {

    private static final String POST_JSON = "{\"id\":\"post-1\",\"author\":{\"id\":\"author-1\","
            + "\"displayName\":\"An\",\"avatarUrl\":\"https://cdn/a.jpg\"},\"body\":\"hello\","
            + "\"image\":{\"url\":\"https://cdn/p.jpg\",\"width\":800,\"height\":600,"
            + "\"mimeType\":\"image/jpeg\"},\"video\":{\"url\":\"/api/v1/feed/videos/v-1\","
            + "\"mimeType\":\"video/mp4\"},\"createdAt\":\"2026-02-25T05:33:20Z\","
            + "\"editedAt\":\"2026-02-25T05:40:00Z\","
            + "\"commentCount\":3,\"reactions\":[{\"emoji\":\"\\uD83D\\uDC4D\",\"count\":4,"
            + "\"mine\":true},{\"emoji\":\"\\u2764\\uFE0F\",\"count\":0,\"mine\":false}],"
            + "\"mine\":true}";

    private FeedApi api;
    private final com.nexachat.core.network.client.TokenRefresher sessions =
            mock(com.nexachat.core.network.client.TokenRefresher.class);
    private ContentResolver resolver;
    private ImageCompressor compressor;
    private RetrofitFeedRepository repository;

    @Before public void setUp() {
        api = mock(FeedApi.class);
        when(sessions.sessionEpoch()).thenReturn(7L);
        when(sessions.isSessionCurrent(7L)).thenReturn(true);
        Context context = mock(Context.class);
        resolver = mock(ContentResolver.class);
        compressor = mock(ImageCompressor.class);
        when(context.getApplicationContext()).thenReturn(context);
        when(context.getContentResolver()).thenReturn(resolver);
        repository = new RetrofitFeedRepository(
                api, context, compressor, new SessionOperationTracker(), sessions);
    }

    @Test public void reactionPeopleReadProfilesAndCursorWithoutChangingMyReaction() throws Exception {
        FeedReactionPeopleDto page = new Moshi.Builder().build().adapter(FeedReactionPeopleDto.class)
                .fromJson("""
                        {"items":[{"id":"u1","displayName":"An","avatarUrl":"/a"},{}],"nextCursor":"u1"}
                        """);
        Call<FeedReactionPeopleDto> call = success(page);
        when(api.reactionPeople("post", "❤️", 20, "previous")).thenReturn(call);
        FeedRepository.ReactionPeople people = repository.reactionPeople("post", "❤️", "previous").blockingGet();
        assertEquals(List.of(new FeedRepository.Author("u1", "An", "/a")), people.items());
        assertEquals("u1", people.nextCursor());
        verify(api, never()).addReaction(anyString(), anyString());
        verify(api, never()).removeReaction(anyString(), anyString());
    }

    @Test public void listPostsMapsRowsAndKeepsTheCursor() {
        FeedPostPageDto page = new FeedPostPageDto(
                List.of(postDto("post-1"), postDto(null), postDto("post-2")), "cursor-1");
        Call<FeedPostPageDto> call = success(page);
        when(api.listPosts(20, null, null, null)).thenReturn(call);

        FeedRepository.PostPage result = repository.listPosts(20, null).blockingGet();

        assertEquals(List.of("post-1", "post-2"),
                result.items().stream().map(FeedRepository.Post::id).toList());
        assertEquals("cursor-1", result.nextCursor());
    }

    @Test public void listPostsForwardsAuthorIdAndTrimmedQuery() {
        FeedPostPageDto page = new FeedPostPageDto(List.of(postDto("post-1")), null);
        Call<FeedPostPageDto> call = success(page);
        when(api.listPosts(20, "c-1", "author-2", "xin chào")).thenReturn(call);

        FeedRepository.PostPage result =
                repository.listPosts(20, "c-1", "author-2", "  xin chào  ").blockingGet();

        assertEquals(1, result.items().size());
        verify(api).listPosts(20, "c-1", "author-2", "xin chào");
    }

    @Test public void getAuthorProfileMapsFields() {
        Call<FeedAuthorProfileDto> call = success(
                new FeedAuthorProfileDto("u-1", "An", "/avatars/1.jpg", 7L));
        when(api.getAuthorProfile("u-1")).thenReturn(call);

        FeedRepository.AuthorProfile profile = repository.getAuthorProfile("u-1").blockingGet();

        assertEquals("u-1", profile.userId());
        assertEquals("An", profile.displayName());
        assertEquals("/avatars/1.jpg", profile.avatarUrl());
        assertEquals(7L, profile.postCount());
    }

    @Test public void getAuthorProfileMapsFriendshipFromWirePayload() throws Exception {
        var adapter = new Moshi.Builder().build().adapter(FeedAuthorProfileDto.class);
        for (String status : new String[] {
                "NONE", "OUTGOING_PENDING", "INCOMING_PENDING", "FRIENDS", "SELF"}) {
            FeedAuthorProfileDto dto = adapter.fromJson(
                    "{\"userId\":\"u-1\",\"displayName\":\"An\",\"postCount\":2,"
                            + "\"friendshipStatus\":\"" + status + "\"}");
            Call<FeedAuthorProfileDto> call = success(dto);
            when(api.getAuthorProfile("u-1")).thenReturn(call);
            assertEquals(FeedRepository.Friendship.valueOf(status),
                    repository.getAuthorProfile("u-1").blockingGet().friendship());
        }
        FeedAuthorProfileDto legacy = adapter.fromJson("{\"userId\":\"u-1\"}");
        Call<FeedAuthorProfileDto> legacyCall = success(legacy);
        when(api.getAuthorProfile("u-1")).thenReturn(legacyCall);
        assertEquals(FeedRepository.Friendship.UNKNOWN,
                repository.getAuthorProfile("u-1").blockingGet().friendship());
    }

    @Test public void requestFriendMaps204AndBoth409States() {
        Call<Void> created = emptyVoidSuccess();
        when(api.requestFriend("peer")).thenReturn(created);
        assertEquals(FeedRepository.Friendship.OUTGOING_PENDING,
                repository.requestFriend(" peer ").blockingGet());
        verify(api).requestFriend("peer");

        Call<Void> friends = failure(409, "ALREADY_CONTACT");
        when(api.requestFriend("friend")).thenReturn(friends);
        assertEquals(FeedRepository.Friendship.FRIENDS,
                repository.requestFriend("friend").blockingGet());

        Call<Void> incoming = failure(409, "FRIEND_REQUEST_PENDING");
        when(api.requestFriend("pending")).thenReturn(incoming);
        assertEquals(FeedRepository.Friendship.INCOMING_PENDING,
                repository.requestFriend("pending").blockingGet());
    }

    @Test public void requestFriendKeepsErrorsForHonestFeedback() throws Exception {
        Call<Void> limitedCall = failure(429, "RATE_LIMITED");
        when(api.requestFriend("limited")).thenReturn(limitedCall);
        FeedApiException limited = requestFailure("limited");
        assertEquals(429, limited.getStatus());
        assertEquals("RATE_LIMITED", limited.getCode());
        assertEquals(FeedFriendRules.Failure.RATE_LIMITED, FeedFriendRules.failureFor(limited));

        Call<Void> blockedCall = failure(404, "USER_NOT_FOUND");
        when(api.requestFriend("blocked")).thenReturn(blockedCall);
        FeedApiException blocked = requestFailure("blocked");
        assertEquals(404, blocked.getStatus());
        assertEquals("USER_NOT_FOUND", blocked.getCode());
        assertEquals(FeedFriendRules.Failure.UNAVAILABLE, FeedFriendRules.failureFor(blocked));

        Call<Void> serverCall = failure(500, "INTERNAL_ERROR");
        when(api.requestFriend("server")).thenReturn(serverCall);
        assertEquals(FeedFriendRules.Failure.GENERIC, FeedFriendRules.failureFor(requestFailure("server")));

        Call<Void> offline = mock(Call.class);
        when(offline.execute()).thenThrow(new IOException("offline"));
        when(api.requestFriend("offline")).thenReturn(offline);
        try {
            repository.requestFriend("offline").blockingGet();
            fail("expected a transport failure");
        } catch (Throwable failure) {
            Throwable cause = failure instanceof RuntimeException && failure.getCause() != null
                    ? failure.getCause() : failure;
            assertTrue(String.valueOf(cause), cause instanceof IOException);
            assertEquals(FeedFriendRules.Failure.GENERIC, FeedFriendRules.failureFor(cause));
        }
    }

    @Test public void requestFriendRejectsABlankUserIdBeforeTouchingTheApi() {
        FeedApiException blank = requestFailure("  ");
        assertEquals(400, blank.getStatus());
        assertEquals("VALIDATION_FAILED", blank.getCode());
        verify(api, never()).requestFriend(anyString());
    }

    @Test public void getPostMapsAuthorImageVideoEditedAtAndNonZeroReactions() {
        Call<FeedPostDto> call = success(parsePost(POST_JSON));
        when(api.getPost("post-1")).thenReturn(call);

        FeedRepository.Post post = repository.getPost("post-1").blockingGet();

        assertEquals("post-1", post.id());
        assertEquals("An", post.author().displayName());
        assertEquals("https://cdn/a.jpg", post.author().avatarUrl());
        assertEquals("hello", post.body());
        assertEquals("https://cdn/p.jpg", post.image().url());
        assertEquals(800, post.image().width());
        assertEquals("/api/v1/feed/videos/v-1", post.video().url());
        assertEquals("video/mp4", post.video().mimeType());
        assertEquals("2026-02-25T05:40:00Z", post.editedAt());
        assertEquals(3, post.commentCount());
        assertTrue(post.mine());
        assertEquals(List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 4, true)),
                post.reactions());
    }

    @Test public void aPostWithoutAnImageMapsToNull() {
        Call<FeedPostDto> call = success(parsePost("{\"id\":\"post-1\",\"body\":\"hello\"}"));
        when(api.getPost("post-1")).thenReturn(call);

        FeedRepository.Post post = repository.getPost("post-1").blockingGet();

        assertNull(post.image());
        assertNull(post.video());
        assertNull(post.editedAt());
        assertNull(post.author().id());
        assertNull(post.audience());
        assertTrue(post.reactions().isEmpty());
    }

    @Test public void restrictedPostAudienceParsesFromTheWirePayload() throws Exception {
        var adapter = new Moshi.Builder().build().adapter(FeedPostDto.class);
        for (String audience : new String[] {"EVERYONE", "FRIENDS", "ONLY_ME"}) {
            FeedPostDto dto = adapter.fromJson(
                    "{\"id\":\"post-1\",\"body\":\"hello\",\"audience\":\"" + audience + "\"}");
            assertEquals(audience, dto.getAudience());
            Call<FeedPostDto> call = success(dto);
            when(api.getPost("post-1")).thenReturn(call);
            assertEquals(audience, repository.getPost("post-1").blockingGet().audience());
        }
        assertNull(adapter.fromJson("{\"id\":\"post-2\",\"body\":\"legacy\"}").getAudience());
        assertEquals(null, adapter.fromJson("{\"id\":\"post-3\",\"audience\":\"  \"}").getAudience());
    }

    @Test public void postDtoOverloadKeepsAudienceForCallersThatPassIt() {
        FeedPostDto dto = new FeedPostDto(
                "post-1", null, "hello", null, null, null, null, null, 0, List.of(), true, "FRIENDS");
        assertEquals("FRIENDS", dto.getAudience());
        Call<FeedPostDto> call = success(dto);
        when(api.getPost("post-1")).thenReturn(call);
        assertEquals("FRIENDS", repository.getPost("post-1").blockingGet().audience());
    }

    @Test public void privatePostNeverUsesTheLegacyPublicRoute() {
        Call<FeedPostDto> call = success(postDto("mine"));
        when(api.createRestrictedPost(any())).thenReturn(call);
        repository.publishPost("only me", null, null, "clip", "draft", FeedRepository.Audience.ONLY_ME)
                .test().awaitDone(10, java.util.concurrent.TimeUnit.SECONDS)
                .assertComplete().assertNoErrors().assertValueCount(1);
        ArgumentCaptor<FeedCreatePostRequest> sent = ArgumentCaptor.forClass(FeedCreatePostRequest.class);
        verify(api).createRestrictedPost(sent.capture());
        verify(api, never()).createPost(any());
        String wire = json(sent.getValue());
        assertTrue(wire, wire.contains("\"audience\":\"ONLY_ME\""));
        assertTrue(wire, wire.contains("\"videoId\":\"clip\""));
    }

    @Test public void createPostSendsTheDraftUnchanged() {
        Call<FeedPostDto> call = success(postDto("post-1"));
        when(api.createPost(any())).thenReturn(call);

        FeedRepository.Post post = repository
                .createPost("hello", "image-1", "client-1").blockingGet();

        assertEquals("post-1", post.id());
        ArgumentCaptor<FeedCreatePostRequest> sent =
                ArgumentCaptor.forClass(FeedCreatePostRequest.class);
        verify(api).createPost(sent.capture());
        String wire = json(sent.getValue());
        assertTrue(wire, wire.contains("\"body\":\"hello\""));
        assertTrue(wire, wire.contains("\"imageId\":\"image-1\""));
        assertTrue(wire, wire.contains("\"clientPostId\":\"client-1\""));
    }

    @Test public void createPostWithVideoIdSendsVideoIdField() {
        Call<FeedPostDto> call = success(postDto("post-1"));
        when(api.createPost(any())).thenReturn(call);

        repository.createPost("caption", null, "video-1", "client-2").ignoreElement().blockingAwait();

        ArgumentCaptor<FeedCreatePostRequest> sent =
                ArgumentCaptor.forClass(FeedCreatePostRequest.class);
        verify(api).createPost(sent.capture());
        String wire = json(sent.getValue());
        assertTrue(wire, wire.contains("\"body\":\"caption\""));
        assertTrue(wire, wire.contains("\"videoId\":\"video-1\""));
        assertTrue(wire, wire.contains("\"clientPostId\":\"client-2\""));
    }

    @Test public void editPostAndEditCommentMapEditedAt() {
        FeedPostDto editedPost = new FeedPostDto(
                "post-1", null, "updated", null, null,
                "2026-02-25T05:33:20Z", "2026-02-25T05:35:00Z", 0, List.of(), true);
        Call<FeedPostDto> postCall = success(editedPost);
        when(api.editPost(eq("post-1"), any())).thenReturn(postCall);

        FeedRepository.Post postResult = repository.editPost("post-1", "updated").blockingGet();
        assertEquals("updated", postResult.body());
        assertEquals("2026-02-25T05:35:00Z", postResult.editedAt());

        FeedCommentDto editedComment = new FeedCommentDto(
                "c-1", "post-1", null, "updated c",
                "2026-02-25T05:34:00Z", "2026-02-25T05:36:00Z", true);
        Call<FeedCommentDto> commentCall = success(editedComment);
        when(api.editComment(eq("c-1"), any())).thenReturn(commentCall);

        FeedRepository.Comment commentResult =
                repository.editComment("c-1", "updated c").blockingGet();
        assertEquals("updated c", commentResult.body());
        assertEquals("2026-02-25T05:36:00Z", commentResult.editedAt());
    }

    @Test public void getSocialConfigMapsFlags() {
        Call<FeedSocialConfigDto> call = success(new FeedSocialConfigDto(true, false, true));
        when(api.getSocialConfig()).thenReturn(call);

        FeedRepository.SocialConfig config = repository.getSocialConfig().blockingGet();

        assertTrue(config.webEnabled());
        assertFalse(config.videoUploadsEnabled());
        assertTrue(config.mapsEnabled());
    }

    @Test public void uploadVideoValidatesMp4HeaderAndUploads() throws Exception {
        Uri uri = mock(Uri.class);
        byte[] ftypMp4 = new byte[]{0, 0, 0, 20, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'};
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(ftypMp4));
        when(resolver.getType(uri)).thenReturn("video/mp4");
        Call<FeedVideoUploadDto> call = success(
                new FeedVideoUploadDto("video-1", "/api/v1/feed/videos/video-1", "video/mp4"));
        when(api.uploadVideo(any())).thenReturn(call);

        FeedRepository.UploadedVideo uploaded = repository.uploadVideo(uri).blockingGet();

        assertEquals("video-1", uploaded.videoId());
        assertEquals("/api/v1/feed/videos/video-1", uploaded.url());
        assertEquals("video/mp4", uploaded.mimeType());
    }

    @Test public void feedAcceptsTheWebLimitOf25MiB() throws Exception {
        Uri uri = mock(Uri.class);
        byte[] clip = new byte[25 * 1024 * 1024];
        System.arraycopy(new byte[]{0, 0, 0, 20, 'f', 't', 'y', 'p', 'i', 's', 'o', 'm'},
                0, clip, 0, 12);
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(clip));
        when(resolver.getType(uri)).thenReturn("video/mp4");
        Call<FeedVideoUploadDto> call = success(
                new FeedVideoUploadDto("large", "/api/v1/feed/videos/large", "video/mp4"));
        when(api.uploadVideo(any())).thenReturn(call);

        assertEquals("large", repository.uploadVideo(uri).blockingGet().videoId());
        assertEquals(clip.length, FeedRules.MAX_VIDEO_BYTES);
        verify(api).uploadVideo(any());
    }

    @Test public void uploadVideoRejectsNonMp4MimeBeforeReading() {
        Uri uri = mock(Uri.class);
        when(resolver.getType(uri)).thenReturn("video/webm");

        try {
            repository.uploadVideo(uri).blockingGet();
            fail("expected FeedApiException 415");
        } catch (FeedApiException expected) {
            assertEquals(415, expected.getStatus());
            assertEquals("MIME_NOT_ALLOWED", expected.getCode());
            verify(api, never()).uploadVideo(any());
        }
    }

    @Test public void uploadVideoRejectsOversizedFileWith413() throws Exception {
        Uri uri = mock(Uri.class);
        byte[] tooBig = new byte[(int) FeedRules.MAX_VIDEO_BYTES + 1];
        tooBig[4] = 'f';
        tooBig[5] = 't';
        tooBig[6] = 'y';
        tooBig[7] = 'p';
        when(resolver.getType(uri)).thenReturn("video/mp4");
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(tooBig));

        try {
            repository.uploadVideo(uri).blockingGet();
            fail("expected FeedApiException 413");
        } catch (FeedApiException expected) {
            assertEquals(413, expected.getStatus());
            assertEquals("FILE_TOO_LARGE", expected.getCode());
            verify(api, never()).uploadVideo(any());
        }
    }

    @Test public void setReactionPicksAddOrRemove() {
        FeedReactionsDto tally = new FeedReactionsDto(
                List.of(new FeedReactionDto("\uD83D\uDC4D", 5, true)));
        Call<FeedReactionsDto> addCall = success(tally);
        Call<FeedReactionsDto> removeCall = success(tally);
        when(api.addReaction("post-1", "\uD83D\uDC4D")).thenReturn(addCall);
        when(api.removeReaction("post-1", "\uD83D\uDC4D")).thenReturn(removeCall);

        repository.setReaction("post-1", "\uD83D\uDC4D", true).ignoreElement().blockingAwait();
        repository.setReaction("post-1", "\uD83D\uDC4D", false).ignoreElement().blockingAwait();

        verify(api).addReaction("post-1", "\uD83D\uDC4D");
        verify(api).removeReaction("post-1", "\uD83D\uDC4D");
    }

    @Test public void listCommentsFallsBackToTheRequestedPostId() {
        FeedCommentPageDto page = new FeedCommentPageDto(
                List.of(new FeedCommentDto("comment-1", null, null, "hi", null, false)), null);
        Call<FeedCommentPageDto> call = success(page);
        when(api.listComments("post-1", 30, null)).thenReturn(call);

        FeedRepository.CommentPage result =
                repository.listComments("post-1", 30, null).blockingGet();

        assertEquals("post-1", result.items().get(0).postId());
        assertNull(result.nextCursor());
    }

    @Test public void addCommentMapsTheCreatedRow() {
        FeedCommentDto dto = new FeedCommentDto(
                "comment-1", "post-1", null, "hi", "2026-02-25T05:33:20Z", true);
        Call<FeedCommentDto> call = success(dto);
        when(api.createComment(any(), eq("post-1"), any())).thenReturn(call);

        FeedRepository.Comment comment = repository
                .addComment("post-1", "hi", "client-1").blockingGet();

        assertEquals("comment-1", comment.id());
        assertEquals("post-1", comment.postId());
        assertTrue(comment.mine());
        ArgumentCaptor<FeedCreateCommentRequest> sent =
                ArgumentCaptor.forClass(FeedCreateCommentRequest.class);
        verify(api).createComment(eq(new com.nexachat.core.network.client.SessionBoundRequest(7L)), eq("post-1"), sent.capture());
        String wire = json(sent.getValue());
        assertTrue(wire, wire.contains("\"body\":\"hi\""));
        assertTrue(wire, wire.contains("\"clientCommentId\":\"client-1\""));
    }

    @Test public void deferredCommentWritesCannotUseSubsequentLogin() throws Exception {
        Call<FeedCommentDto> create = mock(Call.class);
        Call<FeedReactionsDto> react = mock(Call.class);
        when(api.createComment(any(), anyString(), any())).thenReturn(create);
        when(api.addCommentReaction(any(), anyString(), anyString())).thenReturn(react);
        var reply = repository.addComment("post", "secret", "key", "parent");
        var reaction = repository.setCommentReaction("parent", "👍", true);
        when(sessions.isSessionCurrent(7L)).thenReturn(false);
        when(sessions.sessionEpoch()).thenReturn(8L);
        reply.test().awaitDone(3, java.util.concurrent.TimeUnit.SECONDS).assertError(java.io.IOException.class);
        reaction.test().awaitDone(3, java.util.concurrent.TimeUnit.SECONDS).assertError(java.io.IOException.class);
        verify(create, never()).execute();
        verify(react, never()).execute();
    }

    @Test public void deletePostCompletesOnAnEmptySuccess() {
        Call<ResponseBody> call = emptySuccess();
        when(api.deletePost("post-1")).thenReturn(call);

        repository.deletePost("post-1").blockingAwait();

        verify(api).deletePost("post-1");
    }

    @Test public void anHttpErrorCarriesTheStatusAndServerCode() {
        Call<FeedPostDto> call = failure(404, "POST_NOT_FOUND");
        when(api.getPost("post-1")).thenReturn(call);

        try {
            repository.getPost("post-1").blockingGet();
            fail("expected a FeedApiException");
        } catch (FeedApiException expected) {
            assertEquals(404, expected.getStatus());
            assertEquals("POST_NOT_FOUND", expected.getCode());
            assertTrue(expected.isGone());
        }
    }

    @Test public void anEmptySuccessBodyIsAnError() {
        Call<FeedPostDto> call = success(null);
        when(api.getPost("post-1")).thenReturn(call);

        try {
            repository.getPost("post-1").blockingGet();
            fail("expected a FeedApiException");
        } catch (FeedApiException expected) {
            assertEquals("EMPTY_RESPONSE", expected.getCode());
        }
    }

    @Test public void uploadImageAbortsWhenTheCompressorFails() throws Exception {
        Uri uri = mock(Uri.class);
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));
        when(resolver.getType(uri)).thenReturn("image/jpeg");
        when(compressor.compress(any(), anyString(), isNull()))
                .thenThrow(new IOException("cannot strip metadata"));

        assertTrue(uploadFailure(uri).getMessage().contains("public post"));
        verify(api, never()).uploadImage(any());
    }

    @Test public void uploadImageAbortsWhenTheCompressorReturnsNothing() throws Exception {
        Uri uri = mock(Uri.class);
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(new byte[]{1}));
        when(resolver.getType(uri)).thenReturn("image/jpeg");
        when(compressor.compress(any(), anyString(), isNull())).thenReturn(null);

        assertTrue(uploadFailure(uri).getMessage().contains("unsupported image type"));
        verify(api, never()).uploadImage(any());
    }

    @Test public void uploadImageRefusesATypeTheServerDoesNotAccept() throws Exception {
        Uri uri = mock(Uri.class);
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(new byte[]{1}));
        when(resolver.getType(uri)).thenReturn("image/gif");
        ImageCompressor.Result result = mock(ImageCompressor.Result.class);
        when(result.mimeType()).thenReturn("image/gif");
        when(compressor.compress(any(), eq("image/gif"), isNull())).thenReturn(result);

        assertTrue(uploadFailure(uri).getMessage().contains("unsupported image type"));
        verify(api, never()).uploadImage(any());
    }

    @Test public void uploadImageRefusesAnUnreadablePick() throws Exception {
        Uri uri = mock(Uri.class);
        when(resolver.openInputStream(uri)).thenReturn(null);

        assertTrue(uploadFailure(uri).getMessage().contains("unreadable"));
        verify(api, never()).uploadImage(any());
    }

    @Test public void uploadImagePostsTheCompressedBytes() throws Exception {
        Uri uri = mock(Uri.class);
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));
        when(resolver.getType(uri)).thenReturn("image/jpeg");
        ImageCompressor.Result result = mock(ImageCompressor.Result.class);
        when(result.mimeType()).thenReturn("image/jpeg");
        when(result.bytes()).thenReturn(new byte[]{9, 9});
        when(result.file()).thenReturn(null);
        when(result.fileName()).thenReturn("photo.jpg");
        when(compressor.compress(any(), eq("image/jpeg"), isNull())).thenReturn(result);
        Call<FeedImageUploadDto> call = success(
                new FeedImageUploadDto("image-1", "https://cdn/1.jpg", 10, 20, "image/jpeg"));
        when(api.uploadImage(any())).thenReturn(call);

        FeedRepository.UploadedImage uploaded = repository.uploadImage(uri).blockingGet();

        assertEquals("image-1", uploaded.imageId());
        assertEquals("https://cdn/1.jpg", uploaded.url());
        assertEquals(10, uploaded.width());
        assertEquals(20, uploaded.height());
        assertEquals("image/jpeg", uploaded.mimeType());
    }

    @Test public void uploadImageFailsWhenTheServerReturnsNoId() throws Exception {
        Uri uri = mock(Uri.class);
        when(resolver.openInputStream(uri)).thenReturn(new ByteArrayInputStream(new byte[]{1}));
        when(resolver.getType(uri)).thenReturn("image/jpeg");
        ImageCompressor.Result result = mock(ImageCompressor.Result.class);
        when(result.mimeType()).thenReturn("image/jpeg");
        when(result.bytes()).thenReturn(new byte[]{9});
        when(result.file()).thenReturn(null);
        when(result.fileName()).thenReturn("photo.jpg");
        when(compressor.compress(any(), eq("image/jpeg"), isNull())).thenReturn(result);
        Call<FeedImageUploadDto> call = success(
                new FeedImageUploadDto(null, null, 0, 0, null));
        when(api.uploadImage(any())).thenReturn(call);

        try {
            repository.uploadImage(uri).blockingGet();
            fail("expected a FeedApiException");
        } catch (FeedApiException expected) {
            assertEquals("EMPTY_RESPONSE", expected.getCode());
        }
    }

    /** The IOException the upload aborted with, unwrapped from the RxJava runtime wrapper. */
    private IOException uploadFailure(Uri uri) {
        try {
            repository.uploadImage(uri).ignoreElement().blockingAwait();
            throw new AssertionError("expected the upload to abort");
        } catch (RuntimeException failure) {
            if (failure.getCause() instanceof IOException io) {
                return io;
            }
            throw failure;
        }
    }

    @SuppressWarnings("unchecked")
    private static String json(Object value) {
        return ((com.squareup.moshi.JsonAdapter<Object>) new Moshi.Builder().build()
                .adapter(value.getClass())).toJson(value);
    }

    private static FeedPostDto postDto(String id) {
        return new FeedPostDto(id, null, "body", null, null, 0, List.of(), false);
    }

    private static FeedPostDto parsePost(String json) {
        try {
            return new Moshi.Builder().build().adapter(FeedPostDto.class).fromJson(json);
        } catch (IOException malformed) {
            throw new AssertionError(malformed);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> Call<T> success(T body) {
        Call<T> call = mock(Call.class);
        try {
            when(call.execute()).thenReturn(Response.success(body));
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return call;
    }

    @SuppressWarnings("unchecked")
    private static <T> Call<T> emptySuccess() {
        Call<T> call = mock(Call.class);
        try {
            when(call.execute()).thenReturn(Response.success(204, null));
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return call;
    }

    private static Call<Void> emptyVoidSuccess() {
        return emptySuccess();
    }

    private FeedApiException requestFailure(String userId) {
        try {
            repository.requestFriend(userId).ignoreElement().blockingAwait();
            throw new AssertionError("expected a FeedApiException");
        } catch (FeedApiException expected) {
            return expected;
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> Call<T> failure(int status, String code) {
        Call<T> call = mock(Call.class);
        ResponseBody body = ResponseBody.create(
                "{\"error\":{\"code\":\"" + code + "\"}}",
                MediaType.parse("application/json"));
        try {
            when(call.execute()).thenReturn(Response.error(status, body));
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
        return call;
    }

    @Test public void uploadVideoWithCompressorUsesPresignDirectPutAndReportsProgress() throws Exception {
        byte[] video = UploadVideoFixture.original();
        File cacheDir = Files.createTempDirectory("nexa-feed-presign").toFile();
        Context mockCtx = mock(Context.class);
        when(mockCtx.getApplicationContext()).thenReturn(mockCtx);
        when(mockCtx.getContentResolver()).thenReturn(resolver);

        VideoCompressor videoCompressor = new VideoCompressor(new VideoCompressor.Backend() {
            @Override
            public VideoCompressor.VideoProbe probe(Uri sourceUri) {
                return new VideoCompressor.VideoProbe(720, 1280, video.length, "video/mp4", 4_000L);
            }

            @Override
            public void transcode(Uri sourceUri, File destinationFile,
                    VideoCompressor.ProgressCallback onProgress) {
            }

            @Override
            public void copyStream(Uri sourceUri, File destinationFile, long maxBytes,
                    VideoCompressor.ProgressCallback onProgress) throws IOException {
                if (onProgress != null) onProgress.onProgress(1f);
                Files.write(destinationFile.toPath(), video);
            }
        }, cacheDir);

        try (MockWebServer s3Mock = new MockWebServer()) {
            s3Mock.enqueue(new MockResponse().setResponseCode(200));
            s3Mock.start();

            RetrofitFeedRepository feedRepo = new RetrofitFeedRepository(
                    api, mockCtx, compressor, videoCompressor,
                    new PresignDirectUploader(new OkHttpClient()), new SessionOperationTracker(), sessions);
            Uri uri = mock(Uri.class);
            when(resolver.getType(uri)).thenReturn("video/mp4");

            PresignUploadResponse presignResp = new PresignUploadResponse(
                    true, "fv-1", s3Mock.url("/bucket/feed/v.mp4").toString(), "PUT",
                    java.util.Map.of("Content-Type", "video/mp4"), "tok-fv", "2026-12-10T18:00:00Z");
            Call<PresignUploadResponse> presignCall = success(presignResp);
            Call<FeedMediaFinalizeDto> finalizeCall = success(new FeedMediaFinalizeDto(
                    "vid-final", null, "vid-final", "/api/v1/feed/videos/vid-final",
                    null, null, "video/mp4"));
            when(api.presignMedia(any(PresignUploadRequest.class))).thenReturn(presignCall);
            when(api.finalizeMedia(eq("fv-1"), any(FinalizeUploadRequest.class))).thenReturn(finalizeCall);

            java.util.List<Float> reported = new java.util.ArrayList<>();
            FeedRepository.UploadedVideo result = feedRepo.uploadVideo(uri, reported::add).blockingGet();

            RecordedRequest putReq = s3Mock.takeRequest();
            assertEquals("PUT", putReq.getMethod());
            org.junit.Assert.assertArrayEquals(UploadVideoFixture.sanitized(), putReq.getBody().readByteArray());
            assertEquals("vid-final", result.videoId());
            assertTrue(reported.stream().anyMatch(p -> p >= 0.99f));
        }
    }
}
