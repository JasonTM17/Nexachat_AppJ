package com.nexachat.bot.service;


import com.nexachat.bot.repository.BotDeliveryRepository;
import com.nexachat.bot.repository.BotUpdateRepository;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.bot.dto.BotApiDtos;
import com.nexachat.bot.security.BotPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.message.event.MessageCreatedEvent;
import com.nexachat.user.repository.UserRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.async.DeferredResult;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bounded, exclusive long polling for external bots.
 *
 * <p>The initial short transaction acquires the durable per-bot poll lease
 * (UUID, timeout+10s) and applies an explicit monotonic offset ACK. Waiting
 * happens on a bounded single daemon scheduler without holding any database
 * connection, transaction or row lock; the final selection runs in a fresh
 * short transaction that locks only the bounded captured parents FOR SHARE,
 * rechecks current credential/owner/mode/generation under lock, and
 * materializes minimal updates from current authoritative state. Returned
 * updates are never acknowledged implicitly; only an explicit later offset
 * advances {@code bots.poll_ack_offset}. A scheduled DB refresh makes waiting
 * safe across instances/restarts, while an AFTER_COMMIT message listener is a
 * best-effort local wakeup.</p>
 */
@Service
public class BotPollingService {

    private static final Logger log = LoggerFactory.getLogger(BotPollingService.class);

    public static final int MAX_LIMIT = 100;
    public static final int MAX_TIMEOUT_SECONDS = 30;
    public static final long POLL_RATE_CAPACITY = 120;
    private static final int MAX_WAITERS = BotDeliveryRepository.MAX_POLL_WAITERS;

    public sealed interface PollResponse permits PollResponse.Immediate, PollResponse.Pending {
        record Immediate(ResponseEntity<Map<String, Object>> response) implements PollResponse {
        }

        record Pending(DeferredResult<ResponseEntity<Map<String, Object>>> deferred)
                implements PollResponse {
        }
    }

    private record PollOutcome(List<BotUpdateMaterializer.MaterializedUpdate> updates) {
        static PollOutcome empty() {
            return new PollOutcome(List.of());
        }
    }

    private final class Waiter {
        final BotDeliveryRepository.PollLease lease;
        final int limit;
        final DeferredResult<ResponseEntity<Map<String, Object>>> deferred;
        final long deadlineNanos;
        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicBoolean released = new AtomicBoolean(false);
        final AtomicBoolean processing = new AtomicBoolean(false);
        volatile ScheduledFuture<?> timeoutFuture;

        Waiter(BotDeliveryRepository.PollLease lease, int limit,
               DeferredResult<ResponseEntity<Map<String, Object>>> deferred,
               long deadlineNanos) {
            this.lease = lease;
            this.limit = limit;
            this.deferred = deferred;
            this.deadlineNanos = deadlineNanos;
        }
    }

    private final BotDeliveryRepository delivery;
    private final BotUpdateRepository updates;
    private final BotUpdateMaterializer materializer;
    private final BotSourceAdmission admission;
    private final UserRepository users;
    private final RateLimitService rateLimitService;
    private final TransactionTemplate transactions;
    private final ScheduledExecutorService scheduler;
    private final long refreshIntervalMs;
    private final long cleanupIntervalNanos;
    private final ConcurrentHashMap<UUID, Waiter> waiters = new ConcurrentHashMap<>();
    private final Object waiterLock = new Object();
    private final AtomicBoolean refreshQueued = new AtomicBoolean(false);
    private volatile long lastCleanupNanos;

    @Autowired
    public BotPollingService(BotDeliveryRepository delivery, BotUpdateRepository updates,
                             BotUpdateMaterializer materializer, BotSourceAdmission admission,
                             UserRepository users,
                             ObjectProvider<PlatformTransactionManager> transactionManagerProvider,
                             RateLimitService rateLimitService,
                             @Value("${nexachat.bot.poll.refresh-ms:500}") long refreshIntervalMs,
                             @Value("${nexachat.bot.poll.cleanup-ms:60000}") long cleanupIntervalMs) {
        this(delivery, updates, materializer, admission, users,
                transactionManagerProvider == null ? null : transactionManagerProvider.getIfAvailable(),
                rateLimitService, refreshIntervalMs, cleanupIntervalMs);
    }

