package com.nexachat.feature.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.core.common.ApiError;
import com.nexachat.data.ChatMessage;
import com.nexachat.data.MessageJump;
import com.nexachat.data.MessageRepository;
import com.nexachat.feature.chat.ChatViewModel.CitationJumpResult;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.functions.Consumer;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.concurrent.atomic.AtomicLong;

/** Resolves timeline and citation jumps with a latest-request guard and shared paging indicator. */
final class ChatJumpController {
    private final String conversationId;
    private final MessageRepository messageRepository;
    private final ChatUiStore ui;
    private final CompositeDisposable disposables;
    private final ChatSingleLiveEvent<String> jumpTargets = new ChatSingleLiveEvent<>();
    private final ChatSingleLiveEvent<CitationJumpResult> citationJumps = new ChatSingleLiveEvent<>();
    private long messageJumpRequest;
    private final MutableLiveData<Boolean> jumpInFlight = new MutableLiveData<>(false);
    private final AtomicLong jumpInFlightCount = new AtomicLong();

    ChatJumpController(
            String conversationId,
            MessageRepository messageRepository,
            ChatUiStore ui,
            CompositeDisposable disposables) {
        this.conversationId = conversationId;
        this.messageRepository = messageRepository;
        this.ui = ui;
        this.disposables = disposables;
    }

    ChatSingleLiveEvent<String> getJumpTargets() {
        return jumpTargets;
    }

    ChatSingleLiveEvent<CitationJumpResult> getCitationJumps() {
        return citationJumps;
    }

    /** True while a jump target outside the loaded window is still being paged in. */
    LiveData<Boolean> getJumpInFlight() {
        return jumpInFlight;
    }

    /**
     * Loads history around {@code messageId} before emitting the scroll target.
     * When {@code targetSeq} is provided (e.g. from Ask citations), history loading
     * pages contiguously or jumps around {@code targetSeq} beyond {@link MessageRepository#MAX_JUMP_PAGES}.
     * Targets outside the loaded window can take noticeable time to page in, so
     * {@link #getJumpInFlight()} reports them while they load.
     */
    void jumpToMessage(String messageId, @Nullable Long targetSeq) {
        loadMessageJump(messageId, targetSeq, jump -> {
            if (jump == MessageJump.Found.INSTANCE) {
                jumpTargets.emit(messageId);
            } else if (jump == MessageJump.NotFound.INSTANCE) {
                ui.update(state -> state.withError(new ApiError.Unknown(ChatViewModel.ERROR_MESSAGE_GONE)));
            } else if (jump instanceof MessageJump.Failed failed) {
                ui.update(state -> state.withError(failed.getError()));
            }
        }, ui::surfaceStreamFailure);
    }

    /** Reports Ask source outcomes separately from timeline errors. */
    void jumpToCitation(@NonNull String messageId, @Nullable Long targetSeq) {
        Consumer<MessageJump> report = result ->
                citationJumps.emit(new CitationJumpResult(messageId, targetSeq, result));
        loadMessageJump(messageId, targetSeq, report,
                failure -> report.accept(new MessageJump.Failed(ChatUiStore.toApiError(failure))));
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
        for (ChatMessage message : ui.current().getMessages()) {
            if (messageId.equals(message.getId())) {
                return true;
            }
        }
        return false;
    }
}
