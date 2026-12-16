package com.nexachat.feature.chat;

import com.nexachat.feature.safety.SafetyWarningView;
import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.content.ActivityNotFoundException;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.text.Editable;
import android.text.Spannable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.OneShotPreDrawListener;
import androidx.lifecycle.LiveData;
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
import com.nexachat.feature.group.GroupPhotoViewModel;
import com.nexachat.call.CallLauncher;
import com.nexachat.call.core.CallMediaType;
import com.nexachat.core.common.PhoneNormalizer;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.core.storage.RecallWindowConfig;
import com.nexachat.core.ui.MessageUiRules;
import com.nexachat.core.ui.SnackbarDurations;
import com.nexachat.core.ui.components.DateSeparatorLabels;
import com.nexachat.core.ui.RecallWindowRules;
import com.nexachat.core.ui.AppPalette;
import com.nexachat.data.ChatColor;
import com.nexachat.data.ChatMessage;
import com.nexachat.data.ContactsRepository;
import com.nexachat.data.ConversationRepository;
import com.nexachat.data.ConversationSummary;
import com.nexachat.data.DeliveryStatus;
import com.nexachat.data.GroupMember;
import com.nexachat.data.SettingsRepository;
import com.nexachat.data.MessageJump;
import com.nexachat.databinding.FragmentChatBinding;
import com.nexachat.databinding.ItemPendingAttachmentBinding;
import com.nexachat.feature.auth.ApiErrorText;
import com.nexachat.feature.chat.sticker.StickerCatalog;
import com.nexachat.feature.chat.ui.MessageActionListener;
import com.nexachat.feature.chat.voice.VoiceRecorder;
import com.nexachat.feature.media.MediaViewerItem;
import com.bumptech.glide.Glide;
import java.io.File;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import com.nexachat.feature.chat.adapter.ChatActionImageButton;
import com.nexachat.feature.chat.adapter.MessageListAdapter;
import com.nexachat.feature.chat.adapter.MessageListItem;
import com.nexachat.feature.chat.adapter.MessageListMapper;
import com.nexachat.feature.ask.AskBottomSheetFragment;
import com.nexachat.feature.ask.AskCitationJump;
import com.nexachat.feature.feed.ShortVideoLinks;
import com.nexachat.feature.groupcall.GroupCallActivity;
import com.nexachat.feature.inbox.InboxUiState;
import com.nexachat.feature.inbox.InboxViewModel;
import com.nexachat.feature.inbox.ConversationPreferenceMenu;
import com.nexachat.feature.profile.AppSettingsViewModel;
import com.nexachat.feature.label.LabelDialogFragment;
import com.nexachat.feature.safety.ReportSheetFragment;
import com.nexachat.feature.scheduled.ScheduleSendSheet;
import com.nexachat.feature.scheduled.ScheduledMessage;
import com.nexachat.feature.scheduled.ScheduledMessageListSheet;
import com.nexachat.feature.scheduled.ScheduledMessageText;
import com.nexachat.feature.scheduled.ScheduledMessageUiState;
import com.nexachat.feature.scheduled.ScheduledMessagesViewModel;
import com.nexachat.feature.streak.StreakMilestoneSheet;
import com.nexachat.feature.streak.StreakReminderSheet;
import com.nexachat.feature.streak.StreakViewModel;
import com.nexachat.notification.ForegroundConversationTracker;
import com.nexachat.summary.SummaryResponse;
import com.nexachat.summary.SummaryScope;
import com.nexachat.summary.SummaryUiState;
import com.nexachat.summary.SummaryViewModel;
import com.nexachat.summary.UnreadBannerRule;
import dagger.hilt.android.AndroidEntryPoint;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import javax.inject.Inject;

