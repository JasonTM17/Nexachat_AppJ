package com.nexachat.data.support;

import static com.nexachat.data.mapper.MessageEntityMapper.copyMessage;
import static com.nexachat.data.mapper.MessageEntityMapper.hasSyncVersion;
import static com.nexachat.data.mapper.MessageEntityMapper.toReactionEntity;
import androidx.annotation.Nullable;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.entity.MessageReactionEntity;
import com.nexachat.core.database.dao.PinDao;
import com.nexachat.core.database.entity.PinnedMessageEntity;
import com.nexachat.core.database.dao.ReactionDao;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.ReactionSummaryDto;
import com.nexachat.core.network.stomp.ChatEvent;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import com.nexachat.data.mapper.MessageEntityMapper;
import com.nexachat.data.sync.SyncEngine;
/** Merges server pages, reaction summaries and pins while preserving newer local rows. */
public final class MessageHistoryStore {
    private final MessageDao messageDao;
    private final ConversationDao conversationDao;
    private final ReactionDao reactionDao;
    private final PinDao pinDao;
    @Nullable private final SyncEngine syncEngine;
    private final MessageEntityMapper entities;
    private final Supplier<Maybe<String>> currentUserId;

    public MessageHistoryStore(MessageDao messageDao, ConversationDao conversationDao,
            ReactionDao reactionDao, PinDao pinDao, @Nullable SyncEngine syncEngine,
            MessageEntityMapper entities, Supplier<Maybe<String>> currentUserId) {
        this.messageDao = messageDao;
        this.conversationDao = conversationDao;
        this.reactionDao = reactionDao;
        this.pinDao = pinDao;
        this.syncEngine = syncEngine;
        this.entities = entities;
        this.currentUserId = currentUserId;
    }

    /**
     * Shared write-through for history and reconnect resync. Message rows
     * upsert by id. Reaction summaries replace stored rows only when the DTO
     * actually contains the field; absent ({@code null}) summaries preserve
     * local reaction state.
     */
    public Completable storeHistoryItems(String conversationId, List<MessageDto> items) {
        List<MessageEntity> deletedEntities = new ArrayList<>();
        Completable writes = Flowable.fromIterable(items).concatMapCompletable(dto -> {
            if (syncEngine != null) return syncEngine.applyServerHistoryOrEvent(dto, conversationId, false, true);
            if (hasSyncVersion(dto)) return Completable.complete();
            MessageEntity entity = entities.toEntity(dto, conversationId);
            if (entity == null) return Completable.complete();
            return messageDao.byId(entity.getId()).map(Optional::of).defaultIfEmpty(Optional.empty())
                    .flatMapCompletable(existingOpt -> {
                        Completable write = Completable.complete();
                        if (existingOpt.isEmpty()) {
                            write = messageDao.upsert(entity);
                        } else {
                            MessageEntity existing = existingOpt.get();
                            if (existing.getGeneration() > 0) return Completable.complete();
                            if (existing.getDeletedAtEpochMs() == null && entity.getDeletedAtEpochMs() != null) {
                                write = messageDao.update(copyMessage(existing, "", null,
                                        existing.getEditedAtEpochMs(), entity.getDeletedAtEpochMs(),
                                        existing.getReplyToSnippet()));
                            } else if (existing.getDeletedAtEpochMs() == null
                                    && (!Objects.equals(existing.getContent(), entity.getContent())
                                    || !Objects.equals(existing.getEditedAtEpochMs(), entity.getEditedAtEpochMs()))) {
                                write = messageDao.update(copyMessage(existing, entity.getContent(),
                                        existing.getAttachmentsJson(), entity.getEditedAtEpochMs() != null
                                                ? entity.getEditedAtEpochMs() : existing.getEditedAtEpochMs(),
                                        existing.getDeletedAtEpochMs(), existing.getReplyToSnippet()));
                            }
                        }
                        if (entity.getDeletedAtEpochMs() != null) {
                            deletedEntities.add(entity);
                            write = write.andThen(conversationDao.byId(entity.getConversationId())
                                    .flatMapCompletable(row -> Objects.equals(row.getLastMessageSeq(), entity.getSeq())
                                            ? conversationDao.markLastMessageDeleted(entity.getConversationId())
                                            : Completable.complete()));
                        }
                        return write;
                    });
        });
        Completable cleanup = Flowable.fromIterable(deletedEntities).concatMapCompletable(entity ->
                reactionDao.deleteForMessage(entity.getId())
                        .andThen(pinDao.delete(entity.getConversationId(), entity.getId()))
                        .andThen(messageDao.clearReplySnippets(entity.getId())));
        return writes.andThen(cleanup).andThen(currentUserId.get().map(Optional::of)
                .defaultIfEmpty(Optional.empty()).flatMapCompletable(myIdOpt -> {
                    List<String> owners = new ArrayList<>();
                    List<MessageReactionEntity> rows = new ArrayList<>();
                    Completable collect = Flowable.fromIterable(items).concatMapMaybe(dto -> {
                        if (hasSyncVersion(dto)) return Maybe.empty();
                        if (dto.getDeletedAt() != null && !dto.getDeletedAt().isBlank()) return Maybe.empty();
                        List<ReactionSummaryDto> summaries = dto.getReactions();
                        if (summaries == null) return Maybe.empty();
                        return messageDao.byId(dto.getId()).filter(row -> row.getDeletedAtEpochMs() == null && row.getGeneration() == 0)
                                .map(row -> new HistoryReactions(dto, row));
                    }).doOnNext(entry -> {
                        owners.add(entry.dto.getId());
                        String resolvedConversationId = entry.dto.getConversationId() != null
                                ? entry.dto.getConversationId() : conversationId;
                        for (ReactionSummaryDto summary : entry.dto.getReactions()) {
                            MessageReactionEntity reaction = toReactionEntity(summary, entry.dto.getId(),
                                    resolvedConversationId, myIdOpt.orElse(null));
                            if (reaction != null) rows.add(reaction);
                        }
                    }).ignoreElements();
                    return collect.andThen(Completable.defer(() -> reactionDao.replaceForMessages(owners, rows)));
                }));
    }