    BotPollingService(BotDeliveryRepository delivery, BotUpdateRepository updates,
                      BotUpdateMaterializer materializer, BotSourceAdmission admission,
                      UserRepository users, PlatformTransactionManager transactionManager,
                      RateLimitService rateLimitService,
                      long refreshIntervalMs, long cleanupIntervalMs) {
        this.delivery = delivery;
        this.updates = updates;
        this.materializer = materializer;
        this.admission = admission;
        this.users = users;
        this.rateLimitService = rateLimitService;
        this.transactions = transactionManager == null ? null : new TransactionTemplate(transactionManager);
        this.refreshIntervalMs = Math.max(50, refreshIntervalMs);
        this.cleanupIntervalNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(1000, cleanupIntervalMs));
        this.lastCleanupNanos = System.nanoTime();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "bot-poll-refresh");
            thread.setDaemon(true);
            return thread;
        });
        if (this.transactions != null) {
            this.scheduler.scheduleWithFixedDelay(this::refreshTick,
                    this.refreshIntervalMs, this.refreshIntervalMs, TimeUnit.MILLISECONDS);
        }
    }

    public PollResponse startPoll(BotPrincipal principal, Long offset, Integer limit, Integer timeout) {
        if (principal == null || principal.botId() == null) {
            throw ApiException.of(ApiErrorCode.BOT_TOKEN_INVALID, "Bot token is not valid");
        }
        if (transactions == null) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Bot polling is unavailable");
        }
        int effectiveLimit = validateLimit(limit);
        int effectiveTimeout = validateTimeout(timeout);
        if (offset != null && offset < 0) {
            throw ApiException.of(ApiErrorCode.BOT_OFFSET_INVALID,
                    "offset must be between 0 and the next update id");
        }
        RateLimitService.Consumption consumption = rateLimitService.tryConsume(
                "bot-api:poll:" + principal.botId(), POLL_RATE_CAPACITY, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, "Too many poll requests",
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }

        BotDeliveryRepository.PollLease lease = transactions.execute(status ->
                delivery.acquirePollLease(principal.botId(), principal.credentialGeneration(),
                        offset, effectiveTimeout));
        if (lease == null) {
            throw ApiException.of(ApiErrorCode.INTERNAL_ERROR, "Poll lease was not acquired");
        }

        PollOutcome outcome;
        try {
            outcome = transactions.execute(status -> trySelectLocked(lease, effectiveLimit));
        } catch (ApiException rejected) {
            releaseQuietly(lease);
            return new PollResponse.Immediate(BotApiDtos.errorResponse(rejected));
        } catch (RuntimeException unexpected) {
            releaseQuietly(lease);
            throw unexpected;
        }
        if (outcome == null) {
            outcome = PollOutcome.empty();
        }
        if (effectiveTimeout == 0 || !outcome.updates().isEmpty()) {
            releaseQuietly(lease);
            return new PollResponse.Immediate(BotApiDtos.success(toUpdateMaps(outcome.updates())));
        }
        return registerWaiter(lease, effectiveLimit, effectiveTimeout);
    }

    /** Bounded TTL cleanup entry (at most 200 expired rows per tick). */
    public int cleanupExpiredUpdates() {
        try {
            return updates.cleanupExpired(BotDeliveryRepository.CLEANUP_LIMIT);
        } catch (RuntimeException failure) {
            log.warn("Bot update TTL cleanup failed: {}", failure.getClass().getSimpleName());
            return 0;
        }
    }

    /**
     * Local AFTER_COMMIT wakeup optimization: after a message transaction
     * commits, waiting pollers re-check the database on the scheduler thread.
     * Cross-instance/restart correctness comes from the periodic refresh.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMessageCreated(MessageCreatedEvent event) {
        notifyWaiters();
    }

    void notifyWaiters() {
        if (waiters.isEmpty() || !refreshQueued.compareAndSet(false, true)) {
            return;
        }
        try {
            scheduler.execute(() -> {
                refreshQueued.set(false);
                refreshAllWaiters();
            });
        } catch (RejectedExecutionException shuttingDown) {
            refreshQueued.set(false);
            log.debug("Bot poll notifier skipped during shutdown");
        }
    }

    int activeWaiters() {
        return waiters.size();
    }

    @PreDestroy
    public void shutdown() {
        for (Waiter waiter : new ArrayList<>(waiters.values())) {
            closeWaiter(waiter);
        }
        scheduler.shutdownNow();
    }

    private PollResponse registerWaiter(BotDeliveryRepository.PollLease lease, int limit,
                                        int timeoutSeconds) {
        DeferredResult<ResponseEntity<Map<String, Object>>> deferred =
                new DeferredResult<>((timeoutSeconds + 5L) * 1000L);
        Waiter waiter = new Waiter(lease, limit, deferred,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds));
        synchronized (waiterLock) {
            if (waiters.size() >= MAX_WAITERS) {
                releaseQuietly(lease);
                return new PollResponse.Immediate(BotApiDtos.errorResponse(503,
                        "BOT_DELIVERY_CAPACITY", "Too many waiting poll requests"));
            }
            waiters.put(lease.botId(), waiter);
        }
        deferred.onTimeout(() -> finishWaiter(waiter, BotApiDtos.success(List.of())));
        deferred.onCompletion(() -> closeWaiter(waiter));
        deferred.onError(error -> closeWaiter(waiter));
        waiter.timeoutFuture = scheduler.schedule(() -> refreshWaiter(waiter, true),
                timeoutSeconds, TimeUnit.SECONDS);
        return new PollResponse.Pending(deferred);
    }

    private void refreshTick() {
        try {
            long now = System.nanoTime();
            if (now - lastCleanupNanos >= cleanupIntervalNanos) {
                lastCleanupNanos = now;
                cleanupExpiredUpdates();
            }
            if (waiters.isEmpty()) {
                return;
            }
            for (Waiter waiter : new ArrayList<>(waiters.values())) {
                if (waiter.finished.get()) {
                    continue;
                }
                refreshWaiter(waiter, now >= waiter.deadlineNanos);
            }
        } catch (RuntimeException unexpected) {
            log.warn("Bot poll refresh tick failed: {}", unexpected.getClass().getSimpleName());
        }
    }

    private void refreshAllWaiters() {
        for (Waiter waiter : new ArrayList<>(waiters.values())) {
            refreshWaiter(waiter, System.nanoTime() >= waiter.deadlineNanos);
        }
    }

    private void refreshWaiter(Waiter waiter, boolean deadlineReached) {
        if (waiter.finished.get() || !waiter.processing.compareAndSet(false, true)) {
            return;
        }
        try {
            if (waiter.finished.get()) {
                return;
            }
            boolean pastDeadline = deadlineReached
                    || System.nanoTime() >= waiter.deadlineNanos;
            PollOutcome outcome;
            try {
                outcome = transactions.execute(status ->
                        trySelectLocked(waiter.lease, waiter.limit));
            } catch (ApiException rejected) {
                finishWaiter(waiter, BotApiDtos.errorResponse(rejected));
                return;
            } catch (RuntimeException transientFailure) {
                log.warn("Bot poll selection refresh failed: {}",
                        transientFailure.getClass().getSimpleName());
                if (pastDeadline) {
                    finishWaiter(waiter, BotApiDtos.success(List.of()));
                }
                return;
            }
            if (outcome == null) {
                outcome = PollOutcome.empty();
            }
            if (!outcome.updates().isEmpty()) {
                finishWaiter(waiter, BotApiDtos.success(toUpdateMaps(outcome.updates())));
            } else if (pastDeadline) {
                finishWaiter(waiter, BotApiDtos.success(List.of()));
            }
        } finally {
            waiter.processing.set(false);
        }
    }

    private PollOutcome trySelectLocked(BotDeliveryRepository.PollLease lease, int limit) {
        UUID botId = lease.botId();
        UUID ownerId = delivery.ownerIdForBot(botId);
        List<BotDeliveryRepository.PollCandidate> pre =
                delivery.captureCandidates(botId, lease.effectiveOffset(), limit);
        Set<UUID> parentUsers = new TreeSet<>();
        parentUsers.add(botId);
        if (ownerId != null) {
            parentUsers.add(ownerId);
        }
        Set<UUID> conversations = new TreeSet<>();
        for (BotDeliveryRepository.PollCandidate candidate : pre) {
            addDirectPeers(parentUsers, candidate.conversationType(), candidate.directKey());
            if (candidate.sourceSenderId() != null) {
                parentUsers.add(candidate.sourceSenderId());
            }
            conversations.add(candidate.conversationId());
        }
        users.lockForShareSorted(new ArrayList<>(parentUsers));
        admission.lockBotForShare(botId);
        delivery.finalCheck(botId, lease.credentialGeneration(), lease.deliveryGeneration(),
                lease.leaseId());
        if (pre.isEmpty()) {
            return PollOutcome.empty();
        }
        delivery.lockConversationsForShare(conversations);
        List<BotDeliveryRepository.PollCandidate> current =
                delivery.captureCandidates(botId, lease.effectiveOffset(), limit);
        List<BotUpdateMaterializer.MaterializedUpdate> selected = new ArrayList<>();
        for (BotDeliveryRepository.PollCandidate candidate : current) {
            if (!conversations.contains(candidate.conversationId())
                    || !parentUsers.contains(candidate.sourceSenderId())) {
                // A newly committed parent was not in the bounded capture; leave it
                // for the next refresh with a fresh captured set (no expansion).
                continue;
            }
            BotUpdateMaterializer.MaterializeResult result =
                    materializer.materialize(botId, candidate.updateId());
            if (result.valid()) {
                selected.add(result.update());
            } else if (result.error() == ApiErrorCode.BOT_SOURCE_NOT_FOUND) {
                updates.dropReady(botId, candidate.updateId(), "source_ineligible");
            } else if (result.error() == ApiErrorCode.BOT_CHAT_UNAVAILABLE) {
                updates.dropReady(botId, candidate.updateId(), "chat_unavailable");
            }
        }
        return selected.isEmpty() ? PollOutcome.empty() : new PollOutcome(List.copyOf(selected));
    }

    private void finishWaiter(Waiter waiter, ResponseEntity<Map<String, Object>> response) {
        if (!waiter.finished.compareAndSet(false, true)) {
            return;
        }
        cancelTimeout(waiter);
        waiters.remove(waiter.lease.botId(), waiter);
        releaseOnce(waiter);
        waiter.deferred.setResult(response);
    }

    private void closeWaiter(Waiter waiter) {
        if (!waiter.finished.compareAndSet(false, true)) {
            return;
        }
        cancelTimeout(waiter);
        waiters.remove(waiter.lease.botId(), waiter);
        releaseOnce(waiter);
    }

    private void cancelTimeout(Waiter waiter) {
        ScheduledFuture<?> future = waiter.timeoutFuture;
        if (future != null) {
            future.cancel(false);
        }
    }

    private void releaseOnce(Waiter waiter) {
        if (waiter.released.compareAndSet(false, true)) {
            releaseQuietly(waiter.lease);
        }
    }

    private void releaseQuietly(BotDeliveryRepository.PollLease lease) {
        try {
            delivery.releasePollLease(lease.botId(), lease.leaseId());
        } catch (RuntimeException failure) {
            log.warn("Failed to release bot poll lease: {}", failure.getClass().getSimpleName());
        }
    }

    private static List<Map<String, Object>> toUpdateMaps(
            List<BotUpdateMaterializer.MaterializedUpdate> selected) {
        List<Map<String, Object>> result = new ArrayList<>(selected.size());
        for (BotUpdateMaterializer.MaterializedUpdate update : selected) {
            Map<String, Object> chat = new LinkedHashMap<>();
            chat.put("id", update.conversationId());
            chat.put("type", update.chatType());

            Map<String, Object> from = new LinkedHashMap<>();
            from.put("id", update.senderId());
            from.put("display_name", update.senderDisplayName());

            Map<String, Object> message = new LinkedHashMap<>();
            message.put("message_id", update.sourceMessageId());
            message.put("chat", chat);
            message.put("from", from);
            message.put("date", update.date() == null ? 0L : update.date().getEpochSecond());
            message.put("text", update.text());
            if (update.commandName() != null) {
                Map<String, Object> command = new LinkedHashMap<>();
                command.put("name", update.commandName());
                command.put("target_username", update.targetUsername());
                command.put("arguments",
                        update.arguments() == null ? "" : update.arguments());
                message.put("command", command);
            }

            Map<String, Object> wire = new LinkedHashMap<>();
            wire.put("update_id", update.updateId());
            wire.put("message", message);
            result.add(wire);
        }
        return result;
    }

    private static int validateLimit(Integer limit) {
        int value = limit == null ? MAX_LIMIT : limit;
        if (value < 1 || value > MAX_LIMIT) {
            throw validation("limit must be between 1 and " + MAX_LIMIT, "limit");
        }
        return value;
    }

    private static int validateTimeout(Integer timeout) {
        int value = timeout == null ? 0 : timeout;
        if (value < 0 || value > MAX_TIMEOUT_SECONDS) {
            throw validation("timeout must be between 0 and " + MAX_TIMEOUT_SECONDS, "timeout");
        }
        return value;
    }

    private static ApiException validation(String message, String field) {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED, message, Map.of("field", field));
    }

    private static void addDirectPeers(Set<UUID> parentUsers, String conversationType,
                                       String directKey) {
        if (!"DIRECT".equals(conversationType) || directKey == null) {
            return;
        }
        String[] parts = directKey.split(":", -1);
        if (parts.length != 2) {
            return;
        }
        try {
            parentUsers.add(UUID.fromString(parts[0]));
            parentUsers.add(UUID.fromString(parts[1]));
        } catch (IllegalArgumentException malformed) {
            // Malformed direct keys are simply not expanded.
        }
    }
}
