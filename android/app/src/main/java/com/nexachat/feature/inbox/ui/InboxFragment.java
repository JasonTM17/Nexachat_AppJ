package com.nexachat.feature.inbox.ui;


import com.nexachat.feature.inbox.model.ActiveNowHeaderRules;
import com.nexachat.feature.inbox.model.ActiveNowPeerRules;
import com.nexachat.feature.inbox.adapter.ConversationPreferenceMenu;
import com.nexachat.feature.inbox.model.InboxBadgeRules;
import com.nexachat.feature.inbox.model.InboxFilter;
import com.nexachat.feature.inbox.model.InboxFilterChipColourRules;
import com.nexachat.feature.inbox.model.InboxFilterChipRules;
import com.nexachat.feature.inbox.model.InboxFilterRules;
import com.nexachat.feature.inbox.model.InboxIdentityRules;
import com.nexachat.feature.inbox.model.InboxOverlayViewportRules;
import com.nexachat.feature.inbox.viewmodel.InboxErrorEvent;
import com.nexachat.feature.inbox.viewmodel.InboxEvent;
import com.nexachat.feature.inbox.viewmodel.InboxGroupRemovalEvent;
import com.nexachat.feature.inbox.viewmodel.InboxPreferenceSuccess;
import com.nexachat.feature.inbox.viewmodel.InboxUiState;
import com.nexachat.feature.inbox.viewmodel.InboxViewModel;
import com.nexachat.feature.inbox.model.WidthDrivenLayoutAction;
import com.nexachat.feature.notes.ui.NotesRail;
import com.nexachat.feature.notes.repository.NotesRepository;
import com.nexachat.feature.safety.ui.ReportSheetFragment;
import com.nexachat.feature.safety.repository.SafetyRepository;
import com.nexachat.feature.inbox.adapter.ConversationPreviewHelper;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.FocusFinder;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.ItemTouchHelper;
import com.nexachat.core.common.RealtimePollingCadence;
import com.nexachat.core.common.SafeNavigation;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.R;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.network.dto.UserDto;
import com.nexachat.core.ui.support.SnackbarDurations;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.data.support.ContactDirectory;
import com.nexachat.databinding.FragmentInboxBinding;
import com.nexachat.feature.contacts.viewmodel.ContactDirectoryViewModel;
import com.nexachat.feature.chat.model.ChatErrorIds;
import com.nexachat.feature.inbox.adapter.ConversationListAdapter;
import com.nexachat.feature.label.model.ConversationLabel;
import com.nexachat.feature.label.model.LabelChipColors;
import com.nexachat.feature.label.ui.LabelDialogFragment;
import com.nexachat.feature.label.viewmodel.LabelUiState;
import com.nexachat.feature.label.viewmodel.LabelViewModel;
import com.nexachat.feature.profile.viewmodel.ProfileViewModel;
import com.nexachat.feature.streak.service.StreakCheckInCoordinator;
import com.nexachat.feature.streak.ui.StreakMilestoneSheet;
import com.nexachat.feature.streak.viewmodel.StreakViewModel;
import dagger.hilt.android.AndroidEntryPoint;
import javax.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Inbox conversation list backed by {@link InboxViewModel}. */
@AndroidEntryPoint
public final class InboxFragment extends Fragment implements ReportSheetFragment.Host {

    private static final int LOAD_MORE_REMAINING_ITEMS = 5;
    private static final int MENU_FEED = 1;
    private static final int MENU_NEW_GROUP = 2;
    private static final int MENU_STARRED = 3;
    private static final String ALL_LABEL_FILTER = "__all_labels__";

    private FragmentInboxBinding binding;
    private InboxViewModel viewModel;
    private ContactDirectoryViewModel contactDirectoryViewModel;
    @NonNull private ContactDirectory contactDirectory = ContactDirectory.empty();
    private LabelViewModel labelViewModel;
    private ProfileViewModel profileViewModel;
    private StreakViewModel streakViewModel;
    @Inject public StreakCheckInCoordinator streakCheckIn;
    @Inject public NotesRepository notesRepository;
    @Inject public SettingsRepository settingsRepository;
    @Inject public SafetyRepository safety;
    @Inject com.nexachat.data.support.SessionOperationTracker operations;
    @Inject com.nexachat.feature.groupcall.model.GroupCallEvents groupCallEvents;
    private final io.reactivex.rxjava3.disposables.SerialDisposable groupCallSubscription =
            new io.reactivex.rxjava3.disposables.SerialDisposable();
    private final SerialDisposable blockProbe = new SerialDisposable();
    private final io.reactivex.rxjava3.disposables.CompositeDisposable blockChanges =
            new io.reactivex.rxjava3.disposables.CompositeDisposable();
    /**
     * Polite Android 13+ notification prompt registered at construction:
     * {@code registerForActivityResult} must run before the fragment reaches
     * CREATED, so the launcher cannot live inside {@link #onResume()}.
     */
    @Nullable private NotesRail notesRail;
    private final ActivityResultLauncher<String> notificationPermissionRequest =
            registerForActivityResult(
                    new ActivityResultContracts.RequestPermission(),
                    this::onNotificationPermissionResult);
    private final ActivityResultLauncher<PickVisualMediaRequest> notePhotoPicker =
            registerForActivityResult(
                    new ActivityResultContracts.PickVisualMedia(),
                    uri -> {
                        if (notesRail != null) {
                            notesRail.onPhotoPickerResult(uri);
                        }
                    });
    private ConversationListAdapter adapter;
    private LinearLayoutManager layoutManager;
    @Nullable private RecyclerView.OnScrollListener paginationScrollListener;
    @Nullable private InboxUiState lastState;
    @Nullable private LabelUiState lastLabelState;
    @NonNull private Map<String, String> lastComposerDrafts = Map.of();
    private List<ConversationLabel> renderedLabels = List.of();
    private boolean labelFiltersInitialized;
    private boolean syncingLabelFilters;
    @Nullable private String boundUserId;
    @Nullable private UserDto boundInboxUser;
    @Nullable private String identityLoadAttemptKey;
    @Nullable private ActiveNowStripBinder activeNowStripBinder;
    private final com.nexachat.core.common.ViewDialogTracker dialogTracker =
            new com.nexachat.core.common.ViewDialogTracker();
    private final Handler autoRefreshHandler = new Handler(Looper.getMainLooper());
    private final RealtimePollingCadence pollingCadence = new RealtimePollingCadence();
    private final Runnable periodicRefresh = new Runnable() {
        @Override
        public void run() {
            if (viewModel == null || binding == null || !isResumed()) {
                return;
            }
            RealtimePollingCadence.TickStep tick = pollingCadence.onTimerTick(
                    android.os.SystemClock.elapsedRealtime(),
                    InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS,
                    RealtimePollingCadence.RECONCILE_INTERVAL_MS);
            if (tick.refreshNow()) {
                viewModel.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
            }
            if (binding != null && isResumed()) {
                autoRefreshHandler.postDelayed(this, tick.nextDelayMs());
            }
        }
    };
    @Nullable private android.view.ViewTreeObserver.OnGlobalFocusChangeListener headerFocusListener;
    @Nullable private View headerFocusRootView;
    @Nullable private AppBarLayout.OnOffsetChangedListener appBarOffsetListener;
    @Nullable private View.OnLayoutChangeListener overlayViewportLayoutListener;
    private int lastAppBarVerticalOffset;
    private int lastAppBarHeight;
    private boolean overlayViewportSyncPosted;
    private boolean pendingEmptyHeaderNudge;
    private boolean emptyStateVisible;
    @Nullable private String lastEmptyStateScopeKey;
    private int lastPaginationErrorMessageId;
    private boolean pullRefreshing;
    private boolean pullRefreshSawLoading;
    private final Runnable clearUnstartedPullRefresh = () -> {
        if (binding == null || !pullRefreshing || pullRefreshSawLoading) {
            return;
        }
        boolean labelFiltering = isLabelFilterSelected();
        boolean inFlight = labelFiltering
                ? lastLabelState.isFilterLoading()
                : (lastState != null && lastState.isLoading());
        if (inFlight) {
            // retrySelectedFilter() no-ops when a label page is already in
            // flight; latch sawLoading so the completing render clears the spinner.
            pullRefreshSawLoading = true;
            return;
        }
        pullRefreshing = false;
        binding.swipeRefresh.setRefreshing(false);
    };
    private final Runnable overlayViewportSyncRunnable = () -> {
        overlayViewportSyncPosted = false;
        if (binding == null) {
            return;
        }
        syncOverlayViewport();
        if (pendingEmptyHeaderNudge) {
            pendingEmptyHeaderNudge = false;
            nudgeCollapsedHeaderForEmptyState();
        }
    };

