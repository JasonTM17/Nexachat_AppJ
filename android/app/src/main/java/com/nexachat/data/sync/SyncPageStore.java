package com.nexachat.data.sync;

import com.nexachat.core.database.*;
import com.nexachat.core.database.dao.*;
import com.nexachat.core.database.entity.*;
import com.nexachat.core.database.support.*;
import com.nexachat.core.network.client.TokenRefresher;
import com.nexachat.core.network.dto.*;
import com.nexachat.core.storage.TokenStore;
import com.nexachat.core.storage.Tokens;
import com.squareup.moshi.Moshi;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.CancellationException;
import com.nexachat.data.support.MessageStateApplier;
import com.nexachat.data.support.TimeAndJwt;
/** Atomic v2 page persistence; never derives a committed revision from seq or wall time. */
public final class SyncPageStore {
    private final AppDatabase db;
    private final TokenRefresher refresher;
    private final TokenStore tokens;
    private final Moshi moshi;
    private final MessageStateApplier messages;
    public Runnable beforeCommit = () -> {};
    public Runnable afterCommit = () -> {};
    /**
     * Drain instrumentation seam (issue #266 phase 0): the engine overwrites
     * this with its shared probe; standalone stores keep the dormant default.
     */
    public volatile SyncDrainProbe drainProbe = new SyncDrainProbe();
    private volatile long legacyEpoch = Long.MIN_VALUE;

    public SyncPageStore(AppDatabase db, TokenRefresher refresher, TokenStore tokens, Moshi moshi) {
        this(db, refresher, tokens, moshi, null);
    }

    public SyncPageStore(AppDatabase db, TokenRefresher refresher, TokenStore tokens, Moshi moshi,
            @androidx.annotation.Nullable com.nexachat.core.crypto.E2eeSession e2eeSession) {
        this.db = db;
        this.refresher = refresher;
        this.tokens = tokens;
        this.moshi = moshi;
        messages = new MessageStateApplier(db, moshi, e2eeSession);
    }

    public SyncCursorEntity read(String owner, String conversation) {
        SyncCursorEntity cursor = db.syncCursorDao().find(owner, conversation);
        return cursor != null ? cursor : new SyncCursorEntity(owner, conversation, 0, 0,
                null, null, null, true);
    }

    public void legacyFallback(String owner, long epoch, List<ConversationWatermark> watermarks) {
        fenced(owner, epoch, () -> {
            db.runInTransaction(() -> {
            for (ConversationWatermark watermark : watermarks) {
                db.syncCursorDao().delete(owner, watermark.getConversationId());
                db.messageDao().clearSyncVersionsForConversation(watermark.getConversationId());
            }
            });
            legacyEpoch = epoch;
        });
    }

    /** Validate the complete envelope before any v2 writes; partial negotiation falls back as a unit. */
    public static void validate(SyncResponse response, Map<String, SyncCursorEntity> requested) throws LegacyRequired {
        if (response.getDeltasField() == null || !Integer.valueOf(2).equals(response.getSyncVersion())
                || TimeAndJwt.isoToEpochMsOrNull(response.getServerTime()) == null) throw new LegacyRequired();
        Set<String> seen = new HashSet<>();
        for (SyncResponse.ConversationDeltaDto delta : response.getDeltas()) {
            SyncCursorEntity current = requested.get(delta.getConversationId());
            if (current == null || !seen.add(delta.getConversationId()) || delta.getChanges() == null
                    || delta.getChangeCursor() == null || delta.getChangeUpperBound() == null
                    || delta.getGeneration() == null || delta.getGeneration() <= 0
                    || delta.getHasMoreField() == null || delta.getChangeHasMore() == null || delta.getReset() == null
                    || delta.getChangeCursor() < 0 || delta.getChangeUpperBound() < delta.getChangeCursor()
                    || delta.getChanges().size() > SyncV2Consumer.CHANGE_PAGE_LIMIT
                    || (delta.getReactionCursor() != null && delta.getReactionCursor() < 0)) throw new LegacyRequired();
            if (delta.getGeneration() < current.generation
                    || (!delta.getReset() && delta.getChangeCursor() < current.changeCursor)) {
                throw new CancellationException("Discarded stale sync generation or cursor");
            }
            if (Boolean.TRUE.equals(delta.getReset())) {
                if (delta.getChangeCursor() != 0 || !delta.getChanges().isEmpty()
                        || !delta.getNewMessages().isEmpty() || !delta.getEditedMessages().isEmpty()
                        || !delta.getDeletedMessageIds().isEmpty() || !delta.getReactionUpdates().isEmpty()
                        || delta.isHasMore() || delta.getChangeHasMore()) throw new LegacyRequired();
                if (delta.getGeneration() < current.generation) throw new LegacyRequired();
                if (delta.getGeneration() == current.generation && current.changeCursor == 0) {
                    throw new IllegalStateException("v2 reset made no progress");
                }
                continue;
            }
            if ((current.generation > 0 && delta.getGeneration() != current.generation)
                    || delta.getChangeCursor() < current.changeCursor
                    || (delta.getChangeHasMore() && !delta.isHasMore())
                    || (!delta.getChangeHasMore() && !delta.getChangeCursor().equals(delta.getChangeUpperBound()))) {
                throw new LegacyRequired();
            }
            long previous = current.changeCursor;
            Set<String> ids = new HashSet<>();
            for (MessageDto row : delta.getChanges()) {
                if (row == null || row.getId() == null || row.getId().isBlank() || !ids.add(row.getId())
                        || row.getSeq() == null || row.getSeq() <= 0 || row.getChangeVersion() == null
                        || row.getChangeVersion() <= previous || row.getChangeVersion() > delta.getChangeCursor()
                        || (row.getConversationId() != null && !row.getConversationId().equals(delta.getConversationId()))
                        || (row.getGeneration() != null && !row.getGeneration().equals(delta.getGeneration()))) {
                    throw new LegacyRequired();
                }
                previous = row.getChangeVersion();
            }
            if (delta.getChangeHasMore() && (delta.getChanges().isEmpty()
                    || delta.getChangeCursor() != previous)) {
                throw new IllegalStateException("Truncated change page did not stop at its last row");
            }
            if (current.reactionCursor != null && delta.getReactionCursor() != null
                    && delta.getReactionCursor() < current.reactionCursor) {
                throw new IllegalStateException("Reaction cursor regressed");
            }
        }
    }

