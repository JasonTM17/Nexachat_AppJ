package com.nexachat.feature.chat.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.data.repository.ComposerDraftRepository;
import com.nexachat.data.support.MessageMentionCodec;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.ErrorOperation;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.KeysetPause;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.ReplyTarget;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.UiState;
import com.nexachat.feature.feed.model.ShortVideoLinks;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import io.reactivex.rxjava3.subjects.PublishSubject;
import io.reactivex.rxjava3.subjects.Subject;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import com.nexachat.feature.chat.model.MentionDraft;
import com.nexachat.feature.chat.model.SharedContent;
import com.nexachat.feature.chat.repository.ChatUiStore;
/** Owns composer restoration, serialized draft writes and optimistic sends with reply recovery. */
public final class ChatComposerController {
    private final String conversationId;
    private final MessageRepository messageRepository;
    private final SavedStateHandle savedStateHandle;
    @Nullable private final ComposerDraftRepository composerDraftRepository;
    private final ChatTypingController typing;
    private final BooleanSupplier editing;
    private final ChatUiStore ui;
    private final CompositeDisposable disposables;
    public static final String KEY_INPUT = "chat_input";
    private static final String KEY_MENTIONS = "chat_mentions";
    private static final String KEY_MENTION_ALL_OFFSET = "chat_mention_all_offset";
    private static final String KEY_MENTION_ALL_LENGTH = "chat_mention_all_length";
    private final MutableLiveData<String> clipLinkToCopy = new MutableLiveData<>();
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
    private long draftGeneration;

    public ChatComposerController(
            String conversationId,
            MessageRepository messageRepository,
            SavedStateHandle savedStateHandle,
            @Nullable ComposerDraftRepository composerDraftRepository,
            ChatTypingController typing,
            BooleanSupplier editing,
            ChatUiStore ui,
            CompositeDisposable disposables) {
        this.conversationId = conversationId;
        this.messageRepository = messageRepository;
        this.savedStateHandle = savedStateHandle;
        this.composerDraftRepository = composerDraftRepository;
        this.typing = typing;
        this.editing = editing;
        this.ui = ui;
        this.disposables = disposables;
        disposables.add(draftPersistDisposable);
    }

    public void restore(@Nullable String input) {
        String clipId = ShortVideoLinks.postId(savedStateHandle.get(ShortVideoLinks.ARG_SHARE_LINK));
        String clipUrl = ShortVideoLinks.shareUrl(clipId);
        String sharedText = clipUrl != null ? clipUrl : savedStateHandle.get("shareText");
        restoreComposerDraftIfNeeded(input, sharedText);
    }

    public MentionDraft getMentionDraft() {
        UiState state = ui.current();
        String content = state.getInput();
        String json = savedStateHandle.get(KEY_MENTIONS);
        int allOffset = savedStateHandle.get(KEY_MENTION_ALL_OFFSET) == null
                ? -1 : savedStateHandle.get(KEY_MENTION_ALL_OFFSET);
        int allLength = savedStateHandle.get(KEY_MENTION_ALL_LENGTH) == null
                ? 0 : savedStateHandle.get(KEY_MENTION_ALL_LENGTH);
        return MentionDraft.restore(content, MessageMentionCodec.decode(json), allOffset, allLength);
    }

    public void onInputChange(String value) {
        draftGeneration++;
        ui.update(state -> state.withInput(value));
        savedStateHandle.set(KEY_INPUT, value);
        typing.onInputChange(value);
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
        if (draftReadable && !editing.getAsBoolean() && getMentionDraft().getContent().isEmpty()) {
            onComposerDraftChange(MentionDraft.empty(clipLink));
        } else {
            clipLinkToCopy.setValue(clipLink);
        }
    }

    public LiveData<String> getClipLinkToCopy() { return clipLinkToCopy; }

    public void onClipCopyPromptShown() { clipLinkToCopy.setValue(null); }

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
     * the ViewModel is cleared. An empty draft deletes the stored row; the write is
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

