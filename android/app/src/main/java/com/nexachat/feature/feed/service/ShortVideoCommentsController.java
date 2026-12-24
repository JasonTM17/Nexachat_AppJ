package com.nexachat.feature.feed.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import java.util.Objects;
import com.nexachat.feature.feed.model.CommentComposerDraft;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.viewmodel.PostDetailViewModel;
/**
 * State holder for the in-place Shorts comments sheet. It reuses
 * {@link PostDetailViewModel} for loading, pagination, sending, reactions, edits and
 * deletes, and owns the composer session rules (edit draft restore, pending submission
 * text, reply/edit restore) so they stay unit-testable without Android views.
 */
public final class ShortVideoCommentsController {

    /** What the sheet has to tell the user after an action, mapped to strings by the view. */
    public enum Feedback {
        NONE,
        COMMENT_SENT,
        REACTION_FAILED,
        COMMENT_EDITED,
        COMMENT_FAILED,
        COMMENT_RATE_LIMITED,
        COMMENT_DELETED,
        COMMENT_DELETE_FAILED
    }

    /** Last submit failure kept on screen inside the sheet until the next attempt or edit. */
    public enum SubmissionError {
        NONE,
        FAILED,
        RATE_LIMITED
    }

    public record OutcomeResult(@NonNull Feedback feedback, @Nullable String composerText) { }

    public record CancelResult(boolean handled, @Nullable String composerText) { }

    public record ActionState(boolean applied, @Nullable String composerText) { }

    public record Snapshot(
            @Nullable String draftBeforeEdit,
            @Nullable String pendingSubmissionText,
            @Nullable String lastEditingCommentId,
            @Nullable String replyTargetId,
            @Nullable String editingCommentId,
            @NonNull SubmissionError submissionError) {
        public Snapshot(
                @Nullable String draftBeforeEdit,
                @Nullable String pendingSubmissionText,
                @Nullable String lastEditingCommentId,
                @Nullable String replyTargetId,
                @Nullable String editingCommentId) {
            this(draftBeforeEdit, pendingSubmissionText, lastEditingCommentId, replyTargetId,
                    editingCommentId, SubmissionError.NONE);
        }
    }

    private final PostDetailViewModel viewModel;
    private final String postId;
    private final int fallbackCommentCount;
    @Nullable private String draftBeforeEdit;
    @Nullable private String pendingSubmissionText;
    @Nullable private String lastEditingCommentId;
    @Nullable private String pendingRestoreReplyId;
    @Nullable private String pendingRestoreEditId;
    @NonNull private SubmissionError submissionError = SubmissionError.NONE;

    public ShortVideoCommentsController(
            @NonNull PostDetailViewModel viewModel,
            @NonNull String postId,
            int fallbackCommentCount) {
        this.viewModel = Objects.requireNonNull(viewModel, "viewModel");
        this.postId = Objects.requireNonNull(postId, "postId");
        this.fallbackCommentCount = Math.max(0, fallbackCommentCount);
    }

    public void start() {
        viewModel.loadIfNeeded(postId);
    }

    @NonNull public LiveData<PostDetailViewModel.UiState> uiState() {
        return viewModel.getUiState();
    }

    @NonNull public LiveData<PostDetailViewModel.Outcome> outcome() {
        return viewModel.getOutcome();
    }

    @Nullable public FeedRepository.Comment replyTarget() {
        return viewModel.replyTarget();
    }

    /** Inline submit error currently shown above the sheet composer. */
    @NonNull
    public SubmissionError submissionError() {
        return submissionError;
    }

    /** Clears the inline submit error after the user edits the draft or switches context. */
    public void clearSubmissionError() {
        submissionError = SubmissionError.NONE;
    }

    /** Header count: the loaded post's live tally, or the clip's count until it arrives. */
    public int displayCommentCount(@Nullable PostDetailViewModel.UiState state) {
        if (state != null && state.getPost() != null) {
            return Math.max(0, state.getPost().commentCount());
        }
        return fallbackCommentCount;
    }

    /** Empty CTA shows only once the list is known to be empty with no page still in flight. */
    public static boolean emptyCtaVisible(@Nullable PostDetailViewModel.UiState state) {
        return state != null && state.getPost() != null
                && !state.isLoading()
                && !state.isLoadingMore()
                && !state.isCommentsError()
                && state.getComments().isEmpty();
    }

