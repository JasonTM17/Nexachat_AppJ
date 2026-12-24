package com.nexachat.core.database.dao;

import androidx.annotation.Nullable;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import java.util.List;
import com.nexachat.core.database.entity.ConversationEntity;
import com.nexachat.core.database.support.ConversationWatermark;
@Dao
public interface ConversationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    Completable upsert(ConversationEntity conversation);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    Completable upsertAll(List<ConversationEntity> conversations);

    /** Synchronous batch write on the writer already held by a caller transaction. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void upsertAllInTransaction(List<ConversationEntity> conversations);

    /** Inbox ordering: pinned conversations first (by pinnedAt desc), then newest activity. */
    @Query("SELECT * FROM conversations ORDER BY pinned DESC, COALESCE(pinnedAt, 0) DESC, COALESCE(lastMessageAt, 0) DESC, id ASC")
    Flowable<List<ConversationEntity>> inboxFlow();

    /** Count unread messages, the same unit as the inbox filter, without fetching message previews. */
    @Query("SELECT COALESCE(SUM(unreadCount), 0) FROM conversations WHERE archived = 0 AND unreadCount > 0")
    Flowable<Integer> observeUnreadMessages();

    @Query("UPDATE conversations SET pinned = :pinned, pinnedAt = :pinnedAt WHERE id = :conversationId")
    Completable updatePin(String conversationId, boolean pinned, Long pinnedAt);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query("UPDATE conversations SET pinned = :pinned, pinnedAt = :pinnedAt WHERE id = :conversationId")
    void updatePinInTransaction(String conversationId, boolean pinned, Long pinnedAt);

    @Query("SELECT id AS conversationId, COALESCE(lastMessageSeq, 0) AS maxSeq FROM conversations")
    Single<List<ConversationWatermark>> getAllWatermarks();

    /**
     * Observable single-row query represented as a list so the empty-row case
     * remains observable without emitting null, which RxJava forbids.
     */
    @Query("SELECT * FROM conversations WHERE id = :conversationId")
    Flowable<List<ConversationEntity>> observeById(String conversationId);

    @Query("SELECT * FROM conversations WHERE id = :conversationId")
    Maybe<ConversationEntity> byId(String conversationId);

    /** Synchronous membership read for short AppDatabase.runInTransaction guards. */
    @Nullable
    @Query("SELECT * FROM conversations WHERE id = :conversationId")
    ConversationEntity byIdSync(String conversationId);

    @Query("UPDATE conversations SET labelIdsCsv = :labelIdsCsv WHERE id = :conversationId")
    Completable updateLabelIds(String conversationId, String labelIdsCsv);

    /** Removes one UUID token from every cached caller-owned assignment list. */
    @Query("UPDATE conversations SET labelIdsCsv = "
            + "trim(replace(',' || labelIdsCsv || ',', ',' || :labelId || ',', ','), ',') "
            + "WHERE instr(',' || labelIdsCsv || ',', ',' || :labelId || ',') > 0")
    Completable removeLabelIdFromAll(String labelId);

    /** Reads client-only columns that a REPLACE upsert would otherwise wipe. */
    @Query("SELECT * FROM conversations WHERE id IN (:ids)")
    Single<List<ConversationEntity>> byIds(List<String> ids);

    /** Reads current client columns on the writer before a transactional REPLACE. */
    @Query("SELECT * FROM conversations WHERE id IN (:ids)")
    List<ConversationEntity> byIdsSync(List<String> ids);

    /** Monotonic peer watermark: a replay cannot rewind a visible receipt. */
    @Query(
            "UPDATE conversations SET peerReadSeq = MAX(peerReadSeq, :seq) "
                    + "WHERE id = :conversationId")
    Completable bumpPeerReadSeq(String conversationId, long seq);

    /** Monotonic peer delivered watermark: a replay cannot rewind a delivered receipt. */
    @Query(
            "UPDATE conversations SET peerDeliveredSeq = MAX(peerDeliveredSeq, :seq) "
                    + "WHERE id = :conversationId")
    Completable bumpPeerDeliveredSeq(String conversationId, long seq);

    @Query("UPDATE conversations SET unreadCount = 0 WHERE id = :conversationId")
    Completable clearUnread(String conversationId);

    /** Clears unread badge when another device for this user read up to or past the local latest seq. */
    @Query("UPDATE conversations SET unreadCount = 0 "
            + "WHERE id = :conversationId AND unreadCount > 0 AND lastMessageSeq <= :seq")
    Completable clearUnreadIfReadUpTo(String conversationId, long seq);

    /** Out-of-order events cannot rewind the denormalized inbox preview. */
    @Query(
            "UPDATE conversations SET lastMessageSeq = :seq, lastMessageContent = :content, "
                    + "lastMessageSenderName = :senderName, lastMessageAt = :at, "
                    + "lastMessageDeleted = 0, lastMessageEncrypted = :encrypted, "
                    + "lastMessageType = :type "
                    + "WHERE id = :conversationId AND :seq > lastMessageSeq")
    Completable updateLastMessage(
            String conversationId, long seq, String content, String senderName, long at,
            boolean encrypted, String type);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query(
            "UPDATE conversations SET lastMessageSeq = :seq, lastMessageContent = :content, "
                    + "lastMessageSenderName = :senderName, lastMessageAt = :at, "
                    + "lastMessageDeleted = 0, lastMessageEncrypted = :encrypted, "
                    + "lastMessageType = :type "
                    + "WHERE id = :conversationId AND :seq > lastMessageSeq")
    void updateLastMessageInTransaction(
            String conversationId, long seq, String content, String senderName, long at,
            boolean encrypted, String type);

    /** An edit refreshes the snippet only while the same message remains last. */
    @Query(
            "UPDATE conversations SET lastMessageContent = :content, lastMessageDeleted = 0 "
                    + "WHERE id = :conversationId AND lastMessageSeq = :seq")
    Completable updateLastMessageContent(String conversationId, long seq, String content);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query(
            "UPDATE conversations SET lastMessageContent = :content, lastMessageDeleted = 0 "
                    + "WHERE id = :conversationId AND lastMessageSeq = :seq")
    void updateLastMessageContentInTransaction(String conversationId, long seq, String content);

    /** Marks the deleted last message with a neutral localized snippet. */
    @Query(
            "UPDATE conversations SET lastMessageContent = NULL, lastMessageDeleted = 1 "
                    + "WHERE id = :conversationId")
    Completable markLastMessageDeleted(String conversationId);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query(
            "UPDATE conversations SET lastMessageContent = NULL, lastMessageDeleted = 1 "
                    + "WHERE id = :conversationId")
    void markLastMessageDeletedInTransaction(String conversationId);

    /** Applies the server E2EE flag pushed on conversation-updated frames. */
    @Query("UPDATE conversations SET e2eeEnabled = :enabled WHERE id = :conversationId")
    Completable updateE2eeEnabled(String conversationId, boolean enabled);

    /** Conversation disappearing timer in seconds; 0 clears it. */
    @Query("UPDATE conversations SET disappearingSeconds = :seconds WHERE id = :conversationId")
    Completable updateDisappearingSeconds(String conversationId, int seconds);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query("UPDATE conversations SET disappearingSeconds = :seconds WHERE id = :conversationId")
    void updateDisappearingSecondsInTransaction(String conversationId, int seconds);

    /** Streak badge cache for one direct row; the next inbox refresh overwrites it. */
    @Query("UPDATE conversations SET streakCount = :count, streakAtRisk = :atRisk "
            + "WHERE id = :conversationId")
    Completable updateStreak(String conversationId, int count, boolean atRisk);

    @Query("UPDATE conversations SET unreadCount = unreadCount + :delta WHERE id = :conversationId")
    Completable incrementUnread(String conversationId, int delta);

    /** Rollback of the mark-unread bump: never drives the badge below zero. */
    @Query("UPDATE conversations SET unreadCount = unreadCount - 1 "
            + "WHERE id = :conversationId AND unreadCount > 0")
    Completable decrementUnread(String conversationId);

    /** Rollback of a cleared badge: restores the old count without clobbering newer arrivals. */
    @Query("UPDATE conversations SET unreadCount = MAX(unreadCount, :previousUnread) "
            + "WHERE id = :conversationId")
    Completable restoreUnreadAtLeast(String conversationId, int previousUnread);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query("UPDATE conversations SET unreadCount = unreadCount + :delta WHERE id = :conversationId")
    void incrementUnreadInTransaction(String conversationId, int delta);

    /** Caller-scoped mute preference; {@code mutedUntil} is null for a forever mute. */
    @Query(
            "UPDATE conversations SET muted = :muted, mutedUntilEpochMs = :mutedUntilEpochMs "
                    + "WHERE id = :conversationId")
    Completable updateMute(String conversationId, boolean muted, @Nullable Long mutedUntilEpochMs);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query(
            "UPDATE conversations SET muted = :muted, mutedUntilEpochMs = :mutedUntilEpochMs "
                    + "WHERE id = :conversationId")
    void updateMuteInTransaction(String conversationId, boolean muted, @Nullable Long mutedUntilEpochMs);

    /** Caller-scoped archive preference. */
    @Query("UPDATE conversations SET archived = :archived WHERE id = :conversationId")
    Completable updateArchived(String conversationId, boolean archived);

    /** Synchronous variant for {@code AppDatabase.runInTransaction} bodies (issue #184). */
    @Query("UPDATE conversations SET archived = :archived WHERE id = :conversationId")
    void updateArchivedInTransaction(String conversationId, boolean archived);

    /** Caller-scoped per-conversation AI opt-out preference. */
    @Query("UPDATE conversations SET aiOptOut = :aiOptOut WHERE id = :conversationId")
    Completable updateAiOptOut(String conversationId, boolean aiOptOut);

    /** Caller-scoped per-conversation wallpaper preset & scrim strength (V57, R3). */
    @Query("UPDATE conversations SET wallpaperKey = :wallpaperKey, wallpaperDim = :wallpaperDim "
            + "WHERE id = :conversationId")
    Completable updateWallpaper(String conversationId, @Nullable String wallpaperKey, int wallpaperDim);

    @Query("DELETE FROM conversations")
    Completable clear();

    /** Removes one conversation after the server proves it is no longer accessible. */
    @Query("DELETE FROM conversations WHERE id = :conversationId")
    Completable deleteById(String conversationId);

    /**
     * Synchronous variant for {@code AppDatabase.runInTransaction} bodies:
     * parking the caller on a Completable inside a held writer transaction
     * starves the single SQLCipher connection (issue #184).
     */
    @Query("DELETE FROM conversations WHERE id = :conversationId")
    void deleteByIdInTransaction(String conversationId);

    /** Clears only the default inbox rows, leaving archived rows intact. */
    @Query("DELETE FROM conversations WHERE archived = 0")
    Completable clearInbox();

    /** Clears only archived rows, leaving the default inbox intact. */
    @Query("DELETE FROM conversations WHERE archived = 1")
    Completable clearArchived();

    /** Reconciles the default inbox; archived rows are not part of this walk. */
    @Query("DELETE FROM conversations WHERE archived = 0 AND id NOT IN (:ids)")
    Completable deleteInboxExcept(List<String> ids);

    /** Reconciles archived rows; default-inbox rows are not part of this walk. */
    @Query("DELETE FROM conversations WHERE archived = 1 AND id NOT IN (:ids)")
    Completable deleteArchivedExcept(List<String> ids);

    /** Reconciles to the authoritative full inbox set; empty ids use clear(). */
    @Query("DELETE FROM conversations WHERE id NOT IN (:ids)")
    Completable deleteAllExcept(List<String> ids);
}
