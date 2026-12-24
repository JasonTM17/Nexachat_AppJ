package com.nexachat.feature.feed.viewmodel;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.inject.Inject;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.model.FeedSyncBus;
import com.nexachat.feature.feed.repository.FeedRepository;
/**
 * One post with its flat comments, plus reaction, comment add/edit/delete,
 * post delete, and live sync back to {@link FeedViewModel}.
 */
@HiltViewModel
public final class PostDetailViewModel extends ViewModel {

    /** What the screen has to tell the user after an action. */
    public enum Outcome {
        COMMENT_SENT,
        COMMENT_FAILED,
        COMMENT_REACTION_FAILED,
        COMMENT_RATE_LIMITED,
        COMMENT_EDITED,
        COMMENT_EDIT_FAILED,
        COMMENT_EDIT_RATE_LIMITED,
        COMMENT_DELETED,
        COMMENT_DELETE_FAILED,
        POST_DELETED,
        POST_DELETE_FAILED
    }

    /** One immutable snapshot of the detail screen. */
    public static final class UiState {
        @Nullable private final FeedRepository.Post post;
        private final List<FeedRepository.Comment> comments;
        private final boolean loading;
        private final boolean error;
        private final boolean loadingMore;
        private final boolean sending;
        @Nullable private final String nextCursor;
        private final boolean commentsError;
        @Nullable private final FeedRepository.Comment editingComment;

        public UiState(
                @Nullable FeedRepository.Post post,
                List<FeedRepository.Comment> comments,
                boolean loading,
                boolean error,
                boolean loadingMore,
                boolean sending,
                @Nullable String nextCursor,
                boolean commentsError) {
            this(post, comments, loading, error, loadingMore, sending,
                    nextCursor, commentsError, null);
        }

        public UiState(
                @Nullable FeedRepository.Post post,
                List<FeedRepository.Comment> comments,
                boolean loading,
                boolean error,
                boolean loadingMore,
                boolean sending,
                @Nullable String nextCursor,
                boolean commentsError,
                @Nullable FeedRepository.Comment editingComment) {
            this.post = post;
            this.comments = comments;
            this.loading = loading;
            this.error = error;
            this.loadingMore = loadingMore;
            this.sending = sending;
            this.nextCursor = nextCursor;
            this.commentsError = commentsError;
            this.editingComment = editingComment;
        }

        @Nullable public FeedRepository.Post getPost() { return post; }

        @NonNull public List<FeedRepository.Comment> getComments() { return comments; }

        public boolean isLoading() { return loading; }

        /** The post itself could not be loaded. */
        public boolean isError() { return error; }

        public boolean isLoadingMore() { return loadingMore; }

        public boolean isSending() { return sending; }

        public boolean hasMoreComments() { return nextCursor != null; }

        /** A comment page failed after the post is on screen. */
        public boolean isCommentsError() { return commentsError; }

        @Nullable public FeedRepository.Comment getEditingComment() { return editingComment; }

        @Nullable public String getNextCursor() { return nextCursor; }

        public UiState withPost(@Nullable FeedRepository.Post next) {
            return new UiState(next, comments, loading, error, loadingMore, sending,
                    nextCursor, commentsError, editingComment);
        }

        public UiState withEditingComment(@Nullable FeedRepository.Comment target) {
            return new UiState(post, comments, loading, error, loadingMore, sending,
                    nextCursor, commentsError, target);
        }

        public UiState withComments(
                List<FeedRepository.Comment> next, @Nullable String cursor, boolean busy) {
            return new UiState(post, next, loading, error, false, busy,
                    cursor, false, editingComment);
        }
    }

    private final FeedRepository repository;
    private final FeedSyncBus syncBus;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final MutableLiveData<UiState> uiState = new MutableLiveData<>(
            new UiState(null, List.of(), true, false, false, false, null, false, null));
    private final MutableLiveData<Outcome> outcome = new MutableLiveData<>();
    private String postId = "";
    private String clientCommentId = UUID.randomUUID().toString();
    private boolean reactionInFlight;
    private final java.util.Set<String> commentWrites = new java.util.HashSet<>();
    @Nullable private FeedRepository.Comment replyTarget;
    @Nullable private String submittedBody;

