package com.nexachat.data.support;

import static com.nexachat.data.mapper.MessageEntityMapper.copyMessage;
import static com.nexachat.data.mapper.MessageEntityMapper.firstNonNull;
import static com.nexachat.data.mapper.MessageEntityMapper.hasSyncVersion;
import static com.nexachat.data.repository.MessageRepository.ERROR_MESSAGE_DELETED;
import static com.nexachat.data.repository.MessageRepository.ERROR_MESSAGE_NOT_FOUND;
import static com.nexachat.data.repository.MessageRepository.ERROR_NOT_MESSAGE_AUTHOR;
import static com.nexachat.data.repository.MessageRepository.ERROR_VALIDATION_FAILED;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.entity.MessageReactionEntity;
import com.nexachat.core.database.dao.PinDao;
import com.nexachat.core.database.entity.PinnedMessageEntity;
import com.nexachat.core.database.dao.ReactionDao;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.core.network.dto.EditMessageRequest;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessageMention;
import com.nexachat.core.network.stomp.ChatEvent;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import com.nexachat.data.mapper.MessageEntityMapper;
import com.nexachat.data.sync.SyncEngine;
/** Coordinates optimistic edits and deletes with authoritative events and guarded rollback. */
public final class MessageMutations {
    private final MessageApi messageApi;
    private final MessageCalls calls;
    private final MessageDao messageDao;
    private final ConversationDao conversationDao;
    private final ReactionDao reactionDao;
    private final PinDao pinDao;
    @Nullable private final SyncEngine syncEngine;
    private final MessageEntityMapper entities;
    private final SessionOperationTracker operationTracker;
    private final Function<String, Single<Boolean>> isMine;
    private final Consumer<Completable> scheduleDetached;
    /** A delete broadcast racing an optimistic DELETE must win over its rollback. */
    private final java.util.Set<String> pendingDeleteIds = ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> confirmedDeleteIds = ConcurrentHashMap.newKeySet();

    public MessageMutations(MessageApi messageApi, MessageCalls calls, MessageDao messageDao,
            ConversationDao conversationDao, ReactionDao reactionDao, PinDao pinDao,
            @Nullable SyncEngine syncEngine, MessageEntityMapper entities,
            SessionOperationTracker operationTracker, Function<String, Single<Boolean>> isMine,
            Consumer<Completable> scheduleDetached) {
        this.messageApi = messageApi;
        this.calls = calls;
        this.messageDao = messageDao;
        this.conversationDao = conversationDao;
        this.reactionDao = reactionDao;
        this.pinDao = pinDao;
        this.syncEngine = syncEngine;
        this.entities = entities;
        this.operationTracker = operationTracker;
        this.isMine = isMine;
        this.scheduleDetached = scheduleDetached;
    }

    public void clearForSessionBoundary() {
        pendingDeleteIds.clear();
        confirmedDeleteIds.clear();
    }

