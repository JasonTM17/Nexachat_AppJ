package com.nexachat.feature.feed.ui;

import com.nexachat.feature.notes.ui.NotesRail;
import com.nexachat.feature.notes.repository.NotesRepository;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Menu;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.badge.BadgeUtils;
import com.google.android.material.badge.ExperimentalBadgeUtils;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.AppConfig;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.SafeNavigation;
import com.nexachat.core.common.ViewDialogTracker;
import com.nexachat.core.network.client.ApiResult;
import com.nexachat.core.ui.components.A11yContainerRules;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.databinding.FragmentPublicFeedBinding;
import com.nexachat.feature.activity.api.ActivityApi;
import com.nexachat.feature.activity.dto.ActivityDto;
import com.nexachat.feature.media.model.MediaViewerItem;
import com.nexachat.feature.safety.ui.ReportSheetFragment;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import javax.inject.Inject;
import okhttp3.OkHttpClient;
import com.nexachat.feature.feed.adapter.PostAdapter;
import com.nexachat.feature.feed.adapter.ReactionPeopleSheet;
import com.nexachat.feature.feed.model.PersonalWallpaperEditor;
import com.nexachat.feature.feed.model.ShortVideoLinks;
import com.nexachat.feature.feed.repository.FeedNoticeStore;
import com.nexachat.feature.feed.repository.FeedRepository;
import com.nexachat.feature.feed.service.FeedVideoController;
import com.nexachat.feature.feed.viewmodel.FeedViewModel;
import com.nexachat.feature.feed.viewmodel.PersonalWallpaperViewModel;
/**
 * The public feed: newest-first posts, keyword search, author filter, pull-to-refresh,
 * Media3 video playback, reactions, post editing/deletion, and author profile sheets.
 */
@AndroidEntryPoint
public final class PublicFeedFragment extends Fragment implements ReportSheetFragment.Host {

    /** Set by the compose screen so the list picks up the new post. */
    public static final String RESULT_POST_CREATED = "feed_post_created";
    /** Set by the compose screen when a post edit completes. */
    public static final String RESULT_POST_EDITED = "feed_post_edited";

    private static final int MENU_EDIT = 1;
    private static final int MENU_DELETE = 2;
    private static final int MENU_REPORT = 3;
    private static final int MENU_MESSAGE = 4;
    private static final int MENU_COPY = 5;
    private static final long SEARCH_DEBOUNCE_MS = 300L;
    private static final String STATE_WALLPAPER_PICK_EPOCH = "wallpaper_pick_epoch";
    private static final String STATE_WALLPAPER_PICK_REVISION = "wallpaper_pick_revision";

