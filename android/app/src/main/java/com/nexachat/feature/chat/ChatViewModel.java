package com.nexachat.feature.chat;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.crypto.KeysetTrustStore;
import com.nexachat.core.media.EncryptedAttachmentStore;
import com.nexachat.core.network.MessageApi;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.ui.ForwardFilter;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.realtime.ephemeral.EphemeralStateRouter;
import com.nexachat.core.storage.RecallWindowConfig;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.data.AttachmentRepository;
import com.nexachat.data.ComposerDraftRepository;
import com.nexachat.data.ChatMessage;
import com.nexachat.data.ConversationRepository;
import com.nexachat.data.ConversationSummary;
import com.nexachat.data.DeliveryStatus;
import com.nexachat.data.AttachmentSendTicket;
import com.nexachat.data.AttachmentUploadEvent;
import com.nexachat.data.LocalAttachment;
import com.nexachat.data.MessageJump;
import com.nexachat.data.MessageRepository;
import com.nexachat.data.GroupDetail;
import com.nexachat.data.GroupMember;
import com.nexachat.data.MessageMentionCodec;
import com.nexachat.data.MessageSearchResult;
import com.nexachat.data.PeerPresence;
import com.nexachat.data.SettingsRepository;
import com.nexachat.data.TranslationRepository;
import com.nexachat.data.TypingEvent;
import com.nexachat.feature.chat.voice.VoiceRecorder;
import com.nexachat.feature.feed.ShortVideoLinks;
import com.nexachat.feature.media.PendingAttachment;
import com.nexachat.feature.safety.SafetyRepository;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.functions.Consumer;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.PublishSubject;
import io.reactivex.rxjava3.subjects.Subject;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import javax.inject.Inject;

/**
 * Backs {@code chat/{conversationId}}. Repository streams are observed on the
 * main scheduler before they update immutable render state; repository work is
 * subscribed on {@link Schedulers#io()} and all subscriptions are cleared
 * with the ViewModel.
 */
@HiltViewModel
public final class ChatViewModel extends ViewModel {
    private final MutableLiveData<String> clipLinkToCopy = new MutableLiveData<>();

    public enum ErrorOperation {
        INITIAL_HISTORY,
        OLDER_PAGE,
        SEND,
        OTHER
    }

    /** The durable keyset-verification verdict stored for this conversation. */
    public enum KeysetTrust { NONE, VERIFIED, CHANGED }

    /** How the keyset verdict currently constrains sends here. */
    public enum KeysetPause { NONE, CHANGED, DOWNGRADE_BLOCKED, INVALID }

    public static final long TYPING_SEND_INTERVAL_MS = 3_000L;
    public static final long PEER_TYPING_TTL_MS = 5_000L;
    public static final int MIN_SEARCH_CHARS = 2;
    public static final long SEARCH_DEBOUNCE_MS = 300L;
    public static final int SEARCH_PAGE_SIZE = MessageApi.DEFAULT_SEARCH_LIMIT;
    public static final String ERROR_MESSAGE_GONE = "MESSAGE_NOT_FOUND";
    public static final String ERROR_RECALL_WINDOW_EXPIRED = "RECALL_WINDOW_EXPIRED";
    private static final String KEY_INPUT = "chat_input";
    private static final String KEY_MENTIONS = "chat_mentions";
    private static final String KEY_MENTION_ALL_OFFSET = "chat_mention_all_offset";
    private static final String KEY_MENTION_ALL_LENGTH = "chat_mention_all_length";

    private final String conversationId;
    private final SavedStateHandle savedStateHandle;
    private final MessageRepository messageRepository;
    private final ConversationRepository conversationRepository;
    private final AttachmentRepository attachmentRepository;
    private final RealtimeSession session;
    @Nullable private final EphemeralStateRouter ephemeralRouter;
    private final MutableLiveData<RecallWindowConfig> recallWindowConfig =
            new MutableLiveData<>(RecallWindowConfig.DEFAULT);
    private final MutableLiveData<Boolean> serverStarting = new MutableLiveData<>(false);
    @Nullable private final SettingsRepository settingsRepository;
    @Nullable private final KeysetTrustStore keysetTrustStore;
    @Nullable private final SafetyRepository safetyRepository;
    private final MutableLiveData<Set<String>> starredIds =
            new MutableLiveData<>(Set.of());
    /** Per-peer block probe for direct chats; stays false for groups and misses. */
    private final MutableLiveData<Boolean> peerBlocked = new MutableLiveData<>(false);
    private final MutableLiveData<UiState> mutableUiState;
    private final MutableLiveData<ChatEditSession> editSession;
    private boolean editSubmitInFlight;
    private final MutableLiveData<AiOptOutState> aiOptOutState =
            new MutableLiveData<>(new AiOptOutState());
    private final MutableLiveData<WallpaperState> wallpaperState =
            new MutableLiveData<>(new WallpaperState());
    @Nullable private final TranslationRepository translationRepository;
    @Nullable private final ComposerDraftRepository composerDraftRepository;
    private final MutableLiveData<Map<String, TranslationUiState>> translationStates =
            new MutableLiveData<>(java.util.Map.of());
    private final MutableLiveData<TranslatePrefsState> translatePrefsState =
            new MutableLiveData<>(new TranslatePrefsState());
    /** Account-level default resolved from user settings; null until loaded. */
    @Nullable private String accountTargetLang;
    private final io.reactivex.rxjava3.disposables.SerialDisposable accountTargetLangSubscription =
            new io.reactivex.rxjava3.disposables.SerialDisposable();
    private long accountTargetLangGeneration;
    /** Messages already submitted to auto-translate this session. */
    private final java.util.Set<String> autoTranslateRequested = new java.util.HashSet<>();
    private int translationGeneration;
    private static final long TRANSLATION_CACHE_MAX_AGE_MILLIS = 30L * 24 * 60 * 60 * 1000;
    private boolean translationSweepDone;
    private final MutableLiveData<ChatSearchState> mutableSearchState =
            new MutableLiveData<>(new ChatSearchState());
    private final MutableLiveData<List<GroupMember>> mutableGroupMembers =
            new MutableLiveData<>(List.of());
    private Set<String> groupTypingIds = Set.of();
    private final ChatSingleLiveEvent<ChatActionEvent> actionEvents =
            new ChatSingleLiveEvent<>();

    // Voice capture lives here so a configuration change (rotation, theme,
    // font) recreates the view without killing an in-progress recording.
    @Nullable private VoiceRecorder voiceRecorder;
    @Nullable private ExecutorService voiceStartExecutor;
    private boolean voiceRetainedForConfigChange;
    private final ChatSingleLiveEvent<String> jumpTargets = new ChatSingleLiveEvent<>();
    private final ChatSingleLiveEvent<CitationJumpResult> citationJumps = new ChatSingleLiveEvent<>();
    private long messageJumpRequest;
    private final MutableLiveData<Boolean> jumpInFlight = new MutableLiveData<>(false);
    private final AtomicLong jumpInFlightCount = new AtomicLong();
    private final CompositeDisposable disposables = new CompositeDisposable();
    private final SerialDisposable searchDisposable = new SerialDisposable();
    private final SerialDisposable initialHistoryDisposable = new SerialDisposable();
    private final SerialDisposable draftPersistDisposable = new SerialDisposable();
    // Every composer-draft Room write is funneled through this single lane so a
    // slow debounced save can never commit after a send-time clear and
    // resurrect the sent text. Kept out of `disposables` so onCleared() can
    // drain the queued flush instead of cancelling it mid-write.
    private final Subject<Completable> draftWrites =
            PublishSubject.<Completable>create().toSerialized();
    private final Disposable draftWriteLane = draftWrites
            .concatMapCompletable(op -> op.onErrorComplete())
            .subscribe();
    private boolean restoringComposerDraft;
    private boolean composerDraftMayBePersisted;
    private boolean initialHistoryReloadInFlight;
    private final Map<String, CompositeDisposable> uploadDisposables = new LinkedHashMap<>();
    /** Reply id captured when an upload batch starts, keyed by that batch's local ids. */
    private final Map<String, AttachmentSelection> attachmentSelections = new HashMap<>();
    private final Map<String, AlbumSelection> albumSelections = new HashMap<>();
    private final AtomicLong searchGeneration = new AtomicLong();

    private final Map<String, Disposable> typingTtlDisposables = new LinkedHashMap<>();
    private final Map<String, String> activeTypingUsers = new LinkedHashMap<>();
    private final Map<String, Long> latestTypingVersions = new HashMap<>();
    private long typingEventVersion;
    private long typingLifecycleVersion;
    private long searchCursor = -1L;
    private long lastTypingSentMs;
    private long lastReadSeq;
    @Nullable private Long unreadDividerReadSnapshot;
    private boolean loadingOlder;
    private boolean webSocketOpen;
    private boolean restReachable;

    @Inject
    public ChatViewModel(
            SavedStateHandle savedStateHandle,
            MessageRepository messageRepository,
            ConversationRepository conversationRepository,
            AttachmentRepository attachmentRepository,
            RealtimeSession session,
            TokenStore tokenStore,
            EphemeralStateRouter ephemeralRouter,
            @Nullable SettingsRepository settingsRepository,
            KeysetTrustStore keysetTrustStore,
            @Nullable SafetyRepository safetyRepository,
            TranslationRepository translationRepository,
            ComposerDraftRepository composerDraftRepository) {
        this(savedStateHandle, messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, settingsRepository, ephemeralRouter, keysetTrustStore,
                safetyRepository, translationRepository, composerDraftRepository);
    }

    /** Compatibility constructor for existing focused ViewModel tests. */
    public ChatViewModel(
            SavedStateHandle savedStateHandle,
            MessageRepository messageRepository,
            ConversationRepository conversationRepository,
            AttachmentRepository attachmentRepository,
            RealtimeSession session,
            TokenStore tokenStore,
            @Nullable SettingsRepository settingsRepository) {
        this(savedStateHandle, messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, settingsRepository, null, null);
    }

    private ChatViewModel(
            SavedStateHandle savedStateHandle,
            MessageRepository messageRepository,
            ConversationRepository conversationRepository,
            AttachmentRepository attachmentRepository,
            RealtimeSession session,
            TokenStore tokenStore,
            @Nullable SettingsRepository settingsRepository,
            @Nullable EphemeralStateRouter ephemeralRouter,
            @Nullable KeysetTrustStore keysetTrustStore) {
        this(savedStateHandle, messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, settingsRepository, ephemeralRouter, keysetTrustStore,
                null, null);
    }

    private ChatViewModel(
            SavedStateHandle savedStateHandle,
            MessageRepository messageRepository,
            ConversationRepository conversationRepository,
            AttachmentRepository attachmentRepository,
            RealtimeSession session,
            TokenStore tokenStore,
            @Nullable SettingsRepository settingsRepository,
            @Nullable EphemeralStateRouter ephemeralRouter,
            @Nullable KeysetTrustStore keysetTrustStore,
            @Nullable SafetyRepository safetyRepository,
            @Nullable TranslationRepository translationRepository) {
        this(savedStateHandle, messageRepository, conversationRepository, attachmentRepository,
                session, tokenStore, settingsRepository, ephemeralRouter, keysetTrustStore,
                safetyRepository, translationRepository, null);
    }

    private ChatViewModel(
            SavedStateHandle savedStateHandle,
            MessageRepository messageRepository,
            ConversationRepository conversationRepository,
            AttachmentRepository attachmentRepository,
            RealtimeSession session,
            TokenStore tokenStore,
            @Nullable SettingsRepository settingsRepository,
            @Nullable EphemeralStateRouter ephemeralRouter,
            @Nullable KeysetTrustStore keysetTrustStore,
            @Nullable SafetyRepository safetyRepository,
            @Nullable TranslationRepository translationRepository,
            @Nullable ComposerDraftRepository composerDraftRepository) {
        this.savedStateHandle = Objects.requireNonNull(savedStateHandle, "savedStateHandle");
        this.messageRepository = Objects.requireNonNull(messageRepository, "messageRepository");
        this.conversationRepository = Objects.requireNonNull(
                conversationRepository, "conversationRepository");
        this.attachmentRepository = Objects.requireNonNull(
                attachmentRepository, "attachmentRepository");
        this.session = Objects.requireNonNull(session, "session");
        this.ephemeralRouter = ephemeralRouter;
        this.translationRepository = translationRepository;
        this.composerDraftRepository = composerDraftRepository;
        if (tokenStore != null) {
            disposables.add(tokenStore.observeRecallWindowConfig()
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(recallWindowConfig::setValue, ignored -> {}));
        }
        this.settingsRepository = settingsRepository;
        this.keysetTrustStore = keysetTrustStore;
        this.safetyRepository = safetyRepository;
        String savedConversationId = savedStateHandle.get("conversationId");
        this.conversationId = savedConversationId == null ? "" : savedConversationId;
        if (safetyRepository != null && !this.conversationId.isEmpty()) {
            disposables.add(safetyRepository.starredIds(this.conversationId)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(starredIds::setValue, ignored -> { }));
        }
        String input = savedStateHandle.get(KEY_INPUT);
        this.mutableUiState = new MutableLiveData<>(new UiState(
                input == null ? "" : input));
        this.editSession = new MutableLiveData<>(restoreEditSession());
        disposables.add(searchDisposable);
        disposables.add(initialHistoryDisposable);
        disposables.add(draftPersistDisposable);
        observeRepositoryState();
        initializeConversation();
        String clipId = ShortVideoLinks.postId(savedStateHandle.get(ShortVideoLinks.ARG_SHARE_LINK));
        String clipUrl = ShortVideoLinks.shareUrl(clipId);
        String sharedText = clipUrl != null ? clipUrl : savedStateHandle.get("shareText");
        restoreComposerDraftIfNeeded(input, sharedText);
    }