    public Single<Result<Unit>> editMessage(String conversationId, String messageId,
            String newContent, @Nullable List<MessageMention> mentions,
            @Nullable Boolean mentionAll) {
        String trimmed = newContent.trim();
        if (trimmed.isEmpty()) return Single.just(Result.failure(new ApiError.Unknown(ERROR_VALIDATION_FAILED)));
        AtomicReference<MessageEntity> optimisticRef = new AtomicReference<>();
        AtomicReference<MessageEntity> beforeRef = new AtomicReference<>();
        return operationTracker.track(messageDao.byId(messageId).map(Optional::of)
                .defaultIfEmpty(Optional.empty()).<Result<Unit>>flatMap(beforeOpt -> {
            if (beforeOpt.isEmpty()) return Single.just(Result.failure(new ApiError.Unknown(ERROR_MESSAGE_NOT_FOUND)));
            MessageEntity before = beforeOpt.get();
            beforeRef.set(before);
            return isMine.apply(before.getSenderId()).<Result<Unit>>flatMap(mine -> {
                if (!mine) return Single.just(Result.failure(new ApiError.Unknown(ERROR_NOT_MESSAGE_AUTHOR)));
                if (!MessageDto.TYPE_TEXT.equals(before.getType())) {
                    return Single.just(Result.failure(new ApiError.Unknown(ERROR_VALIDATION_FAILED)));
                }
                if (before.getDeletedAtEpochMs() != null) {
                    return Single.just(Result.failure(new ApiError.Unknown(ERROR_MESSAGE_DELETED)));
                }
                String nextMentionsJson = mentions == null
                        ? before.getMentionsJson() : MessageMentionCodec.encode(mentions);
                boolean nextMentionAll = mentionAll == null ? before.isMentionAll() : mentionAll;
                if (Objects.equals(before.getContent(), trimmed)
                        && Objects.equals(before.getMentionsJson(), nextMentionsJson)
                        && before.isMentionAll() == nextMentionAll) {
                    return Single.just(new Result.Success<>(Unit.INSTANCE));
                }
                MessageEntity optimistic = copyMessage(before, trimmed, before.getAttachmentsJson(),
                        System.currentTimeMillis(), before.getDeletedAtEpochMs(), before.getReplyToSnippet(),
                        nextMentionsJson, nextMentionAll);
                optimisticRef.set(optimistic);
                return messageDao.update(optimistic).andThen(calls.call(messageApi.editMessage(conversationId,
                                messageId, new EditMessageRequest(trimmed, mentions, mentionAll))))
                        .<Result<Unit>>flatMap(result -> {
                            if (result instanceof Result.Success<?> success) {
                                MessageDto dto = (MessageDto) success.getValue();
                                MessageEntity server = entities.toEntity(dto, conversationId);
                                if (server == null || server.getDeletedAtEpochMs() != null) {
                                    return Single.just(new Result.Success<>(Unit.INSTANCE));
                                }
                                MessageEntity authoritative = copyMessage(server, server.getContent(),
                                        server.getAttachmentsJson(), server.getEditedAtEpochMs() != null
                                                ? server.getEditedAtEpochMs() : optimistic.getEditedAtEpochMs(),
                                        server.getDeletedAtEpochMs(), server.getReplyToSnippet(),
                                        server.getMentionsJson(), server.isMentionAll());
                                return messageDao.byId(messageId).map(Optional::of).defaultIfEmpty(Optional.empty())
                                        .<Result<Unit>>flatMap(current -> {
                                            if (current.isEmpty() || !sameMessage(current.get(), optimistic)) {
                                                return Single.just(new Result.Success<>(Unit.INSTANCE));
                                            }
                                            return messageDao.update(authoritative)
                                                    .andThen(refreshLastMessagePreview(authoritative))
                                                    .andThen(Single.just(new Result.Success<>(Unit.INSTANCE)));
                                        });
                            }
                            return rollbackEdit(messageId, before, optimistic)
                                    .andThen(Single.just(Result.cast(result)));
                        });
            });
        }).onErrorResumeNext(error -> {
            MessageEntity optimistic = optimisticRef.get();
            MessageEntity before = beforeRef.get();
            Completable rollback = optimistic != null && before != null
                    ? rollbackEdit(messageId, before, optimistic) : Completable.complete();
            return rollback.andThen(Single.error(error));
        }).doOnDispose(() -> {
            MessageEntity optimistic = optimisticRef.get();
            MessageEntity before = beforeRef.get();
            if (optimistic != null && before != null) scheduleDetached.accept(rollbackEdit(messageId, before, optimistic));
        }).subscribeOn(Schedulers.io()));
    }