    private FragmentPublicFeedBinding binding;
    private FeedViewModel viewModel;
    private PostAdapter adapter;
    @Nullable private FeedVideoController videoController;
    @Nullable private String myUserId;
    private boolean loadMoreErrorShown;
    private final CompositeDisposable chatOpens = new CompositeDisposable();
    private final ViewDialogTracker dialogTracker = new ViewDialogTracker();
    private final Handler searchHandler = new Handler(Looper.getMainLooper());
    @Nullable private Runnable pendingSearch;
    private boolean syncingSearchInput;
    private boolean openingChat;
    private boolean scrollToTopOnRefresh;
    @Inject public FeedNoticeStore noticeStore;
    @Inject public ContactsRepository contactsRepository;
    @Inject public ActivityApi activityApi;
    @Nullable private BadgeDrawable activityBadge;
    @Inject public ConversationRepository conversationRepository;
    @Inject public NotesRepository notesRepository;
    @Inject public OkHttpClient okHttpClient;
    @Nullable private NotesRail notesRail;
    private PersonalWallpaperViewModel wallpaperModel;
    private PersonalWallpaperEditor wallpaperEditor;
    private final ActivityResultLauncher<PickVisualMediaRequest> wallpaperPicker =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (wallpaperEditor != null) wallpaperEditor.selected(uri);
            });

    private final ActivityResultLauncher<PickVisualMediaRequest> notePhotoPicker =
            registerForActivityResult(
                    new ActivityResultContracts.PickVisualMedia(),
                    uri -> {
                        if (notesRail != null) {
                            notesRail.onPhotoPickerResult(uri);
                        }
                    });

    public PublicFeedFragment() {
        super(R.layout.fragment_public_feed);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        binding = FragmentPublicFeedBinding.bind(view);
        viewModel = new ViewModelProvider(this).get(FeedViewModel.class);
        binding.feedLoading.setSkeletonEnabled(true);
        videoController = new FeedVideoController(requireContext(), okHttpClient);

        if (!com.nexachat.core.ui.policy.BottomNavPolicy.shouldShowToolbarUpNavigation(
                R.id.publicFeedFragment, false)) {
            binding.feedToolbar.setNavigationIcon(null);
            binding.feedToolbar.setNavigationContentDescription(null);
        } else {
            binding.feedToolbar.setNavigationOnClickListener(
                    ignored -> NavHostFragment.findNavController(this).navigateUp());
        }
        wallpaperModel = new ViewModelProvider(this).get(PersonalWallpaperViewModel.class);
        wallpaperEditor = new PersonalWallpaperEditor(wallpaperModel, binding.feedWallpaper, getViewLifecycleOwner());
        if (savedInstanceState != null) {
            wallpaperEditor.restorePendingPick(
                    savedInstanceState.getLong(STATE_WALLPAPER_PICK_EPOCH, Long.MIN_VALUE),
                    savedInstanceState.getString(STATE_WALLPAPER_PICK_REVISION));
        }
        binding.feedToolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == R.id.action_feed_wallpaper) {
                wallpaperEditor.open(this::launchWallpaperPicker);
                return true;
            }
            if (item.getItemId() == R.id.action_activity) {
                SafeNavigation.navigateIfAt(this, R.id.publicFeedFragment, R.id.activityFragment);
                return true;
            }
            return false;
        });
        // An icon-only toolbar item exposes no label to accessibility services on its own.
        // Restore the last server-confirmed badge when returning to a recreated feed view;
        // onResume's network refresh remains authoritative when it succeeds.
        applyActivityUnreadCount(viewModel.getLastKnownActivityUnread());
        if (viewModel.getLastKnownActivityUnread() <= 0L) {
            labelActivityBell();
            binding.feedToolbar.post(this::labelActivityBell);
        }
        binding.feedCompose.setOnClickListener(ignored ->
                SafeNavigation.navigateIfAt(this, R.id.publicFeedFragment, R.id.postComposeFragment));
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
                                    this, R.id.publicFeedFragment, R.id.chatFragment, args);
                        }
                    } else if (ShareToChatBottomSheet.ACTION_COPY.equals(action)) {
                        String text = result.getString(ShareToChatBottomSheet.RESULT_SHARE_TEXT, "");
                        if (!text.isEmpty() && getContext() != null) {
                            ClipboardManager clipboard =
                                    requireContext().getSystemService(ClipboardManager.class);
                            if (clipboard != null) {
                                clipboard.setPrimaryClip(
                                        ClipData.newPlainText(getString(R.string.feed_title), text));
                                snackbar(R.string.short_video_link_copied);
                            }
                        }
                    }
                });

        setupSearchAndFilter();

        adapter = new PostAdapter(new PostAdapter.Listener() {
            @Override public void onOpenPost(@NonNull FeedRepository.Post post) {
                openPost(post);
            }

            @Override public void onPostMenu(@NonNull FeedRepository.Post post, @NonNull View anchor) {
                showPostMenu(post, anchor);
            }

            @Override public void onEditPost(@NonNull FeedRepository.Post post) {
                openEditPost(post);
            }

            @Override public void onDeletePost(@NonNull FeedRepository.Post post) {
                confirmDeletePost(post);
            }

            @Override public void onReactionPeople(
                    @NonNull FeedRepository.Post post, @NonNull String emoji) {
                ReactionPeopleSheet.show(getChildFragmentManager(), post.id(), emoji);
            }

            @Override public void onReactionTap(
                    @NonNull FeedRepository.Post post, @NonNull String emoji) {
                viewModel.toggleReaction(post.id(), emoji);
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
        binding.feedList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.feedList.setAdapter(adapter);
        A11yContainerRules.suppressFocusTarget(binding.feedList);
        binding.feedList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    autoplayMostVisibleVideo();
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (binding == null || adapter == null) {
                    return;
                }
                if (dy > 12 && binding.feedCompose.isShown()) {
                    binding.feedCompose.hide();
                } else if ((dy < -12 || !recyclerView.canScrollVertically(-1))
                        && !binding.feedCompose.isShown()) {
                    binding.feedCompose.show();
                }
                LinearLayoutManager layout =
                        (LinearLayoutManager) recyclerView.getLayoutManager();
                if (layout != null && layout.findLastVisibleItemPosition()
                        >= adapter.getItemCount() - 3) {
                    viewModel.loadMore();
                }
            }
        });
        NotesRail notes = new NotesRail(this, binding.feedNotes, notesRepository, R.id.publicFeedFragment);
        notes.setPhotoPickerLauncher(() -> {
            try {
                notePhotoPicker.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build());
            } catch (ActivityNotFoundException ignored) {
                snackbar(R.string.error_attachment_open);
            }
        });
        notesRail = notes;
        com.nexachat.feature.profile.viewmodel.ProfileViewModel profileViewModel =
                new ViewModelProvider(requireActivity()).get(
                        com.nexachat.feature.profile.viewmodel.ProfileViewModel.class);
        profileViewModel.getUiState().observe(getViewLifecycleOwner(), profileState -> {
            com.nexachat.core.network.dto.UserDto user = profileState == null ? null : profileState.getUser();
            if (user != null && myUserId == null) {
                myUserId = user.getId();
                FeedViewModel.UiState current = viewModel.getUiState().getValue();
                if (current != null) render(current);
            }
            notes.setSelfProfile(
                    user == null ? null : user.getDisplayName(),
                    user == null ? null : user.getAvatarUrl());
        });
        binding.feedRefresh.setOnRefreshListener(() -> {
            viewModel.refresh();
            notes.refresh();
        });
        binding.feedEmpty.setIcon(R.drawable.ic_public);
        binding.feedError.setMessage(getString(R.string.feed_error));
        binding.feedError.setOnRetry(viewModel::retry);

        getParentFragmentManager().setFragmentResultListener(
                RESULT_POST_CREATED, getViewLifecycleOwner(),
                (key, result) -> {
                    scrollToTopOnRefresh = true;
                    viewModel.forceRefresh();
                });
        getParentFragmentManager().setFragmentResultListener(
                RESULT_POST_EDITED, getViewLifecycleOwner(),
                (key, result) -> snackbar(R.string.feed_post_edited));
        getParentFragmentManager().setFragmentResultListener(
                AuthorProfileSheetFragment.RESULT_FILTER_AUTHOR, getViewLifecycleOwner(),
                (key, result) -> applyAuthorFilterResult(result));
        getChildFragmentManager().setFragmentResultListener(
                AuthorProfileSheetFragment.RESULT_FILTER_AUTHOR, getViewLifecycleOwner(),
                (key, result) -> applyAuthorFilterResult(result));

        viewModel.getUiState().observe(getViewLifecycleOwner(), this::render);
        viewModel.getOutcome().observe(getViewLifecycleOwner(), this::handleOutcome);
        showNoticeOnce();
    }

    private void setupSearchAndFilter() {
        FeedViewModel.UiState initial = viewModel.getUiState().getValue();
        if (initial != null && !initial.getQuery().isEmpty()) {
            binding.feedSearchInput.setText(initial.getQuery());
        }
        binding.feedSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }

            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }

            @Override
            public void afterTextChanged(Editable editable) {
                if (syncingSearchInput || binding == null) {
                    return;
                }
                String text = editable == null ? "" : editable.toString();
                binding.feedSearchClear.setVisibility(text.isBlank() ? View.GONE : View.VISIBLE);
                updateKeywordFeedback(viewModel.getUiState().getValue(), text);
                cancelPendingSearch();
                pendingSearch = () -> viewModel.setSearchQuery(text);
                searchHandler.postDelayed(pendingSearch, SEARCH_DEBOUNCE_MS);
            }
        });
        binding.feedSearchInput.setOnEditorActionListener((textView, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                cancelPendingSearch();
                CharSequence current = binding.feedSearchInput.getText();
                viewModel.setSearchQuery(current == null ? "" : current.toString());
                return true;
            }
            return false;
        });
        binding.feedSearchClear.setOnClickListener(ignored -> {
            cancelPendingSearch();
            binding.feedSearchInput.setText("");
            viewModel.setSearchQuery("");
        });
        binding.feedMyPosts.setOnClickListener(v -> {
            if (!binding.feedMyPosts.isChecked()) {
                viewModel.setAuthorFilter(null, null);
                return;
            }
            binding.feedMyPosts.setEnabled(false);
            chatOpens.add(conversationRepository.myUserId().toSingle()
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(id -> {
                        myUserId = id;
                        binding.feedMyPosts.setEnabled(true);
                        scrollToTopOnRefresh = true;
                        viewModel.setAuthorFilter(id, getString(R.string.feed_my_posts));
                    }, error -> {
                        binding.feedMyPosts.setEnabled(true);
                        binding.feedMyPosts.setChecked(false);
                        snackbar(R.string.feed_error);
                    }));
        });
        binding.feedAuthorFilterChip.setOnCloseIconClickListener(
                ignored -> viewModel.setAuthorFilter(null, null));
        binding.feedAuthorFilterChip.setOnClickListener(
                ignored -> viewModel.setAuthorFilter(null, null));
    }

    private void updateKeywordFeedback(@Nullable FeedViewModel.UiState state, @Nullable String input) {
        boolean show = state != null && state.isEmptyKeywordResultFor(input);
        binding.feedKeywordEmpty.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void cancelPendingSearch() {
        if (pendingSearch != null) {
            searchHandler.removeCallbacks(pendingSearch);
            pendingSearch = null;
        }
    }

    private void applyAuthorFilterResult(@NonNull Bundle result) {
        String authorId = result.getString(AuthorProfileSheetFragment.EXTRA_AUTHOR_ID);
        String authorName = result.getString(AuthorProfileSheetFragment.EXTRA_AUTHOR_NAME);
        if (authorId != null && !authorId.isBlank()) {
            viewModel.setAuthorFilter(authorId, authorName);
        }
    }

    private void render(@NonNull FeedViewModel.UiState state) {
        if (binding == null) {
            return;
        }
        boolean shouldScrollTop = scrollToTopOnRefresh
                && !state.isLoading()
                && !state.isRefreshing()
                && !state.getItems().isEmpty();
        if (shouldScrollTop) {
            scrollToTopOnRefresh = false;
        }
        if (videoController != null) {
            String activePostId = videoController.getActivePostId();
            if (activePostId != null) {
                boolean stillPresent = false;
                for (FeedRepository.Post item : state.getItems()) {
                    if (activePostId.equals(item.id())) {
                        stillPresent = true;
                        break;
                    }
                }
                if (!stillPresent) {
                    videoController.stopPost(activePostId);
                }
            }
        }
        adapter.submitList(state.getItems(), () -> {
            if (binding == null) {
                return;
            }
            if (shouldScrollTop) {
                if (binding.feedList.getLayoutManager() instanceof LinearLayoutManager layout) {
                    layout.scrollToPositionWithOffset(0, 0);
                } else {
                    binding.feedList.scrollToPosition(0);
                }
                binding.feedAppBar.setExpanded(true, false);
                binding.feedCompose.show();
            }
            binding.feedList.post(this::autoplayMostVisibleVideo);
        });
        boolean empty = state.getItems().isEmpty();
        if ((empty || !binding.feedList.canScrollVertically(-1))
                && !binding.feedCompose.isShown()) {
            binding.feedCompose.show();
        }
        binding.feedList.setVisibility(empty ? View.GONE : View.VISIBLE);
        binding.feedLoading.setVisibility(state.isLoading() && empty ? View.VISIBLE : View.GONE);
        if (state.hasActiveFilter()) {
            binding.feedEmpty.setTitle(getString(R.string.feed_empty_filtered));
            binding.feedEmpty.setMessage(getString(R.string.feed_empty_filtered_hint));
        } else {
            binding.feedEmpty.setTitle(getString(R.string.feed_empty));
            binding.feedEmpty.setMessage(getString(R.string.feed_empty_hint));
        }
        setStateVisibility(
                binding.feedEmpty,
                !state.isLoading() && !state.isError() && empty && state.getQuery().isEmpty());
        setStateVisibility(binding.feedError, state.isError());
        // Pull-to-refresh spinner reflects only active refresh; paging uses the bottom indicator.
        binding.feedRefresh.setRefreshing(state.isRefreshing());
        binding.feedLoadMoreProgress.setVisibility(
                state.isLoadingMore() && !empty ? View.VISIBLE : View.GONE);

        String authorId = state.getAuthorId();
        boolean hasAuthorFilter = authorId != null && !authorId.isBlank();
        boolean mine = hasAuthorFilter && authorId.equals(myUserId);
        adapter.setManagingOwnPosts(mine);
        binding.feedMyPosts.setChecked(mine);
        binding.feedAuthorFilterChip.setVisibility(hasAuthorFilter && !mine ? View.VISIBLE : View.GONE);
        if (hasAuthorFilter && !mine) {
            String labelName = state.getAuthorName() == null || state.getAuthorName().isBlank()
                    ? getString(R.string.feed_title)
                    : state.getAuthorName();
            binding.feedAuthorFilterChip.setText(
                    getString(R.string.feed_filter_author_chip, labelName));
        }
        Editable searchInput = binding.feedSearchInput.getText();
        String searchText = searchInput == null ? "" : searchInput.toString();
        binding.feedSearchClear.setVisibility(searchText.isBlank() ? View.GONE : View.VISIBLE);
        updateKeywordFeedback(state, searchText);

        renderLoadMoreFeedback(state);
    }

    private void handleOutcome(@Nullable FeedViewModel.Outcome outcome) {
        if (outcome == null || binding == null) {
            return;
        }
        viewModel.onOutcomeShown();
        switch (outcome) {
            case POST_DELETED -> snackbar(R.string.feed_post_deleted);
            case POST_DELETE_FAILED -> snackbar(R.string.feed_post_delete_failed);
            case REFRESH_FAILED -> snackbar(R.string.feed_error, R.string.action_retry, viewModel::refresh);
        }
    }

    /** One retry banner per failed page: auto-loading already stopped in the model. */
    private void renderLoadMoreFeedback(@NonNull FeedViewModel.UiState state) {
        if (state.isLoadMoreError()) {
            if (!loadMoreErrorShown) {
                loadMoreErrorShown = true;
                snackbar(R.string.feed_error, R.string.action_retry, viewModel::retryLoadMore);
            }
            return;
        }
        loadMoreErrorShown = false;
    }

    private void showNoticeOnce() {
        FeedNoticeDialogFragment.showIfNeeded(getChildFragmentManager(), noticeStore);
    }

    private void openPost(@NonNull FeedRepository.Post post) {
        if (!isAdded()) {
            return;
        }
        Bundle args = new Bundle();
        args.putString(PostDetailFragment.ARG_POST_ID, post.id());
        SafeNavigation.navigateIfAt(this, R.id.publicFeedFragment, R.id.postDetailFragment, args);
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
                openEditPost(post);
                return true;
            }
            if (id == MENU_DELETE) {
                confirmDeletePost(post);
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

    private void openEditPost(@NonNull FeedRepository.Post post) {
        Bundle args = new Bundle();
        args.putString(PostComposeFragment.ARG_EDIT_POST_ID, post.id());
        args.putString(PostComposeFragment.ARG_EDIT_BODY, post.body());
        SafeNavigation.navigateIfAt(this, R.id.publicFeedFragment, R.id.postComposeFragment, args);
    }

    private void copyText(@NonNull String text) {
        ClipboardManager clipboard =
                ContextCompat.getSystemService(requireContext(), ClipboardManager.class);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("feed_post", text));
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
                                this, R.id.publicFeedFragment, R.id.chatFragment, args);
                    } else {
                        snackbar(R.string.feed_open_chat_error);
                    }
                }, error -> {
                    openingChat = false;
                    snackbar(R.string.feed_open_chat_error);
                }));
    }

    private void confirmDeletePost(@NonNull FeedRepository.Post post) {
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.feed_delete_post_title)
                .setMessage(R.string.feed_delete_body)
                .setNegativeButton(R.string.feed_cancel, null)
                .setPositiveButton(R.string.feed_delete_confirm,
                        (dialog, which) -> {
                            if (videoController != null) {
                                videoController.stopPost(post.id());
                            }
                            viewModel.deletePost(post.id());
                        })
                .show());
    }

    @Override
    public void onReportSent() {
        snackbar(R.string.feed_report_sent);
    }

    /** Launches the system photo picker for the feed wallpaper, degrading to a Snackbar. */
    private void launchWallpaperPicker() {
        try {
            wallpaperPicker.launch(new PickVisualMediaRequest.Builder()
                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build());
        } catch (ActivityNotFoundException ignored) {
            snackbar(R.string.error_attachment_open);
        }
    }

    private void snackbar(int message) {
        if (binding == null) {
            return;
        }
        Snackbar bar = Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_SHORT);
        if (binding.feedCompose.isShown()) {
            bar.setAnchorView(binding.feedCompose);
        }
        bar.show();
    }

    private void snackbar(int message, int actionLabel, @NonNull Runnable action) {
        if (binding == null) {
            return;
        }
        Snackbar bar = Snackbar.make(binding.getRoot(), message, Snackbar.LENGTH_LONG)
                .setAction(actionLabel, ignored -> action.run());
        if (binding.feedCompose.isShown()) {
            bar.setAnchorView(binding.feedCompose);
        }
        bar.show();
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (hidden && videoController != null) {
            videoController.pause();
        } else if (!hidden && binding != null) {
            binding.feedList.post(this::autoplayMostVisibleVideo);
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        wallpaperModel.refresh();
        refreshActivityUnreadBadge();
        if (binding != null && !isHidden()) {
            binding.feedList.post(this::autoplayMostVisibleVideo);
        }
    }

    @Override
    public void onPause() {
        if (videoController != null) {
            videoController.pause();
        }
        super.onPause();
    }

    private void autoplayMostVisibleVideo() {
        if (binding == null || videoController == null || adapter == null || !isResumed()) {
            return;
        }
        if (!(binding.feedList.getLayoutManager() instanceof LinearLayoutManager lm)) {
            return;
        }
        int first = lm.findFirstVisibleItemPosition();
        int last = lm.findLastVisibleItemPosition();
        android.graphics.Rect rect = new android.graphics.Rect();
        for (int pos = first; pos <= last && pos != RecyclerView.NO_POSITION; pos++) {
            if (pos >= adapter.getCurrentList().size()) break;
            FeedRepository.Post post = adapter.getCurrentList().get(pos);
            if (post.video() == null) continue;
            RecyclerView.ViewHolder raw = binding.feedList.findViewHolderForAdapterPosition(pos);
            if (!(raw instanceof PostAdapter.Holder holder)) continue;
            if (holder.videoContainer.getVisibility() != View.VISIBLE
                    || holder.videoContainer.getHeight() <= 0
                    || !holder.videoContainer.getGlobalVisibleRect(rect)) {
                continue;
            }
            if (rect.height() * 2 > holder.videoContainer.getHeight()) {
                String url = AppConfig.absoluteMediaUrl(post.video().url());
                if (url != null) {
                    videoController.autoplayIfNeeded(
                            holder, post.id(), url, holder.videoPlayer,
                            holder.videoPlayPause, holder.videoMute,
                            holder.videoBuffering, holder.videoError);
                }
                return;
            }
        }
    }

    private void sharePostToChat(@NonNull FeedRepository.Post post) {
        if (binding == null || !isAdded() || getChildFragmentManager().isStateSaved()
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
        if (!isAdded() || binding == null || getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(ShareToChatBottomSheet.TAG) != null) {
            return;
        }
        ShareToChatBottomSheet.newInstance(shareText, chats)
                .show(getChildFragmentManager(), ShareToChatBottomSheet.TAG);
    }

    @androidx.annotation.OptIn(markerClass = ExperimentalBadgeUtils.class)
    private void refreshActivityUnreadBadge() {
        if (binding == null || activityApi == null || getContext() == null) return;
        chatOpens.add(ApiResult.safeApiCall(activityApi.unreadCount())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (binding == null || getContext() == null) return;
                    if (!(result instanceof ApiResult.Success<ActivityDto.UnreadCount> ok)
                            || ok.getBody() == null) {
                        return;
                    }
                    long count = ok.getBody().count;
                    viewModel.setLastKnownActivityUnread(count);
                    applyActivityUnreadCount(count);
                }, ignored -> { }));
    }

    @androidx.annotation.OptIn(markerClass = ExperimentalBadgeUtils.class)
    private void applyActivityUnreadCount(long count) {
        if (binding == null || getContext() == null) return;
        if (count > 0L) {
            if (activityBadge == null) {
                activityBadge = BadgeDrawable.create(requireContext());
                // The badge's accessibility delegate replaces the action view's content
                // description with the badge's own, so the spoken label lives on the badge.
                activityBadge.setContentDescriptionQuantityStringsResource(R.plurals.activity_unread_cd);
                BadgeUtils.attachBadgeDrawable(activityBadge, binding.feedToolbar, R.id.action_activity);
            }
            activityBadge.setVisible(true);
            activityBadge.setNumber((int) Math.min(99L, count));
        } else if (activityBadge != null) {
            // A hidden badge reports a null content description, which would leave the bell
            // unlabeled, so drop the badge and restore the view's own label.
            BadgeUtils.detachBadgeDrawable(activityBadge, binding.feedToolbar, R.id.action_activity);
            activityBadge = null;
            binding.feedToolbar.post(this::labelActivityBell);
        }
    }

    private void labelActivityBell() {
        if (binding == null || getContext() == null) return;
        String label = getString(R.string.activity_cd_bell);
        android.view.MenuItem item = binding.feedToolbar.getMenu().findItem(R.id.action_activity);
        if (item != null) {
            androidx.core.view.MenuItemCompat.setContentDescription(item, label);
        }
        View bell = binding.feedToolbar.findViewById(R.id.action_activity);
        if (bell != null) {
            bell.setContentDescription(label);
        }
    }

    private void openPostPhotos(@NonNull FeedRepository.Post post, int index) {
        java.util.List<FeedRepository.Image> resolved = post.resolvedImages();
        if (resolved.isEmpty()) {
            openPost(post);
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
            openPost(post);
            return;
        }
        int clampedIndex = Math.max(0, Math.min(index, items.size() - 1));
        Bundle args = new Bundle();
        args.putString("attachmentId", items.get(clampedIndex).getAttachmentId());
        args.putString("name", items.get(clampedIndex).getDisplayName());
        args.putString("mime", items.get(clampedIndex).getMimeType());
        args.putParcelableArrayList("mediaItems", items);
        args.putInt("initialIndex", clampedIndex);
        if (!SafeNavigation.navigateIfAt(
                this, R.id.publicFeedFragment, R.id.mediaViewerFragment, args)) {
            openPost(post);
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (wallpaperEditor != null && wallpaperEditor.pendingPickRevision() != null) {
            outState.putLong(STATE_WALLPAPER_PICK_EPOCH, wallpaperEditor.pendingPickEpoch());
            outState.putString(STATE_WALLPAPER_PICK_REVISION, wallpaperEditor.pendingPickRevision());
        }
    }

    @androidx.annotation.OptIn(markerClass = ExperimentalBadgeUtils.class)
    private static void setStateVisibility(@NonNull View stateView, boolean visible) {
        int visibility = visible ? View.VISIBLE : View.GONE;
        stateView.setVisibility(visibility);
        if (stateView.getParent() instanceof androidx.core.widget.NestedScrollView scroll) {
            scroll.setVisibility(visibility);
        }
    }

    @androidx.annotation.OptIn(markerClass = ExperimentalBadgeUtils.class)
    @Override
    public void onDestroyView() {
        cancelPendingSearch();
        if (wallpaperEditor != null) wallpaperEditor.dispose();
        wallpaperEditor = null;
        dialogTracker.dismissAll();
        chatOpens.clear();
        openingChat = false;
        if (videoController != null) {
            videoController.release();
            videoController = null;
        }
        if (activityBadge != null && binding != null) {
            BadgeUtils.detachBadgeDrawable(activityBadge, binding.feedToolbar, R.id.action_activity);
        }
        activityBadge = null;
        if (binding != null) {
            binding.feedList.setAdapter(null);
            binding = null;
        }
        adapter = null;
        notesRail = null;
        super.onDestroyView();
    }
}
