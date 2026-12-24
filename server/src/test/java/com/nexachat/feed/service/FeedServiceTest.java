package com.nexachat.feed.service;

import com.nexachat.activity.service.ActivityService;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.feed.dto.AuthorProfileResponse;
import com.nexachat.feed.dto.CommentResponse;
import com.nexachat.feed.dto.CreateCommentRequest;
import com.nexachat.feed.dto.CreatePostRequest;
import com.nexachat.feed.dto.EditCommentRequest;
import com.nexachat.feed.dto.EditPostRequest;
import com.nexachat.feed.dto.PostPageResponse;
import com.nexachat.feed.dto.PostResponse;
import com.nexachat.feed.dto.ReactionListResponse;
import com.nexachat.feed.dto.ReactionSummary;
import com.nexachat.streak.service.StreakService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import com.nexachat.feed.support.FeedRateLimits;
import com.nexachat.feed.support.FeedStore;
public class FeedServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-18T12:00:00Z");

    private final FeedStore store = mock(FeedStore.class);
    private final FeedRateLimits rateLimits = mock(FeedRateLimits.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<StreakService> streakService = mock(ObjectProvider.class);
    private final FeedService service = new FeedService(store, rateLimits, streakService,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    public void createFailsWhenTheImageWasClaimedByAnotherPostInBetween() {
        UUID authorId = UUID.randomUUID();
        UUID imageId = UUID.randomUUID();
        when(store.findImageForUpdate(imageId)).thenReturn(Optional.of(new FeedStore.ImageRow(
                imageId, authorId, "key", "image/png", 4L, 16, 16, null)));
        when(store.insertPost(any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        // A concurrent create bound the image after the bound-state check.
        when(store.bindImage(imageId, authorId)).thenReturn(0);

        assertThatThrownBy(() -> service.create(authorId,
                new CreatePostRequest("hi", imageId, UUID.randomUUID())))
                .isInstanceOf(ApiException.class)
                .hasMessage("imageId is already attached to a post");
    }

    @Test
    public void createFailsWithVideoMessageWhenVideoWasAlreadyBoundOrClaimedInBetween() {
        UUID authorId = UUID.randomUUID();
        UUID videoId = UUID.randomUUID();
        when(store.findImageForUpdate(videoId)).thenReturn(Optional.of(new FeedStore.ImageRow(
                videoId, authorId, "feed/v.mp4", FeedImageService.VIDEO_MIME,
                1024L, null, null, NOW.minusSeconds(30))));
        when(store.findOwnPostByClientId(eq(authorId), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(authorId,
                new CreatePostRequest("caption", null, UUID.randomUUID(), videoId)))
                .isInstanceOf(ApiException.class)
                .hasMessage("videoId is already attached to a post");
        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());

        when(store.findImageForUpdate(videoId)).thenReturn(Optional.of(new FeedStore.ImageRow(
                videoId, authorId, "feed/v.mp4", FeedImageService.VIDEO_MIME,
                1024L, null, null, null)));
        when(store.insertPost(any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        when(store.bindImage(videoId, authorId)).thenReturn(0);

        assertThatThrownBy(() -> service.create(authorId,
                new CreatePostRequest("caption", null, UUID.randomUUID(), videoId)))
                .isInstanceOf(ApiException.class)
                .hasMessage("videoId is already attached to a post");
    }

    @Test
    public void deadPostReplayReturnsPostNotFoundWithoutBurningRateLimit() {
        UUID authorId = UUID.randomUUID();
        UUID clientPostId = UUID.randomUUID();
        UUID imageId = UUID.randomUUID();
        when(store.findImageForUpdate(imageId)).thenReturn(Optional.of(new FeedStore.ImageRow(
                imageId, authorId, "feed/img.png", "image/png", 10L, 16, 16, NOW.minusSeconds(60))));
        when(store.existsDeadPostByClientId(authorId, clientPostId)).thenReturn(true);

        assertThatThrownBy(() -> service.create(authorId,
                new CreatePostRequest("deleted", imageId, clientPostId)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.POST_NOT_FOUND));

        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());
        verify(store, never()).insertPost(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    public void deadCommentReplayReturnsCommentNotFoundWithoutBurningRateLimit() {
        UUID authorId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID clientCommentId = UUID.randomUUID();
        when(store.findVisiblePost(authorId, postId)).thenReturn(Optional.of(postRow(postId, authorId, "post", null)));
        when(store.existsDeadOrCrossPostCommentByClientId(authorId, postId, clientCommentId))
                .thenReturn(true);

        assertThatThrownBy(() -> service.createComment(authorId, postId,
                new CreateCommentRequest("hello", clientCommentId)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.COMMENT_NOT_FOUND));

        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());
        verify(store, never()).insertComment(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    public void replyReplayConsumesCommentQuotaAndIsRateLimitedAfterTheMinuteBudget() {
        UUID authorId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID parentId = UUID.randomUUID();
        UUID clientCommentId = UUID.randomUUID();
        UUID storedId = UUID.randomUUID();
        FeedStore.CommentRow stored = new FeedStore.CommentRow(storedId, postId, authorId,
                "Author", null, "reply body", NOW.minusSeconds(30), null, parentId, "Parent");
        when(store.findVisiblePost(authorId, postId))
                .thenReturn(Optional.of(postRow(postId, authorId, "post", null)));
        when(store.findOwnCommentByClientId(authorId, postId, clientCommentId))
                .thenReturn(Optional.of(stored));
        when(store.commentReactions(List.of(storedId), authorId)).thenReturn(Map.of());

        RateLimitService limiter = new RateLimitService();
        FeedService quotaService = new FeedService(store,
                new FeedRateLimits(limiter), streakService,
                Clock.fixed(NOW, ZoneOffset.UTC));
        CreateCommentRequest request = new CreateCommentRequest("reply body", clientCommentId, parentId);

        for (int replayNumber = 1; replayNumber <= FeedService.COMMENTS_PER_MINUTE; replayNumber++) {
            FeedService.CommentResult replay = quotaService.createComment(authorId, postId, request);
            assertThat(replay.created()).isFalse();
            assertThat(replay.comment().id()).isEqualTo(storedId);
        }

        // U-3: an idempotent reply replay counts toward the quota, so the next
        // replay in the same minute is rejected instead of returning the stored row.
        assertThatThrownBy(() -> quotaService.createComment(authorId, postId, request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.RATE_LIMITED));

        verify(store, never()).insertComment(any(), any(), any(), any(), any(), any(), any());
        verify(store, never()).lockComment(any(), any());
        verify(store, never()).incrementCommentCount(any());

        // Both comment buckets were charged once per replay.
        int remainingDaily = 0;
        while (limiter.tryConsume("feed:comment:day:" + authorId,
                FeedService.COMMENTS_PER_DAY, Duration.ofDays(1)).allowed()) {
            remainingDaily++;
        }
        assertThat(remainingDaily)
                .isEqualTo(FeedService.COMMENTS_PER_DAY - FeedService.COMMENTS_PER_MINUTE);
    }

    @Test
    public void freshReplyConsumesCommentQuotaOnceAndInserts() {
        UUID authorId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID parentId = UUID.randomUUID();
        UUID clientCommentId = UUID.randomUUID();
        UUID createdId = UUID.randomUUID();
        FeedStore.CommentRow parent = new FeedStore.CommentRow(parentId, postId, authorId,
                "Author", null, "parent", NOW.minusSeconds(60), null, null, null);
        FeedStore.CommentRow created = new FeedStore.CommentRow(createdId, postId, authorId,
                "Author", null, "reply", NOW, null, parentId, "Author");
        when(store.findVisiblePost(authorId, postId))
                .thenReturn(Optional.of(postRow(postId, authorId, "post", null)));
        when(store.findOwnCommentByClientId(authorId, postId, clientCommentId))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(created));
        when(store.lockComment(authorId, parentId)).thenReturn(Optional.of(parent));
        when(store.insertComment(any(), eq(postId), eq(authorId), eq(clientCommentId),
                eq("reply"), eq(NOW), eq(parentId))).thenReturn(1);
        when(store.commentReactions(List.of(createdId), authorId)).thenReturn(Map.of());

        FeedService.CommentResult result = service.createComment(authorId, postId,
                new CreateCommentRequest("reply", clientCommentId, parentId));

        assertThat(result.created()).isTrue();
        assertThat(result.comment().id()).isEqualTo(createdId);
        verify(rateLimits).consume(eq("feed:comment:minute:" + authorId),
                eq((long) FeedService.COMMENTS_PER_MINUTE), eq(Duration.ofMinutes(1)),
                eq("Too many comments"));
        verify(rateLimits).consume(eq("feed:comment:day:" + authorId),
                eq((long) FeedService.COMMENTS_PER_DAY), eq(Duration.ofDays(1)),
                eq("Daily comment limit reached"));
        verifyNoMoreInteractions(rateLimits);
    }

    @Test
    public void editPostValidatesBodyOwnershipVisibilityAndStampsEditedAt() {
        UUID authorId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();

        assertThatThrownBy(() -> service.editPost(authorId, postId, new EditPostRequest("   ")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        when(store.findVisiblePost(otherId, postId))
                .thenReturn(Optional.of(postRow(postId, authorId, "old", null)));
        assertThatThrownBy(() -> service.editPost(otherId, postId, new EditPostRequest("new")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.FORBIDDEN));

        when(store.findVisiblePost(authorId, postId))
                .thenReturn(Optional.of(postRow(postId, authorId, "old", null)))
                .thenReturn(Optional.of(postRow(postId, authorId, "trimmed", NOW)));
        when(store.updatePostBody(postId, authorId, "trimmed", NOW)).thenReturn(1);
        when(store.reactionsFor(postId, authorId)).thenReturn(List.of());

        PostResponse updated = service.editPost(authorId, postId, new EditPostRequest("  trimmed  "));
        assertThat(updated.body()).isEqualTo("trimmed");
        assertThat(updated.editedAt()).isEqualTo(NOW);
        verify(rateLimits).consume(eq("feed:edit:minute:" + authorId),
                eq((long) FeedService.EDITS_PER_MINUTE), any(), anyString());
    }

    @Test
    public void editCommentValidatesBodyOwnershipVisibilityAndStampsEditedAt() {
        UUID authorId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();

        assertThatThrownBy(() -> service.editComment(authorId, commentId, new EditCommentRequest("  ")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        when(store.findVisibleComment(otherId, commentId))
                .thenReturn(Optional.of(commentRow(commentId, postId, authorId, "old", null)));
        assertThatThrownBy(() -> service.editComment(otherId, commentId, new EditCommentRequest("new")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.FORBIDDEN));

        when(store.findVisibleComment(authorId, commentId))
                .thenReturn(Optional.of(commentRow(commentId, postId, authorId, "old", null)))
                .thenReturn(Optional.of(commentRow(commentId, postId, authorId, "edited", NOW)));
        when(store.updateCommentBody(commentId, authorId, "edited", NOW)).thenReturn(1);

        CommentResponse updated = service.editComment(authorId, commentId,
                new EditCommentRequest("  edited  "));
        assertThat(updated.body()).isEqualTo("edited");
        assertThat(updated.editedAt()).isEqualTo(NOW);
    }

    @Test
    public void getAuthorProfileReturnsProfileOrThrowsUserNotFound() {
        UUID viewerId = UUID.randomUUID();
        UUID authorId = UUID.randomUUID();
        when(store.findVisibleAuthorProfile(viewerId, authorId))
                .thenReturn(Optional.of(new FeedStore.AuthorProfileRow(
                        authorId, "Alice", "/api/v1/files/avatars/a.png", "Hello", 4L)));

        AuthorProfileResponse profile = service.getAuthorProfile(viewerId, authorId);
        assertThat(profile.userId()).isEqualTo(authorId);
        assertThat(profile.displayName()).isEqualTo("Alice");
        assertThat(profile.postCount()).isEqualTo(4L);

        UUID hiddenId = UUID.randomUUID();
        when(store.findVisibleAuthorProfile(viewerId, hiddenId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getAuthorProfile(viewerId, hiddenId))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.USER_NOT_FOUND));
    }

    @Test
    public void listFollowingRoutesToFollowingQueriesForPostsAndShorts() {
        UUID viewerId = UUID.randomUUID();
        when(store.listPosts(eq(viewerId), isNull(), isNull(), isNull(), eq(21), eq(true))).thenReturn(List.of());
        when(store.listShortVideos(eq(viewerId), isNull(), isNull(), isNull(), eq(21), eq(true))).thenReturn(List.of());
        when(store.reactionsFor(List.of(), viewerId)).thenReturn(Map.of());

        service.list(viewerId, 20, null, null, null, false, true);
        service.list(viewerId, 20, null, null, null, true, true);

        verify(store).listPosts(eq(viewerId), isNull(), isNull(), isNull(), eq(21), eq(true));
        verify(store).listShortVideos(eq(viewerId), isNull(), isNull(), isNull(), eq(21), eq(true));
    }

    @Test
    public void listNormalizesAndEscapesSearchQuery() {
        UUID viewerId = UUID.randomUUID();
        UUID authorId = UUID.randomUUID();
        when(store.listPosts(eq(viewerId), eq(authorId), any(), any(), anyInt())).thenReturn(List.of());
        when(store.reactionsFor(List.<UUID>of(), viewerId)).thenReturn(Map.of());

        assertThatThrownBy(() -> service.list(viewerId, 10, null, authorId, "x".repeat(101)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        PostPageResponse blank = service.list(viewerId, 10, null, authorId, "   ");
        assertThat(blank.items()).isEmpty();
        verify(store).listPosts(eq(viewerId), eq(authorId), isNull(), isNull(), eq(11));

        service.list(viewerId, 10, null, authorId, "  100%_a\\b  ");
        verify(store).listPosts(eq(viewerId), eq(authorId), eq("%100\\%\\_a\\\\%".replace("\\\\", "\\\\").replace("%100\\%\\_a\\\\%", "%100\\%\\_a\\\\b%")), isNull(), eq(11));
    }

    @Test
    public void nulBytesAreRejectedWithValidationFailedAcrossTextAndSearch() {
        UUID userId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();

        assertThatThrownBy(() -> service.create(userId,
                new CreatePostRequest("hello\u0000world", null, UUID.randomUUID())))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        assertThatThrownBy(() -> service.editPost(userId, postId,
                new EditPostRequest("edit\u0000post")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        when(store.findVisiblePost(userId, postId))
                .thenReturn(Optional.of(postRow(postId, userId, "ok", null)));
        assertThatThrownBy(() -> service.createComment(userId, postId,
                new CreateCommentRequest("hello\u0000comment", UUID.randomUUID())))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        assertThatThrownBy(() -> service.editComment(userId, commentId,
                new EditCommentRequest("edit\u0000comment")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));

        assertThatThrownBy(() -> service.list(userId, 10, null, null, "bad\u0000query"))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));
    }

    @Test
    public void searchQueryEnforces64CharCapAndConsumesRateLimit() {
        UUID userId = UUID.randomUUID();
        assertThatThrownBy(() -> service.list(userId, 10, null, null, "a".repeat(65)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.VALIDATION_FAILED));
        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());

        when(store.listPosts(eq(userId), isNull(), eq("%hello%"), isNull(), eq(11)))
                .thenReturn(List.of());
        PostPageResponse page = service.list(userId, 10, null, null, "hello");
        assertThat(page.items()).isEmpty();
        verify(rateLimits).consume(eq("feed:search:minute:" + userId),
                eq((long) FeedService.SEARCH_PER_MINUTE), any(), anyString());
    }

    @Test
    public void createLocksCarouselImagesInDeterministicUuidOrderWhilePreservingCover() {
        UUID authorId = UUID.randomUUID();
        UUID smaller = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UUID larger = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff");
        UUID clientPostId = UUID.randomUUID();
        when(store.findImageForUpdate(smaller)).thenReturn(Optional.of(new FeedStore.ImageRow(
                smaller, authorId, "k1", "image/png", 4L, 16, 16, null)));
        when(store.findImageForUpdate(larger)).thenReturn(Optional.of(new FeedStore.ImageRow(
                larger, authorId, "k2", "image/png", 4L, 16, 16, null)));
        when(store.insertPost(any(), any(), any(), any(), any(), any(), any())).thenReturn(1);
        when(store.bindImage(any(), eq(authorId))).thenReturn(1);
        when(store.findOwnPostByClientId(authorId, clientPostId))
                .thenReturn(Optional.of(postRow(UUID.randomUUID(), authorId, "carousel", null)));

        service.create(authorId, new CreatePostRequest("carousel", larger, clientPostId, null, List.of(larger, smaller)));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(store);
        order.verify(store).findImageForUpdate(smaller);
        order.verify(store).findImageForUpdate(larger);
        verify(store).insertPost(any(), eq(authorId), eq(clientPostId), eq("carousel"), eq(larger), any(), eq("EVERYONE"));
    }

    @Test
    public void editCommentSucceedsForOwnLiveCommentAfterPostLeavesAudience() {
        UUID editorId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.findVisibleComment(editorId, commentId)).thenReturn(Optional.empty());
        when(store.findOwnLiveComment(editorId, commentId))
                .thenReturn(Optional.of(commentRow(commentId, postId, editorId, "old", null)))
                .thenReturn(Optional.of(commentRow(commentId, postId, editorId, "edited", NOW)));
        when(store.updateCommentBody(commentId, editorId, "edited", NOW)).thenReturn(1);

        CommentResponse updated = service.editComment(editorId, commentId,
                new EditCommentRequest("  edited  "));

        assertThat(updated.body()).isEqualTo("edited");
        assertThat(updated.editedAt()).isEqualTo(NOW);
        assertThat(updated.mine()).isTrue();
        assertThat(updated.postId()).isNull();
        assertThat(updated.parentCommentId()).isNull();
        assertThat(updated.parentAuthorName()).isNull();
        assertThat(updated.reactions()).isEmpty();
        verify(store, never()).commentReactions(any(), any());
        verify(store).updateCommentBody(commentId, editorId, "edited", NOW);
        verify(rateLimits).consume(eq("feed:edit:minute:" + editorId),
                eq((long) FeedService.EDITS_PER_MINUTE), any(), anyString());
    }

    @Test
    public void editCommentKeepsNotFoundForNonOwnerWhenThePostIsInvisible() {
        UUID editorId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.findVisibleComment(editorId, commentId)).thenReturn(Optional.empty());
        when(store.findOwnLiveComment(editorId, commentId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.editComment(editorId, commentId,
                new EditCommentRequest("edited")))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.COMMENT_NOT_FOUND));

        verify(store, never()).updateCommentBody(any(), any(), any(), any());
        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());
    }

    @Test
    public void deleteCommentSucceedsForOwnLiveCommentAfterPostLeavesAudience() {
        UUID authorId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.findCommentPostId(commentId)).thenReturn(Optional.of(postId));
        when(store.softDeleteComment(commentId, authorId, NOW)).thenReturn(1);

        service.deleteComment(authorId, commentId);

        verify(store).decrementCommentCount(postId);
        verify(store, never()).findVisibleCommentAuthor(any(), any());
    }

    @Test
    public void deleteCommentKeepsForbiddenForVisibleNonOwnerAndNotFoundWhenInvisible() {
        UUID authorId = UUID.randomUUID();
        UUID otherId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.findCommentPostId(commentId)).thenReturn(Optional.of(postId));
        when(store.softDeleteComment(commentId, otherId, NOW)).thenReturn(0);
        when(store.findVisibleCommentAuthor(otherId, commentId))
                .thenReturn(Optional.of(authorId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteComment(otherId, commentId))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.FORBIDDEN));
        assertThatThrownBy(() -> service.deleteComment(otherId, commentId))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.COMMENT_NOT_FOUND));

        verify(store, never()).decrementCommentCount(any());
    }

    @Test
    public void removeOwnPostReactionSucceedsWhenPostIsNoLongerVisible() {
        UUID authorId = UUID.randomUUID();
        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        ActivityService activity = mock(ActivityService.class);
        when(store.findVisiblePost(viewerId, postId)).thenReturn(Optional.empty());
        when(store.hasReaction(postId, viewerId)).thenReturn(true);
        when(store.removeReaction(postId, viewerId, "👍")).thenReturn(1);
        when(store.findPostAuthorId(postId)).thenReturn(Optional.of(authorId));

        ReactionListResponse response = serviceWithActivity(activity)
                .react(viewerId, postId, "👍", false);

        assertThat(response.reactions()).isEmpty();
        verify(store).removeReaction(postId, viewerId, "👍");
        verify(activity).removeReactionActivity(authorId, viewerId, postId);
        verify(store, never()).reactionsFor(postId, viewerId);
        verify(rateLimits).consume(eq("feed:reaction:minute:" + viewerId),
                eq((long) FeedService.REACTIONS_PER_MINUTE), any(), anyString());
    }

    @Test
    public void addPostReactionStillRequiresVisiblePost() {
        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(store.findVisiblePost(viewerId, postId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.react(viewerId, postId, "👍", true))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.POST_NOT_FOUND));

        verify(store, never()).setReaction(any(), any(), anyString());
        verify(store, never()).hasReaction(any(), any());
        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());
    }

    @Test
    public void removePostReactionWithoutOwnReactionOnInvisiblePostIsNotFoundWithoutBurningQuota() {
        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        when(store.findVisiblePost(viewerId, postId)).thenReturn(Optional.empty());
        when(store.hasReaction(postId, viewerId)).thenReturn(false);

        assertThatThrownBy(() -> service.react(viewerId, postId, "👍", false))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.POST_NOT_FOUND));

        verify(store, never()).removeReaction(any(), any(), anyString());
        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());
    }

    @Test
    public void removeOwnPostReactionOnVisiblePostStillReturnsAggregateAndDropsActivity() {
        UUID authorId = UUID.randomUUID();
        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        ActivityService activity = mock(ActivityService.class);
        when(store.findVisiblePost(viewerId, postId))
                .thenReturn(Optional.of(postRow(postId, authorId, "post", null)));
        when(store.removeReaction(postId, viewerId, "👍")).thenReturn(1);
        when(store.reactionsFor(postId, viewerId))
                .thenReturn(List.of(new FeedStore.ReactionRow(postId, "❤️", 1, false)));

        ReactionListResponse response = serviceWithActivity(activity)
                .react(viewerId, postId, "👍", false);

        assertThat(response.reactions()).containsExactly(new ReactionSummary("❤️", 1, false));
        verify(activity).removeReactionActivity(authorId, viewerId, postId);
        verify(store, never()).hasReaction(any(), any());
        verify(store, never()).findPostAuthorId(any());
    }

    @Test
    public void commentReactionAcceptsAnyNormalizedEmoji() {
        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.lockComment(viewerId, commentId))
                .thenReturn(Optional.of(commentRow(commentId, postId, UUID.randomUUID(), "hello", null)));
        when(store.findVisibleComment(viewerId, commentId))
                .thenReturn(Optional.of(commentRow(commentId, postId, UUID.randomUUID(), "hello", null)));
        when(store.commentReactions(List.of(commentId), viewerId)).thenReturn(Map.of(commentId,
                List.of(new ReactionSummary("✨", 1, true))));

        ReactionListResponse response = service.reactToComment(viewerId, commentId, "  ✨  ", true);

        assertThat(response.reactions()).containsExactly(new ReactionSummary("✨", 1, true));
        verify(store).reactToComment(commentId, viewerId, "✨", true);
    }

    @Test
    public void commentReactionRejectsBlankOrOverlongEmojiBeforeTouchingTheStore() {
        UUID viewerId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        for (String invalid : List.of("   ", "x".repeat(17))) {
            assertThatThrownBy(() -> service.reactToComment(viewerId, commentId, invalid, true))
                    .isInstanceOf(ApiException.class)
                    .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                            .isEqualTo(ApiErrorCode.VALIDATION_FAILED));
        }
        verify(store, never()).lockCommentParticipants(any(), any());
        verify(store, never()).reactToComment(any(), any(), anyString(), anyBoolean());
    }

    @Test
    public void addCommentReactionStillRequiresVisibleComment() {
        UUID viewerId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.lockComment(viewerId, commentId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reactToComment(viewerId, commentId, "👍", true))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.COMMENT_NOT_FOUND));

        verify(store).lockCommentParticipants(viewerId, viewerId);
        verify(store, never()).reactToComment(commentId, viewerId, "👍", true);
        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());
    }

    @Test
    public void removeOwnCommentReactionSucceedsWhenCommentIsNoLongerVisible() {
        UUID viewerId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.lockCommentRow(commentId)).thenReturn(Optional.of(commentId));
        when(store.findVisibleComment(viewerId, commentId)).thenReturn(Optional.empty());
        when(store.hasCommentReaction(commentId, viewerId)).thenReturn(true);

        ReactionListResponse response = service.reactToComment(viewerId, commentId, "👍", false);

        assertThat(response.reactions()).isEmpty();
        verify(store).lockCommentParticipants(viewerId, viewerId);
        verify(store).reactToComment(commentId, viewerId, "👍", false);
        verify(store, never()).reactToComment(commentId, viewerId, "👍", true);
        verify(store, never()).commentReactions(any(), any());
    }

    @Test
    public void removeCommentReactionWithoutOwnReactionOnInvisibleCommentIsNotFound() {
        UUID viewerId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.lockCommentRow(commentId)).thenReturn(Optional.of(commentId));
        when(store.findVisibleComment(viewerId, commentId)).thenReturn(Optional.empty());
        when(store.hasCommentReaction(commentId, viewerId)).thenReturn(false);

        assertThatThrownBy(() -> service.reactToComment(viewerId, commentId, "👍", false))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode())
                        .isEqualTo(ApiErrorCode.COMMENT_NOT_FOUND));

        verify(store, never()).reactToComment(commentId, viewerId, "👍", false);
        verify(rateLimits, never()).consume(anyString(), any(Long.class), any(), anyString());
    }

    @Test
    public void removeCommentReactionOnVisibleCommentStillReturnsAggregate() {
        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.lockCommentRow(commentId)).thenReturn(Optional.of(commentId));
        when(store.findVisibleComment(viewerId, commentId))
                .thenReturn(Optional.of(commentRow(commentId, postId, UUID.randomUUID(), "hello", null)));
        when(store.commentReactions(List.of(commentId), viewerId)).thenReturn(Map.of(commentId,
                List.of(new ReactionSummary("❤️", 1, false))));

        ReactionListResponse response = service.reactToComment(viewerId, commentId, "👍", false);

        assertThat(response.reactions()).containsExactly(new ReactionSummary("❤️", 1, false));
        verify(store).reactToComment(commentId, viewerId, "👍", false);
        verify(store, never()).hasCommentReaction(any(), any());
    }

    @Test
    public void removeOwnPostReactionReturnsEmptyAggregateIfPostBecomesInvisibleDuringRemoval() {
        UUID authorId = UUID.randomUUID();
        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        ActivityService activity = mock(ActivityService.class);
        when(store.findVisiblePost(viewerId, postId))
                .thenReturn(Optional.of(postRow(postId, authorId, "post", null)))
                .thenReturn(Optional.empty());
        when(store.removeReaction(postId, viewerId, "👍")).thenReturn(1);

        ReactionListResponse response = serviceWithActivity(activity)
                .react(viewerId, postId, "👍", false);

        assertThat(response.reactions()).isEmpty();
        verify(activity).removeReactionActivity(authorId, viewerId, postId);
        verify(store, never()).reactionsFor(postId, viewerId);
    }

    @Test
    public void removeCommentReactionReturnsEmptyAggregateIfCommentBecomesInvisibleDuringRemoval() {
        UUID viewerId = UUID.randomUUID();
        UUID postId = UUID.randomUUID();
        UUID commentId = UUID.randomUUID();
        when(store.lockCommentRow(commentId)).thenReturn(Optional.of(commentId));
        when(store.findVisibleComment(viewerId, commentId))
                .thenReturn(Optional.of(commentRow(commentId, postId, UUID.randomUUID(), "hello", null)))
                .thenReturn(Optional.empty());

        ReactionListResponse response = service.reactToComment(viewerId, commentId, "👍", false);

        assertThat(response.reactions()).isEmpty();
        verify(store).reactToComment(commentId, viewerId, "👍", false);
        verify(store, never()).commentReactions(any(), any());
    }

    private FeedService serviceWithActivity(ActivityService activity) {
        @SuppressWarnings("unchecked")
        ObjectProvider<ActivityService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(activity);
        return new FeedService(store, rateLimits, streakService, provider,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static FeedStore.PostRow postRow(UUID id, UUID authorId, String body, Instant editedAt) {
        return new FeedStore.PostRow(id, authorId, "Author", null, body,
                null, null, null, null, null, null, 0, NOW.minusSeconds(10), editedAt, "EVERYONE");
    }

    private static FeedStore.CommentRow commentRow(UUID id, UUID postId, UUID authorId,
                                                   String body, Instant editedAt) {
        return new FeedStore.CommentRow(id, postId, authorId, "Author", null,
                body, NOW.minusSeconds(10), editedAt, null, null);
    }
}
