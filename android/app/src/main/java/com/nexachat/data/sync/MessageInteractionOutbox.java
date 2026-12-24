package com.nexachat.data.sync;

import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.entity.MessageReactionEntity;
import com.nexachat.core.database.dao.OfflineOutboxDao;
import com.nexachat.core.database.entity.OfflineOutboxEntity;
import com.nexachat.core.database.support.OutboxState;
import com.nexachat.core.database.entity.PinnedMessageEntity;
import com.nexachat.core.network.client.ApiResult;
import com.squareup.moshi.Moshi;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import com.nexachat.data.support.OfflineActionApi;
import com.nexachat.data.support.SessionOperationTracker;
/** Atomically queues optimistic reactions and pins, rebasing later intents after a rejection. */
public final class MessageInteractionOutbox {
    private final AppDatabase appDatabase;
    private final OfflineOutboxDao offlineOutboxDao;
    private final OfflineActionApi offlineActionApi;
    @Nullable private final OfflineOutboxScheduler offlineOutboxScheduler;
    private final Moshi moshi;
    private final SessionOperationTracker operationTracker;
    private final Consumer<ApiError> reportError;

    public MessageInteractionOutbox(AppDatabase appDatabase, OfflineOutboxDao offlineOutboxDao,
            OfflineActionApi offlineActionApi,
            @Nullable OfflineOutboxScheduler offlineOutboxScheduler, Moshi moshi,
            SessionOperationTracker operationTracker, Consumer<ApiError> reportError) {
        this.appDatabase = appDatabase;
        this.offlineOutboxDao = offlineOutboxDao;
        this.offlineActionApi = offlineActionApi;
        this.offlineOutboxScheduler = offlineOutboxScheduler;
        this.moshi = moshi;
        this.operationTracker = operationTracker;
        this.reportError = reportError;
    }

    public Completable toggleReaction(String messageId, String conversationId, String emoji) {
        return operationTracker.track(Completable.fromAction(() -> {
            requireOfflineOutbox();
            AtomicReference<Boolean> schedule = new AtomicReference<>(false);
            appDatabase.runInTransaction(() -> {
                List<MessageReactionEntity> before = offlineOutboxDao.getReactionsBlocking(messageId);
                MessageReactionEntity existing = reactionForEmoji(before, emoji);
                boolean wasReacted = existing != null && existing.getReactedByMe();
                int previousCount = existing == null ? 0 : existing.getCount();
                boolean desired = !wasReacted;
                List<MessageReactionEntity> optimistic = toggledCopy(
                        before, messageId, conversationId, emoji);
                QueuedInteraction previous = latestInteractionBlocking(
                        messageId, conversationId, emoji, true);
                long createdAt = nextOfflineActionCreatedAtBlocking();

                if (previous != null && isUnleased(previous.row)
                        && previous.action.desiredState() != desired) {
                    offlineOutboxDao.deleteByIdBlocking(previous.row.getId());
                    replaceReactionsBlocking(messageId, optimistic);
                    return;
                }

                boolean stateBefore = previous == null ? wasReacted : previous.action.desiredState();
                int countBefore = previous == null ? previousCount : reactionCountAfter(previous.action);
                String actionType = desired
                        ? OfflineOutboxAction.REACTION_ADD : OfflineOutboxAction.REACTION_REMOVE;
                OfflineOutboxAction action = newOfflineAction(actionType, messageId,
                        conversationId, emoji, createdAt, stateBefore, countBefore, 0L);
                replaceReactionsBlocking(messageId, optimistic);
                insertOfflineActionBlocking(action);
                schedule.set(true);
            });
            if (schedule.get() && offlineOutboxScheduler != null) offlineOutboxScheduler.schedule();
        }).subscribeOn(Schedulers.io()));
    }

