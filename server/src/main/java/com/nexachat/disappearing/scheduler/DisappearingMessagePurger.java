package com.nexachat.disappearing.scheduler;

import com.nexachat.message.repository.MessageRepository;
import com.nexachat.message.service.MessageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import com.nexachat.disappearing.config.DisappearingProperties;
/**
 * One bounded disappearing-message purge batch: finds live rows whose
 * {@code expires_at} has passed and expires each through
 * {@link MessageService#expireMessage} — the shared soft-delete cascade — in
 * its own transaction so one failure cannot roll back the rest of the batch.
 * Rows the timer cleared (or that were already deleted) between the scan and
 * the lock are skipped by the re-check inside {@code expireMessage}, so the
 * sweep is idempotent and safe to re-run.
 *
 * <p>A row that fails every sweep (a poison row: corrupted content, a stuck
 * cascade) would otherwise sit at the head of the expiry order forever and,
 * once poison rows fill a whole page, crowd every later row out of the
 * bounded batch. After {@value #MAX_CONSECUTIVE_FAILURES} consecutive
 * failures a row is parked like the scheduled-message dead letter: for
 * {@link #POISON_PARK} the sweep stops spending attempts and page slots on
 * it and scans past it so the rows behind are still processed, then retries
 * it once when the park lapses and dead-letters it again if it still fails.
 */
@Service
public class DisappearingMessagePurger {

    private static final Logger log = LoggerFactory.getLogger(DisappearingMessagePurger.class);

    /** Consecutive sweeps one row may fail before the sweep parks it. */
    public static final int MAX_CONSECUTIVE_FAILURES = 3;

    /** How long a repeatedly failing row is skipped before one retry attempt. */
    public static final Duration POISON_PARK = Duration.ofHours(1);

    /**
     * Pages one sweep may read past parked poison rows, so a badly poisoned
     * backlog keeps the sweep bounded instead of scanning the whole table.
     */
    private static final int MAX_SCAN_PAGES = 5;

    /** Hard cap on tracked poison rows so continuous failures cannot grow heap unboundedly. */
    public static final int MAX_POISON_ROWS = 4096;

    private final MessageRepository messageRepository;
    private final MessageService messageService;
    private final DisappearingProperties properties;
    private final Clock clock;

    /** Per-row consecutive-failure bookkeeping; cleared on the first success. */
    private final Map<UUID, PoisonRow> poisonRows = new ConcurrentHashMap<>();

    /** {@code parkedUntil} is {@link Instant#EPOCH} while the row is not parked. */
    private record PoisonRow(int consecutiveFailures, Instant parkedUntil) {
    }

    public DisappearingMessagePurger(MessageRepository messageRepository,
                                     MessageService messageService,
                                     DisappearingProperties properties,
                                     Clock clock) {
        this.messageRepository = messageRepository;
        this.messageService = messageService;
        this.properties = properties;
        this.clock = clock;
    }

    /** Runs one batch; returns the number of messages tombstoned. */
    public int purgeBatch() {
        if (!properties.isEnabled()) {
            return 0;
        }
        Instant now = clock.instant();
        int purged = 0;
        int scanned = 0;
        int parkedSkipped = 0;
        int batchSize = properties.getBatchSize();
        // Collect candidates before tombstoning any row. Mutating the expired
        // set between offset pages would skip the newly shifted earlier rows.
        List<UUID> candidates = new ArrayList<>(batchSize);
        Set<UUID> seenIds = new HashSet<>();
        for (int page = 0; page < MAX_SCAN_PAGES && candidates.size() < batchSize; page++) {
            List<UUID> expired = messageRepository.findExpiredIds(
                    now, PageRequest.of(page, batchSize));
            scanned += expired.size();
            for (UUID id : expired) {
                if (!seenIds.add(id)) {
                    continue;
                }
                PoisonRow poison = poisonRows.get(id);
                if (poison != null && now.isBefore(poison.parkedUntil())) {
                    parkedSkipped++;
                    continue;
                }
                candidates.add(id);
                if (candidates.size() == batchSize) {
                    break;
                }
            }
            if (expired.size() < batchSize) {
                break;
            }
        }
        // Each candidate gets its own locked expiry transaction, which
        // rechecks its state. The batch never attempts more than batchSize rows.
        for (UUID id : candidates) {
            try {
                if (messageService.expireMessage(id)) {
                    purged++;
                }
                poisonRows.remove(id);
            } catch (RuntimeException failure) {
                parkAfterRepeatedFailure(id, now, failure);
            }
        }
        if (scanned > 0) {
            log.info("Disappearing purge expired {} of {} due messages ({} parked poison rows skipped)",
                    purged, scanned, parkedSkipped);
        }
        return purged;
    }

    public int trackedPoisonRowCount() {
        return poisonRows.size();
    }

    /**
     * Counts the failure and, once the same row failed
     * {@value #MAX_CONSECUTIVE_FAILURES} consecutive sweeps in its own
     * per-row transaction, parks it for {@link #POISON_PARK}.
     */
    private void parkAfterRepeatedFailure(UUID id, Instant now, RuntimeException failure) {
        PoisonRow previous = poisonRows.get(id);
        if (previous == null && poisonRows.size() >= MAX_POISON_ROWS) {
            prunePoisonRows(now);
        }
        int failures = (previous == null ? 0 : previous.consecutiveFailures()) + 1;
        if (failures < MAX_CONSECUTIVE_FAILURES) {
            poisonRows.put(id, new PoisonRow(failures, Instant.EPOCH));
            log.warn("Disappearing purge skipped message {} ({}), attempt {} of {}",
                    id, failure.getClass().getSimpleName(), failures, MAX_CONSECUTIVE_FAILURES);
            return;
        }
        poisonRows.put(id, new PoisonRow(failures, now.plus(POISON_PARK)));
        log.warn("Disappearing purge parked message {} after {} failed sweeps ({}); retrying in {}",
                id, failures, failure.getClass().getSimpleName(), POISON_PARK);
    }

    private void prunePoisonRows(Instant now) {
        poisonRows.entrySet().removeIf(entry ->
                entry.getValue().consecutiveFailures() >= MAX_CONSECUTIVE_FAILURES
                        && !now.isBefore(entry.getValue().parkedUntil()));
        if (poisonRows.size() < MAX_POISON_ROWS) {
            return;
        }
        var it = poisonRows.keySet().iterator();
        while (poisonRows.size() >= MAX_POISON_ROWS && it.hasNext()) {
            it.next();
            it.remove();
        }
    }
}
