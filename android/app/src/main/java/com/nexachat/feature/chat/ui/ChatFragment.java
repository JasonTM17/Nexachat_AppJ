package com.nexachat.feature.chat.ui;


import com.nexachat.feature.chat.viewmodel.ChatActionEvent;
import com.nexachat.feature.chat.model.ChatArchiveExit;
import com.nexachat.feature.chat.service.ChatAttachmentActions;
import com.nexachat.feature.chat.model.ChatBubbleColors;
import com.nexachat.feature.chat.model.ChatBubbleRules;
import com.nexachat.feature.chat.service.ChatCallRouter;
import com.nexachat.feature.chat.model.ChatComposer;
import com.nexachat.feature.chat.model.ChatEditSession;
import com.nexachat.feature.chat.model.ChatEmptyPolicy;
import com.nexachat.feature.chat.model.ChatErrorText;
import com.nexachat.feature.chat.model.ChatFeedback;
import com.nexachat.feature.chat.model.ChatInteractionsViews;
import com.nexachat.feature.chat.service.ChatLocationController;
import com.nexachat.feature.chat.model.ChatMenuPolicy;
import com.nexachat.feature.chat.model.ChatSearchState;
import com.nexachat.feature.chat.model.ChatSubtitle;
import com.nexachat.feature.chat.model.ChatTimeline;
import com.nexachat.feature.chat.model.ChatToolbarPolicy;
import com.nexachat.feature.chat.model.ChatTranslationDialogs;
import com.nexachat.feature.chat.viewmodel.ChatViewModel;
import com.nexachat.feature.chat.service.ChatVoiceController;
import com.nexachat.feature.chat.model.DisappearingDurations;
import com.nexachat.feature.chat.model.ReplySwipeCallback;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.chat.model.SharedContentUi;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.navigation.NavController;
import androidx.navigation.fragment.NavHostFragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import com.nexachat.BuildConfig;
import com.nexachat.R;
import com.nexachat.call.model.CallMediaType;
import com.nexachat.core.common.RealtimePollingCadence;
import com.nexachat.core.common.ViewDialogTracker;
import java.util.Objects;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.storage.RecallWindowConfig;
import com.nexachat.core.ui.theme.AppPalette;
import com.nexachat.core.ui.policy.MessageUiRules;
import com.nexachat.core.ui.policy.RecallWindowRules;
import com.nexachat.core.ui.support.SnackbarDurations;
import com.nexachat.core.ui.components.SwitchRowAccessibility;
import com.nexachat.data.model.ChatColor;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.repository.ContactsRepository;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.support.ContactDirectory;
import com.nexachat.data.support.GroupMember;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.feature.contacts.viewmodel.ContactDirectoryViewModel;
import com.nexachat.feature.ask.ui.AskBottomSheetFragment;
import com.nexachat.feature.chat.adapter.MessageListAdapter;
import com.nexachat.feature.chat.live.model.LiveLocationSender;
import com.nexachat.feature.chat.live.service.LiveLocationTracker;
import com.nexachat.feature.chat.ui.MessageActionListener;
import com.nexachat.feature.feed.model.ShortVideoLinks;
import com.nexachat.feature.group.repository.GroupInfoRepository;
import com.nexachat.feature.group.viewmodel.GroupPhotoViewModel;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import com.nexachat.feature.groupcall.ui.GroupCallActivity;
import com.nexachat.feature.groupcall.model.GroupCallDiscoveryPolicy;
import com.nexachat.feature.groupcall.model.GroupCallRealtimeCadence;
import com.nexachat.feature.inbox.adapter.ConversationPreferenceMenu;
import com.nexachat.feature.inbox.viewmodel.InboxUiState;
import com.nexachat.feature.inbox.viewmodel.InboxViewModel;
import com.nexachat.feature.label.ui.LabelDialogFragment;
import com.nexachat.feature.profile.viewmodel.AppSettingsViewModel;
import com.nexachat.feature.safety.ui.ReportSheetFragment;
import com.nexachat.feature.scheduled.viewmodel.ScheduledMessageUiState;
import com.nexachat.feature.scheduled.viewmodel.ScheduledMessagesViewModel;
import com.nexachat.feature.streak.ui.StreakMilestoneSheet;
import com.nexachat.feature.streak.ui.StreakReminderSheet;
import com.nexachat.feature.streak.viewmodel.StreakViewModel;
import com.nexachat.notification.policy.ForegroundConversationTracker;
import com.nexachat.summary.viewmodel.SummaryUiState;
import com.nexachat.summary.viewmodel.SummaryViewModel;
import com.nexachat.summary.model.UnreadBannerRule;
import dagger.hilt.android.AndroidEntryPoint;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.Disposable;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;

