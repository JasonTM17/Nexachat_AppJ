package com.nexachat.call.scheduler;

import com.nexachat.admin.event.UserAccountSuspendedEvent;
import com.nexachat.user.event.UserAccountDeletedEvent;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import com.nexachat.call.event.CallAcceptedEvent;
import com.nexachat.call.event.CallRingingEvent;
import com.nexachat.call.event.CallTerminalEvent;
import com.nexachat.call.model.CallSession;
import com.nexachat.call.model.CallState;
import com.nexachat.call.service.CallRegistry;
import com.nexachat.call.service.CallService;
@Component
public class CallTimeoutScheduler {

    private static final Logger log = LoggerFactory.getLogger(CallTimeoutScheduler.class);
    private static final long RETRY_DELAY_MILLIS = 25L;
    private static final long PERSISTENCE_RETRY_DELAY_MILLIS = 1_000L;
    public static final int MAX_PERSISTENCE_RETRIES = 5;

    private final CallService callService;
    private final CallRegistry registry;
    private final long ringTimeoutMillis;
    private final long disconnectGraceMs;
    private final ScheduledExecutorService scheduler;
    private final ConcurrentHashMap<UUID, ScheduledFuture<?>> scheduledCalls = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, PendingDisconnect> scheduledDisconnects = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Integer> persistenceRetries = new ConcurrentHashMap<>();

    private static final class PendingDisconnect {
        public volatile ScheduledFuture<?> future;
    }

