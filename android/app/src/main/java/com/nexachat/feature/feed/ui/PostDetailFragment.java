package com.nexachat.feature.feed.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.view.Menu;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.SafeNavigation;
import com.nexachat.core.ui.components.A11yContainerRules;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.databinding.FragmentPostDetailBinding;
import com.nexachat.feature.media.model.MediaViewerItem;
import com.nexachat.feature.safety.ui.ReportSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import java.util.Objects;
import javax.inject.Inject;
import okhttp3.OkHttpClient;
import com.nexachat.feature.feed.adapter.CommentAdapter;
import com.nexachat.feature.feed.adapter.CommentsEmptyAdapter;
import com.nexachat.feature.feed.adapter.PostAdapter;
import com.nexachat.feature.feed.adapter.ReactionPeopleSheet;
import com.nexachat.feature.feed.model.CommentComposerDraft;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.model.ShortVideoLinks;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.service.FeedVideoController;
import com.nexachat.feature.feed.viewmodel.PostDetailViewModel;
/**
 * One post with its flat comments, Chat-style pill composer, inline comment editing,
 * Media3 video playback, author profile sheets, and live sync back to PublicFeedFragment.
 */
@AndroidEntryPoint
public final class PostDetailFragment extends Fragment implements ReportSheetFragment.Host {

    public static final String ARG_POST_ID = "postId";

    private static final int MENU_EDIT = 1;
    private static final int MENU_DELETE = 2;
    private static final int MENU_REPORT = 3;
    private static final int MENU_MESSAGE = 4;
    private static final int MENU_COPY = 5;
    private static final String STATE_EDITING_COMMENT_ID = "editing_comment_id";
    private static final String STATE_DRAFT_BEFORE_EDIT = "draft_before_edit";
    private static final String STATE_PENDING_SUBMISSION_TEXT = "pending_submission_text";
    private static final String STATE_PLACE_NEW_POST_AT_TOP = "state_place_new_post_at_top";

    private FragmentPostDetailBinding binding;
    private PostDetailViewModel viewModel;
    private PostAdapter postAdapter;
    private CommentAdapter commentAdapter;
    private CommentsEmptyAdapter commentsEmptyAdapter;
    @Nullable private FeedVideoController videoController;
    @Nullable private String lastEditingCommentId;
    @Nullable private String draftBeforeEdit;
    @Nullable private String pendingSubmissionText;
    private boolean pendingSentCommentScroll;
    private int sentCommentBaseline = -1;
    private boolean commentsErrorShown;
    private boolean placeNewPostAtTop = true;
    private final CompositeDisposable chatOpens = new CompositeDisposable();
    private final com.nexachat.core.common.ViewDialogTracker dialogTracker =
            new com.nexachat.core.common.ViewDialogTracker();
    private boolean openingChat;

    @Inject public ContactsRepository contactsRepository;
    @Inject public ConversationRepository conversationRepository;
    @Inject public OkHttpClient okHttpClient;