/** View-based direct/group chat. The ViewModel remains the owner of message state and actions. */
@AndroidEntryPoint
public final class ChatFragment extends androidx.fragment.app.Fragment
        implements MessageActionListener,
        MessageActionSheetFragment.Host,
        MessageActionSheetFragment.Actions,
        ForwardPickerSheet.Host,
        AttachmentPickerSheet.Host,
        ChatOverflowSheet.Host,
        SharedContentSheet.Host,
        com.nexachat.feature.chat.map.ui.LocationPickerDialog.Host,
        ReportSheetFragment.Host {
    @Inject public ForegroundConversationTracker foregroundConversationTracker;
    @Inject public LiveLocationSender liveLocationSender;
    @Inject public LiveLocationTracker liveLocationTracker;
    @Inject public GroupInfoRepository groupInfoRepository;
    @Inject com.nexachat.feature.groupcall.model.GroupCallEvents groupCallEvents;
    @Nullable private Disposable groupCallStoreSub;
    @Inject public ContactsRepository contactsRepository;
    @Inject public ConversationRepository conversationRepository;
    @Inject public SettingsRepository settingsRepository;
    @Inject com.nexachat.core.crypto.E2eeSession e2eeSession;
    @Nullable private Disposable e2eePolicySub;
    @Inject public com.nexachat.feature.chat.link.LinkPreviewRepository linkPreviewRepository;
    private static final String ARG_CONVERSATION_ID = "conversationId";
    /** Optional identity seeds (from the tapped inbox row) for the first toolbar frame. */
    public static final String ARG_SEED_TITLE = "seedTitle";
    public static final String ARG_SEED_AVATAR = "seedAvatar";
    public static final String ARG_SEED_GROUP = "seedGroup";
    private static final String ARG_BUBBLE_MODE = "bubbleMode";
    private static final String ARG_ASK_OPENER_ID = "askOpenerId";
    private static final String SAVED_CITATION_ID = "pendingCitationId";
    private static final String SAVED_CITATION_SEQ = "pendingCitationSeq";
    private static final long STREAK_REFRESH_DELAY_MS = 1500L;
    private static final String ARG_ARCHIVE_JUMP_MESSAGE_ID = "archiveJumpMessageId";
    private static final String SAVED_SEARCH_OPEN = "chat_search_open";
    private static final String SAVED_SEARCH_QUERY = "chat_search_query";
    private static final int BOT_SLASH_MAX_ROWS = 3;
    private final ViewDialogTracker dialogTracker = new ViewDialogTracker();
    @Nullable private ChatViewModel.UiState lastRenderedState;
    private FragmentChatBinding binding;
    private ChatViewModel viewModel;
    private InboxViewModel inboxViewModel;
    private ContactDirectoryViewModel contactDirectoryViewModel;
    @NonNull private ContactDirectory contactDirectory = ContactDirectory.empty();
    private SummaryViewModel summaryViewModel;
    private StreakViewModel streakViewModel;
    private GroupPhotoViewModel groupPhotos;
    private boolean streakRequested;
    @Nullable private String lastActivitySignature;
    @Nullable private Runnable streakRefresh;
    private final Handler avatarRefreshHandler = new Handler(Looper.getMainLooper());
    private final Handler groupCallHandler = new Handler(Looper.getMainLooper());
    private final GroupCallRealtimeCadence groupCallRealtimeCadence =
            new GroupCallRealtimeCadence();
    private final RealtimePollingCadence inboxPollingCadence = new RealtimePollingCadence();
    private boolean realtimeConnected;
    private boolean groupCallPolling;
    private boolean groupCallPollInFlight;
    @Nullable private GroupCallActiveDto groupCallStatus;
    @Nullable private String groupCallBannerText;
    @Nullable private Disposable groupCallRequest;
    private final Runnable groupCallPoll = new Runnable() {
        @Override public void run() {
            if (!groupCallPolling || binding == null || !isResumed() || state == null
                    || !state.isGroup() || conversationId.isBlank()) {
                stopGroupCallPolling();
                return;
            }
            if (groupCallPollInFlight) return;
            groupCallPollInFlight = true;
            if (groupCallRequest != null) groupCallRequest.dispose();
            groupCallRequest = groupInfoRepository.activeCall(conversationId)
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(status -> {
                        groupCallPollInFlight = false;
                        if (!groupCallPolling || binding == null) return;
                        applyGroupCallStatus(status);
                        groupCallHandler.postDelayed(groupCallPoll,
                                groupCallRealtimeCadence.currentIntervalMs());
                    }, error -> {
                        groupCallPollInFlight = false;
                        if (groupCallPolling && binding != null) {
                            groupCallHandler.postDelayed(groupCallPoll,
                                    groupCallRealtimeCadence.currentIntervalMs());
                        }
                    });
        }
    };
    private final Runnable periodicInboxRefresh = new Runnable() {
        @Override
        public void run() {
            if (inboxViewModel == null || binding == null || !isResumed()) {
                return;
            }
            RealtimePollingCadence.TickStep tick = inboxPollingCadence.onTimerTick(
                    android.os.SystemClock.elapsedRealtime(),
                    InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS,
                    RealtimePollingCadence.RECONCILE_INTERVAL_MS);
            if (tick.refreshNow()) {
                inboxViewModel.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
            }
            if (binding != null && isResumed()) {
                avatarRefreshHandler.postDelayed(this, tick.nextDelayMs());
            }
        }
    };
    private AppSettingsViewModel settingsViewModel;
    private ScheduledMessagesViewModel scheduledViewModel;
    private long lastScheduledSequence;
    private MessageListAdapter adapter;
    private ChatViewModel.UiState state = new ChatViewModel.UiState();
    private boolean serverStarting;
    private ChatSearchState searchState = new ChatSearchState();
    private RecallWindowConfig recallWindowConfig = RecallWindowConfig.DEFAULT;
    private Set<String> starredIds = Set.of();
    private boolean peerBlocked;
    @Nullable private String lastProbedBlockPeerId;
    @Nullable private String lastHeaderAvatarKey;
    private String conversationId = "";
    private boolean bubbleMode;
    @Nullable private String seedTitle;
    @Nullable private String seedAvatar;
    private boolean seedGroup;
    private static final String SAVED_UNREAD_DISMISSED_SEQ = "unreadBannerDismissedForSeq";
    @Nullable private Long dismissedUnreadForSeq;
    private com.nexachat.feature.bot.viewmodel.BotsViewModel botsViewModel;
    private com.nexachat.feature.bot.adapter.SlashCommandAdapter slashAdapter;
    private android.view.ViewTreeObserver.OnPreDrawListener botCaretListener;
    private int lastBotCaret = -1;
    private int lastBotVisibleHeight = -1;
    private boolean lastBotEligible;
    private long lastOwnerMetadataRevision = -1L;
    private List<GroupMember> groupMembers = List.of();
    @Nullable private String currentUserId;
    private boolean groupMembersRequested;
    private int pinIndex;
    @Nullable private OnBackPressedCallback searchBackCallback;
    private boolean searchOpen;
    private boolean restoringSearchInput;
    private ChatFeedback feedback;
    private ChatComposer composer;
    private ChatTimeline timeline;
    private ChatVoiceController voice;
    private ChatLocationController location;
    private ChatAttachmentActions attachments;
    private final ActivityResultLauncher<PickVisualMediaRequest> visualPicker =
            registerForActivityResult(
                    new ActivityResultContracts.PickMultipleVisualMedia(10),
                    uris -> {
                        if (uris != null && !uris.isEmpty() && viewModel != null) {
                            viewModel.sendAttachments(uris);
                        }
                    });
    private final ActivityResultLauncher<PickVisualMediaRequest> wallpaperPhotoPicker =
            registerForActivityResult(
                    new ActivityResultContracts.PickVisualMedia(),
                    uri -> {
                        if (uri != null && viewModel != null) {
                            viewModel.setCustomWallpaperUri(uri);
                        }
                    });
    private final ActivityResultLauncher<String[]> documentPicker =
            registerForActivityResult(
                    new ActivityResultContracts.OpenMultipleDocuments(),
                    uris -> {
                        if (uris != null && !uris.isEmpty() && viewModel != null) {
                            viewModel.sendAttachments(uris);
                        }
                    });
    private final ActivityResultLauncher<String[]> locationPermissionLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.RequestMultiplePermissions(),
                    grants -> {
                        if (location != null) location.onPermissionResult(grants);
                    });
    private final ActivityResultLauncher<Intent> contactPicker =
            registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> {
                        if (result.getResultCode() == Activity.RESULT_OK
                                && result.getData() != null
                                && result.getData().getData() != null) {
                            if (attachments != null) {
                                attachments.handleContactPicked(result.getData().getData());
                            }
                        }
                    });
    private final ActivityResultLauncher<String> recordAudioPermissionLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.RequestPermission(),
                    isGranted -> {
                        if (voice != null) voice.onPermissionResult(isGranted);
                    });

    private final ActivityResultLauncher<PickVisualMediaRequest> groupAvatarPicker =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (uri != null && viewModel != null) viewModel.updateGroupAvatar(uri);
            });

    public static ChatFragment newInstance(@NonNull String conversationId) {
        ChatFragment fragment = new ChatFragment();
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        fragment.setArguments(args);
        return fragment;
    }

    /** Embedded host mode used inside {@link com.nexachat.notification.ui.ChatBubbleActivity}. */
    public static ChatFragment newBubbleInstance(@NonNull String conversationId) {
        ChatFragment fragment = new ChatFragment();
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        args.putBoolean(ARG_BUBBLE_MODE, true);
        fragment.setArguments(args);
        return fragment;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = FragmentChatBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        conversationId = getArguments() == null ? "" : getArguments().getString(ARG_CONVERSATION_ID, "");
        Bundle startArgs = getArguments();
        if (startArgs != null) {
            seedTitle = nonBlank(startArgs.getString(ARG_SEED_TITLE));
            seedAvatar = nonBlank(startArgs.getString(ARG_SEED_AVATAR));
            seedGroup = startArgs.getBoolean(ARG_SEED_GROUP, false);
        }
        getParentFragmentManager().setFragmentResultListener(
                "groupPin:" + conversationId, getViewLifecycleOwner(), (key, result) -> {
                    String id = result.getString("messageId");
                    if (id != null && !id.isBlank()) viewModel.jumpToMessage(id);
                });
        getParentFragmentManager().setFragmentResultListener(
                "groupSearch:" + conversationId, getViewLifecycleOwner(),
                (key, result) -> setSearchOpen(true));
        bubbleMode = getArguments() != null && getArguments().getBoolean(ARG_BUBBLE_MODE, false);
        viewModel = new ViewModelProvider(this).get(ChatViewModel.class);
        // Fragment scope, not the activity store: a retained instance would keep the
        // previous account's user id and inbox rows across an account switch.
        inboxViewModel = new ViewModelProvider(this).get(InboxViewModel.class);
        contactDirectoryViewModel =
                new ViewModelProvider(this).get(ContactDirectoryViewModel.class);
        contactDirectoryViewModel.getDirectory().observe(getViewLifecycleOwner(), directory -> {
            contactDirectory = directory == null ? ContactDirectory.empty() : directory;
            if (adapter != null) {
                adapter.setContactDirectory(contactDirectory);
            }
            if (lastRenderedState != null && binding != null) {
                render();
            }
        });
        summaryViewModel = new ViewModelProvider(this).get(SummaryViewModel.class);
        // Activity scope: shares the Profile screen's settings instance so a new
        // swatch propagates here the moment the user returns.
        settingsViewModel = new ViewModelProvider(requireActivity()).get(AppSettingsViewModel.class);
        // Fragment scope: the schedule sheet and the scheduled list sheet are
        // child fragments and share this store through requireParentFragment().
        scheduledViewModel = new ViewModelProvider(this).get(ScheduledMessagesViewModel.class);
        binding.loadingState.setLabel(getString(R.string.chat_loading_messages));
        // Chat history fills with shimmer rows in the message area; in-chat search
        // switches the shared view back to its spinner + search label (ChatSearchBinder).
        binding.loadingState.setSkeletonEnabled(true);
        feedback = new ChatFeedback(this, binding);
        attachments = new ChatAttachmentActions(this, binding, viewModel, feedback,
                contactsRepository, contactPicker, conversationId, bubbleMode, this::openInFullApp);
        location = new ChatLocationController(this, binding, viewModel, feedback, dialogTracker,
                locationPermissionLauncher, liveLocationSender, liveLocationTracker, conversationId, () -> state);
        location.observeLiveLocationBanner();
        composer = new ChatComposer(this, binding, viewModel, inboxViewModel, feedback,
                () -> state, () -> groupMembers, this::windowWidthDp, this::themeColor);
        voice = new ChatVoiceController(this, binding, viewModel, feedback, dialogTracker,
                recordAudioPermissionLauncher, () -> state.isE2eeEnabled(), composer::restoreShortcuts);
        configureList();
        configureToolbar();
        // UX-05: paint the known conversation identity before the first state render so a
        // slow load never flashes a generic "Chat" title with a "C" initials avatar.
        applySeedIdentity();
        configureComposer();
        configureBots();
        viewModel.getClipLinkToCopy().observe(getViewLifecycleOwner(), link -> {
            if (link == null) return;
            viewModel.onClipCopyPromptShown();
            feedback.anchoredSnackbar(binding.getRoot(), R.string.short_video_keep_draft, Snackbar.LENGTH_LONG)
                    .setAction(R.string.short_video_copy_link, ignored -> {
                        ClipboardManager clipboard = requireContext().getSystemService(ClipboardManager.class);
                        if (clipboard != null) clipboard.setPrimaryClip(
                                ClipData.newPlainText(getString(R.string.short_video_title), link));
                    })
                    .show();
        });
        scheduledViewModel.getUiState().observe(
                getViewLifecycleOwner(), this::renderScheduledResult);
        observeViewModel();
        observeStreak();
        new ChatTranslationDialogs(requireContext(), viewModel, dialogTracker,
                () -> feedback.showComposerSnackbar(R.string.translation_error_generic))
                .restoreOpenGlossaryEditor();
        if (getChildFragmentManager().findFragmentByTag("summary_sheet")
                instanceof com.nexachat.feature.summary.ui.SummaryBottomSheetFragment existingSheet) {
            attachSummaryListener(existingSheet);
        }
        if (getChildFragmentManager().findFragmentByTag("ask_sheet")
                instanceof AskBottomSheetFragment existingAskSheet) {
            attachAskListener(existingAskSheet);
        }
        // The fragment-scoped inbox ViewModel only supplies Room-backed rows (identity, forward
        // targets, unread divider). While STOMP is open the inbox is push-driven, so neither a
        // first open nor a recreated view fires conversations?limit=30; the 30 s fallback below
        // keeps polling when the socket is closed/reconnecting.
        if (!viewModel.isRealtimeOpen()) {
            inboxViewModel.refreshOnViewAttachment();
        }
        InboxUiState initialInbox = inboxViewModel.getUiState().getValue();
        if (initialInbox != null) {
            timeline.captureUnreadDividerBaseline(initialInbox, conversationId);
        }
        if (savedInstanceState != null && savedInstanceState.containsKey(SAVED_UNREAD_DISMISSED_SEQ)) {
            dismissedUnreadForSeq = savedInstanceState.getLong(SAVED_UNREAD_DISMISSED_SEQ);
        }
        String archiveJumpMessageId = getArguments() == null
                ? null
                : getArguments().getString(ARG_ARCHIVE_JUMP_MESSAGE_ID);
        if (archiveJumpMessageId != null && !archiveJumpMessageId.isBlank()) {
            getArguments().remove(ARG_ARCHIVE_JUMP_MESSAGE_ID);
            viewModel.jumpToMessage(archiveJumpMessageId);
        } else if (savedInstanceState != null) {
            String citationId = savedInstanceState.getString(SAVED_CITATION_ID);
            if (citationId != null) {
                Long citationSeq = savedInstanceState.containsKey(SAVED_CITATION_SEQ)
                        ? savedInstanceState.getLong(SAVED_CITATION_SEQ)
                        : null;
                viewModel.jumpToCitation(citationId, citationSeq);
            }
        }
        // One-shot navigation from the selected chat in unified search.
        String initialSearch = getArguments() == null ? "" : getArguments().getString("initialSearchQuery", "");
        if (getArguments() != null) getArguments().remove("initialSearchQuery");
        boolean restoreSearch = savedInstanceState != null && savedInstanceState.getBoolean(SAVED_SEARCH_OPEN, false);
        if (restoreSearch || (!conversationId.isBlank() && !initialSearch.isBlank())) {
            String restoredQuery = restoreSearch
                    ? savedInstanceState.getString(SAVED_SEARCH_QUERY, "") : initialSearch;
            searchOpen = true;
            if (searchBackCallback != null) {
                searchBackCallback.setEnabled(true);
            }
            binding.chatSearchBar.setVisibility(View.VISIBLE);
            RecyclerView.LayoutManager lm = binding.messageList.getLayoutManager();
            if (lm instanceof LinearLayoutManager) {
                ((LinearLayoutManager) lm).setStackFromEnd(false);
            }
            restoringSearchInput = true;
            binding.chatSearchInput.setText(restoredQuery);
            restoringSearchInput = false;
            ChatSearchState currentSearch = viewModel.getSearchState().getValue();
            if (currentSearch != null) {
                searchState = currentSearch;
            }
            if (!restoredQuery.isBlank()
                    && (currentSearch == null || !restoredQuery.equals(currentSearch.getQuery()))) {
                viewModel.search(restoredQuery);
            }
            renderSearchResults();
        }
    }

    @Override public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean(SAVED_SEARCH_OPEN, searchOpen);
        if (searchOpen && binding != null && binding.chatSearchInput.getText() != null) {
            outState.putString(SAVED_SEARCH_QUERY, binding.chatSearchInput.getText().toString());
        } else if (searchOpen && !searchState.getQuery().isEmpty()) {
            outState.putString(SAVED_SEARCH_QUERY, searchState.getQuery());
        }
        ChatViewModel.CitationJumpResult pendingCitationFocus =
                timeline == null ? null : timeline.pendingCitation();
        if (pendingCitationFocus != null) {
            outState.putString(SAVED_CITATION_ID, pendingCitationFocus.messageId());
            Long seq = pendingCitationFocus.seq();
            if (seq != null) outState.putLong(SAVED_CITATION_SEQ, seq);
        }
        if (dismissedUnreadForSeq != null) {
            outState.putLong(SAVED_UNREAD_DISMISSED_SEQ, dismissedUnreadForSeq);
        }
    }

    private void configureList() {
        DateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());
        adapter = new MessageListAdapter(
                timeFormat, this::resolveOriginal, this, getViewLifecycleOwner(), this);
        adapter.setContactDirectory(contactDirectory);
        adapter.setLinkPreviewRepository(linkPreviewRepository);
        adapter.setWallpaperActive(ChatWallpaperBinder.isWallpaperRendered(
                viewModel.getWallpaperState().getValue()));
        timeline = new ChatTimeline(binding, adapter, viewModel, feedback,
                () -> state, this::currentConversation, () -> starredIds,
                this::resolveOriginal, () -> searchOpen, () -> setSearchOpen(false),
                () -> groupMembers, () -> currentUserId);
        adapter.setTranslationRetry(id -> {
            ChatMessage m = resolveOriginal(id);
            if (m != null) {
                viewModel.retryTranslation(m);
            }
            return true;
        });
        RecyclerView list = binding.messageList;
        LinearLayoutManager layout = new LinearLayoutManager(requireContext());
        layout.setStackFromEnd(true);
        list.setLayoutManager(layout);
        list.setAdapter(adapter);
        // The list surface is label-free by design: its rows are the focus
        // targets, so the RecyclerView's constructor-set focusability only adds
        // a dead unlabeled stop for TalkBack and a finding for the a11y sweep's
        // flat dump (#254). Same suppression the mention picker already uses.
        com.nexachat.core.ui.components.A11yContainerRules.suppressFocusTarget(list);
        new androidx.recyclerview.widget.ItemTouchHelper(new ReplySwipeCallback(
                adapter, () -> searchOpen || viewModel.isEditing(), viewModel::setReplyTarget)).attachToRecyclerView(list);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                if (binding == null || adapter == null) return;
                LinearLayoutManager manager = (LinearLayoutManager) recyclerView.getLayoutManager();
                if (manager != null && searchOpen && manager.findLastVisibleItemPosition() >= adapter.getItemCount() - 3 && searchState.getHasMore()) viewModel.loadMoreSearch();
                else if (manager != null && manager.findFirstVisibleItemPosition() <= 1 && state.getHasMore()) viewModel.loadOlder();
                binding.scrollDownFab.setVisibility(manager != null && manager.findLastVisibleItemPosition() < adapter.getItemCount() - 3 ? View.VISIBLE : View.GONE);
                timeline.updateUnreadDividerReached(manager);
            }
        });
        binding.scrollDownFab.setOnClickListener(v -> binding.messageList.smoothScrollToPosition(Math.max(0, adapter.getItemCount() - 1)));
    }

    private void configureToolbar() {
        boolean bubbleMode = getArguments() != null && getArguments().getBoolean(ARG_BUBBLE_MODE, false);
        if (bubbleMode) {
            binding.chatToolbar.setNavigationIcon(null);
            binding.chatToolbar.setContentInsetStartWithNavigation(0);
        } else {
            binding.chatToolbar.setNavigationOnClickListener(
                    v -> requireActivity().getOnBackPressedDispatcher().onBackPressed());
        }
        // The actions rail is a label-free scroll container: its call/video/
        // actions buttons are the focus targets, so the HorizontalScrollView's
        // constructor-set focusability only surfaces an unlabeled node to the
        // a11y sweep's flat dump (#254).
        com.nexachat.core.ui.components.A11yContainerRules.suppressFocusTarget(
                binding.chatToolbarActions);
        binding.callButton.setOnClickListener(v -> startCall(CallMediaType.AUDIO));
        binding.videoCallButton.setOnClickListener(v -> startCall(CallMediaType.VIDEO));
        binding.groupCallJoinAudio.setOnClickListener(v -> startGroupCall(false));
        binding.groupCallJoinVideo.setOnClickListener(v -> startGroupCall(true));
        binding.askButton.setTooltipText(getString(R.string.chat_ask_ai));
        binding.askButton.setOnClickListener(v -> showAsk(v.getId()));
        binding.disappearingChip.setOnClickListener(v -> {
            if (state != null && (!state.isGroup() || state.getCanPin())) {
                showDisappearingPicker();
            }
        });
        binding.moreButton.setOnClickListener(v -> showMoreOptions());
        binding.unblockPeerButton.setOnClickListener(v -> viewModel.unblockPeer());
        binding.closeChatSearch.setOnClickListener(v -> setSearchOpen(false));
        binding.chatSearchInput.setOnEditorActionListener((text, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) return true;
            return false;
        });
        binding.chatSearchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { if (searchOpen && !restoringSearchInput) viewModel.search(s.toString()); }
            @Override public void afterTextChanged(Editable s) {}
        });
    }

    private void startCall(CallMediaType media) {
        ChatCallRouter.launch(requireContext(), conversationId, state, media);
    }

    private void startGroupCall(boolean video) {
        if (conversationId == null || conversationId.isBlank()) return;
        GroupCallActivity.start(requireContext(), conversationId, video);
    }

    /** Hides the banner on direct chats, re-applies the last status, and starts/stops polling. */
    private void renderGroupCallState() {
        if (binding == null) return;
        if (!state.isGroup()) groupCallStatus = null;
        applyGroupCallStatus(groupCallStatus);
        syncGroupCallPolling();
    }

    private void applyGroupCallStatus(@Nullable GroupCallActiveDto status) {
        if (binding == null) return;
        groupCallStatus = status;
        boolean show = GroupCallDiscoveryPolicy.shouldShowBanner(
                state != null && state.isGroup(), status);
        if (!show || status == null) {
            groupCallBannerText = null;
            if (binding.groupCallBanner.getVisibility() != View.GONE) {
                binding.groupCallBanner.setVisibility(View.GONE);
            }
            return;
        }
        int count = status.getParticipants();
        String text = getResources().getQuantityString(
                R.plurals.group_call_active_banner, count, count);
        if (GroupCallDiscoveryPolicy.shouldUpdateBannerText(groupCallBannerText, text)) {
            groupCallBannerText = text;
            binding.groupCallBannerText.setText(text);
        }
        if (binding.groupCallBanner.getVisibility() != View.VISIBLE) {
            binding.groupCallBanner.setVisibility(View.VISIBLE);
        }
    }

    private void syncGroupCallPolling() {
        if (binding == null) return;
        boolean active = GroupCallDiscoveryPolicy.shouldPoll(isResumed(),
                state != null && state.isGroup(), conversationId != null && !conversationId.isBlank());
        if (!active) {
            stopGroupCallPolling();
            return;
        }
        if (groupCallPolling) return;
        groupCallPolling = true;
        if (groupCallStoreSub == null || groupCallStoreSub.isDisposed()) {
            groupCallStoreSub = groupCallEvents.observe(conversationId)
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(status -> {
                        if (groupCallPolling && binding != null) {
                            applyGroupCallStatus(status);
                        }
                    }, ignored -> { });
        }
        groupCallRealtimeCadence.reset();
        // Prime the cadence from the ViewModel's current STOMP state without an extra request;
        // the immediate poll below already reconciles /active on resume.
        groupCallRealtimeCadence.onConnectionState(realtimeConnected);
        groupCallHandler.removeCallbacks(groupCallPoll);
        groupCallPoll.run();
    }

    /**
     * STOMP connected -> reconcile /active every 30 s and rely on GROUP_CALL_UPDATED for live
     * updates; disconnected/absent -> keep the 3 s fallback. Reconnect reconciles once
     * immediately; disconnect swaps a pending 30 s reconciliation for the 3 s fallback.
     */
    private void onGroupCallRealtimeChanged(boolean connected) {
        if (!groupCallPolling || binding == null) return;
        GroupCallRealtimeCadence.Step step = groupCallRealtimeCadence.onConnectionState(connected);
        if (!step.changed()) return;
        if (step.reconcileNow()) {
            groupCallHandler.removeCallbacks(groupCallPoll);
            if (!groupCallPollInFlight) {
                groupCallPoll.run();
            }
            return;
        }
        boolean active = GroupCallDiscoveryPolicy.shouldPoll(isResumed(),
                state != null && state.isGroup(), conversationId != null && !conversationId.isBlank());
        if (!groupCallPollInFlight && active) {
            groupCallHandler.removeCallbacks(groupCallPoll);
            groupCallHandler.postDelayed(groupCallPoll, step.intervalMs());
        }
    }

    private void stopGroupCallPolling() {
        groupCallPolling = false;
        groupCallPollInFlight = false;
        groupCallRealtimeCadence.reset();
        groupCallHandler.removeCallbacks(groupCallPoll);
        if (groupCallStoreSub != null) {
            groupCallStoreSub.dispose();
            groupCallStoreSub = null;
        }
        if (groupCallRequest != null) {
            groupCallRequest.dispose();
            groupCallRequest = null;
        }
    }

    /**
     * MaterialToolbar creates its title view internally and exposes no line-limit attribute, so the
     * title and subtitle are constrained here. Normal type keeps one ellipsized line each; at large
     * accessibility font scales both may wrap to two lines so a passive presence line
     * ("Offline"/"Ngoại tuyến") stays complete on 320-411dp phones instead of collapsing into an
     * ellipsis beside the toolbar actions.
     */
    private void applyChatTitleWrapping() {
        MaterialToolbar toolbar = binding.chatToolbar;
        CharSequence title = toolbar.getTitle();
        if (title == null) return;
        CharSequence subtitle = toolbar.getSubtitle();
        int maxLines = ChatToolbarPolicy.toolbarTextMaxLines(
                getResources().getConfiguration().fontScale);
        for (int i = 0; i < toolbar.getChildCount(); i++) {
            View child = toolbar.getChildAt(i);
            if (!(child instanceof TextView textView)) {
                continue;
            }
            CharSequence childText = textView.getText();
            boolean isTitle = TextUtils.equals(childText, title);
            boolean isSubtitle = !isTitle && !TextUtils.isEmpty(subtitle)
                    && TextUtils.equals(childText, subtitle);
            if (isTitle || isSubtitle) {
                if (textView.getMaxLines() != maxLines) {
                    textView.setSingleLine(false);
                    textView.setMaxLines(maxLines);
                }
                if (textView.getEllipsize() != TextUtils.TruncateAt.END) {
                    textView.setEllipsize(TextUtils.TruncateAt.END);
                }
            }
        }
    }

    private void configureComposer() {
        binding.composerBar.attachButton.setOnClickListener(v -> {
            // Location/contact share through the TEXT path, so the sheet stays
            // reachable in E2EE chats; the sheet hides the media rows there.
            if (!getChildFragmentManager().isStateSaved()
                    && getChildFragmentManager().findFragmentByTag(AttachmentPickerSheet.TAG) == null) {
                AttachmentPickerSheet.newInstance(!state.isE2eeEnabled())
                        .show(getChildFragmentManager(), AttachmentPickerSheet.TAG);
            }
        });
        binding.composerBar.cameraButton.setOnClickListener(v -> onPickCamera());
        getParentFragmentManager().setFragmentResultListener(
                "chat_camera_result",
                getViewLifecycleOwner(),
                (key, result) -> {
                    String uriStr = result.getString(
                            com.nexachat.feature.camera.ui.CameraCaptureFragment.EXTRA_MEDIA_URI);
                    if (uriStr != null && viewModel != null) {
                        viewModel.sendAttachments(List.of(Uri.parse(uriStr)));
                    }
                });
        composer.bind();
        voice.bind();
        searchBackCallback = new OnBackPressedCallback(searchOpen) {
            @Override
            public void handleOnBackPressed() {
                setSearchOpen(false);
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(
                getViewLifecycleOwner(), searchBackCallback);
        composer.configureStickerPanel();
    }

    @Override
    public void onPickSticker() {
        if (composer != null) composer.onPickSticker();
    }

    private void configureBots() {
        botsViewModel = new ViewModelProvider(this).get(com.nexachat.feature.bot.viewmodel.BotsViewModel.class);
        slashAdapter = new com.nexachat.feature.bot.adapter.SlashCommandAdapter(this::insertBotCommand);
        if (composer != null) {
            composer.setOnComposerChanged(this::refreshSlashPanel);
            composer.setSlashListFocusHandler(() -> binding != null
                    && binding.botSlashPanel.getVisibility() == View.VISIBLE
                    && binding.botSlashList.getVisibility() == View.VISIBLE
                    && slashAdapter != null && slashAdapter.focusFirst());
        }
        binding.botSlashList.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.botSlashList.setAdapter(slashAdapter);
        binding.botSlashList.setNestedScrollingEnabled(false);
        binding.botSlashList.setFocusable(false);
        binding.openBotsButton.setOnClickListener(v -> showBots());
        getChildFragmentManager().setFragmentResultListener(
                com.nexachat.feature.bot.ui.BotsBottomSheetFragment.RESULT, getViewLifecycleOwner(), (key, result) -> {
                    if (binding == null || botsViewModel == null) return;
                    com.nexachat.feature.bot.viewmodel.BotsViewModel.State latest = botsViewModel.getCurrentState();
                    if (!conversationId.equals(result.getString(com.nexachat.feature.bot.ui.BotsBottomSheetFragment.CONVERSATION))
                            || latest.getSessionEpoch() != result.getLong(com.nexachat.feature.bot.ui.BotsBottomSheetFragment.SESSION)
                            || !conversationId.equals(latest.getConversationId()) || !latest.isAvailable()
                            || latest.getConfirmed() == null) return;
                    com.nexachat.feature.bot.dto.BotDto bot = latest.getConfirmed().findBot(
                            result.getString(com.nexachat.feature.bot.ui.BotsBottomSheetFragment.USERNAME));
                    String command = result.getString(com.nexachat.feature.bot.ui.BotsBottomSheetFragment.COMMAND);
                    if (bot == null || !bot.isInstalled() || command == null) return;
                    for (com.nexachat.feature.bot.dto.BotDto.Command definition : bot.getCommands()) {
                        if (command.equalsIgnoreCase(definition.getCommand())) {
                            com.nexachat.feature.bot.model.SlashCommandRules.Candidate candidate =
                                    com.nexachat.feature.bot.model.SlashCommandRules.candidate(bot, definition);
                            if (candidate != null) insertBotCommand(candidate);
                            return;
                        }
                    }
                });
        botsViewModel.getUiState().observe(getViewLifecycleOwner(), ignored -> refreshSlashPanel());
        // Owner profile/commands saves invalidate the current conversation metadata at most once.
        com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel ownerBots =
                new ViewModelProvider(requireActivity())
                        .get(com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.class);
        lastOwnerMetadataRevision = ownerBots.getMetadataRevision();
        ownerBots.getUiState().observe(getViewLifecycleOwner(), ownerState -> {
            if (ownerState == null || botsViewModel == null) return;
            long revision = ownerState.getMetadataRevision();
            if (revision > lastOwnerMetadataRevision) {
                lastOwnerMetadataRevision = revision;
                botsViewModel.notifyOwnerMetadataChanged(ownerState.getMetadataChangedBotId());
            }
        });
        botsViewModel.initialize(conversationId);
        lastBotCaret = -1;
        lastBotVisibleHeight = -1;
        botCaretListener = () -> {
            if (binding != null) {
                int caret = binding.composerBar.messageInput.getSelectionStart();
                android.graphics.Rect visible = new android.graphics.Rect();
                binding.getRoot().getWindowVisibleDisplayFrame(visible);
                boolean eligible = slashEligibility().isEligible();
                boolean viewportChanged = visible.height() != lastBotVisibleHeight;
                boolean eligibilityChanged = eligible != lastBotEligible;
                lastBotVisibleHeight = visible.height();
                lastBotEligible = eligible;
                if (caret != lastBotCaret) {
                    lastBotCaret = caret;
                    if (composer != null) composer.refreshMentions();
                    else refreshSlashPanel();
                } else if (viewportChanged || eligibilityChanged) {
                    refreshSlashPanel();
                }
            }
            return true;
        };
        binding.composerBar.messageInput.getViewTreeObserver().addOnPreDrawListener(botCaretListener);
    }

    private void showBots() {
        if (botsViewModel == null || conversationId.isBlank() || !isAdded()
                || getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(com.nexachat.feature.bot.ui.BotsBottomSheetFragment.TAG) != null) return;
        com.nexachat.feature.bot.ui.BotsBottomSheetFragment.create(conversationId,
                botsViewModel.getCurrentState().getSessionEpoch())
                .show(getChildFragmentManager(), com.nexachat.feature.bot.ui.BotsBottomSheetFragment.TAG);
    }

    private com.nexachat.feature.bot.model.SlashCommandRules.Eligibility slashEligibility() {
        return new com.nexachat.feature.bot.model.SlashCommandRules.Eligibility(viewModel.isEditing(),
                viewModel.isVoiceRecordingActive()
                        || (binding != null
                            && binding.composerBar.recordingOverlay.getVisibility() == View.VISIBLE),
                state != null && !state.getPendingAttachments().isEmpty(), peerBlocked,
                state != null && state.isE2eeEnabled());
    }

    private void refreshSlashPanel() {
        if (binding == null || botsViewModel == null || slashAdapter == null) return;
        String text = binding.composerBar.messageInput.getText() == null ? ""
                : binding.composerBar.messageInput.getText().toString();
        int caret = binding.composerBar.messageInput.getSelectionStart();
        com.nexachat.feature.bot.viewmodel.BotsViewModel.State latest = botsViewModel.getCurrentState();
        com.nexachat.feature.bot.model.SlashCommandRules.Eligibility eligibility = slashEligibility();
        boolean query = com.nexachat.feature.bot.model.SlashCommandRules.isSlashQuery(text, caret, eligibility);
        if (!query || !conversationId.equals(latest.getConversationId())
                || (latest.getConfirmed() != null && !latest.isAvailable())) {
            binding.botSlashPanel.setVisibility(View.GONE);
            slashAdapter.submit(List.of());
            return;
        }
        List<com.nexachat.feature.bot.model.SlashCommandRules.Candidate> candidates =
                com.nexachat.feature.bot.model.SlashCommandRules.suggestions(text, caret, latest.getConfirmed(), eligibility);
        slashAdapter.submit(candidates);
        boolean empty = candidates.isEmpty();
        binding.botSlashPanel.setVisibility(View.VISIBLE);
        binding.botSlashList.setVisibility(empty ? View.GONE : View.VISIBLE);
        binding.botSlashEmpty.setVisibility(empty ? View.VISIBLE : View.GONE);
        binding.openBotsButton.setVisibility(empty ? View.VISIBLE : View.GONE);
        if (empty) {
            int message = latest.getError() != null
                    ? com.nexachat.feature.bot.ui.BotsBottomSheetFragment.errorMessage(latest.getError())
                    : latest.getConfirmed() == null ? R.string.bot_loading
                    : latest.getConfirmed().getBots().stream().noneMatch(com.nexachat.feature.bot.dto.BotDto::isInstalled)
                    ? R.string.bot_none_installed : R.string.bot_no_matches;
            binding.botSlashEmpty.setText(message);
        } else {
            int rowHeight = getResources().getDimensionPixelSize(R.dimen.list_item_min_height);
            // Default three rows (192dp max at 64dp rows), shrinking to the current viewport/IME.
            int desired = rowHeight * Math.min(BOT_SLASH_MAX_ROWS, candidates.size());
            android.graphics.Rect visible = new android.graphics.Rect();
            binding.getRoot().getWindowVisibleDisplayFrame(visible);
            int usable = Math.max(1, visible.height());
            int height = Math.min(desired, Math.max(1, usable / 3));
            ViewGroup.LayoutParams params = binding.botSlashList.getLayoutParams();
            if (params.height != height) { params.height = height; binding.botSlashList.setLayoutParams(params); }
        }
    }

    private void insertBotCommand(@Nullable com.nexachat.feature.bot.model.SlashCommandRules.Candidate candidate) {
        if (binding == null || candidate == null || botsViewModel == null || !slashEligibility().isEligible()) return;
        com.nexachat.feature.bot.viewmodel.BotsViewModel.State latest = botsViewModel.getCurrentState();
        if (!conversationId.equals(latest.getConversationId()) || !latest.isAvailable()) return;
        com.nexachat.feature.bot.viewmodel.BotsViewModel.CommandSelection selection = botsViewModel.selectCommand(
                conversationId, latest.getSessionEpoch(), candidate.getBotId(), candidate.getUsername(),
                candidate.getCommand());
        if (selection == null) return;
        String text = binding.composerBar.messageInput.getText() == null ? ""
                : binding.composerBar.messageInput.getText().toString();
        com.nexachat.feature.bot.model.SlashCommandRules.Insertion insertion =
                botsViewModel.insertSelected(text, selection, slashEligibility());
        if (insertion == null || composer == null || !composer.insertSlashCommand(insertion)) {
            feedback.showComposerSnackbar(R.string.bot_insert_failed);
            return;
        }
        binding.botSlashPanel.setVisibility(View.GONE);
        composer.dismissMentions();
        android.view.inputmethod.InputMethodManager keyboard = (android.view.inputmethod.InputMethodManager)
                requireContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.showSoftInput(binding.composerBar.messageInput,
                android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
    }

    private int themeColor(int attribute) {
        android.util.TypedValue value = new android.util.TypedValue();
        if (requireContext().getTheme().resolveAttribute(attribute, value, true)) {
            if (value.resourceId != 0) return ContextCompat.getColor(requireContext(), value.resourceId);
            return value.data;
        }
        return ContextCompat.getColor(requireContext(), R.color.colorPrimary);
    }

    private void observeViewModel() {
        viewModel.getRecallWindowConfig().observe(getViewLifecycleOwner(), config -> {
            if (config != null) recallWindowConfig = config;
        });
        viewModel.getWallpaperState().observe(getViewLifecycleOwner(), this::renderChatWallpaper);
        viewModel.getUiState().observe(getViewLifecycleOwner(), next -> {
            if (next != null) {
                ChatViewModel.UiState previous = lastRenderedState;
                state = next;
                if (previous != null && isInputOnlyChange(previous, next)) {
                    lastRenderedState = next;
                    if (composer != null) composer.render(next);
                    onChatActivity(next);
                    if (isResumed()) observeIncomingPhotos(next);
                    return;
                }
                render();
                onChatActivity(next);
                if (isResumed()) observeIncomingPhotos(next);
            }
        });
        viewModel.getEditSession().observe(getViewLifecycleOwner(), ignored -> render());
        viewModel.getStarredIds().observe(getViewLifecycleOwner(), next -> {
            Set<String> previous = starredIds;
            starredIds = next == null ? Set.of() : next;
            if (!previous.equals(starredIds) && adapter != null && !searchOpen) {
                ChatViewModel.UiState current = viewModel.getUiState().getValue();
                if (current != null) timeline.submitMessages(current.getMessages());
            }
        });
        viewModel.getPeerBlocked().observe(getViewLifecycleOwner(), next -> {
            peerBlocked = Boolean.TRUE.equals(next);
            renderPeerBlockBanner();
            refreshSlashPanel();
        });
        viewModel.getSearchState().observe(getViewLifecycleOwner(), next -> {
            if (next != null) {
                searchState = next;
                renderSearchResults();
            }
        });
        viewModel.getServerStarting().observe(getViewLifecycleOwner(), starting -> {
            serverStarting = Boolean.TRUE.equals(starting);
            renderSubtitle();
        });
        viewModel.getRealtimeConnected().observe(getViewLifecycleOwner(), connected -> {
            realtimeConnected = Boolean.TRUE.equals(connected);
            onGroupCallRealtimeChanged(realtimeConnected);
            onInboxRealtimeChanged(realtimeConnected);
        });
        viewModel.getGroupMembers().observe(getViewLifecycleOwner(), next -> {
            groupMembers = next == null ? List.of() : next;
            if (adapter != null) adapter.setGroupMembers(groupMembers);
            renderSubtitle();
            composer.refreshMentions();
            if (adapter != null && !searchOpen) {
                timeline.submitMessages(state.getMessages());
            }
        });
        viewModel.getJumpTargets().observe(getViewLifecycleOwner(), raw -> {
            String id = raw == null ? null : raw.consume();
            if (id != null) {
                timeline.jumpToMessage(id);
            }
        });
        viewModel.getCitationJumps().observe(getViewLifecycleOwner(), raw -> {
            ChatViewModel.CitationJumpResult jump = raw == null ? null : raw.consume();
            if (jump != null) {
                timeline.renderCitationJump(jump);
            }
        });
        viewModel.getJumpInFlight().observe(getViewLifecycleOwner(), inFlight -> {
            timeline.setJumpInFlight(Boolean.TRUE.equals(inFlight));
        });
        viewModel.getActionEvents().observe(getViewLifecycleOwner(), raw -> {
            ChatActionEvent event = raw == null ? null : raw.consume();
            if (event instanceof ChatActionEvent.MessageEdited) render();
            if (event instanceof ChatActionEvent.MessageForwarded forwarded) {
                feedback.anchoredSnackbar(binding.getRoot(), R.string.forwarded_snackbar, Snackbar.LENGTH_LONG)
                        .setAction(R.string.action_view, v -> openConversation(forwarded.getTargetConversationId()))
                        .show();
            }
            if (event instanceof ChatActionEvent.PreferenceChanged changed) {
                if (changed.getKind() == ChatActionEvent.PreferenceChanged.Kind.ARCHIVED
                        && ChatArchiveExit.leave(this, conversationRepository, conversationId)) {
                    return;
                }
                Snackbar snackbar = feedback.anchoredSnackbar(
                        binding.getRoot(), preferenceMessage(changed.getKind()), Snackbar.LENGTH_LONG);
                if (changed.getUndo() != null) {
                    snackbar.setDuration(SnackbarDurations.UNDO_MS);
                    snackbar.setAction(R.string.action_undo, ignored -> changed.getUndo().run());
                }
                snackbar.show();
            }
        });
        inboxViewModel.getUiState().observe(getViewLifecycleOwner(), next -> {
            if (next != null) {
                seedHeaderFromInbox(next);
                String nextUserId = next.getCurrentUserId();
                boolean viewerChanged = !Objects.equals(currentUserId, nextUserId);
                currentUserId = nextUserId;
                if (adapter != null) adapter.setCurrentUserId(nextUserId);
                applyConversationColor();
                renderUnread(next);
                timeline.captureUnreadDividerBaseline(next, conversationId);
                composer.refreshMentions();
                if (viewerChanged && adapter != null && !searchOpen) {
                    timeline.submitMessages(state.getMessages());
                }
            }
        });
        summaryViewModel.state().observe(getViewLifecycleOwner(), this::renderSummaryState);
        settingsViewModel.getChatColor().observe(getViewLifecycleOwner(), next -> applyConversationColor());
        viewModel.getTranslations().observe(getViewLifecycleOwner(), next -> {
            if (next != null && adapter != null) adapter.setTranslations(next);
        });
        viewModel.loadTranslatePrefs();
    }

    private void observeIncomingPhotos(ChatViewModel.UiState current) {
        if (groupPhotos == null && current.isGroup()) {
            groupPhotos = new ViewModelProvider(this).get(GroupPhotoViewModel.class);
            groupPhotos.failed().observe(getViewLifecycleOwner(), failed -> {
                if (failed) {
                    feedback.anchoredSnackbar(binding.getRoot(), R.string.media_save_failed, Snackbar.LENGTH_SHORT).show();
                    groupPhotos.acknowledgeError();
                }
            });
        }
        if (groupPhotos != null) groupPhotos.onVisible(current);
    }

    private void observeStreak() {
        streakViewModel = new ViewModelProvider(this).get(StreakViewModel.class);
        StreakMilestoneSheet.bind(this, streakViewModel);
        binding.chatStreakAction.setOnClickListener(ignored ->
                StreakReminderSheet.showForChat(getChildFragmentManager()));
        binding.chatStreakAction.setTooltipText(getString(R.string.streak_reminders_title));
        streakViewModel.getConversationStreak().observe(getViewLifecycleOwner(), streak -> {
            if (binding == null) return;
            binding.chatStreakBadge.setStreak(
                    streak == null ? 0 : streak.getCount(), streak != null && streak.isAtRisk());
            binding.chatStreakAction.setVisibility(binding.chatStreakBadge.getVisibility());
            if (binding.chatStreakBadge.getVisibility() == View.VISIBLE) {
                binding.chatStreakAction.setContentDescription(getString(
                        R.string.streak_reminders_badge_cd, binding.chatStreakBadge.getContentDescription()));
            }
        });
    }

    /** Loads the direct-chat streak once the peer is known and refreshes it after new messages. */
    private void onChatActivity(@NonNull ChatViewModel.UiState next) {
        if (binding == null || conversationId.isBlank() || next.getOtherUserId() == null) return;
        if (!streakRequested) {
            streakRequested = true;
            streakViewModel.loadConversation(conversationId, isResumed());
        }
        List<ChatMessage> messages = next.getMessages();
        String signature = messages.size() + ":" + next.getSending().size() + ":"
                + (messages.isEmpty() ? "" : messages.get(messages.size() - 1).getId());
        String previous = lastActivitySignature;
        lastActivitySignature = signature;
        if (previous == null || previous.equals(signature)) return;
        if (streakRefresh != null) binding.getRoot().removeCallbacks(streakRefresh);
        streakRefresh = () -> {
            if (streakViewModel != null) streakViewModel.onChatActivity();
        };
        binding.getRoot().postDelayed(streakRefresh, STREAK_REFRESH_DELAY_MS);
    }

    /** Owner-facing peer label: the saved alias wins over the profile name in direct chats. */
    @NonNull
    private String displayedPeerName() {
        String fallback = seedTitle == null ? "" : seedTitle;
        if (state == null) return fallback;
        String realName = state.getPeerName() == null ? "" : state.getPeerName();
        if (state.isGroup() || (state.getPeerName() == null && seedGroup)) {
            return realName.isEmpty() ? fallback : realName;
        }
        String resolved = contactDirectory.labelFor(state.getOtherUserId(), realName);
        return resolved.isEmpty() ? fallback : resolved;
    }

    @Nullable
    private static String nonBlank(@Nullable String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** Paints the seeded conversation name/avatar on the toolbar while chat state loads. */
    private void applySeedIdentity() {
        if (binding == null || seedTitle == null) return;
        if (!TextUtils.equals(binding.chatToolbar.getTitle(), seedTitle)) {
            binding.chatToolbar.setTitle(seedTitle);
        }
        applyChatTitleWrapping();
        binding.chatToolbar.setContentDescription(seedTitle);
        binding.chatHeaderAvatar.setName(seedTitle);
        binding.chatHeaderAvatar.setAvatarUrl(seedAvatar);
        binding.chatHeaderAvatarHit.setContentDescription(seedTitle);
    }

    /**
     * Entry points that only pass a conversation id (search, contacts, notifications) still
     * get the real header identity as soon as the inbox row is available in memory.
     */
    private void seedHeaderFromInbox(@Nullable InboxUiState inbox) {
        if (inbox == null || seedTitle != null || binding == null
                || conversationId == null || conversationId.isBlank()) {
            return;
        }
        for (ConversationSummary row : inbox.getConversations()) {
            if (!conversationId.equals(row.getId())) continue;
            String title = com.nexachat.feature.inbox.adapter.ConversationPreviewHelper
                    .displayTitle(requireContext(), row, contactDirectory);
            seedTitle = nonBlank(title);
            seedAvatar = nonBlank(row.getDisplayAvatar());
            seedGroup = row.isGroup();
            if (seedTitle != null && (state == null || state.getPeerName() == null
                    || state.getPeerName().trim().isEmpty())) {
                applySeedIdentity();
            }
            return;
        }
    }

    private void render() {
        if (binding == null) return;
        if (state.isGroup() && !groupMembersRequested) {
            groupMembersRequested = true;
            viewModel.loadGroupMembers();
        }
        String otherUserId = state.getOtherUserId();
        if (otherUserId != null && !otherUserId.equals(lastProbedBlockPeerId)) {
            lastProbedBlockPeerId = otherUserId;
            viewModel.refreshPeerBlocked();
        } else if (otherUserId == null && lastProbedBlockPeerId != null) {
            lastProbedBlockPeerId = null;
        }
        renderPeerBlockBanner();
        renderGroupCallState();
        String preferredPeer = displayedPeerName();
        String peerTitle = preferredPeer.isEmpty() ? getString(R.string.chat_title) : preferredPeer;
        if (!TextUtils.equals(binding.chatToolbar.getTitle(), peerTitle)) binding.chatToolbar.setTitle(peerTitle);
        applyChatTitleWrapping();
        if (adapter != null) {
            adapter.setPeerSeenProfile(peerTitle, state.getPeerAvatar(), state.isGroup());
            adapter.setE2eeEnabled(state.isE2eeEnabled());
        }
        if (binding.chatHeaderAvatar != null) {
            if (!TextUtils.equals(binding.chatHeaderAvatar.getContentDescription(), peerTitle)) {
                binding.chatHeaderAvatar.setName(peerTitle);
            }
            String headerAvatarUrl = state.getPeerAvatar();
            if (headerAvatarUrl == null && seedAvatar != null
                    && (state.isLoading() || state.getPeerName() == null)) {
                headerAvatarUrl = seedAvatar;
            }
            String headerAvatarKey = (conversationId == null ? "" : conversationId) + "|"
                    + (headerAvatarUrl == null ? "" : headerAvatarUrl);
            if (!TextUtils.equals(lastHeaderAvatarKey, headerAvatarKey)) {
                lastHeaderAvatarKey = headerAvatarKey;
                binding.chatHeaderAvatar.setAvatarUrl(headerAvatarUrl);
            }
            if (!TextUtils.equals(binding.chatHeaderAvatarHit.getContentDescription(), peerTitle)) {
                binding.chatHeaderAvatarHit.setContentDescription(peerTitle);
            }
            Boolean peerOnline = null;
            if (!state.isGroup() && state.getPeerPresence() != null) {
                peerOnline = Boolean.valueOf(state.getPeerPresence().getOnline());
            }
            binding.chatHeaderAvatar.setOnlineStatus(peerOnline);
        }
        bindGroupInfoShortcut(state.isGroup(), peerTitle);
        renderSubtitle();
        boolean calls = ChatToolbarPolicy.callAvailable(state.isGroup());
        float toolbarFontScale = getResources().getConfiguration().fontScale;
        int toolbarWidthDp = windowWidthDp();
        binding.callButton.setVisibility(calls ? View.VISIBLE : View.GONE);
        binding.videoCallButton.setVisibility(
                calls && ChatToolbarPolicy.videoCallToolbarAvailable(toolbarWidthDp, toolbarFontScale)
                        ? View.VISIBLE : View.GONE);
        binding.askButton.setVisibility(
                ChatToolbarPolicy.askToolbarAvailable(
                        state.isE2eeEnabled(), toolbarWidthDp, toolbarFontScale, state.isGroup())
                        ? View.VISIBLE
                        : View.GONE);
        applyLargeTypeToolbar();
        renderConversationState();
        binding.chatError.setVisibility(state.getError() == null ? View.GONE : View.VISIBLE);
        if (state.getError() != null) {
            binding.chatErrorMessage.setText(ChatErrorText.messageId(state.getError()));
        }
        ChatViewModel.ChatError chatError = state.getChatError();
        binding.chatErrorRetry.setVisibility(state.canRetryError()
                ? View.VISIBLE : View.GONE);
        binding.chatErrorRetry.setOnClickListener(ignored -> viewModel.retryChatError());
        renderKeysetNotice();
        renderPinned();
        renderReplyEditBanner();
        renderAttachments();
        if (!searchOpen) timeline.submitMessages(state.getMessages());
        composer.render(state);
        applyE2eeChrome();
        applyDisappearingChrome();
        lastRenderedState = state;
    }

    private static boolean isInputOnlyChange(
            @NonNull ChatViewModel.UiState prev,
            @NonNull ChatViewModel.UiState next) {
        return prev.isLoading() == next.isLoading()
                && prev.getMessages() == next.getMessages()
                && prev.getSending() == next.getSending()
                && !Objects.equals(prev.getInput(), next.getInput())
                && prev.isPeerTyping() == next.isPeerTyping()
                && Objects.equals(prev.getPeerName(), next.getPeerName())
                && Objects.equals(prev.getPeerAvatar(), next.getPeerAvatar())
                && prev.isGroup() == next.isGroup()
                && prev.isCanPin() == next.isCanPin()
                && prev.isConnected() == next.isConnected()
                && prev.isHasMore() == next.isHasMore()
                && Objects.equals(prev.getChatError(), next.getChatError())
                && prev.getPendingAttachments() == next.getPendingAttachments()
                && Objects.equals(prev.getReplyTarget(), next.getReplyTarget())
                && prev.getPins() == next.getPins()
                && prev.getPeerReadSeq() == next.getPeerReadSeq()
                && prev.getPeerDeliveredSeq() == next.getPeerDeliveredSeq()
                && Objects.equals(prev.getPeerPresence(), next.getPeerPresence())
                && Objects.equals(prev.getOtherUserId(), next.getOtherUserId())
                && prev.isShowSeen() == next.isShowSeen()
                && prev.isConversationPinned() == next.isConversationPinned()
                && prev.isE2eeEnabled() == next.isE2eeEnabled()
                && prev.isLastMessageEncrypted() == next.isLastMessageEncrypted()
                && prev.getKeysetTrust() == next.getKeysetTrust()
                && prev.isSendingPaused() == next.isSendingPaused()
                && prev.getKeysetPause() == next.getKeysetPause()
                && prev.getDisappearingSeconds() == next.getDisappearingSeconds()
                && Objects.equals(prev.getWallpaperKey(), next.getWallpaperKey())
                && prev.getWallpaperDim() == next.getWallpaperDim();
    }

    /**
     * Applies the encrypted-conversation chrome: header lock, encrypted-input
     * hint, and dimmed media buttons (their tap handlers show the unsupported
     * snackbar instead of launching pickers).
     */
    private boolean e2eeSettingsUiAllowed() {
        return BuildConfig.E2EE_SETTINGS_UI_ENABLED
                || (e2eeSession != null && e2eeSession.isSettingsUiAllowed());
    }

    private void refreshE2eePolicy() {
        if (e2eeSession == null) return;
        if (e2eePolicySub != null) e2eePolicySub.dispose();
        e2eePolicySub = e2eeSession.policy()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(policy -> {
                    if (binding != null && state != null) {
                        applyE2eeChrome();
                    }
                }, ignored -> { });
    }

    private void applyE2eeChrome() {
        boolean e2ee = state.isE2eeEnabled();
        binding.e2eeLock.setVisibility(
                e2ee && e2eeSettingsUiAllowed() ? View.VISIBLE : View.GONE);
        binding.composerBar.messageInput.setHint(
                e2ee ? R.string.chat_input_hint_encrypted : R.string.chat_input_hint);
        float alpha = e2ee ? 0.38f : 1f;
        // Attachment picker remains active in E2EE for text-path location and contact sharing.
        binding.composerBar.attachButton.setAlpha(1f);
        binding.composerBar.cameraButton.setAlpha(alpha);
        binding.composerBar.micButton.setAlpha(alpha);
    }

    /** Header hourglass chip shown while the conversation timer is on. */
    private void applyDisappearingChrome() {
        boolean on = state.isDisappearingEnabled();
        binding.disappearingChip.setVisibility(on ? View.VISIBLE : View.GONE);
        binding.disappearingChip.setClickable(!state.isGroup() || state.getCanPin());
        binding.disappearingChip.setContentDescription(on
                ? getString(R.string.cd_disappearing_messages_on,
                        DisappearingDurations.label(requireContext(),
                                state.getDisappearingSeconds()))
                : null);
    }

    private void applyLargeTypeToolbar() {
        float scale = getResources().getConfiguration().fontScale;
        boolean hideAvatar = ChatToolbarPolicy.hideHeaderAvatar(scale);
        binding.chatHeaderAvatarHit.setVisibility(hideAvatar ? View.GONE : View.VISIBLE);
        int titleMarginRes = hideAvatar
                ? R.dimen.space_md
                : R.dimen.chat_toolbar_title_start_with_avatar;
        int titleMargin = getResources().getDimensionPixelSize(titleMarginRes);
        if (binding.chatToolbar.getTitleMarginStart() != titleMargin) {
            binding.chatToolbar.setTitleMarginStart(titleMargin);
        }
    }

    private void renderConversationState() {
        if (searchOpen) {
            return;
        }
        boolean hasMessages = !state.getMessages().isEmpty() || !state.getSending().isEmpty();
        boolean hasError = state.getError() != null;
        boolean showLoading = ChatEmptyPolicy.showLoading(state.isLoading(), hasError, hasMessages);
        binding.emptyState.setVisibility(ChatEmptyPolicy.showEmpty(state.isLoading(), hasError, hasMessages)
                ? View.VISIBLE : View.GONE);
        if (showLoading) {
            binding.loadingState.setSkeletonEnabled(true);
        }
        binding.loadingState.setVisibility(showLoading ? View.VISIBLE : View.GONE);
        binding.errorState.setVisibility(ChatEmptyPolicy.showError(hasError, hasMessages)
                ? View.VISIBLE : View.GONE);
        if (ChatEmptyPolicy.showEmpty(state.isLoading(), hasError, hasMessages)) {
            binding.emptyState.setIcon(R.drawable.ic_empty_chat);
            binding.emptyState.setTitle(getString(R.string.chat_empty));
            binding.emptyState.setMessage(getString(R.string.chat_empty_hint));
            binding.emptyState.clearAction();
        }
        if (ChatEmptyPolicy.showError(hasError, hasMessages)) {
            binding.errorState.setMessage(getString(ChatErrorText.messageId(state.getError())));
            ChatViewModel.ChatError chatError = state.getChatError();
            boolean canRetryInitialHistory = chatError != null
                    && chatError.getOperation() == ChatViewModel.ErrorOperation.INITIAL_HISTORY
                    && state.canRetryError();
            binding.errorState.setOnRetry(canRetryInitialHistory
                    ? () -> viewModel.retryChatError()
                    : null);
        }
    }

    /** In a group, tapping the header name or avatar opens the group details, as in most messengers. */
    private void bindGroupInfoShortcut(boolean group, @Nullable String peerTitle) {
        if (bubbleMode && group) {
            // Bubble windows have no NavHost for GroupDetailFragment. Do not
            // advertise or wire a header tap that can only dead-end; the full
            // app keeps the shortcut.
            binding.chatToolbar.setOnClickListener(null);
            binding.chatToolbar.setClickable(false);
            binding.chatToolbar.setContentDescription(peerTitle);
            if (binding.chatHeaderAvatar != null) {
                binding.chatHeaderAvatarHit.setOnClickListener(null);
                binding.chatHeaderAvatarHit.setClickable(false);
            }
            return;
        }
        View.OnClickListener open = group ? v -> openGroupInfo() : v -> openPeerProfile();
        binding.chatToolbar.setOnClickListener(open);
        binding.chatToolbar.setClickable(true);
        // The toolbar's own name, so the clickable header reads its title
        // for TalkBack and the flat sweep dump alike (#254): the title child
        // alone is invisible to a dump that flags the click target.
        binding.chatToolbar.setContentDescription(peerTitle);
        // TalkBack says "double-tap to open group info / view profile" instead of
        // a bare "double-tap to activate". Direct chats keep this entry at large
        // type too, where the header avatar hit target is hidden.
        androidx.core.view.ViewCompat.replaceAccessibilityAction(binding.chatToolbar,
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                getString(ChatToolbarPolicy.titleClickLabelRes(group)), (view, args) -> {
                    if (group) {
                        openGroupInfo();
                    } else {
                        openPeerProfile();
                    }
                    return true;
                });
        if (binding.chatHeaderAvatar != null) {
            binding.chatHeaderAvatarHit.setOnClickListener(open);
            binding.chatHeaderAvatarHit.setClickable(true);
        }
    }

    /**
     * Opens the 1:1 peer's profile sheet (R4): avatar, name, live bio, Add
     * Friend (id-based), and the Call / Video Call shortcuts.
     */
    private void openPeerProfile() {
        String peerId = state == null ? null : state.getOtherUserId();
        if (peerId == null || peerId.isBlank() || !isAdded()
                || getParentFragmentManager().isStateSaved()
                || getParentFragmentManager().findFragmentByTag(
                        com.nexachat.feature.feed.ui.AuthorProfileSheetFragment.TAG) != null) {
            return;
        }
        com.nexachat.feature.feed.ui.AuthorProfileSheetFragment.forDirectChatPeer(
                        peerId,
                        state.getPeerName() == null ? displayedPeerName() : state.getPeerName(),
                        state.getPeerAvatar())
                .show(getParentFragmentManager(),
                        com.nexachat.feature.feed.ui.AuthorProfileSheetFragment.TAG);
    }

    private void openGroupInfo() {
        if (binding == null || bubbleMode) return;
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        if (!com.nexachat.core.common.SafeNavigation.navigateIfAt(
                this, R.id.chatFragment, R.id.groupDetailFragment, args)) {
            NavController nav = safeNavController();
            if (nav == null) {
                feedback.anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
        }
    }

    private void renderSubtitle() {
        if (binding == null || state == null) return;
        Boolean peerForSubtitle = !state.isGroup() && state.getPeerPresence() != null
                ? Boolean.valueOf(state.getPeerPresence().getOnline()) : null;
        int subtitleRes = ChatSubtitle.textRes(
                state.getPeerTyping(), state.getConnected(), state.isGroup(), peerForSubtitle,
                serverStarting);
        String subtitle = "";
        if (subtitleRes == R.string.chat_typing && state.isGroup()) {
            List<String> names = viewModel.typingNames(contactDirectory);
            subtitle = switch (names.size()) {
                case 0 -> getString(R.string.chat_typing);
                case 1 -> getString(R.string.chat_typing_single, names.get(0));
                case 2 -> getString(R.string.chat_typing_pair, names.get(0), names.get(1));
                default -> getResources().getQuantityString(R.plurals.chat_typing_many,
                        names.size() - 1, names.get(0), names.size() - 1);
            };
        } else if (subtitleRes != 0) {
            subtitle = getString(subtitleRes);
        } else if (state.isGroup() && !groupMembers.isEmpty()) {
            subtitle = com.nexachat.res.QuantityStrings.memberCount(getResources(), groupMembers.size());
        }
        if (!TextUtils.equals(binding.chatToolbar.getSubtitle(), subtitle)) {
            binding.chatToolbar.setSubtitle(subtitle);
        }
        String description = ChatToolbarPolicy.headerDescription(
                binding.chatToolbar.getTitle(), subtitle);
        if (!TextUtils.equals(binding.chatToolbar.getContentDescription(), description)) {
            binding.chatToolbar.setContentDescription(description);
        }
        applyChatTitleWrapping();
    }

    /**
     * The persistent local notice for a paused send path — driven only by the
     * durable keyset verdict carried in render state, never a server SYSTEM
     * message. While it holds, FAILED rows also swap their retry label for
     * the pause reason.
     */
    private void renderKeysetNotice() {
        ChatViewModel.KeysetPause pause = state.getKeysetPause();
        View root = binding.keysetNotice.getRoot();
        if (pause == ChatViewModel.KeysetPause.NONE) {
            root.setVisibility(View.GONE);
        } else {
            boolean changed = pause == ChatViewModel.KeysetPause.CHANGED;
            boolean invalid = pause == ChatViewModel.KeysetPause.INVALID;
            binding.keysetNotice.keysetNoticeText.setText(changed
                    ? R.string.e2ee_keyset_changed_notice
                    : invalid ? R.string.e2ee_keyset_invalid_notice
                    : R.string.e2ee_downgrade_notice);
            // An unusable roster has no trust record to compare against, so
            // the notice only explains the refusal — no action is offered.
            binding.keysetNotice.keysetNoticeAction.setVisibility(
                    invalid ? View.GONE : View.VISIBLE);
            if (!invalid) {
                binding.keysetNotice.keysetNoticeAction.setText(changed
                        ? R.string.e2ee_keyset_notice_action
                        : R.string.e2ee_downgrade_notice_action);
                binding.keysetNotice.keysetNoticeAction.setOnClickListener(
                        v -> openEncryption());
            }
            root.setVisibility(View.VISIBLE);
        }
        if (adapter != null) {
            adapter.setPausedFailReason(switch (pause) {
                case CHANGED -> R.string.e2ee_failed_keyset_changed;
                case INVALID -> R.string.e2ee_failed_keyset_invalid;
                case DOWNGRADE_BLOCKED -> R.string.e2ee_failed_downgrade_blocked;
                default -> 0;
            });
        }
    }

    private void renderPinned() {
        View root = binding.pinnedBanner.getRoot();
        List<ChatMessage> pins = state.getPins();
        if (pins.isEmpty()) { root.setVisibility(View.GONE); return; }
        ChatMessage pin = pins.get(pinIndex % pins.size());
        String pinText = MessageUiRules.resolvePlaceholderPreview(
                MessageUiRules.isTombstone(pin.isDeleted(), pin.getDeletedAtEpochMs()),
                pin.isDecryptFailed() || (pin.isEncrypted() && pin.getContent() == null),
                pin.getContent() == null
                        ? null
                        : SharedContentUi.previewText(requireContext(), pin.getContent()),
                pin.getType(),
                getString(R.string.message_deleted),
                getString(R.string.e2ee_message_placeholder));
        ChatInteractionsViews.bindPinnedBanner(root, pinText, pinIndex % pins.size(), pins.size(),
                () -> { viewModel.jumpToMessage(pin.getId()); pinIndex++; renderPinned(); });
    }

    private void renderReplyEditBanner() {
        View root = binding.replyEditBanner.getRoot();
        ChatEditSession editing = viewModel.currentEditSession();
        if (editing != null) {
            ChatInteractionsViews.bindReplyBanner(root, getString(R.string.action_edit) + ": "
                    + SharedContentUi.previewText(requireContext(), editing.getOriginalContent()), () -> {
                viewModel.cancelEdit();
                if (composer != null) composer.dismissMentions();
                render();
            });
            root.findViewById(R.id.cancelReplyEdit).setContentDescription(getString(R.string.cd_cancel_edit));
            ((android.widget.ImageView) root.findViewById(R.id.replyIcon)).setImageResource(R.drawable.ic_edit);
            return;
        }
        ChatViewModel.ReplyTarget target = state.getReplyTarget();
        if (target == null) { root.setVisibility(View.GONE); return; }
        String prefix = target.getSenderName() == null ? getString(R.string.action_reply) : target.getSenderName();
        ChatInteractionsViews.bindReplyBanner(root, prefix + ": " + SharedContentUi.previewText(requireContext(), target.getSnippet()), viewModel::clearReplyTarget);
        ((android.widget.ImageView) root.findViewById(R.id.replyIcon)).setImageResource(R.drawable.ic_reply);
    }

    private void renderAttachments() {
        PendingAttachmentBinder.render(this, binding.pendingAttachments, state.getPendingAttachments(),
                viewModel::retryPendingAttachment, viewModel::removePendingAttachment);
    }

    private void renderUnread(InboxUiState inbox) {
        ConversationSummary row = inbox.getConversations().stream().filter(c -> conversationId.equals(c.getId())).findFirst().orElse(null);
        int unread = row == null ? 0 : row.getUnreadCount();
        long lastSeq = row == null ? 0L : row.getLastMessageSeq();
        boolean e2ee = ChatMenuPolicy.e2ee(row, state != null && state.isE2eeEnabled());
        if (com.nexachat.core.ui.policy.SummaryUiRules.shouldShowBanner(unread, dismissedUnreadForSeq, lastSeq)
                && !e2ee) {
            binding.unreadBanner.setVisibility(View.VISIBLE);
            binding.unreadBanner.bind(unread, this::showSummary,
                    () -> {
                        dismissedUnreadForSeq = lastSeq;
                        binding.unreadBanner.setVisibility(View.GONE);
                    });
        } else {
            binding.unreadBanner.setVisibility(View.GONE);
        }
    }

    private void setSearchOpen(boolean open) {
        searchOpen = open;
        if (searchBackCallback != null) {
            searchBackCallback.setEnabled(open);
        }
        binding.chatSearchBar.setVisibility(open ? View.VISIBLE : View.GONE);
        binding.messageList.setVisibility(View.VISIBLE);
        RecyclerView.LayoutManager layoutManager = binding.messageList.getLayoutManager();
        if (layoutManager instanceof LinearLayoutManager) {
            ((LinearLayoutManager) layoutManager).setStackFromEnd(!open);
        }
        if (open) {
            binding.chatSearchInput.requestFocus();
            renderSearchResults();
            renderConversationState();
        } else {
            binding.chatSearchInput.setText("");
            viewModel.clearSearch();
            ChatSearchBinder.clear(binding);
            timeline.submitMessages(state.getMessages());
            renderConversationState();
        }
    }

    private void renderSearchResults() {
        if (!searchOpen || binding == null) return;
        timeline.submitSearch(searchState);
    }

    private void showMoreOptions() {
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(ChatOverflowSheet.TAG) != null) {
            return;
        }
        ConversationSummary conversation = currentConversation();
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(
                conversation,
                state != null && state.isGroup(),
                state != null && state.isConversationPinned(),
                state != null && state.isE2eeEnabled(),
                System.currentTimeMillis());
        String accountId = chatAccountId();
        ChatMenuPolicy.LocalInbox localInbox = ChatMenuPolicy.LocalInbox.UNAVAILABLE;
        if (accountId != null && conversation != null && !bubbleMode) {
            boolean removed = settingsRepository.hiddenFromLocalInbox(
                    accountId, conversationId, conversation.getLastMessageSeq());
            localInbox = removed ? ChatMenuPolicy.LocalInbox.HIDDEN : ChatMenuPolicy.LocalInbox.VISIBLE;
        }
        float fontScale = getResources().getConfiguration().fontScale;
        ChatMenuPolicy.Controls controls = new ChatMenuPolicy.Controls(
                state != null && state.isGroup(), state != null && state.getCanPin(),
                state == null ? null : state.getOtherUserId(), peerBlocked);
        List<ChatMenuPolicy.Item> items = ChatMenuPolicy.items(flags, controls,
                ChatToolbarPolicy.videoCallInOverflow(windowWidthDp(), fontScale),
                accountId != null, localInbox, e2eeSettingsUiAllowed(), bubbleMode,
                viewModel != null && viewModel.isEditing());
        ChatOverflowSheet sheet = ChatOverflowSheet.newInstance(items, flags);
        sheet.setActionListener(which ->
                onChatMenuItemSelected(items.get(which).action(), flags));
        sheet.show(getChildFragmentManager(), ChatOverflowSheet.TAG);
    }

    @Override
    public void onChatOverflowActionSelected(
            @NonNull ChatMenuPolicy.Action action, @NonNull ChatMenuPolicy.Flags flags) {
        onChatMenuItemSelected(action, flags);
    }

    private void onChatMenuItemSelected(ChatMenuPolicy.Action action, ChatMenuPolicy.Flags flags) {
        switch (action) {
            case ASK -> showAsk(R.id.moreButton);
            case COLOR -> showConversationColorPicker();
            case WALLPAPER -> showWallpaperSettings();
            case GROUP_AVATAR -> launchImagePickerSafely(groupAvatarPicker);
            case REMOVE_LOCAL -> confirmRemoveFromInbox();
            case RESTORE_LOCAL -> {
                String accountId = chatAccountId();
                if (accountId != null) {
                    settingsRepository.restoreToLocalInbox(accountId, conversationId);
                    feedback.anchoredSnackbar(binding.getRoot(), R.string.chat_restored,
                            Snackbar.LENGTH_SHORT).show();
                }
            }
            case SEARCH -> setSearchOpen(true);
            case INFO -> openGroupInfo();
            case SUMMARY -> showSummary();
            case DISAPPEARING -> showDisappearingPicker();
            case MUTE -> dialogTracker.track(ConversationPreferenceMenu.showMutePresets(
                    requireContext(), flags.muted, preferenceListener()));
            case ARCHIVE -> viewModel.setConversationArchived(!flags.archived);
            case PIN -> viewModel.setConversationPinned(flags.pinTarget());
            case SETTINGS -> showConversationSettings();
            case BOTS -> showBots();
            case ASSIGN_LABEL -> {
                if (!conversationId.isBlank()) LabelDialogFragment.show(requireActivity(), conversationId);
            }
            case SHARED_MEDIA -> openArchive();
            case ENCRYPTION -> openEncryption();
            case GROUP_BOARD -> openGroupBoard();
            case STARRED -> openStarred();
            case BLOCK_PEER -> confirmBlockPeer();
            case UNBLOCK_PEER -> viewModel.unblockPeer();
            case REPORT -> openPeerReport();
            case VIDEO_CALL -> startCall(CallMediaType.VIDEO);
            case SCHEDULED -> composer.openScheduledMessages();
            case SCHEDULE_DRAFT -> composer.scheduleDraft();
        }
    }

    private void renderScheduledResult(@NonNull ScheduledMessageUiState scheduled) {
        if (scheduled.getSavedSequence() <= lastScheduledSequence) {
            return;
        }
        lastScheduledSequence = scheduled.getSavedSequence();
        composer.renderScheduledResult(scheduled);
    }

    /** Single-choice timer picker; the server allow-list is the row order. */
    private void showDisappearingPicker() {
        int current = state == null ? 0 : state.getDisappearingSeconds();
        if (state != null && state.isGroup() && !state.getCanPin()) {
            // Group members who are not admins see the timer read-only; only
            // admins may change it (the server enforces the same rule).
            dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.disappearing_menu_title)
                    .setMessage(DisappearingDurations.label(requireContext(), current))
                    .setPositiveButton(R.string.action_ok, null)
                    .show());
            return;
        }
        int[] options = DisappearingDurations.OPTIONS_SECONDS;
        CharSequence[] labels = new CharSequence[options.length];
        int checked = 0;
        for (int i = 0; i < options.length; i++) {
            labels[i] = DisappearingDurations.label(requireContext(), options[i]);
            if (options[i] == current) checked = i;
        }
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.disappearing_menu_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    dialog.dismiss();
                    viewModel.setDisappearing(options[which]);
                })
                .show());
    }

    private ConversationPreferenceMenu.Listener preferenceListener() {
        return new ConversationPreferenceMenu.Listener() {
            @Override
            public void onMute(@Nullable java.time.Instant until) {
                viewModel.muteConversation(until);
            }

            @Override
            public void onUnmute() {
                viewModel.unmuteConversation();
            }

            @Override
            public void onArchive(boolean archive) {
                viewModel.setConversationArchived(archive);
            }
        };
    }

    @Nullable
    private ConversationSummary currentConversation() {
        InboxUiState inbox = inboxViewModel == null ? null : inboxViewModel.getUiState().getValue();
        if (inbox == null) return null;
        for (ConversationSummary row : inbox.getConversations()) {
            if (conversationId.equals(row.getId())) return row;
        }
        return null;
    }

    private void openEncryption() {
        if (!e2eeSettingsUiAllowed() || conversationId.isBlank()) {
            return;
        }
        if (bubbleMode) {
            openInFullApp(null);
            return;
        }
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        args.putString("peerName", displayedPeerName());
        if (!com.nexachat.core.common.SafeNavigation.navigateIfAt(
                this, R.id.chatFragment, R.id.encryptionFragment, args)
                && safeNavController() == null && binding != null) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
        }
    }

    @Nullable
    private String chatAccountId() {
        InboxUiState inbox = inboxViewModel.getUiState().getValue();
        String id = inbox == null ? null : inbox.getCurrentUserId();
        return id == null || id.isBlank() ? null : id;
    }

    private void applyConversationColor() {
        if (adapter == null) return;
        String accountId = chatAccountId();
        ChatColor color = accountId == null ? null
                : settingsRepository.conversationColor(accountId, conversationId);
        if (color == null) color = settingsViewModel.getChatColor().getValue();
        if (color != null) adapter.setChatColor(color);
    }

    private void showConversationColorPicker() {
        String accountId = chatAccountId();
        if (accountId == null) return;
        ChatColor selected = settingsRepository.conversationColor(accountId, conversationId);
        ChatColor[] colors = ChatColor.values();
        CharSequence[] labels = new CharSequence[colors.length + 1];
        labels[0] = getString(R.string.chat_color_default);
        boolean night = ChatBubbleColors.isNight(requireContext());
        for (ChatColor color : colors) {
            labels[color.ordinal() + 1] = AppPalette.preview(color, getString(AppPalette.label(color)), night);
        }
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.chat_color_local)
                .setSingleChoiceItems(labels, selected == null ? 0 : selected.ordinal() + 1,
                        (dialog, which) -> {
                            if (accountId.equals(chatAccountId())) {
                                settingsRepository.setConversationColor(accountId, conversationId,
                                        which == 0 ? null : colors[which - 1]);
                                applyConversationColor();
                            }
                            dialog.dismiss();
                        })
                .setNegativeButton(R.string.action_cancel, null)
                .show());
    }

    private void confirmRemoveFromInbox() {
        String accountId = chatAccountId();
        ConversationSummary row = currentConversation();
        if (accountId == null || row == null) return;
        String displayName = row.getDisplayName() == null || row.getDisplayName().isBlank()
                ? getString(R.string.chat_title)
                : row.getDisplayName();
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.chat_remove_local)
                .setMessage(getString(R.string.chat_remove_local_detail, displayName))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.chat_remove_confirm, (dialog, which) -> {
                    if (binding == null || !accountId.equals(chatAccountId())) return;
                    settingsRepository.removeFromLocalInbox(
                            accountId, row.getId(), row.getLastMessageSeq());
                    if (searchOpen) setSearchOpen(false);
                    composer.hideStickerPanel();
                    requireActivity().getOnBackPressedDispatcher().onBackPressed();
                }).show());
    }

    private void showWallpaperSettings() {
        View content = getLayoutInflater().inflate(R.layout.dialog_conversation_settings, null);
        content.findViewById(R.id.otherConversationSettings).setVisibility(View.GONE);
        content.findViewById(R.id.wallpaperSectionTitle).setVisibility(View.GONE);
        AlertDialog dialog = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.wallpaper_section_title)
                .setView(content)
                .setNegativeButton(R.string.action_close, null)
                .create();
        androidx.lifecycle.Observer<ChatViewModel.WallpaperState> wallpaper = bindWallpaperSettings(content);
        dialog.setOnDismissListener(ignored -> viewModel.getWallpaperState().removeObserver(wallpaper));
        dialogTracker.track(dialog);
        dialog.show();
    }

    private androidx.lifecycle.Observer<ChatViewModel.WallpaperState> bindWallpaperSettings(View content) {
        return ChatWallpaperBinder.bindSettings(this, content, viewModel, this::themeColor,
                () -> launchImagePickerSafely(wallpaperPhotoPicker));
    }

    /** Launches a single-image picker, degrading to a Snackbar when no handler exists. */
    private void launchImagePickerSafely(
            @NonNull ActivityResultLauncher<PickVisualMediaRequest> launcher) {
        if (!isAdded()) {
            return;
        }
        try {
            launcher.launch(new PickVisualMediaRequest.Builder()
                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build());
        } catch (ActivityNotFoundException ignored) {
            feedback.showComposerSnackbar(R.string.error_attachment_open);
        }
    }

    private void showConversationSettings() {
        View content = getLayoutInflater().inflate(R.layout.dialog_conversation_settings, null);
        com.google.android.material.materialswitch.MaterialSwitch toggle =
                content.findViewById(R.id.aiOptOutSwitch);
        TextView status = content.findViewById(R.id.aiOptOutStatus);
        View row = content.findViewById(R.id.aiOptOutRow);

        AlertDialog dialog =
                new MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.conversation_settings_title)
                        .setView(content)
                        .setNegativeButton(R.string.action_close, null)
                        .create();

        androidx.lifecycle.Observer<ChatViewModel.AiOptOutState> observer = state -> {
            toggle.setOnCheckedChangeListener(null);
            toggle.setChecked(state.getOptOut());
            toggle.setEnabled(!state.isBusy());
            SwitchRowAccessibility.describe(row, R.string.conversation_ai_opt_out_title,
                    state.getOptOut());
            status.setVisibility(state.getError() == null ? View.GONE : View.VISIBLE);
            if (state.getError() != null) {
                status.setText(ChatErrorText.messageId(state.getError()));
            }
            toggle.setOnCheckedChangeListener((button, checked) -> {
                viewModel.setAiOptOut(checked);
            });
        };
        viewModel.getAiOptOutState().observe(getViewLifecycleOwner(), observer);
        androidx.lifecycle.Observer<ChatViewModel.TranslatePrefsState> translateObserver =
                new ChatTranslationDialogs(requireContext(), viewModel, dialogTracker,
                        () -> feedback.showComposerSnackbar(R.string.translation_error_generic))
                        .bind(content, getViewLifecycleOwner());
        androidx.lifecycle.Observer<ChatViewModel.WallpaperState> wallpaperObserver =
                bindWallpaperSettings(content);
        dialog.setOnDismissListener(ignored -> {
            viewModel.getAiOptOutState().removeObserver(observer);
            viewModel.getTranslatePrefsState().removeObserver(translateObserver);
            viewModel.getWallpaperState().removeObserver(wallpaperObserver);
        });
        row.setOnClickListener(v -> {
            if (toggle.isEnabled()) viewModel.setAiOptOut(!toggle.isChecked());
        });
        dialogTracker.track(dialog);
        dialog.show();
        viewModel.loadAiOptOut();
    }

    private void renderChatWallpaper(@Nullable ChatViewModel.WallpaperState wp) {
        if (binding == null) {
            return;
        }
        ChatWallpaperBinder.render(this, binding, adapter, conversationId, wp);
    }

    private static int preferenceMessage(@NonNull ChatActionEvent.PreferenceChanged.Kind kind) {
        switch (kind) {
            case AVATAR_UPDATED:
                return R.string.chat_group_avatar_updated;
            case MUTED:
                return R.string.conversation_muted;
            case UNMUTED:
                return R.string.conversation_unmuted;
            case ARCHIVED:
                return R.string.conversation_archived;
            case UNARCHIVED:
            default:
                return R.string.conversation_unarchived;
        }
    }

    private void openStarred() {
        if (bubbleMode) {
            openInFullApp(null);
            return;
        }
        if (!com.nexachat.core.common.SafeNavigation.navigateIfAt(
                this, R.id.chatFragment, R.id.starredMessagesFragment)
                && safeNavController() == null && binding != null) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
        }
    }

    /** Blocking is reversible, so a single confirmation with an undo snackbar is enough. */
    private void confirmBlockPeer() {
        if (state == null || state.getOtherUserId() == null) {
            return;
        }
        String name = displayedPeerName();
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.block_user_dialog_title, name))
                .setMessage(R.string.block_user_dialog_body)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.block_user, (dialog, which) -> {
                    viewModel.blockPeer(() -> {
                        if (binding == null) {
                            return;
                        }
                        feedback.anchoredSnackbar(binding.getRoot(), R.string.user_blocked_snackbar,
                                        Snackbar.LENGTH_LONG)
                                .setDuration(SnackbarDurations.UNDO_MS)
                                .setAction(R.string.action_undo,
                                        ignored -> viewModel.unblockPeer())
                                .show();
                    });
                })
                .show());
    }

    private void openPeerReport() {
        if (state == null || state.getOtherUserId() == null
                || getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(ReportSheetFragment.TAG) != null) {
            return;
        }
        ReportSheetFragment.forUser(state.getOtherUserId())
                .show(getChildFragmentManager(), ReportSheetFragment.TAG);
    }

    /**
     * Blocked peers cannot be messaged, so the composer swaps for a banner that
     * explains the state and offers inline unblock. Re-probed on resume because
     * the blocked-users screen may have changed the edge.
     */
    private void renderPeerBlockBanner() {
        if (binding == null) {
            return;
        }
        boolean blocked = peerBlocked && state != null && !state.isGroup();
        binding.composerBar.getRoot().setVisibility(blocked ? View.GONE : View.VISIBLE);
        binding.blockedPeerBanner.setVisibility(blocked ? View.VISIBLE : View.GONE);
        if (binding.replyEditBanner.getRoot().getLayoutParams()
                instanceof androidx.constraintlayout.widget.ConstraintLayout.LayoutParams params) {
            int targetId = blocked ? R.id.blockedPeerBanner : R.id.composerBar;
            if (params.bottomToTop != targetId) {
                params.bottomToTop = targetId;
                binding.replyEditBanner.getRoot().setLayoutParams(params);
            }
        }
    }

    private void openGroupBoard() {
        if (conversationId.isBlank()) {
            return;
        }
        if (bubbleMode) {
            openInFullApp(null);
            return;
        }
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        args.putBoolean("isGroup", state.isGroup());
        if (!com.nexachat.core.common.SafeNavigation.navigateIfAt(
                this, R.id.chatFragment, R.id.groupBoardFragment, args)
                && safeNavController() == null && binding != null) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
        }
    }

    private void openArchive() {
        if (conversationId.isBlank()) {
            return;
        }
        if (bubbleMode) {
            openInFullApp(null);
            return;
        }
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        if (!com.nexachat.core.common.SafeNavigation.navigateIfAt(
                this, R.id.chatFragment, R.id.archiveFragment, args)
                && safeNavController() == null && binding != null) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
        }
    }

    private void showAsk(int openerId) {
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag("ask_sheet") != null) {
            return;
        }
        String rawPeerName = state != null ? state.getPeerName() : null;
        String askName = state != null && !state.isGroup() ? displayedPeerName() : rawPeerName;
        AskBottomSheetFragment sheet = AskBottomSheetFragment.newInstance(
                conversationId, state != null && state.isGroup(), askName);
        sheet.requireArguments().putInt(ARG_ASK_OPENER_ID, openerId);
        attachAskListener(sheet);
        sheet.show(getChildFragmentManager(), "ask_sheet");
    }

    private void attachAskListener(@NonNull AskBottomSheetFragment sheet) {
        sheet.setListener(target -> {
            if (binding == null || viewModel == null) return;
            if (target != null) {
                viewModel.jumpToCitation(target.getMessageId(), target.getSeq());
                return;
            }
            int openerId = sheet.requireArguments().getInt(ARG_ASK_OPENER_ID, R.id.askButton);
            View opener = binding.getRoot().findViewById(openerId);
            restoreAskOpenerFocus(opener != null && opener.isShown() ? opener : binding.moreButton);
        });
    }

    private void restoreAskOpenerFocus(@NonNull View opener) {
        FragmentChatBinding dismissedFrom = binding;
        opener.post(() -> {
            if (binding != dismissedFrom || !opener.isShown()) return;
            if (opener.hasWindowFocus()) {
                ChatTimeline.focusChatView(opener);
                return;
            }
            ViewTreeObserver observer = opener.getViewTreeObserver();
            ViewTreeObserver.OnWindowFocusChangeListener listener =
                    new ViewTreeObserver.OnWindowFocusChangeListener() {
                        @Override public void onWindowFocusChanged(boolean hasFocus) {
                            if (!hasFocus) return;
                            if (observer.isAlive()) observer.removeOnWindowFocusChangeListener(this);
                            if (binding == dismissedFrom && opener.isShown()) ChatTimeline.focusChatView(opener);
                        }
                    };
            if (observer.isAlive()) {
                observer.addOnWindowFocusChangeListener(listener);
                opener.postDelayed(() -> {
                    if (observer.isAlive()) observer.removeOnWindowFocusChangeListener(listener);
                }, 2500L);
            }
        });
    }

    private void showSummary() {
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag("summary_sheet") != null) {
            return;
        }
        com.nexachat.feature.summary.ui.SummaryBottomSheetFragment sheet =
                com.nexachat.feature.summary.ui.SummaryBottomSheetFragment.newInstance(conversationId);
        Map<String, Long> seqMap = new java.util.HashMap<>();
        Map<String, String> senderMap = new java.util.HashMap<>();
        Map<String, Long> timeMap = new java.util.HashMap<>();
        for (ChatMessage m : state.getMessages()) {
            if (m.getId() != null && m.getSeq() != null) {
                seqMap.put(m.getId(), m.getSeq());
                if (m.getSenderDisplayName() != null) {
                    senderMap.put(m.getId(), m.getSenderDisplayName());
                }
                timeMap.put(m.getId(), m.getCreatedAtEpochMs());
            }
        }
        sheet.putCitationArgs(seqMap, senderMap, timeMap);
        attachSummaryListener(sheet);
        sheet.show(getChildFragmentManager(), "summary_sheet");
    }

    private void attachSummaryListener(
            @NonNull com.nexachat.feature.summary.ui.SummaryBottomSheetFragment sheet) {
        sheet.setListener(new com.nexachat.feature.summary.ui.SummaryBottomSheetFragment.Listener() {
            @Override public void onJumpToMessage(@NonNull String messageId,
                    @Nullable Long seq) {
                if (viewModel != null) viewModel.jumpToMessage(messageId, seq);
            }
            @Override public void onShareIntoChat(@NonNull String shareText) {
                if (viewModel != null) viewModel.onInputChange(shareText);
            }
        });
    }

    private void renderSummaryState(SummaryUiState next) { }

    private static final long OPEN_CONVERSATION_DEBOUNCE_MS = 600L;
    private long lastOpenConversationNavAtMs = -1L;

    private void openConversation(String id) {
        if (id == null || id.isBlank()) {
            return;
        }
        if (bubbleMode) {
            openInFullApp(id, null);
            return;
        }
        if (!isAdded() || isStateSaved()) {
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        if (!com.nexachat.core.common.SafeNavigation.shouldAcceptRepeatAction(
                lastOpenConversationNavAtMs, now, OPEN_CONVERSATION_DEBOUNCE_MS)) {
            return;
        }
        NavController nav = safeNavController();
        if (nav == null || nav.getCurrentDestination() == null
                || nav.getCurrentDestination().getId() != R.id.chatFragment) {
            return;
        }
        String currentConversationId = getArguments() == null
                ? null : getArguments().getString(ARG_CONVERSATION_ID);
        if (id.equals(currentConversationId)) {
            return;
        }
        Bundle args = new Bundle(); args.putString(ARG_CONVERSATION_ID, id);
        try {
            nav.navigate(R.id.chatFragment, args);
            lastOpenConversationNavAtMs = now;
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            if (binding != null) {
                feedback.anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
        }
    }

    @Nullable private ChatMessage resolveOriginal(String id) {
        // `state` only receives LiveData emissions once the view lifecycle is
        // STARTED; a child sheet restored with this fragment resolves before
        // that, so the retained ViewModel value must lead.
        ChatViewModel.UiState current = viewModel == null ? null : viewModel.getUiState().getValue();
        return ChatBubbleRules.findActionMessage(
                current == null ? null : current.getMessages(), state.getMessages(), id);
    }

    /**
     * NavController lookup that never throws: bubble hosts mount this fragment
     * without a NavHostFragment, so findNavController would raise IllegalStateException.
     */
    @Nullable
    private NavController safeNavController() {
        if (bubbleMode || !isAdded()) {
            return null;
        }
        try {
            return NavHostFragment.findNavController(this);
        } catch (IllegalStateException noNavHost) {
            return null;
        }
    }

    /**
     * Bubble Mode has no nav graph, so deep targets (camera, short video) open the
     * full app window at the same conversation/clip instead of crashing.
     */
    private void openInFullApp(@Nullable String clipPostId) {
        openInFullApp(conversationId, clipPostId);
    }

    private void openInFullApp(String targetConversationId, @Nullable String clipPostId) {
        android.content.Context context = getContext();
        if (context == null) {
            return;
        }
        Intent intent = new Intent(context, com.nexachat.MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra(com.nexachat.core.ui.support.InternalLaunchHandoff.EXTRA_NONCE,
                com.nexachat.core.ui.support.InternalLaunchHandoff.prepare(
                        targetConversationId, clipPostId));
        if (targetConversationId != null && !targetConversationId.isBlank()) {
            intent.putExtra(com.nexachat.core.ui.activity.NexaHostActivity.EXTRA_OPEN_CONVERSATION_ID,
                    targetConversationId);
        }
        if (clipPostId != null && !clipPostId.isBlank()) {
            intent.putExtra(com.nexachat.core.ui.activity.NexaHostActivity.EXTRA_OPEN_CLIP_POST_ID,
                    clipPostId);
        }
        try {
            startActivity(intent);
        } catch (RuntimeException ignored) {
            feedback.showComposerSnackbar(R.string.error_generic);
        }
    }

    @Override public void onMessageTap(@NonNull String messageId) {
        if (searchOpen) {
            setSearchOpen(false);
            viewModel.jumpToMessage(messageId);
            return;
        }
        ChatMessage message = resolveOriginal(messageId);
        if (ChatBubbleRules.canDiscardRejectedAttachment(message)) {
            onMessageLongPress(messageId);
            return;
        }
        String clip = ShortVideoLinks.messagePostId(message);
        if (clip == null) return;
        if (bubbleMode) {
            openInFullApp(clip);
            return;
        }
        NavController nav = safeNavController();
        if (nav == null) {
            if (binding != null) {
                feedback.anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
            return;
        }
        Bundle args = new Bundle();
        args.putString(ShortVideoLinks.ARG_POST_ID, clip);
        com.nexachat.core.common.SafeNavigation.navigateIfAt(
                nav, R.id.chatFragment, R.id.shortVideoFragment, args, null);
    }
    @Override public void onMessageLongPress(@NonNull String messageId) {
        ChatMessage message = resolveOriginal(messageId); if (message == null) return;
        boolean groupAdmin = state.isGroup() && state.getCanPin();
        RecallWindowRules.DeleteAction deleteAction = RecallWindowRules.deleteAction(
                ChatBubbleRules.isMessageReplyable(message.getStatus()),
                message.isDeleted(),
                message.getMine(),
                groupAdmin,
                recallWindowConfig.mayGroupAdminRecallAfterWindow(),
                message.getCreatedAtEpochMs(),
                System.currentTimeMillis(),
                recallWindowConfig.getRecallWindowSeconds());
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(MessageActionSheetFragment.TAG) != null) {
            return;
        }
        MessageActionSheetFragment.newInstance(messageId, state.getCanPin(),
                        state.isPinned(messageId), starredIds.contains(messageId), deleteAction,
                        viewModel.isTranslated(messageId))
                .show(getChildFragmentManager(), MessageActionSheetFragment.TAG);
    }
    @Override public ChatMessage findActionMessage(@NonNull String messageId) { return resolveOriginal(messageId); }
    @Override public void reply(@NonNull ChatMessage value) { viewModel.setReplyTarget(value); }
    @Override public void edit(@NonNull ChatMessage value) { showEdit(value); }
    @Override public void delete(@NonNull ChatMessage value,
            @NonNull RecallWindowRules.DeleteAction action) {
        if (action == RecallWindowRules.DeleteAction.DELETE_FOR_ME) {
            viewModel.deleteMessageForMe(value.getId());
        } else {
            viewModel.deleteMessage(value.getId());
        }
    }
    @Override public void discardRejectedAttachment(@NonNull ChatMessage message) {
        if (binding != null && viewModel != null) viewModel.discardRejectedAttachment(message);
    }
    @Override public void react(@NonNull ChatMessage value, @NonNull String emoji) { viewModel.toggleReaction(value, emoji); }
    @Override public void pin(@NonNull ChatMessage value) { viewModel.togglePin(value); }
    @Override public void star(@NonNull ChatMessage value) { viewModel.toggleStar(value); }
    @Override public void report(@NonNull ChatMessage value) {
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(ReportSheetFragment.TAG) != null) {
            return;
        }
        String snapshot = value.isEncrypted() ? value.getContent() : null;
        ReportSheetFragment.forMessage(value.getId(), snapshot)
                .show(getChildFragmentManager(), ReportSheetFragment.TAG);
    }
    @Override public void onReportSent() {
        if (binding != null) {
            feedback.anchoredSnackbar(binding.getRoot(), R.string.report_sent_snackbar,
                    Snackbar.LENGTH_SHORT).show();
        }
    }
    @Override public void forward(@NonNull ChatMessage value) { showForward(value); }
    @Override public void translate(@NonNull ChatMessage value) { viewModel.translateMessage(value); }
    @Override public void showOriginal(@NonNull ChatMessage value) { viewModel.showOriginal(value); }
    @Override public void trackDialog(@NonNull AlertDialog dialog) { dialogTracker.track(dialog); }
    @Override public void onRetryTap(@NonNull String messageId) { viewModel.retryFailed(messageId); }
    @Override public void onReplyQuoteTap(@NonNull String replyToId) { viewModel.jumpToMessage(replyToId); }
    @Override public void onOpenMedia(@NonNull String messageId, @NonNull AttachmentDto attachment) {
        if (bubbleMode) {
            openInFullApp(null);
            return;
        }
        if (attachments != null) attachments.onOpenMedia(state.getMessages(), messageId, attachment);
    }

    @Override public void onOpenFile(@NonNull String messageId, @NonNull AttachmentDto attachment) {
        if (attachments != null) attachments.onOpenFile(messageId, attachment);
    }

    @Override public void onReactionTap(@NonNull String messageId, @NonNull String emoji) { ChatMessage message = resolveOriginal(messageId); if (message != null) viewModel.toggleReaction(message, emoji); }

    private void showEdit(ChatMessage message) {
        viewModel.beginEdit(message);
        if (composer != null) composer.dismissMentions();
        render();
        binding.composerBar.messageInput.requestFocus();
    }

    private void showForward(ChatMessage message) {
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(ForwardPickerSheet.TAG) != null) {
            return;
        }
        ForwardPickerSheet.newInstance(message.getId())
                .show(getChildFragmentManager(), ForwardPickerSheet.TAG);
    }

    @NonNull
    @Override public List<ConversationSummary> forwardTargets() {
        InboxUiState inbox = inboxViewModel.getUiState().getValue();
        return inbox == null ? Collections.emptyList() : inbox.getConversations();
    }
    @Override public void onForwardTarget(@NonNull String messageId, @NonNull String targetId) {
        viewModel.forwardMessage(messageId, targetId);
    }
    @Override public void onPickVisual() {
        try {
            visualPicker.launch(new PickVisualMediaRequest.Builder()
                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageAndVideo.INSTANCE)
                    .build());
        } catch (ActivityNotFoundException ignored) {
            feedback.showComposerSnackbar(R.string.error_attachment_open);
        }
    }
    @Override public void onPickCamera() {
        if (state != null && state.isE2eeEnabled()) {
            feedback.showComposerSnackbar(R.string.e2ee_composer_unsupported);
            return;
        }
        if (bubbleMode) {
            // No nav graph in the bubble host; capture in the full app window instead.
            openInFullApp(null);
            return;
        }
        NavController nav = safeNavController();
        if (nav == null) {
            feedback.showComposerSnackbar(R.string.error_generic);
            return;
        }
        Bundle args = new Bundle();
        args.putString(com.nexachat.feature.camera.ui.CameraCaptureFragment.ARG_RESULT_KEY,
                "chat_camera_result");
        args.putBoolean(com.nexachat.feature.camera.ui.CameraCaptureFragment.ARG_ALLOW_VIDEO, true);
        com.nexachat.core.common.SafeNavigation.navigateIfAt(
                nav, R.id.chatFragment, R.id.cameraCaptureFragment, args, null);
    }
    @Override public void onPickDocument() {
        try {
            documentPicker.launch(com.nexachat.data.repository.AttachmentRepository.UPLOAD_ALLOWED_MIMES);
        } catch (ActivityNotFoundException ignored) {
            feedback.showComposerSnackbar(R.string.error_attachment_open);
        }
    }
    @Override public void onPickLocation() {
        if (location != null) location.onPickLocation();
    }

    /** The picker chose a spot; the existing confirmation sheet owns the send. */
    @Override public void onPlacePicked(
            double latitude, double longitude, @Nullable String label) {
        if (location != null) location.onPlacePicked(latitude, longitude, label);
    }

    @Override public void onPickContact() {
        if (attachments != null) attachments.onPickContact();
    }

    @Override public void onShareLocationConfirmed(
            double latitude, double longitude, @Nullable String label) {
        viewModel.sendSharedContent(new SharedContent.Location(latitude, longitude, label));
    }
    @Override public void onShareContactConfirmed(@NonNull String name, @NonNull String phone) {
        viewModel.sendSharedContent(new SharedContent.Contact(name, phone));
    }

    @Override public void onShareLiveLocationRequested(
            double latitude, double longitude, long durationSeconds) {
        if (location != null) location.onShareLiveLocationRequested(latitude, longitude, durationSeconds);
    }

    @Override public void onOpenMap(@NonNull SharedContent.Location location, boolean encrypted) {
        if (this.location != null) this.location.onOpenMap(location, encrypted);
    }

    @Override public void onAddContact(@NonNull SharedContent.Contact contact) {
        if (attachments != null) attachments.onAddContact(contact);
    }

    @Override public void onMessageContact(@NonNull SharedContent.Contact contact) {
        if (attachments != null) attachments.onMessageContact(contact);
    }

    @Override public void onResume() {
        super.onResume();
        if (state != null) observeIncomingPhotos(state);
        if (!conversationId.isBlank()) {
            foregroundConversationTracker.onConversationResumed(conversationId);
            viewModel.onHostResumed();
            com.nexachat.call.service.CallNotifications.clearMissed(requireContext(), conversationId);
        }
        if (streakRequested && streakViewModel != null) {
            streakViewModel.loadConversation(conversationId, true);
        }
        viewModel.refreshKeysetNotice();
        viewModel.refreshPeerBlocked();
        // One coalesced metadata refetch per host resume; no per-keystroke slash network.
        if (botsViewModel != null) botsViewModel.onHostResume();
        refreshE2eePolicy();
        // Return to the chat: the header avatar/name re-binds from the Room-backed inbox row.
        // While STOMP is open that row is push-driven, so resume only refreshes the REST cache
        // when the socket is closed/reconnecting; the cadence keeps the 30 s fallback alive.
        if (inboxViewModel != null) {
            if (!viewModel.isRealtimeOpen()) {
                inboxViewModel.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
            }
            inboxPollingCadence.reset();
            inboxPollingCadence.onConnectionState(
                    viewModel.isRealtimeOpen(),
                    InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS,
                    RealtimePollingCadence.RECONCILE_INTERVAL_MS,
                    android.os.SystemClock.elapsedRealtime());
            schedulePeriodicInboxRefresh();
        }
        syncGroupCallPolling();
    }

    /** Schedules the next inbox fallback/reconcile tick using the STOMP-aware cadence. */
    private void schedulePeriodicInboxRefresh() {
        avatarRefreshHandler.removeCallbacks(periodicInboxRefresh);
        avatarRefreshHandler.postDelayed(periodicInboxRefresh,
                inboxPollingCadence.currentIntervalMs(
                        InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS,
                        RealtimePollingCadence.RECONCILE_INTERVAL_MS));
    }

    /**
     * STOMP connected -> the inbox row refreshes from push events and the periodic REST check
     * slows to a bounded reconcile; disconnected -> 30 s fallback. Reconnect refreshes once
     * immediately to catch up on rows missed during the outage.
     */
    private void onInboxRealtimeChanged(boolean connected) {
        if (inboxViewModel == null || binding == null || !isResumed()) {
            return;
        }
        RealtimePollingCadence.ConnectionStep step = inboxPollingCadence.onConnectionState(
                connected,
                InboxViewModel.PERIODIC_REFRESH_INTERVAL_MS,
                RealtimePollingCadence.RECONCILE_INTERVAL_MS,
                android.os.SystemClock.elapsedRealtime());
        if (!step.changed()) {
            return;
        }
        avatarRefreshHandler.removeCallbacks(periodicInboxRefresh);
        if (step.refreshNow()) {
            inboxViewModel.refreshIfStale(InboxViewModel.RESUME_REFRESH_MIN_INTERVAL_MS);
        }
        avatarRefreshHandler.postDelayed(periodicInboxRefresh, step.intervalMs());
    }

    private int windowWidthDp() {
        float density = getResources().getDisplayMetrics().density;
        int fromPixels = density > 0f
                ? Math.round(getResources().getDisplayMetrics().widthPixels / density)
                : 0;
        return ChatToolbarPolicy.resolvedWidthDp(
                getResources().getConfiguration().screenWidthDp, fromPixels);
    }

    @Override public void onPause() {
        if (botsViewModel != null) botsViewModel.onHostPause();
        if (voice != null && !requireActivity().isChangingConfigurations()) {
            // Backgrounding or answering a call must not leave tap-to-record running.
            voice.cancelForBackground();
        }
        avatarRefreshHandler.removeCallbacks(periodicInboxRefresh);
        stopGroupCallPolling();
        if (e2eePolicySub != null) {
            e2eePolicySub.dispose();
            e2eePolicySub = null;
        }
        foregroundConversationTracker.onConversationPaused(conversationId);
        if (streakRefresh != null && binding != null) binding.getRoot().removeCallbacks(streakRefresh);
        streakRefresh = null;
        if (viewModel != null) viewModel.flushComposerDraft();
        if (streakViewModel != null) streakViewModel.onScreenHidden();
        if (groupPhotos != null) groupPhotos.onHidden();
        super.onPause();
    }

    @Override public void onStop() {
        if (viewModel != null) viewModel.onHostStopped();
        super.onStop();
    }

    @Override public void onDestroyView() {
        avatarRefreshHandler.removeCallbacks(periodicInboxRefresh);
        stopGroupCallPolling();
        if (e2eePolicySub != null) {
            e2eePolicySub.dispose();
            e2eePolicySub = null;
        }
        groupCallStatus = null;
        groupCallBannerText = null;
        if (viewModel != null && !requireActivity().isChangingConfigurations()) {
            // Leaving the screen drops the glossary draft; a configuration change
            // keeps it so onViewCreated can restore the open editor.
            viewModel.closeGlossaryEditor();
        }
        dialogTracker.dismissAll();
        foregroundConversationTracker.onConversationPaused(conversationId);
        if (streakRefresh != null && binding != null) binding.getRoot().removeCallbacks(streakRefresh);
        streakRefresh = null;
        groupPhotos = null;
        streakRequested = false;
        lastActivitySignature = null;
        if (binding != null) {
            if (botCaretListener != null && binding.composerBar.messageInput.getViewTreeObserver().isAlive()) {
                binding.composerBar.messageInput.getViewTreeObserver().removeOnPreDrawListener(botCaretListener);
            }
            binding.botSlashList.setAdapter(null);
            getChildFragmentManager().clearFragmentResultListener(com.nexachat.feature.bot.ui.BotsBottomSheetFragment.RESULT);
            getChildFragmentManager().clearFragmentResult(com.nexachat.feature.bot.ui.BotsBottomSheetFragment.RESULT);
        }
        botCaretListener = null;
        slashAdapter = null;
        lastBotCaret = -1;
        lastBotVisibleHeight = -1;
        lastBotEligible = false;
        if (attachments != null) attachments.detach();
        if (location != null) location.detach();
        if (voice != null) voice.detach(requireActivity().isChangingConfigurations());
        if (composer != null) composer.detach();
        if (timeline != null) timeline.detach();
        if (feedback != null) feedback.detach();
        if (binding != null) binding.messageList.setAdapter(null);
        attachments = null;
        location = null;
        voice = null;
        composer = null;
        timeline = null;
        searchBackCallback = null;
        lastHeaderAvatarKey = null;
        lastRenderedState = null;
        adapter = null;
        binding = null;
        super.onDestroyView();
    }
}