    /** Sends the composer text; returns true only when a new submission actually started. */
    public boolean send(@Nullable String raw) {
        if (!FeedRules.canSubmitComment(raw)) return false;
        PostDetailViewModel.UiState before = viewModel.getUiState().getValue();
        viewModel.sendComment(raw);
        PostDetailViewModel.UiState after = viewModel.getUiState().getValue();
        if ((before == null || !before.isSending()) && after != null && after.isSending()) {
            pendingSubmissionText = raw;
            submissionError = SubmissionError.NONE;
            return true;
        }
        return false;
    }

    /** Starts editing an own comment, remembering the draft the composer held beforehand. */
    public void beginEdit(@NonNull FeedRepository.Comment comment, @Nullable String composerText) {
        PostDetailViewModel.UiState before = viewModel.getUiState().getValue();
        boolean wasEditing = before != null && before.getEditingComment() != null;
        String baseDraft = wasEditing ? draftBeforeEdit : (composerText == null ? "" : composerText);
        viewModel.startEditComment(comment);
        PostDetailViewModel.UiState after = viewModel.getUiState().getValue();
        if (after != null && after.getEditingComment() != null) {
            submissionError = SubmissionError.NONE;
        }
        if (!wasEditing) {
            draftBeforeEdit = after != null && after.getEditingComment() != null ? baseDraft : null;
        }
    }

    /**
     * Targets a reply. When a reply actually starts while editing, the pre-edit draft is
     * returned so the view can restore it (null means leave the composer text untouched).
     */
    @NonNull
    public ActionState reply(@NonNull FeedRepository.Comment row) {
        PostDetailViewModel.UiState before = viewModel.getUiState().getValue();
        boolean wasEditing = before != null && before.getEditingComment() != null;
        viewModel.replyTo(row);
        if (viewModel.replyTarget() == row) {
            lastEditingCommentId = null;
            submissionError = SubmissionError.NONE;
            return new ActionState(true, wasEditing ? takeDraftBeforeEdit() : null);
        }
        return new ActionState(false, null);
    }

    /** Cancels the active reply or edit banner; cancelling an edit restores the saved draft. */
    @NonNull public CancelResult cancelContext() {
        PostDetailViewModel.UiState state = viewModel.getUiState().getValue();
        if (state == null) return new CancelResult(false, null);
        if (viewModel.replyTarget() != null) {
            viewModel.replyTo(null);
            submissionError = SubmissionError.NONE;
            return new CancelResult(true, null);
        }
        if (state.getEditingComment() != null) {
            viewModel.cancelEditComment();
            lastEditingCommentId = null;
            submissionError = SubmissionError.NONE;
            return new CancelResult(true, takeDraftBeforeEdit());
        }
        return new CancelResult(false, null);
    }

    /**
     * Returns the comment body to load into the composer the first time a given comment
     * becomes the edit target; later renders keep whatever the user has typed since.
     */
    @Nullable public String syncEditing(@Nullable FeedRepository.Comment editing) {
        if (editing == null) {
            lastEditingCommentId = null;
            return null;
        }
        if (!Objects.equals(lastEditingCommentId, editing.id())) {
            lastEditingCommentId = editing.id();
            return editing.body() == null ? "" : editing.body();
        }
        return null;
    }