    public Single<Result<Unit>> deleteMessage(String conversationId, String messageId) {
        return operationTracker.track(Single.defer(() -> {
            if (!pendingDeleteIds.add(messageId)) return Single.just(new Result.Success<>(Unit.INSTANCE));
            confirmedDeleteIds.remove(messageId);
            AtomicReference<DeleteRollback> rollbackRef = new AtomicReference<>();
            Single<Result<Unit>> operation = messageDao.byId(messageId).map(Optional::of)
                .defaultIfEmpty(Optional.empty()).flatMap(beforeOpt -> {
                    if (beforeOpt.isEmpty()) return Single.just(Result.failure(new ApiError.Unknown(ERROR_MESSAGE_NOT_FOUND)));
                    MessageEntity before = beforeOpt.get();
                    if (before.getDeletedAtEpochMs() != null) {
                        return Single.just(new Result.Success<>(Unit.INSTANCE));
                    }
                    return reactionDao.forMessage(messageId).flatMap(reactions ->
                            pinDao.find(conversationId, messageId).map(Optional::of)
                                    .defaultIfEmpty(Optional.empty()).flatMap(pinOpt ->
                                            isLastMessage(before).flatMap(wasLast -> {
                                                MessageEntity optimistic = copyMessage(before, "", null,
                                                        before.getEditedAtEpochMs(), System.currentTimeMillis(),
                                                        before.getReplyToSnippet());
                                                DeleteRollback state = new DeleteRollback(before, optimistic,
                                                        reactions, pinOpt.orElse(null), wasLast);
                                                rollbackRef.set(state);
                                                Completable prepare = messageDao.update(optimistic)
                                                        .andThen(reactionDao.deleteForMessage(messageId))
                                                        .andThen(pinDao.delete(conversationId, messageId));
                                                if (wasLast) prepare = prepare.andThen(
                                                        conversationDao.markLastMessageDeleted(conversationId));
                                                return prepare.andThen(calls.call(messageApi.deleteMessage(conversationId, messageId)))
                                                        .flatMap(result -> {
                                                            if (result instanceof Result.Success<?>) {
                                                                return messageDao.clearReplySnippets(messageId)
                                                                        .andThen(Single.just(new Result.Success<>(Unit.INSTANCE)));
                                                            }
                                                            return (confirmedDeleteIds.contains(messageId)
                                                                    ? Completable.complete()
                                                                    : rollbackDeleteIfUnchanged(conversationId, state))
                                                                    .andThen(Single.just(Result.cast(result)));
                                                        });
                                            })));
                });
            return operation.onErrorResumeNext(error -> {
                    DeleteRollback state = rollbackRef.get();
                    Completable rollback = state != null && !confirmedDeleteIds.contains(messageId)
                            ? rollbackDeleteIfUnchanged(conversationId, state) : Completable.complete();
                    return rollback.andThen(Single.error(error));
                }).doOnDispose(() -> {
                    DeleteRollback state = rollbackRef.get();
                    if (state == null) {
                        pendingDeleteIds.remove(messageId);
                        confirmedDeleteIds.remove(messageId);
                    } else {
                        Completable cleanup = Completable.defer(() -> confirmedDeleteIds.contains(messageId)
                                        ? Completable.complete() : rollbackDeleteIfUnchanged(conversationId, state))
                                .doFinally(() -> {
                                    pendingDeleteIds.remove(messageId);
                                    confirmedDeleteIds.remove(messageId);
                                });
                        scheduleDetached.accept(cleanup);
                    }
                })
                .doOnSuccess(ignored -> clearDeleteState(messageId))
                .doOnError(ignored -> clearDeleteState(messageId))
                .subscribeOn(Schedulers.io());
        }));
    }

    private Completable rollbackEdit(String messageId, MessageEntity before, MessageEntity optimistic) {
        return messageDao.byId(messageId).flatMapCompletable(current -> sameMessage(current, optimistic)
                ? messageDao.update(before) : Completable.complete());
    }

    private void clearDeleteState(String messageId) {
        pendingDeleteIds.remove(messageId);
        confirmedDeleteIds.remove(messageId);
    }