    @Nullable
    @Override
    public View onCreateView(
            @NonNull LayoutInflater inflater,
            @Nullable ViewGroup container,
            @Nullable Bundle state) {
        binding = FragmentInboxBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onResume() {
        super.onResume();
        maybePromptNotificationPermission();
        if (viewModel != null) {
            viewModel.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        }
        primePollingCadence();
        schedulePeriodicRefresh();
    }

    /**
     * Keeps the visible inbox in sync with peer avatar/name changes without
     * leaving the screen. Removed in {@link #onPause()} and view teardown.
     * While STOMP is open the cadence slows to a bounded reconcile; the 30 s
     * fallback stays in place while the socket is closed or reconnecting.
     */
    private void schedulePeriodicRefresh() {
        autoRefreshHandler.removeCallbacks(periodicRefresh);
        autoRefreshHandler.postDelayed(periodicRefresh, pollingCadence.currentIntervalMs(
                InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS,
                RealtimePollingCadence.RECONCILE_INTERVAL_MS));
    }

    /** Primes the cadence from the synchronous STOMP state so resume never counts as a reconnect. */
    private void primePollingCadence() {
        pollingCadence.reset();
        pollingCadence.onConnectionState(
                viewModel != null && viewModel.isRealtimeOpen(),
                InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS,
                RealtimePollingCadence.RECONCILE_INTERVAL_MS,
                android.os.SystemClock.elapsedRealtime());
    }

    private void onRealtimeConnectionChanged(boolean connected) {
        if (viewModel == null || binding == null || !isResumed()) {
            return;
        }
        RealtimePollingCadence.ConnectionStep step = pollingCadence.onConnectionState(
                connected,
                InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS,
                RealtimePollingCadence.RECONCILE_INTERVAL_MS,
                android.os.SystemClock.elapsedRealtime());
        if (!step.changed()) {
            return;
        }
        autoRefreshHandler.removeCallbacks(periodicRefresh);
        if (step.refreshNow()) {
            // Reconnect catches up on changes missed while the socket was down.
            viewModel.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        }
        autoRefreshHandler.postDelayed(periodicRefresh, step.intervalMs());
    }

    private boolean notificationNoticeShown;
    @Nullable private Snackbar notificationOffSnackbar;

    /**
     * Prompts for {@code POST_NOTIFICATIONS} when the shared cooldown allows it,
     * and otherwise keeps a visible path to system notification settings. The
     * prompt is recorded only when the OS dialog returns (see
     * {@link #onNotificationPermissionResult(boolean)}), so a dismissed or
     * denied prompt does not silently hide the recovery notice for days.
     */
    private void maybePromptNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && ContextCompat.checkSelfPermission(
                        requireContext(), android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            if (!settingsRepository.shouldPromptNotificationPermission()) {
                showNotificationsOffNotice();
                return;
            }
            notificationPermissionRequest.launch(android.Manifest.permission.POST_NOTIFICATIONS);
            return;
        }
        if (com.nexachat.notification.policy.NotificationReliability.notificationsEnabled(
                requireContext())) {
            dismissNotificationsOffNotice();
        } else {
            showNotificationsOffNotice();
        }
        maybePromptFullScreenIntent();
    }

    /** Keeps a visible recovery path when notifications were denied or disabled in system settings. */
    private void showNotificationsOffNotice() {
        if (notificationNoticeShown || !isAdded() || binding == null || getContext() == null) {
            return;
        }
        if (com.nexachat.notification.policy.NotificationReliability.notificationsEnabled(
                requireContext())) {
            return;
        }
        notificationNoticeShown = true;
        Snackbar snackbar = inboxSnackbar(
                getString(R.string.inbox_notifications_off_message), Snackbar.LENGTH_INDEFINITE);
        notificationOffSnackbar = snackbar;
        snackbar.setAction(R.string.notification_health_open_settings, ignored -> {
            openNotificationSettingsSafely(com.nexachat.notification.policy.NotificationReliability
                    .appNotificationSettingsIntent(requireContext()));
        });
        snackbar.addCallback(new Snackbar.Callback() {
            @Override
            public void onDismissed(@Nullable Snackbar transientBottomBar, int event) {
                notificationNoticeShown = false;
                if (notificationOffSnackbar == transientBottomBar) {
                    notificationOffSnackbar = null;
                }
            }
        });
        snackbar.show();
    }

    private void dismissNotificationsOffNotice() {
        Snackbar current = notificationOffSnackbar;
        notificationOffSnackbar = null;
        notificationNoticeShown = false;
        if (current != null) current.dismiss();
    }

    /**
     * Android 14+ denies full-screen call alerts by default unless the user grants
     * the special access. Offer it once after notification permission is granted
     * (including existing installs that already granted it) so incoming calls can
     * light up the lock screen while the app is closed.
     */
    private void maybePromptFullScreenIntent() {
        if (getContext() == null || !isAdded()) {
            return;
        }
        android.content.Context context = requireContext();
        if (!com.nexachat.notification.policy.NotificationReliability.shouldPromptFullScreenAfterGrant(
                Build.VERSION.SDK_INT,
                com.nexachat.notification.policy.NotificationReliability.fullScreenIntentAllowed(context),
                settingsRepository.shouldPromptFullScreenIntent())) {
            return;
        }
        settingsRepository.recordFullScreenIntentPrompt();
        dialogTracker.track(new MaterialAlertDialogBuilder(context)
                .setTitle(R.string.notification_fullscreen_prompt_title)
                .setMessage(R.string.notification_fullscreen_prompt_message)
                .setPositiveButton(R.string.notification_fullscreen_prompt_open, (dialog, which) ->
                        openNotificationSettingsSafely(
                                com.nexachat.notification.policy.NotificationReliability
                                        .fullScreenIntentSettingsIntent(context)))
                .setNegativeButton(R.string.notification_fullscreen_prompt_later, null)
                .show());
    }

    private void onNotificationPermissionResult(boolean granted) {
        // Start the cooldown once the OS dialog actually returned, so a swiped
        // dialog or denied permission does not silently disappear for days.
        settingsRepository.recordNotificationPermissionPrompt();
        if (getContext() == null || !isAdded()) {
            return;
        }
        // Re-evaluate both outcomes: a denial (or grant while app alerts stay
        // off in system settings) surfaces the recovery notice, while a grant
        // dismisses it and offers the one-time full-screen call access prompt.
        maybePromptNotificationPermission();
    }