    /** Maps a one-shot view-model outcome to feedback and the composer text to apply. */
    @NonNull public OutcomeResult handleOutcome(
            @Nullable PostDetailViewModel.Outcome outcome, @Nullable String currentComposerText) {
        if (outcome == null) return new OutcomeResult(Feedback.NONE, null);
        return switch (outcome) {
            case COMMENT_REACTION_FAILED -> new OutcomeResult(Feedback.REACTION_FAILED, null);
            case COMMENT_SENT -> new OutcomeResult(
                    Feedback.COMMENT_SENT, finishSubmission(false, currentComposerText));
            case COMMENT_EDITED -> new OutcomeResult(
                    Feedback.COMMENT_EDITED, finishSubmission(true, currentComposerText));
            case COMMENT_FAILED, COMMENT_EDIT_FAILED -> {
                pendingSubmissionText = null;
                submissionError = SubmissionError.FAILED;
                yield new OutcomeResult(Feedback.COMMENT_FAILED, null);
            }
            case COMMENT_RATE_LIMITED, COMMENT_EDIT_RATE_LIMITED -> {
                pendingSubmissionText = null;
                submissionError = SubmissionError.RATE_LIMITED;
                yield new OutcomeResult(Feedback.COMMENT_RATE_LIMITED, null);
            }
            case COMMENT_DELETED -> {
                submissionError = SubmissionError.NONE;
                PostDetailViewModel.UiState state = viewModel.getUiState().getValue();
                String restored = null;
                if (draftBeforeEdit != null && state != null && state.getEditingComment() == null) {
                    restored = takeDraftBeforeEdit();
                    lastEditingCommentId = null;
                }
                yield new OutcomeResult(Feedback.COMMENT_DELETED, restored);
            }
            case COMMENT_DELETE_FAILED -> new OutcomeResult(Feedback.COMMENT_DELETE_FAILED, null);
            case POST_DELETED, POST_DELETE_FAILED -> new OutcomeResult(Feedback.NONE, null);
        };
    }

    @NonNull public Snapshot snapshot() {
        PostDetailViewModel.UiState state = viewModel.getUiState().getValue();
        FeedRepository.Comment reply = viewModel.replyTarget();
        FeedRepository.Comment editing = state == null ? null : state.getEditingComment();
        return new Snapshot(
                draftBeforeEdit,
                pendingSubmissionText,
                lastEditingCommentId,
                reply == null ? null : reply.id(),
                editing == null ? null : editing.id(),
                submissionError);
    }

    /** Restores the composer session saved before a configuration change or process death. */
    public void restore(@Nullable Snapshot snapshot) {
        if (snapshot == null) return;
        draftBeforeEdit = snapshot.draftBeforeEdit();
        pendingSubmissionText = snapshot.pendingSubmissionText();
        lastEditingCommentId = snapshot.lastEditingCommentId();
        submissionError = snapshot.submissionError();
        PostDetailViewModel.UiState state = viewModel.getUiState().getValue();
        if (snapshot.editingCommentId() != null
                && (state == null || state.getEditingComment() == null)) {
            pendingRestoreEditId = snapshot.editingCommentId();
        }
        if (snapshot.replyTargetId() != null && viewModel.replyTarget() == null) {
            pendingRestoreReplyId = snapshot.replyTargetId();
        }
    }

    /**
     * Re-enters a reply/edit target restored after process death once its comment row has
     * loaded. Runs on every render and clears the pending ids as soon as they are applied.
     */
    public void reapplyRestoredTargets(@Nullable PostDetailViewModel.UiState state) {
        if (state == null || (pendingRestoreEditId == null && pendingRestoreReplyId == null)) return;
        if (state.getPost() == null || state.isLoading()) return;
        if (pendingRestoreEditId != null && state.getEditingComment() == null) {
            FeedRepository.Comment target = findComment(state, pendingRestoreEditId);
            if (target != null && target.mine()) {
                pendingRestoreEditId = null;
                pendingRestoreReplyId = null;
                viewModel.startEditComment(target);
                return;
            }
        }
        if (pendingRestoreReplyId != null && viewModel.replyTarget() == null) {
            FeedRepository.Comment target = findComment(state, pendingRestoreReplyId);
            if (target != null) {
                pendingRestoreReplyId = null;
                viewModel.replyTo(target);
            }
        }
    }

    @NonNull
    private String finishSubmission(boolean edited, @Nullable String currentComposerText) {
        String next = CommentComposerDraft.afterSuccess(
                edited, pendingSubmissionText, currentComposerText, draftBeforeEdit);
        pendingSubmissionText = null;
        draftBeforeEdit = null;
        submissionError = SubmissionError.NONE;
        return next;
    }

    @Nullable
    private String takeDraftBeforeEdit() {
        String draft = draftBeforeEdit == null ? "" : draftBeforeEdit;
        draftBeforeEdit = null;
        return draft;
    }

    @Nullable
    private static FeedRepository.Comment findComment(
            @NonNull PostDetailViewModel.UiState state, @NonNull String id) {
        for (FeedRepository.Comment row : state.getComments()) {
            if (id.equals(row.id())) return row;
        }
        return null;
    }
}
