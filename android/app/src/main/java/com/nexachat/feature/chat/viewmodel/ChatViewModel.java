package com.nexachat.feature.chat.viewmodel;


import com.nexachat.feature.chat.service.ChatAttachmentController;
import com.nexachat.feature.chat.model.ChatBubbleRules;
import com.nexachat.feature.chat.service.ChatComposerController;
import com.nexachat.feature.chat.service.ChatEditController;
import com.nexachat.feature.chat.model.ChatEditSession;
import com.nexachat.feature.chat.service.ChatHistoryController;
import com.nexachat.feature.chat.service.ChatJumpController;
import com.nexachat.feature.chat.service.ChatMessageActions;
import com.nexachat.feature.chat.service.ChatSearchController;
import com.nexachat.feature.chat.model.ChatSearchState;
import com.nexachat.feature.chat.model.ChatTranslations;
import com.nexachat.feature.chat.service.ChatTypingController;
import com.nexachat.feature.chat.repository.ChatUiStore;
import com.nexachat.feature.chat.service.ChatWallpaperController;
import com.nexachat.feature.chat.model.MentionDraft;
import com.nexachat.feature.chat.model.SharedContent;
import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import androidx.lifecycle.ViewModel;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.crypto.KeysetTrustStore;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.stomp.RealtimeSession;
import com.nexachat.core.realtime.ephemeral.EphemeralStateRouter;
import com.nexachat.core.storage.RecallWindowConfig;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.data.repository.AttachmentRepository;
import com.nexachat.data.repository.ComposerDraftRepository;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.model.ConversationSummary;
import com.nexachat.data.model.DeliveryStatus;
import com.nexachat.data.support.MessageJump;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.data.support.GroupDetail;
import com.nexachat.data.support.GroupMember;
import com.nexachat.data.support.PeerPresence;
import com.nexachat.data.model.ReadEvent;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.data.repository.TranslationRepository;
import com.nexachat.feature.chat.voice.service.VoiceRecorder;
import com.nexachat.feature.media.model.PendingAttachment;
import com.nexachat.feature.safety.repository.SafetyRepository;
import dagger.hilt.android.lifecycle.HiltViewModel;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.inject.Inject;

/**
 * Backs {@code chat/{conversationId}}. Repository streams are observed on the
 * main scheduler before they update immutable render state; repository work is
 * subscribed on {@link Schedulers#io()} and all subscriptions are cleared
 * with the ViewModel.
 */
@HiltViewModel
public final class ChatViewModel extends ViewModel {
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
    public static final int MIN_SEARCH_CHARS = ChatSearchController.MIN_SEARCH_CHARS;
    public static final long SEARCH_DEBOUNCE_MS = ChatSearchController.SEARCH_DEBOUNCE_MS;
    public static final int SEARCH_PAGE_SIZE = ChatSearchController.SEARCH_PAGE_SIZE;
    public static final String ERROR_MESSAGE_GONE = "MESSAGE_NOT_FOUND";
    public static final String ERROR_RECALL_WINDOW_EXPIRED = "RECALL_WINDOW_EXPIRED";
    /** Reuse a directed block-edge verdict for this long so render + resume probe at most once. */
    public static final long PEER_BLOCK_CACHE_TTL_MS = 30_000L;
    private static final String KEY_GLOSSARY_OPEN = "chat_glossary_editor_open";
    private static final String KEY_GLOSSARY_LOADED = "chat_glossary_editor_loaded";
    private static final String KEY_GLOSSARY_DRAFT = "chat_glossary_editor_draft";