    public PostDetailFragment() {
        super(R.layout.fragment_post_detail);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            placeNewPostAtTop = savedInstanceState.getBoolean(STATE_PLACE_NEW_POST_AT_TOP);
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (savedInstanceState != null) {
            lastEditingCommentId = savedInstanceState.getString(STATE_EDITING_COMMENT_ID);
            if (savedInstanceState.containsKey(STATE_DRAFT_BEFORE_EDIT)) {
                draftBeforeEdit = savedInstanceState.getString(STATE_DRAFT_BEFORE_EDIT, "");
            }
            if (savedInstanceState.containsKey(STATE_PENDING_SUBMISSION_TEXT)) {
                pendingSubmissionText = savedInstanceState.getString(STATE_PENDING_SUBMISSION_TEXT, "");
            }
        }
        binding = FragmentPostDetailBinding.bind(view);
        viewModel = new ViewModelProvider(this).get(PostDetailViewModel.class);
        videoController = new FeedVideoController(requireContext(), okHttpClient);

        binding.detailToolbar.setNavigationOnClickListener(
                ignored -> NavHostFragment.findNavController(this).navigateUp());
        postAdapter = new PostAdapter(new PostAdapter.Listener() {
            @Override public void onOpenPost(@NonNull FeedRepository.Post post) { }

            @Override public void onPostMenu(@NonNull FeedRepository.Post post, @NonNull View anchor) {
                showPostMenu(post, anchor);
            }

            @Override public void onReactionPeople(
                    @NonNull FeedRepository.Post post, @NonNull String emoji) {
                ReactionPeopleSheet.show(getChildFragmentManager(), post.id(), emoji);
            }

            @Override public void onReactionTap(
                    @NonNull FeedRepository.Post post, @NonNull String emoji) {
                viewModel.toggleReaction(emoji);
            }

            @Override public void onOpenAuthor(
                    @NonNull FeedRepository.Author author, boolean isMine) {
                openAuthorSheet(author, isMine);
            }

            @Override public void onShareToChat(@NonNull FeedRepository.Post post) {
                sharePostToChat(post);
            }

            @Override public void onOpenPhoto(@NonNull FeedRepository.Post post, int index) {
                openPostPhotos(post, index);
            }
        }, videoController);
        commentAdapter = new CommentAdapter(new CommentAdapter.Listener() {
            @Override public void react(FeedRepository.Comment row, String emoji) {
                viewModel.reactToComment(row, emoji);
            }

            @Override public void reply(FeedRepository.Comment row) {
                PostDetailViewModel.UiState before = viewModel.getUiState().getValue();
                boolean wasEditing = before != null && before.getEditingComment() != null;
                viewModel.replyTo(row);
                if (viewModel.replyTarget() == row) {
                    if (wasEditing) restoreDraftAfterEdit();
                    binding.detailInput.requestFocus();
                    binding.detailInput.post(() -> {
                        if (binding == null || !isAdded()) return;
                        android.view.inputmethod.InputMethodManager imm = requireContext().getSystemService(
                                android.view.inputmethod.InputMethodManager.class);
                        if (imm != null) {
                            imm.showSoftInput(binding.detailInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                        }
                    });
                }
            }

            @Override public void jumpTo(String id) {
                var rows = commentAdapter.getCurrentList();
                for (int i = 0; i < rows.size(); i++) {
                    if (rows.get(i).id().equals(id)) {
                        binding.detailList.scrollToPosition(postAdapter.getItemCount() + i);
                        return;
                    }
                }
            }

            @Override
            public void onCommentMenu(
                    @NonNull FeedRepository.Comment comment, @NonNull View anchor) {
                showCommentMenu(comment, anchor);
            }

            @Override
            public void onOpenAuthor(@NonNull FeedRepository.Author author, boolean isMine) {
                openAuthorSheet(author, isMine);
            }
        });
        commentsEmptyAdapter = new CommentsEmptyAdapter(() -> {
            if (binding != null) {
                binding.detailInput.requestFocus();
            }
        });
        binding.detailList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.detailList.setAdapter(
                new ConcatAdapter(postAdapter, commentAdapter, commentsEmptyAdapter));
        A11yContainerRules.suppressFocusTarget(binding.detailList);
        binding.detailList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (binding == null) {
                    return;
                }
                LinearLayoutManager layout =
                        (LinearLayoutManager) recyclerView.getLayoutManager();
                RecyclerView.Adapter<?> listAdapter = recyclerView.getAdapter();
                if (layout != null && listAdapter != null
                        && layout.findLastVisibleItemPosition()
                                >= listAdapter.getItemCount() - 3) {
                    viewModel.loadMoreComments();
                }
            }

            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    autoplayVisiblePostVideo();
                }
            }
        });
        binding.detailSend.setOnClickListener(ignored -> sendComment());
        binding.detailInput.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                refreshSendEnabled();
            }
        });
        binding.detailCancelEdit.setOnClickListener(ignored -> {
            if (viewModel.replyTarget() != null) {
                viewModel.replyTo(null);
                return;
            }
            viewModel.cancelEditComment();
            restoreDraftAfterEdit();
        });
        binding.detailError.setMessage(getString(R.string.feed_error));
        binding.detailError.setOnRetry(() -> viewModel.load(requirePostId()));

        getParentFragmentManager().setFragmentResultListener(
                PublicFeedFragment.RESULT_POST_EDITED, getViewLifecycleOwner(),
                (key, result) -> snackbar(R.string.feed_post_edited));
        getChildFragmentManager().setFragmentResultListener(
                AuthorProfileSheetFragment.RESULT_FILTER_AUTHOR, getViewLifecycleOwner(),
                (key, result) -> {
                    getParentFragmentManager().setFragmentResult(
                            AuthorProfileSheetFragment.RESULT_FILTER_AUTHOR, result);
                    NavHostFragment.findNavController(this).navigateUp();
                });
        getChildFragmentManager().setFragmentResultListener(
                ShareToChatBottomSheet.RESULT_KEY, getViewLifecycleOwner(), (key, result) -> {
                    String action = result.getString(ShareToChatBottomSheet.RESULT_ACTION);
                    if (ShareToChatBottomSheet.ACTION_CONVERSATION.equals(action)) {
                        String conversationId = result.getString(ShareToChatBottomSheet.RESULT_CONVERSATION_ID);
                        String text = result.getString(ShareToChatBottomSheet.RESULT_SHARE_TEXT, "");
                        if (conversationId != null && !conversationId.isBlank()) {
                            Bundle args = new Bundle();
                            args.putString("conversationId", conversationId);
                            args.putString(ShortVideoLinks.ARG_SHARE_LINK, text);
                            SafeNavigation.navigateIfAt(
                                    this, R.id.postDetailFragment, R.id.chatFragment, args);
                        }
                    } else if (ShareToChatBottomSheet.ACTION_COPY.equals(action)) {
                        String text = result.getString(ShareToChatBottomSheet.RESULT_SHARE_TEXT, "");
                        if (!text.isEmpty() && getContext() != null) {
                            ClipboardManager clipboard = ContextCompat.getSystemService(
                                    requireContext(), ClipboardManager.class);
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(
                                        ClipData.newPlainText(getString(R.string.feed_title), text));
                                snackbar(R.string.short_video_link_copied);
                            }
                        }
                    }
                });

        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        viewModel.getOutcome().observe(getViewLifecycleOwner(), this::handleOutcome);
        viewModel.loadIfNeeded(requirePostId());
    }

    private void render(@NonNull PostDetailViewModel.UiState state) {
        if (binding == null) {
            return;
        }
        FeedRepository.Post post = state.getPost();
        PostAdapter adapter = postAdapter;
        adapter.submitList(post == null ? List.of() : List.of(post),
                post == null ? null : () -> {
                    if (placeNewPostAtTop) {
                        showPostFromTop(adapter);
                    }
                    if (binding != null) {
                        binding.detailList.post(this::autoplayVisiblePostVideo);
                    }
                });
        boolean scrollToSentComment = pendingSentCommentScroll && sentCommentBaseline >= 0
                && state.getComments().size() > sentCommentBaseline;
        if (scrollToSentComment) {
            pendingSentCommentScroll = false;
            sentCommentBaseline = -1;
        }
        commentAdapter.submitList(state.getComments(),
                scrollToSentComment ? this::showNewestComment : null);
        binding.detailLoading.setVisibility(
                state.isLoading() && post == null ? View.VISIBLE : View.GONE);
        binding.detailError.setVisibility(state.isError() && post == null ? View.VISIBLE : View.GONE);
        commentsEmptyAdapter.setShown(emptyCommentsCtaVisible(state));
        binding.detailList.setVisibility(post == null ? View.GONE : View.VISIBLE);
        binding.detailComposer.setVisibility(post == null ? View.GONE : View.VISIBLE);
        refreshSendEnabled();

        FeedRepository.Comment editing = state.getEditingComment();
        FeedRepository.Comment reply = viewModel.replyTarget();
        binding.detailCancelEdit.setEnabled(!state.isSending());
        binding.detailCancelEdit.setContentDescription(getString(
                reply == null ? R.string.cd_cancel_edit : R.string.cd_cancel_reply));
        if (reply != null && editing == null) {
            binding.detailEditBanner.setVisibility(View.VISIBLE);
            binding.detailEditLabel.setText(getString(R.string.feed_comment_parent,
                    reply.author().displayName() == null ? "…" : reply.author().displayName()));
            binding.detailEditPreview.setMaxLines(2);
            binding.detailEditPreview.setText(reply.body());
        } else if (editing == null) {
            binding.detailEditBanner.setVisibility(View.GONE);
            if (lastEditingCommentId != null) {
                lastEditingCommentId = null;
            }
        } else {
            binding.detailEditBanner.setVisibility(View.VISIBLE);
            binding.detailEditLabel.setText(R.string.feed_editing_comment);
            binding.detailEditPreview.setMaxLines(2);
            binding.detailEditPreview.setText(editing.body() == null ? "" : editing.body());
            if (!Objects.equals(lastEditingCommentId, editing.id())) {
                lastEditingCommentId = editing.id();
                String text = editing.body() == null ? "" : editing.body();
                binding.detailInput.setText(text);
                binding.detailInput.setSelection(text.length());
                binding.detailInput.requestFocus();
            }
        }

        renderCommentsFeedback(state, post);
    }

    private void refreshSendEnabled() {
        if (binding == null || viewModel == null) return;
        PostDetailViewModel.UiState state = viewModel.getUiState().getValue();
        boolean sending = state != null && state.isSending();
        boolean enabled = !sending && FeedRules.canSubmitComment(composerText());
        binding.detailSend.setEnabled(enabled);
        binding.detailSend.setAlpha(enabled ? 1f : 0.38f);
    }

    private void showPostFromTop(@NonNull PostAdapter adapter) {
        if (binding == null || postAdapter != adapter || !placeNewPostAtTop) {
            return;
        }
        placeNewPostAtTop = false;
        LinearLayoutManager layout = (LinearLayoutManager) binding.detailList.getLayoutManager();
        if (layout != null) {
            layout.scrollToPositionWithOffset(0, 0);
        }
    }

    /**
     * The composer CTA only counts as visible once the comment list is known: the
     * post on screen, nothing still loading, and no failed comment page.
     */
    private boolean emptyCommentsCtaVisible(@NonNull PostDetailViewModel.UiState state) {
        return state.getPost() != null
                && !state.isLoading()
                && !state.isLoadingMore()
                && !state.isCommentsError()
                && state.getComments().isEmpty();
    }

    /** One retry banner per failed comment page, shown only under a loaded post. */
    private void renderCommentsFeedback(
            @NonNull PostDetailViewModel.UiState state, @Nullable FeedRepository.Post post) {
        if (state.isCommentsError() && post != null) {
            if (!commentsErrorShown) {
                commentsErrorShown = true;
                makeSnackbar(R.string.feed_error, Snackbar.LENGTH_LONG)
                        .setAction(R.string.action_retry, ignored -> viewModel.retryComments())
                        .show();
            }
            return;
        }
        commentsErrorShown = false;
    }

    private void sendComment() {
        CharSequence raw = binding.detailInput.getText();
        String body = raw == null ? "" : raw.toString();
        if (!FeedRules.canSubmitComment(body)) {
            return;
        }
        PostDetailViewModel.UiState before = viewModel.getUiState().getValue();
        viewModel.sendComment(body);
        PostDetailViewModel.UiState after = viewModel.getUiState().getValue();
        if ((before == null || !before.isSending()) && after != null && after.isSending()) {
            pendingSubmissionText = body;
            pendingSentCommentScroll = true;
            sentCommentBaseline = before == null ? 0 : before.getComments().size();
        }
    }

    /**
     * Posted comments append to the end of the loaded list; scroll there once the
     * adapter diff commits so the author sees the new row instead of an unchanged
     * viewport (and the snackbar announces the success for TalkBack users).
     */
    private void showNewestComment() {
        if (binding == null) {
            return;
        }
        int index = commentAdapter.getItemCount() - 1;
        if (index < 0) {
            return;
        }
        binding.detailList.smoothScrollToPosition(postAdapter.getItemCount() + index);
    }

    private void beginEditComment(@NonNull FeedRepository.Comment comment) {
        PostDetailViewModel.UiState before = viewModel.getUiState().getValue();
        boolean wasEditing = before != null && before.getEditingComment() != null;
        String baseDraft = wasEditing ? draftBeforeEdit : composerText();
        viewModel.startEditComment(comment);
        PostDetailViewModel.UiState after = viewModel.getUiState().getValue();
        if (!wasEditing) {
            // Keep the original composer text only when editing actually started;
            // a rejected start (for example while another comment is sending) changes nothing.
            draftBeforeEdit = after != null && after.getEditingComment() != null ? baseDraft : null;
        }
    }

    @NonNull
    private String composerText() {
        if (binding == null) return "";
        CharSequence text = binding.detailInput.getText();
        return text == null ? "" : text.toString();
    }

    private void restoreDraftAfterEdit() {
        if (binding == null) return;
        String draft = draftBeforeEdit == null ? "" : draftBeforeEdit;
        draftBeforeEdit = null;
        binding.detailInput.setText(draft);
        binding.detailInput.setSelection(draft.length());
    }

    private void finishSubmission(boolean edited) {
        String next = CommentComposerDraft.afterSuccess(
                edited, pendingSubmissionText, composerText(), draftBeforeEdit);
        pendingSubmissionText = null;
        draftBeforeEdit = null;
        binding.detailInput.setText(next);
        binding.detailInput.setSelection(next.length());
    }

    private void handleOutcome(@Nullable PostDetailViewModel.Outcome outcome) {
        if (outcome == null || binding == null) {
            return;
        }
        viewModel.onOutcomeShown();
        pendingSentCommentScroll = false;
        sentCommentBaseline = -1;
        switch (outcome) {
            case COMMENT_REACTION_FAILED -> snackbar(R.string.feed_comment_reaction_error);
            case COMMENT_SENT -> {
                finishSubmission(false);
                snackbar(R.string.feed_comment_sent);
            }
            case COMMENT_EDITED -> {
                finishSubmission(true);
                snackbar(R.string.feed_comment_edited);
            }
            case COMMENT_FAILED, COMMENT_EDIT_FAILED -> {
                pendingSubmissionText = null;
                snackbar(R.string.feed_comment_failed);
            }
            case COMMENT_RATE_LIMITED, COMMENT_EDIT_RATE_LIMITED -> {
                pendingSubmissionText = null;
                snackbar(R.string.feed_comment_rate_limited);
            }
            case COMMENT_DELETED -> {
                PostDetailViewModel.UiState state = viewModel.getUiState().getValue();
                if (draftBeforeEdit != null && state != null && state.getEditingComment() == null) {
                    restoreDraftAfterEdit();
                }
                snackbar(R.string.feed_comment_deleted);
            }
            case COMMENT_DELETE_FAILED -> snackbar(R.string.feed_comment_failed);
            case POST_DELETED -> {
                snackbar(R.string.feed_post_deleted);
                NavHostFragment.findNavController(this).navigateUp();
            }
            case POST_DELETE_FAILED -> snackbar(R.string.feed_post_delete_failed);
        }
    }

    private void openAuthorSheet(@NonNull FeedRepository.Author author, boolean isMine) {
        String authorId = author.id();
        if (authorId == null || authorId.isBlank() || !isAdded()) {
            return;
        }
        androidx.fragment.app.FragmentManager fm = getChildFragmentManager();
        if (fm.isStateSaved() || fm.findFragmentByTag(AuthorProfileSheetFragment.TAG) != null) {
            return;
        }
        AuthorProfileSheetFragment.newInstance(
                        authorId, author.displayName(), author.avatarUrl(), isMine)
                .show(fm, AuthorProfileSheetFragment.TAG);
    }

    private void showPostMenu(@NonNull FeedRepository.Post post, @NonNull View anchor) {
        PopupMenu menu = dialogTracker.track(new PopupMenu(requireContext(), anchor));
        int order = 0;
        if (post.mine()) {
            menu.getMenu().add(Menu.NONE, MENU_EDIT, order++, R.string.action_edit);
            menu.getMenu().add(Menu.NONE, MENU_DELETE, order++, R.string.feed_delete_post);
        } else {
            menu.getMenu().add(Menu.NONE, MENU_REPORT, order++, R.string.feed_report);
            menu.getMenu().add(Menu.NONE, MENU_MESSAGE, order++, R.string.feed_message_author);
        }
        if (post.body() != null && !post.body().isBlank()) {
            menu.getMenu().add(Menu.NONE, MENU_COPY, order, R.string.action_copy);
        }
        menu.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == MENU_EDIT) {
                if (!isAdded()) return true;
                Bundle args = new Bundle();
                args.putString(PostComposeFragment.ARG_EDIT_POST_ID, post.id());
                args.putString(PostComposeFragment.ARG_EDIT_BODY, post.body());
                SafeNavigation.navigateIfAt(
                        this, R.id.postDetailFragment, R.id.postComposeFragment, args);
                return true;
            }
            if (id == MENU_DELETE) {
                confirmDeletePost();
                return true;
            }
            if (id == MENU_REPORT) {
                if (!isAdded()) return true;
                androidx.fragment.app.FragmentManager fm = getChildFragmentManager();
                if (!fm.isStateSaved() && fm.findFragmentByTag(ReportSheetFragment.TAG) == null) {
                    ReportSheetFragment.forPost(post.id(), post.body())
                            .show(fm, ReportSheetFragment.TAG);
                }
                return true;
            }
            if (id == MENU_MESSAGE) {
                openAuthorChat(post.author().id());
                return true;
            }
            if (id == MENU_COPY && post.body() != null) {
                copyText(post.body());
                return true;
            }
            return false;
        });
        menu.show();
    }

    private void showCommentMenu(@NonNull FeedRepository.Comment comment, @NonNull View anchor) {
        PopupMenu menu = dialogTracker.track(new PopupMenu(requireContext(), anchor));
        int order = 0;
        if (comment.mine()) {
            menu.getMenu().add(Menu.NONE, MENU_EDIT, order++, R.string.action_edit);
            menu.getMenu().add(Menu.NONE, MENU_DELETE, order++, R.string.feed_delete_comment);
        } else {
            menu.getMenu().add(Menu.NONE, MENU_REPORT, order++, R.string.feed_report);
        }
        if (comment.body() != null && !comment.body().isBlank()) {
            menu.getMenu().add(Menu.NONE, MENU_COPY, order, R.string.action_copy);
        }
        menu.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            if (id == MENU_EDIT) {
                beginEditComment(comment);
                return true;
            }
            if (id == MENU_DELETE) {
                confirmDeleteComment(comment);
                return true;
            }
            if (id == MENU_REPORT) {
                if (!isAdded()) return true;
                androidx.fragment.app.FragmentManager fm = getChildFragmentManager();
                if (!fm.isStateSaved() && fm.findFragmentByTag(ReportSheetFragment.TAG) == null) {
                    ReportSheetFragment.forComment(comment.id(), comment.body())
                            .show(fm, ReportSheetFragment.TAG);
                }
                return true;
            }
            if (id == MENU_COPY && comment.body() != null) {
                copyText(comment.body());
                return true;
            }
            return false;
        });
        menu.show();
    }

    private void copyText(@NonNull String text) {
        ClipboardManager clipboard =
                ContextCompat.getSystemService(requireContext(), ClipboardManager.class);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("feed_text", text));
            snackbar(R.string.copied_to_clipboard);
        }
    }

    private void openAuthorChat(@Nullable String authorId) {
        if (openingChat || binding == null || authorId == null) {
            return;
        }
        openingChat = true;
        chatOpens.add(contactsRepository.openDirectConversation(authorId, null)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    openingChat = false;
                    if (binding == null) {
                        return;
                    }
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof String conversationId) {
                        if (!isAdded() || isStateSaved() || getParentFragmentManager().isStateSaved()) {
                            return;
                        }
                        Bundle args = new Bundle();
                        args.putString("conversationId", conversationId);
                        SafeNavigation.navigateIfAt(
                                this, R.id.postDetailFragment, R.id.chatFragment, args);
                    } else {
                        snackbar(R.string.feed_open_chat_error);
                    }
                }, error -> {
                    openingChat = false;
                    snackbar(R.string.feed_open_chat_error);
                }));
    }

    /** Shares this post as a link (or body fallback) through the same chat picker as the feed. */
    private void sharePostToChat(@NonNull FeedRepository.Post post) {
        if (binding == null || !isAdded() || isStateSaved() || getParentFragmentManager().isStateSaved()
                || getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(ShareToChatBottomSheet.TAG) != null) {
            return;
        }
        String link = ShortVideoLinks.shareUrl(post.id());
        String shareText = link != null
                ? link
                : (post.body() != null && !post.body().isBlank() ? post.body() : post.id());
        chatOpens.add(conversationRepository.inboxFlow()
                .first(java.util.List.of())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        chats -> showPostShareSheet(shareText, chats),
                        ignored -> showPostShareSheet(shareText, java.util.List.of())));
    }

    private void showPostShareSheet(
            @NonNull String shareText, @NonNull java.util.List<ConversationSummary> chats) {
        if (!isAdded() || isStateSaved() || binding == null || getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(ShareToChatBottomSheet.TAG) != null) {
            return;
        }
        ShareToChatBottomSheet.newInstance(shareText, chats)
                .show(getChildFragmentManager(), ShareToChatBottomSheet.TAG);
    }

    /** Opens the post's photos in the media viewer at the tapped index. */
    private void openPostPhotos(@NonNull FeedRepository.Post post, int index) {
        if (!isAdded() || isStateSaved() || getParentFragmentManager().isStateSaved()) {
            return;
        }
        java.util.List<FeedRepository.Image> resolved = post.resolvedImages();
        if (resolved.isEmpty()) {
            return;
        }
        java.util.ArrayList<MediaViewerItem> items = new java.util.ArrayList<>(resolved.size());
        for (int i = 0; i < resolved.size(); i++) {
            FeedRepository.Image img = resolved.get(i);
            if (img.url() == null) continue;
            items.add(new MediaViewerItem(
                    img.url(),
                    "photo-" + (i + 1) + ".jpg",
                    img.mimeType() != null ? img.mimeType() : "image/jpeg",
                    post.author().displayName(),
                    0L));
        }
        if (items.isEmpty()) {
            return;
        }
        int clampedIndex = Math.max(0, Math.min(index, items.size() - 1));
        Bundle args = new Bundle();
        args.putString("attachmentId", items.get(clampedIndex).getAttachmentId());
        args.putString("name", items.get(clampedIndex).getDisplayName());
        args.putString("mime", items.get(clampedIndex).getMimeType());
        args.putParcelableArrayList("mediaItems", items);
        args.putInt("initialIndex", clampedIndex);
        SafeNavigation.navigateIfAt(this, R.id.postDetailFragment, R.id.mediaViewerFragment, args);
    }

    private void confirmDeletePost() {
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.feed_delete_post_title)
                .setMessage(R.string.feed_delete_body)
                .setNegativeButton(R.string.feed_cancel, null)
                .setPositiveButton(R.string.feed_delete_confirm,
                        (dialog, which) -> viewModel.deletePost())
                .show());
    }

    private void confirmDeleteComment(@NonNull FeedRepository.Comment comment) {
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.feed_delete_comment_title)
                .setMessage(R.string.feed_delete_comment_body)
                .setNegativeButton(R.string.feed_cancel, null)
                .setPositiveButton(R.string.feed_delete_confirm,
                        (dialog, which) -> viewModel.deleteComment(comment.id()))
                .show());
    }

    @Override
    public void onReportSent() {
        snackbar(R.string.feed_report_sent);
    }

    private void snackbar(int message) {
        if (binding == null) {
            return;
        }
        makeSnackbar(message, Snackbar.LENGTH_SHORT).show();
    }

    @NonNull
    private Snackbar makeSnackbar(int message, int duration) {
        Snackbar bar = Snackbar.make(binding.getRoot(), message, duration);
        if (binding != null && binding.detailComposer.getVisibility() == View.VISIBLE) {
            bar.setAnchorView(binding.detailComposer);
        }
        return bar;
    }

    @NonNull
    private String requirePostId() {
        Bundle args = getArguments();
        String id = args == null ? null : args.getString(ARG_POST_ID);
        if (id == null || id.isBlank()) {
            throw new IllegalStateException("postId argument is required");
        }
        return id;
    }

    @Override
    public void onResume() {
        super.onResume();
        if (binding != null) {
            binding.detailList.post(this::autoplayVisiblePostVideo);
        }
    }

    @Override
    public void onPause() {
        if (videoController != null) {
            videoController.pause();
        }
        super.onPause();
    }

    private void autoplayVisiblePostVideo() {
        if (binding == null || videoController == null || postAdapter == null || !isResumed()) {
            return;
        }
        List<FeedRepository.Post> posts = postAdapter.getCurrentList();
        if (posts.isEmpty()) {
            return;
        }
        FeedRepository.Post post = posts.get(0);
        if (post.video() == null) {
            return;
        }
        RecyclerView.ViewHolder raw = binding.detailList.findViewHolderForAdapterPosition(0);
        if (!(raw instanceof PostAdapter.Holder holder)) {
            return;
        }
        android.graphics.Rect rect = new android.graphics.Rect();
        if (holder.videoContainer.getVisibility() != View.VISIBLE
                || holder.videoContainer.getHeight() <= 0
                || !holder.videoContainer.getGlobalVisibleRect(rect)) {
            return;
        }
        if (rect.height() * 2 > holder.videoContainer.getHeight()) {
            String url = AppConfig.absoluteMediaUrl(post.video().url());
            if (url != null) {
                videoController.autoplayIfNeeded(
                        holder, post.id(), url, holder.videoPlayer,
                        holder.videoPlayPause, holder.videoMute,
                        holder.videoBuffering, holder.videoError);
            }
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(STATE_PLACE_NEW_POST_AT_TOP, placeNewPostAtTop);
        if (draftBeforeEdit != null) {
            outState.putString(STATE_DRAFT_BEFORE_EDIT, draftBeforeEdit);
        }
        if (pendingSubmissionText != null) {
            outState.putString(STATE_PENDING_SUBMISSION_TEXT, pendingSubmissionText);
        }
        if (lastEditingCommentId != null) {
            outState.putString(STATE_EDITING_COMMENT_ID, lastEditingCommentId);
        }
    }

    @Override
    public void onDestroyView() {
        dialogTracker.dismissAll();
        chatOpens.clear();
        openingChat = false;
        if (videoController != null) {
            videoController.release();
            videoController = null;
        }
        if (binding != null) {
            binding.detailList.setAdapter(null);
            binding = null;
        }
        postAdapter = null;
        commentAdapter = null;
        commentsEmptyAdapter = null;
        super.onDestroyView();
    }
}