    public Single<ApiResult<?>> dispatchOfflineAction(OfflineOutboxEntity item) {
        try {
            OfflineOutboxAction action = OfflineOutboxAction.fromJson(item.getPayloadJson(), moshi);
            if (!item.getActionType().equals(action.getActionType())
                    || !item.getIdempotencyKey().equals(action.getIdempotencyKey())
                    || item.getCreatedAtEpochMs() != action.getCreatedAt()) {
                return Single.error(new IOException("offline outbox payload does not match row"));
            }
            return operationTracker.track(offlineActionApi.dispatch(action));
        } catch (IOException | RuntimeException invalidPayload) {
            return Single.error(new IOException("invalid offline outbox payload", invalidPayload));
        }
    }

    public String payloadWithAttemptCount(OfflineOutboxEntity item, int attempts) throws IOException {
        OfflineOutboxAction action = OfflineOutboxAction.fromJson(item.getPayloadJson(), moshi);
        return action.withAttemptCount(attempts).toJson(moshi);
    }

    public Completable failOfflineAction(OfflineOutboxEntity item, ApiError error) {
        return operationTracker.track(Completable.fromAction(() -> {
            requireOfflineOutbox();
            AtomicReference<Boolean> changed = new AtomicReference<>(false);
            appDatabase.runInTransaction(() -> {
                OfflineOutboxEntity current = offlineOutboxDao.findByIdBlocking(item.getId());
                if (current == null || !com.nexachat.core.database.support.OutboxState.IN_PROGRESS
                        .equals(current.getState())) return;
                OfflineOutboxAction action = null;
                try {
                    action = OfflineOutboxAction.fromJson(current.getPayloadJson(), moshi);
                } catch (IOException ignored) {
                    // A corrupt action cannot safely mutate a reaction or pin row.
                }
                if (offlineOutboxDao.markFailedBlocking(current.getId(), System.currentTimeMillis()) == 0) {
                    return;
                }
                if (action != null) rebaseAfterFailureBlocking(action);
                changed.set(true);
            });
            if (changed.get()) reportError.accept(error);
        }).subscribeOn(Schedulers.io()));
    }

    public Completable pinMessage(String conversationId, String messageId) {
        return operationTracker.track(setPinState(conversationId, messageId, true));
    }

    public Completable unpinMessage(String conversationId, String messageId) {
        return operationTracker.track(setPinState(conversationId, messageId, false));
    }

    private void rebaseAfterFailureBlocking(OfflineOutboxAction failed) {
        boolean state = failed.getStateBefore();
        int count = failed.getReactionCountBefore();
        long pinnedAt = failed.getPinnedAtBefore();
        for (OfflineOutboxEntity queued : offlineOutboxDao.getActiveInteractionsBlocking()) {
            if (!isActive(queued) || queued.getCreatedAtEpochMs() <= failed.getCreatedAt()) continue;
            OfflineOutboxAction action;
            try {
                action = OfflineOutboxAction.fromJson(queued.getPayloadJson(), moshi);
            } catch (IOException ignored) {
                continue;
            }
            if (!sameTarget(action, failed)) continue;
            OfflineOutboxAction rebased = action.withBeforeState(state, count, pinnedAt);
            if (action.desiredState() == state) {
                offlineOutboxDao.deleteByIdBlocking(queued.getId());
                continue;
            }
            try {
                offlineOutboxDao.updatePayloadBlocking(queued.getId(), rebased.toJson(moshi));
            } catch (IOException ignored) {
                continue;
            }
            if (action.isReaction()) {
                count = Math.max(0, count + (action.desiredState() ? 1 : -1));
            }
            state = action.desiredState();
            pinnedAt = OfflineOutboxAction.PIN.equals(action.getActionType())
                    ? action.getCreatedAt() : 0L;
        }
        if (failed.isReaction()) {
            List<MessageReactionEntity> current = offlineOutboxDao.getReactionsBlocking(failed.getMessageId());
            List<MessageReactionEntity> restored = new ArrayList<>();
            for (MessageReactionEntity row : current) {
                if (!failed.getEmoji().equals(row.getEmoji())) restored.add(row);
            }
            if (count > 0) restored.add(new MessageReactionEntity(failed.getMessageId(),
                    failed.getConversationId(), failed.getEmoji(), count, state));
            replaceReactionsBlocking(failed.getMessageId(), restored);
        } else if (state) {
            offlineOutboxDao.insertPinBlocking(new PinnedMessageEntity(failed.getConversationId(),
                    failed.getMessageId(), pinnedAt > 0L ? pinnedAt : failed.getCreatedAt()));
        } else {
            offlineOutboxDao.deletePinBlocking(failed.getConversationId(), failed.getMessageId());
        }
    }

