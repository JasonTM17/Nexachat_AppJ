package com.nexachat.admin.support;

import com.nexachat.feed.event.ContentSafetyEvent;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import com.nexachat.admin.config.AdminProperties;
import com.nexachat.admin.service.ContentSafetyScanService;
/**
 * Bounded best-effort queue between committed public feed writes and the
 * content safety scanner. Mirrors {@link AlertScanQueue}: a full queue drops
 * work and counts it, one scheduled batch drains per tick, and content
 * travels in memory only.
 */
@Component
public class ContentSafetyScanQueue {

    private static final Logger log = LoggerFactory.getLogger(ContentSafetyScanQueue.class);

    private final BlockingQueue<ContentSafetyEvent> queue;
    private final AdminProperties properties;
    private final ContentSafetyScanService scanService;
    private final MeterRegistry meterRegistry;
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong scanned = new AtomicLong();
    private final AtomicLong signalsChanged = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();

    public ContentSafetyScanQueue(AdminProperties properties,
                                  ContentSafetyScanService scanService,
                                  MeterRegistry meterRegistry) {
        this.properties = properties;
        this.scanService = scanService;
        this.meterRegistry = meterRegistry;
        this.queue = new ArrayBlockingQueue<>(Math.max(64, properties.alerts().queueCapacity()));
        meterRegistry.gauge("nexachat.admin.content-safety.queue.depth", queue, BlockingQueue::size);
    }

    /** Offers one scan job; false when alerts are disabled or the bounded queue is full. */
    public boolean enqueue(ContentSafetyEvent task) {
        if (task == null || !properties.alerts().enabled()) {
            return false;
        }
        boolean accepted = queue.offer(task);
        if (!accepted) {
            long drops = dropped.incrementAndGet();
            meterRegistry.counter("nexachat.admin.content-safety.queue.dropped").increment();
            if (drops % 100 == 1) {
                log.warn("Content safety scan queue full — dropped {} scan task(s) so far", drops);
            }
        }
        return accepted;
    }

    @Scheduled(fixedDelayString = "${nexachat.admin.alerts.drain-interval-ms:500}")
    public void drain() {
        if (!properties.alerts().enabled()) {
            return;
        }
        int batch = Math.max(1, properties.alerts().batchSize());
        List<ContentSafetyEvent> tasks = new ArrayList<>(batch);
        queue.drainTo(tasks, batch);
        for (ContentSafetyEvent task : tasks) {
            try {
                int changed = scanService.process(task);
                scanned.incrementAndGet();
                signalsChanged.addAndGet(Math.max(0, changed));
                if (changed > 0) {
                    meterRegistry.counter("nexachat.admin.content-safety.signals.changed").increment(changed);
                }
            } catch (RuntimeException failure) {
                failures.incrementAndGet();
                meterRegistry.counter("nexachat.admin.content-safety.scan.failures").increment();
                log.warn("Content safety scan failed for a queued item ({})",
                        failure.getClass().getSimpleName());
            }
        }
    }

    public int depth() {
        return queue.size();
    }

    public long dropped() {
        return dropped.get();
    }

    public long scanned() {
        return scanned.get();
    }

    public long signalsChanged() {
        return signalsChanged.get();
    }

    public long failures() {
        return failures.get();
    }
}
