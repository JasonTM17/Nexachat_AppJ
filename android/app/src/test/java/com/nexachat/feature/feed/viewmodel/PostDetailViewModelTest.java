package com.nexachat.feature.feed.viewmodel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import com.nexachat.feature.feed.FakeFeedRepository;
import com.nexachat.feature.feed.model.FeedApiException;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.model.FeedSyncBus;
import com.nexachat.feature.feed.repository.FeedRepository;
public final class PostDetailViewModelTest {

    @Rule public final InstantTaskExecutorRule instantTaskExecutorRule =
            new InstantTaskExecutorRule();

    private FakeFeedRepository repository;
    private FeedSyncBus syncBus;
    private PostDetailViewModel viewModel;

    @Before public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        repository = new FakeFeedRepository();
        syncBus = new FeedSyncBus();
        viewModel = new PostDetailViewModel(repository, syncBus);
    }

    @After public void tearDown() {
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test public void repliesKeepTheirParentAcrossRetriesButCancelChangesTheKey() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 1));
        var parent = comment("c1");
        repository.listCommentsCalls.get(0).onSuccess(new FeedRepository.CommentPage(List.of(parent), null));
        viewModel.replyTo(parent);
        viewModel.sendComment("Hi");
        repository.addCommentCalls.get(0).onError(new RuntimeException());
        viewModel.sendComment("Hi");
        assertEquals("c1", repository.parents.get(1));
        assertEquals(repository.addCommentClientIds.get(0), repository.addCommentClientIds.get(1));
        repository.addCommentCalls.get(1).onError(new RuntimeException());
        viewModel.replyTo(null);
        viewModel.sendComment("Hi");
        assertNull(repository.parents.get(2));
        assertFalse(repository.addCommentClientIds.get(0).equals(repository.addCommentClientIds.get(2)));
    }

    @Test public void commentReactionSingleFlightAndFailedSwitchKeepConfirmedTally() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 1));
        var row = comment("c1");
        repository.listCommentsCalls.get(0).onSuccess(new FeedRepository.CommentPage(List.of(row), null));
        viewModel.reactToComment(row, "👍");
        viewModel.reactToComment(row, "😂");
        assertEquals(1, repository.commentReactions.size());
        var tally = List.of(new FeedRepository.Reaction("👍", 1, true));
        repository.commentReactions.get(0).onSuccess(tally);
        viewModel.reactToComment(state().getComments().get(0), "😂");
        repository.commentReactions.get(1).onError(new RuntimeException());
        assertEquals(tally, state().getComments().get(0).reactions());
    }

    @Test public void loadFetchesThePostThenTheFirstCommentPage() {
        viewModel.load("post-1");

        assertTrue(state().isLoading());
        assertEquals(1, repository.getPostCalls.size());

        repository.getPostCalls.get(0).onSuccess(post("post-1", 2));

        assertEquals("post-1", state().getPost().id());
        assertFalse(state().isLoading());
        assertEquals(1, repository.listCommentsCalls.size());
        assertNull(repository.listCommentsCursors.get(0));

        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(List.of(comment("comment-1")), "cursor-1"));

        assertEquals(List.of("comment-1"), commentIds(state().getComments()));
        assertTrue(state().hasMoreComments());
    }

    @Test public void aFailedPostLoadShowsTheErrorState() {
        viewModel.load("post-1");

        repository.getPostCalls.get(0).onError(new FeedApiException(404, "POST_NOT_FOUND"));

        assertTrue(state().isError());
        assertNull(state().getPost());
        assertTrue(repository.listCommentsCalls.isEmpty());
    }

    @Test public void loadMoreCommentsAppendsTheNextPage() {
        loadPostWithComments("cursor-1");

        viewModel.loadMoreComments();

        assertEquals("cursor-1", repository.listCommentsCursors.get(1));
        assertTrue(state().isLoadingMore());

        repository.listCommentsCalls.get(1).onSuccess(
                new FeedRepository.CommentPage(List.of(comment("comment-2")), null));

        assertEquals(List.of("comment-1", "comment-2"), commentIds(state().getComments()));
        assertFalse(state().hasMoreComments());
    }

    @Test public void loadMoreCommentsWithoutACursorDoesNothing() {
        loadPostWithComments(null);

        viewModel.loadMoreComments();

        assertEquals(1, repository.listCommentsCalls.size());
    }

    @Test public void loadMoreCommentsHaltsAfterErrorAndRetryPreservesCursorAndDeduplicates() {
        loadPostWithComments("cursor-1");

        viewModel.loadMoreComments();
        assertEquals(2, repository.listCommentsCalls.size());
        repository.listCommentsCalls.get(1).onError(new FeedApiException(500, "SERVER_ERROR"));
        assertTrue(state().isCommentsError());

        // Subsequent scroll calls do not spin an error loop while commentsError is active.
        viewModel.loadMoreComments();
        assertEquals(2, repository.listCommentsCalls.size());

        // User sends a new comment while page 2 hasn't loaded yet.
        viewModel.sendComment("new comment");
        repository.addCommentCalls.get(0).onSuccess(comment("comment-new"));

        // Retry resumes from cursor-1 rather than discarding loaded comments.
        viewModel.retryComments();
        assertEquals(3, repository.listCommentsCalls.size());
        assertEquals("cursor-1", repository.listCommentsCursors.get(2));

        // Final page also contains comment-new from server; deduplication prevents duplicates.
        repository.listCommentsCalls.get(2).onSuccess(
                new FeedRepository.CommentPage(
                        List.of(comment("comment-2"), comment("comment-new")), null));
        assertEquals(List.of("comment-1", "comment-new", "comment-2"),
                commentIds(state().getComments()));
    }

    @Test public void aBlankCommentIsNeverSent() {
        loadPostWithComments(null);

        viewModel.sendComment("   ");

        assertTrue(repository.addCommentCalls.isEmpty());
    }

    @Test public void anOverLongCommentIsNeverSent() {
        loadPostWithComments(null);

        viewModel.sendComment("a".repeat(FeedRules.MAX_COMMENT_LENGTH + 1));

        assertTrue(repository.addCommentCalls.isEmpty());
    }

    @Test public void aSentCommentIsAppendedAndCounted() {
        loadPostWithComments(null);

        viewModel.sendComment("  hello  ");

        assertTrue(state().isSending());
        assertEquals("hello", repository.addCommentBodies.get(0));

        repository.addCommentCalls.get(0).onSuccess(comment("comment-2"));

        assertEquals(List.of("comment-1", "comment-2"), commentIds(state().getComments()));
        assertEquals(2, state().getPost().commentCount());
        assertEquals(PostDetailViewModel.Outcome.COMMENT_SENT, outcome());
        assertFalse(state().isSending());
    }

    @Test public void commentingAndReactingPreserveAMultiPhotoCarousel() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(multiPhotoPost("post-1", 0));
        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(List.of(comment("comment-1")), null));

        viewModel.sendComment("hello");
        repository.addCommentCalls.get(0).onSuccess(comment("comment-2"));
        assertEquals(2, state().getPost().resolvedImages().size());

        viewModel.toggleReaction("\uD83D\uDC4D");
        assertEquals(2, state().getPost().resolvedImages().size());
        assertEquals("/api/v1/files/feed/second.jpg",
                state().getPost().resolvedImages().get(1).url());
    }

    @Test public void editingOwnCommentUpdatesBodyAndEditedAt() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 1));
        FeedRepository.Comment own = ownComment("comment-1", "before");
        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(List.of(own), null));

        viewModel.startEditComment(own);
        assertEquals("comment-1", state().getEditingComment().id());

        viewModel.sendComment("  after  ");
        assertEquals(1, repository.editCommentCalls.size());
        assertEquals("comment-1", repository.editCommentIds.get(0));
        assertEquals("after", repository.editCommentBodies.get(0));

        FeedRepository.Comment edited = new FeedRepository.Comment(
                "comment-1",
                "post-1",
                own.author(),
                "after",
                own.createdAt(),
                "2026-02-25T05:40:00Z",
                true);
        repository.editCommentCalls.get(0).onSuccess(edited);

        assertNull(state().getEditingComment());
        assertEquals("after", state().getComments().get(0).body());
        assertEquals("2026-02-25T05:40:00Z", state().getComments().get(0).editedAt());
        assertEquals(PostDetailViewModel.Outcome.COMMENT_EDITED, outcome());
    }

    @Test public void cancelEditCommentClearsBannerState() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 1));
        FeedRepository.Comment own = ownComment("comment-1", "before");
        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(List.of(own), null));

        viewModel.startEditComment(own);
        assertEquals(own, state().getEditingComment());

        viewModel.cancelEditComment();
        assertNull(state().getEditingComment());
    }

    @Test public void choosingAReplyWhileEditingLeavesEditModeAndUsesTheChosenParent() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 3));
        FeedRepository.Comment own = ownComment("comment-1", "before");
        FeedRepository.Comment other = comment("comment-2");
        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(List.of(own, other), null));

        viewModel.startEditComment(own);
        viewModel.replyTo(other);

        assertNull(state().getEditingComment());
        assertEquals(other, viewModel.replyTarget());
        viewModel.sendComment("a reply");
        assertTrue(repository.editCommentCalls.isEmpty());
        assertEquals(1, repository.addCommentCalls.size());
        assertEquals("a reply", repository.addCommentBodies.get(0));
        assertEquals(other.id(), repository.parents.get(0));
    }

    @Test public void detailMutationsPublishSyncEventsForFeedList() {
        List<FeedSyncBus.Event> events = new ArrayList<>();
        var sub = syncBus.observe().subscribe(events::add);

        loadPostWithComments(null);
        events.clear();

        viewModel.toggleReaction("\uD83D\uDC4D");
        repository.setReactionCalls.get(0).onSuccess(
                List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 1, true)));
        assertTrue(events.stream().anyMatch(e -> e instanceof FeedSyncBus.PostUpdated));

        viewModel.deletePost();
        repository.deletePostCalls.get(0).onComplete();
        assertTrue(events.stream().anyMatch(e -> e instanceof FeedSyncBus.PostDeleted));
        sub.dispose();
    }

    @Test public void syncBusPostUpdatedRefreshesDetailPost() {
        loadPostWithComments(null);
        FeedRepository.Post updated = new FeedRepository.Post(
                "post-1",
                new FeedRepository.Author("author-1", "An", null),
                "edited body",
                null,
                null,
                "2026-02-25T05:33:20Z",
                "2026-02-25T05:45:00Z",
                1,
                List.of(),
                true);
        syncBus.publish(new FeedSyncBus.PostUpdated(updated));

        assertEquals("edited body", state().getPost().body());
        assertEquals("2026-02-25T05:45:00Z", state().getPost().editedAt());
    }

    @Test public void aFailedCommentReportsFailureAndClearsSending() {
        loadPostWithComments(null);

        viewModel.sendComment("hello");
        repository.addCommentCalls.get(0).onError(new IllegalStateException("offline"));

        assertEquals(PostDetailViewModel.Outcome.COMMENT_FAILED, outcome());
        assertFalse(state().isSending());
        assertEquals(List.of("comment-1"), commentIds(state().getComments()));
    }

    @Test public void aRateLimitedCommentIsReportedSeparately() {
        loadPostWithComments(null);

        viewModel.sendComment("hello");
        repository.addCommentCalls.get(0).onError(new FeedApiException(429, null));

        assertEquals("COMMENT_RATE_LIMITED", outcome().name());
        assertFalse(state().isSending());
        assertEquals(List.of("comment-1"), commentIds(state().getComments()));
    }

    @Test public void aRateLimitedCommentKeepsItsClientCommentIdForTheRetry() {
        loadPostWithComments(null);

        viewModel.sendComment("hello");
        repository.addCommentCalls.get(0).onError(new FeedApiException(429, null));
        viewModel.sendComment("hello");

        assertEquals(repository.addCommentClientIds.get(0), repository.addCommentClientIds.get(1));
    }

    @Test public void theClientCommentIdChangesAfterASuccessfulSend() {
        loadPostWithComments(null);

        viewModel.sendComment("first");
        repository.addCommentCalls.get(0).onSuccess(comment("comment-2"));
        viewModel.sendComment("second");

        assertEquals(2, repository.addCommentClientIds.size());
        assertFalse(repository.addCommentClientIds.get(0)
                .equals(repository.addCommentClientIds.get(1)));
    }

    @Test public void theClientCommentIdSurvivesARetry() {
        loadPostWithComments(null);

        viewModel.sendComment("hello");
        repository.addCommentCalls.get(0).onError(new IllegalStateException("offline"));
        viewModel.sendComment("hello");

        assertEquals(repository.addCommentClientIds.get(0), repository.addCommentClientIds.get(1));
    }

    @Test public void deletingACommentRemovesItAndDecrementsTheCount() {
        loadPostWithComments(null);

        viewModel.deleteComment("comment-1");

        assertTrue(state().getComments().isEmpty());
        assertEquals(0, state().getPost().commentCount());
        assertEquals(1, repository.deleteCommentCalls.size());
    }

    @Test public void aRefusedCommentDeleteReloadsThePost() {
        loadPostWithComments(null);

        viewModel.deleteComment("comment-1");
        repository.deleteCommentCalls.get(0).onError(new IllegalStateException("forbidden"));

        assertEquals(PostDetailViewModel.Outcome.COMMENT_DELETE_FAILED, outcome());
        assertEquals(2, repository.getPostCalls.size());
        assertEquals(List.of("comment-1"), commentIds(state().getComments()));
        assertEquals(1, state().getPost().commentCount());

        // Even if the follow-up reload fails, the comment stays restored locally.
        repository.getPostCalls.get(1).onError(new IllegalStateException("offline"));
        assertEquals(List.of("comment-1"), commentIds(state().getComments()));
        assertEquals(1, state().getPost().commentCount());
        assertFalse(state().isError());
    }

    @Test public void deletingThePostReportsSuccess() {
        loadPostWithComments(null);

        viewModel.deletePost();
        repository.deletePostCalls.get(0).onComplete();

        assertEquals(PostDetailViewModel.Outcome.POST_DELETED, outcome());
    }

    @Test public void aRefusedPostDeleteReportsFailure() {
        loadPostWithComments(null);

        viewModel.deletePost();
        repository.deletePostCalls.get(0).onError(new IllegalStateException("forbidden"));

        assertEquals(PostDetailViewModel.Outcome.POST_DELETE_FAILED, outcome());
    }

    @Test public void aReactionFlipsBeforeTheServerAnswers() {
        loadPostWithComments(null);

        viewModel.toggleReaction("\uD83D\uDC4D");

        assertEquals(List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 1, true)),
                state().getPost().reactions());
        assertTrue(repository.setReactionActive.get(0));
    }

    @Test public void theServerTallyReplacesTheOptimisticOne() {
        loadPostWithComments(null);
        viewModel.toggleReaction("\uD83D\uDC4D");

        repository.setReactionCalls.get(0).onSuccess(
                List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 7, true)));

        assertEquals(List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 7, true)),
                state().getPost().reactions());
    }

    @Test public void aFailedReactionRestoresThePreviousTally() {
        loadPostWithComments(null);
        viewModel.toggleReaction("\uD83D\uDC4D");

        repository.setReactionCalls.get(0).onError(new IllegalStateException("offline"));

        assertTrue(state().getPost().reactions().isEmpty());
    }

    @Test public void aSecondTapWhileOneIsInFlightIsIgnored() {
        loadPostWithComments(null);

        viewModel.toggleReaction("\uD83D\uDC4D");
        viewModel.toggleReaction("\uD83D\uDC4D");

        assertEquals(1, repository.setReactionCalls.size());
        assertEquals(List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 1, true)),
                state().getPost().reactions());

        repository.setReactionCalls.get(0).onSuccess(
                List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 1, true)));
        viewModel.toggleReaction("\uD83D\uDC4D");

        assertEquals(2, repository.setReactionCalls.size());
        assertFalse(repository.setReactionActive.get(1));
    }

    @Test public void aFailedReactionAllowsTheNextTap() {
        loadPostWithComments(null);
        viewModel.toggleReaction("\uD83D\uDC4D");
        repository.setReactionCalls.get(0).onError(new IllegalStateException("offline"));

        viewModel.toggleReaction("\uD83D\uDC4D");

        assertEquals(2, repository.setReactionCalls.size());
        assertTrue(repository.setReactionActive.get(1));
    }

    @Test public void aReactionWithoutAPostDoesNothing() {
        viewModel.toggleReaction("\uD83D\uDC4D");

        assertTrue(repository.setReactionCalls.isEmpty());
    }

    @Test public void aFailedCommentsPageAfterThePostStillLoadedRaisesCommentsError() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 0));
        repository.listCommentsCalls.get(0).onError(new IllegalStateException("offline"));

        assertTrue(state().isCommentsError());
        assertFalse(state().isError());
        assertFalse(emptyCommentsCtaVisible());
    }

    @Test public void anEmptyCommentsSectionShowsItsCtaOnceActuallyLoaded() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 0));
        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(List.of(), null));

        assertFalse(state().isCommentsError());
        assertTrue(emptyCommentsCtaVisible());
    }

    @Test public void aFailedLoadMoreCommentsPageAlsoRaisesCommentsError() {
        loadPostWithComments("cursor-1");

        viewModel.loadMoreComments();
        repository.listCommentsCalls.get(1).onError(new IllegalStateException("offline"));

        assertTrue(state().isCommentsError());
        assertEquals(List.of("comment-1"), commentIds(state().getComments()));
    }

    @Test public void retryCommentsReloadsTheFirstPageAndClearsTheFlag() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 0));
        repository.listCommentsCalls.get(0).onError(new IllegalStateException("offline"));

        viewModel.retryComments();

        assertEquals(2, repository.listCommentsCalls.size());
        assertNull(repository.listCommentsCursors.get(1));
        assertTrue(state().isLoadingMore());
        assertFalse(state().isCommentsError());

        repository.listCommentsCalls.get(1).onSuccess(
                new FeedRepository.CommentPage(List.of(comment("comment-1")), null));

        assertFalse(state().isCommentsError());
        assertEquals(List.of("comment-1"), commentIds(state().getComments()));
        assertFalse(emptyCommentsCtaVisible());
    }

    @Test public void loadIfNeededPreservesPaginatedCommentsAcrossRecreation() {
        loadPostWithComments("cursor-1");
        viewModel.loadMoreComments();
        repository.listCommentsCalls.get(1).onSuccess(
                new FeedRepository.CommentPage(List.of(comment("comment-2")), "cursor-2"));

        viewModel.loadIfNeeded("post-1");

        assertEquals(1, repository.getPostCalls.size());
        assertEquals(List.of("comment-1", "comment-2"), commentIds(state().getComments()));
        assertTrue(state().hasMoreComments());

        viewModel.loadIfNeeded("post-2");
        assertEquals(2, repository.getPostCalls.size());
    }

    @Test public void getPostFailureWithExistingPostPreservesCursorAndEditingComment() {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 2));
        FeedRepository.Comment own = ownComment("comment-1", "editable");
        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(List.of(own, comment("comment-2")), "cursor-1"));
        viewModel.startEditComment(own);

        viewModel.load("post-1");
        repository.getPostCalls.get(1).onError(new IllegalStateException("offline"));

        assertFalse(state().isError());
        assertEquals("post-1", state().getPost().id());
        assertTrue(state().hasMoreComments());
        assertEquals("comment-1", state().getEditingComment().id());
    }

    /**
     * Mirrors the fragment's CTA condition so the test can pin when the empty-state
     * row may actually appear: the post loaded, no comment fetch in flight, and no
     * failed comment page.
     */
    private boolean emptyCommentsCtaVisible() {
        PostDetailViewModel.UiState state = state();
        return state.getPost() != null
                && !state.isLoading()
                && !state.isLoadingMore()
                && !state.isCommentsError()
                && state.getComments().isEmpty();
    }

    private void loadPostWithComments(String cursor) {
        viewModel.load("post-1");
        repository.getPostCalls.get(0).onSuccess(post("post-1", 1));
        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(List.of(comment("comment-1")), cursor));
    }

    private PostDetailViewModel.UiState state() {
        return viewModel.getUiState().getValue();
    }

    private PostDetailViewModel.Outcome outcome() {
        return viewModel.getOutcome().getValue();
    }

    private static List<String> commentIds(List<FeedRepository.Comment> comments) {
        return comments.stream().map(FeedRepository.Comment::id).toList();
    }

    private static FeedRepository.Post post(String id, int commentCount) {
        return new FeedRepository.Post(
                id,
                new FeedRepository.Author("author-1", "An", null),
                "body",
                null,
                "2026-02-25T05:33:20Z",
                commentCount,
                List.of(),
                false);
    }

    private static FeedRepository.Post multiPhotoPost(String id, int commentCount) {
        FeedRepository.Image first = new FeedRepository.Image(
                "/api/v1/files/feed/first.jpg", 10, 10, "image/jpeg");
        FeedRepository.Image second = new FeedRepository.Image(
                "/api/v1/files/feed/second.jpg", 10, 10, "image/jpeg");
        return new FeedRepository.Post(
                id,
                new FeedRepository.Author("author-1", "An", null),
                "body",
                first,
                List.of(first, second),
                null,
                "2026-02-25T05:33:20Z",
                null,
                commentCount,
                List.of(),
                false);
    }

    private static FeedRepository.Comment comment(String id) {
        return new FeedRepository.Comment(
                id,
                "post-1",
                new FeedRepository.Author("author-2", "Binh", null),
                "hello",
                "2026-02-25T05:34:20Z",
                false);
    }

    private static FeedRepository.Comment ownComment(String id, String body) {
        return new FeedRepository.Comment(
                id,
                "post-1",
                new FeedRepository.Author("author-1", "An", null),
                body,
                "2026-02-25T05:34:20Z",
                true);
    }
}