    @Autowired
    public CallTimeoutScheduler(CallService callService, CallRegistry registry,
                                @Value("${nexachat.calls.ring-timeout-ms:45000}") long ringTimeoutMillis,
                                @Value("${nexachat.calls.disconnect-grace-ms:15000}") long disconnectGraceMs) {
        this(callService, registry, ringTimeoutMillis, disconnectGraceMs,
                Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "nexachat-call-timeouts");
                    thread.setDaemon(true);
                    return thread;
                }));
    }

    public CallTimeoutScheduler(CallService callService, CallRegistry registry,
                                long ringTimeoutMillis) {
        this(callService, registry, ringTimeoutMillis, 15_000L);
    }

    public CallTimeoutScheduler(CallService callService, CallRegistry registry, long ringTimeoutMillis,
                         long disconnectGraceMs, ScheduledExecutorService scheduler) {
        this.callService = callService;
        this.registry = registry;
        this.ringTimeoutMillis = ringTimeoutMillis;
        this.disconnectGraceMs = disconnectGraceMs;
        this.scheduler = scheduler;
    }

    public CallTimeoutScheduler(CallService callService, CallRegistry registry, long ringTimeoutMillis,
                         ScheduledExecutorService scheduler) {
        this(callService, registry, ringTimeoutMillis, 15_000L, scheduler);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCallRinging(CallRingingEvent event) {
        scheduleTimeout(event.callId(), 1L);
    }

    private void scheduleTimeout(UUID callId, long minimumDelayMillis) {
        registry.find(callId).ifPresent(session -> {
            long elapsed = Math.max(0L, Duration.between(session.startedAt(), registry.now()).toMillis());
            long delay = Math.max(minimumDelayMillis, ringTimeoutMillis - elapsed);
            ScheduledFuture<?> next = scheduler.schedule(() -> fire(callId), delay, TimeUnit.MILLISECONDS);
            ScheduledFuture<?> previous = scheduledCalls.put(callId, next);
            if (previous != null) {
                previous.cancel(false);
            }
        });
    }

    private void fire(UUID callId) {
        scheduledCalls.remove(callId);
        try {
            callService.timeout(callId);
        } catch (RuntimeException failure) {
            boolean stillRinging = registry.find(callId)
                    .filter(session -> session.state() == CallState.RINGING)
                    .isPresent();
            if (stillRinging) {
                schedulePersistenceRetry(callId);
            } else {
                persistenceRetries.remove(callId);
            }
            return;
        }
        persistenceRetries.remove(callId);
        // The timer and the registry clock are independent: a timer that fires a
        // moment before the ring deadline leaves the call ringing, so it is
        // re-armed instead of being left to ring forever.
        registry.find(callId)
                .filter(session -> session.state() == CallState.RINGING)
                .ifPresent(session -> scheduleTimeout(callId, RETRY_DELAY_MILLIS));
    }

    private void schedulePersistenceRetry(UUID callId) {
        int attempt = persistenceRetries.merge(callId, 1, Integer::sum);
        if (attempt > MAX_PERSISTENCE_RETRIES) {
            persistenceRetries.remove(callId);
            registry.evictStuck(callId);
            log.error("Evicted stuck call {} from registry after {} failed timeout persistence attempts",
                    callId, attempt);
            return;
        }
        scheduleTimeout(callId, backoffMillis(attempt));
    }

    public static long backoffMillis(int failedAttempt) {
        int exponent = Math.min(Math.max(failedAttempt, 1), MAX_PERSISTENCE_RETRIES) - 1;
        return PERSISTENCE_RETRY_DELAY_MILLIS << exponent;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCallAccepted(CallAcceptedEvent event) {
        persistenceRetries.remove(event.callId());
        ScheduledFuture<?> future = scheduledCalls.remove(event.callId());
        if (future != null) {
            future.cancel(false);
        }
        cancelScheduledDisconnect(event.acceptingUserId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCallTerminal(CallTerminalEvent event) {
        persistenceRetries.remove(event.callId());
        ScheduledFuture<?> future = scheduledCalls.remove(event.callId());
        if (future != null) {
            future.cancel(false);
        }
        registry.find(event.callId()).ifPresent(session -> {
            cancelScheduledDisconnect(session.callerId());
            cancelScheduledDisconnect(session.calleeId());
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAccountSuspended(UserAccountSuspendedEvent event) {
        endAccountCall(event.userId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onAccountDeleted(UserAccountDeletedEvent event) {
        endAccountCall(event.userId());
    }

    private void endAccountCall(UUID userId) {
        cancelScheduledDisconnect(userId);
        // The committing thread still holds its JDBC connection. Queue the work
        // on the call executor so deletion never waits for a second connection.
        registry.activeCallForUser(userId).ifPresent(call ->
                scheduleAccountDisconnect(userId, call.callId(), 0));
    }

    private void scheduleAccountDisconnect(UUID userId, UUID callId, int attempt) {
        scheduler.schedule(() -> {
            try {
                callService.disconnectIfCurrent(userId, callId);
            } catch (RuntimeException failure) {
                if (attempt < MAX_PERSISTENCE_RETRIES) {
                    scheduleAccountDisconnect(userId, callId, attempt + 1);
                } else {
                    log.error("Could not persist account disconnect for call {}", callId);
                    registry.evictStuck(callId);
                }
            }
        }, attempt == 0 ? 0 : backoffMillis(attempt), TimeUnit.MILLISECONDS);
    }

    /**
     * Defers the disconnect check until presence has processed the event.
     * When the user is currently in an ACTIVE call, applies a configurable disconnect grace window
     * (default 15s) to protect against transient network roaming disconnects (Wi-Fi <-> LTE/5G).
     * A ringing call gets no grace: the app ends a ringing call locally when its socket drops and
     * does not tell the server, so a grace window would leave a ghost ring for the callee and block
     * the caller from calling again until the ring timeout.
     */
    public void checkDisconnectedUser(UUID userId, Runnable cleanup) {
        long delayMillis = 50L;
        java.util.Optional<CallSession> active = registry.activeCallForUser(userId);
        if (active.isPresent() && active.get().state() == CallState.ACTIVE) {
            delayMillis = disconnectGraceMs;
            log.info("Scheduling {}ms disconnect grace window for user {} in active call {}",
                    delayMillis, userId, active.get().callId());
        }
        long finalDelayMillis = delayMillis;
        PendingDisconnect next = new PendingDisconnect();
        scheduledDisconnects.compute(userId, (key, previous) -> {
            if (previous != null) {
                ScheduledFuture<?> previousFuture = previous.future;
                if (previousFuture != null) {
                    previousFuture.cancel(false);
                }
                log.info("Cancelled prior pending disconnect future for user {}", userId);
            }
            next.future = scheduler.schedule(() -> {
                if (scheduledDisconnects.remove(userId, next)) {
                    cleanup.run();
                }
            }, finalDelayMillis, TimeUnit.MILLISECONDS);
            return next;
        });
    }

    public void cancelScheduledDisconnect(UUID userId) {
        PendingDisconnect pending = scheduledDisconnects.remove(userId);
        if (pending != null) {
            ScheduledFuture<?> future = pending.future;
            if (future != null) {
                future.cancel(false);
            }
            log.info("Cancelled pending disconnect grace window for user {}", userId);
        }
    }

    public void cancelDisconnectedUser(UUID userId) {
        cancelScheduledDisconnect(userId);
    }

    public void retryDisconnectedUser(Runnable cleanup, int failedAttempt) {
        scheduler.schedule(cleanup, backoffMillis(failedAttempt), TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    public void shutdown() {
        for (ScheduledFuture<?> future : scheduledCalls.values()) {
            future.cancel(false);
        }
        scheduledCalls.clear();
        for (PendingDisconnect pending : scheduledDisconnects.values()) {
            ScheduledFuture<?> future = pending.future;
            if (future != null) {
                future.cancel(false);
            }
        }
        scheduledDisconnects.clear();
        scheduler.shutdownNow();
    }
}