    private final SavedStateHandle savedStateHandle;
    private final String conversationId;
    private boolean hostConversationClosed;
    private boolean hostResumed = true;
    private final MessageRepository messageRepository;
    private final ConversationRepository conversationRepository;
    private final RealtimeSession session;
    private final MutableLiveData<RecallWindowConfig> recallWindowConfig =
            new MutableLiveData<>(RecallWindowConfig.DEFAULT);
    private final MutableLiveData<Boolean> serverStarting = new MutableLiveData<>(false);
    private final MutableLiveData<Boolean> realtimeConnected = new MutableLiveData<>(false);
    @Nullable private final SettingsRepository settingsRepository;
    @Nullable private final KeysetTrustStore keysetTrustStore;
    @Nullable private final SafetyRepository safetyRepository;
    private final MutableLiveData<Set<String>> starredIds =
            new MutableLiveData<>(Set.of());
    /** Per-peer block probe for direct chats; stays false for groups and misses. */
    private final MutableLiveData<Boolean> peerBlocked = new MutableLiveData<>(false);
    @Nullable private String peerBlockUserId;
    @Nullable private Boolean peerBlockValue;
    private long peerBlockFetchedAtMs;
    @Nullable private String peerBlockInFlightUserId;
    private long peerBlockGeneration;
    private java.util.function.LongSupplier peerBlockClock = System::currentTimeMillis;
    private final ChatUiStore ui;
    private final ChatHistoryController history;
    private final ChatJumpController jumps;
    private final ChatEditController edits;
    private final ChatTypingController typing;
    private final ChatComposerController composer;
    private final ChatAttachmentController attachments;
    private final ChatMessageActions actions;
    private final MutableLiveData<AiOptOutState> aiOptOutState =
            new MutableLiveData<>(new AiOptOutState());
    private final SerialDisposable aiOptOutLoadDisposable = new SerialDisposable();
    private long aiOptOutLoadGeneration;
    private final ChatWallpaperController wallpaper;
    private final ChatTranslations translations;
    private final ChatSearchController searchController;
    private final ChatSingleLiveEvent<ChatActionEvent> actionEvents =
            new ChatSingleLiveEvent<>();