    private Completable rollbackDeleteIfUnchanged(String conversationId, DeleteRollback state) {
        return messageDao.byId(state.before.getId()).flatMapCompletable(current -> {
            if (!sameMessage(current, state.optimistic)) return Completable.complete();
            Completable restore = messageDao.update(state.before)
                    .andThen(reactionDao.forMessage(state.before.getId()).flatMapCompletable(existing ->
                            existing.isEmpty() ? reactionDao.upsertAll(state.reactions) : Completable.complete()));
            if (state.pin != null) {
                restore = restore.andThen(pinDao.find(conversationId, state.before.getId()).isEmpty()
                        .flatMapCompletable(absent -> absent ? pinDao.upsert(state.pin) : Completable.complete()));
            }
            if (!state.wasLast) return restore;
            return restore.andThen(conversationDao.byId(conversationId).map(Optional::of)
                    .defaultIfEmpty(Optional.empty()).flatMapCompletable(conversation -> {
                        if (conversation.isPresent()
                                && Objects.equals(conversation.get().getLastMessageSeq(), state.before.getSeq())
                                && conversation.get().getLastMessageDeleted()) {
                            return conversationDao.updateLastMessageContent(conversationId,
                                    state.before.getSeq(), state.before.getContent() != null
                                            ? state.before.getContent() : state.before.getType());
                        }
                        return Completable.complete();
                    }));
        });
    }

    /** True when {@code row} is the inbox preview used by edit and delete. */
    private Single<Boolean> isLastMessage(MessageEntity row) {
        return conversationDao.byId(row.getConversationId()).map(conversation ->
                Objects.equals(conversation.getLastMessageSeq(), row.getSeq())).defaultIfEmpty(false);
    }

    /** Rewrites the inbox snippet after an edit, guarded by the same sequence. */
    private Completable refreshLastMessagePreview(MessageEntity row) {
        return isLastMessage(row).flatMapCompletable(last -> last
                ? conversationDao.updateLastMessageContent(row.getConversationId(), row.getSeq(),
                        row.getContent() != null ? row.getContent() : row.getType())
                : Completable.complete());
    }

    /**
     * Applies the authoritative MESSAGE_UPDATED content and timestamp. Late or
     * duplicate broadcasts are idempotent; tombstoned rows never resurrect.
     */
    public Completable onMessageUpdated(ChatEvent.MessageUpdated event) {
        MessageDto dto = event.getMessage();
        String conversationId = firstNonNull(dto.getConversationId(), event.getConversationId());
        if (conversationId == null) return Completable.complete();
        if (syncEngine != null) return syncEngine.applyServerMessage(dto, conversationId);
        if (hasSyncVersion(dto)) return Completable.complete();
        MessageEntity server = entities.toEntity(dto, conversationId);
        if (server == null) return Completable.complete();
        return messageDao.byId(server.getId()).map(Optional::of).defaultIfEmpty(Optional.empty())
                .flatMapCompletable(rowOpt -> {
                    if (rowOpt.isEmpty()) return messageDao.upsert(server);
                    MessageEntity row = rowOpt.get();
                    if (row.getGeneration() > 0 || row.getDeletedAtEpochMs() != null) return Completable.complete();
                    long editedAt = server.getEditedAtEpochMs() != null
                            ? server.getEditedAtEpochMs() : System.currentTimeMillis();
                    MessageEntity updated = copyMessage(row, server.getContent(), row.getAttachmentsJson(),
                            editedAt, row.getDeletedAtEpochMs(), row.getReplyToSnippet(),
                            server.getMentionsJson(), server.isMentionAll());
                    Completable write = sameMessage(updated, row) ? Completable.complete() : messageDao.update(updated);
                    return write.andThen(refreshLastMessagePreview(updated));
                });
    }