    /** Optimistic send — the outbox row renders SENDING immediately. */
    public void send() {
        UiState state = ui.current();
        KeysetPause pause = state.getKeysetPause();
        if (pause != KeysetPause.NONE) {
            // The durable verdict refuses this send before the outbox row is
            // even written; keep the draft in the box and re-announce the
            // reason instead of minting another FAILED row.
            ui.update(current -> current.withError(new ApiError.Unknown(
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
            typing.clearOwnTypingSignal();
            return;
        }
        typing.clearOwnTypingSignal();
        ReplyTarget replyTarget = state.getReplyTarget();
        String replyToId = replyTarget == null ? null : replyTarget.getMessageId();
        // Keep a durable copy of the text until the outbox row exists: a kill
        // between clearing the box and the insert used to drop the message
        // with no draft and no outbox row.
        flushComposerDraft();
        savedStateHandle.set(KEY_INPUT, "");
        clearMentionDraft();
        ui.update(current -> current.withInput("").withReplyTarget(null));
        long sendDraftGeneration = draftGeneration;
        io.reactivex.rxjava3.core.Completable send = draft.getMentions().isEmpty() && !draft.isMentionAll()
                ? messageRepository.send(conversationId, text, replyToId, MessageDto.TYPE_TEXT, List.of())
                : messageRepository.send(conversationId, text, replyToId, MessageDto.TYPE_TEXT,
                        List.of(), draft.getMentions(), draft.isMentionAll());
        disposables.add(send
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    ui.clearError(ErrorOperation.SEND, null, null);
                    if (sendDraftGeneration == draftGeneration && ui.current().getInput().isEmpty()) {
                        clearPersistedComposerDraft();
                    }
                },
                        error -> {
                            boolean queued = error instanceof MessageRepository.QueuedForDeliveryException;
                            Throwable surface = queued ? error.getCause() : error;
                            // Only an unqueued refusal belongs back in the box, and
                            // never over text the user typed after pressing send.
                            if (!queued && ui.current().getInput().isEmpty()) {
                                restoreComposerDraft(original, replyTarget);
                            } else if (queued && sendDraftGeneration == draftGeneration
                                    && ui.current().getInput().isEmpty()) {
                                // The durable outbox row already owns delivery, so the
                                // persisted composer draft must not survive as a second
                                // sendable copy in the inbox preview or a restored box.
                                clearPersistedComposerDraft();
                            }
                            ui.update(current -> current.withSendError(ChatUiStore.toApiError(surface), null));
                        }));
    }

    private void restoreComposerDraft(@NonNull MentionDraft draft, @Nullable ReplyTarget replyTarget) {
        draftGeneration++;
        savedStateHandle.set(KEY_INPUT, draft.getContent());
        savedStateHandle.set(KEY_MENTIONS, MessageMentionCodec.encode(draft.getMentions()));
        savedStateHandle.set(KEY_MENTION_ALL_OFFSET, draft.getMentionAllOffset());
        savedStateHandle.set(KEY_MENTION_ALL_LENGTH, draft.getMentionAllLength());
        ui.update(current -> current.withInput(draft.getContent()).withReplyTarget(replyTarget));
        persistComposerDraftDebounced(draft);
    }

    /**
     * Clears the composer box, mention state, and the persisted draft when the
     * draft was consumed outside {@link #send()} (scheduled send). Mirrors the
     * post-send clearing exactly.
     */
    public void clearComposerDraft() {
        draftGeneration++;
        typing.clearOwnTypingSignal();
        savedStateHandle.set(KEY_INPUT, "");
        clearMentionDraft();
        clearPersistedComposerDraft();
        ui.update(current -> current.withInput("").withReplyTarget(null));
    }

    /**
     * Shares a parsed location/contact payload as an ordinary TEXT message —
     * same keyset refusal, outbox, sync and E2EE path as {@link #send()}.
     * The composer draft is untouched; the pending reply target is consumed.
     */
    public void sendSharedContent(@NonNull SharedContent.Shared shared) {
        UiState state = ui.current();
        KeysetPause pause = state.getKeysetPause();
        if (pause != KeysetPause.NONE) {
            ui.update(current -> current.withError(new ApiError.Unknown(
                    switch (pause) {
                        case CHANGED -> MessageRepository.ERROR_E2EE_KEYSET_CHANGED;
                        case INVALID -> MessageRepository.ERROR_E2EE_KEYSET_INVALID;
                        default -> MessageRepository.ERROR_E2EE_DOWNGRADE_BLOCKED;
                    })));
            return;
        }
        ReplyTarget replyTarget = state.getReplyTarget();
        String replyToId = replyTarget == null ? null : replyTarget.getMessageId();
        ui.update(current -> current.withReplyTarget(null));
        io.reactivex.rxjava3.core.Completable send = messageRepository.send(
                conversationId,
                SharedContent.encode(shared),
                replyToId,
                MessageDto.TYPE_TEXT,
                List.of());
        disposables.add(send
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> ui.clearError(ErrorOperation.SEND, null, null),
                        error -> ui.update(current -> current.withSendError(ChatUiStore.toApiError(error), null))));
    }

    /** Tap a FAILED bubble to requeue it in the outbox. */
    public void retryFailed(String clientMessageId) {
        if (ui.current().getKeysetPause() != KeysetPause.NONE) {
            // Bubble-level retry affordances already hide while paused; this
            // guards the chat-error retry path reaching the same refusal.
            return;
        }
        ui.clearError(ErrorOperation.SEND, null, clientMessageId);
        disposables.add(messageRepository.retry(clientMessageId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {},
                        error -> ui.update(state -> state.withSendError(
                                ChatUiStore.toApiError(error), clientMessageId))));
    }

    private void clearMentionDraft() {
        savedStateHandle.set(KEY_MENTIONS, "[]");
        savedStateHandle.set(KEY_MENTION_ALL_OFFSET, -1);
        savedStateHandle.set(KEY_MENTION_ALL_LENGTH, 0);
    }

    public void finishWrites() {
        flushComposerDraft();
        // Completing upstream drains every queued draft write through the lane
        // before it terminates, so the final flush still reaches Room.
        draftWrites.onComplete();
    }
}
