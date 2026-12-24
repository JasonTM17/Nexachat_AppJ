package com.nexachat.feature.feed.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import io.reactivex.rxjava3.android.plugins.RxAndroidPlugins;
import io.reactivex.rxjava3.plugins.RxJavaPlugins;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import com.nexachat.feature.feed.FakeFeedRepository;
import com.nexachat.feature.feed.model.FeedApiException;
import com.nexachat.feature.feed.model.FeedSyncBus;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.viewmodel.PostDetailViewModel;
/** Drives the Shorts comments controller against the real PostDetailViewModel and a fake repo. */
public final class ShortVideoCommentsControllerTest {

    @Rule public final InstantTaskExecutorRule instantTaskExecutorRule =
            new InstantTaskExecutorRule();

    private FakeFeedRepository repository;
    private FeedSyncBus syncBus;
    private PostDetailViewModel viewModel;
    private ShortVideoCommentsController controller;

    @Before public void setUp() {
        RxJavaPlugins.setIoSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setInitMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        RxAndroidPlugins.setMainThreadSchedulerHandler(ignored -> Schedulers.trampoline());
        repository = new FakeFeedRepository();
        syncBus = new FeedSyncBus();
        viewModel = new PostDetailViewModel(repository, syncBus);
        controller = new ShortVideoCommentsController(viewModel, "post-1", 7);
    }

    @After public void tearDown() {
        RxJavaPlugins.reset();
        RxAndroidPlugins.reset();
    }

    @Test public void headerCountUsesClipFallbackThenTracksLivePostCount() {
        assertEquals(7, controller.displayCommentCount(null));
        controller.start();
        assertEquals(7, controller.displayCommentCount(state()));

        repository.getPostCalls.get(0).onSuccess(post("post-1", 7));
        repository.listCommentsCalls.get(0).onSuccess(new FeedRepository.CommentPage(List.of(), null));
        assertEquals(7, controller.displayCommentCount(state()));

        assertTrue(controller.send("hello"));
        repository.addCommentCalls.get(0).onSuccess(comment("comment-new", "post-1", "Binh", "hello", false));
        assertEquals(8, controller.displayCommentCount(state()));

        viewModel.deleteComment("comment-new");
        assertEquals(7, controller.displayCommentCount(state()));
        repository.deleteCommentCalls.get(0).onComplete();
        assertEquals(7, controller.displayCommentCount(state()));
    }

    @Test public void emptyCtaVisibilityMatchesPostDetailStates() {
        assertFalse(ShortVideoCommentsController.emptyCtaVisible(null));
        controller.start();
        assertFalse(ShortVideoCommentsController.emptyCtaVisible(state()));

        repository.getPostCalls.get(0).onSuccess(post("post-1", 0));
        assertTrue(ShortVideoCommentsController.emptyCtaVisible(state()));

        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(
                        List.of(comment("comment-1", "post-1", "Binh", "hello", false)), "cursor-1"));
        assertFalse(ShortVideoCommentsController.emptyCtaVisible(state()));

