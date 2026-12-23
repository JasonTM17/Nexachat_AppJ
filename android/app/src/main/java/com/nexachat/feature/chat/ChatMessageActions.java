package com.nexachat.feature.chat;

import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.network.dto.AttachmentDto;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.ui.ForwardFilter;
import com.nexachat.data.AttachmentRepository;
import com.nexachat.data.ChatMessage;
import com.nexachat.data.MessageRepository;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.List;

/** Commands on existing messages, including recall recovery and forwarding attachments. */
final class ChatMessageActions {
    private final String conversationId;
    private final MessageRepository messageRepository;
    private final AttachmentRepository attachmentRepository;
    private final ChatSingleLiveEvent<ChatActionEvent> actionEvents;
    private final ChatUiStore ui;
    private final CompositeDisposable disposables;

    ChatMessageActions(
            String conversationId,
            MessageRepository messageRepository,
            AttachmentRepository attachmentRepository,
            ChatSingleLiveEvent<ChatActionEvent> actionEvents,
            ChatUiStore ui,
            CompositeDisposable disposables) {
        this.conversationId = conversationId;
        this.messageRepository = messageRepository;
        this.attachmentRepository = attachmentRepository;
        this.actionEvents = actionEvents;
        this.ui = ui;
        this.disposables = disposables;
    }

    /** Delete is author-only but includes attachment messages. */
    boolean canDelete(ChatMessage message) {
        return message.getMine()
                && ChatBubbleRules.isMessageReplyable(message.getStatus())
                && !message.isDeleted();
    }

    void deleteMessage(String messageId) {
        disposables.add(messageRepository.deleteMessage(conversationId, messageId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(result -> {
                    if (result instanceof Result.Failure<?> failure) {
                        if (failure.getError() instanceof ApiError.Unknown unknown
                                && ChatViewModel.ERROR_RECALL_WINDOW_EXPIRED.equals(unknown.getCode())) {
                            ui.update(state -> state.withError(
                                    new ApiError.Unknown(ChatViewModel.ERROR_RECALL_WINDOW_EXPIRED)));
                            disposables.add(messageRepository.refreshHistory(conversationId)
                                    .subscribeOn(Schedulers.io())
                                    .observeOn(AndroidSchedulers.mainThread())
                                    .subscribe(ignored -> {}, ui::surfaceStreamFailure));
                        } else {
                            ui.update(state -> state.withError(failure.getError()));
                        }
                    }
                }, ui::surfaceStreamFailure));
    }

    void deleteMessageForMe(String messageId) {
        disposables.add(messageRepository.hideMessageForMe(messageId)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {}, ui::surfaceStreamFailure));
    }

    void discardRejectedAttachment(ChatMessage message) {
        if (!ChatBubbleRules.canDiscardRejectedAttachment(message)
                || !conversationId.equals(message.getConversationId())) return;
        disposables.add(messageRepository.discardRejectedAttachment(message)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {}, ui::surfaceStreamFailure));
    }

    void forwardMessage(String messageId, String targetConversationId) {
        ChatMessage message = null;
        for (ChatMessage candidate : ui.current().getMessages()) {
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
                            ui::surfaceStreamFailure));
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
                        ui::surfaceStreamFailure));
    }

    void toggleReaction(ChatMessage message, String emoji) {
        if (!ChatBubbleRules.isMessageReplyable(message.getStatus()) || message.isDeleted()) {
            return;
        }
        disposables.add(messageRepository.toggleReaction(message.getId(), conversationId, emoji)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> { }, ui::surfaceStreamFailure));
    }

    void togglePin(ChatMessage message) {
        if (!ChatBubbleRules.isMessageReplyable(message.getStatus()) || message.isDeleted()) {
            return;
        }
        Completable operation = ui.current().isPinned(message.getId())
                ? messageRepository.unpinMessage(conversationId, message.getId())
                : messageRepository.pinMessage(conversationId, message.getId());
        disposables.add(operation.subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> { }, ui::surfaceStreamFailure));
    }
}
