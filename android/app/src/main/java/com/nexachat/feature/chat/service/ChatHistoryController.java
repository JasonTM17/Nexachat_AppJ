package com.nexachat.feature.chat.service;

import androidx.annotation.Nullable;
import com.nexachat.core.common.Result;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.repository.ConversationRepository;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.ErrorOperation;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.UiState;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import com.nexachat.feature.chat.model.ChatPages;
import com.nexachat.feature.chat.model.UnreadDividerRule;
import com.nexachat.feature.chat.repository.ChatUiStore;
/** Owns initial and older history loads, read watermarks and reconnect recovery. */
public final class ChatHistoryController {
    private final String conversationId;
    private final MessageRepository messageRepository;
    private final ConversationRepository conversationRepository;
    private final ChatUiStore ui;
    private final CompositeDisposable disposables;
    private final SerialDisposable initialHistoryDisposable = new SerialDisposable();
    private boolean initialHistoryReloadInFlight;
    private long lastReadSeq;
    @Nullable private Long unreadDividerReadSnapshot;
    private boolean loadingOlder;

    public ChatHistoryController(
            String conversationId,
            MessageRepository messageRepository,
            ConversationRepository conversationRepository,
            ChatUiStore ui,
            CompositeDisposable disposables) {
        this.conversationId = conversationId;
        this.messageRepository = messageRepository;
        this.conversationRepository = conversationRepository;
        this.ui = ui;
        this.disposables = disposables;
        disposables.add(initialHistoryDisposable);
    }

    /**
     * Idempotent reload for the empty-history error path. No-ops when messages are already
     * cached or a reload is already in flight.
     */
    public void reloadInitialHistory() {
        UiState state = ui.current();
        if (!state.getMessages().isEmpty() || !state.getSending().isEmpty() || initialHistoryReloadInFlight) {
            return;
        }
        beginInitialHistoryReload();
    }

    public void beginInitialHistoryReload() {
        if (initialHistoryReloadInFlight) {
            return;
        }
        initialHistoryReloadInFlight = true;
        ui.update(current -> current.withoutErrorIf(ErrorOperation.INITIAL_HISTORY, null, null)
                .withLoading(true));
        initialHistoryDisposable.set(refreshInitialHistoryPage()
                .doFinally(() -> initialHistoryReloadInFlight = false)
                .subscribe(this::applyInitialHistoryPage, this::applyInitialHistoryFailure));
    }

    public void initializeConversation() {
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
            ui.update(state -> state.withoutErrorIf(ErrorOperation.INITIAL_HISTORY, null, null)
                    .withHasMore(page.getHasMore()));
        } else if (result instanceof Result.Failure<?> failure) {
            ui.update(state -> state.withHistoryError(
                    failure.getError(), ErrorOperation.INITIAL_HISTORY, null));
        }
        ui.update(state -> state.withLoading(false));
    }

    private void applyInitialHistoryFailure(Throwable error) {
        ui.update(state -> state.withHistoryError(
                ChatUiStore.toApiError(error), ErrorOperation.INITIAL_HISTORY, null));
        ui.update(state -> state.withLoading(false));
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

    public void markNewestIncomingRead(List<ChatMessage> messages) {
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
                .subscribe(() -> { }, ui::surfaceStreamFailure));
    }

    /** Loads one older page using the oldest currently rendered sequence. */
    public void loadOlder() {
        loadOlder(ChatPages.minimumSequence(ui.current().getMessages()));
    }

    public void loadOlder(@Nullable Long oldest) {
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
                        ui.update(state -> state.withoutErrorIf(ErrorOperation.OLDER_PAGE, oldest, null)
                                .withHasMore(page.getHasMore()));
                    } else if (result instanceof Result.Failure<?> failure) {
                        ui.update(state -> state.withHistoryError(
                                failure.getError(), ErrorOperation.OLDER_PAGE, oldest));
                    }
                }, error -> {
                    loadingOlder = false;
                    ui.update(state -> state.withHistoryError(
                            ChatUiStore.toApiError(error), ErrorOperation.OLDER_PAGE, oldest));
                }));
    }
}