    /**
     * Applies MESSAGE_DELETED as a tombstone, removing reaction and pin rows.
     * Duplicate broadcasts retain the first deletion timestamp.
     */
    public Completable onMessageDeleted(ChatEvent.MessageDeleted event) {
        String messageId = event.getMessageId();
        String conversationId = event.getConversationId();
        if (messageId == null || conversationId == null) return Completable.complete();
        if (syncEngine != null) {
            boolean versioned = event.getChangeVersion() != null || event.getGeneration() != null;
            if (versioned && (event.getChangeVersion() == null || event.getGeneration() == null)) {
                return Completable.complete();
            }
            return syncEngine.applyServerDelete(messageId, conversationId,
                    versioned ? event.getChangeVersion() : 0, versioned ? event.getGeneration() : 0,
                    Optional.ofNullable(TimeAndJwt.isoToEpochMsOrNull(event.getDeletedAt()))
                            .orElse(System.currentTimeMillis()))
                    .andThen(messageDao.byId(messageId).doOnSuccess(row -> {
                        if (row.getDeletedAtEpochMs() != null && pendingDeleteIds.contains(messageId)) {
                            confirmedDeleteIds.add(messageId);
                        }
                    }).ignoreElement());
        }
        if (event.getChangeVersion() != null || event.getGeneration() != null) return Completable.complete();
        if (pendingDeleteIds.contains(messageId)) confirmedDeleteIds.add(messageId);
        long deletedAt = Optional.ofNullable(TimeAndJwt.isoToEpochMsOrNull(event.getDeletedAt()))
                .orElse(System.currentTimeMillis());
        Completable update = messageDao.byId(messageId).flatMapCompletable(row -> {
            if (!conversationId.equals(row.getConversationId())) return Completable.complete();
            Completable write = row.getDeletedAtEpochMs() == null
                    ? messageDao.update(copyMessage(row, "", null, row.getEditedAtEpochMs(), deletedAt,
                            row.getReplyToSnippet()))
                    : Completable.complete();
            return write.andThen(isLastMessage(row).flatMapCompletable(last -> last
                    ? conversationDao.markLastMessageDeleted(conversationId) : Completable.complete()));
        });
        Completable legacyDelete = update.andThen(reactionDao.deleteForMessage(messageId))
                .andThen(pinDao.delete(conversationId, messageId))
                .andThen(messageDao.clearReplySnippets(messageId));
        return messageDao.byId(messageId).map(row -> row.getGeneration() > 0).defaultIfEmpty(false)
                .flatMapCompletable(versioned -> versioned ? Completable.complete() : legacyDelete);
    }

    private static boolean sameMessage(MessageEntity left, MessageEntity right) {
        return Objects.equals(left.getId(), right.getId())
                && Objects.equals(left.getConversationId(), right.getConversationId())
                && left.getSeq() == right.getSeq() && Objects.equals(left.getSenderId(), right.getSenderId())
                && Objects.equals(left.getSenderDisplayName(), right.getSenderDisplayName())
                && Objects.equals(left.getType(), right.getType()) && Objects.equals(left.getContent(), right.getContent())
                && Objects.equals(left.getClientMessageId(), right.getClientMessageId())
                && Objects.equals(left.getReplyToId(), right.getReplyToId())
                && Objects.equals(left.getReplyToSenderName(), right.getReplyToSenderName())
                && Objects.equals(left.getReplyToSnippet(), right.getReplyToSnippet())
                && left.getCreatedAt() == right.getCreatedAt()
                && Objects.equals(left.getAttachmentsJson(), right.getAttachmentsJson())
                && Objects.equals(left.getEditedAtEpochMs(), right.getEditedAtEpochMs())
                && Objects.equals(left.getDeletedAtEpochMs(), right.getDeletedAtEpochMs())
                && Objects.equals(left.getMentionsJson(), right.getMentionsJson())
                && left.isMentionAll() == right.isMentionAll()
                && left.getChangeVersion() == right.getChangeVersion()
                && left.getGeneration() == right.getGeneration();
    }

    private static final class DeleteRollback {
        public final MessageEntity before;
        public final MessageEntity optimistic;
        public final List<MessageReactionEntity> reactions;
        @Nullable public final PinnedMessageEntity pin;
        public final boolean wasLast;
        public DeleteRollback(MessageEntity before, MessageEntity optimistic, List<MessageReactionEntity> reactions,
                @Nullable PinnedMessageEntity pin, boolean wasLast) {
            this.before = before; this.optimistic = optimistic; this.reactions = reactions;
            this.pin = pin; this.wasLast = wasLast;
        }
    }
}
