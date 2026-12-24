package com.nexachat.data.support;

import androidx.annotation.NonNull;
import com.nexachat.core.common.Result;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.core.network.dto.ReadRequest;
import com.nexachat.core.network.stomp.RealtimeSession;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
/** Tracks acknowledged read watermarks and reconciles the local badge after successful receipts. */
public final class MessageReadReceipts {
    private final MessageApi messageApi;
    private final MessageCalls calls;
    private final MessageDao messageDao;
    private final ConversationDao conversationDao;
    private final RealtimeSession session;
    private final SessionOperationTracker operationTracker;
    private final Supplier<Maybe<String>> currentUserId;
    /** Server-confirmed read watermark per conversation, used to deduplicate POST /read. */
    private final ConcurrentHashMap<String, Long> lastMarkedRead = new ConcurrentHashMap<>();

    public MessageReadReceipts(MessageApi messageApi, MessageCalls calls, MessageDao messageDao,
            ConversationDao conversationDao, RealtimeSession session,
            SessionOperationTracker operationTracker, Supplier<Maybe<String>> currentUserId) {
        this.messageApi = messageApi;
        this.calls = calls;
        this.messageDao = messageDao;
        this.conversationDao = conversationDao;
        this.session = session;
        this.operationTracker = operationTracker;
        this.currentUserId = currentUserId;
    }

    public void clearForSessionBoundary() {
        lastMarkedRead.clear();
    }

    public long peekLocalReadSeq(@NonNull String conversationId) {
        Long seq = lastMarkedRead.get(conversationId);
        return seq == null ? 0L : seq;
    }

    public void adoptInboxReadSeq(@NonNull String conversationId, long lastReadSeq) {
        if (lastReadSeq <= 0L) {
            return;
        }
        lastMarkedRead.merge(conversationId, lastReadSeq, Math::max);
    }

    public Completable sendRead(String conversationId, long upToSeq) {
        return operationTracker.track(readCeilingSeq(conversationId).flatMapCompletable(lastSeq -> {
            long clamped = Math.min(upToSeq, lastSeq);
            if (clamped <= 0L) return Completable.complete();
            // Non-mutating peek: only suppress an acknowledged duplicate. The
            // advance happens below, after the REST receipt succeeds.
            long previous = lastMarkedRead.getOrDefault(conversationId, 0L);
            if (clamped <= previous) return Completable.complete();
            session.sendReadAck(conversationId, clamped);
            return calls.call(messageApi.markRead(conversationId, new ReadRequest(clamped)))
                    .flatMapCompletable(result -> {
                        if (!(result instanceof Result.Success<?>)) return Completable.complete();
                        lastMarkedRead.compute(conversationId, (key, last) -> {
                            long before = last == null ? 0L : last;
                            return clamped > before ? clamped : before;
                        });
                        return applyLocalUnread(conversationId, clamped);
                    })
                    .subscribeOn(Schedulers.io());
        }));
    }

    /**
     * Sets unread to the number of someone else's live rows above {@code acknowledgedSeq}.
     * When the inbox preview is already past both that watermark and the stored
     * rows, the current badge stays until those rows arrive.
     */
    private Completable applyLocalUnread(String conversationId, long acknowledgedSeq) {
        return currentUserId.get().defaultIfEmpty("").flatMapCompletable(ownerId ->
                messageDao.messagesForConversation(conversationId).firstOrError().flatMapCompletable(rows ->
                        conversationDao.byId(conversationId).map(Optional::of).defaultIfEmpty(Optional.empty())
                                .flatMapCompletable(optional -> {
                                    int unread = 0;
                                    long maxStoredSeq = 0L;
                                    for (MessageEntity row : rows) {
                                        if (row.getSeq() > maxStoredSeq) maxStoredSeq = row.getSeq();
                                        if (row.getSeq() <= acknowledgedSeq || row.getDeletedAtEpochMs() != null) {
                                            continue;
                                        }
                                        if (!ownerId.isEmpty() && ownerId.equals(row.getSenderId())) continue;
                                        unread++;
                                    }
                                    ConversationEntity conversation = optional.orElse(null);
                                    if (unread == 0 && conversation != null
                                            && conversation.getLastMessageSeq() > acknowledgedSeq
                                            && conversation.getLastMessageSeq() > maxStoredSeq) {
                                        return Completable.complete();
                                    }
                                    int current = conversation == null ? 0 : conversation.getUnreadCount();
                                    if (unread == current) return Completable.complete();
                                    if (unread == 0) return conversationDao.clearUnread(conversationId);
                                    return conversationDao.incrementUnread(conversationId, unread - current);
                                })));
    }

    /**
     * Upper bound for a read receipt. The conversation row carries the last
     * sequence confirmed for the inbox, while the message store can be ahead
     * after a forward resync; both are bounded by the server's latest sequence,
     * so the higher of the two is still a valid watermark.
     */
    private Single<Long> readCeilingSeq(String conversationId) {
        return messageDao.maxSeq(conversationId).flatMap(localMax ->
                conversationDao.byId(conversationId)
                        .map(conversation -> Math.max(conversation.getLastMessageSeq(), localMax))
                        .defaultIfEmpty(localMax));
    }
}