    // Voice capture lives here so a configuration change (rotation, theme,
    // font) recreates the view without killing an in-progress recording.
    @Nullable private VoiceRecorder voiceRecorder;
    @Nullable private ExecutorService voiceStartExecutor;
    private boolean voiceRetainedForConfigChange;
    private final CompositeDisposable disposables = new CompositeDisposable();
    private boolean webSocketOpen;
    private boolean restReachable;
    @Nullable private String myUserId;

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
        Objects.requireNonNull(savedStateHandle, "savedStateHandle");
        this.savedStateHandle = savedStateHandle;
        this.messageRepository = Objects.requireNonNull(messageRepository, "messageRepository");
        this.conversationRepository = Objects.requireNonNull(
                conversationRepository, "conversationRepository");
        Objects.requireNonNull(
                attachmentRepository, "attachmentRepository");
        this.session = Objects.requireNonNull(session, "session");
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
        this.wallpaper = new ChatWallpaperController(
                conversationId, conversationRepository, settingsRepository, disposables);
        if (safetyRepository != null && !this.conversationId.isEmpty()) {
            disposables.add(safetyRepository.starredIds(this.conversationId)
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(starredIds::setValue, ignored -> { }));
        }
        String input = savedStateHandle.get(ChatComposerController.KEY_INPUT);
        ui = new ChatUiStore(new UiState(input == null ? "" : input));
        edits = new ChatEditController(conversationId, messageRepository, savedStateHandle,
                actionEvents, ui, disposables);
        history = new ChatHistoryController(conversationId, messageRepository,
                conversationRepository, ui, disposables);
        jumps = new ChatJumpController(conversationId, messageRepository, ui, disposables);
        typing = new ChatTypingController(conversationId, messageRepository, session,
                ephemeralRouter, ui, disposables);
        composer = new ChatComposerController(conversationId, messageRepository, savedStateHandle,
                composerDraftRepository, typing, edits::isEditing, ui, disposables);
        attachments = new ChatAttachmentController(conversationId, messageRepository,
                attachmentRepository, ui, disposables);
        actions = new ChatMessageActions(conversationId, messageRepository, attachmentRepository,
                actionEvents, ui, disposables);
        translations = new ChatTranslations(conversationId, translationRepository,
                settingsRepository, () -> ui.current().getMessages());
        searchController = new ChatSearchController(conversationId, messageRepository);
        observeRepositoryState();
        history.initializeConversation();
        composer.restore(input);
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
        history.reloadInitialHistory();
    }

    /** Retries only the operation carried by the current chat error. */
    public void retryChatError() {
        UiState state = ui.current();
        ChatError error = state.getChatError();
        if (error == null || !state.canRetryError()) {
            return;
        }
        switch (error.getOperation()) {
            case INITIAL_HISTORY -> {
                if (!ui.current().isLoading()) {
                    history.beginInitialHistoryReload();
                }
            }
            case OLDER_PAGE -> history.loadOlder(error.getOldestSequence());
            case SEND -> retryFailed(error.getClientMessageId());
            case OTHER -> { }
        }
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
        return ui.state();
    }

    public LiveData<RecallWindowConfig> getRecallWindowConfig() {
        return recallWindowConfig;
    }

    public LiveData<Boolean> getServerStarting() {
        return serverStarting;
    }

    /** True while the shared STOMP session is open; drives active-call reconciliation cadence. */
    public LiveData<Boolean> getRealtimeConnected() {
        return realtimeConnected;
    }

    /** Synchronous STOMP state so the chat can gate fallback polling before LiveData delivers. */
    public boolean isRealtimeOpen() {
        return session.isCurrentlyOpen();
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
                .subscribe(() -> { }, error -> ui.surfaceStreamFailure(error)));
    }

    /**
     * Re-probes the directed block edge for the current direct peer. A verdict fetched within
     * {@link #PEER_BLOCK_CACHE_TTL_MS} is reused so render + resume never probe the same peer
     * twice back-to-back; a different peer, a stale entry, or a block/unblock re-probes.
     */
    public void refreshPeerBlocked() {
        refreshPeerBlocked(false);
    }

    private void refreshPeerBlocked(boolean force) {
        UiState state = ui.current();
        String otherUserId = state == null ? null : state.getOtherUserId();
        if (safetyRepository == null || state == null || state.isGroup()
                || otherUserId == null || otherUserId.isBlank()) {
            resetPeerBlockCache();
            peerBlocked.setValue(false);
            return;
        }
        if (!otherUserId.equals(peerBlockUserId)) {
            resetPeerBlockCache();
            peerBlockUserId = otherUserId;
        }
        long now = peerBlockClock.getAsLong();
        if (!force && peerBlockValue != null
                && now >= peerBlockFetchedAtMs
                && now - peerBlockFetchedAtMs < PEER_BLOCK_CACHE_TTL_MS) {
            peerBlocked.setValue(peerBlockValue);
            return;
        }
        if (!force && otherUserId.equals(peerBlockInFlightUserId)) {
            return;
        }
        if (force) {
            // A committed block/unblock supersedes any probe started before it landed.
            peerBlockInFlightUserId = null;
            peerBlockValue = null;
            peerBlockFetchedAtMs = 0L;
            peerBlockGeneration++;
        }
        long generation = peerBlockGeneration;
        peerBlockInFlightUserId = otherUserId;
        disposables.add(safetyRepository.blockStatus(otherUserId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(blocked -> {
                    if (generation != peerBlockGeneration
                            || !otherUserId.equals(peerBlockUserId)) {
                        return;
                    }
                    peerBlockInFlightUserId = null;
                    Boolean value = Boolean.TRUE.equals(blocked);
                    peerBlockValue = value;
                    peerBlockFetchedAtMs = peerBlockClock.getAsLong();
                    peerBlocked.setValue(value);
                }, ignored -> {
                    if (generation == peerBlockGeneration) {
                        peerBlockInFlightUserId = null;
                    }
                }));
    }

    private void resetPeerBlockCache() {
        peerBlockGeneration++;
        peerBlockUserId = null;
        peerBlockInFlightUserId = null;
        peerBlockValue = null;
        peerBlockFetchedAtMs = 0L;
    }

    /** Deterministic clock seam for block-probe TTL tests. */
    @VisibleForTesting
    void setPeerBlockClockForTest(@NonNull java.util.function.LongSupplier clock) {
        peerBlockClock = Objects.requireNonNull(clock, "clock");
    }

    /** Removes the caller's block edge on the direct peer, then re-probes. */
    public void unblockPeer() {
        UiState state = ui.current();
        String otherUserId = state == null ? null : state.getOtherUserId();
        if (safetyRepository == null || otherUserId == null || otherUserId.isBlank()) {
            return;
        }
        disposables.add(safetyRepository.unblockUser(otherUserId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> refreshPeerBlocked(true),
                        error -> ui.surfaceStreamFailure(error)));
    }

    /** Blocks the direct peer; the callback runs only after the server confirms. */
    public void blockPeer(@Nullable Runnable onBlocked) {
        UiState state = ui.current();
        String otherUserId = state == null ? null : state.getOtherUserId();
        if (safetyRepository == null || otherUserId == null || otherUserId.isBlank()) {
            return;
        }
        disposables.add(safetyRepository.blockUser(otherUserId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    refreshPeerBlocked(true);
                    if (onBlocked != null) {
                        onBlocked.run();
                    }
                }, error -> ui.surfaceStreamFailure(error)));
    }

    /** Live per-conversation AI opt-out state used by the settings dialog. */
    public LiveData<AiOptOutState> getAiOptOutState() {
        return aiOptOutState;
    }

    public LiveData<WallpaperState> getWallpaperState() {
        return wallpaper.state();
    }

    public void setWallpaperPreset(@Nullable String key, int dim) {
        wallpaper.setWallpaperPreset(key, dim);
    }

    public void setWallpaperDim(int dim) {
        wallpaper.setWallpaperDim(dim);
    }

    public void setCustomWallpaperUri(@NonNull Uri uri) {
        wallpaper.setCustomWallpaperUri(uri);
    }

    public void resetWallpaper() {
        wallpaper.resetWallpaper();
    }

    private void syncWallpaperState(@NonNull UiState state) {
        wallpaper.sync(state.getWallpaperKey(), state.getWallpaperDim());
    }

    public LiveData<ChatSearchState> getSearchState() {
        return searchController.state();
    }

    public LiveData<List<GroupMember>> getGroupMembers() {
        return typing.members();
    }

    public MentionDraft getMentionDraft() {
        return composer.getMentionDraft();
    }

    public void loadGroupMembers() {
        disposables.add(conversationRepository.groupDetail(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof Result.Success<?> success
                            && success.getValue() instanceof GroupDetail detail) {
                        typing.setMembers(detail.getMembers());
                    }
                }, ui::surfaceStreamFailure));
    }

    public ChatSingleLiveEvent<ChatActionEvent> getActionEvents() {
        return actionEvents;
    }

    public ChatSingleLiveEvent<String> getJumpTargets() {
        return jumps.getJumpTargets();
    }

    public record CitationJumpResult(@NonNull String messageId, @Nullable Long seq, @NonNull MessageJump result) {}

    public ChatSingleLiveEvent<CitationJumpResult> getCitationJumps() {
        return jumps.getCitationJumps();
    }

    /** True while a jump target outside the loaded window is still being paged in. */
    public LiveData<Boolean> getJumpInFlight() {
        return jumps.getJumpInFlight();
    }

    private void observeRepositoryState() {
        disposables.add(messageRepository.messagesFlow(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(messages -> {
                    translations.reconcileTranslations(ui.current().getMessages(), messages);
                    applyMessages(messages);
                    // While the chat host is stopped (HOME, screen off, another
                    // activity), new messages must stay unread so the closed-app
                    // push worker still alerts; only the visible chat sends read.
                    if (hostResumed) history.markNewestIncomingRead(messages);
                    translations.maybeAutoTranslate(messages);
                }, ui::surfaceStreamFailure));
        disposables.add(conversationRepository.conversationFlow(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(summary -> summary.ifPresent(this::applyConversation),
                        ui::surfaceStreamFailure));
        disposables.add(session.getIsOpen()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(connected -> {
                    webSocketOpen = Boolean.TRUE.equals(connected);
                    realtimeConnected.setValue(webSocketOpen);
                    updateConnectivityState();
                },
                        ui::surfaceStreamFailure));
        Flowable<Boolean> wakeState = session.getIsServerStarting();
        if (wakeState != null) {
            disposables.add(wakeState
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(serverStarting::setValue, ui::surfaceStreamFailure));
        }
        attachments.observeProgress();
        disposables.add(messageRepository.getRestReachability()
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(reachable -> {
                    restReachable = Boolean.TRUE.equals(reachable);
                    updateConnectivityState();
                },
                        ui::surfaceStreamFailure));
        if (settingsRepository != null) {
            disposables.add(settingsRepository.getShowSeen()
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(show -> ui.update(state -> state.withShowSeen(Boolean.TRUE.equals(show))),
                            ui::surfaceStreamFailure));
            io.reactivex.rxjava3.core.Flowable<Long> wpRev = settingsRepository.getLocalWallpaperRevision();
            if (wpRev != null) {
                disposables.add(wpRev
                        .subscribeOn(Schedulers.io())
                        .observeOn(AndroidSchedulers.mainThread())
                        .subscribe(rev -> syncWallpaperState(ui.current()),
                                ui::surfaceStreamFailure));
            }
        }
        disposables.add(messageRepository.pinsFlow(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(pins -> ui.update(state -> state.withPins(pins)),
                        ui::surfaceStreamFailure));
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
                    ui.update(state -> state.withError(error));
                },
                        ui::surfaceStreamFailure));
        disposables.add(messageRepository.getSendValidationFailures()
                .filter(failure -> conversationId.equals(failure.conversationId()))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(failure -> ui.update(state ->
                                state.withSendValidationFailure(failure.clientMessageId())),
                        ui::surfaceStreamFailure));
        typing.observe();
        observeGroupReadReceipts();
        refreshKeysetNotice();
    }

    /**
     * Keeps the open group's per-member read receipts live: message Repository
     * emits one ReadEvent per realtime MESSAGE_READ for this conversation.
     * Hidden/unknown/self/other-conversation events are ignored by the pure
     * state helper.
     */
    private void observeGroupReadReceipts() {
        Maybe<String> currentUser = messageRepository.currentUserId();
        if (currentUser != null) {
            disposables.add(currentUser
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(id -> myUserId = id, ignored -> { }));
        }
        Flowable<ReadEvent> readEvents = messageRepository.getReadEvents();
        if (readEvents != null) {
            disposables.add(readEvents
                    .subscribeOn(Schedulers.io())
                    .observeOn(AndroidSchedulers.mainThread())
                    .subscribe(event -> {
                        if (event != null) typing.onReadEvent(event, myUserId);
                    }, ui::surfaceStreamFailure));
        }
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
                .subscribe(verdict -> ui.update(state -> state.withKeysetVerdict(
                        verdict.trust(), verdict.invalidMarked())),
                        ignored -> { }));
    }

    /** The durable verdict plus the invalid-episode flag read alongside it. */
    private record KeysetVerdict(KeysetTrust trust, boolean invalidMarked) { }

    private void updateConnectivityState() {
        UiState before = ui.current();
        boolean connected = webSocketOpen || restReachable;
        ui.update(state -> state.withConnected(connected));
        ChatError error = before.getChatError();
        if (connected && !before.isConnected() && !before.isLoading()
                && error != null && error.getOperation() == ErrorOperation.INITIAL_HISTORY
                && error.getError() instanceof ApiError.Network) {
            history.beginInitialHistoryReload();
        }
    }

    private void applyMessages(List<ChatMessage> messages) {
        ui.update(state -> state.withMessages(messages));
    }

    private void applyConversation(ConversationSummary conversation) {
        if (conversation == null) {
            return;
        }
        AiOptOutState current = aiOptOutState.getValue();
        if (current != null && !current.isBusy()) {
            aiOptOutState.setValue(current.withOptOut(conversation.isAiOptOut()));
        }
        typing.syncScope(conversation);
        ui.update(state -> state.withConversation(conversation));
        syncWallpaperState(ui.current());
    }

    /** Reads the caller's own AI opt-out state; called when the settings dialog opens. */
    public void loadAiOptOut() {
        if (conversationId.isBlank()) return;
        AiOptOutState current = currentAiOptOutState();
        if (current.isSaving()) return;
        long generation = ++aiOptOutLoadGeneration;
        aiOptOutState.setValue(current.withLoading(true).withError(null));
        aiOptOutLoadDisposable.set(conversationRepository.getAiOptOut(conversationId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (generation != aiOptOutLoadGeneration) return;
                            AiOptOutState latest = currentAiOptOutState();
                            if (latest.isSaving()) return;
                            AiOptOutState state = latest.withLoading(false);
                            if (result instanceof Result.Success<?> success) {
                                aiOptOutState.setValue(state.withOptOut(
                                        Boolean.TRUE.equals(success.getValue())).withError(null));
                            } else if (result instanceof Result.Failure<?> failure) {
                                aiOptOutState.setValue(state.withError(failure.getError()));
                            }
                        },
                        error -> {
                            if (generation != aiOptOutLoadGeneration) return;
                            AiOptOutState latest = currentAiOptOutState();
                            if (latest.isSaving()) return;
                            aiOptOutState.setValue(latest
                                    .withLoading(false)
                                    .withError(ChatUiStore.toApiError(error)));
                        }));
    }

    /**
     * Writes the AI opt-out through the server first. The switch moves
     * optimistically, then reverts with a visible error if the call fails.
     */
    public void setAiOptOut(boolean optOut) {
        if (conversationId.isBlank()) return;
        AiOptOutState before = currentAiOptOutState();
        if (before.isSaving() || before.getOptOut() == optOut) return;
        aiOptOutLoadGeneration++;
        aiOptOutLoadDisposable.set(Disposable.empty());
        aiOptOutState.setValue(before.withSaving(true).withLoading(false)
                .withOptOut(optOut).withError(null));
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
                                .withError(ChatUiStore.toApiError(error)))));
    }

    // ------------------------------------------------------------------
    // Message translation
    // ------------------------------------------------------------------

    public LiveData<Map<String, TranslationUiState>> getTranslations() {
        return translations.getTranslations();
    }

    public LiveData<TranslatePrefsState> getTranslatePrefsState() {
        return translations.getTranslatePrefsState();
    }

    public void loadTranslatePrefs() {
        translations.loadTranslatePrefs();
    }

    @NonNull
    public String effectiveTargetLang() {
        return translations.effectiveTargetLang();
    }

    public void translateMessage(@NonNull ChatMessage message) {
        translations.translateMessage(message);
    }

    public void showOriginal(@NonNull ChatMessage message) {
        translations.showOriginal(message);
    }

    public void retryTranslation(@NonNull ChatMessage message) {
        translations.retryTranslation(message);
    }

    public boolean isTranslated(@NonNull String messageId) {
        return translations.isTranslated(messageId);
    }

    public void setAutoTranslate(boolean enabled) {
        translations.setAutoTranslate(enabled);
    }

    public void setTranslateTargetLang(@Nullable String targetLang) {
        translations.setTranslateTargetLang(targetLang);
    }

    @NonNull
    public Single<Result<com.nexachat.core.network.dto.TranslationGlossaryDto>> loadGlossary() {
        return translations.loadGlossary();
    }

    @NonNull
    public Single<Result<com.nexachat.core.network.dto.TranslationGlossaryDto>> saveGlossary(
            @NonNull java.util.List<com.nexachat.core.network.dto.TranslationGlossaryDto.Term> terms) {
        return translations.saveGlossary(terms);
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
                                ui.update(state -> state.withError(failure.getError()));
                            }
                        },
                        error -> ui.update(state -> state.withError(ChatUiStore.toApiError(error)))));
    }

    public void updateGroupAvatar(@NonNull Uri uri) {
        UiState state = ui.current();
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
                                ui.update(state -> state.withError(failure.getError()));
                            }
                        },
                        error -> ui.update(state -> state.withError(ChatUiStore.toApiError(error)))));
    }

    private AiOptOutState currentAiOptOutState() {
        AiOptOutState state = aiOptOutState.getValue();
        return state == null ? new AiOptOutState() : state;
    }

    /** Read watermark retained for the unread divider before this screen marks messages read. */
    public long peekLocalReadSeq() {
        return history.peekLocalReadSeq();
    }

    @Nullable
    public Long getUnreadDividerReadSnapshot() {
        return history.getUnreadDividerReadSnapshot();
    }

    public long peekMyLastReadSeq() {
        return history.peekMyLastReadSeq();
    }

    /** Resolve display names from the roster, falling back to named STOMP events. */
    public List<String> typingNames() {
        return typing.typingNames();
    }

    public List<String> typingNames(@NonNull com.nexachat.data.support.ContactDirectory directory) {
        return typing.typingNames(directory);
    }

    // ---- user actions ----

    public void onInputChange(String value) {
        composer.onInputChange(value);
    }

    public void onComposerDraftChange(MentionDraft draft) {
        composer.onComposerDraftChange(draft);
    }

    public LiveData<String> getClipLinkToCopy() {
        return composer.getClipLinkToCopy();
    }

    public void onClipCopyPromptShown() {
        composer.onClipCopyPromptShown();
    }

    /**
     * Persists the current composer draft immediately, cancelling the pending
     * debounce. Called on pause/stop so a draft is never lost before
     * {@link #onCleared()}. An empty draft deletes the stored row; the write is
     * skipped entirely when nothing was ever drafted or restored.
     */
    public void flushComposerDraft() {
        composer.flushComposerDraft();
    }

    public boolean isGlossaryEditorOpen() {
        return Boolean.TRUE.equals(savedStateHandle.get(KEY_GLOSSARY_OPEN));
    }

    public boolean isGlossaryEditorLoaded() {
        return Boolean.TRUE.equals(savedStateHandle.get(KEY_GLOSSARY_LOADED));
    }

    @Nullable
    public String glossaryEditorDraft() {
        return savedStateHandle.get(KEY_GLOSSARY_DRAFT);
    }

    public void beginGlossaryEditor(@NonNull String encodedDraft) {
        savedStateHandle.set(KEY_GLOSSARY_OPEN, true);
        savedStateHandle.set(KEY_GLOSSARY_LOADED, false);
        savedStateHandle.set(KEY_GLOSSARY_DRAFT, encodedDraft);
    }

    public void setGlossaryEditorDraft(@NonNull String encodedDraft) {
        savedStateHandle.set(KEY_GLOSSARY_DRAFT, encodedDraft);
    }

    public void markGlossaryEditorLoaded() {
        savedStateHandle.set(KEY_GLOSSARY_LOADED, true);
    }

    public void closeGlossaryEditor() {
        savedStateHandle.set(KEY_GLOSSARY_OPEN, false);
        savedStateHandle.set(KEY_GLOSSARY_LOADED, false);
        savedStateHandle.set(KEY_GLOSSARY_DRAFT, null);
    }

    /** Optimistic send — the outbox row renders SENDING immediately. */
    public void send() {
        composer.send();
    }

    /**
     * Clears the composer box, mention state, and the persisted draft when the
     * draft was consumed outside {@link #send()} (scheduled send). Mirrors the
     * post-send clearing exactly.
     */
    public void clearComposerDraft() {
        composer.clearComposerDraft();
    }

    /**
     * Shares a parsed location/contact payload as an ordinary TEXT message —
     * same keyset refusal, outbox, sync and E2EE path as {@link #send()}.
     * The composer draft is untouched; the pending reply target is consumed.
     */
    public void sendSharedContent(@NonNull SharedContent.Shared shared) {
        composer.sendSharedContent(shared);
    }

    /** Tap a FAILED bubble to requeue it in the outbox. */
    public void retryFailed(String clientMessageId) {
        composer.retryFailed(clientMessageId);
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
        jumps.jumpToMessage(messageId, targetSeq);
    }

    /** Reports Ask source outcomes separately from timeline errors. */
    public void jumpToCitation(@NonNull String messageId, @Nullable Long targetSeq) {
        jumps.jumpToCitation(messageId, targetSeq);
    }

    /** Server edit affordance: own, delivered, live TEXT messages only. Encrypted
     *  messages cannot be re-keyed per recipient, so the server rejects edits. */
    public boolean canEdit(ChatMessage message) {
        return edits.canEdit(message);
    }

    /** Delete is author-only but includes attachment messages. */
    public boolean canDelete(ChatMessage message) {
        return actions.canDelete(message);
    }

    public void editMessage(String messageId, String newContent) {
        edits.editMessage(messageId, newContent);
    }

    public void editMessage(String messageId, MentionDraft draft) {
        edits.editMessage(messageId, draft);
    }

    public LiveData<ChatEditSession> getEditSession() {
        return edits.getEditSession();
    }

    @Nullable
    public ChatEditSession currentEditSession() {
        return edits.currentEditSession();
    }

    public boolean isEditing() {
        return edits.isEditing();
    }

    public MentionDraft currentEditDraft() {
        return edits.currentEditDraft();
    }

    /** Opens an edit without replacing the ordinary composer draft. */
    public void beginEdit(ChatMessage message) {
        edits.beginEdit(message);
    }

    public void onEditDraftChange(@Nullable MentionDraft draft) {
        edits.onEditDraftChange(draft);
    }

    /** Drops the edit and leaves the ordinary composer draft in place. */
    public void cancelEdit() {
        edits.cancelEdit();
    }

    /**
     * Saves the current edit. The draft stays until the save succeeds, and a
     * failure or a second result does not clear the ordinary composer draft.
     */
    public void submitEdit() {
        edits.submitEdit();
    }

    public void deleteMessage(String messageId) {
        actions.deleteMessage(messageId);
    }

    public void deleteMessageForMe(String messageId) {
        actions.deleteMessageForMe(messageId);
    }

    public void discardRejectedAttachment(ChatMessage message) {
        actions.discardRejectedAttachment(message);
    }

    public void forwardMessage(String messageId, String targetConversationId) {
        actions.forwardMessage(messageId, targetConversationId);
    }

    // ---- in-conversation search ----

    public void search(String query) {
        searchController.search(query);
    }

    public void loadMoreSearch() {
        searchController.loadMoreSearch();
    }

    public void clearSearch() {
        searchController.clearSearch();
    }

    // ---- reply, reactions, and pins ----

    public void setReplyTarget(ChatMessage message) {
        if (!ChatBubbleRules.isMessageReplyable(message.getStatus()) || message.isDeleted()
                || message.isDecryptFailed()) {
            return;
        }
        String snippet = message.getContent() == null ? message.getType() : message.getContent();
        ui.update(state -> state.withReplyTarget(new ReplyTarget(
                message.getId(), message.getSenderDisplayName(), snippet)));
    }

    public void clearReplyTarget() {
        ui.update(state -> state.withReplyTarget(null));
    }

    public void toggleReaction(ChatMessage message, String emoji) {
        actions.toggleReaction(message, emoji);
    }

    public void togglePin(ChatMessage message) {
        actions.togglePin(message);
    }

    /** Pins or unpins this conversation for the caller. */
    public void setConversationPinned(boolean pinned) {
        if (conversationId.isBlank()) return;
        disposables.add(conversationRepository.setConversationPinned(conversationId, pinned)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof Result.Failure<?> failure) {
                        ui.update(state -> state.withError(failure.getError()));
                    }
                }, error -> ui.update(state -> state.withError(new ApiError.Network(error.getMessage())))));
    }

    // ---- attachments ----

    public void sendAttachments(List<Uri> uris) {
        sendAttachments(uris, null);
    }

    public void sendAttachments(List<Uri> uris, @Nullable Long durationMs) {
        attachments.sendAttachments(uris, durationMs);
    }

    public void removePendingAttachment(String localId) {
        attachments.removePendingAttachment(localId);
    }

    /** Re-runs the upload for a FAILED pending row, keeping its retained Uri. */
    public void retryPendingAttachment(String localId) {
        attachments.retryPendingAttachment(localId);
    }

    public static boolean canRetryPendingAttachment(PendingAttachment row) {
        return ChatAttachmentController.canRetryPendingAttachment(row);
    }

    /** FILE bubble tap. The empty case represents a download failure. */
    public Maybe<File> attachmentFile(AttachmentDto attachment) {
        return attachments.attachmentFile(attachment);
    }

    /** Loads one older page using the oldest currently rendered sequence. */
    public void loadOlder() {
        history.loadOlder();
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

    /** Backgrounding the visible chat must make new messages unread/alerts again. */
    public void onHostStopped() {
        if (conversationId.isEmpty()) return;
        hostResumed = false;
        hostConversationClosed = true;
        messageRepository.closeConversation(conversationId);
    }

    /** Restores the open conversation and read state when the chat becomes visible again. */
    public void onHostResumed() {
        if (conversationId.isEmpty()) return;
        hostResumed = true;
        if (!hostConversationClosed) return;
        hostConversationClosed = false;
        messageRepository.resumeConversation(conversationId);
        disposables.add(messageRepository.openConversation(conversationId)
                .subscribe(() -> { }, ignored -> { }));
        // Messages that arrived and stayed unread while backgrounded are now
        // visible in the open thread, so send their read receipt immediately.
        history.markNewestIncomingRead(ui.current().getMessages());
    }

    @Override
    protected void onCleared() {
        composer.finishWrites();
        aiOptOutLoadDisposable.dispose();
        disposables.clear();
        translations.dispose();
        searchController.dispose();
        attachments.clearSelections();
        typing.clear();
        releaseVoiceRecorder();
        messageRepository.closeConversation(conversationId);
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

        public WallpaperState withDim(int nextDim) {
            return new WallpaperState(presetKey, nextDim, localPhotoPath, localPhotoModifiedMs, busy, error);
        }

        public WallpaperState withBusy(boolean nextBusy) {
            return new WallpaperState(presetKey, dim, localPhotoPath, localPhotoModifiedMs, nextBusy, error);
        }

        public WallpaperState withError(@Nullable ApiError nextError) {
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

        public TranslatePrefsState withAutoTranslate(boolean next) {
            return new TranslatePrefsState(next, targetLang, loading, saving, error);
        }

        public TranslatePrefsState withTargetLang(@Nullable String next) {
            return new TranslatePrefsState(autoTranslate, next, loading, saving, error);
        }

        public TranslatePrefsState withLoading(boolean next) {
            return new TranslatePrefsState(autoTranslate, targetLang, next, saving, error);
        }

        public TranslatePrefsState withSaving(boolean next) {
            return new TranslatePrefsState(autoTranslate, targetLang, loading, next, error);
        }

        public TranslatePrefsState withError(@Nullable ApiError next) {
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
                    .filter(message -> message.getStatus() == DeliveryStatus.SENDING
                            || message.getStatus() == DeliveryStatus.FAILED)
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

        public UiState withInput(String nextInput) {
            return copy(loading, messages, sending, nextInput, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        public UiState withPeerTyping(boolean nextPeerTyping) {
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

        public UiState withHasMore(boolean nextHasMore) {
            return copy(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, nextHasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        public UiState withLoading(boolean nextLoading) {
            return copy(nextLoading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pendingAttachments, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        public UiState withError(@Nullable ApiError nextError) {
            return withChatError(nextError == null
                    ? null : new ChatError(nextError, ErrorOperation.OTHER, null, null));
        }

        public UiState withHistoryError(
                ApiError nextError, ErrorOperation operation, @Nullable Long oldestSequence) {
            return withChatError(new ChatError(nextError, operation, oldestSequence, null));
        }

        public UiState withSendError(ApiError nextError, @Nullable String clientMessageId) {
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

        public UiState withoutErrorIf(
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

        public UiState withPendingAttachments(List<PendingAttachment> pending) {
            return copy(loading, messages, sending, input, peerTyping, peerName, peerAvatar, group,
                    canPin, connected, hasMore, chatError, pending, replyTarget, pins,
                    peerReadSeq, peerDeliveredSeq, peerPresence, otherUserId,
                    showSeen, conversationPinned, e2eeEnabled, lastMessageEncrypted, keysetTrust, keysetInvalidMarked, disappearingSeconds, wallpaperKey, wallpaperDim);
        }

        public UiState withReplyTarget(@Nullable ReplyTarget target) {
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