    public List<String> apply(String owner, long epoch, Map<String, SyncCursorEntity> requested,
            SyncResponse response) {
        List<String> pending = new ArrayList<>();
        // Drain split timer (issue #266 phase 0): read once per page so the
        // guarded spans cost nothing while the probe is dormant.
        boolean timed = drainProbe.recording();
        fenced(owner, epoch, () -> db.runInTransaction(() -> {
            // Reject pages whose cache/cursor scope changed while HTTP was in flight.
            // Only synchronous statements run inside the held writer transaction
            // (issue #184): a queued Rx read or write parks this thread behind
            // the executor while the fresh-install drain saturates it. The
            // drainProbe hooks below keep that contract: plain memory writes
            // only, never logging or a Room/Rx statement.
            long guardStart = timed ? System.nanoTime() : 0L;
            boolean guardMismatch = false;
            try {
                Iterator<SyncCursorEntity> guarded = requested.values().iterator();
                while (guarded.hasNext()) {
                    SyncCursorEntity expected = guarded.next();
                    if (db.conversationDao().byIdSync(expected.conversationId) == null) {
                        // The conversation was removed locally while this page's
                        // HTTP fetch was in flight (inbox reconcile prune whose
                        // drain-window re-check ran before the drain opened, a
                        // STOMP self-removal frame, or a leave): its row and —
                        // via the sync_*_cache_loss triggers — its sync cursor
                        // are gone, so there is nothing left to commit for it.
                        // Coalesce it out of this page instead of aborting the
                        // whole drain with a restart (issue #266 residual).
                        guarded.remove();
                        continue;
                    }
                    if (!same(expected, read(owner, expected.conversationId))) {
                        guardMismatch = true;
                        throw new CancellationException("Sync cache changed before page commit");
                    }
                }
            } finally {
                if (timed) drainProbe.pageGuard(System.nanoTime() - guardStart, guardMismatch);
            }
            long deltaStart = timed ? System.nanoTime() : 0L;
            try {
                for (SyncResponse.ConversationDeltaDto delta : response.getDeltas()) {
                    String conversation = delta.getConversationId();
                    SyncCursorEntity current = requested.get(conversation);
                    if (current == null) continue; // coalesced out by the guard: removed mid-page
                    if (delta.getReset()) {
                        // Reset never deletes queued sends or another account's outbox.
                        // Synchronous *InTransaction deletes only: no blockingAwait
                        // inside a held writer transaction (issue #184).
                        db.messageDao().deleteForConversationInTransaction(conversation);
                        db.messageTranslationDao().deleteForConversationInTransaction(conversation);
                        db.reactionDao().deleteForConversationInTransaction(conversation);
                        db.pinDao().deleteForConversationInTransaction(conversation);
                        db.syncCursorDao().delete(owner, conversation);
                        put(new SyncCursorEntity(owner, conversation, delta.getGeneration(), 0,
                                null, null, null, true));
                        pending.add(conversation);
                        continue;
                    }
                    if (delta.isReactionsFullRefresh() && !current.rebuildingReactions) {
                        db.reactionDao().deleteForConversationInTransaction(conversation);
                        put(new SyncCursorEntity(owner, conversation, delta.getGeneration(), 0,
                                null, null, response.getServerTime(), true));
                        pending.add(conversation);
                        continue;
                    }
                    if (current.rebuildingReactions && current.changeCursor == 0) {
                        db.reactionDao().deleteForConversationInTransaction(conversation);
                    }
                    // The inbox snapshot already carries the server unread count
                    // through this sequence. A fresh-install v2 replay (cursor 0)
                    // re-applies that same history; counting those rows again
                    // doubles every badge until a later inbox refresh. Only rows
                    // beyond the snapshot add unread messages.
                    ConversationEntity beforeDelta = db.conversationDao().byIdSync(conversation);
                    long unreadThroughSeq = beforeDelta == null
                            ? 0L : beforeDelta.getLastMessageSeq();
                    for (MessageDto row : delta.getChanges()) {
                        boolean isNew = row.getId() != null
                                && db.messageDao().byIdInTransaction(row.getId()) == null;
                        boolean accepted = messages.apply(
                                row, conversation, delta.getGeneration(), owner, current.rebuildingReactions);
                        MessageEntity committed = row.getId() == null
                                ? null : db.messageDao().byIdInTransaction(row.getId());
                        if (accepted && isNew && committed != null && committed.getDeletedAtEpochMs() == null
                                && !owner.equals(committed.getSenderId())
                                && committed.getSeq() > unreadThroughSeq) {
                            db.conversationDao().incrementUnreadInTransaction(conversation, 1);
                        }
                        if (committed != null && row.getClientMessageId() != null
                                && owner.equals(committed.getSenderId())
                                && conversation.equals(committed.getConversationId())
                                && owner.equals(row.getResolvedSenderId())
                                && (committed.getClientMessageId() == null
                                || row.getClientMessageId().equals(committed.getClientMessageId()))) {
                            db.outboxDao().deleteInTransaction(row.getClientMessageId(), owner);
                        }
                    }
                    if (!delta.isReactionsFullRefresh()) {
                        for (ReactionUpdateDto update : delta.getReactionUpdates()) {
                            if (update.getMessageId() == null) continue;
                            MessageEntity row = db.messageDao().byIdInTransaction(update.getMessageId());
                            // Reaction and message pages have independent orderings. Preserve
                            // unknown-message aggregates before acknowledging the reaction cursor.
                            if (row == null || (conversation.equals(row.getConversationId())
                                    && row.getDeletedAtEpochMs() == null)) {
                                db.reactionDao().replaceForMessageInTransaction(update.getMessageId(),
                                        MessageStateApplier.reactions(update.getReactions(), update.getMessageId(),
                                                conversation, owner));
                            }
                        }
                    }
                    preferences(delta);
                    String baseline = current.reactionBaseline != null
                            ? current.reactionBaseline : response.getServerTime();
                    boolean rebuilding = current.rebuildingReactions;
                    String since = current.reactionSince;
                    Long reactionCursor = delta.getReactionCursor();
                    boolean more = delta.isHasMore() || delta.getChangeHasMore();
                    boolean replayBaseline = rebuilding && !delta.getChangeHasMore() && !more;
                    if (replayBaseline || !more) {
                        since = baseline;
                        baseline = null;
                        reactionCursor = null;
                        rebuilding = false;
                    }
                    if (more && delta.getChangeCursor() == current.changeCursor
                            && Objects.equals(reactionCursor, current.reactionCursor)
                            && !replayBaseline) throw new IllegalStateException("v2 sync page made no progress");
                    put(new SyncCursorEntity(owner, conversation, delta.getGeneration(), delta.getChangeCursor(),
                            since, reactionCursor, baseline, rebuilding));
                    if (more || replayBaseline) pending.add(conversation);
                }
                // Absence from a page is NOT an authoritative removal signal
                // (issue #288, verify-285-final wipe). The server omits a
                // requested conversation whenever its member row is not
                // visible at query time, and a still-valid conversation can be
                // missing from one page while later data proves it alive:
                // wiping local history on a single page's absence destroys
                // conversations the user never left (all 62 fixture sends were
                // server-side and the inbox row re-formed from a later read).
                // Authoritative removal keeps its dedicated paths: self-leave,
                // the STOMP self-removal frame, and the inbox reconcile prune.
                beforeCommit.run();
            } finally {
                if (timed) drainProbe.pageDelta(System.nanoTime() - deltaStart);
            }
        }));
        if (legacyEpoch == epoch) legacyEpoch = Long.MIN_VALUE;
        afterCommit.run();
        return pending;
    }

