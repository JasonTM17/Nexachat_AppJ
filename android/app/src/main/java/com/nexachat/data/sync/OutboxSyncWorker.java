package com.nexachat.data.sync;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.WorkerParameters;
import androidx.work.rxjava3.RxWorker;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.database.dao.OfflineOutboxDao;
import com.nexachat.core.database.entity.OfflineOutboxEntity;
import com.nexachat.core.database.support.OutboxState;
import com.nexachat.core.network.client.ApiResult;
import dagger.hilt.EntryPoint;
import dagger.hilt.InstallIn;
import dagger.hilt.android.EntryPointAccessors;
import dagger.hilt.components.SingletonComponent;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import com.nexachat.data.repository.MessageRepository;
import com.nexachat.data.support.SessionOperationTracker;
/** WorkManager worker that retries queued message sends and offline actions. */
public final class OutboxSyncWorker extends RxWorker {
    public static final String WORK_NAME = "com.nexachat.outbox.sync";
    public static final int MAX_ATTEMPTS = 5;
    public static final long BACKOFF_INITIAL_DELAY_MS = 10_000L;

    @EntryPoint
    @InstallIn(SingletonComponent.class)
    public interface OutboxSyncWorkerEntryPoint {
        MessageRepository messageRepository();
        OfflineOutboxDao offlineOutboxDao();
        SessionOperationTracker sessionOperationTracker();
    }

    private final MessageRepository messageRepository;
    private final OfflineOutboxDao offlineOutboxDao;
    private final SessionOperationTracker operationTracker;

    public OutboxSyncWorker(
            @NonNull Context appContext,
            @NonNull WorkerParameters workerParams) {
        this(appContext, workerParams, resolveRepository(appContext),
                resolveOfflineOutboxDao(appContext), resolveOperationTracker(appContext));
    }

    @VisibleForTesting
    public OutboxSyncWorker(
            @NonNull Context appContext,
            @NonNull WorkerParameters workerParams,
            MessageRepository messageRepository) {
        this(appContext, workerParams, messageRepository, null, new SessionOperationTracker());
    }

    @VisibleForTesting
    public OutboxSyncWorker(
            @NonNull Context appContext,
            @NonNull WorkerParameters workerParams,
            MessageRepository messageRepository,
            OfflineOutboxDao offlineOutboxDao) {
        this(appContext, workerParams, messageRepository, offlineOutboxDao,
                new SessionOperationTracker());
    }

    @VisibleForTesting
    public OutboxSyncWorker(
            @NonNull Context appContext,
            @NonNull WorkerParameters workerParams,
            MessageRepository messageRepository,
            OfflineOutboxDao offlineOutboxDao,
            SessionOperationTracker operationTracker) {
        super(appContext, workerParams);
        this.messageRepository = messageRepository;
        this.offlineOutboxDao = offlineOutboxDao;
        this.operationTracker = operationTracker == null
                ? new SessionOperationTracker() : operationTracker;
    }

