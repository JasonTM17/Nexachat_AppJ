package com.nexachat.feature.groupcall.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import com.nexachat.core.network.client.SessionEvents;
import io.reactivex.rxjava3.disposables.Disposable;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;
import javax.inject.Inject;
import javax.inject.Singleton;
/**
 * Short-lived session-scoped deduplication ledger so a group-call start is
 * announced at most once across the STOMP in-app alert and the FCM notification.
 */
@Singleton
public final class GroupCallAlertLedger {

    public static final long TTL_MS = 60_000L;
    private static final int MAX_ENTRIES = 64;

    public enum Surface {
        IN_APP,
        SYSTEM
    }

    private static final class Entry {
        public final long sessionEpoch;
        public final Surface surface;
        public final long recordedAtMs;

        public Entry(long sessionEpoch, Surface surface, long recordedAtMs) {
            this.sessionEpoch = sessionEpoch;
            this.surface = surface;
            this.recordedAtMs = recordedAtMs;
        }
    }

    private final LongSupplier clock;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    @Nullable private final Disposable sessionSubscription;

    @Inject
    public GroupCallAlertLedger(@NonNull SessionEvents sessionEvents) {
        this.clock = System::currentTimeMillis;
        this.sessionSubscription = Objects.requireNonNull(sessionEvents, "sessionEvents")
                .getEvents()
                .mergeWith(sessionEvents.getLifecycleEvents())
                .subscribe(this::onSessionEvent, ignored -> { });
    }

    @VisibleForTesting
    public GroupCallAlertLedger(@NonNull LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sessionSubscription = null;
    }

    private synchronized void onSessionEvent(@Nullable SessionEvents.Event event) {
        if (event instanceof SessionEvents.Event.SessionRefreshed) {
            return;
        }
        entries.clear();
    }

    public static String alertKey(@NonNull String conversationId, long bucketMs) {
        long normalized = bucketMs > 0L ? (bucketMs / 15_000L) : 0L;
        return conversationId + ":" + normalized;
    }

    public synchronized boolean tryClaim(
            @Nullable String conversationId,
            long bucketMs,
            long sessionEpoch,
            @NonNull Surface surface) {
        Objects.requireNonNull(surface, "surface");
        if (conversationId == null || conversationId.isBlank()) {
            return false;
        }
        String key = alertKey(conversationId, bucketMs);
        long now = clock.getAsLong();
        purgeExpired(now);
        Entry existing = entries.get(key);
        if (existing != null
                && existing.sessionEpoch == sessionEpoch
                && elapsed(now, existing.recordedAtMs) >= 0L
                && elapsed(now, existing.recordedAtMs) < TTL_MS) {
            return false;
        }
        while (entries.size() >= MAX_ENTRIES) {
            Iterator<String> oldest = entries.keySet().iterator();
            if (!oldest.hasNext()) break;
            oldest.next();
            oldest.remove();
        }
        entries.put(key, new Entry(sessionEpoch, surface, now));
        return true;
    }

    public synchronized void release(
            @Nullable String conversationId,
            long bucketMs,
            long sessionEpoch,
            @NonNull Surface surface) {
        if (conversationId == null || conversationId.isBlank()) return;
        String key = alertKey(conversationId, bucketMs);
        Entry existing = entries.get(key);
        if (existing != null && existing.sessionEpoch == sessionEpoch && existing.surface == surface) {
            entries.remove(key);
        }
    }

    public synchronized void clear() {
        entries.clear();
    }

    private void purgeExpired(long now) {
        Iterator<Map.Entry<String, Entry>> iterator = entries.entrySet().iterator();
        while (iterator.hasNext()) {
            Entry entry = iterator.next().getValue();
            long age = elapsed(now, entry.recordedAtMs);
            if (age < 0L || age >= TTL_MS) {
                iterator.remove();
            }
        }
    }

    private static long elapsed(long now, long then) {
        return now - then;
    }
}