    public void lifecycle(String owner, long epoch, MessageDto dto, String conversation, boolean countUnread,
            boolean historyReactions) {
        boolean versioned = dto.getGeneration() != null || dto.getChangeVersion() != null;
        if (dto.getId() == null || (dto.getConversationId() != null && !conversation.equals(dto.getConversationId()))) return;
        if (versioned && (dto.getGeneration() == null || dto.getGeneration() <= 0
                || dto.getChangeVersion() == null || dto.getChangeVersion() <= 0)) return;
        long generation = versioned ? dto.getGeneration() : 0;
        fenced(owner, epoch, () -> db.runInTransaction(() -> {
            SyncCursorEntity cursor = db.syncCursorDao().find(owner, conversation);
            if (versioned && legacyEpoch == epoch) return;
            if (cursor != null && cursor.generation != generation) return;
            // Only synchronous statements inside the held writer transaction
            // (issue #184): parking on a queued Rx statement wedges every live
            // write while the fresh-install sync drain holds the executor/writer.
            if (db.conversationDao().byIdSync(conversation) == null) return;
            boolean isNew = db.messageDao().byIdInTransaction(dto.getId()) == null;
            boolean accepted = messages.apply(dto, conversation, generation, owner, historyReactions);
            if (accepted && isNew && countUnread && !owner.equals(dto.getResolvedSenderId())
                    && dto.getDeletedAt() == null) {
                db.conversationDao().incrementUnreadInTransaction(conversation, 1);
            }
            // A retry acknowledgement proves delivery even when its content was already cached
            // by sync/history or superseded by a later edit. Never tie queue progress to repainting.
            if (owner.equals(dto.getResolvedSenderId()) && dto.getClientMessageId() != null) {
                MessageEntity committed = db.messageDao().byIdInTransaction(dto.getId());
                if (committed != null && owner.equals(committed.getSenderId())
                        && conversation.equals(committed.getConversationId())
                        && (committed.getClientMessageId() == null
                        || dto.getClientMessageId().equals(committed.getClientMessageId()))) {
                    db.outboxDao().deleteInTransaction(dto.getClientMessageId(), owner);
                }
            }
        }));
    }