        viewModel.loadMoreComments();
        assertFalse(ShortVideoCommentsController.emptyCtaVisible(state()));
        repository.listCommentsCalls.get(1).onError(new IllegalStateException("offline"));
        assertTrue(state().isCommentsError());
        assertFalse(ShortVideoCommentsController.emptyCtaVisible(state()));
    }

    @Test public void sendUsesClientCommentIdAndClearsComposerOnlyWhenUnchanged() {
        loadWith(List.of(), null, 1);

        assertTrue(controller.send("  hello  "));
        assertEquals("hello", repository.addCommentBodies.get(0));
        assertNull(repository.parents.get(0));
        String firstClientId = repository.addCommentClientIds.get(0);
        assertNotNull(firstClientId);
        assertFalse(firstClientId.isBlank());
        assertTrue(state().isSending());
        assertFalse("a second send while in flight must be ignored", controller.send("again"));

        repository.addCommentCalls.get(0).onSuccess(comment("comment-2", "post-1", "Binh", "hello", false));
        ShortVideoCommentsController.OutcomeResult result =
                controller.handleOutcome(outcome(), "  hello  ");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_SENT, result.feedback());
        assertEquals("", result.composerText());
        assertEquals(2, controller.displayCommentCount(state()));

        assertTrue(controller.send("first"));
        repository.addCommentCalls.get(1).onSuccess(comment("comment-3", "post-1", "Binh", "first", false));
        ShortVideoCommentsController.OutcomeResult typed =
                controller.handleOutcome(outcome(), "first and more");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_SENT, typed.feedback());
        assertEquals("first and more", typed.composerText());
    }

    @Test public void failedAndRateLimitedSendsReuseTheClientCommentIdForRetry() {
        loadWith(List.of(), null, 0);

        assertTrue(controller.send("hello"));
        String clientId = repository.addCommentClientIds.get(0);
        repository.addCommentCalls.get(0).onError(new IllegalStateException("offline"));
        ShortVideoCommentsController.OutcomeResult failed =
                controller.handleOutcome(outcome(), "hello");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_FAILED, failed.feedback());
        assertNull(failed.composerText());
        assertFalse(state().isSending());

        assertTrue(controller.send("hello"));
        assertEquals(clientId, repository.addCommentClientIds.get(1));
        repository.addCommentCalls.get(1).onError(new FeedApiException(429, null));
        ShortVideoCommentsController.OutcomeResult limited =
                controller.handleOutcome(outcome(), "hello");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_RATE_LIMITED, limited.feedback());
        assertNull(limited.composerText());

        assertTrue(controller.send("hello"));
        assertEquals(clientId, repository.addCommentClientIds.get(2));
        repository.addCommentCalls.get(2).onSuccess(comment("comment-2", "post-1", "Binh", "hello", false));
        controller.handleOutcome(outcome(), "hello");
        assertEquals(1, controller.displayCommentCount(state()));

        assertTrue(controller.send("second"));
        assertNotEquals(clientId, repository.addCommentClientIds.get(3));
    }

    @Test public void failedSendKeepsDraftSurfacesInlineErrorAndRetryReusesClientId() {
        loadWith(List.of(), null, 0);

        assertTrue(controller.send("offline draft"));
        String clientId = repository.addCommentClientIds.get(0);
        assertEquals(ShortVideoCommentsController.SubmissionError.NONE, controller.submissionError());
        repository.addCommentCalls.get(0).onError(new java.io.IOException("offline"));
        ShortVideoCommentsController.OutcomeResult failed =
                controller.handleOutcome(outcome(), "offline draft");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_FAILED, failed.feedback());
        assertNull("draft must stay in the composer for retry", failed.composerText());
        assertEquals(ShortVideoCommentsController.SubmissionError.FAILED,
                controller.submissionError());
        assertFalse(state().isSending());

        assertTrue("retry with the unchanged draft starts a new attempt",
                controller.send("offline draft"));
        assertEquals("starting a retry clears the inline error",
                ShortVideoCommentsController.SubmissionError.NONE, controller.submissionError());
        assertEquals("retry must reuse the idempotent clientCommentId",
                clientId, repository.addCommentClientIds.get(1));
        repository.addCommentCalls.get(1).onSuccess(
                comment("comment-new", "post-1", "Binh", "offline draft", false));
        ShortVideoCommentsController.OutcomeResult sent =
                controller.handleOutcome(outcome(), "offline draft");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_SENT, sent.feedback());
        assertEquals("", sent.composerText());
        assertEquals(ShortVideoCommentsController.SubmissionError.NONE, controller.submissionError());
        assertEquals(1, state().getComments().size());
    }

    @Test public void rateLimitedSendSurfacesInlineErrorUntilCleared() {
        loadWith(List.of(), null, 0);

        assertTrue(controller.send("hello"));
        repository.addCommentCalls.get(0).onError(new FeedApiException(429, null));
        ShortVideoCommentsController.OutcomeResult limited =
                controller.handleOutcome(outcome(), "hello");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_RATE_LIMITED, limited.feedback());
        assertNull(limited.composerText());
        assertEquals(ShortVideoCommentsController.SubmissionError.RATE_LIMITED,
                controller.submissionError());

        controller.clearSubmissionError();
        assertEquals(ShortVideoCommentsController.SubmissionError.NONE, controller.submissionError());
    }

    @Test public void snapshotRestoresInlineSubmissionErrorAcrossRecreation() {
        loadWith(List.of(), null, 0);
        assertTrue(controller.send("hello"));
        repository.addCommentCalls.get(0).onError(new IllegalStateException("offline"));
        controller.handleOutcome(outcome(), "hello");

        ShortVideoCommentsController.Snapshot snapshot = controller.snapshot();
        assertEquals(ShortVideoCommentsController.SubmissionError.FAILED,
                snapshot.submissionError());

        PostDetailViewModel restoredModel = new PostDetailViewModel(repository, syncBus);
        ShortVideoCommentsController restored =
                new ShortVideoCommentsController(restoredModel, "post-1", 0);
        restored.restore(snapshot);
        assertEquals(ShortVideoCommentsController.SubmissionError.FAILED,
                restored.submissionError());
    }

    @Test public void replyPassesParentCommentIdAndCancelClearsTheTarget() {
        FeedRepository.Comment parent = comment("comment-1", "post-1", "Binh", "hello", false);
        loadWith(List.of(parent), null, 1);

        ShortVideoCommentsController.ActionState reply = controller.reply(parent);
        assertTrue(reply.applied());
        assertNull(reply.composerText());
        assertEquals(parent, controller.replyTarget());

        assertTrue(controller.send("a reply"));
        assertEquals("comment-1", repository.parents.get(0));
        repository.addCommentCalls.get(0).onSuccess(
                new FeedRepository.Comment("comment-2", "post-1",
                        new FeedRepository.Author("author-1", "An", null), "a reply",
                        "2026-02-25T05:34:20Z", null, true, "comment-1", "Binh", List.of()));
        controller.handleOutcome(outcome(), "a reply");
        assertNull(controller.replyTarget());
        assertEquals(2, controller.displayCommentCount(state()));

        controller.reply(parent);
        ShortVideoCommentsController.CancelResult cancel = controller.cancelContext();
        assertTrue(cancel.handled());
        assertNull(cancel.composerText());
        assertNull(controller.replyTarget());
    }

    @Test public void replyWhileEditingRestoresThePreEditDraftAndLeavesEditMode() {
        FeedRepository.Comment own = ownComment("comment-1", "before");
        FeedRepository.Comment other = comment("comment-2", "post-1", "Binh", "other", false);
        loadWith(List.of(own, other), null, 2);

        controller.beginEdit(own, "my draft");
        assertEquals(own, state().getEditingComment());
        assertEquals("before", controller.syncEditing(own));

        ShortVideoCommentsController.ActionState reply = controller.reply(other);
        assertTrue(reply.applied());
        assertEquals("my draft", reply.composerText());
        assertNull(state().getEditingComment());
        assertEquals(other, controller.replyTarget());
        assertNull(controller.syncEditing(null));
    }

    @Test public void editFlowRestoresTheDraftOnCancelAndOnSuccess() {
        FeedRepository.Comment own = ownComment("comment-1", "before");
        loadWith(List.of(own), null, 1);

        controller.beginEdit(own, "draft");
        assertEquals(own, state().getEditingComment());
        assertEquals("before", controller.syncEditing(own));
        assertNull("later renders must not overwrite the user's edits", controller.syncEditing(own));

        ShortVideoCommentsController.CancelResult cancel = controller.cancelContext();
        assertTrue(cancel.handled());
        assertEquals("draft", cancel.composerText());
        assertNull(state().getEditingComment());

        controller.beginEdit(own, "draft-2");
        assertEquals("before", controller.syncEditing(own));
        assertTrue(controller.send("after"));
        assertEquals("comment-1", repository.editCommentIds.get(0));
        assertEquals("after", repository.editCommentBodies.get(0));
        FeedRepository.Comment edited = new FeedRepository.Comment(
                "comment-1", "post-1", own.author(), "after", own.createdAt(),
                "2026-02-25T05:40:00Z", true);
        repository.editCommentCalls.get(0).onSuccess(edited);
        ShortVideoCommentsController.OutcomeResult result =
                controller.handleOutcome(outcome(), "after");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_EDITED, result.feedback());
        assertEquals("draft-2", result.composerText());
        assertEquals("after", state().getComments().get(0).body());
        assertNull(state().getEditingComment());
    }

    @Test public void rateLimitedEditKeepsTheEditTargetAndReportsRateLimit() {
        FeedRepository.Comment own = ownComment("comment-1", "before");
        loadWith(List.of(own), null, 1);

        controller.beginEdit(own, "draft");
        controller.syncEditing(own);
        assertTrue(controller.send("after"));
        repository.editCommentCalls.get(0).onError(new FeedApiException(429, null));
        ShortVideoCommentsController.OutcomeResult result =
                controller.handleOutcome(outcome(), "after");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_RATE_LIMITED, result.feedback());
        assertEquals("comment-1", state().getEditingComment().id());
    }

    @Test public void reactUpdatesTheTallyAndFailureReportsReactionFeedback() {
        FeedRepository.Comment row = comment("comment-1", "post-1", "Binh", "hello", false);
        loadWith(List.of(row), null, 1);

        viewModel.reactToComment(row, "\uD83D\uDC4D");
        assertEquals(1, repository.commentReactions.size());
        List<FeedRepository.Reaction> tally = List.of(new FeedRepository.Reaction("\uD83D\uDC4D", 1, true));
        repository.commentReactions.get(0).onSuccess(tally);
        assertEquals(tally, state().getComments().get(0).reactions());

        viewModel.reactToComment(state().getComments().get(0), "\uD83D\uDE02");
        repository.commentReactions.get(1).onError(new IllegalStateException("offline"));
        ShortVideoCommentsController.OutcomeResult result =
                controller.handleOutcome(outcome(), "");
        assertEquals(ShortVideoCommentsController.Feedback.REACTION_FAILED, result.feedback());
        assertEquals(tally, state().getComments().get(0).reactions());
    }

    @Test public void deletingAnEditedCommentRestoresTheDraftAndDecrementsTheCount() {
        FeedRepository.Comment own = ownComment("comment-1", "before");
        loadWith(List.of(own), null, 1);

        controller.beginEdit(own, "draft");
        controller.syncEditing(own);
        viewModel.deleteComment("comment-1");
        assertTrue(state().getComments().isEmpty());
        assertEquals(0, controller.displayCommentCount(state()));
        assertNull(state().getEditingComment());

        repository.deleteCommentCalls.get(0).onComplete();
        ShortVideoCommentsController.OutcomeResult result =
                controller.handleOutcome(outcome(), "before");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_DELETED, result.feedback());
        assertEquals("draft", result.composerText());
    }

    @Test public void refusedDeleteRestoresTheCommentAndReportsFailure() {
        FeedRepository.Comment own = ownComment("comment-1", "before");
        loadWith(List.of(own), null, 1);

        viewModel.deleteComment("comment-1");
        repository.deleteCommentCalls.get(0).onError(new IllegalStateException("forbidden"));
        ShortVideoCommentsController.OutcomeResult result =
                controller.handleOutcome(outcome(), "");
        assertEquals(ShortVideoCommentsController.Feedback.COMMENT_DELETE_FAILED, result.feedback());
        assertEquals(1, state().getComments().size());
        assertEquals(1, controller.displayCommentCount(state()));
        // The view-model reloads the post after a refused delete; resolve it cleanly.
        repository.getPostCalls.get(1).onSuccess(post("post-1", 1));
        repository.listCommentsCalls.get(1).onSuccess(
                new FeedRepository.CommentPage(List.of(own), null));
        assertEquals(1, controller.displayCommentCount(state()));
    }

    @Test public void paginationLoadMoreAndRetryStatesFlowThroughTheController() {
        FeedRepository.Comment first = comment("comment-1", "post-1", "Binh", "hello", false);
        loadWith(List.of(first), "cursor-1", 2);

        assertTrue(state().hasMoreComments());
        viewModel.loadMoreComments();
        assertTrue(state().isLoadingMore());
        repository.listCommentsCalls.get(1).onError(new IllegalStateException("offline"));
        assertTrue(state().isCommentsError());
        assertFalse(state().isLoadingMore());
        assertFalse(ShortVideoCommentsController.emptyCtaVisible(state()));

        viewModel.retryComments();
        assertTrue(state().isLoadingMore());
        assertFalse(state().isCommentsError());
        repository.listCommentsCalls.get(2).onSuccess(new FeedRepository.CommentPage(
                List.of(comment("comment-2", "post-1", "Chi", "more", false)), null));
        assertFalse(state().hasMoreComments());
        assertEquals(2, state().getComments().size());
        assertEquals(2, controller.displayCommentCount(state()));
    }

    @Test public void snapshotReappliesReplyAndEditTargetsAfterProcessDeath() {
        FeedRepository.Comment own = ownComment("comment-1", "before");
        FeedRepository.Comment other = comment("comment-2", "post-1", "Binh", "other", false);
        loadWith(List.of(own, other), null, 2);

        controller.beginEdit(own, "base draft");
        controller.syncEditing(own);
        ShortVideoCommentsController.Snapshot editSnapshot = controller.snapshot();
        assertEquals("base draft", editSnapshot.draftBeforeEdit());
        assertEquals("comment-1", editSnapshot.lastEditingCommentId());
        assertEquals("comment-1", editSnapshot.editingCommentId());

        // Simulate a fresh process: new ViewModel + controller restored from the snapshot.
        PostDetailViewModel restoredModel = new PostDetailViewModel(repository, syncBus);
        ShortVideoCommentsController restored =
                new ShortVideoCommentsController(restoredModel, "post-1", 2);
        restored.restore(editSnapshot);
        restored.start();
        repository.getPostCalls.get(1).onSuccess(post("post-1", 2));
        repository.listCommentsCalls.get(1).onSuccess(
                new FeedRepository.CommentPage(List.of(own, other), null));
        restored.reapplyRestoredTargets(restoredModel.getUiState().getValue());
        assertEquals("comment-1", restoredModel.getUiState().getValue().getEditingComment().id());
        assertNull("restored editing id keeps the restored draft instead of overwriting it",
                restored.syncEditing(restoredModel.getUiState().getValue().getEditingComment()));
        assertTrue(restored.send("updated"));
        repository.editCommentCalls.get(0).onSuccess(new FeedRepository.Comment(
                "comment-1", "post-1", own.author(), "updated", own.createdAt(),
                "2026-02-25T05:40:00Z", true));
        ShortVideoCommentsController.OutcomeResult result = restored.handleOutcome(
                restoredModel.getOutcome().getValue(), "updated");
        assertEquals("base draft", result.composerText());

        // Reply target restored after process death once its row loads.
        PostDetailViewModel replyModel = new PostDetailViewModel(repository, syncBus);
        ShortVideoCommentsController replyController =
                new ShortVideoCommentsController(replyModel, "post-1", 2);
        replyController.restore(new ShortVideoCommentsController.Snapshot(
                null, null, null, "comment-2", null));
        replyController.start();
        repository.getPostCalls.get(2).onSuccess(post("post-1", 2));
        repository.listCommentsCalls.get(2).onSuccess(
                new FeedRepository.CommentPage(List.of(own, other), null));
        replyController.reapplyRestoredTargets(replyModel.getUiState().getValue());
        assertEquals(other, replyModel.replyTarget());
        assertTrue(replyController.send("reply after restore"));
        assertEquals("comment-2", repository.parents.get(repository.parents.size() - 1));
    }

    private void loadWith(List<FeedRepository.Comment> comments, String nextCursor, int count) {
        controller.start();
        repository.getPostCalls.get(0).onSuccess(post("post-1", count));
        repository.listCommentsCalls.get(0).onSuccess(
                new FeedRepository.CommentPage(comments, nextCursor));
    }

    private PostDetailViewModel.UiState state() {
        return viewModel.getUiState().getValue();
    }

    private PostDetailViewModel.Outcome outcome() {
        return viewModel.getOutcome().getValue();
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

    private static FeedRepository.Comment comment(
            String id, String postId, String authorName, String body, boolean mine) {
        return new FeedRepository.Comment(
                id,
                postId,
                new FeedRepository.Author("author-2", authorName, null),
                body,
                "2026-02-25T05:34:20Z",
                mine);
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