    public Completable replacePins(String conversationId, PinResponseParser.PinsBody parsed) {
        Completable embedded = parsed.embedded().isEmpty() ? Completable.complete()
                : messageDao.upsertAll(mapEntities(parsed.embedded(), conversationId));
        return embedded.andThen(pinDao.replaceForConversation(conversationId, parsed.pins()));
    }

    private List<MessageEntity> mapEntities(List<MessageDto> dtos, String conversationId) {
        List<MessageEntity> rows = new ArrayList<>(dtos.size());
        for (MessageDto dto : dtos) {
            MessageEntity entity = entities.toEntity(dto, conversationId);
            if (entity != null) rows.add(entity);
        }
        return rows;
    }

    /**
     * Replaces the stored reaction summary. Events can arrive before their
     * message row because reactions are keyed by message id and joined at render.
     */
    public Completable onReactionUpdated(ChatEvent.ReactionUpdated event) {
        if (event.getMessageId() == null || event.getConversationId() == null) return Completable.complete();
        String messageId = event.getMessageId();
        String conversationId = event.getConversationId();
        return currentUserId.get().map(Optional::of).defaultIfEmpty(Optional.empty()).flatMapCompletable(myIdOpt -> {
            List<MessageReactionEntity> rows = new ArrayList<>();
            for (ReactionSummaryDto summary : event.getReactions()) {
                MessageReactionEntity row = toReactionEntity(summary, messageId, conversationId, myIdOpt.orElse(null));
                if (row != null) rows.add(row);
            }
            return reactionDao.replaceForMessage(messageId, rows);
        });
    }

    /** Upserts a pin on {@code pinned=true} and removes it on {@code false}. */
    public Completable onPinUpdated(ChatEvent.PinUpdated event) {
        if (event.getMessageId() == null || event.getConversationId() == null || event.getPinned() == null) {
            return Completable.complete();
        }
        if (event.getPinned()) {
            return pinDao.upsert(new PinnedMessageEntity(event.getConversationId(), event.getMessageId(),
                    System.currentTimeMillis()));
        }
        return pinDao.delete(event.getConversationId(), event.getMessageId());
    }

    private static final class HistoryReactions {
        public final MessageDto dto;
        public final MessageEntity row;
        public HistoryReactions(MessageDto dto, MessageEntity row) { this.dto = dto; this.row = row; }
    }
}
