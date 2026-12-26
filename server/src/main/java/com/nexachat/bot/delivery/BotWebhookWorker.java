package com.nexachat.bot.delivery;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.bot.repository.BotDeliveryRepository;
import com.nexachat.bot.service.BotSourceAdmission;
import com.nexachat.bot.service.BotUpdateMaterializer;
import com.nexachat.bot.repository.BotUpdateRepository;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Durable, ordered, fenced webhook delivery worker.
 *
 * <p>Bounded scheduler: one oldest in-flight update per bot and global
 * concurrency 4. Each attempt captures the sorted parent set, claims only the
 * bot row (SKIP LOCKED) and the oldest live pending row with a fresh lease UUID
 * and claim generation for 30 seconds (never skipping a younger row), performs
 * bounded DNS preparation outside any transaction, then runs fresh locked
 * publication admission. No HTTP/connection is opened inside a database
 * transaction. HTTP total timeout is 10s; only a 2xx response with the exact
 * current lease/claim generation and delivery generation can ACK. Failures are
 * fenced retries with persistent safe status and bounded exponential backoff
 * (or 429 Retry-After capped at 300s) until TTL, never a silent give-up.</p>
 */
@Component
@Profile("!test")
@ConditionalOnProperty(prefix = "nexachat.bot.delivery.worker", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class BotWebhookWorker {

    private static final Logger log = LoggerFactory.getLogger(BotWebhookWorker.class);
    private static final long CLEANUP_INTERVAL_NANOS = TimeUnit.SECONDS.toNanos(60);

    private final int globalConcurrency;
    private final BotDeliveryProperties properties;
    private final BotDeliveryRepository deliveries;
    private final BotUpdateRepository updates;
    private final BotUpdateMaterializer materializer;
    private final BotSourceAdmission admission;
    private final WebhookDestinationPolicy destinationPolicy;
    private final PinnedWebhookTransport transport;
    private final WebhookSecretCipher cipher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactions;
    private final ScheduledExecutorService scheduler;
    private final ExecutorService deliveryPool;
    private final Semaphore slots;
    private final ConcurrentHashMap<UUID, Long> inFlightBots = new ConcurrentHashMap<>();
    private final Object tickLock = new Object();
    private final AtomicBoolean stopped = new AtomicBoolean(false);
    private final long tickMs;
    private final boolean scheduleEnabled;
    private ScheduledFuture<?> tickFuture;
    private volatile long lastCleanupNanos;

    @Autowired
    public BotWebhookWorker(BotDeliveryProperties properties,
                            BotDeliveryRepository deliveries,
                            BotUpdateRepository updates,
                            BotUpdateMaterializer materializer,
                            BotSourceAdmission admission,
                            WebhookDestinationPolicy destinationPolicy,
                            PinnedWebhookTransport transport,
                            WebhookSecretCipher cipher,
                            ObjectMapper objectMapper,
                            PlatformTransactionManager transactionManager,
                            @Qualifier("botWebhookWorkerScheduler")
                            ScheduledExecutorService scheduler,
                            Environment environment,
                            @Value("${nexachat.bot.delivery.worker.auto-schedule:true}")
                            boolean autoSchedule,
                            @Value("${nexachat.bot.delivery.worker.tick-ms:1000}")
                            long tickMs) {
        this.properties = properties.validate();
        this.globalConcurrency = this.properties.getHttp().getGlobalConcurrency();
        this.slots = new Semaphore(this.globalConcurrency, true);
        this.deliveries = deliveries;
        this.updates = updates;
        this.materializer = materializer;
        this.admission = admission;
        this.destinationPolicy = destinationPolicy;
        this.transport = transport;
        this.cipher = cipher;
        this.objectMapper = objectMapper;
        this.transactions = new TransactionTemplate(transactionManager);
        this.scheduler = scheduler;
        this.tickMs = Math.max(50, tickMs);
        // Integration tests drive runOnce() explicitly so background ticks never
        // race their real PostgreSQL latches; production keeps auto-scheduling.
        this.scheduleEnabled = autoSchedule && scheduler != null
                && !environment.acceptsProfiles(Profiles.of("it"));
        AtomicInteger counter = new AtomicInteger();
        this.deliveryPool = Executors.newFixedThreadPool(this.globalConcurrency, runnable -> {
            Thread thread = new Thread(runnable,
                    "bot-webhook-delivery-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        this.lastCleanupNanos = System.nanoTime();
    }

    @EventListener(ApplicationReadyEvent.class)
    void startScheduling() {
        if (!scheduleEnabled || stopped.get()) {
            return;
        }
        synchronized (tickLock) {
            if (tickFuture == null) {
                tickFuture = scheduler.scheduleWithFixedDelay(this::scheduledTick,
                        tickMs, tickMs, TimeUnit.MILLISECONDS);
            }
        }
    }

    @PreDestroy
    void shutdown() {
        stopped.set(true);
        ScheduledFuture<?> future = tickFuture;
        if (future != null) {
            future.cancel(true);
        }
        deliveryPool.shutdownNow();
    }

    /**
     * One bounded tick: submits at most the global slots/candidate heads to the
     * fixed four-thread delivery pool. Returns the number of tasks submitted.
     * Safe to call from tests and from the scheduled single-thread scheduler.
     */
    public int runOnce() {
        synchronized (tickLock) {
            if (stopped.get()) {
                return 0;
            }
            maybeCleanup();
            if (!cipher.isKeyAvailable()) {
                // Missing deployment key fails closed; pending updates stay untouched.
                return 0;
            }
            if (slots.availablePermits() == 0) {
                return 0;
            }
            List<BotDeliveryRepository.WebhookHead> heads =
                    deliveries.captureDueWebhookHeads(globalConcurrency * 4);
            int submitted = 0;
            for (BotDeliveryRepository.WebhookHead head : heads) {
                if (!slots.tryAcquire()) {
                    break;
                }
                if (inFlightBots.putIfAbsent(head.botId(), head.updateId()) != null) {
                    slots.release();
                    continue;
                }
                try {
                    deliveryPool.execute(() -> {
                        try {
                            processBot(head.botId(), head.updateId());
                        } catch (RuntimeException failure) {
                            log.warn("Bot webhook worker task failed: {}",
                                    failure.getClass().getSimpleName());
                        } finally {
                            inFlightBots.remove(head.botId(), head.updateId());
                            slots.release();
                        }
                    });
                    submitted++;
                } catch (RejectedExecutionException rejected) {
                    inFlightBots.remove(head.botId(), head.updateId());
                    slots.release();
                    break;
                }
            }
            return submitted;
        }
    }

    /** Bounded TTL cleanup entry (at most the configured cleanup limit per tick). */
    public int cleanupExpired() {
        return updates.cleanupExpired(properties.getWorker().getCleanupLimit());
    }

    /** Number of bot delivery tasks currently occupied in this instance. */
    public int inFlightCount() {
        return inFlightBots.size();
    }

    private void scheduledTick() {
        try {
            runOnce();
        } catch (RuntimeException failure) {
            log.warn("Bot webhook worker tick failed: {}", failure.getClass().getSimpleName());
        }
    }

    private void maybeCleanup() {
        long now = System.nanoTime();
        if (now - lastCleanupNanos < CLEANUP_INTERVAL_NANOS) {
            return;
        }
        lastCleanupNanos = now;
        try {
            cleanupExpired();
        } catch (RuntimeException failure) {
            log.warn("Bot webhook TTL cleanup failed: {}", failure.getClass().getSimpleName());
        }
    }

    private void processBot(UUID botId, long expectedHeadUpdateId) {
        BotSourceAdmission.ReplyCapture captured =
                materializer.captureWebhookParents(botId, expectedHeadUpdateId);
        if (captured == null) {
            return;
        }
        UUID leaseId = UUID.randomUUID();
        Optional<BotUpdateRepository.ClaimedWebhook> maybeClaimed = updates.claimOldestWebhook(
                botId, expectedHeadUpdateId, leaseId, properties.getWorker().getLeaseSeconds());
        if (maybeClaimed.isEmpty()) {
            return;
        }
        BotUpdateRepository.ClaimedWebhook claimed = maybeClaimed.get();

        // Bounded DNS preparation happens outside any database transaction.
        WebhookDestinationPolicy.PinnedDestination resolvedDestination;
        try {
            resolvedDestination = destinationPolicy.resolve(claimed.url());
        } catch (WebhookDestinationPolicy.InvalidDestinationException invalid) {
            retryFenced(claimed, invalid.code(), backoffSeconds(claimed.attempts(), null));
            return;
        } catch (RuntimeException rejected) {
            retryFenced(claimed, "DESTINATION_REJECTED",
                    backoffSeconds(claimed.attempts(), null));
            return;
        }

        BotUpdateMaterializer.WebhookAdmission admissionResult = materializer.admitWebhook(
                claimed.botId(), claimed.updateId(), captured, claimed.leaseId(),
                claimed.claimGeneration(), claimed.credentialGeneration(),
                claimed.deliveryGeneration());
        switch (admissionResult.state()) {
            case STALE -> {
                return;
            }
            case DROPPED -> {
                dropFenced(claimed, admissionResult.reason());
                return;
            }
            case RETRY -> {
                retryFenced(claimed, safeCode(admissionResult.reason(), 0),
                        backoffSeconds(claimed.attempts(), null));
                return;
            }
            case ADMITTED -> {
                // Publication admitted; JSON/decrypt/HTTP happen outside any transaction.
            }
        }

        Optional<String> secret = cipher.decrypt(claimed.botId(),
                admissionResult.secretKeyVersion(), admissionResult.secretCiphertext(),
                admissionResult.secretNonce());
        if (secret.isEmpty()) {
            retryFenced(claimed, "SECRET_UNAVAILABLE",
                    backoffSeconds(claimed.attempts(), null));
            return;
        }
        byte[] body;
        try {
            body = objectMapper.writeValueAsBytes(updatePayload(admissionResult.update()));
        } catch (JsonProcessingException failure) {
            retryFenced(claimed, "SERIALIZATION_FAILED",
                    backoffSeconds(claimed.attempts(), null));
            return;
        }

        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String signature = PinnedWebhookTransport.computeSignature(secret.get(), timestamp, body);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(PinnedWebhookTransport.EVENT_HEADER, "update");
        headers.put(PinnedWebhookTransport.BOT_ID_HEADER, claimed.botId().toString());
        headers.put(PinnedWebhookTransport.DELIVERY_HEADER, UUID.randomUUID().toString());
        headers.put(PinnedWebhookTransport.ATTEMPT_HEADER, Integer.toString(Math.max(1, claimed.attempts())));
        headers.put(PinnedWebhookTransport.TIMESTAMP_HEADER, timestamp);
        headers.put(PinnedWebhookTransport.SIGNATURE_HEADER, signature);

        PinnedWebhookTransport.DeliveryOutcome outcome;
        try {
            // Reuse the pinned destination resolved above when the URL did not
            // change between pre-check and admission to avoid double DNS lookup.
            outcome = resolvedDestination.canonicalUri().toString().equals(admissionResult.url())
                    ? transport.deliverPinned(resolvedDestination, secret.get(), body,
                            headers, stopped::get)
                    : transport.deliver(admissionResult.url(), secret.get(), body,
                            headers, stopped::get);
        } catch (RuntimeException failure) {
            retryFenced(claimed, "TRANSPORT_ERROR",
                    backoffSeconds(claimed.attempts(), null));
            return;
        }

        if (outcome.success()) {
            acknowledge(claimed);
        } else {
            String code = safeCode(outcome.errorCode(), outcome.statusCode());
            retryFenced(claimed, code, backoffSeconds(claimed.attempts(), outcome));
        }
    }

    private void acknowledge(BotUpdateRepository.ClaimedWebhook claimed) {
        try {
            transactions.executeWithoutResult(status -> {
                int acked = updates.ack(claimed.botId(), claimed.updateId(),
                        claimed.leaseId(), claimed.claimGeneration(),
                        claimed.deliveryGeneration());
                if (acked == 1) {
                    deliveries.markSuccess(claimed.botId(), claimed.deliveryGeneration());
                }
            });
        } catch (RuntimeException failure) {
            log.warn("Bot webhook ACK transaction failed: {}",
                    failure.getClass().getSimpleName());
        }
    }

    private void retryFenced(BotUpdateRepository.ClaimedWebhook claimed, String errorCode,
                             long delaySeconds) {
        try {
            Instant nextAttempt = Instant.now().plusSeconds(Math.max(0, delaySeconds));
            transactions.executeWithoutResult(status -> {
                int retried = updates.retry(claimed.botId(), claimed.updateId(),
                        claimed.leaseId(), claimed.claimGeneration(),
                        claimed.deliveryGeneration(), nextAttempt);
                if (retried == 1) {
                    deliveries.markFailure(claimed.botId(), claimed.deliveryGeneration(),
                            errorCode, nextAttempt);
                }
            });
        } catch (RuntimeException failure) {
            log.warn("Bot webhook retry transaction failed: {}",
                    failure.getClass().getSimpleName());
        }
    }

    private void dropFenced(BotUpdateRepository.ClaimedWebhook claimed, String reason) {
        try {
            transactions.executeWithoutResult(status -> updates.dropClaimed(
                    claimed.botId(), claimed.updateId(), claimed.leaseId(),
                    claimed.claimGeneration(), claimed.deliveryGeneration(), reason));
        } catch (RuntimeException failure) {
            log.warn("Bot webhook drop transaction failed: {}",
                    failure.getClass().getSimpleName());
        }
    }

    /**
     * Bounded retry delay: 429 Retry-After is honored and capped to the retry
     * maximum (<=300s); otherwise min(300, 2^min(attempt,8)) seconds plus
     * bounded jitter of at most 30s (or a quarter of the base when smaller).
     */
    private long backoffSeconds(int attempts,
                                PinnedWebhookTransport.DeliveryOutcome outcome) {
        int retryMax = Math.max(1, Math.min(300, properties.getWorker().getRetryMaxSeconds()));
        if (outcome != null && outcome.statusCode() == 429
                && outcome.retryAfterSeconds() != null) {
            return Math.max(0, Math.min(outcome.retryAfterSeconds(), retryMax));
        }
        int exponent = Math.min(Math.max(attempts, 1), 8);
        long base = Math.min(300, Math.min(retryMax, 1L << exponent));
        long jitterBound = Math.min(30, Math.max(1, base / 4));
        long jitter = ThreadLocalRandom.current().nextLong(0, jitterBound + 1);
        return Math.min(300, base + jitter);
    }

    private static String safeCode(String raw, int statusCode) {
        String value = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (value.isEmpty()) {
            value = statusCode > 0 ? "HTTP_" + statusCode : "DELIVERY_FAILED";
        }
        StringBuilder safe = new StringBuilder(value.length());
        for (int i = 0; i < value.length() && safe.length() < 64; i++) {
            char ch = value.charAt(i);
            boolean allowed = (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                    || ch == '_' || ch == '-';
            safe.append(allowed ? ch : '_');
        }
        return safe.length() == 0 ? "DELIVERY_FAILED" : safe.toString();
    }

    private static Map<String, Object> updatePayload(
            BotUpdateMaterializer.MaterializedUpdate update) {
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
            command.put("arguments", update.arguments() == null ? "" : update.arguments());
            message.put("command", command);
        }

        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("update_id", update.updateId());
        wire.put("message", message);
        return wire;
    }
}