    public void deleteLifecycle(String owner, long epoch, String id, String conversation,
            long version, long generation, Long deletedAt) {
        if (version < 0 || generation < 0 || (version == 0) != (generation == 0)) return;
        fenced(owner, epoch, () -> db.runInTransaction(() -> {
            SyncCursorEntity cursor = db.syncCursorDao().find(owner, conversation);
            if (generation > 0 && legacyEpoch == epoch) return;
            if (cursor != null && cursor.generation != generation) return;
            if (db.conversationDao().byIdSync(conversation) == null) return;
            messages.delete(id, conversation, version, generation, deletedAt);
        }));
    }

    private void fenced(String owner, long epoch, Runnable write) {
        boolean applied = refresher.runIfSessionCurrent(epoch, () -> {
            Tokens current = tokens.readTokens().blockingGet();
            if (current == null || !owner.equals(TimeAndJwt.userIdFromJwt(current.getAccessToken(), moshi))) {
                throw new CancellationException("Sync account changed before Room write");
            }
            write.run();
        });
        if (!applied) throw new CancellationException("Sync epoch changed before Room write");
    }

    private void put(SyncCursorEntity cursor) { db.syncCursorDao().put(cursor); }

    private void preferences(SyncResponse.ConversationDeltaDto delta) {
        String conversation = delta.getConversationId();
        // Synchronous *InTransaction statements only (issue #184): this runs
        // inside the held writer page-commit transaction.
        if (delta.getMuted() != null) db.conversationDao().updateMuteInTransaction(conversation,
                delta.getMuted(),
                delta.getMuted() ? TimeAndJwt.isoToEpochMsOrNull(delta.getMutedUntil()) : null);
        if (delta.getArchived() != null) db.conversationDao()
                .updateArchivedInTransaction(conversation, delta.getArchived());
        if (delta.getPinned() != null) db.conversationDao().updatePinInTransaction(conversation,
                delta.getPinned(),
                TimeAndJwt.isoToEpochMsOrNull(delta.getPinnedAt()));
    }

    private static boolean same(SyncCursorEntity a, SyncCursorEntity b) {
        return a.generation == b.generation && a.changeCursor == b.changeCursor
                && Objects.equals(a.reactionSince, b.reactionSince)
                && Objects.equals(a.reactionCursor, b.reactionCursor)
                && Objects.equals(a.reactionBaseline, b.reactionBaseline)
                && a.rebuildingReactions == b.rebuildingReactions;
    }

    public static final class LegacyRequired extends IOException {
        public LegacyRequired() { super("Complete sync v2 contract unavailable; legacy sync required"); }
    }
}