/** View-based direct/group chat. The ViewModel remains the owner of message state and actions. */
@AndroidEntryPoint
public final class ChatFragment extends androidx.fragment.app.Fragment
        implements MessageActionListener,
        MessageActionSheetFragment.Host,
        MessageActionSheetFragment.Actions,
        ForwardPickerSheet.Host,
        AttachmentPickerSheet.Host,
        SharedContentSheet.Host,
        com.nexachat.feature.chat.map.LocationPickerDialog.Host,
        ReportSheetFragment.Host {
    @Inject ForegroundConversationTracker foregroundConversationTracker;
    @Inject com.nexachat.feature.chat.live.LiveLocationSender liveLocationSender;
    @Inject com.nexachat.feature.chat.live.LiveLocationTracker liveLocationTracker;
    @Inject ContactsRepository contactsRepository;
    @Inject ConversationRepository conversationRepository;
    @Inject SettingsRepository settingsRepository;
    @Inject com.nexachat.feature.chat.link.LinkPreviewRepository linkPreviewRepository;
    private static final String PREFS_VOICE_PERMISSION = "chat_voice_permission";
    private static final String KEY_RECORD_AUDIO_REQUESTED = "record_audio_requested";
    private static final String PREFS_LOCATION_PERMISSION = "chat_location_permission";
    private static final String KEY_LOCATION_REQUESTED = "location_requested";
    private static final String ARG_CONVERSATION_ID = "conversationId";
    private static final String ARG_BUBBLE_MODE = "bubbleMode";
    private static final String ARG_ASK_OPENER_ID = "askOpenerId";
    private static final String SAVED_CITATION_ID = "pendingCitationId";
    private static final String SAVED_CITATION_SEQ = "pendingCitationSeq";
    private static final long STREAK_REFRESH_DELAY_MS = 1500L;
    private static final String ARG_ARCHIVE_JUMP_MESSAGE_ID = "archiveJumpMessageId";
    private static final int MENU_ASK = 1;
    private static final int MENU_SUMMARY = 2;
    private static final int MENU_MUTE = 3;
    private static final int MENU_ARCHIVE = 4;
    private static final int MENU_SETTINGS = 5;
    private static final int MENU_SHARED_MEDIA = 6;
    private static final int MENU_GROUP_BOARD = 7;
    private static final int MENU_PIN = 8;
    private static final int MENU_ASSIGN_LABEL = 9;
    private static final int MENU_SEARCH = 10;
    private static final int MENU_INFO = 11;
    private static final int MENU_ENCRYPTION = 12;
    private static final int MENU_BLOCK_PEER = 13;
    private static final int MENU_UNBLOCK_PEER = 14;
    private static final int MENU_REPORT = 15;
    private static final int MENU_STARRED = 16;
    private static final int MENU_DISAPPEARING = 17;
    private static final int MENU_VIDEO_CALL = 18;
    private static final int MENU_SCHEDULED = 19;
    private static final int MENU_COLOR = 20;
    private static final int MENU_WALLPAPER = 21;
    private static final int MENU_GROUP_AVATAR = 22;
    private static final int MENU_REMOVE_LOCAL = 23;
    private static final int MENU_RESTORE_LOCAL = 24;
    private static final String SCHEDULE_SHEET_TAG = "schedule_send_sheet";
    private static final String SCHEDULED_LIST_TAG = "scheduled_list_sheet";
    private static final String SAVED_SEARCH_OPEN = "chat_search_open";
    private static final String SAVED_SEARCH_QUERY = "chat_search_query";
    private final com.nexachat.core.common.ViewDialogTracker dialogTracker =
            new com.nexachat.core.common.ViewDialogTracker();
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private FragmentChatBinding binding;
    private ChatViewModel viewModel;
    private InboxViewModel inboxViewModel;
    private SummaryViewModel summaryViewModel;
    private StreakViewModel streakViewModel;
    private GroupPhotoViewModel groupPhotos;
    private boolean streakRequested;
    @Nullable private String lastActivitySignature;
    @Nullable private Runnable streakRefresh;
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
    private String pulsingMessageId;
    @Nullable private ChatViewModel.CitationJumpResult pendingCitationFocus;
    @Nullable private ViewTreeObserver citationFocusObserver;
    private final Runnable citationFocusDeadline = this::finishPendingCitationOrRetry;
    // The first draw can run while the closing Ask sheet still owns window focus.
    // Finish as soon as the chat regains it, before opening the IME can recycle the row.
    private final ViewTreeObserver.OnWindowFocusChangeListener citationWindowFocus = hasFocus -> {
        if (hasFocus && binding != null && pendingCitationFocus != null) {
            focusAttachedCitation(binding.messageList, pendingCitationFocus);
        }
    };
    @Nullable private Snackbar jumpProgressSnackbar;
    private MentionDraft composerMentionDraft = MentionDraft.empty("");
    private MentionDraft.Query mentionQuery;
    private MentionSuggestionAdapter mentionAdapter;
    private List<GroupMember> groupMembers = List.of();
    private boolean groupMembersRequested;
    private int pinIndex;
    private boolean settingDraft;
    private boolean searchOpen;
    private boolean restoringSearchInput;
    @Nullable private Long unreadDividerLocalReadSeq;
    private boolean unreadDividerDismissed;
    private boolean unreadDividerWasVisible;
    private int cachedUnreadDividerAdapterPos = -1;
    private int cachedFirstUnreadAdapterPos = -1;
    private boolean locationFetchInFlight;
    @Nullable private android.os.CancellationSignal locationFetchSignal;
    private final ChatRowRenderInputs rowRenderInputs = new ChatRowRenderInputs();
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
                        if (binding == null) return;
                        boolean granted = grants != null && grants.containsValue(Boolean.TRUE);
                        ShareLocationPermissionHelper.ResultAction action =
                                ShareLocationPermissionHelper.resultAction(
                                        granted, locationRationaleShown(),
                                        locationPermissionRequested());
                        if (action == ShareLocationPermissionHelper.ResultAction.PROCEED) {
                            beginLocationFetch();
                            return;
                        }
                        showLocationPermissionSnackbar(
                                action == ShareLocationPermissionHelper.ResultAction.PERMANENT_DENIAL);
                    });
    private final ActivityResultLauncher<Intent> contactPicker =
            registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> {
                        if (result.getResultCode() == Activity.RESULT_OK
                                && result.getData() != null
                                && result.getData().getData() != null) {
                            handleContactPicked(result.getData().getData());
                        }
                    });
    private final ActivityResultLauncher<String> recordAudioPermissionLauncher =
            registerForActivityResult(
                    new ActivityResultContracts.RequestPermission(),
                    isGranted -> {
                        if (binding == null) return;
                        boolean granted = Boolean.TRUE.equals(isGranted);
                        boolean rationale = ActivityCompat.shouldShowRequestPermissionRationale(
                                requireActivity(), Manifest.permission.RECORD_AUDIO);
                        VoiceRecordPermissionHelper.ResultAction action =
                                VoiceRecordPermissionHelper.permissionResultAction(
                                        granted, rationale, recordAudioPermissionRequested());
                        if (action == VoiceRecordPermissionHelper.ResultAction.NONE) {
                            if (!VoiceRecordPermissionHelper.shouldBeginRecordingAfterPermissionGrant()) {
                                anchoredSnackbar(binding.getRoot(), R.string.voice_too_short,
                                        Snackbar.LENGTH_SHORT).show();
                            }
                            return;
                        }
                        showVoicePermissionSnackbar(
                                action == VoiceRecordPermissionHelper.ResultAction.PERMANENT_DENIAL_SNACKBAR);
                    });

    private final ActivityResultLauncher<PickVisualMediaRequest> groupAvatarPicker =
            registerForActivityResult(new ActivityResultContracts.PickVisualMedia(), uri -> {
                if (uri != null && viewModel != null) viewModel.updateGroupAvatar(uri);
            });

    private VoiceRecorder voiceRecorder;
    private final Handler recordingHandler = new Handler(Looper.getMainLooper());
    private Runnable recordingTimerRunnable;
    private float recordStartX;
    private boolean recordingCancelled;
    private boolean accessibleVoiceRecordingActive;
    private boolean voiceStartPending;
    private boolean voiceStopWhenStarted;
    private boolean voiceSendWhenStarted;
    private long voiceStartGeneration;

    public static ChatFragment newInstance(@NonNull String conversationId) {
        ChatFragment fragment = new ChatFragment();
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        fragment.setArguments(args);
        return fragment;
    }

    /** Embedded host mode used inside {@link com.nexachat.notification.ChatBubbleActivity}. */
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
        getParentFragmentManager().setFragmentResultListener(
                "groupPin:" + conversationId, getViewLifecycleOwner(), (key, result) -> {
                    String id = result.getString("messageId");
                    if (id != null && !id.isBlank()) viewModel.jumpToMessage(id);
                });
        getParentFragmentManager().setFragmentResultListener(
                "groupSearch:" + conversationId, getViewLifecycleOwner(),
                (key, result) -> setSearchOpen(true));
        bubbleMode = getArguments() != null && getArguments().getBoolean(ARG_BUBBLE_MODE, false);
        observeLiveLocationBanner();
        viewModel = new ViewModelProvider(this).get(ChatViewModel.class);
        // Fragment scope, not the activity store: a retained instance would keep the
        // previous account's user id and inbox rows across an account switch.
        inboxViewModel = new ViewModelProvider(this).get(InboxViewModel.class);
        summaryViewModel = new ViewModelProvider(this).get(SummaryViewModel.class);
        // Activity scope: shares the Profile screen's settings instance so a new
        // swatch propagates here the moment the user returns.
        settingsViewModel = new ViewModelProvider(requireActivity()).get(AppSettingsViewModel.class);
        // Fragment scope: the schedule sheet and the scheduled list sheet are
        // child fragments and share this store through requireParentFragment().
        scheduledViewModel = new ViewModelProvider(this).get(ScheduledMessagesViewModel.class);
        binding.loadingState.setLabel(getString(R.string.chat_loading_messages));
        configureList();
        configureMentionPicker();
        configureToolbar();
        configureComposer();
        configureStickerPanel();
        composerMentionDraft = viewModel.getMentionDraft();
        viewModel.getClipLinkToCopy().observe(getViewLifecycleOwner(), link -> {
            if (link == null) return;
            viewModel.onClipCopyPromptShown();
            anchoredSnackbar(binding.getRoot(), R.string.short_video_keep_draft, Snackbar.LENGTH_LONG)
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
        if (getChildFragmentManager().findFragmentByTag("summary_sheet")
                instanceof com.nexachat.feature.summary.SummaryBottomSheetFragment existingSheet) {
            attachSummaryListener(existingSheet);
        }
        if (getChildFragmentManager().findFragmentByTag("ask_sheet")
                instanceof AskBottomSheetFragment existingAskSheet) {
            attachAskListener(existingAskSheet);
        }
        inboxViewModel.refreshOnViewAttachment();
        InboxUiState initialInbox = inboxViewModel.getUiState().getValue();
        if (initialInbox != null) {
            captureUnreadDividerBaseline(initialInbox);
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
                viewModel.jumpToCitation(citationId, savedInstanceState.getLong(SAVED_CITATION_SEQ));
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
        if (pendingCitationFocus != null) {
            outState.putString(SAVED_CITATION_ID, pendingCitationFocus.messageId());
            Long seq = pendingCitationFocus.seq();
            if (seq != null) outState.putLong(SAVED_CITATION_SEQ, seq);
        }
    }

    private void configureList() {
        DateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());
        adapter = new MessageListAdapter(
                timeFormat, this::resolveOriginal, this, getViewLifecycleOwner(), this);
        adapter.setLinkPreviewRepository(linkPreviewRepository);
        adapter.setWallpaperActive(ChatWallpaperBinder.isWallpaperRendered(
                viewModel.getWallpaperState().getValue()));
        // A fresh adapter starts empty; the render memo must not claim the
        // current rows are already submitted.
        rowRenderInputs.invalidate();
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
                updateUnreadDividerReached(manager);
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
        binding.callButton.setOnClickListener(v -> startVoiceCall());
        binding.videoCallButton.setOnClickListener(v -> startVideoCall());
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

    private void startVoiceCall() {
        if (state == null) return;
        if (state.isGroup()) {
            GroupCallActivity.start(requireContext(), conversationId, false);
            return;
        }
        String peerId = state.getOtherUserId();
        if (peerId == null) {
            peerId = state.getMessages().stream()
                    .filter(m -> !m.getMine())
                    .map(ChatMessage::getSenderId)
                    .findFirst()
                    .orElse("");
        }
        CallLauncher.start(
                requireContext(),
                conversationId,
                peerId,
                state.getPeerName() == null ? "" : state.getPeerName());
    }

    private void startVideoCall() {
        if (state == null) return;
        if (state.isGroup()) {
            GroupCallActivity.start(requireContext(), conversationId, true);
            return;
        }
        String peerId = state.getOtherUserId();
        if (peerId == null) {
            peerId = state.getMessages().stream()
                    .filter(m -> !m.getMine())
                    .map(ChatMessage::getSenderId)
                    .findFirst()
                    .orElse("");
        }
        CallLauncher.start(
                requireContext(),
                conversationId,
                peerId,
                state.getPeerName() == null ? "" : state.getPeerName(),
                null,
                CallMediaType.VIDEO);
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

    @SuppressLint("ClickableViewAccessibility")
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
                            com.nexachat.feature.camera.CameraCaptureFragment.EXTRA_MEDIA_URI);
                    if (uriStr != null && viewModel != null) {
                        viewModel.sendAttachments(List.of(Uri.parse(uriStr)));
                    }
                });
        binding.composerBar.getRoot().addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> excludeAttachFromBackGesture());
        excludeAttachFromBackGesture();
        binding.composerBar.sendButton.setOnClickListener(v -> {
            if (!binding.composerBar.sendButton.isEnabled()) {
                return;
            }
            if (viewModel.isEditing()) {
                viewModel.submitEdit();
                binding.composerBar.sendButton.setEnabled(
                        !viewModel.currentEditDraft().getContent().isBlank());
            } else {
                binding.composerBar.sendButton.setEnabled(false);
                binding.composerBar.sendButton.announceForAccessibility(
                        getString(R.string.cd_sending));
                viewModel.send();
            }
        });
        // Long-press schedules the current draft instead of sending it now.
        binding.composerBar.sendButton.setOnLongClickListener(v -> {
            if (!binding.composerBar.sendButton.isEnabled() || viewModel.isEditing()) {
                // Consumed: an edit session has no scheduled-send path, and
                // returning false here would fire a plain send on release.
                return true;
            }
            openScheduleSend();
            return true;
        });
        binding.composerBar.messageInput.setOnEditorActionListener((text, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) { binding.composerBar.sendButton.performClick(); return true; }
            return false;
        });
        binding.composerBar.messageInput.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN
                    && event.getAction() == android.view.KeyEvent.ACTION_DOWN
                    && binding.mentionPicker.getVisibility() == View.VISIBLE
                    && mentionAdapter != null) {
                return mentionAdapter.focusFirst();
            }
            return false;
        });
        binding.composerBar.messageInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (binding == null) return;
                SafetyWarningView.bind(binding.composerBar.safetyWarning, s == null ? null : s.toString());
                if (settingDraft) return;
                boolean hasText = s != null && !s.toString().isBlank();
                updateComposerButtons(hasText || viewModel.isEditing());
                String value = s == null ? "" : s.toString();
                if (!viewModel.isEditing()) {
                    composerMentionDraft = composerMentionDraft.afterEdit(start, before, count, value);
                    viewModel.onComposerDraftChange(composerMentionDraft);
                    applyMentionSpans(binding.composerBar.messageInput, composerMentionDraft);
                } else {
                    MentionDraft next = viewModel.currentEditDraft().afterEdit(start, before, count, value);
                    viewModel.onEditDraftChange(next);
                    binding.composerBar.sendButton.setEnabled(!next.getContent().isBlank());
                    applyMentionSpans(binding.composerBar.messageInput, next);
                }
                updateMentionPicker(value, binding.composerBar.messageInput.getSelectionStart());
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        configureVoiceRecording();
    }

    /**
     * Zalo-style sticker panel above the composer: the sticker button toggles
     * it, the IME and the panel are mutually exclusive (opening the panel
     * closes the keyboard, focusing the input closes the panel), and picking
     * a sticker sends it as shared content while the panel stays open for
     * chained sending.
     */
    @Nullable private androidx.activity.OnBackPressedCallback stickerBackCallback;
    @Nullable private androidx.activity.OnBackPressedCallback searchBackCallback;

    private void configureStickerPanel() {
        searchBackCallback = new OnBackPressedCallback(searchOpen) {
            @Override
            public void handleOnBackPressed() {
                setSearchOpen(false);
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(
                getViewLifecycleOwner(), searchBackCallback);
        binding.stickerPanel.setPacks(StickerCatalog.packs());
        binding.stickerPanel.setOnStickerSelectedListener(sticker -> {
            if (binding == null) {
                return;
            }
            binding.stickerPanel.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            viewModel.sendSharedContent(sticker);
        });
        stickerBackCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                hideStickerPanel();
            }
        };
        requireActivity().getOnBackPressedDispatcher().addCallback(
                getViewLifecycleOwner(), stickerBackCallback);
        binding.composerBar.stickerButton.setOnClickListener(v -> toggleStickerPanel());
        binding.composerBar.messageInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                hideStickerPanel();
            }
        });
    }

    private void toggleStickerPanel() {
        if (binding == null) {
            return;
        }
        if (binding.stickerPanel.getVisibility() == View.VISIBLE) {
            hideStickerPanel();
        } else {
            showStickerPanel();
        }
    }

    private void showStickerPanel() {
        if (binding == null) {
            return;
        }
        binding.composerBar.messageInput.clearFocus();
        hideSoftKeyboard();
        binding.stickerPanel.setVisibility(View.VISIBLE);
        binding.composerBar.stickerButton.setSelected(true);
        if (stickerBackCallback != null) {
            stickerBackCallback.setEnabled(true);
        }
    }

    private void hideStickerPanel() {
        if (binding == null) {
            return;
        }
        binding.stickerPanel.setVisibility(View.GONE);
        binding.composerBar.stickerButton.setSelected(false);
        if (stickerBackCallback != null) {
            stickerBackCallback.setEnabled(false);
        }
    }

    /** Closes the IME so the sticker panel owns the space above the composer. */
    private void hideSoftKeyboard() {
        if (binding == null) {
            return;
        }
        androidx.core.view.WindowInsetsControllerCompat insetsController =
                androidx.core.view.WindowCompat.getInsetsController(
                        requireActivity().getWindow(), binding.composerBar.messageInput);
        if (insetsController != null) {
            insetsController.hide(androidx.core.view.WindowInsetsCompat.Type.ime());
        }
        InputMethodManager imm = (InputMethodManager) requireContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(binding.composerBar.messageInput.getWindowToken(), 0);
        }
    }

    /** Keeps the leftmost composer buttons out of the Android system back gesture edge. */
    private void excludeAttachFromBackGesture() {
        if (binding == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return;
        }
        View root = binding.composerBar.getRoot();
        View attach = binding.composerBar.attachButton;
        View sticker = binding.composerBar.stickerButton;
        if (root == null) {
            return;
        }
        java.util.List<Rect> exclusions = new java.util.ArrayList<>(2);
        if (sticker != null) {
            Rect stickerRect = new Rect();
            if (sticker.getGlobalVisibleRect(stickerRect)) {
                exclusions.add(stickerRect);
            }
        }
        if (attach != null) {
            Rect attachRect = new Rect();
            if (attach.getGlobalVisibleRect(attachRect)) {
                exclusions.add(attachRect);
            }
        }
        root.setSystemGestureExclusionRects(exclusions);
    }

    private void configureMentionPicker() {
        binding.mentionPicker.setLayoutManager(new LinearLayoutManager(requireContext()));
        mentionAdapter = new MentionSuggestionAdapter(this::insertMention);
        binding.mentionPicker.setAdapter(mentionAdapter);
        binding.mentionPicker.setNestedScrollingEnabled(false);
        binding.mentionPicker.setFocusable(false);
        binding.mentionPicker.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    private MentionDraft currentMentionDraft() {
        return viewModel.isEditing() ? viewModel.currentEditDraft() : composerMentionDraft;
    }

    private void updateMentionPicker(String text, int selectionStart) {
        if (binding == null || mentionAdapter == null || !state.isGroup()) {
            mentionQuery = null;
            if (binding != null) binding.mentionPicker.setVisibility(View.GONE);
            return;
        }
        mentionQuery = MentionDraft.findActiveQuery(text, selectionStart);
        if (mentionQuery == null) {
            mentionAdapter.submit(List.of());
            binding.mentionPicker.setVisibility(View.GONE);
            return;
        }
        InboxUiState inbox = inboxViewModel == null ? null : inboxViewModel.getUiState().getValue();
        List<MentionPickerRules.Suggestion> suggestions = MentionPickerRules.suggestions(
                true, groupMembers, inbox == null ? null : inbox.getCurrentUserId(),
                mentionQuery.getValue(), currentMentionDraft().getMentions(),
                currentMentionDraft().isMentionAll());
        mentionAdapter.submit(suggestions);
        binding.mentionPicker.setVisibility(suggestions.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void insertMention(MentionPickerRules.Suggestion suggestion) {
        if (binding == null || mentionQuery == null || suggestion == null) return;
        MentionDraft draft = currentMentionDraft();
        int total = draft.getMentions().size() + (draft.isMentionAll() ? 1 : 0);
        if (total >= MentionDraft.MAX_MENTIONS) {
            clearComposerAfterMentionLimit();
            return;
        }
        String text = binding.composerBar.messageInput.getText().toString();
        String token = suggestion.isAll() ? MentionDraft.ALL_TOKEN : "@" + suggestion.getDisplayName();
        String insertion = token + " ";
        String nextText = text.substring(0, mentionQuery.getStart()) + insertion
                + text.substring(mentionQuery.getEnd());
        MentionDraft next = draft.afterEdit(mentionQuery.getStart(),
                mentionQuery.getEnd() - mentionQuery.getStart(), insertion.length(), nextText);
        if (suggestion.isAll()) {
            next = next.withMentionAll(nextText, mentionQuery.getStart());
        } else {
            next = next.withMention(nextText, suggestion.getUserId(), mentionQuery.getStart(), token.length());
        }
        int cursor = mentionQuery.getStart() + insertion.length();
        mentionQuery = null;
        settingDraft = true;
        binding.composerBar.messageInput.setText(nextText);
        binding.composerBar.messageInput.setSelection(Math.min(cursor, nextText.length()));
        settingDraft = false;
        binding.composerBar.messageInput.requestFocus();
        if (!viewModel.isEditing()) {
            composerMentionDraft = next;
            viewModel.onComposerDraftChange(next);
        } else {
            viewModel.onEditDraftChange(next);
        }
        applyMentionSpans(binding.composerBar.messageInput, next);
        updateComposerButtons(true);
        updateMentionPicker(nextText, cursor);
    }

    private void clearComposerAfterMentionLimit() {
        mentionQuery = null;
        binding.mentionPicker.setVisibility(View.GONE);
        anchoredSnackbar(binding.getRoot(), R.string.mention_limit_exceeded, Snackbar.LENGTH_LONG).show();
    }

    private void applyMentionSpans(EditText input, MentionDraft draft) {
        Editable editable = input.getText();
        for (BackgroundColorSpan span : editable.getSpans(0, editable.length(), BackgroundColorSpan.class)) editable.removeSpan(span);
        for (ForegroundColorSpan span : editable.getSpans(0, editable.length(), ForegroundColorSpan.class)) editable.removeSpan(span);
        for (StyleSpan span : editable.getSpans(0, editable.length(), StyleSpan.class)) editable.removeSpan(span);
        int background = themeColor(com.google.android.material.R.attr.colorSecondaryContainer);
        int foreground = themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer);
        for (MessageMention mention : draft.getMentions()) {
            addMentionSpan(editable, mention.getOffset(), mention.getLength(), background, foreground);
        }
        if (draft.isMentionAll()) {
            addMentionSpan(editable, draft.getMentionAllOffset(), draft.getMentionAllLength(), background, foreground);
        }
    }

    private void addMentionSpan(Editable editable, int start, int length, int background, int foreground) {
        if (!MentionDraft.isValidRange(editable.toString(), start, length)) return;
        editable.setSpan(new BackgroundColorSpan(background), start, start + length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        editable.setSpan(new ForegroundColorSpan(foreground), start, start + length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        editable.setSpan(new StyleSpan(Typeface.BOLD), start, start + length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private int themeColor(int attribute) {
        android.util.TypedValue value = new android.util.TypedValue();
        if (requireContext().getTheme().resolveAttribute(attribute, value, true)) {
            if (value.resourceId != 0) return ContextCompat.getColor(requireContext(), value.resourceId);
            return value.data;
        }
        return ContextCompat.getColor(requireContext(), R.color.colorPrimary);
    }

    /** Keep the input stable as the draft grows. All shortcuts also live under Add. */
    private void updateComposerShortcuts(boolean composing) {
        // The HUD is hidden before the recorder finishes stopping on release.
        boolean recording = binding.composerBar.recordingOverlay.getVisibility() == View.VISIBLE;
        boolean tools = !recording && !viewModel.isEditing();
        int width = windowWidthDp();
        boolean compact = composing || width < 380
                || getResources().getConfiguration().fontScale >= 1.3f;
        binding.composerBar.attachButton.setVisibility(tools ? View.VISIBLE : View.GONE);
        // Give the text field at least 200dp on typical phones. Camera remains under Add.
        binding.composerBar.cameraButton.setVisibility(tools && !compact && width >= 432 ? View.VISIBLE : View.GONE);
        binding.composerBar.stickerButton.setVisibility(tools && !compact ? View.VISIBLE : View.GONE);
    }

    @Override
    public void onPickSticker() {
        if (binding != null && !viewModel.isEditing()) toggleStickerPanel();
    }

    private void updateComposerButtons(boolean showSend) {
        if (binding == null) return;
        updateComposerShortcuts(showSend);
        binding.composerBar.sendButton.setVisibility(showSend ? View.VISIBLE : View.GONE);
        binding.composerBar.sendButton.setEnabled(showSend);
        binding.composerBar.micButton.setVisibility(showSend ? View.GONE : View.VISIBLE);
        if (showSend) {
            ChatComposerEditPresentation.applySendButton(
                    binding.composerBar.sendButton, viewModel.isEditing());
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private void configureVoiceRecording() {
        voiceRecorder = viewModel.getOrCreateVoiceRecorder(requireContext());
        ChatActionImageButton micButton = binding.composerBar.micButton;
        micButton.setOnClickListener(v -> handleAccessibleMicClick());
        micButton.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    if (state.isE2eeEnabled()) {
                        e2eeMediaUnsupported();
                        return true;
                    }
                    if (!ensureRecordAudioPermission()) {
                        return false;
                    }
                    recordStartX = event.getRawX();
                    recordingCancelled = false;
                    accessibleVoiceRecordingActive = false;
                    resetAccessibleVoiceRecordingUi();
                    if (!beginVoiceRecording(v)) {
                        // Consume the tap so it cannot fall through to the accessible
                        // click path and retry silently; the hint explains the gesture.
                        showQuickTapHint();
                        return true;
                    }
                    return true;

                case MotionEvent.ACTION_MOVE:
                    // voiceStartPending first: isRecording() is synchronized
                    // on the recorder and would block while start() runs.
                    if (voiceRecorder == null || (!voiceStartPending && !voiceRecorder.isRecording())) {
                        return false;
                    }
                    float deltaX = recordStartX - event.getRawX();
                    float thresholdPx = 80 * getResources().getDisplayMetrics().density;
                    if (deltaX > thresholdPx) {
                        if (!recordingCancelled) {
                            recordingCancelled = true;
                            binding.composerBar.recordingCancelLabel.setText(R.string.voice_release_to_cancel);
                            binding.composerBar.recordingCancelLabel.setTextColor(
                                    ContextCompat.getColor(requireContext(), R.color.error_red));
                        }
                    } else {
                        if (recordingCancelled) {
                            recordingCancelled = false;
                            binding.composerBar.recordingCancelLabel.setText(R.string.voice_slide_to_cancel);
                            binding.composerBar.recordingCancelLabel.setTextColor(
                                    ContextCompat.getColor(requireContext(), R.color.text_secondary_light));
                        }
                    }
                    return true;

                case MotionEvent.ACTION_UP:
                    if (voiceStartPending) {
                        voiceStopWhenStarted = true;
                        if (!recordingCancelled) {
                            // A plain release inside the start window matches the
                            // old too-short path: still cancelled, hint intact.
                            showComposerSnackbar(R.string.voice_too_short);
                        }
                        recordingCancelled = true;
                        return true;
                    }
                    finishVoiceRecording(recordingCancelled, false);
                    return true;

                case MotionEvent.ACTION_CANCEL:
                    if (!v.isAttachedToWindow()
                            || (getActivity() != null
                                    && getActivity().isChangingConfigurations())) {
                        // Teardown cancels the held touch before the view dies;
                        // keep the ViewModel-owned capture running so the new
                        // view reattaches the HUD in tap-controlled mode.
                        viewModel.setVoiceRetainedForConfigChange(true);
                        return true;
                    }
                    if (voiceStartPending) {
                        voiceStopWhenStarted = true;
                        return true;
                    }
                    finishVoiceRecording(true, false);
                    return true;
            }
            return false;
        });
        if (viewModel.isVoiceRetainedForConfigChange()) {
            // The retained flag only releases once an active capture is
            // confirmed; a start still in-flight on the executor must keep it
            // so the completion runnable does not cancel the recording.
            maybeResumeVoiceRecording(micButton, 0);
        }
    }

    @Nullable private Runnable voiceResumePoll;

    private void maybeResumeVoiceRecording(@NonNull ChatActionImageButton micButton, int attempt) {
        voiceResumePoll = null;
        if (binding == null || !isAdded() || !viewModel.isVoiceRetainedForConfigChange()) {
            return;
        }
        if (viewModel.isVoiceRecordingActive()) {
            viewModel.setVoiceRetainedForConfigChange(false);
            resumeVoiceRecordingAfterConfigChange(micButton);
            return;
        }
        if (attempt < 10) {
            // start() can still be mid-prepare on the start executor.
            voiceResumePoll = () -> maybeResumeVoiceRecording(micButton, attempt + 1);
            recordingHandler.postDelayed(voiceResumePoll, 250);
        } else {
            // The recorder never came up; drop it instead of holding the mic.
            viewModel.setVoiceRetainedForConfigChange(false);
            viewModel.releaseVoiceRecorder();
            voiceRecorder = null;
        }
    }

    /**
     * The recorder survived view recreation; the held touch was cancelled by
     * the config change, so the HUD comes back in the tap-controlled
     * (accessible) mode: tap the mic to send, accessibility action cancels.
     */
    private void resumeVoiceRecordingAfterConfigChange(@NonNull ChatActionImageButton micButton) {
        voiceRecorder = viewModel.getVoiceRecorder();
        recordingCancelled = false;
        voiceStartPending = false;
        voiceStopWhenStarted = false;
        voiceSendWhenStarted = false;
        accessibleVoiceRecordingActive = true;
        showVoiceRecordingOverlay();
        binding.composerBar.recordingCancelLabel.setText(R.string.voice_recording_active_hint);
        binding.composerBar.recordingCancelLabel.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.text_secondary_light));
        micButton.setAccessibleVoiceRecording(true,
                () -> finishVoiceRecording(true, true));
        scheduleRecordingTimer();
        announceVoiceRecordingState(R.string.cd_record_voice);
    }

    private void e2eeMediaUnsupported() {
        anchoredSnackbar(binding.getRoot(), R.string.e2ee_composer_unsupported,
                Snackbar.LENGTH_SHORT).show();
    }

    private void handleAccessibleMicClick() {
        if (state.isE2eeEnabled()) {
            e2eeMediaUnsupported();
            return;
        }
        // voiceStartPending first: isRecording() is synchronized on the
        // recorder and would block while start() runs off the main thread.
        if (voiceRecorder != null && (voiceStartPending || voiceRecorder.isRecording())) {
            if (voiceStartPending) {
                voiceSendWhenStarted = true;
            } else {
                finishVoiceRecording(false, true);
            }
            announceVoiceRecordingState(R.string.cd_send);
            return;
        }
        if (!ensureRecordAudioPermission()) {
            return;
        }
        recordingCancelled = false;
        accessibleVoiceRecordingActive = true;
        if (!beginVoiceRecording(binding.composerBar.micButton)) {
            accessibleVoiceRecordingActive = false;
            resetAccessibleVoiceRecordingUi();
            return;
        }
        binding.composerBar.micButton.setAccessibleVoiceRecording(true, () -> {
            // voiceStartPending first: isRecording() is synchronized on the
            // recorder and would block while start() runs off the main thread.
            if (voiceStartPending) {
                voiceStopWhenStarted = true;
                announceVoiceRecordingState(R.string.voice_release_to_cancel);
                return;
            }
            if (voiceRecorder != null && voiceRecorder.isRecording()) {
                finishVoiceRecording(true, true);
                announceVoiceRecordingState(R.string.voice_release_to_cancel);
            }
        });
        announceVoiceRecordingState(R.string.cd_record_voice);
    }

    private boolean ensureRecordAudioPermission() {
        boolean granted = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
        boolean rationale = ActivityCompat.shouldShowRequestPermissionRationale(
                requireActivity(), Manifest.permission.RECORD_AUDIO);
        VoiceRecordPermissionHelper.TapAction action = VoiceRecordPermissionHelper.tapAction(
                granted, rationale, recordAudioPermissionRequested());
        if (action == VoiceRecordPermissionHelper.TapAction.PROCEED) {
            return true;
        }
        if (action == VoiceRecordPermissionHelper.TapAction.SHOW_RATIONALE) {
            showMicRationaleThenRequest();
        } else if (action == VoiceRecordPermissionHelper.TapAction.REQUEST_PERMISSION) {
            launchRecordAudioRequest();
        } else if (action == VoiceRecordPermissionHelper.TapAction.OPEN_SETTINGS) {
            showVoicePermissionSnackbar(true);
        }
        return false;
    }

    private void launchRecordAudioRequest() {
        markRecordAudioRequested();
        recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO);
    }

    private void showMicRationaleThenRequest() {
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.voice_mic_rationale)
                .setPositiveButton(R.string.call_permission_continue,
                        (dialog, which) -> launchRecordAudioRequest())
                .setNegativeButton(R.string.call_permission_cancel, null)
                .show());
    }

    private void showVoicePermissionSnackbar(boolean offerSettings) {
        if (binding == null || !isAdded()) return;
        if (offerSettings) {
            // Permanent denial: a fading snackbar reads as a dead mic button, so
            // show a persistent dialog that routes to app settings instead.
            dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.voice_permission_required)
                    .setPositiveButton(R.string.action_open_app_settings,
                            (dialog, which) -> openAppSettings())
                    .setNegativeButton(R.string.action_cancel, null)
                    .show());
            return;
        }
        anchoredSnackbar(binding.getRoot(), R.string.voice_permission_required,
                Snackbar.LENGTH_LONG).show();
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + requireContext().getPackageName())));
        } catch (ActivityNotFoundException ignored) {
            // No system handler; the snackbar already explained the requirement.
        }
    }

    private boolean recordAudioPermissionRequested() {
        return requireContext().getSharedPreferences(PREFS_VOICE_PERMISSION, android.content.Context.MODE_PRIVATE)
                .getBoolean(KEY_RECORD_AUDIO_REQUESTED, false);
    }

    private void markRecordAudioRequested() {
        requireContext().getSharedPreferences(PREFS_VOICE_PERMISSION, android.content.Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_RECORD_AUDIO_REQUESTED, true).apply();
    }

    private boolean ensureLocationPermission() {
        boolean granted = ContextCompat.checkSelfPermission(
                requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(
                        requireContext(), Manifest.permission.ACCESS_FINE_LOCATION)
                        == PackageManager.PERMISSION_GRANTED;
        ShareLocationPermissionHelper.TapAction action =
                ShareLocationPermissionHelper.tapAction(
                        granted, locationRationaleShown(), locationPermissionRequested());
        if (action == ShareLocationPermissionHelper.TapAction.PROCEED) {
            return true;
        }
        if (action == ShareLocationPermissionHelper.TapAction.SHOW_RATIONALE) {
            showLocationRationaleThenRequest();
        } else if (action == ShareLocationPermissionHelper.TapAction.REQUEST_PERMISSION) {
            launchLocationRequest();
        } else if (action == ShareLocationPermissionHelper.TapAction.OPEN_SETTINGS) {
            showLocationPermissionSnackbar(true);
        }
        return false;
    }

    private boolean locationRationaleShown() {
        return ActivityCompat.shouldShowRequestPermissionRationale(
                requireActivity(), Manifest.permission.ACCESS_FINE_LOCATION)
                || ActivityCompat.shouldShowRequestPermissionRationale(
                        requireActivity(), Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    private void launchLocationRequest() {
        markLocationRequested();
        locationPermissionLauncher.launch(new String[] {
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION});
    }

    private void showLocationRationaleThenRequest() {
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setMessage(R.string.location_permission_rationale)
                .setPositiveButton(R.string.call_permission_continue,
                        (dialog, which) -> launchLocationRequest())
                .setNegativeButton(R.string.call_permission_cancel, null)
                .show());
    }

    private void showLocationPermissionSnackbar(boolean offerSettings) {
        if (binding == null || !isAdded()) return;
        if (offerSettings) {
            // Permanent denial, same treatment as the mic flow: a dialog
            // routes to app settings instead of a fading snackbar.
            dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                    .setMessage(R.string.location_permission_required)
                    .setPositiveButton(R.string.action_open_app_settings,
                            (dialog, which) -> openAppSettings())
                    .setNegativeButton(R.string.action_cancel, null)
                    .show());
            return;
        }
        anchoredSnackbar(binding.getRoot(), R.string.location_permission_required,
                Snackbar.LENGTH_LONG).show();
    }

    private void beginLocationFetch() {
        if (!isAdded() || locationFetchInFlight) return;
        locationFetchInFlight = true;
        if (locationFetchSignal != null) {
            locationFetchSignal.cancel();
        }
        locationFetchSignal = new android.os.CancellationSignal();
        android.os.CancellationSignal activeSignal = locationFetchSignal;
        if (binding != null) {
            anchoredSnackbar(binding.getRoot(), R.string.location_fetching, Snackbar.LENGTH_SHORT).show();
        }
        CurrentLocationFetcher.fetch(requireContext(), (location, status) -> {
            if (locationFetchSignal == activeSignal) {
                locationFetchInFlight = false;
                locationFetchSignal = null;
            }
            if (!isAdded() || binding == null || getChildFragmentManager().isStateSaved()) {
                return;
            }
            switch (status) {
                case OK -> {
                    if (location != null && getChildFragmentManager()
                            .findFragmentByTag(SharedContentSheet.TAG) == null) {
                        SharedContentSheet.forLocation(
                                        location.getLatitude(), location.getLongitude(),
                                        null, state != null && state.isE2eeEnabled())
                                .show(getChildFragmentManager(), SharedContentSheet.TAG);
                    }
                }
                case DISABLED -> anchoredSnackbar(binding.getRoot(),
                                R.string.location_disabled, Snackbar.LENGTH_LONG)
                        .setAction(R.string.action_open_app_settings,
                                v -> openLocationSettings())
                        .show();
                default -> anchoredSnackbar(binding.getRoot(),
                                R.string.location_unavailable, Snackbar.LENGTH_LONG)
                        .show();
            }
        }, activeSignal);
    }

    private void openLocationSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
        } catch (ActivityNotFoundException ignored) {
            openAppSettings();
        }
    }

    private void handleContactPicked(@NonNull Uri contactUri) {
        String name = null;
        String number = null;
        String[] projection = {
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER};
        try (Cursor cursor = requireContext().getContentResolver()
                .query(contactUri, projection, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0);
                number = cursor.getString(1);
            }
        } catch (RuntimeException ignored) {
            // Provider revoked the one-row grant or returned a broken row.
        }
        if (binding == null || !isAdded()) {
            return;
        }
        if (number == null || number.isBlank()) {
            anchoredSnackbar(binding.getRoot(), R.string.contact_pick_error,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        String phone = PhoneNormalizer.toE164(number);
        if (!SharedContent.isE164(phone)) {
            anchoredSnackbar(binding.getRoot(), R.string.contact_invalid_phone,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        String displayName = SharedContent.sanitizeText(name);
        if (displayName.isEmpty()) {
            displayName = phone;
        }
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(SharedContentSheet.TAG) != null) {
            return;
        }
        SharedContentSheet.forContact(displayName, phone)
                .show(getChildFragmentManager(), SharedContentSheet.TAG);
    }

    private boolean locationPermissionRequested() {
        return requireContext().getSharedPreferences(PREFS_LOCATION_PERMISSION, android.content.Context.MODE_PRIVATE)
                .getBoolean(KEY_LOCATION_REQUESTED, false);
    }

    private void markLocationRequested() {
        requireContext().getSharedPreferences(PREFS_LOCATION_PERMISSION, android.content.Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_LOCATION_REQUESTED, true).apply();
    }

    private boolean beginVoiceRecording(@NonNull View source) {
        if (voiceRecorder == null) {
            voiceRecorder = viewModel.getOrCreateVoiceRecorder(requireContext());
        }
        // MediaRecorder prepare()/start() can block for seconds on slow
        // devices; run it off the main thread so ACTION_DOWN cannot ANR.
        if (voiceStartPending || voiceRecorder.isRecording()) {
            return false;
        }
        voiceStartPending = true;
        voiceStopWhenStarted = false;
        voiceSendWhenStarted = false;
        source.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        showVoiceRecordingOverlay();
        final VoiceRecorder recorder = voiceRecorder;
        final long startGeneration = ++voiceStartGeneration;
        voiceStartExecutor().execute(() -> {
            boolean started = recorder.start();
            recordingHandler.post(() -> {
                if (VoiceStartCompletionRules.isStale(startGeneration, voiceStartGeneration)) {
                    // A newer attempt or teardown owns the voice flags now;
                    // this completion's only job is to not leak the recorder.
                    if (started) {
                        recorder.cancel();
                    }
                    return;
                }
                voiceStartPending = false;
                if (binding == null) {
                    // View gone mid-start: cancel unless the recorder was
                    // retained for a configuration change; the next view
                    // re-attaches the HUD to the live capture.
                    if (started && !viewModel.isVoiceRetainedForConfigChange()) {
                        recorder.cancel();
                    }
                    return;
                }
                if (!started) {
                    restoreComposerAfterRecording();
                    resetAccessibleVoiceRecordingUi();
                    // The old synchronous failure surfaced the same hint; a
                    // silent return would just flash the recording overlay.
                    showQuickTapHint();
                    return;
                }
                scheduleRecordingTimer();
                if (voiceStopWhenStarted) {
                    finishVoiceRecording(true, false);
                } else if (voiceSendWhenStarted) {
                    finishVoiceRecording(false, true);
                }
            });
        });
        return true;
    }

    private void showQuickTapHint() {
        showComposerSnackbar(VoiceTapFeedbackRules.quickTapHintMessageId());
    }

    /** Anchored feedback for composer-scoped events (voice, attachment open). */
    /** The glossary editor is a dialog, so its error is anchored to the dialog's own content. */
    private void showGlossaryError(@NonNull AlertDialog editor) {
        View content = editor.isShowing() ? editor.findViewById(android.R.id.content) : null;
        if (content != null) {
            Snackbar.make(content, R.string.translation_error_generic, Snackbar.LENGTH_SHORT).show();
        } else {
            showComposerSnackbar(R.string.translation_error_generic);
        }
    }

    private void showComposerSnackbar(int messageId) {
        if (binding == null || !isAdded()) {
            return;
        }
        anchoredSnackbar(binding.getRoot(), messageId, Snackbar.LENGTH_SHORT)
                .show();
    }


    /**
     * Anchors to the scroll-down FAB while it is shown and to the composer bar
     * otherwise, so the action row is never covered by the floating button.
     */
    private Snackbar anchoredSnackbar(View host, int messageId, int length) {
        return anchoredSnackbar(host, getString(messageId), length);
    }

    private Snackbar anchoredSnackbar(View host, CharSequence message, int length) {
        Snackbar bar = Snackbar.make(host, message, length);
        if (binding.scrollDownFab.getVisibility() == View.VISIBLE) {
            bar.setAnchorView(binding.scrollDownFab);
        } else {
            bar.setAnchorView(binding.composerBar.getRoot());
        }
        return bar;
    }

    private ExecutorService voiceStartExecutor() {
        return viewModel.voiceStartExecutor();
    }

    private void showVoiceRecordingOverlay() {
        binding.composerBar.attachButton.setVisibility(View.GONE);
        binding.composerBar.cameraButton.setVisibility(View.GONE);
        binding.composerBar.stickerButton.setVisibility(View.GONE);
        binding.composerBar.messageInput.setVisibility(View.GONE);
        binding.composerBar.recordingOverlay.setVisibility(View.VISIBLE);
        binding.composerBar.recordingDuration.setText(R.string.voice_recording_duration_zero);
        binding.composerBar.recordingCancelLabel.setText(R.string.voice_slide_to_cancel);
        binding.composerBar.recordingCancelLabel.setTextColor(
                ContextCompat.getColor(requireContext(), R.color.text_secondary_light));
    }

    private void scheduleRecordingTimer() {
        recordingTimerRunnable = new Runnable() {
            @Override
            public void run() {
                if (voiceRecorder != null && voiceRecorder.isRecording()) {
                    long durationSec = voiceRecorder.getDurationMs() / 1000;
                    long minutes = durationSec / 60;
                    long seconds = durationSec % 60;
                    if (binding != null) {
                        binding.composerBar.recordingDuration.setText(
                                String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds));
                        binding.composerBar.recordingDot.setAlpha(
                                binding.composerBar.recordingDot.getAlpha() == 1f ? 0.3f : 1f);
                    }
                    recordingHandler.postDelayed(this, 500);
                }
            }
        };
        recordingHandler.postDelayed(recordingTimerRunnable, 500);
    }

    private void finishVoiceRecording(boolean cancel, boolean fromAccessibleControl) {
        if (recordingTimerRunnable != null) {
            recordingHandler.removeCallbacks(recordingTimerRunnable);
            recordingTimerRunnable = null;
        }
        restoreComposerAfterRecording();
        if (voiceRecorder == null) {
            resetAccessibleVoiceRecordingUi();
            return;
        }
        if (cancel) {
            voiceRecorder.cancel();
        } else if (VoiceTapFeedbackRules.finishWithoutRecordingIsQuiet(
                voiceRecorder.isRecording())) {
            resetAccessibleVoiceRecordingUi();
            return;
        } else {
            long durationMs = voiceRecorder.getDurationMs();
            File audioFile = voiceRecorder.stop();
            if (durationMs < 1000L || audioFile == null) {
                if (audioFile != null && audioFile.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    audioFile.delete();
                }
                showComposerSnackbar(R.string.voice_too_short);
            } else {
                Uri voiceUri = FileProvider.getUriForFile(
                        requireContext(),
                        requireContext().getPackageName() + ".fileprovider",
                        audioFile);
                viewModel.sendAttachments(Collections.singletonList(voiceUri), durationMs);
            }
        }
        if (fromAccessibleControl || accessibleVoiceRecordingActive) {
            resetAccessibleVoiceRecordingUi();
        }
    }

    private void resetAccessibleVoiceRecordingUi() {
        accessibleVoiceRecordingActive = false;
        if (binding != null) {
            binding.composerBar.micButton.setAccessibleVoiceRecording(false, null);
        }
    }

    private void announceVoiceRecordingState(int messageId) {
        if (binding == null) {
            return;
        }
        binding.composerBar.micButton.announceForAccessibility(getString(messageId));
    }

    private void restoreComposerAfterRecording() {
        if (binding == null) return;
        binding.composerBar.recordingOverlay.setVisibility(View.GONE);
        updateComposerShortcuts(binding.composerBar.messageInput.length() > 0);
        binding.composerBar.messageInput.setVisibility(View.VISIBLE);
        binding.composerBar.recordingDot.setAlpha(1f);
    }

    private void observeViewModel() {
        viewModel.getRecallWindowConfig().observe(getViewLifecycleOwner(), config -> {
            if (config != null) recallWindowConfig = config;
        });
        viewModel.getWallpaperState().observe(getViewLifecycleOwner(), this::renderChatWallpaper);
        viewModel.getUiState().observe(getViewLifecycleOwner(), next -> {
            if (next != null) {
                state = next;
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
                if (current != null) submitMessages(current.getMessages());
            }
        });
        viewModel.getPeerBlocked().observe(getViewLifecycleOwner(), next -> {
            peerBlocked = Boolean.TRUE.equals(next);
            renderPeerBlockBanner();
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
        viewModel.getGroupMembers().observe(getViewLifecycleOwner(), next -> {
            groupMembers = next == null ? List.of() : next;
            if (adapter != null) adapter.setGroupMembers(groupMembers);
            renderSubtitle();
            if (binding != null) updateMentionPicker(
                    binding.composerBar.messageInput.getText().toString(),
                    binding.composerBar.messageInput.getSelectionStart());
        });
        viewModel.getJumpTargets().observe(getViewLifecycleOwner(), raw -> {
            String id = raw == null ? null : raw.consume();
            if (id != null) {
                cancelPendingCitationFocus();
                jumpToLoadedMessage(id);
            }
        });
        viewModel.getCitationJumps().observe(getViewLifecycleOwner(), raw -> {
            ChatViewModel.CitationJumpResult jump = raw == null ? null : raw.consume();
            if (jump != null) {
                renderCitationJump(jump);
            }
        });
        viewModel.getJumpInFlight().observe(getViewLifecycleOwner(), inFlight -> {
            if (Boolean.TRUE.equals(inFlight)) {
                showJumpProgress();
            } else {
                hideJumpProgress();
            }
        });
        viewModel.getActionEvents().observe(getViewLifecycleOwner(), raw -> {
            ChatActionEvent event = raw == null ? null : raw.consume();
            if (event instanceof ChatActionEvent.MessageEdited) render();
            if (event instanceof ChatActionEvent.MessageForwarded forwarded) {
                anchoredSnackbar(binding.getRoot(), R.string.forwarded_snackbar, Snackbar.LENGTH_LONG)
                        .setAction(R.string.action_view, v -> openConversation(forwarded.getTargetConversationId()))
                        .show();
            }
            if (event instanceof ChatActionEvent.PreferenceChanged changed) {
                if (changed.getKind() == ChatActionEvent.PreferenceChanged.Kind.ARCHIVED
                        && leaveChatForArchivedConversation()) {
                    return;
                }
                Snackbar snackbar = anchoredSnackbar(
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
                if (adapter != null) adapter.setCurrentUserId(next.getCurrentUserId());
                applyConversationColor();
                renderUnread(next);
                captureUnreadDividerBaseline(next);
                if (binding != null) updateMentionPicker(
                        binding.composerBar.messageInput.getText().toString(),
                        binding.composerBar.messageInput.getSelectionStart());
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
                    anchoredSnackbar(binding.getRoot(), R.string.media_save_failed, Snackbar.LENGTH_SHORT).show();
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
        String peerTitle = state.getPeerName() == null ? getString(R.string.chat_title) : state.getPeerName();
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
        if (!searchOpen) submitMessages(state.getMessages());
        settingDraft = true;
        ChatEditSession editing = viewModel.currentEditSession();
        String input = editing == null ? state.getInput() : editing.getDraft().getContent();
        if (!String.valueOf(binding.composerBar.messageInput.getText()).contentEquals(input)) binding.composerBar.messageInput.setText(input);
        settingDraft = false;
        MentionDraft visibleDraft = editing == null
                ? viewModel.getMentionDraft() : editing.getDraft();
        if (editing == null && visibleDraft.getContent().equals(input)) composerMentionDraft = visibleDraft;
        applyMentionSpans(binding.composerBar.messageInput, editing == null
                ? composerMentionDraft : editing.getDraft());
        updateMentionPicker(input, binding.composerBar.messageInput.getSelectionStart());
        applyE2eeChrome();
        applyDisappearingChrome();
        boolean hasText = input != null && !input.isBlank();
        updateComposerButtons(hasText || editing != null);
    }

    /**
     * Applies the encrypted-conversation chrome: header lock, encrypted-input
     * hint, and dimmed media buttons (their tap handlers show the unsupported
     * snackbar instead of launching pickers).
     */
    private void applyE2eeChrome() {
        boolean e2ee = state.isE2eeEnabled();
        binding.e2eeLock.setVisibility(
                e2ee && BuildConfig.E2EE_SETTINGS_UI_ENABLED ? View.VISIBLE : View.GONE);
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
        binding.emptyState.setVisibility(ChatEmptyPolicy.showEmpty(state.isLoading(), hasError, hasMessages)
                ? View.VISIBLE : View.GONE);
        binding.loadingState.setVisibility(ChatEmptyPolicy.showLoading(state.isLoading(), hasError, hasMessages)
                ? View.VISIBLE : View.GONE);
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
        View.OnClickListener open = group ? v -> openGroupInfo() : v -> openPeerProfile();
        binding.chatToolbar.setOnClickListener(open);
        binding.chatToolbar.setClickable(true);
        // The toolbar's own name, so the clickable group header reads its
        // title for TalkBack and the flat sweep dump alike (#254): the title
        // child alone is invisible to a dump that flags the click target.
        binding.chatToolbar.setContentDescription(group ? peerTitle : null);
        // TalkBack says "double-tap to open group info" instead of a bare "double-tap to activate".
        if (group) {
            androidx.core.view.ViewCompat.replaceAccessibilityAction(binding.chatToolbar,
                    androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                    getString(R.string.cd_group_info), (view, args) -> {
                        openGroupInfo();
                        return true;
                    });
        } else {
            androidx.core.view.ViewCompat.removeAccessibilityAction(binding.chatToolbar,
                    android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK.getId());
        }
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
        if (peerId == null || peerId.isBlank() || !isAdded()) {
            return;
        }
        com.nexachat.feature.feed.AuthorProfileSheetFragment.newInstance(
                        peerId,
                        state.getPeerName(),
                        state.getPeerAvatar(),
                        false,
                        false)
                .show(getParentFragmentManager(),
                        com.nexachat.feature.feed.AuthorProfileSheetFragment.TAG);
    }

    private void openGroupInfo() {
        if (binding == null) return;
        try {
            NavController nav = NavHostFragment.findNavController(this);
            androidx.navigation.NavDestination current = nav.getCurrentDestination();
            if (current == null || current.getId() != R.id.chatFragment) return;
            Bundle args = new Bundle();
            args.putString(ARG_CONVERSATION_ID, conversationId);
            nav.navigate(R.id.groupDetailFragment, args);
        } catch (IllegalStateException ignored) {
            anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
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
            List<String> names = viewModel.typingNames();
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
            ChatInteractionsViews.bindReplyBanner(root, getString(R.string.action_edit) + ": " + SharedContentUi.previewText(requireContext(), editing.getOriginalContent()), () -> { viewModel.cancelEdit(); mentionQuery = null; render(); });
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
        List<com.nexachat.feature.media.PendingAttachment> pending = state.getPendingAttachments();
        binding.pendingAttachments.removeAllViews();
        if (pending.isEmpty()) {
            binding.pendingAttachments.setVisibility(View.GONE);
            return;
        }
        LayoutInflater inflater = LayoutInflater.from(requireContext());
        for (com.nexachat.feature.media.PendingAttachment item : pending) {
            ItemPendingAttachmentBinding row = ItemPendingAttachmentBinding.inflate(
                    inflater, binding.pendingAttachments, false);
            String attachmentLabel = item.getDisplayName() != null
                    ? item.getDisplayName()
                    : item.getType();
            String mime = item.getMimeType();
            boolean isVisual = com.nexachat.core.network.dto.MessageDto.TYPE_IMAGE.equals(item.getType())
                    || com.nexachat.core.network.dto.MessageDto.TYPE_VIDEO.equals(item.getType())
                    || (mime != null && (mime.startsWith("image/") || mime.startsWith("video/")));
            if (isVisual) {
                row.pendingThumb.setImageTintList(null);
                Glide.with(this).load(item.getUri()).centerCrop().into(row.pendingThumb);
            } else {
                int icon = com.nexachat.core.network.dto.MessageDto.TYPE_AUDIO.equals(item.getType())
                        ? R.drawable.ic_mic : R.drawable.ic_description;
                row.pendingThumb.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
                row.pendingThumb.setImageTintList(android.content.res.ColorStateList.valueOf(
                        com.google.android.material.color.MaterialColors.getColor(
                                row.pendingThumb, com.google.android.material.R.attr.colorOnSurfaceVariant)));
                row.pendingThumb.setImageResource(icon);
            }
            if (item.getState() == com.nexachat.feature.media.PendingAttachment.PendingState.FAILED) {
                int reasonRes = item.getError() != null
                        ? ChatErrorIds.messageId(item.getError())
                        : R.string.error_generic;
                row.pendingName.setText(getString(R.string.a11y_attachment_pending_failed,
                        attachmentLabel, getString(reasonRes)));
                row.pendingProgress.setVisibility(View.GONE);
                row.pendingPercent.setVisibility(View.GONE);
            } else {
                row.pendingName.setText(attachmentLabel);
                int pct = Math.max(0, Math.min(100, Math.round(item.getProgress() * 100f)));
                row.pendingProgress.setVisibility(View.VISIBLE);
                if (pct > 0) {
                    row.pendingProgress.setIndeterminate(false);
                    row.pendingProgress.setProgressCompat(pct, true);
                    row.pendingPercent.setText(getString(R.string.attachment_upload_progress_pct, pct));
                    row.pendingPercent.setVisibility(View.VISIBLE);
                } else {
                    row.pendingProgress.setIndeterminate(true);
                    row.pendingPercent.setVisibility(View.GONE);
                }
            }
            boolean canRetry = ChatViewModel.canRetryPendingAttachment(item);
            row.pendingRetry.setVisibility(canRetry ? View.VISIBLE : View.GONE);
            row.pendingRetry.setOnClickListener(v -> viewModel.retryPendingAttachment(item.getLocalId()));
            row.pendingRemove.setOnClickListener(v -> viewModel.removePendingAttachment(item.getLocalId()));
            binding.pendingAttachments.addView(row.getRoot());
        }
        binding.pendingAttachments.setVisibility(View.VISIBLE);
    }

    private void renderUnread(InboxUiState inbox) {
        ConversationSummary row = inbox.getConversations().stream().filter(c -> conversationId.equals(c.getId())).findFirst().orElse(null);
        int unread = row == null ? 0 : row.getUnreadCount();
        boolean e2ee = ChatMenuPolicy.e2ee(row, state != null && state.isE2eeEnabled());
        if (UnreadBannerRule.shouldShow(unread, null, e2ee)) {
            binding.unreadBanner.setVisibility(View.VISIBLE);
            binding.unreadBanner.bind(unread, this::showSummary,
                    () -> binding.unreadBanner.setVisibility(View.GONE));
        } else {
            binding.unreadBanner.setVisibility(View.GONE);
        }
    }

    private void submitMessages(List<ChatMessage> messages) {
        LinearLayoutManager manager = (LinearLayoutManager) binding.messageList.getLayoutManager();
        int oldCount = adapter.getItemCount();
        boolean wasAtBottom = manager == null || oldCount == 0 || manager.findLastVisibleItemPosition() >= oldCount - 3;
        String anchorId = null;
        int anchorOffset = 0;
        if (manager != null && oldCount > 0) {
            int anchor = manager.findFirstVisibleItemPosition();
            View anchorView = manager.findViewByPosition(anchor);
            if (anchor >= 0 && anchor < oldCount && anchorView != null) {
                anchorId = adapter.getCurrentList().get(anchor).getStableId();
                anchorOffset = manager.getDecoratedTop(anchorView) - binding.messageList.getPaddingTop();
            }
        }
        long effectivePeerReadSeq = state != null && state.isShowSeen() ? state.getPeerReadSeq() : 0L;
        long localReadSeq = resolveUnreadDividerLocalReadSeq();
        int unreadBeforeIndex = -1;
        int unreadCount = 0;
        if (localReadSeq >= 0L) {
            unreadCount = UnreadDividerRule.countUnreadIncoming(messages, localReadSeq);
            unreadBeforeIndex = UnreadDividerRule.indexOfFirstUnread(messages, localReadSeq);
        }
        ConversationSummary inboxRow = currentConversation();
        int inboxUnread = inboxRow == null ? 0 : inboxRow.getUnreadCount();
        boolean firstUnreadVisible = isFirstUnreadVisible(messages, localReadSeq, manager, oldCount);
        boolean showDivider = localReadSeq >= 0L
                && UnreadDividerRule.shouldShowDivider(
                        unreadCount, unreadDividerDismissed, firstUnreadVisible, inboxUnread);
        int dividerIndex = showDivider ? unreadBeforeIndex : -1;
        int dividerCount = showDivider ? unreadCount : 0;
        long nowEpochMs = System.currentTimeMillis();
        if (!rowRenderInputs.requiresRebuild(
                messages,
                state.isGroup(),
                effectivePeerReadSeq,
                state.getPeerDeliveredSeq(),
                pulsingMessageId,
                dividerIndex,
                dividerCount,
                starredIds,
                nowEpochMs)) {
            return;
        }
        List<MessageListItem> rows = MessageListMapper.buildDisplayItems(
                messages,
                state.isGroup(),
                effectivePeerReadSeq,
                state.getPeerDeliveredSeq(),
                pulsingMessageId,
                new DateSeparatorLabels(getString(R.string.time_today), getString(R.string.time_yesterday)),
                nowEpochMs,
                dividerIndex,
                dividerCount,
                starredIds);
        cacheUnreadDividerAdapterPositions(rows, messages, localReadSeq);
        String stableAnchor = anchorId;
        int stableAnchorOffset = anchorOffset;
        boolean dividerShown = showDivider;
        adapter.submitList(rows, () -> {
            if (binding == null || rows.isEmpty()) return;
            // A pending jump owns the scroll position: re-rendering for the
            // pulse highlight must not yank the list back under it.
            if (wasAtBottom && pulsingMessageId == null)
                binding.messageList.scrollToPosition(rows.size() - 1);
            else if (stableAnchor != null && pulsingMessageId == null) {
                for (int i = 0; i < rows.size(); i++) if (stableAnchor.equals(rows.get(i).getStableId())) {
                    manager.scrollToPositionWithOffset(i, stableAnchorOffset);
                    break;
                }
            }
            LinearLayoutManager layoutManager = (LinearLayoutManager) binding.messageList.getLayoutManager();
            if (dividerShown && wasAtBottom) {
                binding.messageList.post(() -> {
                    if (binding == null || unreadDividerDismissed) return;
                    if (isFirstUnreadVisible(messages, localReadSeq, layoutManager, adapter.getItemCount())) {
                        submitMessages(messages);
                        return;
                    }
                    updateUnreadDividerReached(layoutManager);
                });
            } else {
                updateUnreadDividerReached(layoutManager);
            }
            scrollToPendingCitation();
        });
    }

    private void captureUnreadDividerBaseline(@NonNull InboxUiState inbox) {
        if (unreadDividerLocalReadSeq != null) {
            return;
        }
        ConversationSummary row = null;
        for (ConversationSummary candidate : inbox.getConversations()) {
            if (conversationId.equals(candidate.getId())) {
                row = candidate;
                break;
            }
        }
        long watermark = computeUnreadDividerWatermark(row);
        if (watermark <= 0L) {
            return;
        }
        unreadDividerLocalReadSeq = watermark;
    }

    private long computeUnreadDividerWatermark(@Nullable ConversationSummary row) {
        long inboxSeq = row != null ? row.getMyLastReadSeq() : viewModel.peekMyLastReadSeq();
        Long snapshot = viewModel.getUnreadDividerReadSnapshot();
        if (snapshot != null) {
            inboxSeq = Math.max(inboxSeq, snapshot);
        }
        long memorySeq = viewModel.peekLocalReadSeq();
        List<ChatMessage> messages = state == null ? List.of() : state.getMessages();
        boolean hasMoreOlder = state != null && state.getHasMore();
        return UnreadDividerRule.resolveReadWatermark(inboxSeq, memorySeq, messages, hasMoreOlder);
    }

    private long resolveUnreadDividerLocalReadSeq() {
        if (unreadDividerLocalReadSeq != null) {
            return unreadDividerLocalReadSeq;
        }
        long watermark = computeUnreadDividerWatermark(currentConversation());
        if (watermark > 0L) {
            unreadDividerLocalReadSeq = watermark;
            return watermark;
        }
        return -1L;
    }

    private boolean isFirstUnreadVisible(
            @NonNull List<ChatMessage> messages,
            long localReadSeq,
            @Nullable LinearLayoutManager manager,
            int previousItemCount
    ) {
        if (manager == null || previousItemCount <= 0 || localReadSeq < 0L || adapter == null) {
            return false;
        }
        int firstVisible = manager.findFirstVisibleItemPosition();
        int lastVisible = manager.findLastVisibleItemPosition();
        if (firstVisible < 0 || lastVisible < 0) {
            return false;
        }
        List<MessageListItem> current = adapter.getCurrentList();
        for (int i = firstVisible; i <= lastVisible && i < current.size(); i++) {
            MessageListItem item = current.get(i);
            if (item.getKind() == MessageListItem.Kind.MESSAGE
                    && UnreadDividerRule.countsAsUnread(item.getMessage(), localReadSeq)) {
                return true;
            }
        }
        return false;
    }

    private void updateUnreadDividerReached(@Nullable LinearLayoutManager manager) {
        if (unreadDividerDismissed || unreadDividerLocalReadSeq == null || manager == null || binding == null) {
            return;
        }
        int dividerPos = cachedUnreadDividerAdapterPos;
        if (dividerPos < 0) {
            return;
        }
        int firstVisible = manager.findFirstVisibleItemPosition();
        int lastVisible = manager.findLastVisibleItemPosition();
        if (UnreadDividerRule.isDividerAdapterPositionVisible(dividerPos, firstVisible, lastVisible)) {
            unreadDividerWasVisible = true;
            return;
        }
        if (UnreadDividerRule.shouldDismissDivider(
                dividerPos, firstVisible, lastVisible, unreadDividerWasVisible)) {
            unreadDividerDismissed = true;
            submitMessages(state.getMessages());
        }
    }

    private void cacheUnreadDividerAdapterPositions(
            @NonNull List<MessageListItem> rows,
            @NonNull List<ChatMessage> messages,
            long localReadSeq
    ) {
        cachedUnreadDividerAdapterPos = -1;
        cachedFirstUnreadAdapterPos = -1;
        for (int i = 0; i < rows.size(); i++) {
            MessageListItem row = rows.get(i);
            if (row.getKind() == MessageListItem.Kind.UNREAD_DIVIDER) {
                cachedUnreadDividerAdapterPos = i;
            } else if (row.getKind() == MessageListItem.Kind.MESSAGE
                    && cachedFirstUnreadAdapterPos < 0
                    && UnreadDividerRule.countsAsUnread(row.getMessage(), localReadSeq)) {
                cachedFirstUnreadAdapterPos = i;
            }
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
            clearSearchPresentation();
            submitMessages(state.getMessages());
            renderConversationState();
        }
    }

    private void clearSearchPresentation() {
        binding.chatError.setVisibility(View.GONE);
        binding.emptyState.setVisibility(View.GONE);
        binding.errorState.setVisibility(View.GONE);
        binding.loadingState.setVisibility(View.GONE);
        binding.loadingState.setLabel(getString(R.string.chat_loading_messages));
    }

    private void renderSearchResults() {
        if (!searchOpen || binding == null) return;
        List<ChatMessage> results = searchState.getResults();
        String trimmedQuery = searchState.getQuery().trim();
        boolean queryReady = trimmedQuery.length() >= ChatViewModel.MIN_SEARCH_CHARS;
        boolean loading = searchState.isLoading();
        boolean hasError = searchState.getError() != null;
        boolean hasResults = !results.isEmpty();
        boolean showLoading = queryReady && loading && !hasResults;
        boolean showEmpty = queryReady && !loading && !hasError && !hasResults;
        boolean showError = queryReady && hasError && !hasResults;

        binding.loadingState.setVisibility(showLoading ? View.VISIBLE : View.GONE);
        if (showLoading) {
            binding.loadingState.setLabel(getString(R.string.ask_loading));
        } else if (!searchOpen) {
            binding.loadingState.setLabel(null);
        }

        binding.emptyState.setVisibility(showEmpty ? View.VISIBLE : View.GONE);
        if (showEmpty) {
            binding.emptyState.setTitle(getString(R.string.search_in_chat_no_results));
            binding.emptyState.setMessage(getString(R.string.search_in_chat_empty_hint));
            binding.emptyState.clearAction();
        }

        binding.errorState.setVisibility(showError ? View.VISIBLE : View.GONE);
        binding.chatError.setVisibility(View.GONE);
        if (showError) {
            binding.errorState.setMessage(getString(R.string.search_in_chat_error));
            String retryQuery = searchState.getQuery();
            binding.errorState.setOnRetry(
                    retryQuery.trim().length() >= ChatViewModel.MIN_SEARCH_CHARS
                            ? () -> viewModel.search(retryQuery)
                            : null);
        }

        List<MessageListItem> rows = new ArrayList<>();
        for (ChatMessage message : results) rows.add(MessageListItem.message(message,
                com.nexachat.core.ui.components.MessageGroupPosition.SINGLE, false, false, false));
        adapter.submitList(rows);
        // The adapter no longer holds the memoed rows; restoring them must not
        // be skipped as a duplicate render.
        rowRenderInputs.invalidate();
        binding.messageList.setVisibility(showLoading || showEmpty || showError ? View.GONE : View.VISIBLE);
    }

    /**
     * Transient progress while a citation or quote target outside the loaded window is
     * paged in: without it the sheet just vanishes and the chat sits silent until the
     * success pulse lands. Dismissed as soon as the jump resolves one way or the other.
     */
    private void showJumpProgress() {
        if (binding == null || jumpProgressSnackbar != null) {
            return;
        }
        jumpProgressSnackbar = anchoredSnackbar(
                binding.getRoot(), R.string.chat_opening_message, Snackbar.LENGTH_INDEFINITE);
        jumpProgressSnackbar.show();
    }

    private void hideJumpProgress() {
        if (jumpProgressSnackbar != null) {
            jumpProgressSnackbar.dismiss();
            jumpProgressSnackbar = null;
        }
    }

    private void jumpToLoadedMessage(String messageId) {
        jumpToLoadedMessage(messageId, 0);
    }

    private void jumpToLoadedMessage(String messageId, int attempt) {
        if (binding == null || adapter == null) return;
        if (attempt > 5) {
            clearMessagePulse(messageId);
            return;
        }
        List<MessageListItem> items = new ArrayList<>();
        for (int i = 0; i < adapter.getItemCount(); i++) items.add(adapter.getCurrentList().get(i));
        for (int i = 0; i < items.size(); i++) {
            ChatMessage item = items.get(i).getMessage();
            if (item != null && item.getId().equals(messageId)) {
                pulsingMessageId = messageId;
                submitMessages(state.getMessages());
                binding.messageList.post(() -> {
                    if (binding == null || adapter == null) return;
                    for (int index = 0; index < adapter.getItemCount(); index++) {
                        ChatMessage candidate = adapter.getCurrentList().get(index).getMessage();
                        if (candidate != null && candidate.getId().equals(messageId)) { binding.messageList.smoothScrollToPosition(index); break; }
                    }
                });
                binding.messageList.postDelayed(() -> {
                    clearMessagePulse(messageId);
                }, 1200L);
                return;
            }
        }
        pulsingMessageId = messageId;
        submitMessages(state.getMessages());
        binding.messageList.post(() -> jumpToLoadedMessage(messageId, attempt + 1));
    }

    private void renderCitationJump(@NonNull ChatViewModel.CitationJumpResult jump) {
        if (binding == null) return;
        cancelPendingCitationFocus();
        if (jump.result() != MessageJump.Found.INSTANCE) {
            showCitationJumpFeedback(jump, jump.result() == MessageJump.NotFound.INSTANCE);
            return;
        }
        ChatMessage knownSource = resolveOriginal(jump.messageId());
        if (knownSource != null && knownSource.isDeleted()) {
            showCitationJumpFeedback(jump, true);
            return;
        }
        pendingCitationFocus = jump;
        pulsingMessageId = jump.messageId();
        citationFocusObserver = binding.messageList.getViewTreeObserver();
        citationFocusObserver.addOnWindowFocusChangeListener(citationWindowFocus);
        binding.messageList.postDelayed(citationFocusDeadline, 2500L);
        if (searchOpen) {
            setSearchOpen(false);
        } else {
            submitMessages(state.getMessages());
        }
        scrollToPendingCitation();
    }

    private void scrollToPendingCitation() {
        if (binding == null || adapter == null || pendingCitationFocus == null || searchOpen) return;
        ChatViewModel.CitationJumpResult jump = pendingCitationFocus;
        int position = citationPosition(jump.messageId());
        if (position == RecyclerView.NO_POSITION || finishIfCitationWasRecalled(position, jump)) return;
        RecyclerView list = binding.messageList;
        if (!(list.getLayoutManager() instanceof LinearLayoutManager manager)) return;

        list.stopScroll();
        // Leave a little context above the source. Removing the pulse can regroup
        // adjacent bubbles and otherwise push the first line under the toolbar.
        int viewport = Math.max(0, list.getHeight() - list.getPaddingTop() - list.getPaddingBottom());
        int contextOffset = Math.min(viewport / 6, Math.round(72 * list.getResources().getDisplayMetrics().density));
        manager.scrollToPositionWithOffset(position, contextOffset);
        OneShotPreDrawListener.add(list, () -> focusAttachedCitation(list, jump));
    }

    private int citationPosition(String messageId) {
        List<MessageListItem> items = adapter.getCurrentList();
        for (int index = 0; index < items.size(); index++) {
            ChatMessage message = items.get(index).getMessage();
            if (message != null && messageId.equals(message.getId())) return index;
        }
        return RecyclerView.NO_POSITION;
    }

    private boolean focusAttachedCitation(@NonNull RecyclerView list,
            @NonNull ChatViewModel.CitationJumpResult jump) {
        if (binding == null || binding.messageList != list || adapter == null
                || pendingCitationFocus != jump || searchOpen || !list.hasWindowFocus()) return false;
        int position = citationPosition(jump.messageId());
        if (position == RecyclerView.NO_POSITION) return false;
        if (finishIfCitationWasRecalled(position, jump)) return true;
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(position);
        if (holder == null || !holder.itemView.isShown() || !focusChatView(holder.itemView)) return false;
        clearPendingCitationFocus();
        list.postDelayed(() -> {
            if (binding != null && binding.messageList == list) clearMessagePulse(jump.messageId());
        }, 1200L);
        return true;
    }

    private boolean finishIfCitationWasRecalled(int position,
            @NonNull ChatViewModel.CitationJumpResult jump) {
        ChatMessage source = adapter.getCurrentList().get(position).getMessage();
        ChatMessage latest = resolveOriginal(jump.messageId());
        // Room retains the tombstone for timeline continuity, so paging can still report Found.
        if ((source == null || !source.isDeleted()) && (latest == null || !latest.isDeleted())) return false;
        cancelPendingCitationFocus();
        showCitationJumpFeedback(jump, true);
        return true;
    }

    private void clearPendingCitationFocus() {
        if (binding != null) binding.messageList.removeCallbacks(citationFocusDeadline);
        // After detachment the list can already return a different observer.
        ViewTreeObserver observer = citationFocusObserver;
        citationFocusObserver = null;
        if (observer != null && observer.isAlive()) {
            observer.removeOnWindowFocusChangeListener(citationWindowFocus);
        }
        pendingCitationFocus = null;
    }

    private void cancelPendingCitationFocus() {
        ChatViewModel.CitationJumpResult jump = pendingCitationFocus;
        clearPendingCitationFocus();
        if (jump != null) clearMessagePulse(jump.messageId());
    }

    private void finishPendingCitationOrRetry() {
        ChatViewModel.CitationJumpResult jump = pendingCitationFocus;
        if (binding != null && jump != null && !focusAttachedCitation(binding.messageList, jump)) {
            clearPendingCitationFocus();
            clearMessagePulse(jump.messageId());
            if (!searchOpen) showCitationJumpFeedback(jump, false);
        }
    }

    private void clearMessagePulse(String messageId) {
        if (!messageId.equals(pulsingMessageId)) return;
        pulsingMessageId = null;
        if (binding != null && adapter != null && !searchOpen) submitMessages(state.getMessages());
    }

    private void showCitationJumpFeedback(@NonNull ChatViewModel.CitationJumpResult jump,
            boolean unavailable) {
        if (binding == null) return;
        Snackbar feedback = anchoredSnackbar(binding.getRoot(),
                unavailable ? R.string.ask_source_unavailable : R.string.ask_source_load_failed,
                Snackbar.LENGTH_LONG);
        if (!unavailable) {
            feedback.setAction(R.string.action_retry,
                    view -> viewModel.jumpToCitation(jump.messageId(), jump.seq()));
        }
        feedback.show();
    }

    private static boolean focusChatView(@NonNull View view) {
        AccessibilityManager accessibility = view.getContext().getSystemService(AccessibilityManager.class);
        if (accessibility != null && accessibility.isTouchExplorationEnabled()) {
            return view.isAccessibilityFocused() || view.performAccessibilityAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS.getId(), null);
        }
        return view.isInTouchMode() || view.requestFocus();
    }

    private void showMoreOptions() {
        ConversationSummary conversation = currentConversation();
        ChatMenuPolicy.Flags flags = ChatMenuPolicy.resolve(
                conversation,
                state != null && state.isGroup(),
                state != null && state.isConversationPinned(),
                state != null && state.isE2eeEnabled(),
                System.currentTimeMillis());
        List<CharSequence> labels = new ArrayList<>();
        List<Integer> actions = new ArrayList<>();
        float fontScale = getResources().getConfiguration().fontScale;
        if (ChatToolbarPolicy.videoCallInOverflow(windowWidthDp(), fontScale)) {
            labels.add(getString(R.string.cd_video_call));
            actions.add(MENU_VIDEO_CALL);
        }
        if (chatAccountId() != null) {
            labels.add(getString(R.string.chat_color_local));
            actions.add(MENU_COLOR);
        }
        labels.add(getString(R.string.wallpaper_section_title));
        actions.add(MENU_WALLPAPER);
        if (flags.group && state.isGroup() && state.getCanPin()) {
            labels.add(getString(R.string.group_change_avatar));
            actions.add(MENU_GROUP_AVATAR);
        }
        if (!flags.e2ee) {
            labels.add(getString(R.string.chat_ask_ai));
            actions.add(MENU_ASK);
        }
        if (!flags.e2ee && ChatToolbarPolicy.summaryAvailable()) {
            labels.add(getString(R.string.summary_overflow_action));
            actions.add(MENU_SUMMARY);
        }
        if (ChatToolbarPolicy.searchAvailable()) {
            labels.add(getString(R.string.cd_search_in_chat));
            actions.add(MENU_SEARCH);
        }
        if (!flags.group && BuildConfig.E2EE_SETTINGS_UI_ENABLED) {
            labels.add(getString(R.string.e2ee_menu_title));
            actions.add(MENU_ENCRYPTION);
        }
        if (ChatToolbarPolicy.infoAvailable(flags.group)) {
            labels.add(getString(R.string.cd_group_info));
            actions.add(MENU_INFO);
        }
        if (!flags.group || (state != null && state.getCanPin())) {
            labels.add(getString(R.string.disappearing_menu_title));
            actions.add(MENU_DISAPPEARING);
        }
        labels.add(getString(flags.muted ? R.string.unmute : R.string.mute_menu_title));
        actions.add(MENU_MUTE);
        labels.add(getString(flags.archived ? R.string.conversation_unarchive : R.string.conversation_archive));
        actions.add(MENU_ARCHIVE);
        String accountId = chatAccountId();
        if (accountId != null && conversation != null && !bubbleMode) {
            boolean removed = settingsRepository.hiddenFromLocalInbox(
                    accountId, conversationId, conversation.getLastMessageSeq());
            labels.add(getString(removed ? R.string.chat_restore_local : R.string.chat_remove_local));
            actions.add(removed ? MENU_RESTORE_LOCAL : MENU_REMOVE_LOCAL);
        }
        labels.add(getString(ChatMenuPolicy.pinLabelRes(flags)));
        actions.add(MENU_PIN);
        labels.add(getString(R.string.conversation_settings_title));
        actions.add(MENU_SETTINGS);
        labels.add(getString(R.string.label_assign_menu));
        actions.add(MENU_ASSIGN_LABEL);
        labels.add(getString(R.string.archive_title));
        actions.add(MENU_SHARED_MEDIA);
        labels.add(getString(R.string.starred_messages_title));
        actions.add(MENU_STARRED);
        if (!flags.e2ee) {
            labels.add(getString(R.string.scheduled_menu_title));
            actions.add(MENU_SCHEDULED);
        }
        labels.add(getString(flags.group
                ? R.string.group_board_title : R.string.group_board_tab_reminders));
        actions.add(MENU_GROUP_BOARD);
        if (!flags.group && state != null && state.getOtherUserId() != null
                && !state.getOtherUserId().isBlank()) {
            labels.add(getString(peerBlocked ? R.string.unblock_user : R.string.block_user));
            actions.add(peerBlocked ? MENU_UNBLOCK_PEER : MENU_BLOCK_PEER);
            labels.add(getString(R.string.action_report));
            actions.add(MENU_REPORT);
        }

        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setItems(labels.toArray(new CharSequence[0]), (dialog, which) ->
                        onChatMenuItemSelected(actions.get(which), flags))
                .show());
    }

    private void onChatMenuItemSelected(int action, ChatMenuPolicy.Flags flags) {
        if (action == MENU_ASK) {
            showAsk(R.id.moreButton);
        } else if (action == MENU_COLOR) {
            showConversationColorPicker();
        } else if (action == MENU_WALLPAPER) {
            showWallpaperSettings();
        } else if (action == MENU_GROUP_AVATAR) {
            groupAvatarPicker.launch(new PickVisualMediaRequest.Builder()
                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build());
        } else if (action == MENU_REMOVE_LOCAL) {
            confirmRemoveFromInbox();
        } else if (action == MENU_RESTORE_LOCAL) {
            String accountId = chatAccountId();
            if (accountId != null) {
                settingsRepository.restoreToLocalInbox(accountId, conversationId);
                anchoredSnackbar(binding.getRoot(), R.string.chat_restored, Snackbar.LENGTH_SHORT).show();
            }
        } else if (action == MENU_SEARCH) {
            setSearchOpen(true);
        } else if (action == MENU_INFO) {
            openGroupInfo();
        } else if (action == MENU_SUMMARY) {
            showSummary();
        } else if (action == MENU_DISAPPEARING) {
            showDisappearingPicker();
        } else if (action == MENU_MUTE) {
            // The dialog decides both ways from the live flag: presets when unmuted,
            // the one-tap Unmute item when muted. The old hardcoded false kept the
            // dialog's muted branch unreachable from this entry.
            dialogTracker.track(ConversationPreferenceMenu.showMutePresets(
                    requireContext(), flags.muted, preferenceListener()));
        } else if (action == MENU_ARCHIVE) {
            viewModel.setConversationArchived(!flags.archived);
        } else if (action == MENU_PIN) {
            viewModel.setConversationPinned(flags.pinTarget());
        } else if (action == MENU_SETTINGS) {
            showConversationSettings();
        } else if (action == MENU_ASSIGN_LABEL && !conversationId.isBlank()) {
            LabelDialogFragment.show(requireActivity(), conversationId);
        } else if (action == MENU_SHARED_MEDIA) {
            openArchive();
        } else if (action == MENU_ENCRYPTION) {
            openEncryption();
        } else if (action == MENU_GROUP_BOARD) {
            openGroupBoard();
        } else if (action == MENU_STARRED) {
            openStarred();
        } else if (action == MENU_BLOCK_PEER) {
            confirmBlockPeer();
        } else if (action == MENU_UNBLOCK_PEER) {
            viewModel.unblockPeer();
        } else if (action == MENU_REPORT) {
            openPeerReport();
        } else if (action == MENU_VIDEO_CALL) {
            startVideoCall();
        } else if (action == MENU_SCHEDULED) {
            openScheduledMessages();
        }
    }

    /**
     * Long-press entry point: schedules the current composer draft. E2EE chats
     * get a localized refusal instead of the sheet because the server rejects
     * scheduled sends there ({@code 409 E2EE_REQUIRED}).
     */
    private void openScheduleSend() {
        if (binding == null || viewModel == null) {
            return;
        }
        if (state != null && state.isE2eeEnabled()) {
            anchoredSnackbar(binding.getRoot(), R.string.scheduled_error_e2ee,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        String draft = composerMentionDraft == null
                ? "" : composerMentionDraft.getContent();
        if (draft.isBlank()) {
            anchoredSnackbar(binding.getRoot(), R.string.scheduled_error_body_required,
                    Snackbar.LENGTH_LONG).show();
            return;
        }
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(SCHEDULE_SHEET_TAG) != null) {
            return;
        }
        ScheduleSendSheet.newInstance(draft)
                .show(getChildFragmentManager(), SCHEDULE_SHEET_TAG);
    }

    /** Overflow entry point: the caller's scheduled rows for this conversation. */
    private void openScheduledMessages() {
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag(SCHEDULED_LIST_TAG) != null) {
            return;
        }
        ScheduledMessageListSheet.newInstance()
                .show(getChildFragmentManager(), SCHEDULED_LIST_TAG);
    }

    /**
     * A scheduled row was created: confirm with the server-echoed send time and
     * clear the composer exactly like a sent message would — unless the user
     * already typed a different draft while the create call was in flight.
     */
    private void renderScheduledResult(@NonNull ScheduledMessageUiState scheduled) {
        if (scheduled.getSavedSequence() <= lastScheduledSequence) {
            return;
        }
        lastScheduledSequence = scheduled.getSavedSequence();
        ScheduledMessage message = scheduled.getScheduledMessage();
        if (message == null || binding == null || viewModel == null) {
            return;
        }
        String currentDraft = composerMentionDraft == null
                ? "" : composerMentionDraft.getContent().trim();
        if (!scheduled.isLastSaveWasEdit() && currentDraft.equals(message.getBody())) {
            composerMentionDraft = MentionDraft.empty("");
            viewModel.clearComposerDraft();
            updateComposerButtons(false);
        }
        anchoredSnackbar(binding.getRoot(),
                getString(scheduled.isLastSaveWasEdit()
                                ? R.string.scheduled_snackbar_updated
                                : R.string.scheduled_snackbar,
                        ScheduledMessageText.dateTime(requireContext(), message.getSendAt())),
                Snackbar.LENGTH_LONG).show();
    }

    /**
     * Archiving removes the conversation from the inbox, so staying in the chat would be a
     * dead end. The confirmation is anchored to the activity view so it survives the pop,
     * and its undo runs through the activity-scoped inbox store because this screen's view
     * models are destroyed along with it.
     */
    private boolean leaveChatForArchivedConversation() {
        if (!isAdded()) {
            return false;
        }
        View hostView = requireActivity().findViewById(android.R.id.content);
        ConversationRepository repo = conversationRepository;
        String archivedId = conversationId;
        boolean popped;
        try {
            popped = NavHostFragment.findNavController(this).popBackStack();
        } catch (IllegalStateException noNav) {
            popped = false;
        }
        if (!popped) {
            return false;
        }
        hostView.post(() -> showArchivedUndoSnackbar(hostView, repo, archivedId, 0));
        return true;
    }

    /** Waits up to two layout frames so InboxFragment attaches createGroupFab before anchoring. */
    private void showArchivedUndoSnackbar(
            @NonNull View hostView,
            @NonNull ConversationRepository repo,
            @NonNull String archivedId,
            int attempt) {
        if (!hostView.isAttachedToWindow()) {
            return;
        }
        View root = hostView.getRootView();
        View inboxFab = root.findViewById(R.id.createGroupFab);
        if (inboxFab == null && attempt < 2) {
            hostView.post(() -> showArchivedUndoSnackbar(
                    hostView, repo, archivedId, attempt + 1));
            return;
        }
        Snackbar bar = Snackbar.make(
                hostView, R.string.conversation_archived_snackbar, Snackbar.LENGTH_LONG);
        if (inboxFab != null) {
            bar.setAnchorView(inboxFab);
        }
        bar.setDuration(SnackbarDurations.UNDO_MS);
        bar.setAction(R.string.action_undo, ignored -> {
            @SuppressWarnings("unused")
            io.reactivex.rxjava3.disposables.Disposable sub = repo
                    .setConversationArchived(archivedId, false)
                    .subscribeOn(Schedulers.io())
                    .observeOn(io.reactivex.rxjava3.android.schedulers.AndroidSchedulers.mainThread())
                    .subscribe(
                            result -> {
                                if (result instanceof Result.Failure<?> failure) {
                                    showUndoArchiveFailure(hostView,
                                            ApiErrorText.text(hostView.getContext(), failure.getError()));
                                }
                            },
                            error -> {
                                if (!(error instanceof CancellationException)) {
                                    showUndoArchiveFailure(hostView,
                                            hostView.getContext().getString(R.string.error_network));
                                }
                            });
        }).show();
    }

    private static void showUndoArchiveFailure(
            @NonNull View hostView, @NonNull CharSequence message) {
        if (!hostView.isAttachedToWindow()) {
            return;
        }
        Snackbar failBar = Snackbar.make(hostView, message, Snackbar.LENGTH_SHORT);
        View anchor = hostView.getRootView().findViewById(R.id.createGroupFab);
        if (anchor != null) {
            failBar.setAnchorView(anchor);
        }
        failBar.show();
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
                    .setPositiveButton(android.R.string.ok, null)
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
        if (!BuildConfig.E2EE_SETTINGS_UI_ENABLED || conversationId.isBlank()) {
            return;
        }
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        args.putString("peerName", state != null ? state.getPeerName() : null);
        try {
            NavHostFragment.findNavController(this).navigate(R.id.encryptionFragment, args);
        } catch (IllegalStateException ignored) {
            if (binding != null) {
                anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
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
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.chat_remove_local)
                .setMessage(getString(R.string.chat_remove_local_detail, row.getDisplayName()))
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.chat_remove_confirm, (dialog, which) -> {
                    if (binding == null || !accountId.equals(chatAccountId())) return;
                    settingsRepository.removeFromLocalInbox(
                            accountId, row.getId(), row.getLastMessageSeq());
                    if (searchOpen) setSearchOpen(false);
                    hideStickerPanel();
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
                () -> wallpaperPhotoPicker.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE).build()));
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
                bindTranslateSettings(content);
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

    @NonNull
    private androidx.lifecycle.Observer<ChatViewModel.TranslatePrefsState> bindTranslateSettings(
            @NonNull View content) {
        com.google.android.material.materialswitch.MaterialSwitch autoSwitch =
                content.findViewById(R.id.autoTranslateSwitch);
        TextView translateStatus = content.findViewById(R.id.translateStatus);
        TextView langValue = content.findViewById(R.id.translateLangValue);
        View autoRow = content.findViewById(R.id.autoTranslateRow);
        View langRow = content.findViewById(R.id.translateLangRow);
        View glossaryRow = content.findViewById(R.id.glossaryRow);

        androidx.lifecycle.Observer<ChatViewModel.TranslatePrefsState> observer = state -> {
            autoSwitch.setOnCheckedChangeListener(null);
            autoSwitch.setChecked(state.getAutoTranslate());
            autoSwitch.setEnabled(!state.isBusy());
            langRow.setEnabled(!state.isBusy());
            String langName;
            if (state.getTargetLang() != null) {
                int res = TranslationLanguages.nameRes(state.getTargetLang());
                langName = res == 0 ? state.getTargetLang() : getString(res);
            } else {
                int res = TranslationLanguages.nameRes(viewModel.effectiveTargetLang());
                langName = getString(R.string.translate_target_default,
                        res == 0 ? viewModel.effectiveTargetLang() : getString(res));
            }
            langValue.setText(langName);
            translateStatus.setVisibility(state.getError() == null ? View.GONE : View.VISIBLE);
            if (state.getError() != null) {
                translateStatus.setText(ChatErrorText.messageId(state.getError()));
            }
            autoSwitch.setOnCheckedChangeListener((button, checked) -> {
                viewModel.setAutoTranslate(checked);
            });
        };
        viewModel.getTranslatePrefsState().observe(getViewLifecycleOwner(), observer);
        autoRow.setOnClickListener(v -> {
            if (autoSwitch.isEnabled()) viewModel.setAutoTranslate(!autoSwitch.isChecked());
        });
        langRow.setOnClickListener(v -> showTranslateLanguagePicker());
        glossaryRow.setOnClickListener(v -> showGlossaryEditor());
        return observer;
    }

    /** Searchable target-language picker backed by the supported catalog. */
    private void showTranslateLanguagePicker() {
        View content = getLayoutInflater().inflate(R.layout.dialog_language_picker, null);
        android.widget.EditText search = content.findViewById(R.id.languageSearchInput);
        android.widget.ListView list = content.findViewById(R.id.languageList);
        java.util.List<LanguageRow> rows = new java.util.ArrayList<>();
        rows.add(new LanguageRow(null, getString(R.string.translate_target_default_plain)));
        for (TranslationLanguages.Entry entry : TranslationLanguages.SUPPORTED) {
            rows.add(new LanguageRow(entry.code(), getString(entry.nameRes())));
        }
        android.widget.ArrayAdapter<LanguageRow> items = new android.widget.ArrayAdapter<>(
                requireContext(), android.R.layout.simple_list_item_1, rows);
        list.setAdapter(items);
        AlertDialog picker = new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.translate_target_language_title)
                .setView(content)
                .setNegativeButton(R.string.action_close, null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            LanguageRow row = items.getItem(position);
            if (row != null) {
                viewModel.setTranslateTargetLang(row.code());
            }
            picker.dismiss();
        });
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) {
                items.getFilter().filter(s);
            }
            @Override public void afterTextChanged(android.text.Editable s) { }
        });
        dialogTracker.track(picker);
        picker.show();
    }

    /**
     * Picker row that carries the language code, so a tap resolves by code instead of by the
     * localized display name — two entries sharing a name in one locale would otherwise both
     * map to the first entry's code. {@code code} is null for the "device default" row.
     */
    private record LanguageRow(@Nullable String code, @NonNull String label) {
        @NonNull
        @Override
        public String toString() {
            return label;
        }
    }

    /** Glossary editor: add/remove term rows with client-side validation. */
    private void showGlossaryEditor() {
        View content = getLayoutInflater().inflate(R.layout.dialog_translation_glossary, null);
        android.widget.LinearLayout termList = content.findViewById(R.id.glossaryTermList);
        View empty = content.findViewById(R.id.glossaryEmpty);
        View addButton = content.findViewById(R.id.glossaryAddButton);
        java.util.List<View> rows = new java.util.ArrayList<>();

        Runnable refreshEmpty = () -> empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        java.util.function.Consumer<com.nexachat.core.network.dto.TranslationGlossaryDto.Term>
                addRow = term -> {
            View rowView = getLayoutInflater().inflate(R.layout.item_glossary_term, termList, false);
            android.widget.EditText termInput = rowView.findViewById(R.id.glossaryTermInput);
            android.widget.EditText replacementInput = rowView.findViewById(R.id.glossaryReplacementInput);
            if (term != null) {
                if (term.getTerm() != null) termInput.setText(term.getTerm());
                if (term.getReplacement() != null) replacementInput.setText(term.getReplacement());
            }
            rowView.findViewById(R.id.glossaryRemoveButton).setOnClickListener(v -> {
                termList.removeView(rowView);
                rows.remove(rowView);
                refreshEmpty.run();
            });
            termList.addView(rowView);
            rows.add(rowView);
            refreshEmpty.run();
        };
        addButton.setOnClickListener(v -> addRow.accept(null));

        AlertDialog editor = dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.translate_glossary_title)
                .setView(content)
                .setPositiveButton(R.string.action_save, null)
                .setNegativeButton(R.string.action_close, null)
                .create());
        CompositeDisposable glossarySubs = new CompositeDisposable();
        boolean[] glossaryLoaded = new boolean[] { false };
        boolean[] glossarySaving = new boolean[] { false };
        editor.setOnDismissListener(ignored -> glossarySubs.dispose());
        editor.setOnShowListener(ignored -> {
            android.widget.Button positive = editor.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setEnabled(glossaryLoaded[0] && !glossarySaving[0]);
            positive.setOnClickListener(v -> {
                if (!glossaryLoaded[0] || glossarySaving[0]) {
                    return;
                }
                java.util.List<com.nexachat.core.network.dto.TranslationGlossaryDto.Term> terms =
                        new java.util.ArrayList<>();
                for (View rowView : rows) {
                    android.widget.EditText termField =
                            rowView.findViewById(R.id.glossaryTermInput);
                    String term = termField.getText().toString().trim();
                    String replacement = ((android.widget.EditText)
                            rowView.findViewById(R.id.glossaryReplacementInput)).getText().toString().trim();
                    if (term.isEmpty()) {
                        if (!replacement.isEmpty()) {
                            termField.setError(getString(R.string.translate_glossary_term_hint));
                            return;
                        }
                        continue;
                    }
                    termField.setError(null);
                    terms.add(new com.nexachat.core.network.dto.TranslationGlossaryDto.Term(
                            term, replacement.isEmpty() ? null : replacement));
                }
                glossarySaving[0] = true;
                positive.setEnabled(false);
                com.nexachat.core.network.dto.TranslationGlossaryDto.Term[] array =
                        terms.toArray(new com.nexachat.core.network.dto.TranslationGlossaryDto.Term[0]);
                glossarySubs.add(viewModel.saveGlossary(java.util.Arrays.asList(array))
                        .observeOn(io.reactivex.rxjava3.android.schedulers.AndroidSchedulers.mainThread())
                        .subscribe(result -> {
                            glossarySaving[0] = false;
                            if (result instanceof com.nexachat.core.common.Result.Success<?>) {
                                editor.dismiss();
                            } else {
                                positive.setEnabled(glossaryLoaded[0]);
                                showGlossaryError(editor);
                            }
                        }, error -> {
                            glossarySaving[0] = false;
                            positive.setEnabled(glossaryLoaded[0]);
                            showGlossaryError(editor);
                        }));
            });
        });
        editor.show();
        glossarySubs.add(viewModel.loadGlossary()
                .observeOn(io.reactivex.rxjava3.android.schedulers.AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof com.nexachat.core.common.Result.Success<?> success) {
                        glossaryLoaded[0] = true;
                        com.nexachat.core.network.dto.TranslationGlossaryDto dto =
                                (com.nexachat.core.network.dto.TranslationGlossaryDto) success.getValue();
                        if (dto.getTerms() != null) {
                            for (com.nexachat.core.network.dto.TranslationGlossaryDto.Term term
                                    : dto.getTerms()) {
                                addRow.accept(term);
                            }
                        }
                        android.widget.Button positive = editor.getButton(AlertDialog.BUTTON_POSITIVE);
                        if (positive != null && !glossarySaving[0]) {
                            positive.setEnabled(true);
                        }
                    } else {
                        showGlossaryError(editor);
                    }
                    refreshEmpty.run();
                }, ignored -> {
                    showGlossaryError(editor);
                    refreshEmpty.run();
                }));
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
        try {
            NavHostFragment.findNavController(this)
                    .navigate(R.id.starredMessagesFragment);
        } catch (RuntimeException ignored) {
            if (binding != null) {
                anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
        }
    }

    /** Blocking is reversible, so a single confirmation with an undo snackbar is enough. */
    private void confirmBlockPeer() {
        if (state == null || state.getOtherUserId() == null) {
            return;
        }
        String name = state.getPeerName() == null ? "" : state.getPeerName();
        dialogTracker.track(new MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.block_user_dialog_title, name))
                .setMessage(R.string.block_user_dialog_body)
                .setNegativeButton(R.string.action_cancel, null)
                .setPositiveButton(R.string.block_user, (dialog, which) -> {
                    viewModel.blockPeer(() -> {
                        if (binding == null) {
                            return;
                        }
                        anchoredSnackbar(binding.getRoot(), R.string.user_blocked_snackbar,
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
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        args.putBoolean("isGroup", state.isGroup());
        try {
            NavHostFragment.findNavController(this).navigate(R.id.groupBoardFragment, args);
        } catch (RuntimeException ignored) {
            if (binding != null) {
                anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
        }
    }

    private void openArchive() {
        if (conversationId.isBlank()) {
            return;
        }
        Bundle args = new Bundle();
        args.putString(ARG_CONVERSATION_ID, conversationId);
        try {
            NavHostFragment.findNavController(this).navigate(R.id.archiveFragment, args);
        } catch (RuntimeException ignored) {
            if (binding != null) {
                anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
        }
    }

    private void showAsk(int openerId) {
        if (getChildFragmentManager().isStateSaved()
                || getChildFragmentManager().findFragmentByTag("ask_sheet") != null) {
            return;
        }
        AskBottomSheetFragment sheet = AskBottomSheetFragment.newInstance(
                conversationId, state != null && state.isGroup());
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
                focusChatView(opener);
                return;
            }
            ViewTreeObserver observer = opener.getViewTreeObserver();
            ViewTreeObserver.OnWindowFocusChangeListener listener =
                    new ViewTreeObserver.OnWindowFocusChangeListener() {
                        @Override public void onWindowFocusChanged(boolean hasFocus) {
                            if (!hasFocus) return;
                            if (observer.isAlive()) observer.removeOnWindowFocusChangeListener(this);
                            if (binding == dismissedFrom && opener.isShown()) focusChatView(opener);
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
        com.nexachat.feature.summary.SummaryBottomSheetFragment sheet =
                com.nexachat.feature.summary.SummaryBottomSheetFragment.newInstance(conversationId);
        java.util.Map<String, Long> seqMap = new java.util.HashMap<>();
        java.util.Map<String, String> senderMap = new java.util.HashMap<>();
        java.util.Map<String, Long> timeMap = new java.util.HashMap<>();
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
            @NonNull com.nexachat.feature.summary.SummaryBottomSheetFragment sheet) {
        sheet.setListener(new com.nexachat.feature.summary.SummaryBottomSheetFragment.Listener() {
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

    private void openConversation(String id) {
        Bundle args = new Bundle(); args.putString(ARG_CONVERSATION_ID, id);
        try { NavHostFragment.findNavController(this).navigate(R.id.chatFragment, args); } catch (IllegalStateException ignored) {
            if (binding != null) {
                anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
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
        android.content.Context context = getContext();
        if (context == null) {
            return;
        }
        Intent intent = new Intent(context, com.nexachat.MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        intent.putExtra(com.nexachat.core.ui.InternalLaunchHandoff.EXTRA_NONCE,
                com.nexachat.core.ui.InternalLaunchHandoff.prepare(
                        conversationId, clipPostId));
        if (!conversationId.isBlank()) {
            intent.putExtra(com.nexachat.core.ui.NexaHostActivity.EXTRA_OPEN_CONVERSATION_ID,
                    conversationId);
        }
        if (clipPostId != null && !clipPostId.isBlank()) {
            intent.putExtra(com.nexachat.core.ui.NexaHostActivity.EXTRA_OPEN_CLIP_POST_ID,
                    clipPostId);
        }
        try {
            startActivity(intent);
        } catch (RuntimeException ignored) {
            showComposerSnackbar(R.string.error_generic);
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
                anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
            return;
        }
        Bundle args = new Bundle();
        args.putString(ShortVideoLinks.ARG_POST_ID, clip);
        nav.navigate(R.id.shortVideoFragment, args);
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
            anchoredSnackbar(binding.getRoot(), R.string.report_sent_snackbar,
                    Snackbar.LENGTH_SHORT).show();
        }
    }
    @Override public void forward(@NonNull ChatMessage value) { showForward(value); }
    @Override public void translate(@NonNull ChatMessage value) { viewModel.translateMessage(value); }
    @Override public void showOriginal(@NonNull ChatMessage value) { viewModel.showOriginal(value); }
    @Override public void onRetryTap(@NonNull String messageId) { viewModel.retryFailed(messageId); }
    @Override public void onReplyQuoteTap(@NonNull String replyToId) { viewModel.jumpToMessage(replyToId); }
    @Override public void onOpenMedia(@NonNull String messageId, @NonNull AttachmentDto attachment) {
        if (attachment.getId() == null) return;
        ArrayList<MediaViewerItem> mediaItems = new ArrayList<>();
        int initialIndex = 0;
        String senderName = null;
        long sentAtEpochMs = 0L;
        for (ChatMessage message : state.getMessages()) {
            if (message.isDeleted() || message.isDecryptFailed()) {
                continue;
            }
            List<AttachmentDto> atts = message.getAttachments();
            if (atts == null) {
                continue;
            }
            for (AttachmentDto candidate : atts) {
                if (candidate.getId() == null || (!candidate.isImage() && !candidate.isVideo())) {
                    continue;
                }
                if (messageId.equals(message.getId()) && attachment.getId().equals(candidate.getId())) {
                    initialIndex = mediaItems.size();
                    senderName = message.getSenderDisplayName();
                    sentAtEpochMs = message.getCreatedAtEpochMs();
                }
                mediaItems.add(new MediaViewerItem(
                        candidate.getId(),
                        candidate.getOriginalName(),
                        candidate.getMimeType(),
                        message.getSenderDisplayName(),
                        message.getCreatedAtEpochMs()));
            }
        }
        Bundle args = new Bundle();
        args.putString("attachmentId", attachment.getId());
        args.putString("name", attachment.getOriginalName());
        args.putString("mime", attachment.getMimeType());
        if (senderName != null) {
            args.putString("sender", senderName);
            args.putLong("sentAt", sentAtEpochMs);
        }
        if (!mediaItems.isEmpty()) {
            args.putParcelableArrayList("mediaItems", mediaItems);
            args.putInt("initialIndex", initialIndex);
        }
        try { NavHostFragment.findNavController(this).navigate(R.id.mediaViewerFragment, args); } catch (RuntimeException ignored) {
            if (binding != null) {
                anchoredSnackbar(binding.getRoot(), R.string.error_generic, Snackbar.LENGTH_SHORT).show();
            }
        }
    }
    @Override public void onOpenFile(@NonNull String messageId, @NonNull AttachmentDto attachment) {
        subscriptions.add(
                viewModel.attachmentFile(attachment)
                        .subscribe(
                                file -> {
                                    if (!isAdded() || binding == null) return;
                                    String mime = attachment.getMimeType() == null
                                            ? "application/octet-stream"
                                            : attachment.getMimeType();
                                    com.nexachat.feature.media.AttachmentViewBinder.openExternally(
                                            binding.getRoot(), file, mime);
                                },
                                error -> {
                                    if (isAdded()) {
                                        showComposerSnackbar(R.string.error_attachment_open);
                                    }
                                },
                                () -> {
                                    if (isAdded()) {
                                        showComposerSnackbar(R.string.error_attachment_open);
                                    }
                                }));
    }
    @Override public void onReactionTap(@NonNull String messageId, @NonNull String emoji) { ChatMessage message = resolveOriginal(messageId); if (message != null) viewModel.toggleReaction(message, emoji); }

    private void showEdit(ChatMessage message) {
        viewModel.beginEdit(message);
        mentionQuery = null;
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
        } catch (android.content.ActivityNotFoundException ignored) {
            showComposerSnackbar(R.string.error_attachment_open);
        }
    }
    @Override public void onPickCamera() {
        if (state != null && state.isE2eeEnabled()) {
            showComposerSnackbar(R.string.e2ee_composer_unsupported);
            return;
        }
        if (bubbleMode) {
            // No nav graph in the bubble host; capture in the full app window instead.
            openInFullApp(null);
            return;
        }
        NavController nav = safeNavController();
        if (nav == null) {
            showComposerSnackbar(R.string.error_generic);
            return;
        }
        Bundle args = new Bundle();
        args.putString(com.nexachat.feature.camera.CameraCaptureFragment.ARG_RESULT_KEY,
                "chat_camera_result");
        args.putBoolean(com.nexachat.feature.camera.CameraCaptureFragment.ARG_ALLOW_VIDEO, true);
        nav.navigate(R.id.cameraCaptureFragment, args);
    }
    @Override public void onPickDocument() {
        try {
            documentPicker.launch(com.nexachat.data.AttachmentRepository.UPLOAD_ALLOWED_MIMES);
        } catch (android.content.ActivityNotFoundException ignored) {
            showComposerSnackbar(R.string.error_attachment_open);
        }
    }
    @Override public void onPickLocation() {
        if (!ensureLocationPermission()) {
            return;
        }
        if (state != null && state.isE2eeEnabled()) {
            // An E2EE coordinate must never reach OpenStreetMap; share the current
            // fix through the confirmation sheet without opening the tile map.
            beginLocationFetch();
            return;
        }
        // A map beats a bare "use my current position": the user can send any spot.
        if (isStateSaved() || getChildFragmentManager()
                .findFragmentByTag(com.nexachat.feature.chat.map.LocationPickerDialog.TAG) != null) {
            beginLocationFetch();
            return;
        }
        com.nexachat.feature.chat.map.LocationPickerDialog.newInstance(false)
                .show(getChildFragmentManager(),
                        com.nexachat.feature.chat.map.LocationPickerDialog.TAG);
    }

    /** The picker chose a spot; the existing confirmation sheet owns the send. */
    @Override public void onPlacePicked(
            double latitude, double longitude, @Nullable String label) {
        if (isStateSaved() || binding == null || getChildFragmentManager()
                .findFragmentByTag(SharedContentSheet.TAG) != null) {
            return;
        }
        SharedContentSheet.forLocation(latitude, longitude, label,
                        state != null && state.isE2eeEnabled())
                .show(getChildFragmentManager(), SharedContentSheet.TAG);
    }
    @Override public void onPickContact() {
        // ACTION_PICK on the phone row needs no contacts permission; the
        // returned grant covers only the row the user selected.
        try {
            contactPicker.launch(new Intent(
                    Intent.ACTION_PICK,
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI));
        } catch (android.content.ActivityNotFoundException ignored) {
            if (binding != null) {
                anchoredSnackbar(binding.getRoot(), R.string.contact_pick_error,
                        Snackbar.LENGTH_LONG).show();
            }
        }
    }
    @Override public void onShareLocationConfirmed(
            double latitude, double longitude, @Nullable String label) {
        viewModel.sendSharedContent(new SharedContent.Location(latitude, longitude, label));
    }
    @Override public void onShareContactConfirmed(@NonNull String name, @NonNull String phone) {
        viewModel.sendSharedContent(new SharedContent.Contact(name, phone));
    }

    /**
     * Opens an ephemeral live session for the fix the sheet already confirmed and
     * hands it to the foreground service once the server accepts it. The watch
     * disposes itself on the first terminal state, which every start reaches.
     */
    @Override public void onShareLiveLocationRequested(
            double latitude, double longitude, long durationSeconds) {
        if (conversationId.isEmpty()) {
            return;
        }
        if (state != null && state.isE2eeEnabled()) {
            if (isAdded() && binding != null) {
                anchoredSnackbar(binding.getRoot(),
                        R.string.live_location_unavailable, Snackbar.LENGTH_LONG).show();
            }
            return;
        }
        // One active session at a time: starting in this conversation while another
        // conversation is already broadcasting would hijack the shared sender.
        com.nexachat.feature.chat.live.LiveLocationSender.Share active = liveLocationSender.current();
        if (active.isSharing() && !conversationId.equals(active.conversationId())) {
            if (isAdded() && binding != null) {
                anchoredSnackbar(binding.getRoot(),
                        R.string.live_location_unavailable, Snackbar.LENGTH_LONG).show();
            }
            return;
        }
        if (active.isInFlight() && !conversationId.equals(active.conversationId())) {
            if (isAdded() && binding != null) {
                anchoredSnackbar(binding.getRoot(),
                        R.string.live_location_unavailable, Snackbar.LENGTH_LONG).show();
            }
            return;
        }
        if (conversationId.equals(active.conversationId())
                && (active.isSharing() || active.isInFlight())) {
            return;
        }
        liveLocationSender.startSharing(conversationId, durationSeconds, latitude, longitude);
        final io.reactivex.rxjava3.disposables.Disposable[] watch =
                new io.reactivex.rxjava3.disposables.Disposable[1];
        watch[0] = liveLocationSender.shares()
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(share -> {
                    // Only this conversation's session may drive the service, the
                    // transcript pin, and the started snackbar; other conversations'
                    // emissions are ignored without disposing the watch.
                    if (!conversationId.equals(share.conversationId())) {
                        return;
                    }
                    if (share.isSharing()) {
                        if (isAdded()) {
                            com.nexachat.feature.chat.live.LiveLocationShareService
                                    .start(requireContext());
                            // Transcript anchor: a plain shared-location message carrying the
                            // server-normalized first fix, so a client that never saw the
                            // ephemeral frame, or a member who joins later, still has a pin.
                            viewModel.sendSharedContent(new SharedContent.Location(
                                    share.lat(), share.lon(), null));
                            if (binding != null) {
                                anchoredSnackbar(binding.getRoot(),
                                        R.string.live_location_started, Snackbar.LENGTH_LONG)
                                        .show();
                            }
                        }
                        watch[0].dispose();
                        return;
                    }
                    if (share.phase()
                            == com.nexachat.feature.chat.live.LiveLocationSender.Phase.IDLE
                            && share.failure() != null) {
                        if (isAdded() && binding != null) {
                            anchoredSnackbar(binding.getRoot(),
                                    liveFailureMessage(share.failure()), Snackbar.LENGTH_LONG)
                                    .show();
                        }
                        watch[0].dispose();
                    }
                }, ignored -> { });
        if (!watch[0].isDisposed()) {
            subscriptions.add(watch[0]);
        }
    }

    /** One message per refusal class the server distinguishes on the wire. */
    private static int liveFailureMessage(@NonNull String failure) {
        return switch (failure) {
            case "RATE_LIMITED" -> R.string.live_location_rate_limited;
            case "BLOCKED" -> R.string.live_location_blocked;
            case com.nexachat.feature.chat.live.LiveLocationSender.FAILURE_NETWORK ->
                    R.string.live_location_start_failed;
            default -> R.string.live_location_unavailable;
        };
    }

    /**
     * One banner for both sides of an ephemeral session: the sharer's own
     * countdown with a stop control, otherwise a notice that a peer is still
     * broadcasting. A 1 Hz tick reads the sender and the frame tracker, so the
     * countdown ends when the server's absolute deadline passes even if no
     * further frame ever arrives.
     */
    private void observeLiveLocationBanner() {
        binding.liveLocationBanner.setOnClickListener(v -> {
            if (!isAdded() || conversationId.isEmpty()) {
                return;
            }
            if (getChildFragmentManager().findFragmentByTag(
                    com.nexachat.feature.chat.map.LocationViewerDialog.TAG) != null) {
                return;
            }
            com.nexachat.feature.chat.map.LocationViewerDialog.newLiveInstance(
                            conversationId, state != null && state.isE2eeEnabled())
                    .show(getChildFragmentManager(),
                            com.nexachat.feature.chat.map.LocationViewerDialog.TAG);
        });
        binding.liveLocationStopButton.setOnClickListener(v -> liveLocationSender.stopSharing());
        subscriptions.add(io.reactivex.rxjava3.core.Flowable
                .interval(0L, 1L, java.util.concurrent.TimeUnit.SECONDS,
                        AndroidSchedulers.mainThread())
                .subscribe(tick -> renderLiveLocationBanner(), ignored -> { }));
    }

    private void renderLiveLocationBanner() {
        if (binding == null) {
            return;
        }
        long now = System.currentTimeMillis();
        com.nexachat.feature.chat.live.LiveLocationSender.Share share = liveLocationSender.current();
        if (share.isSharing() && conversationId.equals(share.conversationId())) {
            showLiveBanner(getString(R.string.live_location_self_banner,
                    com.nexachat.feature.chat.live.LiveLocationRules.formatRemaining(
                            share.remainingSeconds(now))), true);
            return;
        }
        long latestPeerSeconds = 0L;
        if (!conversationId.isEmpty()) {
            for (com.nexachat.feature.chat.live.LiveLocationTracker.LiveSession peer
                    : liveLocationTracker.current(conversationId)) {
                latestPeerSeconds = Math.max(latestPeerSeconds, peer.remainingSeconds(now));
            }
        }
        if (latestPeerSeconds > 0L) {
            showLiveBanner(getString(R.string.live_location_peer_banner,
                    com.nexachat.feature.chat.live.LiveLocationRules.formatRemaining(
                            latestPeerSeconds)), false);
            return;
        }
        binding.liveLocationBanner.setVisibility(View.GONE);
    }

    private void showLiveBanner(@NonNull String text, boolean stoppable) {
        binding.liveLocationBanner.setVisibility(View.VISIBLE);
        binding.liveLocationBannerText.setText(text);
        binding.liveLocationStopButton.setVisibility(stoppable ? View.VISIBLE : View.GONE);
    }
    @Override public void onOpenMap(@NonNull SharedContent.Location location, boolean encrypted) {
        if (!isAdded()) {
            return;
        }
        if (getChildFragmentManager().findFragmentByTag(
                com.nexachat.feature.chat.map.LocationViewerDialog.TAG) != null) {
            return;
        }
        boolean endToEndEncrypted = encrypted || (state != null && state.isE2eeEnabled());
        com.nexachat.feature.chat.map.LocationViewerDialog.newInstance(
                        location, conversationId.isEmpty() ? null : conversationId,
                        endToEndEncrypted)
                .show(getChildFragmentManager(),
                        com.nexachat.feature.chat.map.LocationViewerDialog.TAG);
    }
    @Override public void onAddContact(@NonNull SharedContent.Contact contact) {
        if (isAdded() && !SharedContentUi.addContact(requireContext(), contact) && binding != null) {
            anchoredSnackbar(binding.getRoot(), R.string.contact_add_error,
                    Snackbar.LENGTH_LONG).show();
        }
    }
    @Override public void onMessageContact(@NonNull SharedContent.Contact contact) {
        if (!isAdded()) {
            return;
        }
        subscriptions.add(contactsRepository.openDirectConversation(null, contact.getPhone())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (!isAdded()) {
                        return;
                    }
                    if (result instanceof Result.Success<?> success) {
                        Bundle args = new Bundle();
                        args.putString("conversationId", (String) success.getValue());
                        try {
                            NavHostFragment.findNavController(this)
                                    .navigate(R.id.chatFragment, args);
                        } catch (RuntimeException ignored) {
                            // Nav graph unavailable in this host; stay put.
                        }
                    } else {
                        showComposerSnackbar(R.string.error_generic);
                    }
                }, error -> {
                    if (isAdded()) {
                        showComposerSnackbar(R.string.error_generic);
                    }
                }));
    }

    @Override public void onResume() {
        super.onResume();
        if (state != null) observeIncomingPhotos(state);
        if (!conversationId.isBlank()) {
            foregroundConversationTracker.onConversationResumed(conversationId);
            com.nexachat.call.service.CallNotifications.clearMissed(requireContext(), conversationId);
        }
        if (streakRequested && streakViewModel != null) {
            streakViewModel.loadConversation(conversationId, true);
        }
        viewModel.refreshKeysetNotice();
        viewModel.refreshPeerBlocked();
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
        foregroundConversationTracker.onConversationPaused(conversationId);
        if (viewModel != null) viewModel.flushComposerDraft();
        if (streakViewModel != null) streakViewModel.onScreenHidden();
        if (groupPhotos != null) groupPhotos.onHidden();
        super.onPause();
    }

    @Override public void onDestroyView() {
        dialogTracker.dismissAll();
        foregroundConversationTracker.onConversationPaused(conversationId);
        if (streakRefresh != null && binding != null) binding.getRoot().removeCallbacks(streakRefresh);
        streakRefresh = null;
        groupPhotos = null;
        streakRequested = false;
        lastActivitySignature = null;
        subscriptions.clear();
        if (recordingTimerRunnable != null) {
            recordingHandler.removeCallbacks(recordingTimerRunnable);
        }
        if (voiceResumePoll != null) {
            recordingHandler.removeCallbacks(voiceResumePoll);
            voiceResumePoll = null;
        }
        boolean configChange = requireActivity().isChangingConfigurations();
        if (voiceRecorder != null || viewModel.getVoiceRecorder() != null) {
            if (configChange) {
                // View is being recreated (rotation, font, theme); the recorder
                // and start executor live on the ViewModel and keep running.
                // Only a capture that is running or starting needs its HUD back;
                // an idle recorder just stays parked on the ViewModel.
                if (voiceStartPending || viewModel.isVoiceRecordingActive()) {
                    viewModel.setVoiceRetainedForConfigChange(true);
                }
            } else {
                viewModel.releaseVoiceRecorder();
            }
            voiceRecorder = null;
        }
        if (!configChange) {
            // Mark in-flight start completions stale so they cannot reattach
            // UI or leak state into a future view of this fragment.
            voiceStartGeneration++;
        }
        voiceStartPending = false;
        voiceStopWhenStarted = false;
        voiceSendWhenStarted = false;
        if (locationFetchSignal != null) {
            locationFetchSignal.cancel();
            locationFetchSignal = null;
        }
        locationFetchInFlight = false;
        if (binding != null) {
            clearPendingCitationFocus();
            binding.messageList.setAdapter(null);
        }
        pulsingMessageId = null;
        lastHeaderAvatarKey = null;
        adapter = null;
        binding = null;
        jumpProgressSnackbar = null;
        unreadDividerLocalReadSeq = null;
        unreadDividerDismissed = false;
        unreadDividerWasVisible = false;
        cachedUnreadDividerAdapterPos = -1;
        cachedFirstUnreadAdapterPos = -1;
        super.onDestroyView();
    }

    /** Role rules for the chat toolbar. Call stays on the bar; search, info, and summary stay in overflow. */
    static final class ChatToolbarPolicy {
        private ChatToolbarPolicy() {
        }

        static boolean callAvailable(boolean group) {
            return true;
        }

        static boolean infoAvailable(boolean group) {
            return group;
        }

        static boolean searchAvailable() {
            return true;
        }

        static boolean summaryAvailable() {
            return true;
        }

        /** Ask stays available in the overflow even when narrow widths move it off the bar. */
        static boolean askAvailable(boolean e2ee) {
            return !e2ee;
        }

        /** On narrow phones the title needs the width occupied by the duplicate Ask shortcut. */
        static boolean askToolbarAvailable(boolean e2ee, int widthDp) {
            return askToolbarAvailable(e2ee, widthDp, 1f);
        }

        /**
         * Ask is duplicated in the overflow; at large type on phone widths it yields its slot so
         * the title and presence lines have room. E2EE chats never show Ask at all.
         */
        static boolean askToolbarAvailable(boolean e2ee, int widthDp, float fontScale) {
            return askAvailable(e2ee) && !compactToolbarActions(widthDp)
                    && !largeTypeToolbar(widthDp, fontScale);
        }

        /** Both direct and group chats surface voice/video call actions on the toolbar. */
        static boolean askToolbarAvailable(boolean e2ee, int widthDp, float fontScale, boolean group) {
            return askToolbarAvailable(e2ee, widthDp, fontScale);
        }

        /** Hide the header avatar only when large type would collide with the title. */
        static boolean hideHeaderAvatar(float fontScale) {
            return fontScale >= 1.5f;
        }

        /**
         * Narrow phones cannot fit the secondary Ask shortcut beside both call
         * actions, so Ask moves into overflow while voice/video stay visible.
         */
        static boolean compactToolbarActions(int widthDp) {
            return widthDp < 400;
        }

        /**
         * Large type on phone widths: the title area gives up secondary actions so the presence
         * line can wrap and stay readable instead of truncating ("Ngoại tuyến"/"Offline").
         */
        static boolean largeTypeToolbar(int widthDp, float fontScale) {
            return fontScale >= 1.5f && widthDp > 0 && widthDp < 480;
        }

        /**
         * Video call stays beside the call button while the title can still fit on two lines.
         * On narrow phones at large type it moves into the overflow; the menu entry keeps the
         * action reachable.
         */
        static boolean videoCallToolbarAvailable(int widthDp, float fontScale) {
            return !videoCallInOverflow(widthDp, fontScale);
        }

        static boolean videoCallInOverflow(int widthDp, float fontScale) {
            return fontScale >= 1.5f && widthDp > 0 && widthDp < 400;
        }

        /** Normal type keeps one ellipsized line; large type may wrap title and presence to two. */
        static int toolbarTextMaxLines(float fontScale) {
            return fontScale >= 1.5f ? 2 : 1;
        }

        /**
         * Prefer the smaller of configuration and pixel-derived width so a
         * 320dp emulator window is not treated as a tablet by a stale config.
         */
        static int resolvedWidthDp(int configWidthDp, int pixelWidthDp) {
            if (configWidthDp > 0 && pixelWidthDp > 0) {
                return Math.min(configWidthDp, pixelWidthDp);
            }
            return configWidthDp > 0 ? configWidthDp : pixelWidthDp;
        }

        /**
         * Horizontal start of the title text in dp. The navigation button occupies ~56dp and
         * {@code applyLargeTypeToolbar} sets the title margin to 16dp (avatar hidden) or 48dp
         * (avatar visible); the 200% audit dump measured the title at 72dp.
         */
        static int titleStartDp(float fontScale) {
            return hideHeaderAvatar(fontScale) ? 72 : 104;
        }

        /**
         * Width left for the title/presence lines once the trailing actions rail is reserved.
         * Each visible toolbar action is a 48dp touch target; the overflow button is always on
         * the bar, call/video only for direct chats, and Ask only when its policy allows it.
         */
        static int titleViewportDp(int widthDp, boolean group, boolean e2ee, float fontScale) {
            if (widthDp <= 0) {
                return 0;
            }
            int actions = 1;
            if (callAvailable(group)) {
                actions++;
                if (videoCallToolbarAvailable(widthDp, fontScale)) {
                    actions++;
                }
            }
            if (askToolbarAvailable(e2ee, widthDp, fontScale, group)) {
                actions++;
            }
            // fragment_chat.xml keeps titleMarginEnd=4dp between the text and the rail.
            int titleEndMarginDp = 4;
            return Math.max(0,
                    widthDp - titleStartDp(fontScale) - titleEndMarginDp - actions * 48);
        }

        static int titleMarginStartDp(boolean hideAvatar) {
            return hideAvatar ? 16 : 48;
        }

        static int avatarOccupiedWidthEndDp() {
            return 48 + 36;
        }
    }

    /**
     * Flag resolution for the overflow menu. The Room row hydrates before the
     * chat UiState converges, so its values win whenever the row is present;
     * the state flags are only the fallback while the row is absent.
     */
    static final class ChatMenuPolicy {
        private ChatMenuPolicy() {
        }

        /** The flags the menu was built from; every label and action reads this one instance. */
        static final class Flags {
            final boolean group;
            final boolean muted;
            final boolean archived;
            final boolean pinned;
            final boolean e2ee;

            private Flags(
                    boolean group,
                    boolean muted,
                    boolean archived,
                    boolean pinned,
                    boolean e2ee) {
                this.group = group;
                this.muted = muted;
                this.archived = archived;
                this.pinned = pinned;
                this.e2ee = e2ee;
            }

            /** Pin action target — the inverse of the pin state the label showed. */
            boolean pinTarget() {
                return !pinned;
            }
        }

        static Flags resolve(
                @Nullable ConversationSummary conversation,
                boolean stateGroup,
                boolean statePinned,
                boolean stateE2ee,
                long nowEpochMs) {
            if (conversation != null) {
                return new Flags(
                        conversation.isGroup(),
                        conversation.isMutedAt(nowEpochMs),
                        conversation.isArchived(),
                        conversation.isPinned(),
                        e2ee(conversation, stateE2ee));
            }
            return new Flags(stateGroup, false, false, statePinned, stateE2ee);
        }

        /** The row wins over the chat state; the overflow menu and the unread banner share this. */
        static boolean e2ee(@Nullable ConversationSummary conversation, boolean stateE2ee) {
            return conversation != null ? conversation.isE2eeEnabled() : stateE2ee;
        }

        /** Label for the pin row; pairs with {@link Flags#pinTarget()} off the same flag. */
        static int pinLabelRes(Flags flags) {
            return flags.pinned
                    ? R.string.action_unpin_conversation
                    : R.string.action_pin_conversation;
        }
    }

    /** Empty, loading, and error are mutually exclusive and never cover cached messages. */
    static final class ChatEmptyPolicy {
        private ChatEmptyPolicy() {
        }

        static boolean showEmpty(boolean loading, boolean hasError, boolean hasMessages) {
            return !loading && !hasError && !hasMessages;
        }

        static boolean showLoading(boolean loading, boolean hasError, boolean hasMessages) {
            return loading && !hasError && !hasMessages;
        }

        static boolean showError(boolean hasError, boolean hasMessages) {
            return hasError && !hasMessages;
        }
    }
}
