package com.nexachat.notification.policy;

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
 * Short-lived, session-scoped registry that makes sure one friend-request
 * activity is announced once across the STOMP in-app alert and the FCM system
 * notification. The first surface to claim an activity id within the TTL wins;
 * the other skips. Entries are bound to the session epoch and cleared whenever
 * the account session closes, expires or switches.
 */
@Singleton
public final class SocialActivityAlertLedger {

    /** How long a claimed activity id suppresses the other surface. */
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
    public SocialActivityAlertLedger(@NonNull SessionEvents sessionEvents) {
        this.clock = System::currentTimeMillis;
        this.sessionSubscription = Objects.requireNonNull(sessionEvents, "sessionEvents")
                .getEvents()
                .mergeWith(sessionEvents.getLifecycleEvents())
                .subscribe(this::onSessionEvent, ignored -> { });
    }

    @VisibleForTesting
    public SocialActivityAlertLedger(@NonNull LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sessionSubscription = null;
    }

    private synchronized void onSessionEvent(@Nullable SessionEvents.Event event) {
        if (event instanceof SessionEvents.Event.SessionRefreshed) {
            return;
        }
        entries.clear();
    }

    /**
     * Claims the one-time announcement for an activity id. Returns true when
     * this surface should present the alert, false when the same activity was
     * already announced recently in the same session epoch. A null/blank id
     * always claims (nothing to deduplicate on).
     */
    public synchronized boolean tryClaim(
            @Nullable String notificationIdKey,
            long sessionEpoch,
            @NonNull Surface surface) {
        Objects.requireNonNull(surface, "surface");
        String key = normalize(notificationIdKey);
        if (key == null) {
            return true;
        }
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
            if (!oldest.hasNext()) {
                break;
            }
            oldest.next();
            oldest.remove();
        }
        entries.put(key, new Entry(sessionEpoch, surface, now));
        return true;
    }

    /**
     * Releases a claim taken by a surface that failed to present (for example
     * a SecurityException from posting the system notification), so the other
     * surface can still announce the activity.
     */
    public synchronized void release(
            @Nullable String notificationIdKey,
            long sessionEpoch,
            @NonNull Surface surface) {
        Objects.requireNonNull(surface, "surface");
        String key = normalize(notificationIdKey);
        if (key == null) {
            return;
        }
        Entry existing = entries.get(key);
        if (existing != null
                && existing.sessionEpoch == sessionEpoch
                && existing.surface == surface) {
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

    private static long elapsed(long now, long since) {
        return now < since ? -1L : now - since;
    }

    @Nullable
    private static String normalize(@Nullable String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