    /** True when the initial-history error screen may offer retry. */
    public static boolean isInitialHistoryErrorRetryable(@Nullable ApiError error) {
        if (error == null) {
            return false;
        }
        if (error instanceof ApiError.InvalidCredentials) {
            return false;
        }
        if (error instanceof ApiError.Unknown unknown) {
            String code = unknown.getCode();
            if (MessageRepository.ERROR_NOT_MEMBER.equals(code)
                    || MessageRepository.ERROR_CONVERSATION_NOT_FOUND.equals(code)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Idempotent reload for the empty-history error path. No-ops when messages are already
     * cached or a reload is already in flight.
     */
    public void reloadInitialHistory() {
        UiState state = currentUiState();
        if (!state.getMessages().isEmpty() || !state.getSending().isEmpty() || initialHistoryReloadInFlight) {
            return;
        }
        beginInitialHistoryReload();
    }

    /** Retries only the operation carried by the current chat error. */
    public void retryChatError() {
        UiState state = currentUiState();
        ChatError error = state.getChatError();
        if (error == null || !state.canRetryError()) {
            return;
        }
        switch (error.getOperation()) {
            case INITIAL_HISTORY -> {
                if (!currentUiState().isLoading()) {
                    beginInitialHistoryReload();
                }
            }
            case OLDER_PAGE -> loadOlder(error.getOldestSequence());
            case SEND -> retryFailed(error.getClientMessageId());
            case OTHER -> { }
        }
    }

    private void beginInitialHistoryReload() {
        if (initialHistoryReloadInFlight) {
            return;
        }
        initialHistoryReloadInFlight = true;
        updateUiState(current -> current.withoutErrorIf(ErrorOperation.INITIAL_HISTORY, null, null)
                .withLoading(true));
        initialHistoryDisposable.set(refreshInitialHistoryPage()
                .doFinally(() -> initialHistoryReloadInFlight = false)
                .subscribe(this::applyInitialHistoryPage, this::applyInitialHistoryFailure));
    }

    public ChatViewModel(
            SavedStateHandle savedStateHandle,
            MessageRepository messageRepository,
            ConversationRepository conversationRepository,
            AttachmentRepository attachmentRepository,
            RealtimeSession session) {
        this(savedStateHandle, messageRepository, conversationRepository,
                attachmentRepository, session, (TokenStore) null,
                (SettingsRepository) null);
    }

    public ChatViewModel(
            SavedStateHandle savedStateHandle,
            MessageRepository messageRepository,
            ConversationRepository conversationRepository,
            AttachmentRepository attachmentRepository,
            RealtimeSession session,
            TokenStore tokenStore) {
        this(savedStateHandle, messageRepository, conversationRepository,
                attachmentRepository, session, tokenStore, (SettingsRepository) null);
    }

    /** Test seam: exercises the keyset pause against a fake trust store. */
    public ChatViewModel(
            SavedStateHandle savedStateHandle,
            MessageRepository messageRepository,
            ConversationRepository conversationRepository,
            AttachmentRepository attachmentRepository,
            RealtimeSession session,
            TokenStore tokenStore,
            KeysetTrustStore keysetTrustStore) {
        this(savedStateHandle, messageRepository, conversationRepository,
                attachmentRepository, session, tokenStore, (SettingsRepository) null,
                (EphemeralStateRouter) null, keysetTrustStore);
    }

    public LiveData<UiState> getUiState() {
        return mutableUiState;
    }

    public LiveData<RecallWindowConfig> getRecallWindowConfig() {
        return recallWindowConfig;
    }

    public LiveData<Boolean> getServerStarting() {
        return serverStarting;
    }

    /** Caller-starred message ids for this conversation (empty without a repository). */
    public LiveData<Set<String>> getStarredIds() {
        return starredIds;
    }

    /** Whether the caller blocked the direct peer; false for groups and misses. */
    public LiveData<Boolean> getPeerBlocked() {
        return peerBlocked;
    }

    /** Idempotent caller-star toggle; failures roll the local marker back. */
    public void toggleStar(@NonNull ChatMessage message) {
        if (safetyRepository == null || message.getId() == null) {
            return;
        }
        Set<String> ids = starredIds.getValue();
        Completable operation = ids != null && ids.contains(message.getId())
                ? safetyRepository.unstarMessage(message.getId(), conversationId)
                : safetyRepository.starMessage(message.getId(), conversationId);
        disposables.add(operation
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> { }, error -> surfaceStreamFailure(error)));
    }

    /** Re-probes the directed block edge for the current direct peer. */
    public void refreshPeerBlocked() {
        UiState state = currentUiState();
        String otherUserId = state == null ? null : state.getOtherUserId();
        if (safetyRepository == null || state == null || state.isGroup()
                || otherUserId == null || otherUserId.isBlank()) {
            peerBlocked.setValue(false);
            return;
        }
        disposables.add(safetyRepository.blockStatus(otherUserId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(peerBlocked::setValue, ignored -> { }));
    }

    /** Removes the caller's block edge on the direct peer, then re-probes. */
    public void unblockPeer() {
        UiState state = currentUiState();
        String otherUserId = state == null ? null : state.getOtherUserId();
        if (safetyRepository == null || otherUserId == null || otherUserId.isBlank()) {
            return;
        }
        disposables.add(safetyRepository.unblockUser(otherUserId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::refreshPeerBlocked, error -> surfaceStreamFailure(error)));
    }

    /** Blocks the direct peer; the callback runs only after the server confirms. */
    public void blockPeer(@Nullable Runnable onBlocked) {
        UiState state = currentUiState();
        String otherUserId = state == null ? null : state.getOtherUserId();
        if (safetyRepository == null || otherUserId == null || otherUserId.isBlank()) {
            return;
        }
        disposables.add(safetyRepository.blockUser(otherUserId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    refreshPeerBlocked();
                    if (onBlocked != null) {
                        onBlocked.run();
                    }
                }, error -> surfaceStreamFailure(error)));
    }

    /** Live per-conversation AI opt-out state used by the settings dialog. */
    public LiveData<AiOptOutState> getAiOptOutState() {
        return aiOptOutState;
    }

    public LiveData<WallpaperState> getWallpaperState() {
        return wallpaperState;
    }

    /** Selects a synced preset wallpaper (R3), clearing any device-local photo override. */
    public void setWallpaperPreset(@Nullable String key, int dim) {
        if (conversationId.isBlank()) return;
        String normalized = key == null || key.isBlank() ? null : key.trim();
        if (normalized == null) {
            resetWallpaper();
            return;
        }
        if (settingsRepository != null) {
            settingsRepository.clearLocalConversationWallpaper(conversationId);
        }
        int clamped = Math.max(0, Math.min(80, dim));
        WallpaperState current = currentWallpaperState();
        wallpaperState.setValue(new WallpaperState(
                normalized, clamped, null, 0L, true, null));
        disposables.add(conversationRepository.setWallpaper(conversationId, normalized, clamped)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?>) {
                                wallpaperState.setValue(new WallpaperState(
                                        normalized, clamped, null, 0L, false, null));
                            } else if (result instanceof Result.Failure<?> failure) {
                                wallpaperState.setValue(current
                                        .withBusy(false)
                                        .withError(failure.getError()));
                            }
                        },
                        error -> wallpaperState.setValue(current
                                .withBusy(false)
                                .withError(toApiError(error)))));
    }

    /** Adjusts the scrim dim on whichever wallpaper mode (synced photo/preset or legacy local) is active. */
    public void setWallpaperDim(int dim) {
        if (conversationId.isBlank()) return;
        int clamped = Math.max(0, Math.min(80, dim));
        WallpaperState current = currentWallpaperState();
        if (current.hasLocalPhoto() && settingsRepository != null && current.getPresetKey() == null) {
            settingsRepository.setLocalConversationWallpaperDim(conversationId, clamped);
            wallpaperState.setValue(current.withDim(clamped).withError(null));
            return;
        }
        if (current.getPresetKey() != null) {
            setWallpaperPreset(current.getPresetKey(), clamped);
        }
    }

    /** Uploads a shared custom gallery wallpaper photo for this conversation (V66). */
    public void setCustomWallpaperUri(@NonNull Uri uri) {
        if (conversationId.isBlank()) return;
        if (settingsRepository != null) {
            settingsRepository.clearLocalConversationWallpaper(conversationId);
        }
        WallpaperState current = currentWallpaperState();
        int initialDim = Math.max(20, current.getDim());
        wallpaperState.setValue(current.withBusy(true).withError(null));
        disposables.add(conversationRepository
                .uploadWallpaperPhoto(conversationId, uri, initialDim)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?> success) {
                                com.nexachat.core.network.dto.WallpaperResponse uploaded =
                                        (com.nexachat.core.network.dto.WallpaperResponse) success.getValue();
                                wallpaperState.setValue(new WallpaperState(
                                        uploaded.getWallpaperKey(),
                                        uploaded.getWallpaperDim(),
                                        null,
                                        0L,
                                        false,
                                        null));
                            } else if (result instanceof Result.Failure<?> failure) {
                                wallpaperState.setValue(current
                                        .withBusy(false)
                                        .withError(failure.getError()));
                            }
                        },
                        error -> wallpaperState.setValue(current
                                .withBusy(false)
                                .withError(toApiError(error)))));
    }

    /** Resets shared conversation wallpaper and any legacy local photo back to the default theme. */
    public void resetWallpaper() {
        if (conversationId.isBlank()) return;
        if (settingsRepository != null) {
            settingsRepository.clearLocalConversationWallpaper(conversationId);
        }
        WallpaperState current = currentWallpaperState();
        wallpaperState.setValue(new WallpaperState(null, 0, null, 0L, true, null));
        disposables.add(conversationRepository.clearWallpaper(conversationId)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?>) {
                                wallpaperState.setValue(new WallpaperState(
                                        null, 0, null, 0L, false, null));
                            } else if (result instanceof Result.Failure<?> failure) {
                                wallpaperState.setValue(current
                                        .withBusy(false)
                                        .withError(failure.getError()));
                            }
                        },
                        error -> wallpaperState.setValue(current
                                .withBusy(false)
                                .withError(toApiError(error)))));
    }

    private void syncWallpaperState(@NonNull UiState uiState) {
        WallpaperState existing = currentWallpaperState();
        syncWallpaperState(uiState, existing.isBusy(), existing.getError());
    }

    private void syncWallpaperState(
            @NonNull UiState uiState, boolean busy, @Nullable ApiError error) {
        String syncedKey = uiState.getWallpaperKey();
        if (syncedKey != null && !syncedKey.isBlank()) {
            wallpaperState.setValue(new WallpaperState(
                    syncedKey, uiState.getWallpaperDim(), null, 0L, busy, error));
            return;
        }
        SettingsRepository.LocalConversationWallpaper local =
                settingsRepository == null || conversationId.isBlank()
                        ? null
                        : settingsRepository.getLocalConversationWallpaper(conversationId);
        String localPath = local == null ? null : local.file().getAbsolutePath();
        long localModified = local == null ? 0L : local.file().lastModified();
        int effectiveDim = local != null ? local.dim() : uiState.getWallpaperDim();
        wallpaperState.setValue(new WallpaperState(
                null, effectiveDim, localPath, localModified, busy, error));
    }

    @NonNull
    private WallpaperState currentWallpaperState() {
        WallpaperState value = wallpaperState.getValue();
        return value == null ? new WallpaperState() : value;
    }

    public LiveData<ChatSearchState> getSearchState() {
        return mutableSearchState;
    }

    public LiveData<List<GroupMember>> getGroupMembers() { return mutableGroupMembers; }

    public MentionDraft getMentionDraft() {
        UiState state = currentUiState();
        String content = state.getInput();
        String json = savedStateHandle.get(KEY_MENTIONS);
        int allOffset = savedStateHandle.get(KEY_MENTION_ALL_OFFSET) == null
                ? -1 : savedStateHandle.get(KEY_MENTION_ALL_OFFSET);
        int allLength = savedStateHandle.get(KEY_MENTION_ALL_LENGTH) == null
                ? 0 : savedStateHandle.get(KEY_MENTION_ALL_LENGTH);
        return MentionDraft.restore(content, MessageMentionCodec.decode(json), allOffset, allLength);
    }

    public void loadGroupMembers() {
        disposables.add(conversationRepository.groupDetail(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof GroupDetail detail) {
                        groupTypingIds = detail.getMembers().stream()
                                .map(GroupMember::getUserId)
                                .collect(java.util.stream.Collectors.toSet());
                        mutableGroupMembers.setValue(detail.getMembers());
                        if (ephemeralRouter != null && currentUiState().isGroup()) {
                            ephemeralRouter.setTypingScope(conversationId, groupTypingIds);
                        }
                    }
                }, this::surfaceStreamFailure));
    }

    public ChatSingleLiveEvent<ChatActionEvent> getActionEvents() {
        return actionEvents;
    }

    public ChatSingleLiveEvent<String> getJumpTargets() {
        return jumpTargets;
    }

    record CitationJumpResult(@NonNull String messageId, @Nullable Long seq, @NonNull MessageJump result) {}

    ChatSingleLiveEvent<CitationJumpResult> getCitationJumps() {
        return citationJumps;
    }

    /** True while a jump target outside the loaded window is still being paged in. */
    public LiveData<Boolean> getJumpInFlight() {
        return jumpInFlight;
    }

    private void observeRepositoryState() {
        disposables.add(messageRepository.messagesFlow(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(messages -> {
                    reconcileTranslations(currentUiState().getMessages(), messages);
                    applyMessages(messages);
                    markNewestIncomingRead(messages);
                    maybeAutoTranslate(messages);
                }, this::surfaceStreamFailure));
        disposables.add(conversationRepository.conversationFlow(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(summary -> summary.ifPresent(this::applyConversation),
                        this::surfaceStreamFailure));
        disposables.add(session.getIsOpen()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(connected -> {
                    webSocketOpen = Boolean.TRUE.equals(connected);
                    updateConnectivityState();
                },
                        this::surfaceStreamFailure));
        Flowable<Boolean> wakeState = session.getIsServerStarting();
        if (wakeState != null) {
            disposables.add(wakeState
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(serverStarting::setValue, this::surfaceStreamFailure));
        }
        Flowable<MessageRepository.UploadProgress> uploadProgress = messageRepository.uploadProgressFlow();
        if (uploadProgress != null) {
            disposables.add(uploadProgress
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(p -> updatePending(rows -> mapPending(rows, p.clientMessageId(),
                                    row -> row.withProgress(p.progress()))),
                            ignored -> { }));
        }
        disposables.add(messageRepository.getRestReachability()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(reachable -> {
                    restReachable = Boolean.TRUE.equals(reachable);
                    updateConnectivityState();
                },
                        this::surfaceStreamFailure));
        if (settingsRepository != null) {
            disposables.add(settingsRepository.getShowSeen()
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(show -> updateUiState(state -> state.withShowSeen(Boolean.TRUE.equals(show))),
                            this::surfaceStreamFailure));
            io.reactivex.rxjava3.core.Flowable<Long> wpRev = settingsRepository.getLocalWallpaperRevision();
            if (wpRev != null) {
                disposables.add(wpRev
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(rev -> syncWallpaperState(currentUiState()),
                                this::surfaceStreamFailure));
            }
        }
        disposables.add(messageRepository.pinsFlow(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(pins -> updateUiState(state -> state.withPins(pins)),
                        this::surfaceStreamFailure));
        disposables.add(messageRepository.getInteractionEvents()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(error -> {
                    if (isKeysetPauseEvent(error)) {
                        // The durable verdict just moved; re-read it so the
                        // notice, the send gate and the failed-row affordances
                        // all follow the new truth.
                        refreshKeysetNotice();
                    }
                    updateUiState(state -> state.withError(error));
                },
                        this::surfaceStreamFailure));
        disposables.add(messageRepository.getSendValidationFailures()
                .filter(failure -> conversationId.equals(failure.conversationId()))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(failure -> updateUiState(state ->
                                state.withSendValidationFailure(failure.clientMessageId())),
                        this::surfaceStreamFailure));
        disposables.add(messageRepository.getTypingEvents()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::onTypingEvent, this::surfaceStreamFailure));
        if (ephemeralRouter != null) {
            disposables.add(ephemeralRouter.selectionChanges()
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(ignored -> clearTypingIndicator(), this::surfaceStreamFailure));
        }
        refreshKeysetNotice();
    }

    private static boolean isKeysetPauseEvent(ApiError error) {
        return error instanceof ApiError.Unknown unknown
                && (MessageRepository.ERROR_E2EE_KEYSET_CHANGED.equals(unknown.getCode())
                || MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED.equals(unknown.getCode())
                || MessageRepository.ERROR_E2EE_KEYSET_INVALID.equals(unknown.getCode()));
    }

    /**
     * Re-reads the durable keyset verdict for this conversation and folds it
     * into render state. Called at open, on every keyset interaction event and
     * whenever the screen returns to the foreground; a read failure leaves the
     * current verdict in place rather than flap the notice.
     */
    public void refreshKeysetNotice() {
        if (keysetTrustStore == null || conversationId.isEmpty()) {
            return;
        }
        disposables.add(messageRepository.currentUserId()
                .subscribeOn(Schedulers.io())
                .flatMapSingle(owner -> messageRepository.keysetPauseCode(owner, conversationId)
                        // The episode marker resolves first: an INVALID probe
                        // can itself flip the durable record to CHANGED, so
                        // the trust read must see the post-probe verdict,
                        // never a pre-flip snapshot.
                        .flatMap(pauseCode -> keysetTrustStore.state(owner, conversationId)
                                .map(record -> new KeysetVerdict(record
                                        .map(r -> r.state() == KeysetTrustStore.TrustState.VERIFIED
                                                ? KeysetTrust.VERIFIED : KeysetTrust.CHANGED)
                                        .orElse(KeysetTrust.NONE),
                                        pauseCode.map(MessageRepository.ERROR_E2EE_KEYSET_INVALID::equals)
                                                .orElse(false)))))
                .defaultIfEmpty(new KeysetVerdict(KeysetTrust.NONE, false))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(verdict -> updateUiState(state -> state.withKeysetVerdict(
                        verdict.trust(), verdict.invalidMarked())),
                        ignored -> { }));
    }

    /** The durable verdict plus the invalid-episode flag read alongside it. */
    private record KeysetVerdict(KeysetTrust trust, boolean invalidMarked) { }

    private void updateConnectivityState() {
        UiState before = currentUiState();
        boolean connected = webSocketOpen || restReachable;
        updateUiState(state -> state.withConnected(connected));
        ChatError error = before.getChatError();
        if (connected && !before.isConnected() && !before.isLoading()
                && error != null && error.getOperation() == ErrorOperation.INITIAL_HISTORY
                && error.getError() instanceof ApiError.Network) {
            beginInitialHistoryReload();
        }
    }

    private void initializeConversation() {
        if (!conversationId.isBlank()) {
            long inbox = conversationRepository.peekMyLastReadSeq(conversationId);
            long memory = messageRepository.peekLocalReadSeq(conversationId);
            long snapshot = UnreadDividerRule.resolveReadWatermark(inbox, memory, null, false);
            if (snapshot > 0L) {
                unreadDividerReadSnapshot = snapshot;
            }
        }
        disposables.add(messageRepository.openConversation(conversationId)
                .subscribeOn(Schedulers.io())
                .andThen(refreshInitialHistoryPage())
                .subscribe(this::applyInitialHistoryPage, this::applyInitialHistoryFailure));
    }

    private Single<Result<com.nexachat.core.network.dto.MessagePageDto>> refreshInitialHistoryPage() {
        return messageRepository.refreshHistory(conversationId, null)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread());
    }

    private void applyInitialHistoryPage(Result<com.nexachat.core.network.dto.MessagePageDto> result) {
        if (result instanceof Result.Success<?> success
                && success.getValue() instanceof com.nexachat.core.network.dto.MessagePageDto page) {
            updateUiState(state -> state.withoutErrorIf(ErrorOperation.INITIAL_HISTORY, null, null)
                    .withHasMore(page.getHasMore()));
        } else if (result instanceof Result.Failure<?> failure) {
            updateUiState(state -> state.withHistoryError(
                    failure.getError(), ErrorOperation.INITIAL_HISTORY, null));
        }
        updateUiState(state -> state.withLoading(false));
    }

    private void applyInitialHistoryFailure(Throwable error) {
        updateUiState(state -> state.withHistoryError(
                toApiError(error), ErrorOperation.INITIAL_HISTORY, null));
        updateUiState(state -> state.withLoading(false));
    }

    private void applyMessages(List<ChatMessage> messages) {
        updateUiState(state -> state.withMessages(messages));
    }

    private void applyConversation(ConversationSummary conversation) {
        if (conversation == null) {
            return;
        }
        AiOptOutState current = aiOptOutState.getValue();
        if (current != null && !current.isBusy()) {
            aiOptOutState.setValue(current.withOptOut(conversation.isAiOptOut()));
        }
        if (ephemeralRouter != null) {
            if (conversation.isGroup()) {
                // Inbox metadata refreshes do not include the member roster.
                ephemeralRouter.setTypingScope(conversationId, groupTypingIds);
            } else if (conversation.getOtherUserId() != null) {
                ephemeralRouter.setTypingScope(conversationId,
                        java.util.Set.of(conversation.getOtherUserId()));
            } else {
                ephemeralRouter.setTypingScope(conversationId, java.util.Set.of());
            }
        }
        updateUiState(state -> state.withConversation(conversation));
        syncWallpaperState(currentUiState());
    }

    /** Reads the caller's own AI opt-out state; called when the settings dialog opens. */
    public void loadAiOptOut() {
        if (conversationId.isBlank()) return;
        AiOptOutState current = currentAiOptOutState();
        aiOptOutState.setValue(current.withLoading(true).withError(null));
        disposables.add(conversationRepository.getAiOptOut(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            AiOptOutState state = currentAiOptOutState().withLoading(false);
                            if (result instanceof Result.Success<?> success) {
                                aiOptOutState.setValue(state.withOptOut(
                                        Boolean.TRUE.equals(success.getValue())).withError(null));
                            } else if (result instanceof Result.Failure<?> failure) {
                                aiOptOutState.setValue(state.withError(failure.getError()));
                            }
                        },
                        error -> aiOptOutState.setValue(currentAiOptOutState()
                                .withLoading(false)
                                .withError(toApiError(error)))));
    }

    /**
     * Writes the AI opt-out through the server first. The switch moves
     * optimistically, then reverts with a visible error if the call fails.
     */
    public void setAiOptOut(boolean optOut) {
        if (conversationId.isBlank()) return;
        AiOptOutState before = currentAiOptOutState();
        if (before.isSaving() || before.getOptOut() == optOut) return;
        aiOptOutState.setValue(before.withSaving(true).withOptOut(optOut).withError(null));
        disposables.add(conversationRepository.setAiOptOut(conversationId, optOut)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            AiOptOutState state = currentAiOptOutState().withSaving(false);
                            if (result instanceof Result.Success<?> success) {
                                aiOptOutState.setValue(state.withOptOut(
                                        Boolean.TRUE.equals(success.getValue())).withError(null));
                            } else if (result instanceof Result.Failure<?> failure) {
                                aiOptOutState.setValue(state
                                        .withOptOut(before.getOptOut())
                                        .withError(failure.getError()));
                            }
                        },
                        error -> aiOptOutState.setValue(currentAiOptOutState()
                                .withSaving(false)
                                .withOptOut(before.getOptOut())
                                .withError(toApiError(error)))));
    }

    // ------------------------------------------------------------------
    // Message translation
    // ------------------------------------------------------------------

    /** Per-message translation UI states keyed by message id. */
    public LiveData<Map<String, TranslationUiState>> getTranslations() {
        return translationStates;
    }

    /** Auto-translate + target-language state used by the settings dialog. */
    public LiveData<TranslatePrefsState> getTranslatePrefsState() {
        return translatePrefsState;
    }

    /** Loads the per-conversation translate prefs and seeds the cache pass. */
    public void loadTranslatePrefs() {
        if (conversationId.isBlank() || translationRepository == null) return;
        translatePrefsState.setValue(currentTranslatePrefsState().withLoading(true));
        disposables.add(translationRepository.getPrefs(conversationId)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            TranslatePrefsState state = currentTranslatePrefsState()
                                    .withLoading(false);
                            if (result instanceof Result.Success<?> success) {
                                com.nexachat.core.network.dto.TranslatePrefsDto dto =
                                        (com.nexachat.core.network.dto.TranslatePrefsDto)
                                                success.getValue();
                                translatePrefsState.setValue(state
                                        .withAutoTranslate(dto.isAutoTranslate())
                                        .withTargetLang(dto.getTargetLang())
                                        .withError(null));
                                seedCachedTranslations();
                            } else if (result instanceof Result.Failure<?> failure) {
                                translatePrefsState.setValue(state.withError(failure.getError()));
                            }
                        },
                        error -> translatePrefsState.setValue(currentTranslatePrefsState()
                                .withLoading(false).withError(toApiError(error)))));
        if (settingsRepository != null) {
            io.reactivex.rxjava3.core.Flowable<String> prefStream =
                    settingsRepository.getTranslateTargetLang();
            if (prefStream != null) {
                String expectedConversationId = conversationId;
                long token = ++accountTargetLangGeneration;
                accountTargetLangSubscription.set(prefStream
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(lang -> {
                            if (token != accountTargetLangGeneration
                                    || !expectedConversationId.equals(conversationId)) {
                                return;
                            }
                            String normalized = lang == null || lang.isBlank() ? null : lang;
                            if (!java.util.Objects.equals(accountTargetLang, normalized)) {
                                accountTargetLang = normalized;
                                if (currentTranslatePrefsState().getTargetLang() == null) {
                                    translationGeneration++;
                                    translationStates.setValue(java.util.Map.of());
                                    autoTranslateRequested.clear();
                                    seedCachedTranslations();
                                }
                            }
                        }, ignored -> { }));
            }
        }
    }

    /** Effective target language: conversation pref → account pref → app locale. */
    @NonNull
    public String effectiveTargetLang() {
        TranslatePrefsState state = currentTranslatePrefsState();
        if (state.getTargetLang() != null && !state.getTargetLang().isBlank()) {
            return state.getTargetLang();
        }
        if (accountTargetLang != null && !accountTargetLang.isBlank()) {
            return accountTargetLang;
        }
        String app = java.util.Locale.getDefault().getLanguage();
        return TranslationLanguages.isSupported(app) ? app : "en";
    }

    /** Manual translate action from the message sheet. */
    public void translateMessage(@NonNull ChatMessage message) {
        if (translationRepository == null || conversationId.isBlank()) return;
        if (!"TEXT".equals(message.getType()) || message.isDeleted() || message.isEncrypted()
                || message.isDecryptFailed() || message.getContent() == null
                || message.getContent().isBlank()) {
            return;
        }
        String target = effectiveTargetLang();
        String messageId = message.getId();
        TranslationUiState request = TranslationUiState.loading(target);
        putTranslation(messageId, request);
        disposables.add(translationRepository.translate(messageId, target)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (isCurrentTranslationRequest(messageId, request)) {
                                applyTranslationResult(messageId, target, result);
                            }
                        },
                        error -> {
                            if (isCurrentTranslationRequest(messageId, request)) {
                                putTranslation(messageId, TranslationUiState.error(target, "UNAVAILABLE"));
                            }
                        }));
    }

    private boolean isCurrentTranslationRequest(String messageId, TranslationUiState request) {
        Map<String, TranslationUiState> states = translationStates.getValue();
        return states != null && states.get(messageId) == request;
    }

    /** Show-original toggles the translation block back off for one message. */
    public void showOriginal(@NonNull ChatMessage message) {
        putTranslation(message.getId(), null);
    }

    /** Retry hook used by the bubble error row. */
    public void retryTranslation(@NonNull ChatMessage message) {
        translateMessage(message);
    }

    /** Whether a translation block is currently visible for the message. */
    public boolean isTranslated(@NonNull String messageId) {
        TranslationUiState state = translationStates.getValue() == null
                ? null : translationStates.getValue().get(messageId);
        return state != null;
    }

    private void applyTranslationResult(
            @NonNull String messageId, @NonNull String target,
            @NonNull Result<com.nexachat.core.network.dto.TranslateResponseDto> result) {
        if (result instanceof Result.Success<?> success) {
            com.nexachat.core.network.dto.TranslateResponseDto dto =
                    (com.nexachat.core.network.dto.TranslateResponseDto) success.getValue();
            if (dto.getText() == null) {
                putTranslation(messageId, TranslationUiState.error(target, "UNAVAILABLE"));
            } else {
                putTranslation(messageId, TranslationUiState.ready(
                        dto.getText(), dto.getSourceLang(), target));
            }
        } else if (result instanceof Result.Failure<?> failure) {
            putTranslation(messageId, TranslationUiState.error(
                    target, errorCodeOf(failure.getError())));
        }
    }

    private void putTranslation(@NonNull String messageId, @Nullable TranslationUiState state) {
        Map<String, TranslationUiState> current = translationStates.getValue();
        Map<String, TranslationUiState> next = new java.util.LinkedHashMap<>(
                current == null ? java.util.Map.of() : current);
        if (state == null) {
            next.remove(messageId);
        } else {
            next.put(messageId, state);
        }
        translationStates.setValue(next);
    }

    /** Toggle for the settings dialog; persists through the server. */
    public void setAutoTranslate(boolean enabled) {
        if (translationRepository == null || conversationId.isBlank()) return;
        TranslatePrefsState before = currentTranslatePrefsState();
        translatePrefsState.setValue(before.withSaving(true)
                .withAutoTranslate(enabled).withError(null));
        disposables.add(translationRepository
                .setPrefs(conversationId, enabled, before.getTargetLang())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            TranslatePrefsState state = currentTranslatePrefsState()
                                    .withSaving(false);
                            if (result instanceof Result.Success<?>) {
                                translatePrefsState.setValue(state.withError(null));
                                if (enabled) seedCachedTranslations();
                            } else if (result instanceof Result.Failure<?> failure) {
                                translatePrefsState.setValue(state
                                        .withAutoTranslate(before.getAutoTranslate())
                                        .withError(failure.getError()));
                            }
                        },
                        error -> translatePrefsState.setValue(currentTranslatePrefsState()
                                .withSaving(false)
                                .withAutoTranslate(before.getAutoTranslate())
                                .withError(toApiError(error)))));
    }

    /** Persists the conversation target language override (null clears it). */
    public void setTranslateTargetLang(@Nullable String targetLang) {
        if (translationRepository == null || conversationId.isBlank()) return;
        TranslatePrefsState before = currentTranslatePrefsState();
        translatePrefsState.setValue(before.withSaving(true)
                .withTargetLang(targetLang).withError(null));
        disposables.add(translationRepository
                .setPrefs(conversationId, before.getAutoTranslate(), targetLang)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            TranslatePrefsState state = currentTranslatePrefsState()
                                    .withSaving(false);
                            if (result instanceof Result.Success<?>) {
                                translatePrefsState.setValue(state.withError(null));
                                // Shown translations are in the old language: drop them and
                                // load (or auto-translate) the new target.
                                translationGeneration++;
                                translationStates.setValue(java.util.Map.of());
                                autoTranslateRequested.clear();
                                seedCachedTranslations();
                            } else if (result instanceof Result.Failure<?> failure) {
                                translatePrefsState.setValue(state
                                        .withTargetLang(before.getTargetLang())
                                        .withError(failure.getError()));
                            }
                        },
                        error -> translatePrefsState.setValue(currentTranslatePrefsState()
                                .withSaving(false)
                                .withTargetLang(before.getTargetLang())
                                .withError(toApiError(error)))));
    }

    /** Glossary read for the editor dialog. */
    @NonNull
    public Single<Result<com.nexachat.core.network.dto.TranslationGlossaryDto>> loadGlossary() {
        if (translationRepository == null) {
            return Single.just(Result.failure(new ApiError.Unknown("UNAVAILABLE")));
        }
        return translationRepository.getGlossary(conversationId);
    }

    /** Glossary write-through for the editor dialog. */
    @NonNull
    public Single<Result<com.nexachat.core.network.dto.TranslationGlossaryDto>> saveGlossary(
            @NonNull java.util.List<com.nexachat.core.network.dto.TranslationGlossaryDto.Term> terms) {
        if (translationRepository == null) {
            return Single.just(Result.failure(new ApiError.Unknown("UNAVAILABLE")));
        }
        return translationRepository.putGlossary(conversationId, terms)
                .observeOn(AndroidSchedulers.mainThread())
                .doOnSuccess(result -> {
                    if (result instanceof Result.Success<?>) {
                        // The server keys translations by glossary, so local copies made
                        // under the old glossary would keep serving stale wording.
                        translationGeneration++;
                        translationStates.setValue(java.util.Map.of());
                        autoTranslateRequested.clear();
                        disposables.add(translationRepository.invalidateConversation(conversationId)
                                .subscribe(() -> { }, ignored -> { }));
                    }
                });
    }

    /**
     * Seeds visible translations from Room for the current target, then
     * auto-translates missing incoming messages when the pref is on.
     */
    private void seedCachedTranslations() {
        if (translationRepository == null) return;
        if (!translationSweepDone) {
            translationSweepDone = true;
            disposables.add(translationRepository.sweepExpired(TRANSLATION_CACHE_MAX_AGE_MILLIS)
                    .subscribe(() -> { }, ignored -> { }));
        }
        int generation = translationGeneration;
        String target = effectiveTargetLang();
        UiState state = currentUiState();
        java.util.List<ChatMessage> messages = state.getMessages();
        java.util.List<String> ids = new java.util.ArrayList<>(messages.size());
        for (ChatMessage message : messages) {
            if ("TEXT".equals(message.getType()) && !message.isDeleted()
                    && !message.isEncrypted() && !message.isDecryptFailed()) {
                ids.add(message.getId());
            }
        }
        disposables.add(translationRepository.cachedTranslations(ids, target)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(cached -> {
                    if (generation != translationGeneration || !target.equals(effectiveTargetLang())) {
                        return;
                    }
                    for (com.nexachat.core.database.MessageTranslationEntity row : cached) {
                        TranslationUiState existing = translationStates.getValue() == null
                                ? null : translationStates.getValue().get(row.getMessageId());
                        if (existing == null || existing.getStatus() != TranslationUiState.Status.READY) {
                            putTranslation(row.getMessageId(), TranslationUiState.ready(
                                    row.getTranslatedText(), row.getSourceLang(), target));
                        }
                    }
                    maybeAutoTranslate(messages);
                }, ignored -> { }));
    }

    /**
     * Auto-translate pass over the latest page: incoming text messages not
     * yet translated/loading get batched (cap 20 per call, matching the API).
     */
    private void maybeAutoTranslate(@NonNull java.util.List<ChatMessage> messages) {
        if (translationRepository == null || conversationId.isBlank()) return;
        if (!currentTranslatePrefsState().getAutoTranslate()) return;
        int generation = translationGeneration;
        String target = effectiveTargetLang();
        java.util.List<String> pendingIds = new java.util.ArrayList<>();
        Map<String, TranslationUiState> states = translationStates.getValue() == null
                ? java.util.Map.of() : translationStates.getValue();
        for (int i = messages.size() - 1; i >= 0 && pendingIds.size() < 20; i--) {
            ChatMessage message = messages.get(i);
            if (message.getMine() || !"TEXT".equals(message.getType()) || message.isDeleted()
                    || message.isEncrypted() || message.isDecryptFailed()
                    || message.getContent() == null || message.getContent().isBlank()
                    || states.containsKey(message.getId())
                    || autoTranslateRequested.contains(message.getId())) {
                continue;
            }
            pendingIds.add(message.getId());
        }
        if (pendingIds.isEmpty()) return;
        autoTranslateRequested.addAll(pendingIds);
        disposables.add(translationRepository
                .translateBatch(conversationId, pendingIds, target)
                .map(result -> {
                    java.util.Map<String, com.nexachat.core.network.dto
                            .TranslateBatchResponse.Item> byId = new java.util.HashMap<>();
                    if (result instanceof Result.Success<?>) {
                        com.nexachat.core.network.dto.TranslateBatchResponse body =
                                (com.nexachat.core.network.dto.TranslateBatchResponse)
                                        successValue(result);
                        if (body != null && body.getResults() != null) {
                            for (com.nexachat.core.network.dto.TranslateBatchResponse.Item
                                    item : body.getResults()) {
                                if (item.getMessageId() != null) {
                                    byId.put(item.getMessageId(), item);
                                }
                            }
                        }
                    }
                    return byId;
                })
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(byId -> {
                    if (generation != translationGeneration
                            || !target.equals(effectiveTargetLang())) {
                        return;
                    }
                    for (String id : pendingIds) {
                        com.nexachat.core.network.dto.TranslateBatchResponse.Item item =
                                byId.get(id);
                        if (item != null && item.getText() != null) {
                            putTranslation(id, TranslationUiState.ready(
                                    item.getText(), item.getSourceLang(), target));
                        } else if (item != null && item.getError() != null) {
                            autoTranslateRequested.remove(id);
                            putTranslation(id, TranslationUiState.error(target, item.getError()));
                        } else {
                            // Request-level failure or an omitted id: allow a later retry.
                            autoTranslateRequested.remove(id);
                        }
                    }
                }, ignored -> {
                    if (generation == translationGeneration
                            && target.equals(effectiveTargetLang())) {
                        pendingIds.forEach(autoTranslateRequested::remove);
                    }
                }));
    }

    /**
     * Drops translation state whose source text changed (edit), vanished
     * (recall/delete), or became non-translatable. Room rows keyed by the old
     * changeVersion are unreachable anyway; this keeps the in-memory map and
     * retry dedupe consistent and sweeps the orphan rows.
     */
    private void reconcileTranslations(
            @Nullable java.util.List<ChatMessage> previous,
            @NonNull java.util.List<ChatMessage> next) {
        Map<String, TranslationUiState> states = translationStates.getValue();
        if (states == null || states.isEmpty()) return;
        Map<String, ChatMessage> prevById = new java.util.HashMap<>();
        if (previous != null) {
            for (ChatMessage message : previous) {
                prevById.put(message.getId(), message);
            }
        }
        Map<String, ChatMessage> nextById = new java.util.HashMap<>();
        for (ChatMessage message : next) {
            nextById.put(message.getId(), message);
        }
        for (String id : new java.util.ArrayList<>(states.keySet())) {
            ChatMessage current = nextById.get(id);
            ChatMessage before = prevById.get(id);
            boolean stale = current == null
                    || current.isDeleted() || !"TEXT".equals(current.getType())
                    || (before != null
                            && !java.util.Objects.equals(before.getContent(), current.getContent()));
            if (stale) {
                putTranslation(id, null);
                autoTranslateRequested.remove(id);
                if (translationRepository != null) {
                    disposables.add(translationRepository.invalidate(id)
                            .subscribe(() -> { }, ignored -> { }));
                }
            }
        }
    }

    private Object successValue(Result<?> result) {
        return result instanceof Result.Success<?> s ? s.getValue() : null;
    }

    private String errorCodeOf(@NonNull ApiError error) {
        if (error instanceof ApiError.RateLimited) return "RATE_LIMITED";
        if (error instanceof ApiError.Network) return "NETWORK";
        if (error instanceof ApiError.Timeout) return "TIMEOUT";
        if (error instanceof ApiError.Unknown response) {
            String code = response.getCode();
            if ("AI_CONSENT_REQUIRED".equals(code)
                    || "AI_OPTED_OUT".equals(code)
                    || "E2EE_AI_UNAVAILABLE".equals(code)
                    || "TRANSLATION_UNSUPPORTED".equals(code)) {
                return code;
            }
        }
        return "UNAVAILABLE";
    }

    private TranslatePrefsState currentTranslatePrefsState() {
        TranslatePrefsState state = translatePrefsState.getValue();
        return state == null ? new TranslatePrefsState() : state;
    }

    /** Mutes this conversation until {@code until}, or forever when null. */
    public void muteConversation(@Nullable java.time.Instant until) {
        runPreference(
                until == null
                        ? conversationRepository.muteConversationForever(conversationId)
                        : conversationRepository.muteConversation(conversationId, until),
                ChatActionEvent.PreferenceChanged.Kind.MUTED,
                this::unmuteConversation);
    }

    /** One-tap unmute. */
    public void unmuteConversation() {
        runPreference(
                conversationRepository.unmuteConversation(conversationId),
                ChatActionEvent.PreferenceChanged.Kind.UNMUTED,
                null);
    }

    /** Sets or clears the disappearing-message timer; {@code seconds} 0 turns it off. */
    public void setDisappearing(int seconds) {
        if (conversationId.isBlank()) return;
        disposables.add(conversationRepository.setDisappearing(conversationId, seconds)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Failure<?> failure) {
                                updateUiState(state -> state.withError(failure.getError()));
                            }
                        },
                        error -> updateUiState(state -> state.withError(toApiError(error)))));
    }

    void updateGroupAvatar(@NonNull Uri uri) {
        UiState state = currentUiState();
        if (!state.isGroup() || !state.getCanPin()) return;
        runPreference(conversationRepository.setGroupAvatar(conversationId, uri),
                ChatActionEvent.PreferenceChanged.Kind.AVATAR_UPDATED, null);
    }

    /** Archives or restores this conversation for the caller. */
    public void setConversationArchived(boolean archived) {
        runPreference(
                conversationRepository.setConversationArchived(conversationId, archived),
                archived
                        ? ChatActionEvent.PreferenceChanged.Kind.ARCHIVED
                        : ChatActionEvent.PreferenceChanged.Kind.UNARCHIVED,
                () -> setConversationArchived(!archived));
    }

    private void runPreference(
            Single<Result<Void>> request,
            ChatActionEvent.PreferenceChanged.Kind successKind,
            @Nullable Runnable undo) {
        if (conversationId.isBlank()) return;
        disposables.add(request
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (result instanceof Result.Success<?>) {
                                actionEvents.emit(
                                        new ChatActionEvent.PreferenceChanged(successKind, undo));
                            } else if (result instanceof Result.Failure<?> failure) {
                                updateUiState(state -> state.withError(failure.getError()));
                            }
                        },
                        error -> updateUiState(state -> state.withError(toApiError(error)))));
    }

    private AiOptOutState currentAiOptOutState() {
        AiOptOutState state = aiOptOutState.getValue();
        return state == null ? new AiOptOutState() : state;
    }

    /** Read watermark retained for the unread divider before this screen marks messages read. */
    public long peekLocalReadSeq() {
        return conversationId.isBlank() ? 0L : messageRepository.peekLocalReadSeq(conversationId);
    }

    @Nullable
    public Long getUnreadDividerReadSnapshot() {
        return unreadDividerReadSnapshot;
    }

    public long peekMyLastReadSeq() {
        return conversationId.isBlank()
                ? 0L
                : conversationRepository.peekMyLastReadSeq(conversationId);
    }

    private void markNewestIncomingRead(List<ChatMessage> messages) {
        long newestIncoming = -1L;
        for (ChatMessage message : messages) {
            Long sequence = message.getSeq();
            if (!message.getMine() && sequence != null && sequence > newestIncoming) {
                newestIncoming = sequence;
            }
        }
        if (newestIncoming <= lastReadSeq) {
            return;
        }
        lastReadSeq = newestIncoming;
        disposables.add(messageRepository.sendRead(conversationId, newestIncoming)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> { }, this::surfaceStreamFailure));
    }

    /** Resolve display names from the roster, falling back to named STOMP events. */
    List<String> typingNames() {
        List<String> names = new ArrayList<>();
        List<GroupMember> members = mutableGroupMembers.getValue();
        activeTypingUsers.forEach((id, fallback) -> {
            String name = fallback;
            if (members != null) {
                for (GroupMember member : members) {
                    if (id.equals(member.getUserId()) && !member.getDisplayName().isBlank()) {
                        name = member.getDisplayName();
                        break;
                    }
                }
            }
            if (name != null && !name.isBlank()) names.add(name.trim());
        });
        return names;
    }

    private void onTypingEvent(TypingEvent event) {
        if (!conversationId.equals(event.getConversationId())) {
            return;
        }
        String typingUser = event.getUserId() == null ? "\u0000" : event.getUserId();
        long eventVersion = ++typingEventVersion;
        latestTypingVersions.put(typingUser, eventVersion);
        if (!event.isActive()) {
            clearTypingUser(typingUser);
            return;
        }
        Long expiresAt = event.getExpiresAtEpochMs();
        long ttlMs = expiresAt == null
                ? PEER_TYPING_TTL_MS
                : Math.min(PEER_TYPING_TTL_MS, Math.max(0L, expiresAt - System.currentTimeMillis()));
        if (ttlMs <= 0L) {
            clearTypingUser(typingUser);
            return;
        }
        long lifecycleVersion = typingLifecycleVersion;
        disposables.add(messageRepository.isMine(event.getUserId())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(isMine -> {
                    if (isMine || lifecycleVersion != typingLifecycleVersion
                            || !Objects.equals(latestTypingVersions.get(typingUser), eventVersion)) {
                        return;
                    }
                    activeTypingUsers.put(typingUser, event.getDisplayName());
                    updateUiState(state -> state.withPeerTyping(true));
                    Disposable oldTimer = typingTtlDisposables.remove(typingUser);
                    if (oldTimer != null) oldTimer.dispose();
                    Disposable timer = Flowable.timer(
                                    ttlMs, TimeUnit.MILLISECONDS, Schedulers.computation())
                            .observeOn(AndroidSchedulers.mainThread())
                            .subscribe(ignored -> expireTypingUser(
                                            typingUser, eventVersion, lifecycleVersion),
                                    this::surfaceStreamFailure);
                    typingTtlDisposables.put(typingUser, timer);
                    disposables.add(timer);
                }, this::surfaceStreamFailure));
    }

    // ---- user actions ----

    public void onInputChange(String value) {
        updateUiState(state -> state.withInput(value));
        // The SavedStateHandle is owned by the constructor but intentionally
        // does not leak into the ViewModel's public API.
        savedState().set(KEY_INPUT, value);
        if (value.isBlank()) clearOwnTypingSignal();
        long now = System.currentTimeMillis();
        if (!value.isBlank() && now - lastTypingSentMs >= TYPING_SEND_INTERVAL_MS) {
            lastTypingSentMs = now;
            if (ephemeralRouter != null) ephemeralRouter.sendTyping(conversationId);
            else session.sendTyping(conversationId);
        }
    }

    private void clearOwnTypingSignal() {
        if (ephemeralRouter != null) ephemeralRouter.clearTyping(conversationId);
    }

    private void clearTypingIndicator() {
        typingLifecycleVersion++;
        for (Disposable timer : typingTtlDisposables.values()) timer.dispose();
        typingTtlDisposables.clear();
        activeTypingUsers.clear();
        latestTypingVersions.clear();
        updateUiState(state -> state.withPeerTyping(false));
    }

    private void clearTypingUser(String userId) {
        Disposable timer = typingTtlDisposables.remove(userId);
        if (timer != null) timer.dispose();
        activeTypingUsers.remove(userId);
        updateUiState(state -> state.withPeerTyping(!activeTypingUsers.isEmpty()));
    }

    private void expireTypingUser(String userId, long eventVersion, long lifecycleVersion) {
        if (lifecycleVersion != typingLifecycleVersion
                || !Objects.equals(latestTypingVersions.get(userId), eventVersion)) return;
        typingTtlDisposables.remove(userId);
        activeTypingUsers.remove(userId);
        updateUiState(state -> state.withPeerTyping(!activeTypingUsers.isEmpty()));
    }

    public void onComposerDraftChange(MentionDraft draft) {
        MentionDraft safe = draft == null ? MentionDraft.empty("") : draft;
        savedStateHandle.set(KEY_MENTIONS, MessageMentionCodec.encode(safe.getMentions()));
        savedStateHandle.set(KEY_MENTION_ALL_OFFSET, safe.getMentionAllOffset());
        savedStateHandle.set(KEY_MENTION_ALL_LENGTH, safe.getMentionAllLength());
        onInputChange(safe.getContent());
        persistComposerDraftDebounced(safe);
    }

    private void restoreComposerDraftIfNeeded(@Nullable String savedInput, @Nullable String clipLink) {
        if (composerDraftRepository == null || conversationId.isBlank()) {
            stageSharedClip(clipLink, false);
            return;
        }
        if (savedInput != null && !savedInput.isEmpty()) {
            stageSharedClip(clipLink, false);
            return;
        }
        disposables.add(composerDraftRepository.load(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(draft -> {
                    if (getMentionDraft().getContent().isEmpty()) {
                        composerDraftMayBePersisted = true;
                        restoringComposerDraft = true;
                        onComposerDraftChange(draft);
                        restoringComposerDraft = false;
                    }
                    stageSharedClip(clipLink, true);
                }, ignored -> stageSharedClip(clipLink, false), () -> stageSharedClip(clipLink, true)));
    }

    private void stageSharedClip(@Nullable String clipLink, boolean draftReadable) {
        if (clipLink == null) return;
        savedStateHandle.set(ShortVideoLinks.ARG_SHARE_LINK, null);
        if (draftReadable && !isEditing() && getMentionDraft().getContent().isEmpty()) {
            onComposerDraftChange(MentionDraft.empty(clipLink));
        } else {
            clipLinkToCopy.setValue(clipLink);
        }
    }

    LiveData<String> getClipLinkToCopy() { return clipLinkToCopy; }

    void onClipCopyPromptShown() { clipLinkToCopy.setValue(null); }

    private void persistComposerDraftDebounced(@NonNull MentionDraft draft) {
        if (composerDraftRepository == null || conversationId.isBlank() || restoringComposerDraft) {
            return;
        }
        if (!draft.getContent().isEmpty()) {
            composerDraftMayBePersisted = true;
        }
        draftPersistDisposable.set(
                Completable.timer(400, TimeUnit.MILLISECONDS, Schedulers.io())
                        .subscribe(() -> draftWrites.onNext(
                                composerDraftRepository.save(conversationId, draft)),
                                ignored -> {}));
    }

    private void clearPersistedComposerDraft() {
        if (composerDraftRepository == null || conversationId.isBlank()) {
            return;
        }
        draftPersistDisposable.set(Disposable.empty());
        draftWrites.onNext(composerDraftRepository.clear(conversationId));
    }

    /**
     * Persists the current composer draft immediately, cancelling the pending
     * debounce. Called on pause/stop so a draft is never lost before
     * {@link #onCleared()}. An empty draft deletes the stored row; the write is
     * skipped entirely when nothing was ever drafted or restored.
     */
    public void flushComposerDraft() {
        if (composerDraftRepository == null || conversationId.isBlank()) {
            return;
        }
        MentionDraft draft = getMentionDraft();
        if (draft.getContent().isEmpty() && !composerDraftMayBePersisted) {
            return;
        }
        draftPersistDisposable.set(Disposable.empty());
        draftWrites.onNext(composerDraftRepository.save(conversationId, draft));
    }

    private SavedStateHandle savedState() {
        return savedStateHandle;
    }

    /** Optimistic send — the outbox row renders SENDING immediately. */
    public void send() {
        UiState state = currentUiState();
        KeysetPause pause = state.getKeysetPause();
        if (pause != KeysetPause.NONE) {
            // The durable verdict refuses this send before the outbox row is
            // even written; keep the draft in the box and re-announce the
            // reason instead of minting another FAILED row.
            updateUiState(current -> current.withError(new ApiError.Unknown(
                    switch (pause) {
                        case CHANGED -> MessageRepository.ERROR_E2EE_KEYSET_CHANGED;
                        case INVALID -> MessageRepository.ERROR_E2EE_KEYSET_INVALID;
                        default -> MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED;
                    })));
            return;
        }
        MentionDraft original = getMentionDraft();
        MentionDraft draft = original.trimmed();
        String text = draft.getContent();
        if (text.isEmpty()) {
            clearOwnTypingSignal();
            return;
        }
        clearOwnTypingSignal();
        ReplyTarget replyTarget = state.getReplyTarget();
        String replyToId = replyTarget == null ? null : replyTarget.getMessageId();
        // Keep a durable copy of the text until the outbox row exists: a kill
        // between clearing the box and the insert used to drop the message
        // with no draft and no outbox row.
        flushComposerDraft();
        savedState().set(KEY_INPUT, "");
        clearMentionDraft();
        updateUiState(current -> current.withInput("").withReplyTarget(null));
        io.reactivex.rxjava3.core.Completable send = draft.getMentions().isEmpty() && !draft.isMentionAll()
                ? messageRepository.send(conversationId, text, replyToId, MessageDto.TYPE_TEXT, List.of())
                : messageRepository.send(conversationId, text, replyToId, MessageDto.TYPE_TEXT,
                        List.of(), draft.getMentions(), draft.isMentionAll());
        disposables.add(send
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    clearUiError(ErrorOperation.SEND, null, null);
                    clearPersistedComposerDraft();
                },
                        error -> {
                            boolean queued = error instanceof MessageRepository.QueuedForDeliveryException;
                            Throwable surface = queued ? error.getCause() : error;
                            // Only an unqueued refusal belongs back in the box, and
                            // never over text the user typed after pressing send.
                            if (!queued && currentUiState().getInput().isEmpty()) {
                                restoreComposerDraft(original, replyTarget);
                            }
                            updateUiState(current -> current.withSendError(toApiError(surface), null));
                        }));
    }

    private void restoreComposerDraft(@NonNull MentionDraft draft, @Nullable ReplyTarget replyTarget) {
        savedState().set(KEY_INPUT, draft.getContent());
        savedStateHandle.set(KEY_MENTIONS, MessageMentionCodec.encode(draft.getMentions()));
        savedStateHandle.set(KEY_MENTION_ALL_OFFSET, draft.getMentionAllOffset());
        savedStateHandle.set(KEY_MENTION_ALL_LENGTH, draft.getMentionAllLength());
        updateUiState(current -> current.withInput(draft.getContent()).withReplyTarget(replyTarget));
        persistComposerDraftDebounced(draft);
    }

    /**
     * Clears the composer box, mention state, and the persisted draft when the
     * draft was consumed outside {@link #send()} (scheduled send). Mirrors the
     * post-send clearing exactly.
     */
    public void clearComposerDraft() {
        clearOwnTypingSignal();
        savedState().set(KEY_INPUT, "");
        clearMentionDraft();
        clearPersistedComposerDraft();
        updateUiState(current -> current.withInput("").withReplyTarget(null));
    }

    /**
     * Shares a parsed location/contact payload as an ordinary TEXT message —
     * same keyset refusal, outbox, sync and E2EE path as {@link #send()}.
     * The composer draft is untouched; the pending reply target is consumed.
     */
    public void sendSharedContent(@NonNull SharedContent.Shared shared) {
        UiState state = currentUiState();
        KeysetPause pause = state.getKeysetPause();
        if (pause != KeysetPause.NONE) {
            updateUiState(current -> current.withError(new ApiError.Unknown(
                    switch (pause) {
                        case CHANGED -> MessageRepository.ERROR_E2EE_KEYSET_CHANGED;
                        case INVALID -> MessageRepository.ERROR_E2EE_KEYSET_INVALID;
                        default -> MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED;
                    })));
            return;
        }
        ReplyTarget replyTarget = state.getReplyTarget();
        String replyToId = replyTarget == null ? null : replyTarget.getMessageId();
        updateUiState(current -> current.withReplyTarget(null));
        io.reactivex.rxjava3.core.Completable send = messageRepository.send(
                conversationId,
                SharedContent.encode(shared),
                replyToId,
                MessageDto.TYPE_TEXT,
                List.of());
        disposables.add(send
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> clearUiError(ErrorOperation.SEND, null, null),
                        error -> updateUiState(current -> current.withSendError(toApiError(error), null))));
    }

    /** Tap a FAILED bubble to requeue it in the outbox. */
    public void retryFailed(String clientMessageId) {
        if (currentUiState().getKeysetPause() != KeysetPause.NONE) {
            // Bubble-level retry affordances already hide while paused; this
            // guards the chat-error retry path reaching the same refusal.
            return;
        }
        clearUiError(ErrorOperation.SEND, null, clientMessageId);
        disposables.add(messageRepository.retry(clientMessageId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {},
                        error -> updateUiState(state -> state.withSendError(
                                toApiError(error), clientMessageId))));
    }

    /** Loads a bounded history window before emitting the one-shot scroll target. */
    public void jumpToMessage(String messageId) {
        jumpToMessage(messageId, null);
    }

    /**
     * Loads history around {@code messageId} before emitting the scroll target.
     * When {@code targetSeq} is provided (e.g. from Ask citations), history loading
     * pages contiguously or jumps around {@code targetSeq} beyond {@link MessageRepository#MAX_JUMP_PAGES}.
     * Targets outside the loaded window can take noticeable time to page in, so
     * {@link #getJumpInFlight()} reports them while they load.
     */
    public void jumpToMessage(String messageId, @Nullable Long targetSeq) {
        loadMessageJump(messageId, targetSeq, jump -> {
            if (jump == MessageJump.Found.INSTANCE) {
                jumpTargets.emit(messageId);
            } else if (jump == MessageJump.NotFound.INSTANCE) {
                updateUiState(state -> state.withError(new ApiError.Unknown(ERROR_MESSAGE_GONE)));
            } else if (jump instanceof MessageJump.Failed failed) {
                updateUiState(state -> state.withError(failed.getError()));
            }
        }, this::surfaceStreamFailure);
    }

    /** Reports Ask source outcomes separately from timeline errors. */
    void jumpToCitation(@NonNull String messageId, @Nullable Long targetSeq) {
        Consumer<MessageJump> report = result ->
                citationJumps.emit(new CitationJumpResult(messageId, targetSeq, result));
        loadMessageJump(messageId, targetSeq, report,
                failure -> report.accept(new MessageJump.Failed(toApiError(failure))));
    }

    private void loadMessageJump(String messageId, @Nullable Long targetSeq,
            Consumer<MessageJump> onResult, Consumer<Throwable> onFailure) {
        long request = ++messageJumpRequest;
        Single<MessageJump> loader = targetSeq != null && targetSeq > 0L
                ? messageRepository.loadUntilLoaded(
                        conversationId, messageId, targetSeq, MessageRepository.MAX_JUMP_PAGES)
                : messageRepository.loadUntilLoaded(
                        conversationId, messageId, MessageRepository.MAX_JUMP_PAGES);
        boolean pagesExpected = !isMessageInWindow(messageId);
        if (pagesExpected) {
            jumpInFlightCount.incrementAndGet();
            jumpInFlight.setValue(true);
        }
        disposables.add(loader
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .doFinally(() -> {
                    if (pagesExpected && jumpInFlightCount.decrementAndGet() <= 0) {
                        jumpInFlight.setValue(false);
                    }
                })
                .subscribe(
                        result -> {
                            if (request == messageJumpRequest) onResult.accept(result);
                        },
                        failure -> {
                            if (request == messageJumpRequest) onFailure.accept(failure);
                        }));
    }

    private boolean isMessageInWindow(String messageId) {
        if (messageId == null) {
            return true;
        }
        for (ChatMessage message : currentUiState().getMessages()) {
            if (messageId.equals(message.getId())) {
                return true;
            }
        }
        return false;
    }

    /** Server edit affordance: own, delivered, live TEXT messages only. Encrypted
     *  messages cannot be re-keyed per recipient, so the server rejects edits. */
    public boolean canEdit(ChatMessage message) {
        return message.getMine()
                && ChatBubbleRules.isMessageReplyable(message.getStatus())
                && !message.isDeleted()
                && !message.isEncrypted()
                && MessageDto.TYPE_TEXT.equals(message.getType());
    }

    /** Delete is author-only but includes attachment messages. */
    public boolean canDelete(ChatMessage message) {
        return message.getMine()
                && ChatBubbleRules.isMessageReplyable(message.getStatus())
                && !message.isDeleted();
    }

    public void editMessage(String messageId, String newContent) {
        String trimmed = newContent.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        disposables.add(messageRepository.editMessage(conversationId, messageId, trimmed)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof Result.Success<?>) {
                        actionEvents.emit(new ChatActionEvent.MessageEdited(messageId));
                    } else if (result instanceof Result.Failure<?> failure) {
                        updateUiState(state -> state.withError(failure.getError()));
                    }
                }, this::surfaceStreamFailure));
    }

    public void editMessage(String messageId, MentionDraft draft) {
        MentionDraft trimmed = draft == null ? MentionDraft.empty("") : draft.trimmed();
        if (trimmed.getContent().isEmpty()) return;
        disposables.add(messageRepository.editMessage(conversationId, messageId,
                        trimmed.getContent(), trimmed.getMentions(), trimmed.isMentionAll())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof Result.Success<?>) {
                        actionEvents.emit(new ChatActionEvent.MessageEdited(messageId));
                    } else if (result instanceof Result.Failure<?> failure) {
                        updateUiState(state -> state.withError(failure.getError()));
                    }
                }, this::surfaceStreamFailure));
    }

    public LiveData<ChatEditSession> getEditSession() {
        return editSession;
    }

    @Nullable
    public ChatEditSession currentEditSession() {
        return editSession.getValue();
    }

    public boolean isEditing() {
        return currentEditSession() != null;
    }

    public MentionDraft currentEditDraft() {
        ChatEditSession current = currentEditSession();
        return current == null ? MentionDraft.empty("") : current.getDraft();
    }

    /** Opens an edit without replacing the ordinary composer draft. */
    public void beginEdit(ChatMessage message) {
        if (message == null || !canEdit(message)) {
            return;
        }
        String content = message.getContent() == null ? "" : message.getContent();
        publishEditSession(new ChatEditSession(
                message.getId(),
                content,
                MentionDraft.fromMessage(content, message.getMentions(), message.isMentionAll())));
    }

    public void onEditDraftChange(@Nullable MentionDraft draft) {
        ChatEditSession current = currentEditSession();
        if (current == null) {
            return;
        }
        publishEditSession(current.withDraft(draft == null ? MentionDraft.empty("") : draft));
    }

    /** Drops the edit and leaves the ordinary composer draft in place. */
    public void cancelEdit() {
        editSubmitInFlight = false;
        publishEditSession(null);
    }

    /**
     * Saves the current edit. The draft stays until the save succeeds, and a
     * failure or a second result does not clear the ordinary composer draft.
     */
    public void submitEdit() {
        if (editSubmitInFlight) {
            return;
        }
        ChatEditSession current = currentEditSession();
        if (current == null) {
            return;
        }
        MentionDraft trimmed = current.getDraft().trimmed();
        if (trimmed.getContent().isEmpty()) {
            return;
        }
        String messageId = current.getMessageId();
        editSubmitInFlight = true;
        disposables.add(messageRepository.editMessage(conversationId, messageId,
                        trimmed.getContent(), trimmed.getMentions(), trimmed.isMentionAll())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    editSubmitInFlight = false;
                    if (result instanceof Result.Success<?>) {
                        clearEditIfMatches(messageId, trimmed);
                        actionEvents.emit(new ChatActionEvent.MessageEdited(messageId));
                    } else if (result instanceof Result.Failure<?> failure) {
                        updateUiState(state -> state.withError(failure.getError()));
                    }
                }, error -> {
                    editSubmitInFlight = false;
                    surfaceStreamFailure(error);
                }));
    }

    private void clearEditIfMatches(String messageId, MentionDraft submitted) {
        ChatEditSession current = currentEditSession();
        if (current != null && messageId.equals(current.getMessageId())
                && submitted.getContent().equals(current.getDraft().trimmed().getContent())
                && submitted.getMentions().equals(current.getDraft().getMentions())
                && submitted.isMentionAll() == current.getDraft().isMentionAll()) {
            publishEditSession(null);
        }
    }

    private void publishEditSession(@Nullable ChatEditSession session) {
        if (session == null) {
            savedStateHandle.set(ChatEditSession.KEY_MESSAGE_ID, null);
            savedStateHandle.set(ChatEditSession.KEY_ORIGINAL, null);
            savedStateHandle.set(ChatEditSession.KEY_DRAFT, null);
            savedStateHandle.set(ChatEditSession.KEY_MENTIONS, null);
            savedStateHandle.set(ChatEditSession.KEY_MENTION_ALL_OFFSET, null);
            savedStateHandle.set(ChatEditSession.KEY_MENTION_ALL_LENGTH, null);
        } else {
            MentionDraft draft = session.getDraft();
            savedStateHandle.set(ChatEditSession.KEY_MESSAGE_ID, session.getMessageId());
            savedStateHandle.set(ChatEditSession.KEY_ORIGINAL, session.getOriginalContent());
            savedStateHandle.set(ChatEditSession.KEY_DRAFT, draft.getContent());
            savedStateHandle.set(ChatEditSession.KEY_MENTIONS,
                    MessageMentionCodec.encode(draft.getMentions()));
            savedStateHandle.set(ChatEditSession.KEY_MENTION_ALL_OFFSET, draft.getMentionAllOffset());
            savedStateHandle.set(ChatEditSession.KEY_MENTION_ALL_LENGTH, draft.getMentionAllLength());
        }
        editSession.setValue(session);
    }

    @Nullable
    private ChatEditSession restoreEditSession() {
        String messageId = savedStateHandle.get(ChatEditSession.KEY_MESSAGE_ID);
        if (messageId == null || messageId.isBlank()) {
            return null;
        }
        String original = savedStateHandle.get(ChatEditSession.KEY_ORIGINAL);
        String draft = savedStateHandle.get(ChatEditSession.KEY_DRAFT);
        String mentions = savedStateHandle.get(ChatEditSession.KEY_MENTIONS);
        Integer allOffset = savedStateHandle.get(ChatEditSession.KEY_MENTION_ALL_OFFSET);
        Integer allLength = savedStateHandle.get(ChatEditSession.KEY_MENTION_ALL_LENGTH);
        return new ChatEditSession(
                messageId,
                original == null ? "" : original,
                MentionDraft.restore(
                        draft == null ? "" : draft,
                        MessageMentionCodec.decode(mentions),
                        allOffset == null ? -1 : allOffset,
                        allLength == null ? 0 : allLength));
    }

    private void clearMentionDraft() {
        savedStateHandle.set(KEY_MENTIONS, "[]");
        savedStateHandle.set(KEY_MENTION_ALL_OFFSET, -1);
        savedStateHandle.set(KEY_MENTION_ALL_LENGTH, 0);
    }

    public void deleteMessage(String messageId) {
        disposables.add(messageRepository.deleteMessage(conversationId, messageId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof Result.Failure<?> failure) {
                        if (failure.getError() instanceof ApiError.Unknown unknown
                                && ERROR_RECALL_WINDOW_EXPIRED.equals(unknown.getCode())) {
                            updateUiState(state -> state.withError(
                                    new ApiError.Unknown(ERROR_RECALL_WINDOW_EXPIRED)));
                            disposables.add(messageRepository.refreshHistory(conversationId)
                                    .subscribeOn(Schedulers.io())
                                    .observeOn(AndroidSchedulers.mainThread())
                                    .subscribe(ignored -> {}, this::surfaceStreamFailure));
                        } else {
                            updateUiState(state -> state.withError(failure.getError()));
                        }
                    }
                }, this::surfaceStreamFailure));
    }

    public void deleteMessageForMe(String messageId) {
        disposables.add(messageRepository.hideMessageForMe(messageId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {}, this::surfaceStreamFailure));
    }

    public void discardRejectedAttachment(ChatMessage message) {
        if (!ChatBubbleRules.canDiscardRejectedAttachment(message)
                || !conversationId.equals(message.getConversationId())) return;
        disposables.add(messageRepository.discardRejectedAttachment(message)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {}, this::surfaceStreamFailure));
    }

    public void forwardMessage(String messageId, String targetConversationId) {
        ChatMessage message = null;
        for (ChatMessage candidate : currentUiState().getMessages()) {
            if (candidate.getId().equals(messageId)) {
                message = candidate;
                break;
            }
        }
        if (message == null || !ChatBubbleRules.isMessageReplyable(message.getStatus())
                || message.isEncrypted()
                || !ForwardFilter.canForward(message.getType(), message.isDeleted())) {
            return;
        }
        String content = message.getContent() == null ? "" : message.getContent().trim();
        if (MessageDto.TYPE_TEXT.equalsIgnoreCase(message.getType())) {
            if (content.isEmpty()) {
                return;
            }
            disposables.add(messageRepository.send(
                            targetConversationId, content, null, MessageDto.TYPE_TEXT, List.of())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(() -> actionEvents.emit(
                                    new ChatActionEvent.MessageForwarded(targetConversationId)),
                            this::surfaceStreamFailure));
            return;
        }
        List<AttachmentDto> sourceAttachments = message.getAttachments();
        if (sourceAttachments == null || sourceAttachments.isEmpty()) {
            return;
        }
        List<Single<AttachmentDto>> copies = new ArrayList<>();
        for (AttachmentDto att : sourceAttachments) {
            if (att.getId() != null && !att.getId().isBlank()) {
                copies.add(attachmentRepository.copyAttachmentForForward(att.getId())
                        .flatMap(result -> {
                            if (result instanceof Result.Success<?> success
                                    && success.getValue() instanceof AttachmentDto copied) {
                                return Single.just(copied);
                            }
                            return Single.error(new IllegalStateException("Forward attachment copy failed"));
                        }));
            }
        }
        if (copies.isEmpty()) {
            return;
        }
        String caption = content.isEmpty() ? null : content;
        String wireType = message.getType();
        disposables.add(Flowable.fromIterable(copies)
                .concatMapEager(Single::toFlowable)
                .toList()
                .flatMapCompletable(copied -> messageRepository.send(
                        targetConversationId, caption, null, wireType, copied))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> actionEvents.emit(
                                new ChatActionEvent.MessageForwarded(targetConversationId)),
                        this::surfaceStreamFailure));
    }

    // ---- in-conversation search ----

    public void search(String query) {
        long generation = searchGeneration.incrementAndGet();
        searchDisposable.set(Disposable.empty());
        searchCursor = -1L;
        mutableSearchState.setValue(new ChatSearchState(query, false, List.of(), false, null));
        String trimmed = query.trim();
        if (trimmed.length() < MIN_SEARCH_CHARS) {
            return;
        }
        searchDisposable.set(Flowable.timer(
                        SEARCH_DEBOUNCE_MS, TimeUnit.MILLISECONDS, Schedulers.computation())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(ignored -> performSearch(trimmed, null, false, generation),
                        this::setSearchError));
    }

    public void loadMoreSearch() {
        ChatSearchState state = currentSearchState();
        if (state.isLoading() || !state.getHasMore() || searchCursor < 0L) {
            return;
        }
        String query = state.getQuery().trim();
        if (query.length() < MIN_SEARCH_CHARS) {
            return;
        }
        long generation = searchGeneration.incrementAndGet();
        searchDisposable.set(Disposable.empty());
        performSearch(query, searchCursor, true, generation);
    }

    public void clearSearch() {
        searchGeneration.incrementAndGet();
        searchDisposable.set(Disposable.empty());
        searchCursor = -1L;
        mutableSearchState.setValue(new ChatSearchState());
    }

    private void performSearch(
            String query, @Nullable Long beforeSeq, boolean append, long generation) {
        updateSearchState(state -> state.withLoading(true, null));
        Single<Result<MessageSearchResult>> request = messageRepository.searchMessages(
                        conversationId, query, beforeSeq, SEARCH_PAGE_SIZE)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread());
        searchDisposable.set(request.subscribe(
                result -> {
                    if (searchGeneration.get() != generation
                            || !currentSearchState().getQuery().trim().equals(query)) {
                        return;
                    }
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof MessageSearchResult page) {
                        ChatSearchState current = currentSearchState();
                        List<ChatMessage> merged = append
                                ? mergeSearchResults(current.getResults(), page.getItems())
                                : page.getItems();
                        updateSearchState(state -> state.withResults(merged, page.getHasMore()));
                        Long next = page.getNextBeforeSeq();
                        if (next == null) {
                            next = minimumSequence(page.getItems());
                        }
                        searchCursor = next == null ? -1L : next;
                    } else if (result instanceof Result.Failure<?> failure) {
                        updateSearchState(state -> state.withError(failure.getError()));
                    }
                }, error -> {
                    if (searchGeneration.get() == generation) {
                        setSearchError(error);
                    }
                }));
    }

    private static List<ChatMessage> mergeSearchResults(
            List<ChatMessage> current, List<ChatMessage> page) {
        LinkedHashMap<String, ChatMessage> unique = new LinkedHashMap<>();
        for (ChatMessage message : current) {
            unique.putIfAbsent(message.getId(), message);
        }
        for (ChatMessage message : page) {
            unique.putIfAbsent(message.getId(), message);
        }
        return new ArrayList<>(unique.values());
    }

    @Nullable
    private static Long minimumSequence(List<ChatMessage> messages) {
        Long minimum = null;
        for (ChatMessage message : messages) {
            Long sequence = message.getSeq();
            if (sequence != null && (minimum == null || sequence < minimum)) {
                minimum = sequence;
            }
        }
        return minimum;
    }

    private void setSearchError(Throwable error) {
        updateSearchState(state -> state.withError(toApiError(error)));
    }

    // ---- reply, reactions, and pins ----

    public void setReplyTarget(ChatMessage message) {
        if (!ChatBubbleRules.isMessageReplyable(message.getStatus()) || message.isDeleted()
                || message.isDecryptFailed()) {
            return;
        }
        String snippet = message.getContent() == null ? message.getType() : message.getContent();
        updateUiState(state -> state.withReplyTarget(new ReplyTarget(
                message.getId(), message.getSenderDisplayName(), snippet)));
    }

    public void clearReplyTarget() {
        updateUiState(state -> state.withReplyTarget(null));
    }

    public void toggleReaction(ChatMessage message, String emoji) {
        if (!ChatBubbleRules.isMessageReplyable(message.getStatus()) || message.isDeleted()) {
            return;
        }
        disposables.add(messageRepository.toggleReaction(message.getId(), conversationId, emoji)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> { }, this::surfaceStreamFailure));
    }

    public void togglePin(ChatMessage message) {
        if (!ChatBubbleRules.isMessageReplyable(message.getStatus()) || message.isDeleted()) {
            return;
        }
        Completable operation = currentUiState().isPinned(message.getId())
                ? messageRepository.unpinMessage(conversationId, message.getId())
                : messageRepository.pinMessage(conversationId, message.getId());
        disposables.add(operation.subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> { }, this::surfaceStreamFailure));
    }

    /** Pins or unpins this conversation for the caller. */
    public void setConversationPinned(boolean pinned) {
        if (conversationId.isBlank()) return;
        disposables.add(conversationRepository.setConversationPinned(conversationId, pinned)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof Result.Failure<?> failure) {
                        updateUiState(state -> state.withError(failure.getError()));
                    }
                }, error -> updateUiState(state -> state.withError(new ApiError.Network(error.getMessage())))));
    }

    // ---- attachments ----

    public void sendAttachments(List<Uri> uris) {
        sendAttachments(uris, null);
    }

    public void sendAttachments(List<Uri> uris, @Nullable Long durationMs) {
        if (uris == null || uris.isEmpty()) {
            return;
        }
        ReplyTarget batchReply = currentUiState().getReplyTarget();
        String batchReplyId = batchReply == null ? null : batchReply.getMessageId();
        if (durationMs != null || uris.size() == 1) {
            for (int index = 0; index < uris.size(); index++) {
                Uri uri = uris.get(index);
                Long attachmentDurationMs = index == 0 ? durationMs : null;
                startUpload(uri, uri.getLastPathSegment(), attachmentDurationMs, batchReplyId);
            }
            return;
        }
        List<Uri> snapshot = new ArrayList<>(uris);
        disposables.add(Flowable.fromIterable(snapshot)
                .concatMapSingle(uri -> attachmentRepository.describe(uri))
                .toList()
                .onErrorReturn(ignored -> java.util.Collections.emptyList())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(described -> {
                    boolean allImages = described != null && described.size() == snapshot.size();
                    if (allImages) {
                        for (LocalAttachment item : described) {
                            if (!MessageDto.TYPE_IMAGE.equals(item.getType())) {
                                allImages = false;
                                break;
                            }
                        }
                    }
                    if (!allImages) {
                        for (Uri uri : snapshot) {
                            startUpload(uri, uri.getLastPathSegment(), null, batchReplyId);
                        }
                        return;
                    }
                    for (int offset = 0; offset < snapshot.size(); offset += 10) {
                        int end = Math.min(snapshot.size(), offset + 10);
                        List<Uri> chunk = snapshot.subList(offset, end);
                        if (chunk.size() == 1) {
                            startUpload(chunk.get(0), chunk.get(0).getLastPathSegment(), null, batchReplyId);
                        } else {
                            startAlbumUpload(chunk, batchReplyId);
                        }
                    }
                }, ignored -> {
                    for (Uri uri : snapshot) {
                        startUpload(uri, uri.getLastPathSegment(), null, batchReplyId);
                    }
                }));
    }

    private void startAlbumUpload(List<Uri> uris, @Nullable String replyToId) {
        List<Uri> batch = new ArrayList<>(uris);
        if (batch.isEmpty()) {
            return;
        }
        String localId = "album-" + UUID.randomUUID();
        albumSelections.put(localId, new AlbumSelection(batch, replyToId));
        CompositeDisposable uploadTask = new CompositeDisposable();
        uploadDisposables.put(localId, uploadTask);
        disposables.add(uploadTask);
        updatePending(rows -> {
            List<PendingAttachment> next = new ArrayList<>(rows);
            next.add(new PendingAttachment(
                    localId,
                    batch.get(0),
                    batch.get(0).getLastPathSegment(),
                    "image/*",
                    MessageDto.TYPE_IMAGE,
                    0f,
                    PendingAttachment.PendingState.UPLOADING));
            return next;
        });
        final int total = batch.size();
        uploadTask.add(Flowable.range(0, total)
                .concatMapSingle(index -> attachmentRepository.upload(batch.get(index))
                        .doOnNext(event -> {
                            if (event instanceof AttachmentUploadEvent.Progress progress) {
                                float fraction = Math.max(0f, Math.min(1f,
                                        (index + progress.getFraction()) / (float) total));
                                AndroidSchedulers.mainThread().scheduleDirect(() -> {
                                    if (!uploadTask.isDisposed()) {
                                        updatePending(rows -> mapPending(rows, localId,
                                                row -> row.withProgress(fraction)));
                                    }
                                });
                            }
                        })
                        .filter(event -> !(event instanceof AttachmentUploadEvent.Progress))
                        .firstOrError()
                        .flatMap(event -> {
                            if (event instanceof AttachmentUploadEvent.Failed failed) {
                                return Single.error(new AlbumUploadFailedException(failed.getError()));
                            }
                            return Single.just(((AttachmentUploadEvent.Uploaded) event).getAttachment());
                        }))
                .toList()
                .flatMapCompletable(attachments -> messageRepository.send(
                        conversationId, null, replyToId, MessageDto.TYPE_IMAGE, attachments))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    albumSelections.remove(localId);
                    updatePending(rows -> filterPending(rows, localId));
                    uploadDisposables.remove(localId);
                    consumeReplyTarget(replyToId);
                }, error -> {
                    if (error instanceof MessageRepository.QueuedForDeliveryException queued) {
                        albumSelections.remove(localId);
                        updatePending(rows -> filterPending(rows, localId));
                        uploadDisposables.remove(localId);
                        consumeReplyTarget(replyToId);
                        updateUiState(current -> current.withSendError(toApiError(queued.getCause()), null));
                        return;
                    }
                    ApiError apiError = error instanceof AlbumUploadFailedException failed
                            ? failed.apiError
                            : toApiError(error);
                    markUploadFailed(localId, apiError);
                }));
    }

    private void startUpload(
            Uri uri,
            @Nullable String displayName,
            @Nullable Long durationMs,
            @Nullable String replyToId) {
        AttachmentSendTicket ticket = new AttachmentSendTicket();
        String localId = ticket.id();
        attachmentSelections.put(localId, new AttachmentSelection(ticket, durationMs, replyToId));
        CompositeDisposable uploadTask = new CompositeDisposable();
        uploadDisposables.put(localId, uploadTask);
        disposables.add(uploadTask);
        String provisionalMime = com.nexachat.core.network.dto.AttachmentDto
                .inferMimeFromNameOrUri(displayName, uri.toString());
        String provisionalType = com.nexachat.core.network.dto.AttachmentDto
                .messageTypeForMime(provisionalMime);
        updatePending(rows -> {
            List<PendingAttachment> next = new ArrayList<>(rows);
            next.add(new PendingAttachment(
                    localId,
                    uri,
                    displayName,
                    provisionalMime,
                    provisionalType,
                    0f,
                    PendingAttachment.PendingState.UPLOADING));
            return next;
        });
        uploadTask.add(messageRepository.queueAttachment(conversationId, uri, durationMs, replyToId, ticket)
                .observeOn(AndroidSchedulers.mainThread())
                .doFinally(() -> messageRepository.finishAttachmentStaging(ticket))
                .subscribe(() -> {
                    attachmentSelections.remove(localId);
                    updatePending(rows -> filterPending(rows, localId));
                    uploadDisposables.remove(localId);
                    consumeReplyTarget(replyToId);
                },
                error -> markUploadFailed(localId, error instanceof EncryptedAttachmentStore.OversizeException
                        ? new ApiError.Unknown(AttachmentRepository.ERROR_TOO_LARGE)
                        : new ApiError.Network(error.getMessage()))));
    }

    private void consumeReplyTarget(@Nullable String replyToId) {
        if (replyToId == null) {
            return;
        }
        updateUiState(state -> {
            ReplyTarget current = state.getReplyTarget();
            if (current != null && replyToId.equals(current.getMessageId())) {
                return state.withReplyTarget(null);
            }
            return state;
        });
    }

    private void markUploadFailed(String localId, @Nullable ApiError error) {
        updatePending(rows -> mapPending(rows, localId, row -> row.withError(
                PendingAttachment.PendingState.FAILED, error)));
        uploadDisposables.remove(localId);
    }

    public void removePendingAttachment(String localId) {
        AttachmentSelection selection = attachmentSelections.get(localId);
        if (selection == null) {
            dismissPendingAttachment(localId);
            return;
        }
        disposables.add(messageRepository.cancelAttachmentStaging(selection.ticket())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(cancelled -> {
                    if (cancelled) dismissPendingAttachment(localId);
                }, this::surfaceStreamFailure));
    }

    private void dismissPendingAttachment(String localId) {
        attachmentSelections.remove(localId);
        albumSelections.remove(localId);
        CompositeDisposable task = uploadDisposables.remove(localId);
        if (task != null) {
            task.dispose();
        }
        updatePending(rows -> filterPending(rows, localId));
    }

    /** Re-runs the upload for a FAILED pending row, keeping its retained Uri. */
    public void retryPendingAttachment(String localId) {
        PendingAttachment row = null;
        for (PendingAttachment candidate : currentUiState().getPendingAttachments()) {
            if (localId.equals(candidate.getLocalId())) {
                row = candidate;
                break;
            }
        }
        if (row == null || !canRetryPendingAttachment(row)) {
            return;
        }
        AlbumSelection album = albumSelections.remove(localId);
        if (album != null) {
            updatePending(rows -> filterPending(rows, localId));
            startAlbumUpload(album.uris(), album.replyToId());
            return;
        }
        AttachmentSelection selection = attachmentSelections.remove(localId);
        updatePending(rows -> filterPending(rows, localId));
        startUpload(row.getUri(), row.getDisplayName(), selection == null ? null : selection.durationMs(),
                selection == null ? null : selection.replyToId());
    }

    static boolean canRetryPendingAttachment(PendingAttachment row) {
        if (row.getState() != PendingAttachment.PendingState.FAILED) return false;
        return !(row.getError() instanceof ApiError.Unknown unknown
                && (AttachmentRepository.ERROR_TOO_LARGE.equals(unknown.getCode())
                || AttachmentRepository.ERROR_MIME_NOT_ALLOWED.equals(unknown.getCode())));
    }

    private record AttachmentSelection(AttachmentSendTicket ticket, @Nullable Long durationMs,
                                       @Nullable String replyToId) {}

    private record AlbumSelection(List<Uri> uris, @Nullable String replyToId) {}

    private static final class AlbumUploadFailedException extends RuntimeException {
        final ApiError apiError;

        AlbumUploadFailedException(ApiError apiError) {
            this.apiError = apiError;
        }
    }

    private static List<PendingAttachment> filterPending(
            List<PendingAttachment> rows, String localId) {
        List<PendingAttachment> next = new ArrayList<>();
        for (PendingAttachment row : rows) {
            if (!localId.equals(row.getLocalId())) {
                next.add(row);
            }
        }
        return next;
    }

    private static List<PendingAttachment> mapPending(
            List<PendingAttachment> rows,
            String localId,
            java.util.function.Function<PendingAttachment, PendingAttachment> mapper) {
        List<PendingAttachment> next = new ArrayList<>(rows.size());
        for (PendingAttachment row : rows) {
            next.add(localId.equals(row.getLocalId()) ? mapper.apply(row) : row);
        }
        return next;
    }

    private void updatePending(UnaryOperator<List<PendingAttachment>> transform) {
        updateUiState(state -> state.withPendingAttachments(transform.apply(state.getPendingAttachments())));
    }

    /** FILE bubble tap. The empty case represents a download failure. */
    public Maybe<File> attachmentFile(AttachmentDto attachment) {
        String id = attachment.getId();
        if (id == null) {
            return Maybe.empty();
        }
        return attachmentRepository.downloadToCache(id, attachment.getOriginalName())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .flatMapMaybe(result -> {
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof File file) {
                        return Maybe.just(file);
                    }
                    return Maybe.empty();
                });
    }

    /** Loads one older page using the oldest currently rendered sequence. */
    public void loadOlder() {
        loadOlder(minimumSequence(currentUiState().getMessages()));
    }

    private void loadOlder(@Nullable Long oldest) {
        if (loadingOlder) {
            return;
        }
        if (oldest == null) {
            return;
        }
        loadingOlder = true;
        disposables.add(messageRepository.refreshHistory(conversationId, oldest)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    loadingOlder = false;
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof com.nexachat.core.network.dto.MessagePageDto page) {
                        updateUiState(state -> state.withoutErrorIf(ErrorOperation.OLDER_PAGE, oldest, null)
                                .withHasMore(page.getHasMore()));
                    } else if (result instanceof Result.Failure<?> failure) {
                        updateUiState(state -> state.withHistoryError(
                                failure.getError(), ErrorOperation.OLDER_PAGE, oldest));
                    }
                }, error -> {
                    loadingOlder = false;
                    updateUiState(state -> state.withHistoryError(
                            toApiError(error), ErrorOperation.OLDER_PAGE, oldest));
                }));
    }

    private UiState currentUiState() {
        UiState state = mutableUiState.getValue();
        return state == null ? new UiState() : state;
    }

    private ChatSearchState currentSearchState() {
        ChatSearchState state = mutableSearchState.getValue();
        return state == null ? new ChatSearchState() : state;
    }

    private void updateUiState(UnaryOperator<UiState> transform) {
        mutableUiState.setValue(transform.apply(currentUiState()));
    }

    private void updateSearchState(UnaryOperator<ChatSearchState> transform) {
        mutableSearchState.setValue(transform.apply(currentSearchState()));
    }

    private void surfaceStreamFailure(Throwable error) {
        updateUiState(state -> state.withError(toApiError(error)));
    }

    private void clearUiError(
            ErrorOperation operation, @Nullable Long oldestSequence, @Nullable String clientMessageId) {
        updateUiState(state -> state.withoutErrorIf(operation, oldestSequence, clientMessageId));
    }

    private static ApiError toApiError(Throwable error) {
        return new ApiError.Network(error.getMessage());
    }

    /**
     * Recorder owned by this ViewModel so a view recreation during a
     * configuration change does not cancel an active capture.
     */
    @NonNull
    public VoiceRecorder getOrCreateVoiceRecorder(@NonNull Context context) {
        if (voiceRecorder == null) {
            voiceRecorder = new VoiceRecorder(context);
        }
        return voiceRecorder;
    }

    @Nullable
    public VoiceRecorder getVoiceRecorder() {
        return voiceRecorder;
    }

    @NonNull
    public ExecutorService voiceStartExecutor() {
        if (voiceStartExecutor == null || voiceStartExecutor.isShutdown()) {
            voiceStartExecutor = Executors.newSingleThreadExecutor();
        }
        return voiceStartExecutor;
    }

    public boolean isVoiceRecordingActive() {
        VoiceRecorder recorder = voiceRecorder;
        return recorder != null && recorder.isRecording();
    }

    public boolean isVoiceRetainedForConfigChange() {
        return voiceRetainedForConfigChange;
    }

    public void setVoiceRetainedForConfigChange(boolean retained) {
        voiceRetainedForConfigChange = retained;
    }

    /** Cancels any active recording and stops the start executor for good. */
    public void releaseVoiceRecorder() {
        voiceRetainedForConfigChange = false;
        final VoiceRecorder recorder = voiceRecorder;
        voiceRecorder = null;
        if (recorder != null) {
            if (voiceStartExecutor != null && !voiceStartExecutor.isShutdown()) {
                // start() holds the recorder monitor through prepare()+start(),
                // so a synchronous cancel() could block behind an in-flight
                // start; queue the cancel after it instead.
                voiceStartExecutor.execute(recorder::cancel);
            } else {
                recorder.cancel();
            }
        }
        if (voiceStartExecutor != null) {
            voiceStartExecutor.shutdown();
            voiceStartExecutor = null;
        }
    }

    @Override
    protected void onCleared() {
        flushComposerDraft();
        // Completing upstream drains every queued draft write through the lane
        // before it terminates, so the final flush still reaches Room.
        draftWrites.onComplete();
        disposables.clear();
        accountTargetLangSubscription.dispose();
        uploadDisposables.clear();
        attachmentSelections.clear();
        clearTypingIndicator();
        if (ephemeralRouter != null) {
            clearOwnTypingSignal();
            ephemeralRouter.clearTypingScope(conversationId);
        }
        releaseVoiceRecorder();
        messageRepository.closeConversation(conversationId);
        super.onCleared();
    }

    /** Reply draft preview; pending rows cannot be server reply targets. */
    public static final class ReplyTarget {
        private final String messageId;
        @Nullable private final String senderName;
        @Nullable private final String snippet;

        public ReplyTarget(String messageId, @Nullable String senderName, @Nullable String snippet) {
            this.messageId = Objects.requireNonNull(messageId, "messageId");
            this.senderName = senderName;
            this.snippet = snippet;
        }

        public String getMessageId() { return messageId; }
        @Nullable public String getSenderName() { return senderName; }
        @Nullable public String getSnippet() { return snippet; }

        @Override
        public boolean equals(Object other) {
            return other instanceof ReplyTarget that
                    && messageId.equals(that.messageId)
                    && Objects.equals(senderName, that.senderName)
                    && Objects.equals(snippet, that.snippet);
        }

        @Override
        public int hashCode() { return Objects.hash(messageId, senderName, snippet); }
    }

    /** Live state of the per-conversation AI opt-out control. */
    public static final class AiOptOutState {
        private final boolean optOut;
        private final boolean loading;
        private final boolean saving;
        @Nullable private final ApiError error;

        public AiOptOutState() {
            this(false, false, false, null);
        }

        private AiOptOutState(
                boolean optOut, boolean loading, boolean saving, @Nullable ApiError error) {
            this.optOut = optOut;
            this.loading = loading;
            this.saving = saving;
            this.error = error;
        }

        public boolean getOptOut() { return optOut; }
        public boolean isLoading() { return loading; }
        public boolean isSaving() { return saving; }
        public boolean isBusy() { return loading || saving; }
        @Nullable public ApiError getError() { return error; }

        private AiOptOutState withOptOut(boolean next) {
            return new AiOptOutState(next, loading, saving, error);
        }

        private AiOptOutState withLoading(boolean next) {
            return new AiOptOutState(optOut, next, saving, error);
        }

        private AiOptOutState withSaving(boolean next) {
            return new AiOptOutState(optOut, loading, next, error);
        }

        private AiOptOutState withError(@Nullable ApiError next) {
            return new AiOptOutState(optOut, loading, saving, next);
        }
    }

    /** Resolved chat wallpaper state combining synced V57 preset and device-local photo. */
    public static final class WallpaperState {
        @Nullable private final String presetKey;
        private final int dim;
        @Nullable private final String localPhotoPath;
        private final long localPhotoModifiedMs;
        private final boolean busy;
        @Nullable private final ApiError error;

        public WallpaperState() {
            this(null, 0, null, 0L, false, null);
        }

        public WallpaperState(
                @Nullable String presetKey,
                int dim,
                @Nullable String localPhotoPath,
                long localPhotoModifiedMs,
                boolean busy,
                @Nullable ApiError error) {
            this.presetKey = presetKey == null || presetKey.isBlank() ? null : presetKey;
            this.dim = Math.max(0, Math.min(80, dim));
            this.localPhotoPath = localPhotoPath;
            this.localPhotoModifiedMs = localPhotoModifiedMs;
            this.busy = busy;
            this.error = error;
        }

        @Nullable public String getPresetKey() { return presetKey; }
        public int getDim() { return dim; }
        @Nullable public String getLocalPhotoPath() { return localPhotoPath; }
        public long getLocalPhotoModifiedMs() { return localPhotoModifiedMs; }
        public boolean hasLocalPhoto() { return localPhotoPath != null && !localPhotoPath.isBlank(); }
        public boolean isDefault() { return !hasLocalPhoto() && presetKey == null; }
        public boolean isBusy() { return busy; }
        @Nullable public ApiError getError() { return error; }

        private WallpaperState withDim(int nextDim) {
            return new WallpaperState(presetKey, nextDim, localPhotoPath, localPhotoModifiedMs, busy, error);
        }

        private WallpaperState withBusy(boolean nextBusy) {
            return new WallpaperState(presetKey, dim, localPhotoPath, localPhotoModifiedMs, nextBusy, error);
        }

        private WallpaperState withError(@Nullable ApiError nextError) {
            return new WallpaperState(presetKey, dim, localPhotoPath, localPhotoModifiedMs, busy, nextError);
        }
    }

    /** Per-conversation auto-translate + target-language presentation state. */
    public static final class TranslatePrefsState {
        private final boolean autoTranslate;
        @Nullable private final String targetLang;
        private final boolean loading;
        private final boolean saving;
        @Nullable private final ApiError error;

        public TranslatePrefsState() {
            this(false, null, false, false, null);
        }

        private TranslatePrefsState(
                boolean autoTranslate, @Nullable String targetLang,
                boolean loading, boolean saving, @Nullable ApiError error) {
            this.autoTranslate = autoTranslate;
            this.targetLang = targetLang;
            this.loading = loading;
            this.saving = saving;
            this.error = error;
        }

        public boolean getAutoTranslate() { return autoTranslate; }
        @Nullable public String getTargetLang() { return targetLang; }
        public boolean isLoading() { return loading; }
        public boolean isSaving() { return saving; }
        public boolean isBusy() { return loading || saving; }
        @Nullable public ApiError getError() { return error; }

        private TranslatePrefsState withAutoTranslate(boolean next) {
            return new TranslatePrefsState(next, targetLang, loading, saving, error);
        }

        private TranslatePrefsState withTargetLang(@Nullable String next) {
            return new TranslatePrefsState(autoTranslate, next, loading, saving, error);
        }

        private TranslatePrefsState withLoading(boolean next) {
            return new TranslatePrefsState(autoTranslate, targetLang, next, saving, error);
        }

        private TranslatePrefsState withSaving(boolean next) {
            return new TranslatePrefsState(autoTranslate, targetLang, loading, next, error);
        }

        private TranslatePrefsState withError(@Nullable ApiError next) {
            return new TranslatePrefsState(autoTranslate, targetLang, loading, saving, next);
        }
    }

    /** Error plus the exact operation context that is safe to retry. */
    public static final class ChatError {
        private final ApiError error;
        private final ErrorOperation operation;
        @Nullable private final Long oldestSequence;
        @Nullable private final String clientMessageId;

        private ChatError(
                ApiError error,
                ErrorOperation operation,
                @Nullable Long oldestSequence,
                @Nullable String clientMessageId) {
            this.error = Objects.requireNonNull(error, "error");
            this.operation = Objects.requireNonNull(operation, "operation");
            if (operation != ErrorOperation.OLDER_PAGE && oldestSequence != null) {
                throw new IllegalArgumentException("Only an older-page error has a sequence cursor");
            }
            if (operation == ErrorOperation.OLDER_PAGE && oldestSequence == null) {
                throw new IllegalArgumentException("An older-page error needs its sequence cursor");
            }
            if (operation != ErrorOperation.SEND && clientMessageId != null) {
                throw new IllegalArgumentException("Only a send error has a client message id");
            }
            this.oldestSequence = oldestSequence;
            this.clientMessageId = clientMessageId;
        }

        public ApiError getError() { return error; }
        public ErrorOperation getOperation() { return operation; }
        @Nullable public Long getOldestSequence() { return oldestSequence; }
        @Nullable public String getClientMessageId() { return clientMessageId; }

        public boolean canRetry() {
            return switch (operation) {
                case INITIAL_HISTORY -> isInitialHistoryErrorRetryable(error);
                case OLDER_PAGE -> oldestSequence != null && isInitialHistoryErrorRetryable(error);
                case SEND -> clientMessageId != null && !clientMessageId.isBlank();
                case OTHER -> false;
            };
        }
    }

    /** Immutable chat render state. Lists are defensively copied at creation. */
    public static final class UiState {
        private final boolean loading;
        private final List<ChatMessage> messages;
        private final List<ChatMessage> sending;
        private final String input;
        private final boolean peerTyping;
        @Nullable private final String peerName;
        @Nullable private final String peerAvatar;
        private final boolean group;
        private final boolean canPin;
        private final boolean connected;
        private final boolean hasMore;
        @Nullable private final ChatError chatError;
        private final List<PendingAttachment> pendingAttachments;
        @Nullable private final ReplyTarget replyTarget;
        private final List<ChatMessage> pins;
        private final long peerReadSeq;
        private final long peerDeliveredSeq;
        @Nullable private final PeerPresence peerPresence;
        @Nullable private final String otherUserId;
        private final boolean showSeen;
        private final boolean conversationPinned;
        /** Server E2EE flag on this conversation; controls lock UI + send crypto. */
        private final boolean e2eeEnabled;
        /** Last-message preview is a ciphertext; only used by the inbox row. */
        private final boolean lastMessageEncrypted;
        /** Durable keyset verdict last read from the trust store for this conversation. */
        private final KeysetTrust keysetTrust;
        /**
         * An {@code E2EE_KEYSET_INVALID} episode marker still stands in the
         * repository. An unusable roster leaves no trust record to read back,
         * so the open episode marker is the only durable-observable signal.
         */
        private final boolean keysetInvalidMarked;
        /** Disappearing-message timer in seconds; 0 = off. */
        private final int disappearingSeconds;
        @Nullable private final String wallpaperKey;
        private final int wallpaperDim;

        public UiState() {
            this("");
        }

        private UiState(String input) {
            this(true, List.of(), List.of(), input, false, null, null, false, true, true,
                    false, null, List.of(), null, List.of(), 0L, 0L, null, null, true, false,
                    false, false, KeysetTrust.NONE, false, 0, null, 0);
        }

        private UiState(
                boolean loading,
                List<ChatMessage> messages,
                List<ChatMessage> sending,
                String input,
                boolean peerTyping,
                @Nullable String peerName,
                @Nullable String peerAvatar,
                boolean group,
                boolean canPin,
                boolean connected,
                boolean hasMore,
                @Nullable ChatError chatError,
                List<PendingAttachment> pendingAttachments,
                @Nullable ReplyTarget replyTarget,
                List<ChatMessage> pins,
                long peerReadSeq,
                long peerDeliveredSeq,
                @Nullable PeerPresence peerPresence,
                @Nullable String otherUserId,
                boolean showSeen,
                boolean conversationPinned,
                boolean e2eeEnabled,
                boolean lastMessageEncrypted,
                @NonNull KeysetTrust keysetTrust,
                boolean keysetInvalidMarked,
                int disappearingSeconds,
                @Nullable String wallpaperKey,
                int wallpaperDim) {
            this.wallpaperKey = wallpaperKey == null || wallpaperKey.isBlank() ? null : wallpaperKey;
            this.wallpaperDim = Math.max(0, Math.min(100, wallpaperDim));
            this.disappearingSeconds = disappearingSeconds;
            this.e2eeEnabled = e2eeEnabled;
            this.lastMessageEncrypted = lastMessageEncrypted;
            this.keysetTrust = keysetTrust;
            this.keysetInvalidMarked = keysetInvalidMarked;
            this.loading = loading;
            this.messages = List.copyOf(messages);
            this.sending = List.copyOf(sending);
            this.input = Objects.requireNonNull(input, "input");
            this.peerTyping = peerTyping;
            this.peerName = peerName;
            this.peerAvatar = peerAvatar;
            this.group = group;
            this.canPin = canPin;
            this.connected = connected;
            this.hasMore = hasMore;
            this.chatError = chatError;
            this.pendingAttachments = List.copyOf(pendingAttachments);
            this.replyTarget = replyTarget;
            this.pins = List.copyOf(pins);
            this.peerReadSeq = peerReadSeq;
            this.peerDeliveredSeq = peerDeliveredSeq;
            this.peerPresence = peerPresence;
            this.otherUserId = otherUserId;
            this.showSeen = showSeen;
            this.conversationPinned = conversationPinned;
        }

        public boolean isLoading() { return loading; }
        public boolean getLoading() { return loading; }
        public List<ChatMessage> getMessages() { return messages; }
        public List<ChatMessage> getSending() { return sending; }
        public String getInput() { return input; }
        public boolean isPeerTyping() { return peerTyping; }
        public boolean getPeerTyping() { return peerTyping; }
        @Nullable public String getPeerName() { return peerName; }
        @Nullable public String getPeerAvatar() { return peerAvatar; }
        public boolean isGroup() { return group; }
        public boolean getIsGroup() { return group; }
        public boolean isCanPin() { return canPin; }
        public boolean getCanPin() { return canPin; }
        public boolean isConnected() { return connected; }
        public boolean getConnected() { return connected; }
        public boolean isHasMore() { return hasMore; }
        public boolean getHasMore() { return hasMore; }
        @Nullable public ApiError getError() { return chatError == null ? null : chatError.getError(); }
        @Nullable public ChatError getChatError() { return chatError; }
        public boolean canRetryError() {
            if (chatError == null || !chatError.canRetry()) {
                return false;
            }
            if (chatError.getOperation() == ErrorOperation.SEND && isSendingPaused()) {
                // A send retry can only hit the same durable refusal while paused.
                return false;
            }
            if (chatError.getOperation() != ErrorOperation.SEND) {
                return true;
            }
            for (ChatMessage message : messages) {
                if (Objects.equals(chatError.getClientMessageId(), message.getClientMessageId())
                        && message.getStatus() == DeliveryStatus.FAILED) {
                    return true;
                }
            }
            return false;
        }
        public List<PendingAttachment> getPendingAttachments() { return pendingAttachments; }
        @Nullable public ReplyTarget getReplyTarget() { return replyTarget; }
        public List<ChatMessage> getPins() { return pins; }
        public long getPeerReadSeq() { return peerReadSeq; }
        public long getPeerDeliveredSeq() { return peerDeliveredSeq; }
        @Nullable public PeerPresence getPeerPresence() { return peerPresence; }
        @Nullable public String getOtherUserId() { return otherUserId; }
        public boolean isShowSeen() { return showSeen; }
        public boolean isConversationPinned() { return conversationPinned; }
        /** Disappearing-message timer in seconds; 0 = off. */
        public int getDisappearingSeconds() { return disappearingSeconds; }
        public boolean isDisappearingEnabled() { return disappearingSeconds > 0; }
        @Nullable public String getWallpaperKey() { return wallpaperKey; }
        public int getWallpaperDim() { return wallpaperDim; }
        public boolean isE2eeEnabled() { return e2eeEnabled; }
        public boolean isLastMessageEncrypted() { return lastMessageEncrypted; }
        @NonNull public KeysetTrust getKeysetTrust() { return keysetTrust; }

        /**
         * The send constraint implied by the durable verdict, the open
         * episode marker, and the live e2ee flag — mirrored on
         * {@code MessageRepository}'s send gate: a trusted conversation
         * whose flag flipped off is downgrade-blocked; with the flag on, an
         * unusable roster (INVALID marker) refuses before the trust check
         * even runs, and a CHANGED record pauses sends until re-verified.
         */
        @NonNull public KeysetPause getKeysetPause() {
            if (!e2eeEnabled) {
                return keysetTrust != KeysetTrust.NONE
                        ? KeysetPause.DOWNGRADE_BLOCKED : KeysetPause.NONE;
            }
            if (keysetInvalidMarked) {
                return KeysetPause.INVALID;
            }
            if (keysetTrust == KeysetTrust.CHANGED) {
                return KeysetPause.CHANGED;
            }
            return KeysetPause.NONE;
        }

        public boolean isSendingPaused() {
            return getKeysetPause() != KeysetPause.NONE;
        }

        public boolean isPinned(String messageId) {
            for (ChatMessage pin : pins) {
                if (pin.getId().equals(messageId)) {
                    return true;
                }
            }
            return false;
        }

        private UiState withMessages(List<ChatMessage> nextMessages) {
            List<ChatMessage> pending = nextMessages.stream()
                    .filter(message -> message.getStatus() != DeliveryStatus.SENT)
                    .collect(java.util.stream.Collectors.toList());
            ChatError nextError = chatError;
            if (chatError != null && chatError.getOperation() == ErrorOperation.SEND
                    && hasAcknowledgedMessage(nextMessages, chatError.getClientMessageId())) {
                nextError = null;
            }
            return copy(loading, nextMessages, pending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, nextError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private static boolean hasAcknowledgedMessage(
                List<ChatMessage> messages, @Nullable String clientMessageId) {
            return clientMessageId != null && messages.stream().anyMatch(message ->
                    message.getMine() && clientMessageId.equals(message.getClientMessageId())
                            && switch (message.getStatus()) {
                                case SENT, DELIVERED, READ -> true;
                                case SENDING, FAILED -> false;
                            });
        }

        private UiState withConversation(ConversationSummary conversation) {
            String displayName = conversation.getDisplayName();
            return clearingPauseErrorOnRepermit(copy(loading, messages, sending, input, peerTyping,
                    displayName == null || displayName.isBlank() ? null : displayName,
                    blankToNull(conversation.getDisplayAvatar()),
                    conversation.isGroup(),
                    !conversation.isGroup() || "ADMIN".equals(conversation.getMyRole()),
                    connected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    conversation.getPeerReadSeq(), conversation.getPeerDeliveredSeq(),
                    conversation.getPeerPresence(),
                    blankToNull(conversation.getOtherUserId()),
                    showSeen,
                    conversation.isPinned(),
                    conversation.isE2eeEnabled(),
                    conversation.isLastMessageEncrypted(),
                    keysetTrust, keysetInvalidMarked,
                    conversation.getDisappearingSeconds(),
                    conversation.getWallpaperKey(),
                    conversation.getWallpaperDim()));
        }

        private UiState withInput(String nextInput) {
            return copy(loading, messages, sending, nextInput, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withPeerTyping(boolean nextPeerTyping) {
            return copy(loading, messages, sending, input, nextPeerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withConnected(boolean nextConnected) {
            return copy(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, nextConnected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withHasMore(boolean nextHasMore) {
            return copy(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, nextHasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withLoading(boolean nextLoading) {
            return copy(nextLoading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withError(@Nullable ApiError nextError) {
            return withChatError(nextError == null
                    ? null : new ChatError(nextError, ErrorOperation.OTHER, null, null));
        }

        private UiState withHistoryError(
                ApiError nextError, ErrorOperation operation, @Nullable Long oldestSequence) {
            return withChatError(new ChatError(nextError, operation, oldestSequence, null));
        }

        private UiState withSendError(ApiError nextError, @Nullable String clientMessageId) {
            return withChatError(new ChatError(nextError, ErrorOperation.SEND, null, clientMessageId));
        }

        private UiState withSendValidationFailure(String clientMessageId) {
            return hasAcknowledgedMessage(messages, clientMessageId) ? this
                    : withSendError(new ApiError.Unknown(MessageRepository.ERROR_VALIDATION_FAILED),
                            clientMessageId);
        }

        private UiState withChatError(@Nullable ChatError nextChatError) {
            return copy(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, nextChatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withoutErrorIf(
                ErrorOperation operation,
                @Nullable Long oldestSequence,
                @Nullable String clientMessageId) {
            if (chatError == null || chatError.getOperation() != operation
                    || !Objects.equals(chatError.getOldestSequence(), oldestSequence)
                    || !Objects.equals(chatError.getClientMessageId(), clientMessageId)) {
                return this;
            }
            return withChatError(null);
        }

        private UiState withPendingAttachments(List<PendingAttachment> pending) {
            return copy(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pending, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withReplyTarget(@Nullable ReplyTarget target) {
            return copy(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, target, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withPins(List<ChatMessage> nextPins) {
            return copy(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, replyTarget, nextPins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withShowSeen(boolean nextShowSeen) {
            return copy(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    nextShowSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        private UiState withKeysetVerdict(@NonNull KeysetTrust next,
                boolean nextInvalidMarked) {
            return clearingPauseErrorOnRepermit(copy(loading, messages, sending, input,
                    peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, next,
                    nextInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim));
        }

        /**
         * The pause's own inline error retires with the pause: an update that
         * takes sends from refused to permitted makes a card carrying one of
         * the terminal pause codes stale, so it drops; every other error is
         * left untouched.
         */
        private UiState clearingPauseErrorOnRepermit(@NonNull UiState updated) {
            if (!isSendingPaused() || updated.isSendingPaused()
                    || updated.chatError == null
                    || !isKeysetPauseEvent(updated.chatError.getError())) {
                return updated;
            }
            return updated.withChatError(null);
        }

        private static UiState copy(
                boolean loading,
                List<ChatMessage> messages,
                List<ChatMessage> sending,
                String input,
                boolean peerTyping,
                @Nullable String peerName,
                @Nullable String peerAvatar,
                boolean group,
                boolean canPin,
                boolean connected,
                boolean hasMore,
                @Nullable ChatError chatError,
                List<PendingAttachment> pendingAttachments,
                @Nullable ReplyTarget replyTarget,
                List<ChatMessage> pins,
                long peerReadSeq,
                long peerDeliveredSeq,
                @Nullable PeerPresence peerPresence,
                @Nullable String otherUserId,
                boolean showSeen,
                boolean conversationPinned,
                boolean e2eeEnabled,
                boolean lastMessageEncrypted,
                @NonNull KeysetTrust keysetTrust,
                boolean keysetInvalidMarked,
                int disappearingSeconds,
                @Nullable String wallpaperKey,
                int wallpaperDim) {
            return new UiState(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust,
                    keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        @Nullable
        private static String blankToNull(@Nullable String value) {
            return value == null || value.isBlank() ? null : value;
        }
    }
}

/** LiveData event wrapper: an event is consumed once, so a new observer after rotation sees no replay. */
final class ChatSingleLiveEvent<T> extends MutableLiveData<ChatSingleLiveEvent.Event<T>> {
    private long sequence;

    void emit(T value) {
        setValue(new Event<>(++sequence, value));
    }

    static final class Event<T> {
        private final long sequence;
        private final T value;
        private boolean consumed;

        Event(long sequence, T value) {
            this.sequence = sequence;
            this.value = value;
        }

        long getSequence() {
            return sequence;
        }

        @Nullable
        synchronized T consume() {
            if (consumed) {
                return null;
            }
            consumed = true;
            return value;
        }
    }
}
