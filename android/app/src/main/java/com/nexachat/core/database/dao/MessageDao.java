package com.nexachat.core.database.dao;

import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Update;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import java.util.List;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.support.ConversationWatermark;
/**
 * Message history access. Inserts ignore duplicate ids so redelivered events
 * and overlapping history pages cannot create a second row.
 */
@Dao
public interface MessageDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    Completable upsert(MessageEntity message);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void upsertInTransaction(MessageEntity message);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    Completable upsertAll(List<MessageEntity> messages);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void upsertAllInTransaction(List<MessageEntity> messages);

    /** Full-row replace for an optimistic edit/delete and its restore path. */
    @Update
    Completable update(MessageEntity message);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Update
    void updateInTransaction(MessageEntity message);

    @Query("SELECT * FROM messages WHERE id = :messageId")
    Maybe<MessageEntity> byId(String messageId);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @androidx.annotation.Nullable
    @Query("SELECT * FROM messages WHERE id = :messageId")
    MessageEntity byIdInTransaction(String messageId);

    @Query("SELECT * FROM messages WHERE id IN (:messageIds)")
    Single<List<MessageEntity>> byIds(List<String> messageIds);

    /** Targeted observer for pinned previews, avoiding a full conversation query + remap. */
    @Query("SELECT * FROM messages WHERE id IN (:messageIds)")
    Flowable<List<MessageEntity>> observeByIds(List<String> messageIds);

    /** Clears embedded previews for replies that reference a tombstoned message. */
    @Query("UPDATE messages SET replyToSnippet = NULL WHERE replyToId = :messageId")
    Completable clearReplySnippets(String messageId);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query("UPDATE messages SET replyToSnippet = NULL WHERE replyToId = :messageId")
    void clearReplySnippetsInTransaction(String messageId);

    /** Chronological stream for one conversation; UI sorts by seq, not time. */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY seq ASC")
    Flowable<List<MessageEntity>> messagesForConversation(String conversationId);

    /** Highest stored seq, the resync cursor. */
    @Query("SELECT COALESCE(MAX(seq), 0) FROM messages WHERE conversationId = :conversationId")
    Single<Long> maxSeq(String conversationId);

    /** All conversation watermark sequences for delta sync. */
    @Query("SELECT conversationId, COALESCE(MAX(seq), 0) AS maxSeq FROM messages GROUP BY conversationId")
    Single<List<ConversationWatermark>> getAllMaxSeqs();

    /** Lowest stored seq, the page-back cursor. */
    @Query("SELECT COALESCE(MIN(seq), 0) FROM messages WHERE conversationId = :conversationId")
    Single<Long> minSeq(String conversationId);

    /** Whether one message is already stored. */
    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE id = :messageId)")
    Single<Boolean> exists(String messageId);

    @Query("DELETE FROM messages")
    Completable deleteAll();

    /** Drops cached history when the conversation is no longer accessible. */
    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    Completable deleteForConversation(String conversationId);

    /** Evicts isolated older-jump rows below the contiguous tail floor on reopen. */
    @Query("DELETE FROM messages WHERE conversationId = :conversationId AND seq < :floorSeq")
    Completable deleteBelowSeq(String conversationId, long floorSeq);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    void deleteForConversationInTransaction(String conversationId);

    /** Explicit server downgrade invalidates revision authority without deleting cached history. */
    @Query("UPDATE messages SET changeVersion = 0, generation = 0 WHERE conversationId = :conversationId")
    void clearSyncVersionsForConversation(String conversationId);

    /** Synchronous recent visible rows up to a sequence watermark for MessagingStyle notification context. */
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId AND deletedAtEpochMs IS NULL AND seq <= :upToSeq ORDER BY seq DESC LIMIT :limit")
    List<MessageEntity> recentVisibleInTransaction(String conversationId, long upToSeq, int limit);
}
