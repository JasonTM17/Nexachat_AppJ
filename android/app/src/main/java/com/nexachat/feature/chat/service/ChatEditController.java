package com.nexachat.feature.chat.service;

import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.SavedStateHandle;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.support.MessageMentionCodec;
import com.nexachat.data.repository.MessageRepository;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.Disposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import com.nexachat.feature.chat.model.ChatBubbleRules;
import com.nexachat.feature.chat.model.ChatEditSession;
import com.nexachat.feature.chat.model.MentionDraft;
import com.nexachat.feature.chat.repository.ChatUiStore;
import com.nexachat.feature.chat.viewmodel.ChatActionEvent;
import com.nexachat.feature.chat.viewmodel.ChatSingleLiveEvent;
/** Restores and submits message edits independently of the ordinary composer draft. */
public final class ChatEditController {
    private final String conversationId;
    private final MessageRepository messageRepository;
    private final SavedStateHandle savedStateHandle;
    private final ChatSingleLiveEvent<ChatActionEvent> actionEvents;
    private final ChatUiStore ui;
    private final CompositeDisposable disposables;
    private final MutableLiveData<ChatEditSession> editSession;
    private final SerialDisposable submitEditDisposable = new SerialDisposable();
    private long editRequestGeneration;
    private boolean editSubmitInFlight;

    public ChatEditController(
            String conversationId,
            MessageRepository messageRepository,
            SavedStateHandle savedStateHandle,
            ChatSingleLiveEvent<ChatActionEvent> actionEvents,
            ChatUiStore ui,
            CompositeDisposable disposables) {
        this.conversationId = conversationId;
        this.messageRepository = messageRepository;
        this.savedStateHandle = savedStateHandle;
        this.actionEvents = actionEvents;
        this.ui = ui;
        this.disposables = disposables;
        this.disposables.add(submitEditDisposable);
        this.editSession = new MutableLiveData<>(restoreEditSession());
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
                        ui.update(state -> state.withError(failure.getError()));
                    }
                }, ui::surfaceStreamFailure));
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
                        ui.update(state -> state.withError(failure.getError()));
                    }
                }, ui::surfaceStreamFailure));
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
        editRequestGeneration++;
        editSubmitInFlight = false;
        submitEditDisposable.set(Disposable.empty());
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
        editRequestGeneration++;
        editSubmitInFlight = false;
        submitEditDisposable.set(Disposable.empty());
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
        long generation = ++editRequestGeneration;
        editSubmitInFlight = true;
        submitEditDisposable.set(messageRepository.editMessage(conversationId, messageId,
                        trimmed.getContent(), trimmed.getMentions(), trimmed.isMentionAll())
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (generation != editRequestGeneration) {
                        return;
                    }
                    editSubmitInFlight = false;
                    if (result instanceof Result.Success<?>) {
                        clearEditIfMatches(messageId, trimmed);
                        actionEvents.emit(new ChatActionEvent.MessageEdited(messageId));
                    } else if (result instanceof Result.Failure<?> failure) {
                        ui.update(state -> state.withError(failure.getError()));
                    }
                }, error -> {
                    if (generation != editRequestGeneration) {
                        return;
                    }
                    editSubmitInFlight = false;
                    ui.surfaceStreamFailure(error);
                }));
    }

    private void clearEditIfMatches(String messageId, MentionDraft submitted) {
        ChatEditSession current = currentEditSession();
        if (current == null || !messageId.equals(current.getMessageId())) {
            return;
        }
        MentionDraft latest = current.getDraft().trimmed();
        if (submitted.getContent().equals(latest.getContent())
                && submitted.getMentions().equals(latest.getMentions())
                && submitted.isMentionAll() == latest.isMentionAll()) {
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
}