    @VisibleForTesting
    public PostDetailViewModel(@NonNull FeedRepository repository) {
        this(repository, new FeedSyncBus());
    }

    @Inject
    public PostDetailViewModel(@NonNull FeedRepository repository, @NonNull FeedSyncBus syncBus) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.syncBus = Objects.requireNonNull(syncBus, "syncBus");
        disposables.add(syncBus.observe()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onSyncEvent, ignored -> { }));
    }

    @NonNull public LiveData<UiState> getUiState() { return uiState; }

    /** One-shot result of the last action; consume with {@link #onOutcomeShown()}. */
    @NonNull public LiveData<Outcome> getOutcome() { return outcome; }

    /** Loads the post only when switching posts or when no post is loaded/loading yet. */
    public void loadIfNeeded(@NonNull String id) {
        UiState state = uiState.getValue();
        if (id.equals(postId) && state != null && (state.post != null || state.loading)) {
            return;
        }
        load(id);
    }

    /** Loads the post and its first comment page; safe to call again after a failure. */
    public void load(@NonNull String id) {
        if (!id.equals(postId)) {
            postId = id;
            replyTarget = null;
            submittedBody = null;
            clientCommentId = UUID.randomUUID().toString();
            uiState.setValue(new UiState(
                    null, List.of(), true, false, false, false, null, false, null));
        }
        disposables.add(repository.getPost(postId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(post -> {
                    UiState state = uiState.getValue();
                    uiState.setValue(new UiState(
                            post,
                            state == null ? List.of() : state.comments,
                            false, false, false, false,
                            state == null ? null : state.nextCursor,
                            false,
                            state == null ? null : state.editingComment));
                    syncBus.publish(new FeedSyncBus.PostUpdated(post));
                    loadComments(null);
                }, error -> {
                    UiState state = uiState.getValue();
                    FeedRepository.Post existingPost = state == null ? null : state.post;
                    uiState.setValue(new UiState(
                            existingPost,
                            state == null ? List.of() : state.comments,
                            false,
                            existingPost == null,
                            false,
                            false,
                            state == null ? null : state.nextCursor,
                            state != null && state.commentsError,
                            state == null ? null : state.editingComment));
                }));
    }

    public void loadMoreComments() {
        UiState state = uiState.getValue();
        if (state == null || state.loadingMore || state.commentsError || state.getNextCursor() == null) {
            return;
        }
        uiState.setValue(new UiState(state.post, state.comments, state.loading, state.error,
                true, state.sending, state.nextCursor, false, state.editingComment));
        loadComments(state.nextCursor);
    }

    /** Retries the failing comment page (or first page if none loaded); keeps the loaded post. */
    public void retryComments() {
        UiState state = uiState.getValue();
        if (state == null || state.loading || state.loadingMore || state.getPost() == null) {
            return;
        }
        String retryCursor = !state.comments.isEmpty() ? state.nextCursor : null;
        uiState.setValue(new UiState(state.post, state.comments, false, false, true, false,
                retryCursor, false, state.editingComment));
        loadComments(retryCursor);
    }

    @Nullable public FeedRepository.Comment replyTarget() { return replyTarget; }

    public void replyTo(@Nullable FeedRepository.Comment comment) {
        UiState state = uiState.getValue();
        if (state == null || state.sending) return;
        if (comment != null && !state.comments.contains(comment)) return;
        boolean changed = false;
        // Picking a reply switches the composer out of edit mode. Tapping Reply while
        // editing used to leave both the edit banner and the tapped action unchanged.
        if (comment != null && state.editingComment != null) {
            state = state.withEditingComment(null);
            changed = true;
        }
        if (!Objects.equals(replyTarget, comment)) {
            clientCommentId = UUID.randomUUID().toString();
            submittedBody = null;
            replyTarget = comment;
            changed = true;
        }
        if (changed) uiState.setValue(state);
    }

    private void updateComments(java.util.function.UnaryOperator<FeedRepository.Comment> change) {
        UiState state = uiState.getValue();
        if (state == null) return;
        List<FeedRepository.Comment> next = new ArrayList<>(state.comments);
        next.replaceAll(change);
        uiState.setValue(new UiState(state.post, List.copyOf(next), state.loading, state.error,
                state.loadingMore, state.sending, state.nextCursor, state.commentsError, state.editingComment));
    }

    public void reactToComment(FeedRepository.Comment comment, String emoji) {
        UiState state = uiState.getValue();
        if (state == null || !state.comments.contains(comment)
                || !FeedRules.canToggleReaction(comment.reactions(), emoji)
                || !commentWrites.add(comment.id())) return;
        boolean active = !FeedRules.hasReaction(comment.reactions(), emoji);
        disposables.add(repository.setCommentReaction(comment.id(), emoji, active)
                .subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    commentWrites.remove(comment.id());
                    updateComments(row -> row.id().equals(comment.id()) ? row.withReactions(result) : row);
                }, failure -> {
                    commentWrites.remove(comment.id());
                    outcome.setValue(Outcome.COMMENT_REACTION_FAILED);
                }));
    }

    public void startEditComment(@NonNull FeedRepository.Comment comment) {
        UiState state = uiState.getValue();
        if (state == null || !comment.mine()) {
            return;
        }
        if (state.sending) return;
        replyTo(null);
        uiState.setValue(state.withEditingComment(comment));
    }

    public void cancelEditComment() {
        UiState state = uiState.getValue();
        if (state == null || state.editingComment == null) {
            return;
        }
        uiState.setValue(state.withEditingComment(null));
    }

    public void sendComment(@Nullable String raw) {
        UiState state = uiState.getValue();
        if (state == null || state.sending || !FeedRules.canSubmitComment(raw)) {
            return;
        }
        String body = FeedRules.normalize(raw);
        if (body == null) {
            return;
        }
        if (state.editingComment != null) {
            saveEditedComment(state, state.editingComment, body);
            return;
        }
        uiState.setValue(new UiState(state.post, state.comments, state.loading, state.error,
                state.loadingMore, true, state.nextCursor, state.commentsError, null));
        if (submittedBody != null && !submittedBody.equals(body)) clientCommentId = UUID.randomUUID().toString();
        submittedBody = body;
        String parent = replyTarget == null ? null : replyTarget.id();
        String origin = postId;
        disposables.add(repository.addComment(postId, body, clientCommentId, parent)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(comment -> {
                    if (!postId.equals(origin)) return;
                    replyTarget = null;
                    submittedBody = null;
                    clientCommentId = UUID.randomUUID().toString();
                    UiState current = uiState.getValue();
                    List<FeedRepository.Comment> next = new ArrayList<>();
                    if (current != null) {
                        next.addAll(current.comments);
                    }
                    boolean duplicate = next.stream().anyMatch(row -> row.id().equals(comment.id()));
                    if (!duplicate) next.add(comment);
                    FeedRepository.Post post = current == null ? null : current.post;
                    FeedRepository.Post updatedPost = post == null
                            ? null
                            : duplicate ? post : withCommentCount(post, post.commentCount() + 1);
                    uiState.setValue(new UiState(
                            updatedPost,
                            List.copyOf(next),
                            false, false, false, false,
                            current == null ? null : current.nextCursor,
                            current != null && current.commentsError,
                            null));
                    if (updatedPost != null) {
                        syncBus.publish(new FeedSyncBus.PostUpdated(updatedPost));
                    }
                    outcome.setValue(Outcome.COMMENT_SENT);
                }, error -> {
                    if (!postId.equals(origin)) return;
                    UiState current = uiState.getValue();
                    uiState.setValue(new UiState(
                            current == null ? null : current.post,
                            current == null ? List.of() : current.comments,
                            false, false, false, false,
                            current == null ? null : current.nextCursor,
                            current != null && current.commentsError,
                            null));
                    outcome.setValue(FeedRules.isRateLimited(error)
                            ? Outcome.COMMENT_RATE_LIMITED
                            : Outcome.COMMENT_FAILED);
                }));
    }

    private void saveEditedComment(
            @NonNull UiState state,
            @NonNull FeedRepository.Comment target,
            @NonNull String body) {
        uiState.setValue(new UiState(state.post, state.comments, state.loading, state.error,
                state.loadingMore, true, state.nextCursor, state.commentsError, target));
        disposables.add(repository.editComment(target.id(), body)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(edited -> {
                    UiState current = uiState.getValue();
                    List<FeedRepository.Comment> next = new ArrayList<>();
                    if (current != null) {
                        for (FeedRepository.Comment row : current.comments) {
                            next.add(target.id().equals(row.id()) ? edited : row);
                        }
                    }
                    uiState.setValue(new UiState(
                            current == null ? null : current.post,
                            List.copyOf(next),
                            false, false, false, false,
                            current == null ? null : current.nextCursor,
                            current != null && current.commentsError,
                            null));
                    outcome.setValue(Outcome.COMMENT_EDITED);
                }, error -> {
                    UiState current = uiState.getValue();
                    uiState.setValue(new UiState(
                            current == null ? null : current.post,
                            current == null ? List.of() : current.comments,
                            false, false, false, false,
                            current == null ? null : current.nextCursor,
                            current != null && current.commentsError,
                            current == null ? target : current.editingComment));
                    outcome.setValue(FeedRules.isRateLimited(error)
                            ? Outcome.COMMENT_EDIT_RATE_LIMITED
                            : Outcome.COMMENT_EDIT_FAILED);
                }));
    }

    public void deleteComment(@NonNull String commentId) {
        UiState state = uiState.getValue();
        if (state == null) {
            return;
        }
        int removedIndex = -1;
        FeedRepository.Comment removedComment = null;
        List<FeedRepository.Comment> remaining = new ArrayList<>(state.comments.size());
        for (int i = 0; i < state.comments.size(); i++) {
            FeedRepository.Comment comment = state.comments.get(i);
            if (commentId.equals(comment.id()) && removedComment == null) {
                removedIndex = i;
                removedComment = comment;
            } else if (!commentId.equals(comment.id())) {
                remaining.add(comment);
            }
        }
        final int restoreIndex = removedIndex;
        final FeedRepository.Comment restoreComment = removedComment;
        final FeedRepository.Comment previousEditing = state.editingComment;
        FeedRepository.Comment nextEditing =
                state.editingComment != null && commentId.equals(state.editingComment.id())
                        ? null
                        : state.editingComment;
        FeedRepository.Post post = state.post;
        FeedRepository.Post updatedPost = post == null || restoreComment == null
                ? post
                : withCommentCount(post, Math.max(0, post.commentCount() - 1));
        uiState.setValue(new UiState(
                updatedPost,
                List.copyOf(remaining),
                state.loading, state.error, state.loadingMore, state.sending, state.nextCursor,
                state.commentsError, nextEditing));
        disposables.add(repository.deleteComment(commentId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        () -> {
                            if (updatedPost != null) {
                                syncBus.publish(new FeedSyncBus.PostUpdated(updatedPost));
                            }
                            if (replyTarget != null && commentId.equals(replyTarget.id())) replyTo(null);
                            updateComments(row -> !commentId.equals(row.parentCommentId()) ? row
                                    : new FeedRepository.Comment(row.id(), row.postId(), row.author(), row.body(),
                                            row.createdAt(), row.editedAt(), row.mine(), null, null, row.reactions()));
                            outcome.setValue(Outcome.COMMENT_DELETED);
                        },
                        error -> {
                            restoreDeletedComment(restoreComment, restoreIndex, previousEditing);
                            outcome.setValue(Outcome.COMMENT_DELETE_FAILED);
                            load(postId);
                        }));
    }

    private void restoreDeletedComment(
            @Nullable FeedRepository.Comment removedComment,
            int removedIndex,
            @Nullable FeedRepository.Comment previousEditing) {
        if (removedComment == null) {
            return;
        }
        UiState current = uiState.getValue();
        if (current == null) {
            return;
        }
        for (FeedRepository.Comment existing : current.comments) {
            if (removedComment.id().equals(existing.id())) {
                return;
            }
        }
        List<FeedRepository.Comment> restored = new ArrayList<>(current.comments.size() + 1);
        restored.addAll(current.comments);
        int insertAt = Math.max(0, Math.min(removedIndex, restored.size()));
        restored.add(insertAt, removedComment);
        FeedRepository.Post post = current.post;
        FeedRepository.Post restoredPost = post == null
                ? null
                : withCommentCount(post, post.commentCount() + 1);
        FeedRepository.Comment restoredEditing =
                current.editingComment != null ? current.editingComment : previousEditing;
        uiState.setValue(new UiState(
                restoredPost,
                List.copyOf(restored),
                current.loading, current.error, current.loadingMore, current.sending,
                current.nextCursor, current.commentsError, restoredEditing));
    }

    public void deletePost() {
        UiState state = uiState.getValue();
        if (state == null || state.post == null) {
            return;
        }
        String deletedPostId = state.post.id();
        disposables.add(repository.deletePost(deletedPostId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        () -> {
                            syncBus.publish(new FeedSyncBus.PostDeleted(deletedPostId));
                            outcome.setValue(Outcome.POST_DELETED);
                        },
                        error -> outcome.setValue(Outcome.POST_DELETE_FAILED)));
    }

    /**
     * Flips the caller's reaction at once, then adopts the server tally. A tap while the previous
     * reaction request is still in flight is ignored.
     */
    public void toggleReaction(@NonNull String emoji) {
        UiState state = uiState.getValue();
        FeedRepository.Post post = state == null ? null : state.post;
        if (post == null || reactionInFlight) {
            return;
        }
        if (!FeedRules.canToggleReaction(post.reactions(), emoji)) return;
        boolean active = !FeedRules.hasReaction(post.reactions(), emoji);
        reactionInFlight = true;
        FeedRepository.Post optimistic = withReactions(
                post, FeedRules.toggle(post.reactions(), emoji, active));
        uiState.setValue(state.withPost(optimistic));
        disposables.add(repository.setReaction(post.id(), emoji, active)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(reactions -> {
                    reactionInFlight = false;
                    UiState current = uiState.getValue();
                    if (current != null && current.post != null) {
                        FeedRepository.Post updated = withReactions(current.post, reactions);
                        uiState.setValue(current.withPost(updated));
                        syncBus.publish(new FeedSyncBus.PostUpdated(updated));
                    }
                }, error -> {
                    reactionInFlight = false;
                    UiState current = uiState.getValue();
                    if (current != null && current.post != null) {
                        FeedRepository.Post restored = withReactions(current.post, post.reactions());
                        uiState.setValue(current.withPost(restored));
                    }
                }));
    }

    public void onOutcomeShown() {
        outcome.setValue(null);
    }

    private void onSyncEvent(@NonNull FeedSyncBus.Event event) {
        UiState state = uiState.getValue();
        if (state == null || state.post == null) {
            return;
        }
        if (event instanceof FeedSyncBus.PostUpdated updated
                && state.post.id().equals(updated.post().id())
                && !state.post.equals(updated.post())) {
            uiState.setValue(state.withPost(updated.post()));
        }
    }

    private void loadComments(@Nullable String cursor) {
        disposables.add(repository.listComments(postId, FeedRules.COMMENT_PAGE_SIZE, cursor)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(page -> {
                    UiState state = uiState.getValue();
                    java.util.Map<String, FeedRepository.Comment> dedup =
                            new java.util.LinkedHashMap<>();
                    if (cursor != null && state != null) {
                        for (FeedRepository.Comment existing : state.comments) {
                            dedup.put(existing.id(), existing);
                        }
                    }
                    for (FeedRepository.Comment item : page.items()) {
                        dedup.putIfAbsent(item.id(), item);
                    }
                    uiState.setValue(new UiState(
                            state == null ? null : state.post,
                            List.copyOf(dedup.values()),
                            false, false, false, false,
                            page.nextCursor(),
                            false,
                            state == null ? null : state.editingComment));
                }, error -> {
                    UiState state = uiState.getValue();
                    // The post survived, so its error view must not swallow the comment
                    // failure: flag it separately or the empty CTA lies about a loaded list.
                    boolean postOnScreen = state != null && state.post != null;
                    uiState.setValue(new UiState(
                            state == null ? null : state.post,
                            state == null ? List.of() : state.comments,
                            false,
                            !postOnScreen && cursor == null,
                            false, false,
                            state == null ? null : state.nextCursor,
                            postOnScreen,
                            state == null ? null : state.editingComment));
                }));
    }

    private static FeedRepository.Post withCommentCount(
            FeedRepository.Post post, int commentCount) {
        return post.withCommentCount(commentCount);
    }

    private static FeedRepository.Post withReactions(
            FeedRepository.Post post, List<FeedRepository.Reaction> reactions) {
        return post.withReactions(reactions);
    }

    @Override
    protected void onCleared() {
        disposables.clear();
    }
}