    private void openNotificationSettingsSafely(@NonNull Intent intent) {
        try {
            startActivity(intent);
        } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
            try {
                android.content.Context ctx = requireContext();
                Intent fallback = com.nexachat.notification.policy.NotificationReliability
                        .appNotificationSettingsIntent(ctx);
                // Avoid retrying the exact same intent that just threw; the app
                // details screen is available on OEM builds without the
                // notification-settings activity.
                if (fallback.filterEquals(intent)) {
                    fallback = com.nexachat.notification.policy.NotificationReliability
                            .appDetailsSettingsIntent(ctx);
                }
                startActivity(fallback);
            } catch (android.content.ActivityNotFoundException | SecurityException ignored) {
                // Settings screen unavailable on this device/profile.
            }
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle state) {
        viewModel = new ViewModelProvider(this).get(InboxViewModel.class);
        contactDirectoryViewModel =
                new ViewModelProvider(this).get(ContactDirectoryViewModel.class);
        labelViewModel = new ViewModelProvider(requireActivity()).get(LabelViewModel.class);
        profileViewModel = new ViewModelProvider(requireActivity()).get(ProfileViewModel.class);
        labelViewModel.load();

        binding.loadingState.setLabel(getString(R.string.inbox_loading_conversations));
        binding.loadingState.setSkeletonEnabled(true);
        fitInboxToolbar();
        binding.inboxUserAvatar.setContentDescription(getString(R.string.profile_title));
        binding.inboxUserAvatar.setOnlineStatus(null);
        binding.inboxUserAvatar.setOnClickListener(v -> openProfileTab());
        profileViewModel.getUiState().observe(getViewLifecycleOwner(), this::renderInboxIdentity);
        ensureSessionIdentity();
        streakViewModel = new ViewModelProvider(this).get(StreakViewModel.class);
        StreakMilestoneSheet.bind(this, streakViewModel);
        streakCheckIn.onAppForeground();
        streakViewModel.loadMine();
        binding.moreButton.setOnClickListener(this::showInboxMenu);
        layoutManager = new LinearLayoutManager(requireContext());
        binding.conversationList.setLayoutManager(layoutManager);
        // Label-free scroll surfaces: rows, chips and the active-now strip's
        // avatars are the focus targets, so the containers' constructor-set
        // focusability only adds unlabeled stops for TalkBack and findings for
        // the a11y sweep's flat dump (#254 — conversationList,
        // inboxFilterScroll, activeNowScroll). Scroll semantics stay intact.
        com.nexachat.core.ui.components.A11yContainerRules.suppressFocusTarget(
                binding.conversationList);
        com.nexachat.core.ui.components.A11yContainerRules.suppressFocusTarget(
                binding.inboxFilterScroll);
        com.nexachat.core.ui.components.A11yContainerRules.suppressFocusTarget(
                binding.activeNowScroll);
        attachSwipeGestureHelper();
        paginationScrollListener = new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                maybeLoadMore();
            }
        };
        binding.conversationList.addOnScrollListener(paginationScrollListener);
        NotesRail notes = new NotesRail(this, binding.inboxNotes, notesRepository,
                R.id.inboxFragment, viewModel.getRealtimeConnected(), viewModel::isRealtimeOpen);
        viewModel.getRealtimeConnected().observe(getViewLifecycleOwner(), connected ->
                onRealtimeConnectionChanged(Boolean.TRUE.equals(connected)));
        notes.setPhotoPickerLauncher(() -> {
            try {
                notePhotoPicker.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build());
            } catch (android.content.ActivityNotFoundException ignored) {
                if (binding != null) {
                    inboxSnackbar(getString(R.string.error_attachment_open), Snackbar.LENGTH_SHORT)
                            .show();
                }
            }
        });
        notesRail = notes;
        binding.swipeRefresh.setOnRefreshListener(() -> {
            pullRefreshing = true;
            pullRefreshSawLoading = false;
            binding.swipeRefresh.removeCallbacks(clearUnstartedPullRefresh);
            binding.swipeRefresh.postDelayed(clearUnstartedPullRefresh, 1500L);
            if (isLabelFilterSelected()) {
                labelViewModel.retrySelectedFilter();
            } else {
                viewModel.refresh();
            }
            notes.refresh();
        });
        binding.inboxSearchPill.setOnClickListener(
                v -> SafeNavigation.navigateIfAt(this, R.id.inboxFragment, R.id.searchFragment));

        binding.activeNowViewAll.setOnClickListener(
                v -> SafeNavigation.navigateIfAt(this, R.id.inboxFragment, R.id.contactsFragment));
        updateActiveNowHeaderLayout();
        activeNowStripBinder = new ActiveNowStripBinder(
                binding.activeNowStrip,
                LayoutInflater.from(requireContext()),
                requireContext());

        // Filter and label chips always share one horizontally scrollable row
        // (fade edge + revealFilter on selection). Wrapping them into stacked
        // rows at large text pushed the conversation list into the lower half
        // of the screen (UX-03), so the row is never switched to vertical.
        expandAppBarForHeaderFocus();
        expandAppBarForKeyboardTraversal();
        appBarOffsetListener = (appBarLayout, verticalOffset) -> {
            lastAppBarVerticalOffset = verticalOffset;
            if (binding != null && binding.emptyState.isInLayout()) {
                scheduleOverlayViewportSync();
            } else {
                syncOverlayViewport();
            }
        };
        binding.appBar.addOnOffsetChangedListener(appBarOffsetListener);
        overlayViewportLayoutListener = (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            int height = bottom - top;
            if (height != (oldBottom - oldTop)) {
                if (binding != null && v == binding.appBar) {
                    if (emptyStateVisible && height > lastAppBarHeight) {
                        pendingEmptyHeaderNudge = true;
                    }
                    lastAppBarHeight = height;
                }
                scheduleOverlayViewportSync();
            }
        };
        binding.appBar.addOnLayoutChangeListener(overlayViewportLayoutListener);
        binding.inboxListViewport.addOnLayoutChangeListener(overlayViewportLayoutListener);
        binding.inboxFilterChips.check(R.id.filterAllChip);
        updateFilterChipsUi(0);
        binding.inboxFilterChips.setOnCheckedStateChangeListener(
                (group, checkedIds) -> {
                    if (checkedIds.isEmpty()) {
                        return;
                    }
                    binding.appBar.setExpanded(true);
                    revealFilter(group.findViewById(checkedIds.get(0)));
                    viewModel.selectFilter(filterForChip(checkedIds.get(0)));
                });
        binding.labelFilterChips.setOnCheckedStateChangeListener((group, checkedIds) -> {
            if (checkedIds.isEmpty() || syncingLabelFilters) return;
            View checked = group.findViewById(checkedIds.get(0));
            if (checked == null) return;
            binding.appBar.setExpanded(true);
            revealFilter(checked);
            Object tag = checked.getTag();
            if (ALL_LABEL_FILTER.equals(tag)) labelViewModel.selectFilter(null);
            else if (tag instanceof String labelId) labelViewModel.selectFilter(labelId);
        });
        configureGroupAction();
        binding.inboxRefreshRetry.setOnClickListener(v -> {
            if (selectedLabelFilterError() != LabelUiState.Error.NONE) {
                labelViewModel.retrySelectedFilter();
            } else {
                viewModel.refresh();
            }
        });
        binding.errorState.setOnRetry(() -> {
            if (selectedLabelFilterError() != LabelUiState.Error.NONE) {
                labelViewModel.retrySelectedFilter();
                return;
            }
            if (lastState != null && lastState.getNextPageError() != null) {
                viewModel.loadNextPage();
            } else {
                viewModel.refresh();
            }
        });
        binding.emptyState.setTitle(getString(R.string.inbox_empty));
        binding.emptyState.setMessage(getString(R.string.inbox_empty_hint));
        binding.emptyState.setIcon(R.drawable.ic_empty_chat);
        binding.inboxUserAvatar.setAvatarInsetDp(7);
        contactDirectoryViewModel.getDirectory().observe(getViewLifecycleOwner(), directory -> {
            contactDirectory = directory == null ? ContactDirectory.empty() : directory;
            if (adapter != null) {
                adapter.setContactDirectory(contactDirectory);
            }
            if (binding != null && lastState != null) {
                renderActiveNowStrip(lastState.getConversations());
            }
        });
        viewModel.getUiState()
                .observe(getViewLifecycleOwner(), this::render);
        viewModel.getComposerDrafts()
                .observe(getViewLifecycleOwner(), this::renderComposerDrafts);
        labelViewModel.getUiState()
                .observe(getViewLifecycleOwner(), this::renderLabels);
        viewModel.getEvents().observe(getViewLifecycleOwner(), raw -> {
            InboxEvent event = raw == null ? null : raw.consume();
            if (event == null || binding == null) {
                return;
            }
            if (event instanceof InboxErrorEvent failure) {
                inboxSnackbar(getText(ChatErrorIds.messageId(failure.getError()))).show();
                return;
            }
            if (event instanceof InboxPreferenceSuccess success) {
                Snackbar snackbar = inboxSnackbar(getText(success.getMessageId()));
                if (success.getUndo() != null) {
                    snackbar.setDuration(SnackbarDurations.UNDO_MS);
                    snackbar.setAction(R.string.action_undo, ignored -> success.getUndo().run());
                }
                snackbar.show();
                return;
            }
            if (event instanceof InboxGroupRemovalEvent removal) {
                String groupTitle = removal.getGroupTitle();
                inboxSnackbar(groupTitle == null || groupTitle.isBlank()
                        ? getString(R.string.inbox_removed_from_group)
                        : getString(R.string.inbox_removed_from_group_named, groupTitle)).show();
            }
        });
        viewModel.getPinError().observe(getViewLifecycleOwner(), error -> {
            if (error != null) {
                viewModel.clearPinError();
            }
        });
    }

    private void renderLabels(@NonNull LabelUiState state) {
        if (binding == null) return;
        lastLabelState = state;
        renderLabelFilters(state);
        if (adapter != null) adapter.setLabelDefinitions(state.getLabels());
        if (lastState != null) render(lastState);
    }

    private void renderInboxIdentity(@NonNull ProfileViewModel.UiState state) {
        if (binding == null) {
            return;
        }
        boundInboxUser = InboxIdentityRules.renderableUser(state.getUser(), signedInUserId());
        binding.inboxUserAvatar.setName(InboxIdentityRules.ownAvatarName(boundInboxUser));
        binding.inboxUserAvatar.setAvatarUrl(
                boundInboxUser == null ? null : boundInboxUser.getAvatarUrl());
        binding.inboxUserAvatar.setOnlineStatus(null);
        if (notesRail != null) {
            notesRail.setSelfProfile(
                    boundInboxUser == null ? null : boundInboxUser.getDisplayName(),
                    boundInboxUser == null ? null : boundInboxUser.getAvatarUrl());
        }
        ensureSessionIdentity();
        if (lastState != null) {
            renderActiveNowStrip(lastState.getConversations());
        }
    }

    /**
     * The shared profile state is activity-scoped and can outlive the session that loaded it.
     * A missing user — or one whose id does not match the signed-in session — triggers a
     * reload so the inbox never renders the previous account's identity.
     */
    private void ensureSessionIdentity() {
        if (profileViewModel == null) {
            return;
        }
        ProfileViewModel.UiState profileState = profileViewModel.getUiState().getValue();
        if (profileState != null && profileState.isLoading()) {
            return;
        }
        String signedInUserId = signedInUserId();
        // One automatic load per view entry and session id; a later entry or a
        // different signed-in user re-arms the retry.
        String attemptKey = signedInUserId == null ? "" : signedInUserId;
        boolean alreadyAttempted = attemptKey.equals(identityLoadAttemptKey);
        if (InboxIdentityRules.needsProfileLoad(profileState, signedInUserId, alreadyAttempted)) {
            identityLoadAttemptKey = attemptKey;
            profileViewModel.load();
        }
    }

    @Nullable
    private String signedInUserId() {
        return lastState == null ? null : lastState.getCurrentUserId();
    }

    private void renderLabelFilters(@NonNull LabelUiState state) {
        ChipGroup group = binding.labelFilterChips;
        if (!InboxFilterChipRules.showLabelFilterRow(state.getLabels().size())) {
            group.setVisibility(View.GONE);
            group.removeAllViews();
            labelFiltersInitialized = false;
            renderedLabels = List.of();
            return;
        }
        group.setVisibility(View.VISIBLE);

        if (!labelFiltersInitialized || !renderedLabels.equals(state.getLabels())) {
            group.removeAllViews();
            labelFiltersInitialized = true;
            renderedLabels = List.copyOf(state.getLabels());
            LayoutInflater chipInflater = LayoutInflater.from(requireContext());
            boolean night = (getResources().getConfiguration().uiMode
                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                    == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            int dotSizePx = Math.round(8f * getResources().getDisplayMetrics().density);
            Chip all = (Chip) chipInflater.inflate(R.layout.item_inbox_label_chip, group, false);
            all.setId(View.generateViewId());
            all.setCheckable(true);
            all.setClickable(true);
            all.setCheckedIconVisible(false);
            all.setText(R.string.label_filter_all);
            all.setTag(ALL_LABEL_FILTER);
            InboxFilterChipColourRules.apply(all, requireContext());
            group.addView(all, new ChipGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            for (ConversationLabel label : state.getLabels()) {
                Chip chip = (Chip) chipInflater.inflate(R.layout.item_inbox_label_chip, group, false);
                chip.setId(View.generateViewId());
                chip.setCheckable(true);
                chip.setClickable(true);
                chip.setCheckedIconVisible(false);
                chip.setText(label.getName());
                chip.setTag(label.getId());
                InboxFilterChipColourRules.apply(chip, requireContext());
                chip.setCheckedIconVisible(false);
                android.graphics.drawable.GradientDrawable dot =
                        new android.graphics.drawable.GradientDrawable();
                dot.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                dot.setColor(LabelChipColors.accentDotArgb(
                        label.getColor().getBackgroundColor(), night));
                chip.setChipIcon(dot);
                chip.setChipIconSize(dotSizePx);
                chip.setChipIconTint(null);
                chip.setChipIconVisible(true);
                chip.setContentDescription(getString(R.string.label_filter_description, label.getName()));
                group.addView(chip, new ChipGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            Chip manage = (Chip) chipInflater.inflate(R.layout.item_inbox_label_chip, group, false);
            manage.setId(View.generateViewId());
            manage.setCheckable(false);
            manage.setClickable(true);
            manage.setText(R.string.label_manage);
            InboxFilterChipColourRules.apply(manage, requireContext());
            manage.setCheckedIconVisible(false);
            manage.setContentDescription(getString(R.string.label_manage_description));
            manage.setOnClickListener(v -> LabelDialogFragment.show(requireActivity(), null));
            group.addView(manage, new ChipGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        syncingLabelFilters = true;
        try {
            for (int index = 0; index < group.getChildCount(); index++) {
                View child = group.getChildAt(index);
                if (!(child instanceof Chip chip) || !chip.isCheckable()) continue;
                boolean selected = state.getSelectedFilterId() == null
                        ? ALL_LABEL_FILTER.equals(chip.getTag())
                        : state.getSelectedFilterId().equals(chip.getTag());
                chip.setChecked(selected);
            }
        } finally {
            syncingLabelFilters = false;
        }
    }

    private void showInboxMenu(@NonNull View anchor) {
        PopupMenu menu = dialogTracker.track(new PopupMenu(requireContext(), anchor));
        menu.getMenu().add(Menu.NONE, MENU_FEED, Menu.NONE, R.string.feed_title);
        menu.getMenu().add(Menu.NONE, MENU_NEW_GROUP, Menu.NONE, R.string.group_create_title);
        menu.getMenu().add(Menu.NONE, MENU_STARRED, Menu.NONE, R.string.starred_messages_title);
        menu.setOnMenuItemClickListener(this::onInboxMenuItemSelected);
        menu.show();
    }

    private boolean onInboxMenuItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == MENU_FEED) {
            SafeNavigation.navigateIfAt(this, R.id.inboxFragment, R.id.publicFeedFragment);
            return true;
        }
        if (item.getItemId() == MENU_NEW_GROUP) {
            SafeNavigation.navigateIfAt(this, R.id.inboxFragment, R.id.groupCreateFragment);
            return true;
        }
        if (item.getItemId() == MENU_STARRED) {
            SafeNavigation.navigateIfAt(this, R.id.inboxFragment, R.id.starredMessagesFragment);
            return true;
        }
        return false;
    }

    private void openConversation(@NonNull String conversationId) {
        Bundle args = new Bundle();
        args.putString("conversationId", conversationId);
        ConversationSummary row = findConversationRow(conversationId);
        if (row != null) {
            // UX-05: hand the tapped row's identity to the chat so its first toolbar
            // frame shows the real name/avatar instead of a generic "Chat" placeholder.
            args.putString(com.nexachat.feature.chat.ui.ChatFragment.ARG_SEED_TITLE,
                    ConversationPreviewHelper.displayTitle(requireContext(), row, contactDirectory));
            args.putString(com.nexachat.feature.chat.ui.ChatFragment.ARG_SEED_AVATAR,
                    row.getDisplayAvatar());
            args.putBoolean(com.nexachat.feature.chat.ui.ChatFragment.ARG_SEED_GROUP, row.isGroup());
        }
        SafeNavigation.navigateIfAt(this, R.id.inboxFragment, R.id.chatFragment, args);
    }

    @Nullable
    private ConversationSummary findConversationRow(@NonNull String conversationId) {
        if (lastState == null) {
            return null;
        }
        for (ConversationSummary row : lastState.getConversations()) {
            if (conversationId.equals(row.getId())) {
                return row;
            }
        }
        return null;
    }

    private void ensureAdapter(@Nullable String currentUserId) {
        if (adapter != null && Objects.equals(boundUserId, currentUserId)) {
            return;
        }
        boundUserId = currentUserId;
        adapter = new ConversationListAdapter(
                new ConversationListAdapter.Listener() {
                    @Override
                    public void onConversationClick(@NonNull String conversationId) {
                        openConversation(conversationId);
                    }

                    @Override
                    public void onConversationLongClick(@NonNull ConversationSummary conversation) {
                        showPreferenceActions(conversation);
                    }
                },
                currentUserId,
                getString(R.string.time_just_now),
                getString(R.string.time_yesterday));
        adapter.setContactDirectory(contactDirectory);
        adapter.setComposerDrafts(lastComposerDrafts);
        adapter.setActiveGroupCalls(groupCallEvents.snapshot());
        groupCallSubscription.set(groupCallEvents.observeAll()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(calls -> {
                    if (adapter != null) {
                        adapter.setActiveGroupCalls(calls);
                    }
                }, ignored -> { }));
        binding.conversationList.setAdapter(adapter);
    }

    private void renderComposerDrafts(@Nullable Map<String, String> drafts) {
        lastComposerDrafts = drafts == null ? Map.of() : Map.copyOf(drafts);
        if (adapter != null) {
            adapter.setComposerDrafts(lastComposerDrafts);
        }
    }

    @Override public void onReportSent() {
        if (binding != null) inboxSnackbar(getText(R.string.report_sent_snackbar)).show();
    }

    private void showBlockFailure(long session) {
        if (binding != null && operations.isCurrent(session)) {
            inboxSnackbar(getText(R.string.error_generic)).show();
        }
    }

    private void confirmBlock(ConversationSummary row, String peer, boolean blocked, long session) {
        if (binding == null || !isResumed() || !operations.isCurrent(session)) return;
        String name = ConversationPreviewHelper.displayTitle(
                requireContext(), row, contactDirectory);
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(blocked ? R.string.inbox_unblock_dialog : R.string.block_user_dialog_title, name))
                .setNegativeButton(R.string.action_cancel, null);
        if (!blocked) dialog.setMessage(R.string.block_user_dialog_body);
        dialogTracker.track(dialog.setPositiveButton(blocked ? R.string.unblock_user : R.string.block_user,
                (popup, which) -> {
                    if (!operations.isCurrent(session)) return;
                    blockChanges.add((blocked ? safety.unblockUser(peer) : safety.blockUser(peer))
                            .subscribeOn(Schedulers.io())
                            .observeOn(AndroidSchedulers.mainThread())
                            .subscribe(() -> {
                                if (binding == null || !operations.isCurrent(session)) return;
                                inboxSnackbar(getText(blocked ? R.string.user_unblocked_snackbar
                                        : R.string.user_blocked_snackbar)).show();
                                viewModel.refresh();
                            }, failure -> showBlockFailure(session)));
                }).show());
    }

    private void showPreferenceActions(@NonNull ConversationSummary conversation) {
        blockProbe.set(null);
        long session = operations.currentGeneration();
        dialogTracker.track(ConversationPreferenceMenu.showInboxActions(
                requireContext(),
                conversation,
                new ConversationPreferenceMenu.Listener() {
                    @Override
                    public void onMuteOptions() {
                        dialogTracker.track(ConversationPreferenceMenu.showMutePresets(requireContext(), false, this));
                    }

                    @Override
                    public void onBlockOptions() {
                        String peer = conversation.getOtherUserId();
                        if (!operations.isCurrent(session) || conversation.isGroup()
                                || peer == null || peer.isBlank()) return;
                        blockProbe.set(safety.blockStatus(peer)
                                .subscribeOn(Schedulers.io())
                                .observeOn(AndroidSchedulers.mainThread())
                                .subscribe(blocked -> confirmBlock(conversation, peer, blocked, session),
                                        error -> showBlockFailure(session)));
                    }

                    @Override
                    public void onRemoveLocal() {
                        String account = signedInUserId();
                        if (account == null || !operations.isCurrent(session)) return;
                        String title = ConversationPreviewHelper.displayTitle(
                                requireContext(), conversation, contactDirectory);
                        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                                .setTitle(R.string.chat_remove_local)
                                .setMessage(getString(R.string.chat_remove_local_detail, title))
                                .setNegativeButton(R.string.action_cancel, null)
                                .setPositiveButton(R.string.chat_remove_confirm, (dialog, which) -> {
                                    if (binding == null || !operations.isCurrent(session)
                                            || !account.equals(signedInUserId())) return;
                                    viewModel.hideConversationFromLocalInbox(
                                            conversation.getId(), conversation.getLastMessageSeq());
                                }).show());
                    }

                    @Override
                    public void onReport() {
                        if (!operations.isCurrent(session) || getChildFragmentManager().isStateSaved()
                                || getChildFragmentManager().findFragmentByTag(ReportSheetFragment.TAG) != null) return;
                        ReportSheetFragment.forConversation(conversation.getId())
                                .show(getChildFragmentManager(), ReportSheetFragment.TAG);
                    }

                    @Override
                    public void onTogglePin(boolean pin) {
                        viewModel.togglePin(conversation);
                    }

                    @Override
                    public void onMute(@Nullable java.time.Instant until) {
                        if (until == null) {
                            viewModel.muteConversationForever(conversation.getId());
                        } else {
                            viewModel.muteConversation(conversation.getId(), until);
                        }
                    }

                    @Override
                    public void onUnmute() {
                        viewModel.unmuteConversation(conversation.getId());
                    }

                    @Override
                    public void onArchive(boolean archive) {
                        viewModel.setConversationArchived(conversation.getId(), archive);
                    }

                    @Override
                    public void onSetAiOptOut(boolean optOut) {
                        viewModel.setConversationAiOptOut(conversation.getId(), optOut);
                    }

                    @Override
                    public void onMarkUnread() {
                        viewModel.markConversationUnread(conversation.getId());
                    }

                    @Override
                    public void onMarkRead() {
                        viewModel.markConversationRead(conversation.getId());
                    }
                }, () -> LabelDialogFragment.show(requireActivity(), conversation.getId())));
    }

    private void render(@NonNull InboxUiState source) {
        if (binding == null) return;
        // InboxViewModel already applies local-inbox hiding (and its one-time restore
        // side effect) when building state, so render never touches SharedPreferences.
        InboxUiState state = source;
        String previousUserId = lastState == null ? null : lastState.getCurrentUserId();
        lastState = state;
        ensureAdapter(state.getCurrentUserId());
        ensureSessionIdentity();
        if (!Objects.equals(previousUserId, state.getCurrentUserId())) {
            // The avatar binds only a session-verified user, so it must rebind once the
            // session id resolves — otherwise a profile that landed early stays blank.
            ProfileViewModel.UiState profileState = profileViewModel.getUiState().getValue();
            if (profileState != null) {
                renderInboxIdentity(profileState);
            }
        }
        if (lastLabelState != null) adapter.setLabelDefinitions(lastLabelState.getLabels());
        List<ConversationSummary> rows = state.getConversations();
        List<ConversationSummary> visibleRows = state.getVisibleConversations();
        boolean labelFiltering = isLabelFilterSelected();
        boolean labelFilterLoading = labelFiltering && lastLabelState.isFilterLoading();
        LabelUiState.Error labelError = selectedLabelFilterError();
        boolean labelFilterError = labelError != LabelUiState.Error.NONE;
        int labelErrorMessage = switch (labelError) {
            case OFFLINE -> R.string.inbox_network_retry;
            case RATE_LIMITED -> R.string.error_rate_limited;
            default -> R.string.error_generic;
        };
        if (labelFiltering) {
            Set<String> filteredIds = lastLabelState.getFilteredConversationIds();
            visibleRows = visibleRows.stream().filter(row -> filteredIds.contains(row.getId())).toList();
        }
        submitRowsPreservingPosition(visibleRows);
        syncFilterChip(state.getSelectedFilter());
        updateFilterChipsUi(state.getTotalUnread());
        boolean showSocialRails = InboxOverlayViewportRules.showSocialRails(
                state.getSelectedFilter(), labelFiltering) && !isLandscape();
        binding.inboxNotes.setVisibility(showSocialRails ? View.VISIBLE : View.GONE);
        renderActiveNowStrip(rows, showSocialRails);
        boolean showList = !visibleRows.isEmpty();
        // Keep the first row readable during reconnect and background refresh.
        boolean syncing = showList && (labelFiltering ? labelFilterLoading : state.isLoading());
        binding.inboxSyncProgress.setVisibility(syncing ? View.VISIBLE : View.INVISIBLE);
        boolean loading = labelFiltering ? labelFilterLoading
                : state.isLoading() || (state.isLoadingMore() && state.hasMore());
        if (pullRefreshing) {
            boolean refreshInFlight = labelFiltering ? labelFilterLoading : state.isLoading();
            if (refreshInFlight) {
                pullRefreshSawLoading = true;
                binding.swipeRefresh.removeCallbacks(clearUnstartedPullRefresh);
            } else if (pullRefreshSawLoading) {
                pullRefreshing = false;
                pullRefreshSawLoading = false;
                binding.swipeRefresh.removeCallbacks(clearUnstartedPullRefresh);
                binding.swipeRefresh.setRefreshing(false);
            }
        }
        ApiError inboxError = state.getError();
        ApiError error = inboxError != null ? inboxError : state.getNextPageError();
        boolean showLoading = !showList && loading;
        boolean showError = !showLoading && !showList
                && (labelFiltering ? labelFilterError : error != null);
        boolean showEmpty = !showLoading && !showError && !showList;
        boolean showRefreshError = showList
                && (labelFiltering ? labelFilterError : !state.isLoading() && inboxError != null);

        binding.loadingState.setVisibility(showLoading ? View.VISIBLE : View.GONE);
        binding.conversationList.setVisibility(showList ? View.VISIBLE : View.GONE);
        // swipeRefresh stays visible even when empty: the empty/error/loading
        // overlays in the FrameLayout do not consume touches, so pull-to-refresh
        // still works on an empty inbox.
        binding.swipeRefresh.setVisibility(View.VISIBLE);
        binding.emptyState.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        binding.errorState.setVisibility(showError ? View.VISIBLE : View.GONE);
        String emptyScopeKey = !showEmpty ? null
                : (labelFiltering ? "label:" + lastLabelState.getSelectedFilterId() : state.getSelectedFilter().name());
        boolean shouldNudgeEmptyHeader = showEmpty
                && (!emptyStateVisible || !Objects.equals(lastEmptyStateScopeKey, emptyScopeKey));
        emptyStateVisible = showEmpty;
        lastEmptyStateScopeKey = emptyScopeKey;
        if (binding.emptyState.isInLayout()) {
            scheduleOverlayViewportSync();
        } else {
            syncOverlayViewport();
        }
        if (shouldNudgeEmptyHeader) {
            pendingEmptyHeaderNudge = true;
            scheduleOverlayViewportSync();
        }
        if (showRefreshError) {
            int message = labelFilterError ? labelErrorMessage : inboxErrorMessage(inboxError);
            String text = getString(message);
            if (!TextUtils.equals(binding.inboxRefreshErrorMessage.getText(), text)) {
                binding.inboxRefreshErrorMessage.setText(text);
            }
        }
        binding.inboxRefreshError.setVisibility(showRefreshError ? View.VISIBLE : View.GONE);
        if (showEmpty) {
            if (labelFiltering) {
                ConversationLabel selected = lastLabelState.getLabels().stream()
                        .filter(label -> label.getId().equals(lastLabelState.getSelectedFilterId()))
                        .findFirst().orElse(null);
                binding.emptyState.setTitle(selected == null
                        ? getString(R.string.label_empty_manage)
                        : getString(R.string.label_empty_filter, selected.getName()));
                binding.emptyState.setMessage("");
                binding.emptyState.clearAction();
            } else {
                binding.emptyState.setTitle(getString(emptyMessageFor(state.getSelectedFilter())));
                binding.emptyState.setMessage(state.getSelectedFilter() == InboxFilter.ALL
                        ? getString(R.string.inbox_empty_hint)
                        : "");
                if (state.getSelectedFilter() == InboxFilter.ALL) {
                    binding.emptyState.setAction(
                            R.string.inbox_new_chat,
                            () -> SafeNavigation.navigateIfAt(this, R.id.inboxFragment, R.id.searchFragment));
                } else {
                    binding.emptyState.clearAction();
                }
            }
        } else {
            binding.emptyState.clearAction();
        }
        if (showError) {
            int message = labelFilterError ? labelErrorMessage : inboxErrorMessage(error);
            binding.errorState.setMessage(getString(message));
        }
        if (showList && !labelFiltering) showPaginationError(state);
        else lastPaginationErrorMessageId = 0;
    }

    private boolean isLabelFilterSelected() {
        return lastLabelState != null && lastLabelState.getSelectedFilterId() != null;
    }

    private LabelUiState.Error selectedLabelFilterError() {
        return isLabelFilterSelected() && !lastLabelState.isFilterLoading()
                ? lastLabelState.getFilterError() : LabelUiState.Error.NONE;
    }

    private static int inboxErrorMessage(ApiError error) {
        return error instanceof ApiError.Network
                ? R.string.inbox_network_retry : ChatErrorIds.messageId(error);
    }

    private void submitRowsPreservingPosition(@NonNull List<ConversationSummary> rows) {
        if (adapter == null || binding == null) return;
        if (adapter.getCurrentList().equals(rows)) return;
        int firstPosition = layoutManager == null ? RecyclerView.NO_POSITION
                : layoutManager.findFirstVisibleItemPosition();
        // A row restored at the very top (archive undo, a newer message bump)
        // must become visible: re-anchoring to the displaced first item leaves
        // it one row-height above the viewport — submitted but never laid out.
        boolean atTop = firstPosition <= 0;
        String anchorId = null;
        int anchorOffset = 0;
        if (!atTop && firstPosition < adapter.getItemCount()) {
            anchorId = adapter.getCurrentList().get(firstPosition).getId();
            View anchor = layoutManager.findViewByPosition(firstPosition);
            if (anchor != null) anchorOffset = anchor.getTop() - binding.conversationList.getPaddingTop();
        }
        final String preservedId = anchorId;
        final int preservedOffset = anchorOffset;
        final boolean scrollToTop = atTop;
        adapter.submitList(rows, () -> {
            if (binding == null) return;
            if (scrollToTop) {
                if (layoutManager != null) {
                    layoutManager.scrollToPositionWithOffset(0, binding.conversationList.getPaddingTop());
                }
                binding.appBar.setExpanded(true, false);
            } else if (preservedId != null && layoutManager != null) {
                List<ConversationSummary> current = adapter.getCurrentList();
                for (int i = 0; i < current.size(); i++) {
                    if (preservedId.equals(current.get(i).getId())) {
                        layoutManager.scrollToPositionWithOffset(i, preservedOffset);
                        break;
                    }
                }
            }
            binding.conversationList.post(this::maybeLoadMore);
        });
    }

    private void maybeLoadMore() {
        if (binding == null || adapter == null || lastState == null
                || isLabelFilterSelected()
                || !lastState.hasMore()
                || lastState.isLoading()
                || lastState.isLoadingMore()
                || lastState.getError() != null
                || lastState.getNextPageError() != null) {
            return;
        }
        int itemCount = adapter.getItemCount();
        if (itemCount == 0) {
            viewModel.loadNextPage();
            return;
        }
        if (layoutManager == null) return;
        int lastVisible = layoutManager.findLastVisibleItemPosition();
        if (lastVisible == RecyclerView.NO_POSITION) {
            if (itemCount <= LOAD_MORE_REMAINING_ITEMS) viewModel.loadNextPage();
            return;
        }
        int remaining = itemCount - lastVisible - 1;
        if (remaining <= LOAD_MORE_REMAINING_ITEMS) viewModel.loadNextPage();
    }

    private void showPaginationError(@NonNull InboxUiState state) {
        ApiError error = state.getNextPageError();
        if (error == null) {
            lastPaginationErrorMessageId = 0;
            return;
        }
        int messageId = ChatErrorIds.messageId(error);
        if (lastPaginationErrorMessageId == messageId || binding == null) return;
        lastPaginationErrorMessageId = messageId;
        inboxSnackbar(getText(messageId))
                .setAction(R.string.action_retry, ignored -> viewModel.loadNextPage())
                .show();
    }

    private void configureGroupAction() {
        // Keep the New group shortcut beside the search pill so a floating button
        // never covers a conversation row's timestamp or unread badge above the bottom nav.
        binding.createGroupFab.setVisibility(View.GONE);
        binding.createGroupInline.setVisibility(View.VISIBLE);
        binding.inboxSearchPill.setNextFocusForwardId(R.id.createGroupInline);
        binding.conversationList.setPaddingRelative(binding.conversationList.getPaddingStart(),
                binding.conversationList.getPaddingTop(), binding.conversationList.getPaddingEnd(),
                getResources().getDimensionPixelSize(R.dimen.space_md));
        androidx.appcompat.widget.TooltipCompat.setTooltipText(
                binding.createGroupInline, getText(R.string.inbox_new_group));
        binding.createGroupInline.setOnClickListener(
                v -> SafeNavigation.navigateIfAt(this, R.id.inboxFragment, R.id.groupCreateFragment));
    }

    private Snackbar inboxSnackbar(CharSequence message) {
        return inboxSnackbar(message, Snackbar.LENGTH_LONG);
    }

    private Snackbar inboxSnackbar(CharSequence message, int duration) {
        Snackbar snackbar = Snackbar.make(binding.getRoot(), message, duration);
        return binding.createGroupFab.getVisibility() == View.VISIBLE
                ? snackbar.setAnchorView(binding.createGroupFab) : snackbar;
    }

    private void updateFilterChipsUi(int totalUnread) {
        if (binding == null) {
            return;
        }
        if (totalUnread > 0) {
            binding.filterUnreadChip.setText(getString(
                    R.string.a11y_inbox_filter_unread_count,
                    getString(R.string.inbox_filter_unread),
                    totalUnread));
        } else {
            binding.filterUnreadChip.setText(R.string.inbox_filter_unread);
        }
        refreshInboxFilterChipColours();
    }

    private void refreshInboxFilterChipColours() {
        ChipGroup group = binding.inboxFilterChips;
        for (int index = 0; index < group.getChildCount(); index++) {
            View child = group.getChildAt(index);
            if (child instanceof Chip chip) {
                InboxFilterChipColourRules.apply(chip, requireContext());
            }
        }
    }

    /**
     * Large text makes the horizontal carousel unreliable, so the filter and label
     * chip groups wrap onto stacked rows that fill the screen width instead. Inside
     * a HorizontalScrollView children measure with unbounded width, so each group
     * gets the viewport's inner width explicitly before it can wrap. The rule is
     * re-run on every width change because the first runnable can beat the first
     * layout pass and measure a zero viewport.
     */
    /**
     * Re-expands the collapsed header when a control inside it receives focus.
     * TalkBack and keyboard users can land on a filter chip while the app bar
     * is still hidden under the list; expanding on focus keeps the control
     * visible instead of leaving a focused, clipped node in the tree.
     */
    private void expandAppBarForHeaderFocus() {
        headerFocusRootView = binding.getRoot();
        headerFocusListener = (oldFocus, newFocus) -> {
            if (binding == null) {
                return;
            }
            for (View view = newFocus; view != null; ) {
                if (view == binding.appBar) {
                    binding.appBar.setExpanded(true);
                    return;
                }
                view = view.getParent() instanceof View parent ? parent : null;
            }
        };
        headerFocusRootView.getViewTreeObserver().addOnGlobalFocusChangeListener(headerFocusListener);
    }

    /**
     * Restores a keyboard path through the header. Three separate blockers
     * made header controls unreachable from {@code conversationList}:
     *
     * <p>1) Material's {@code AppBarLayout} is a keyboard navigation cluster
     * with {@code touchscreenBlocksFocus}, so {@code requestFocus} on any
     * descendant that is not {@code focusableInTouchMode} returns false —
     * every header control (search pill, filter chips, toolbar buttons) was
     * permanently unfocusable whether the bar was expanded or collapsed. The
     * cluster grouping stays; only the touchscreen block is cleared.
     *
     * <p>2) On this platform build the directional focus search never
     * resolves a downward target out of the toolbar, and user-specified
     * {@code nextFocusDown}/{@code nextFocusForward}/{@code nextClusterForward}
     * lookups fail the same way. The unhandled DOWN listener on the app bar
     * therefore re-resolves the XML-wired {@code nextFocusDownId} manually
     * (only when the framework dead-ends), and a shared key listener performs
     * the wired {@code nextFocusForwardId} jump for TAB at each segment
     * boundary (last toolbar button, search pill, last filter chip).
     *
     * <p>3) With the bar collapsed, header children are also pruned from the
     * focus tree, so DPAD_UP from the top conversation row can have no
     * target and surfaces here as an unhandled key. The listener only
     * consumes that dead-end case: any real upward target (a row above, or
     * the off-screen-but-laid-out header chips/pill via the root-wide
     * finder) belongs to ordinary traversal — expand, then hand focus to
     * the search pill.
     */
    private void expandAppBarForKeyboardTraversal() {
        binding.appBar.setTouchscreenBlocksFocus(false);
        ViewCompat.addOnUnhandledKeyEventListener(binding.appBar,
                (view, event) -> {
                    if (binding == null
                            || event.getAction() != KeyEvent.ACTION_DOWN
                            || event.getKeyCode() != KeyEvent.KEYCODE_DPAD_DOWN) {
                        return false;
                    }
                    View focused = binding.getRoot().findFocus();
                    if (focused == null
                            || focused.getNextFocusDownId() == View.NO_ID) {
                        return false;
                    }
                    View next = binding.getRoot().findViewById(
                            focused.getNextFocusDownId());
                    return next != null && next.requestFocus();
                });
        // The appBar cluster wraps TAB inside itself and never reaches the
        // nextFocusForward resolution on this framework build, so the views
        // that close a forward segment get an explicit key path instead.
        View.OnKeyListener forwardTab = (v, keyCode, event) -> {
            if (binding == null
                    || event.getAction() != KeyEvent.ACTION_DOWN
                    || keyCode != KeyEvent.KEYCODE_TAB
                    || event.isShiftPressed()
                    || v.getNextFocusForwardId() == View.NO_ID) {
                return false;
            }
            View next = binding.getRoot().findViewById(v.getNextFocusForwardId());
            return next != null && next.requestFocus();
        };
        binding.moreButton.setOnKeyListener(forwardTab);
        binding.inboxSearchPill.setOnKeyListener(forwardTab);
        binding.createGroupInline.setOnKeyListener(forwardTab);
        binding.activeNowViewAll.setOnKeyListener(forwardTab);
        binding.filterArchivedChip.setOnKeyListener(forwardTab);
        ViewCompat.addOnUnhandledKeyEventListener(binding.conversationList,
                (view, event) -> {
                    if (binding == null
                            || event.getAction() != KeyEvent.ACTION_DOWN
                            || event.getKeyCode() != KeyEvent.KEYCODE_DPAD_UP) {
                        return false;
                    }
                    View focused = binding.conversationList.getFocusedChild();
                    if (focused == null) {
                        return false;
                    }
                    View next = focused.focusSearch(View.FOCUS_UP);
                    if (next == null) {
                        next = FocusFinder.getInstance()
                                .findNextFocus(binding.getRoot(), focused, View.FOCUS_UP);
                    }
                    if (next != null && next != focused) {
                        return false;
                    }
                    binding.appBar.setExpanded(true);
                    binding.inboxSearchPill.post(() -> {
                        if (binding != null) {
                            binding.inboxSearchPill.requestFocus();
                        }
                    });
                    return true;
                });
    }

    private static void revealFilter(@Nullable View chip) {
        if (chip == null) return;
        chip.post(() -> {
            if (!chip.isAttachedToWindow()) return;
            int gap = chip.getResources().getDimensionPixelSize(R.dimen.space_sm);
            chip.requestRectangleOnScreen(new android.graphics.Rect(
                    -gap, 0, chip.getWidth() + gap, chip.getHeight()), false);
        });
    }

    /** Keeps the brand on one line when the actions can take their own row. */
    private void fitInboxToolbar() {
        FragmentInboxBinding current = binding;
        LinearLayout content = current.inboxToolbarContent;
        content.addOnLayoutChangeListener((view, left, top, right, bottom,
                oldLeft, oldTop, oldRight, oldBottom) -> {
            if (binding != current) return;
            TextView title = current.inboxBrandTitle;
            LinearLayout.LayoutParams titleParams = (LinearLayout.LayoutParams) title.getLayoutParams();
            int brandWidth = current.inboxBrandMark.getMeasuredWidth() + titleParams.getMarginStart()
                    + (int) Math.ceil(Layout.getDesiredWidth(title.getText(), title.getPaint()));
            boolean stack = brandWidth + current.inboxToolbarActions.getMeasuredWidth() > right - left;
            int orientation = stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL;
            if (content.getOrientation() == orientation) return;
            content.setOrientation(orientation);
            LinearLayout.LayoutParams brand = (LinearLayout.LayoutParams) current.inboxBrand.getLayoutParams();
            brand.width = stack ? ViewGroup.LayoutParams.MATCH_PARENT : 0;
            brand.weight = stack ? 0f : 1f;
            current.inboxBrand.setLayoutParams(brand);
        });
    }

    /**
     * "View all" sits beside the title only while both fit with a clear gap;
     * crowded rows (Vietnamese at 2x text) stack the action under the title.
     * The decision is re-run on every width change because the first runnable
     * can beat the first layout pass and measure a zero-width row.
     */
    private void updateActiveNowHeaderLayout() {
        final LinearLayout row = binding.activeNowHeaderRow;
        WidthDrivenLayoutAction action = new WidthDrivenLayoutAction(
                () -> binding == null ? 0 : row.getWidth(),
                this::stackActiveNowHeaderIfNeeded);
        row.post(action::run);
        row.addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    if (right - left != oldRight - oldLeft) {
                        action.run();
                    }
                });
    }

    private void stackActiveNowHeaderIfNeeded(int rowWidth) {
        if (binding == null) {
            return;
        }
        LinearLayout row = binding.activeNowHeaderRow;
        TextView title = binding.activeNowTitle;
        TextView action = binding.activeNowViewAll;
        float titleWidth = measuredTextWidth(title);
        float actionWidth = Math.max(
                Layout.getDesiredWidth(action.getText(), action.getPaint()),
                action.getMinWidth());
        // The whole horizontal gap between title and action is the action's
        // margin; while stacked that margin reads zero, so the gap the row
        // would restore is what the rule measures against.
        float separation = getResources().getDimension(R.dimen.space_sm);
        float available = rowWidth - row.getPaddingLeft() - row.getPaddingRight();
        boolean wrapped = title.getLayout() != null && title.getLineCount() > 1;
        applyActiveNowHeaderOrientation(
                wrapped || ActiveNowHeaderRules.actionStacksBelowTitle(
                        titleWidth, actionWidth, separation, available));
    }

    private void applyActiveNowHeaderOrientation(boolean stack) {
        LinearLayout row = binding.activeNowHeaderRow;
        int target = stack ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL;
        if (row.getOrientation() == target) {
            return;
        }
        row.setOrientation(target);
        LinearLayout.LayoutParams titleParams =
                (LinearLayout.LayoutParams) binding.activeNowTitle.getLayoutParams();
        LinearLayout.LayoutParams actionParams =
                (LinearLayout.LayoutParams) binding.activeNowViewAll.getLayoutParams();
        int gap = getResources().getDimensionPixelSize(R.dimen.space_sm);
        if (stack) {
            titleParams.width = ViewGroup.LayoutParams.MATCH_PARENT;
            titleParams.weight = 0;
            actionParams.gravity = Gravity.END;
            actionParams.setMarginStart(0);
            actionParams.topMargin = gap;
        } else {
            titleParams.width = 0;
            titleParams.weight = 1;
            actionParams.gravity = Gravity.NO_GRAVITY;
            actionParams.setMarginStart(gap);
            actionParams.topMargin = 0;
        }
        binding.activeNowTitle.setLayoutParams(titleParams);
        binding.activeNowViewAll.setLayoutParams(actionParams);
    }

    /** Widest laid-out line; falls back to the one-line desired width pre-layout. */
    private static float measuredTextWidth(@NonNull TextView view) {
        Layout layout = view.getLayout();
        if (layout == null || layout.getLineCount() == 0) {
            return Layout.getDesiredWidth(view.getText(), view.getPaint());
        }
        float width = 0;
        for (int line = 0; line < layout.getLineCount(); line++) {
            width = Math.max(width, layout.getLineWidth(line));
        }
        return width;
    }

    /**
     * Opens Profile as the top-level tab through the host dock, so returning
     * to Chats restores the Inbox rather than a Profile pushed onto its stack.
     */
    private void openProfileTab() {
        if (!isAdded()) {
            return;
        }
        android.app.Activity activity = getActivity();
        if (activity instanceof com.nexachat.core.ui.activity.NexaHostActivity host
                && host.selectBottomNavDestination(R.id.profileFragment)) {
            return;
        }
        SafeNavigation.navigateIfAt(this, R.id.inboxFragment, R.id.profileFragment, null,
                com.nexachat.core.ui.policy.BottomNavPolicy.buildTabSwitchNavOptions());
    }

    private boolean isLandscape() {
        return getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
    }

    private void renderActiveNowStrip(@NonNull List<ConversationSummary> rows) {
        boolean showSocialRails = (lastState == null || InboxOverlayViewportRules.showSocialRails(
                lastState.getSelectedFilter(), isLabelFilterSelected())) && !isLandscape();
        renderActiveNowStrip(rows, showSocialRails);
    }

    private void renderActiveNowStrip(
            @NonNull List<ConversationSummary> rows,
            boolean showSocialRails) {
        if (binding == null || activeNowStripBinder == null) {
            return;
        }
        if (!showSocialRails) {
            binding.activeNowSection.setVisibility(View.GONE);
            return;
        }
        float fontScale = getResources().getConfiguration().fontScale;
        List<ConversationSummary> onlinePeers = ActiveNowPeerRules.selectOnlineDirectPeers(
                InboxFilterRules.apply(rows, InboxFilter.ALL));
        binding.activeNowSection.setVisibility(onlinePeers.isEmpty() ? View.GONE : View.VISIBLE);
        if (onlinePeers.isEmpty()) {
            return;
        }
        activeNowStripBinder.bind(
                boundInboxUser,
                rows,
                () -> openProfileTab(),
                row -> openConversation(row.getId()),
                fontScale,
                contactDirectory);
    }

    private void syncOverlayViewport() {
        if (binding == null) {
            return;
        }
        int viewportHeight = binding.inboxListViewport.getHeight();
        int appBarHeight = binding.appBar.getHeight();
        int visibleHeader = Math.max(0, appBarHeight + lastAppBarVerticalOffset);
        int fabClearance = binding.createGroupFab.getVisibility() == View.VISIBLE
                ? getResources().getDimensionPixelSize(R.dimen.fab_clearance)
                : 0;
        int bottomPad = InboxOverlayViewportRules.computeOverlayPaddingBottom(
                viewportHeight, visibleHeader, fabClearance, dpToPx(96));
        applyOverlayBottomPadding(binding.emptyState, bottomPad);
        applyOverlayBottomPadding(binding.loadingState, bottomPad);
        applyOverlayBottomPadding(binding.errorState, bottomPad);
        binding.emptyState.setCompact(InboxOverlayViewportRules.shouldUseCompactEmptyState(
                viewportHeight, visibleHeader, fabClearance, dpToPx(240)));
    }

    private void scheduleOverlayViewportSync() {
        if (binding == null || overlayViewportSyncPosted) {
            return;
        }
        overlayViewportSyncPosted = true;
        binding.inboxListViewport.post(overlayViewportSyncRunnable);
    }

    private void nudgeCollapsedHeaderForEmptyState() {
        if (binding == null || !emptyStateVisible) {
            return;
        }
        int viewportHeight = binding.inboxListViewport.getHeight();
        int visibleHeader = Math.max(0, binding.appBar.getHeight() + lastAppBarVerticalOffset);
        int delta = InboxOverlayViewportRules.requiredHeaderCollapseDelta(
                viewportHeight, visibleHeader, dpToPx(240));
        if (delta <= 0) {
            return;
        }
        int totalScrollRange = binding.appBar.getTotalScrollRange();
        if (totalScrollRange <= 0) {
            return;
        }
        if (delta >= totalScrollRange + lastAppBarVerticalOffset) {
            binding.appBar.setExpanded(false, false);
            return;
        }
        ViewGroup.LayoutParams rawParams = binding.appBar.getLayoutParams();
        if (rawParams instanceof CoordinatorLayout.LayoutParams params
                && params.getBehavior() instanceof AppBarLayout.Behavior behavior) {
            int[] consumed = new int[2];
            behavior.onNestedPreScroll(
                    binding.getRoot(),
                    binding.appBar,
                    binding.inboxListViewport,
                    0,
                    delta,
                    consumed,
                    ViewCompat.TYPE_NON_TOUCH);
            syncOverlayViewport();
        }
    }

    private static void applyOverlayBottomPadding(@NonNull View view, int bottomPad) {
        if (view.getPaddingBottom() != bottomPad) {
            view.setPaddingRelative(
                    view.getPaddingStart(),
                    view.getPaddingTop(),
                    view.getPaddingEnd(),
                    bottomPad);
        }
    }

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private void attachSwipeGestureHelper() {
        Paint backgroundPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        TextPaint labelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        labelPaint.setTextSize(getResources().getDimension(R.dimen.inbox_swipe_text_size));
        RectF swipeRect = new RectF();
        InboxBadgeRules.SwipeAction[] swipeActions = InboxBadgeRules.SwipeAction.values();
        int[] swipeBgColors = new int[swipeActions.length];
        int[] swipeTintColors = new int[swipeActions.length];
        String[] swipeLabels = new String[swipeActions.length];
        boolean[] swipeCached = new boolean[swipeActions.length];
        float swipeMargin = getResources().getDimension(R.dimen.space_md);
        ItemTouchHelper.SimpleCallback callback = new ItemTouchHelper.SimpleCallback(
                0, ItemTouchHelper.START | ItemTouchHelper.END) {
            @Override
            public boolean onMove(
                    @NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder viewHolder,
                    @NonNull RecyclerView.ViewHolder target) {
                return false;
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder viewHolder, int direction) {
                if (adapter == null || binding == null) {
                    return;
                }
                int position = viewHolder.getBindingAdapterPosition();
                if (position == RecyclerView.NO_POSITION || position >= adapter.getItemCount()) {
                    return;
                }
                ConversationSummary conversation = adapter.getCurrentList().get(position);
                adapter.notifyItemChanged(position);
                if (direction == ItemTouchHelper.END) {
                    InboxBadgeRules.SwipeAction action =
                            InboxBadgeRules.resolveStartSwipeAction(conversation);
                    if (action == InboxBadgeRules.SwipeAction.PIN
                            || action == InboxBadgeRules.SwipeAction.UNPIN) {
                        viewModel.togglePin(conversation);
                    }
                } else if (direction == ItemTouchHelper.START) {
                    InboxBadgeRules.SwipeAction action =
                            InboxBadgeRules.resolveEndSwipeAction(conversation);
                    boolean archive = action == InboxBadgeRules.SwipeAction.ARCHIVE;
                    viewModel.setConversationArchived(conversation.getId(), archive);
                }
            }

            @Override
            public void onChildDraw(
                    @NonNull Canvas c,
                    @NonNull RecyclerView recyclerView,
                    @NonNull RecyclerView.ViewHolder viewHolder,
                    float dX,
                    float dY,
                    int actionState,
                    boolean isCurrentlyActive) {
                View itemView = viewHolder.itemView;
                int position = viewHolder.getBindingAdapterPosition();
                if (binding != null && adapter != null
                        && position != RecyclerView.NO_POSITION && position < adapter.getItemCount()
                        && actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX != 0f) {
                    boolean swipeRight = dX > 0f;
                    InboxBadgeRules.SwipeAction action = InboxBadgeRules.resolvePhysicalSwipeAction(
                            adapter.getCurrentList().get(position), dX,
                            recyclerView.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
                    boolean pinAction = action == InboxBadgeRules.SwipeAction.PIN
                            || action == InboxBadgeRules.SwipeAction.UNPIN;
                    int actionSlot = action.ordinal();
                    if (!swipeCached[actionSlot]) {
                        swipeBgColors[actionSlot] = resolveThemeColor(
                                requireContext(),
                                pinAction
                                        ? com.google.android.material.R.attr.colorPrimaryContainer
                                        : com.google.android.material.R.attr.colorSecondaryContainer);
                        swipeTintColors[actionSlot] = resolveThemeColor(
                                requireContext(),
                                pinAction
                                        ? com.google.android.material.R.attr.colorOnPrimaryContainer
                                        : com.google.android.material.R.attr.colorOnSecondaryContainer);
                        swipeLabels[actionSlot] = getString(switch (action) {
                            case PIN -> R.string.action_pin_conversation;
                            case UNPIN -> R.string.action_unpin_conversation;
                            case UNARCHIVE -> R.string.conversation_unarchive;
                            default -> R.string.conversation_archive;
                        });
                        swipeCached[actionSlot] = true;
                    }
                    int iconTint = swipeTintColors[actionSlot];
                    backgroundPaint.setColor(swipeBgColors[actionSlot]);
                    if (swipeRight) {
                        swipeRect.set(itemView.getLeft(), itemView.getTop(),
                                itemView.getLeft() + dX, itemView.getBottom());
                    } else {
                        swipeRect.set(itemView.getRight() + dX, itemView.getTop(),
                                itemView.getRight(), itemView.getBottom());
                    }
                    c.drawRect(swipeRect, backgroundPaint);

                    float margin = swipeMargin;
                    float available = Math.abs(dX) - 2 * margin;
                    if (available > 0f) {
                        labelPaint.setColor(iconTint);
                        CharSequence text = TextUtils.ellipsize(
                                swipeLabels[actionSlot], labelPaint, available, TextUtils.TruncateAt.END);
                        float width = labelPaint.measureText(text, 0, text.length());
                        float x = swipeRight ? itemView.getLeft() + margin
                                : itemView.getRight() - margin - width;
                        float y = itemView.getTop() + (itemView.getHeight()
                                - labelPaint.ascent() - labelPaint.descent()) / 2f;
                        int save = c.save();
                        c.clipRect(swipeRect);
                        c.drawText(text, 0, text.length(), x, y, labelPaint);
                        c.restoreToCount(save);
                    }
                }
                super.onChildDraw(
                        c,
                        recyclerView,
                        viewHolder,
                        dX,
                        dY,
                        actionState,
                        isCurrentlyActive);
            }
        };
        new ItemTouchHelper(callback).attachToRecyclerView(binding.conversationList);
    }

    private void syncFilterChip(@NonNull InboxFilter filter) {
        if (binding == null) {
            return;
        }
        int chipId = chipForFilter(filter);
        if (binding.inboxFilterChips.getCheckedChipId() != chipId) {
            binding.inboxFilterChips.check(chipId);
        }
    }

    private static int chipForFilter(@NonNull InboxFilter filter) {
        if (filter == InboxFilter.UNREAD) {
            return R.id.filterUnreadChip;
        }
        if (filter == InboxFilter.GROUPS) {
            return R.id.filterGroupsChip;
        }
        if (filter == InboxFilter.ARCHIVED) {
            return R.id.filterArchivedChip;
        }
        return R.id.filterAllChip;
    }

    @NonNull
    private static InboxFilter filterForChip(int chipId) {
        if (chipId == R.id.filterUnreadChip) {
            return InboxFilter.UNREAD;
        }
        if (chipId == R.id.filterGroupsChip) {
            return InboxFilter.GROUPS;
        }
        if (chipId == R.id.filterArchivedChip) {
            return InboxFilter.ARCHIVED;
        }
        return InboxFilter.ALL;
    }

    private static int emptyMessageFor(@NonNull InboxFilter filter) {
        if (filter == InboxFilter.UNREAD) {
            return R.string.inbox_empty_unread;
        }
        if (filter == InboxFilter.GROUPS) {
            return R.string.inbox_empty_groups;
        }
        if (filter == InboxFilter.ARCHIVED) {
            return R.string.inbox_empty_archived;
        }
        return R.string.inbox_empty;
    }

    private static int resolveThemeColor(@NonNull Context context, int attr) {
        TypedValue value = new TypedValue();
        if (!context.getTheme().resolveAttribute(attr, value, true)) {
            return 0;
        }
        if (value.resourceId != 0) {
            return ContextCompat.getColor(context, value.resourceId);
        }
        return value.data;
    }

    @Override
    public void onPause() {
        autoRefreshHandler.removeCallbacks(periodicRefresh);
        if (streakViewModel != null) {
            streakViewModel.onScreenHidden();
        }
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        autoRefreshHandler.removeCallbacks(periodicRefresh);
        dismissNotificationsOffNotice();
        blockProbe.set(null);
        blockChanges.clear();
        dialogTracker.dismissAll();
        if (headerFocusRootView != null && headerFocusListener != null) {
            android.view.ViewTreeObserver vto = headerFocusRootView.getViewTreeObserver();
            if (vto.isAlive()) {
                vto.removeOnGlobalFocusChangeListener(headerFocusListener);
            }
        }
        headerFocusListener = null;
        headerFocusRootView = null;
        if (binding != null) {
            if (appBarOffsetListener != null) {
                binding.appBar.removeOnOffsetChangedListener(appBarOffsetListener);
            }
            if (overlayViewportLayoutListener != null) {
                binding.appBar.removeOnLayoutChangeListener(overlayViewportLayoutListener);
                binding.inboxListViewport.removeOnLayoutChangeListener(overlayViewportLayoutListener);
            }
            binding.inboxListViewport.removeCallbacks(overlayViewportSyncRunnable);
            binding.swipeRefresh.removeCallbacks(clearUnstartedPullRefresh);
            binding.swipeRefresh.setRefreshing(false);
            if (paginationScrollListener != null) {
                binding.conversationList.removeOnScrollListener(paginationScrollListener);
            }
            binding.conversationList.setAdapter(null);
        }
        pullRefreshing = false;
        pullRefreshSawLoading = false;
        appBarOffsetListener = null;
        overlayViewportLayoutListener = null;
        lastAppBarVerticalOffset = 0;
        lastAppBarHeight = 0;
        overlayViewportSyncPosted = false;
        pendingEmptyHeaderNudge = false;
        emptyStateVisible = false;
        lastEmptyStateScopeKey = null;
        paginationScrollListener = null;
        layoutManager = null;
        adapter = null;
        activeNowStripBinder = null;
        notesRail = null;
        boundUserId = null;
        boundInboxUser = null;
        identityLoadAttemptKey = null;
        lastState = null;
        lastLabelState = null;
        renderedLabels = List.of();
        labelFiltersInitialized = false;
        lastPaginationErrorMessageId = 0;
        groupCallSubscription.set(null);
        super.onDestroyView();
        binding = null;
    }
}