    private OfflineOutboxAction newOfflineAction(String actionType, String messageId,
            String conversationId, @Nullable String emoji, long createdAt,
            boolean stateBefore, int reactionCountBefore, long pinnedAtBefore) {
        String key = UUID.randomUUID().toString();
        return new OfflineOutboxAction(actionType, messageId, conversationId, emoji,
                key, createdAt, 0, stateBefore, reactionCountBefore, pinnedAtBefore);
    }

    private void insertOfflineActionBlocking(OfflineOutboxAction action) {
        try {
            String json = action.toJson(moshi);
            offlineOutboxDao.insertBlocking(new OfflineOutboxEntity(
                    UUID.randomUUID().toString(), action.getIdempotencyKey(), action.getActionType(),
                    json, com.nexachat.core.database.support.OutboxState.PENDING, 0,
                    action.getCreatedAt(), 0L));
        } catch (IOException failure) {
            throw new IllegalStateException("could not encode offline outbox action", failure);
        }
    }

    private long nextOfflineActionCreatedAtBlocking() {
        long lastCreatedAt = offlineOutboxDao.maxCreatedAtBlocking();
        return Math.max(System.currentTimeMillis(), lastCreatedAt + 1L);
    }

    private QueuedInteraction latestInteractionBlocking(String messageId, String conversationId,
            @Nullable String emoji, boolean reaction) {
        QueuedInteraction latest = null;
        for (OfflineOutboxEntity row : offlineOutboxDao.getActiveInteractionsBlocking()) {
            if (!isActive(row)) continue;
            try {
                OfflineOutboxAction action = OfflineOutboxAction.fromJson(row.getPayloadJson(), moshi);
                if (sameTarget(action, messageId, conversationId, emoji, reaction)
                        && (latest == null || action.getCreatedAt() > latest.action.getCreatedAt())) {
                    latest = new QueuedInteraction(row, action);
                }
            } catch (IOException ignored) {
                // Leave malformed rows for the dispatcher to mark as failed.
            }
        }
        return latest;
    }

    private void replaceReactionsBlocking(String messageId, List<MessageReactionEntity> rows) {
        offlineOutboxDao.deleteReactionsBlocking(messageId);
        if (!rows.isEmpty()) offlineOutboxDao.insertReactionsBlocking(rows);
    }

    private static MessageReactionEntity reactionForEmoji(List<MessageReactionEntity> rows, String emoji) {
        for (MessageReactionEntity row : rows) if (emoji.equals(row.getEmoji())) return row;
        return null;
    }

    private static int reactionCountAfter(OfflineOutboxAction action) {
        if (action.desiredState() == action.getStateBefore()) return action.getReactionCountBefore();
        return Math.max(0, action.getReactionCountBefore() + (action.desiredState() ? 1 : -1));
    }

    private static boolean isActive(OfflineOutboxEntity row) {
        String state = row.getState();
        return com.nexachat.core.database.support.OutboxState.PENDING.equals(state)
                || com.nexachat.core.database.support.OutboxState.SENDING.equals(state)
                || com.nexachat.core.database.support.OutboxState.IN_PROGRESS.equals(state);
    }

    private static boolean isUnleased(OfflineOutboxEntity row) {
        return com.nexachat.core.database.support.OutboxState.PENDING.equals(row.getState())
                || com.nexachat.core.database.support.OutboxState.SENDING.equals(row.getState());
    }

    private static boolean sameTarget(OfflineOutboxAction left, OfflineOutboxAction right) {
        return sameTarget(left, right.getMessageId(), right.getConversationId(),
                right.getEmoji(), right.isReaction());
    }

