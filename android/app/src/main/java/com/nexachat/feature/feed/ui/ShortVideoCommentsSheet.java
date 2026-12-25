package com.nexachat.feature.feed.ui;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.ConcatAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.core.ui.components.A11yContainerRules;
import com.nexachat.databinding.SheetShortVideoCommentsBinding;
import com.nexachat.feature.safety.ui.ReportSheetFragment;
import com.nexachat.feature.ui.ui.NexaBottomSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import java.util.List;
import com.nexachat.feature.feed.adapter.CommentAdapter;
import com.nexachat.feature.feed.adapter.CommentsEmptyAdapter;
import com.nexachat.feature.feed.model.FeedRules;
import com.nexachat.feature.feed.model.ShortVideoCommentsPolicy;
import com.nexachat.feature.feed.model.ShortVideoFormat;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.service.ShortVideoCommentsController;
import com.nexachat.feature.feed.viewmodel.PostDetailViewModel;
/**
 * TikTok-style in-place comments sheet over the playing Shorts clip. It reuses
 * {@link PostDetailViewModel}, {@link CommentAdapter} and {@link CommentsEmptyAdapter}
 * so pagination, idempotent sends, replies, reactions, edits, deletes, reporting and
 * author profiles stay at parity with the post detail screen while the video keeps
 * playing behind the dimmed scrim.
 */