    private static MessageRepository resolveRepository(Context context) {
        try {
            OutboxSyncWorkerEntryPoint entryPoint = EntryPointAccessors.fromApplication(
                    context.getApplicationContext(), OutboxSyncWorkerEntryPoint.class);
            return entryPoint.messageRepository();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static OfflineOutboxDao resolveOfflineOutboxDao(Context context) {
        try {
            OutboxSyncWorkerEntryPoint entryPoint = EntryPointAccessors.fromApplication(
                    context.getApplicationContext(), OutboxSyncWorkerEntryPoint.class);
            return entryPoint.offlineOutboxDao();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static SessionOperationTracker resolveOperationTracker(Context context) {
        try {
            OutboxSyncWorkerEntryPoint entryPoint = EntryPointAccessors.fromApplication(
                    context.getApplicationContext(), OutboxSyncWorkerEntryPoint.class);
            return entryPoint.sessionOperationTracker();
        } catch (RuntimeException e) {
            return null;
        }
    }

    @NonNull
    @Override
    public Single<Result> createWork() {
        if (offlineOutboxDao == null) return Single.just(Result.retry());
        Completable flushMessages = messageRepository == null
                ? Completable.complete() : messageRepository.flushOutboxForWorker();
        return operationTracker.track(flushMessages.andThen(drainOfflineOutbox())
                .toSingleDefault(Result.success()))
                .onErrorReturn(error -> error instanceof CancellationException
                        ? Result.success() : Result.retry());
    }

    public Completable drainOfflineOutbox() {
        if (offlineOutboxDao == null) return Completable.error(
                new IllegalStateException("offline outbox database is unavailable"));
        if (messageRepository == null) return Completable.error(
                new IllegalStateException("offline outbox dispatcher is unavailable"));
        long now = System.currentTimeMillis();
        long staleThreshold = now - 60_000L;
        Completable prune = offlineOutboxDao.deleteTerminalBefore(now - 86_400_000L);
        Completable pruneSafe = prune != null ? prune.onErrorComplete() : Completable.complete();
        return operationTracker.track(pruneSafe.andThen(drainClaimableItems(staleThreshold)));
    }

    private Completable drainClaimableItems(long staleThreshold) {
        return drainClaimableItems(staleThreshold, new HashSet<>());
    }

    /**
     * Drains the queue in FIFO order, one claim-and-dispatch per item. A
     * retryable failure only releases that one item's lease; the pass keeps
     * going so a head item cannot cut the queue's tail (audit C1-02). The
     * released item is excluded from the rest of this worker run via
     * {@code deferredRetryIds}, and the drain then ends with a retry signal so
     * WorkManager schedules the backoff re-run that will attempt it again.
     * Genuine drain-level failures (DB/DAO) still error the stream unchanged.
     */
    private Completable drainClaimableItems(long staleThreshold, Set<String> deferredRetryIds) {
        return offlineOutboxDao.getClaimableItems(staleThreshold)
                .flatMapCompletable(items -> {
                    List<OfflineOutboxEntity> claimable = new ArrayList<>(items.size());
                    for (OfflineOutboxEntity item : items) {
                        if (!deferredRetryIds.contains(item.getId())) claimable.add(item);
                    }
                    if (claimable.isEmpty()) {
                        // Nothing left to claim in this run; deferred retries
                        // hand the rest to WorkManager's backoff.
                        return deferredRetryIds.isEmpty()
                                ? Completable.complete()
                                : Completable.error(new RetryDrainException());
                    }
                    return Flowable.fromIterable(claimable)
                            .concatMapSingle(item -> processOfflineItem(item, staleThreshold)
                                    .onErrorResumeNext(error -> {
                                        if (!(error instanceof RetryDrainException)) {
                                            return Single.error(error);
                                        }
                                        // Per-item containment: the lease was already
                                        // released; this item retries on the next
                                        // worker run instead of aborting the drain.
                                        deferredRetryIds.add(item.getId());
                                        return Single.just(false);
                                    }))
                            .any(Boolean.TRUE::equals)
                            .flatMapCompletable(claimedAny -> claimedAny
                                    ? drainClaimableItems(staleThreshold, deferredRetryIds)
                                    : deferredRetryIds.isEmpty()
                                            ? Completable.complete()
                                            : Completable.error(new RetryDrainException()));
                });
    }

    private Single<Boolean> processOfflineItem(OfflineOutboxEntity item, long staleThreshold) {
        long now = System.currentTimeMillis();
        return offlineOutboxDao.claimLease(item.getId(), now, staleThreshold)
                .flatMap(claimed -> {
                    if (claimed == 0) return Single.just(false);
                    return offlineOutboxDao.findById(item.getId())
                            .switchIfEmpty(Single.error(new IOException("claimed outbox row disappeared")))
                            .flatMap(current -> messageRepository.dispatchOfflineAction(current)
                                    .onErrorReturn(error -> new ApiResult.NetworkError<>(
                                            new IOException("offline outbox dispatch failed", error)))
                                    .flatMap(result -> handleResult(current, result)
                                            .toSingleDefault(true)));
                });
    }

    private Completable handleResult(OfflineOutboxEntity item, ApiResult<?> result) {
        if (result instanceof ApiResult.Success<?>) {
            return offlineOutboxDao.markSent(item.getId(), System.currentTimeMillis());
        }
        if (result instanceof ApiResult.NetworkError<?>) {
            return retryOrFail(item, new ApiError.Network());
        }
        ApiResult.HttpError<?> http = (ApiResult.HttpError<?>) result;
        if (isRetryable(http.getStatus())) return retryOrFail(item, ApiError.from(
                http.getStatus(), http.getErrorCode()));
        return messageRepository.failOfflineAction(item,
                ApiError.from(http.getStatus(), http.getErrorCode()));
    }

    private Completable retryOrFail(OfflineOutboxEntity item, ApiError error) {
        int attempts = item.getRetryCount() + 1;
        String payload;
        try {
            payload = messageRepository.payloadWithAttemptCount(item, attempts);
        } catch (IOException invalidPayload) {
            return messageRepository.failOfflineAction(item, new ApiError.Unknown("OUTBOX_PAYLOAD_INVALID"));
        }
        if (attempts >= MAX_ATTEMPTS) return messageRepository.failOfflineAction(item, error);
        return offlineOutboxDao.releaseLease(item.getId(), attempts, payload)
                .andThen(Completable.error(new RetryDrainException()));
    }

    private static boolean isRetryable(int status) {
        return status == 429 || status >= 500;
    }

    @VisibleForTesting
    public static OneTimeWorkRequest newRequest() {
        Constraints constraints = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
        return new OneTimeWorkRequest.Builder(OutboxSyncWorker.class)
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,
                        BACKOFF_INITIAL_DELAY_MS, TimeUnit.MILLISECONDS)
                .build();
    }

    /** Enqueues constrained work and preserves a follow-up requested during an active drain. */
    public static void enqueue(@NonNull Context context) {
        try {
            WorkManager.getInstance(context).enqueueUniqueWork(
                    WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, newRequest());
        } catch (IllegalStateException ignored) {
            // WorkManager is unavailable in local JVM tests.
        }
    }

    private static final class RetryDrainException extends RuntimeException {}
}