    private static boolean sameTarget(OfflineOutboxAction action, String messageId,
            String conversationId, @Nullable String emoji, boolean reaction) {
        return action.getMessageId().equals(messageId)
                && action.getConversationId().equals(conversationId)
                && action.isReaction() == reaction
                && (!reaction || Objects.equals(action.getEmoji(), emoji));
    }

    private void requireOfflineOutbox() {
        if (appDatabase == null || offlineOutboxDao == null || offlineActionApi == null) {
            throw new IllegalStateException("offline outbox dependencies are unavailable");
        }
    }

    private static final class QueuedInteraction {
        public final OfflineOutboxEntity row;
        public final OfflineOutboxAction action;
        public QueuedInteraction(OfflineOutboxEntity row, OfflineOutboxAction action) {
            this.row = row;
            this.action = action;
        }
    }

    /** Returns an optimistic copy of {@code before} with the current user's emoji flipped. */
    private List<MessageReactionEntity> toggledCopy(List<MessageReactionEntity> before,
            String messageId, String conversationId, String emoji) {
        MessageReactionEntity existing = null;
        for (MessageReactionEntity row : before) if (emoji.equals(row.getEmoji())) { existing = row; break; }
        List<MessageReactionEntity> result = new ArrayList<>();
        if (existing != null && existing.getReactedByMe()) {
            int remaining = existing.getCount() - 1;
            for (MessageReactionEntity row : before) {
                if (!emoji.equals(row.getEmoji())) result.add(row);
                else if (remaining > 0) result.add(new MessageReactionEntity(messageId, conversationId,
                        emoji, remaining, false));
            }
        } else {
            for (MessageReactionEntity row : before) {
                if (emoji.equals(row.getEmoji())) continue;
                result.add(row);
            }
            result.add(new MessageReactionEntity(messageId, conversationId, emoji,
                    existing == null ? 1 : existing.getCount() + 1, true));
        }
        return result;
    }

    private Completable setPinState(String conversationId, String messageId, boolean desired) {
        return Completable.fromAction(() -> {
            requireOfflineOutbox();
            AtomicReference<Boolean> schedule = new AtomicReference<>(false);
            appDatabase.runInTransaction(() -> {
                PinnedMessageEntity current = offlineOutboxDao.findPinBlocking(conversationId, messageId);
                boolean wasPinned = current != null;
                QueuedInteraction previous = latestInteractionBlocking(
                        messageId, conversationId, null, false);
                if (wasPinned == desired) return;
                long createdAt = nextOfflineActionCreatedAtBlocking();
                if (previous != null && isUnleased(previous.row)
                        && previous.action.desiredState() != desired) {
                    offlineOutboxDao.deleteByIdBlocking(previous.row.getId());
                    writePinStateBlocking(conversationId, messageId, desired, createdAt);
                    return;
                }
                boolean stateBefore = previous == null ? wasPinned : previous.action.desiredState();
                long pinnedAtBefore = previous == null
                        ? (current == null ? 0L : current.getPinnedAt())
                        : (previous.action.desiredState() ? previous.action.getCreatedAt() : 0L);
                String actionType = desired ? OfflineOutboxAction.PIN : OfflineOutboxAction.UNPIN;
                OfflineOutboxAction action = newOfflineAction(actionType, messageId,
                        conversationId, null, createdAt, stateBefore, 0, pinnedAtBefore);
                writePinStateBlocking(conversationId, messageId, desired, createdAt);
                insertOfflineActionBlocking(action);
                schedule.set(true);
            });
            if (schedule.get() && offlineOutboxScheduler != null) offlineOutboxScheduler.schedule();
        }).subscribeOn(Schedulers.io());
    }

    private void writePinStateBlocking(
            String conversationId, String messageId, boolean pinned, long pinnedAt) {
        if (pinned) {
            offlineOutboxDao.insertPinBlocking(new PinnedMessageEntity(
                    conversationId, messageId, pinnedAt));
        } else {
            offlineOutboxDao.deletePinBlocking(conversationId, messageId);
        }
    }
}