@AndroidEntryPoint
public final class ShortVideoCommentsSheet extends NexaBottomSheetFragment
        implements ReportSheetFragment.Host {

    public static final String TAG = "short_video_comments_sheet";

    private static final String ARG_POST_ID = "postId";
    private static final String ARG_COMMENT_COUNT = "commentCount";
    private static final String STATE_DRAFT = "comments_draft";
    private static final String STATE_DRAFT_SELECTION = "comments_draft_selection";
    private static final String STATE_DRAFT_BEFORE_EDIT = "draft_before_edit";
    private static final String STATE_PENDING_SUBMISSION = "pending_submission_text";
    private static final String STATE_SUBMISSION_ERROR = "submission_error";
    private static final String STATE_LAST_EDITING_ID = "last_editing_comment_id";
    private static final String STATE_REPLY_TARGET_ID = "reply_target_id";
    private static final String STATE_EDITING_COMMENT_ID = "editing_comment_id";
    private static final int MENU_EDIT = 1;
    private static final int MENU_DELETE = 2;
    private static final int MENU_REPORT = 3;
    private static final int MENU_COPY = 4;

    private SheetShortVideoCommentsBinding binding;
    private PostDetailViewModel viewModel;
    private ShortVideoCommentsController controller;
    private CommentAdapter commentAdapter;
    private CommentsEmptyAdapter commentsEmptyAdapter;
    private final ViewDialogTracker dialogTracker = new ViewDialogTracker();
    private String postId = "";
    private int sheetTargetHeightPx;
    @Nullable private TextWatcher composerWatcher;
    @Nullable private String restoredDraft;
    private int restoredSelection = -1;
    private boolean applyingComposerText;

    @NonNull
    public static ShortVideoCommentsSheet newInstance(@NonNull String postId, int commentCount) {
        ShortVideoCommentsSheet sheet = new ShortVideoCommentsSheet();
        Bundle args = new Bundle();
        args.putString(ARG_POST_ID, postId);
        args.putInt(ARG_COMMENT_COUNT, Math.max(0, commentCount));
        sheet.setArguments(args);
        return sheet;
    }

    /**
     * Inflates the sheet with the always-dark Shorts palette while the dialog window keeps
     * the app's Material bottom-sheet chrome (dim scrim, animation, touch-outside dismissal).
     */
    @NonNull
    @Override
    public LayoutInflater onGetLayoutInflater(@Nullable Bundle savedInstanceState) {
        LayoutInflater base = super.onGetLayoutInflater(savedInstanceState);
        Context dark = new ContextThemeWrapper(
                requireContext(), R.style.ThemeOverlay_NexaChat_ShortVideoComments);
        return base.cloneInContext(dark);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Bundle args = requireArguments();
        postId = args.getString(ARG_POST_ID, "");
        int initialCount = args.getInt(ARG_COMMENT_COUNT, 0);
        viewModel = new ViewModelProvider(this).get(PostDetailViewModel.class);
        controller = new ShortVideoCommentsController(viewModel, postId, initialCount);
        if (savedInstanceState != null) {
            restoredDraft = savedInstanceState.getString(STATE_DRAFT);
            restoredSelection = savedInstanceState.getInt(STATE_DRAFT_SELECTION, -1);
            ShortVideoCommentsController.SubmissionError savedError =
                    ShortVideoCommentsController.SubmissionError.NONE;
            String savedErrorName = savedInstanceState.getString(STATE_SUBMISSION_ERROR);
            if (savedErrorName != null) {
                for (ShortVideoCommentsController.SubmissionError value
                        : ShortVideoCommentsController.SubmissionError.values()) {
                    if (value.name().equals(savedErrorName)) {
                        savedError = value;
                        break;
                    }
                }
            }
            controller.restore(new ShortVideoCommentsController.Snapshot(
                    savedInstanceState.getString(STATE_DRAFT_BEFORE_EDIT),
                    savedInstanceState.getString(STATE_PENDING_SUBMISSION),
                    savedInstanceState.getString(STATE_LAST_EDITING_ID),
                    savedInstanceState.getString(STATE_REPLY_TARGET_ID),
                    savedInstanceState.getString(STATE_EDITING_COMMENT_ID),
                    savedError));
        }
    }

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle savedInstanceState) {
        binding = SheetShortVideoCommentsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        ViewCompat.setAccessibilityHeading(binding.commentsTitle, true);
        applyInitialHeight();
        applySheetInsets();

        commentAdapter = new CommentAdapter(new CommentAdapter.Listener() {
            @Override
            public void react(FeedRepository.Comment row, String emoji) {
                viewModel.reactToComment(row, emoji);
            }

            @Override
            public void reply(FeedRepository.Comment row) {
                ShortVideoCommentsController.ActionState result = controller.reply(row);
                if (!result.applied()) return;
                if (result.composerText() != null) applyComposerText(result.composerText());
                renderSubmissionError();
                focusComposer(true);
            }

            @Override
            public void jumpTo(String id) {
                if (binding == null) return;
                List<FeedRepository.Comment> rows = commentAdapter.getCurrentList();
                for (int i = 0; i < rows.size(); i++) {
                    if (rows.get(i).id().equals(id)) {
                        binding.commentsList.scrollToPosition(i);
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
        commentsEmptyAdapter = new CommentsEmptyAdapter(() -> focusComposer(true));
        binding.commentsList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.commentsList.setAdapter(new ConcatAdapter(commentAdapter, commentsEmptyAdapter));
        A11yContainerRules.suppressFocusTarget(binding.commentsList);
        binding.commentsList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (binding == null) return;
                LinearLayoutManager layout =
                        (LinearLayoutManager) recyclerView.getLayoutManager();
                RecyclerView.Adapter<?> listAdapter = recyclerView.getAdapter();
                if (layout != null && listAdapter != null
                        && layout.findLastVisibleItemPosition()
                                >= listAdapter.getItemCount() - 3) {
                    viewModel.loadMoreComments();
                }
            }
        });

        binding.commentsClose.setOnClickListener(ignored -> dismiss());
        binding.commentsLoadMore.setOnClickListener(ignored -> viewModel.loadMoreComments());
        binding.commentsLoadRetry.setOnClickListener(ignored -> viewModel.retryComments());
        binding.commentsError.setMessage(getString(R.string.short_video_comments_load_failed));
        binding.commentsError.setOnRetry(() -> viewModel.load(postId));
        binding.commentsContextCancel.setOnClickListener(ignored -> cancelContext());
        binding.commentsSend.setOnClickListener(ignored -> {
            if (controller.send(composerText())) renderSubmissionError();
        });

        composerWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (!applyingComposerText) {
                    controller.clearSubmissionError();
                    renderSubmissionError();
                }
                refreshSendEnabled();
            }
        };
        binding.commentsInput.addTextChangedListener(composerWatcher);
        if (restoredDraft != null) {
            applyComposerText(restoredDraft);
            Editable text = binding.commentsInput.getText();
            int length = text == null ? 0 : text.length();
            int selection = restoredSelection < 0 ? length : Math.min(restoredSelection, length);
            binding.commentsInput.setSelection(selection);
        }

        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        viewModel.getOutcome().observe(getViewLifecycleOwner(), this::handleOutcome);
        controller.start();
    }

    @Override
    public void onStart() {
        super.onStart();
        Dialog dialog = getDialog();
        Window window = dialog == null ? null : dialog.getWindow();
        if (window == null) return;
        window.setDimAmount(0.55f);
        WindowInsetsControllerCompat bars =
                WindowCompat.getInsetsController(window, window.getDecorView());
        bars.setAppearanceLightStatusBars(false);
        bars.setAppearanceLightNavigationBars(false);
    }

    @Override
    protected void configureSheet(@NonNull BottomSheetDialog dialog) {
        super.configureSheet(dialog);
        BottomSheetBehavior<FrameLayout> behavior = dialog.getBehavior();
        behavior.setFitToContents(true);
        behavior.setDraggable(true);
        behavior.setHideable(true);
        // The sheet root draws the rounded Shorts surface; drop Material's theme backdrop.
        View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheet != null) sheet.setBackground(null);
    }

    private void applyInitialHeight() {
        if (binding == null) return;
        Configuration config = getResources().getConfiguration();
        boolean landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE;
        sheetTargetHeightPx = ShortVideoCommentsPolicy.sheetHeightPx(
                getResources().getDisplayMetrics().heightPixels,
                landscape,
                config.screenHeightDp,
                config.fontScale);
        ViewGroup.LayoutParams params = binding.getRoot().getLayoutParams();
        if (params != null) {
            params.height = sheetTargetHeightPx;
            binding.getRoot().setLayoutParams(params);
        }
    }

    /**
     * Lifts the composer above the keyboard/navigation bar and grows the sheet upward so
     * the visible content keeps its target height instead of being hidden by the IME.
     */
    private void applySheetInsets() {
        if (binding == null) return;
        View root = binding.getRoot();
        final int baseLeft = root.getPaddingLeft();
        final int baseTop = root.getPaddingTop();
        final int baseRight = root.getPaddingRight();
        final int baseBottom = root.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());
            int bottomInset = Math.max(bars.bottom, ime.bottom);
            view.setPadding(
                    baseLeft + bars.left,
                    baseTop,
                    baseRight + bars.right,
                    baseBottom + bottomInset);
            ViewGroup.LayoutParams params = view.getLayoutParams();
            if (params != null && sheetTargetHeightPx > 0) {
                int rootHeight = view.getRootView().getHeight();
                int windowHeight = rootHeight > 0
                        ? rootHeight
                        : getResources().getDisplayMetrics().heightPixels;
                int desired = ShortVideoCommentsPolicy.heightForBottomInset(
                        windowHeight, sheetTargetHeightPx, bottomInset);
                if (params.height != desired) {
                    params.height = desired;
                    view.setLayoutParams(params);
                }
            }
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    private void render(@Nullable PostDetailViewModel.UiState state) {
        if (binding == null || state == null) return;
        controller.reapplyRestoredTargets(state);
        FeedRepository.Post post = state.getPost();
        boolean postReady = post != null;

        binding.commentsLoading.setVisibility(
                state.isLoading() && !postReady ? View.VISIBLE : View.GONE);
        boolean firstError = state.isError() && !postReady;
        binding.commentsError.setVisibility(firstError ? View.VISIBLE : View.GONE);
        binding.commentsList.setVisibility(postReady ? View.VISIBLE : View.GONE);
        binding.commentsComposer.setVisibility(postReady ? View.VISIBLE : View.GONE);
        binding.commentsLoadMoreFooter.setVisibility(postReady ? View.VISIBLE : View.GONE);

        commentAdapter.submitList(state.getComments());
        commentsEmptyAdapter.setShown(ShortVideoCommentsController.emptyCtaVisible(state));

        int count = controller.displayCommentCount(state);
        binding.commentsCount.setText(ShortVideoFormat.compactCount(count));
        binding.commentsCount.setContentDescription(getResources().getQuantityString(
                R.plurals.feed_comment_count, count, count));

        boolean loadingMore = postReady && state.isLoadingMore();
        boolean loadError = postReady && state.isCommentsError();
        boolean hasMore = postReady && state.hasMoreComments();
        binding.commentsLoadMore.setVisibility(
                hasMore && !loadingMore && !loadError ? View.VISIBLE : View.GONE);
        binding.commentsLoadingMoreRow.setVisibility(loadingMore ? View.VISIBLE : View.GONE);
        binding.commentsLoadErrorRow.setVisibility(loadError ? View.VISIBLE : View.GONE);

        boolean sending = state.isSending();
        binding.commentsSend.setEnabled(!sending && FeedRules.canSubmitComment(composerText()));
        binding.commentsContextCancel.setEnabled(!sending);
        renderSubmissionError();
        FeedRepository.Comment editing = state.getEditingComment();
        FeedRepository.Comment reply = controller.replyTarget();
        binding.commentsContextCancel.setContentDescription(getString(
                reply == null ? R.string.cd_cancel_edit : R.string.cd_cancel_reply));

        if (!postReady) {
            binding.commentsContextBanner.setVisibility(View.GONE);
        } else if (reply != null && editing == null) {
            binding.commentsContextBanner.setVisibility(View.VISIBLE);
            String name = reply.author().displayName();
            binding.commentsContextLabel.setText(getString(
                    R.string.feed_comment_parent, name == null ? "…" : name));
            binding.commentsContextText.setText(reply.body() == null ? "" : reply.body());
        } else if (editing == null) {
            binding.commentsContextBanner.setVisibility(View.GONE);
            controller.syncEditing(null);
        } else {
            binding.commentsContextBanner.setVisibility(View.VISIBLE);
            binding.commentsContextLabel.setText(R.string.feed_editing_comment);
            binding.commentsContextText.setText(editing.body() == null ? "" : editing.body());
            String editText = controller.syncEditing(editing);
            if (editText != null) {
                applyComposerText(editText);
                focusComposer(true);
            }
        }
    }

    private void handleOutcome(@Nullable PostDetailViewModel.Outcome outcome) {
        if (outcome == null || binding == null) return;
        viewModel.onOutcomeShown();
        ShortVideoCommentsController.OutcomeResult result =
                controller.handleOutcome(outcome, composerText());
        if (result.composerText() != null) applyComposerText(result.composerText());
        switch (result.feedback()) {
            case COMMENT_SENT -> scrollToNewestComment();
            case REACTION_FAILED -> snackbar(R.string.feed_comment_reaction_error);
            case COMMENT_EDITED -> snackbar(R.string.feed_comment_edited);
            case COMMENT_FAILED, COMMENT_RATE_LIMITED, NONE -> { }
            case COMMENT_DELETED -> snackbar(R.string.feed_comment_deleted);
            case COMMENT_DELETE_FAILED -> snackbar(R.string.feed_comment_failed);
        }
        renderSubmissionError();
    }

    /**
     * Submit failures stay on screen as an inline banner above the composer. A transient
     * snackbar anchored to a view inside the bottom sheet was hidden behind the keyboard
     * or the sheet itself, leaving offline sends looking like a silent no-op.
     */
    private void renderSubmissionError() {
        if (binding == null || controller == null) return;
        ShortVideoCommentsController.SubmissionError error = controller.submissionError();
        boolean visible = error != ShortVideoCommentsController.SubmissionError.NONE
                && binding.commentsComposer.getVisibility() == View.VISIBLE;
        if (!visible) {
            binding.commentsSendError.setVisibility(View.GONE);
            return;
        }
        binding.commentsSendError.setText(
                error == ShortVideoCommentsController.SubmissionError.RATE_LIMITED
                        ? R.string.feed_comment_rate_limited
                        : R.string.feed_comment_failed);
        binding.commentsSendError.setVisibility(View.VISIBLE);
    }

    private void scrollToNewestComment() {
        if (binding == null || commentAdapter == null) return;
        binding.commentsList.post(() -> {
            if (binding == null || commentAdapter == null) return;
            int last = commentAdapter.getItemCount() - 1;
            if (last >= 0) binding.commentsList.scrollToPosition(last);
        });
    }

    private void cancelContext() {
        ShortVideoCommentsController.CancelResult result = controller.cancelContext();
        if (result.composerText() != null) applyComposerText(result.composerText());
        renderSubmissionError();
    }

    private void showCommentMenu(
            @NonNull FeedRepository.Comment comment, @NonNull View anchor) {
        PopupMenu menu = dialogTracker.track(new PopupMenu(anchor.getContext(), anchor));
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
                controller.beginEdit(comment, composerText());
                return true;
            }
            if (id == MENU_DELETE) {
                confirmDeleteComment(comment);
                return true;
            }
            if (id == MENU_REPORT) {
                openReportSheet(comment.id(), comment.body());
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

    private void confirmDeleteComment(@NonNull FeedRepository.Comment comment) {
        if (binding == null) return;
        Context themed = binding.getRoot().getContext();
        dialogTracker.track(new MaterialAlertDialogBuilder(themed)
                .setTitle(R.string.feed_delete_comment_title)
                .setMessage(R.string.feed_delete_comment_body)
                .setNegativeButton(R.string.feed_cancel, null)
                .setPositiveButton(R.string.feed_delete_confirm,
                        (dialog, which) -> viewModel.deleteComment(comment.id()))
                .show());
    }

    private void copyText(@NonNull String text) {
        ClipboardManager clipboard =
                ContextCompat.getSystemService(requireContext(), ClipboardManager.class);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText("feed_text", text));
        snackbar(R.string.copied_to_clipboard);
    }

    private void openAuthorSheet(@NonNull FeedRepository.Author author, boolean isMine) {
        String authorId = author.id();
        if (authorId == null || authorId.isBlank() || !isAdded()) return;
        FragmentManager manager = getChildFragmentManager();
        if (manager.isStateSaved()
                || manager.findFragmentByTag(AuthorProfileSheetFragment.TAG) != null) {
            return;
        }
        AuthorProfileSheetFragment.newInstance(
                        authorId, author.displayName(), author.avatarUrl(), isMine, false)
                .show(manager, AuthorProfileSheetFragment.TAG);
    }

    private void openReportSheet(@NonNull String commentId, @Nullable String body) {
        if (!isAdded()) return;
        FragmentManager manager = getChildFragmentManager();
        if (manager.isStateSaved()
                || manager.findFragmentByTag(ReportSheetFragment.TAG) != null) {
            return;
        }
        ReportSheetFragment.forComment(commentId, body).show(manager, ReportSheetFragment.TAG);
    }

    @Override
    public void onReportSent() {
        snackbar(R.string.feed_report_sent);
    }

    private void snackbar(@StringRes int message) {
        if (binding == null) return;
        Snackbar bar = Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_SHORT);
        if (binding.commentsComposer.getVisibility() == View.VISIBLE) {
            bar.setAnchorView(binding.commentsComposer);
        }
        bar.show();
    }

    private void refreshSendEnabled() {
        if (binding == null) return;
        PostDetailViewModel.UiState state = viewModel.getUiState().getValue();
        boolean sending = state != null && state.isSending();
        boolean enabled = !sending && FeedRules.canSubmitComment(composerText());
        binding.commentsSend.setEnabled(enabled);
        binding.commentsSend.setAlpha(enabled ? 1f : 0.38f);
    }

    private void focusComposer(boolean showKeyboard) {
        if (binding == null) return;
        binding.commentsInput.requestFocus();
        if (!showKeyboard) return;
        binding.commentsInput.post(() -> {
            if (binding == null || getContext() == null) return;
            InputMethodManager input = getContext().getSystemService(InputMethodManager.class);
            if (input != null) {
                input.showSoftInput(binding.commentsInput, InputMethodManager.SHOW_IMPLICIT);
            }
        });
    }

    @NonNull
    private String composerText() {
        if (binding == null) return "";
        Editable text = binding.commentsInput.getText();
        return text == null ? "" : text.toString();
    }

    private void applyComposerText(@Nullable String value) {
        if (binding == null) return;
        String next = value == null ? "" : value;
        Editable current = binding.commentsInput.getText();
        if (current != null && current.toString().equals(next)) return;
        applyingComposerText = true;
        try {
            binding.commentsInput.setText(next);
            binding.commentsInput.setSelection(next.length());
        } finally {
            applyingComposerText = false;
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (controller != null) {
            ShortVideoCommentsController.Snapshot snapshot = controller.snapshot();
            putNullable(outState, STATE_DRAFT_BEFORE_EDIT, snapshot.draftBeforeEdit());
            putNullable(outState, STATE_PENDING_SUBMISSION, snapshot.pendingSubmissionText());
            putNullable(outState, STATE_LAST_EDITING_ID, snapshot.lastEditingCommentId());
            putNullable(outState, STATE_REPLY_TARGET_ID, snapshot.replyTargetId());
            putNullable(outState, STATE_EDITING_COMMENT_ID, snapshot.editingCommentId());
            outState.putString(STATE_SUBMISSION_ERROR, snapshot.submissionError().name());
        }
        if (binding != null) {
            outState.putString(STATE_DRAFT, composerText());
            outState.putInt(STATE_DRAFT_SELECTION, binding.commentsInput.getSelectionStart());
        } else if (restoredDraft != null) {
            outState.putString(STATE_DRAFT, restoredDraft);
            outState.putInt(STATE_DRAFT_SELECTION, restoredSelection);
        }
    }

    @Override
    public void onDestroyView() {
        dialogTracker.dismissAll();
        if (binding != null) {
            if (composerWatcher != null) {
                binding.commentsInput.removeTextChangedListener(composerWatcher);
            }
            binding.commentsList.clearOnScrollListeners();
            binding.commentsList.setAdapter(null);
        }
        composerWatcher = null;
        commentAdapter = null;
        commentsEmptyAdapter = null;
        binding = null;
        super.onDestroyView();
    }

    private static void putNullable(@NonNull Bundle bundle, @NonNull String key, @Nullable String value) {
        if (value != null) bundle.putString(key, value);
    }
}
