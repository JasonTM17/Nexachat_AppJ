package com.nexachat.data.support;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
/**
 * Remembers which user sent each conversation's newest message.
 *
 * <p>The inbox preview needs the sender id to tell the caller's own last
 * message ({@code You:}/{@code Bạn:}) from a peer's. Room's conversation schema
 * is frozen for this polish batch, so the identity is kept in a tiny bounded
 * sidecar keyed by conversation id and validated against the last-message
 * sequence, ensuring a stale snapshot can never mislabel a newer message.
 * Without a usable Context (unit tests) the store degrades to an in-memory map.
 */
public final class InboxLastSenderStore {

    public static final String PREFS_NAME = "inbox_last_senders";
    private static final String KEY_PREFIX = "sender.";
    private static final int MAX_ENTRIES = 1_000;

    private final SharedPreferences preferences;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private boolean loaded;

    public InboxLastSenderStore(@NonNull Context context) {
        SharedPreferences prefs = null;
        Context application = context.getApplicationContext();
        if (application != null) {
            try {
                prefs = application.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            } catch (RuntimeException ignored) {
                // In-memory fallback for stripped test/application contexts.
            }
        }
        this.preferences = prefs;
    }

    /** Loads persisted identities once, on the first (background) inbox read. */
    private void ensureLoaded() {
        if (loaded) {
            return;
        }
        loaded = true;
        if (preferences == null) {
            return;
        }
        for (Map.Entry<String, ?> raw : preferences.getAll().entrySet()) {
            String key = raw.getKey();
            if (!key.startsWith(KEY_PREFIX) || !(raw.getValue() instanceof String value)) {
                continue;
            }
            int separator = value.indexOf('|');
            if (separator <= 0 || separator >= value.length() - 1) {
                continue;
            }
            long seq;
            try {
                seq = Long.parseLong(value.substring(0, separator));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (seq <= 0L) {
                continue;
            }
            entries.put(key.substring(KEY_PREFIX.length()),
                    new Entry(seq, value.substring(separator + 1)));
        }
    }

    /**
     * Records the sender from a live message event. Live events only move
     * forward: a late event cannot replace a snapshot that already advanced the
     * row, and an absent sender id never erases a known one.
     */
    public synchronized void recordLive(
            @Nullable String conversationId, long seq, @Nullable String senderId) {
        record(conversationId, seq, senderId, false);
    }

    /**
     * Records the sender from an authoritative inbox pull. A pull may
     * legitimately move backwards when the newest message was deleted or
     * expired, so this path is allowed to rewind the stored sequence instead of
     * leaving the row without an identity until a newer message arrives.
     */
    public synchronized void recordSnapshot(
            @Nullable String conversationId, long seq, @Nullable String senderId) {
        record(conversationId, seq, senderId, true);
    }

    private void record(
            @Nullable String conversationId,
            long seq,
            @Nullable String senderId,
            boolean authoritative) {
        ensureLoaded();
        if (conversationId == null || conversationId.isBlank()) {
            return;
        }
        Entry previous = entries.get(conversationId);
        if (!authoritative) {
            if (seq <= 0L || senderId == null || senderId.isBlank()) {
                return;
            }
            if (previous != null && previous.seq > seq) {
                return;
            }
            Entry next = new Entry(seq, senderId);
            if (!next.equals(previous)) {
                storeEntry(conversationId, next);
            }
            return;
        }
        if (seq <= 0L) {
            // The authoritative row has no last message; drop any stale identity.
            removeEntry(conversationId);
            return;
        }
        if (senderId == null || senderId.isBlank()) {
            // Same sequence: keep the identity we already resolved for this message.
            // A different sequence without a sender id cannot be validated, so clear it.
            if (previous != null && previous.seq != seq) {
                removeEntry(conversationId);
            }
            return;
        }
        Entry next = new Entry(seq, senderId);
        if (!next.equals(previous)) {
            storeEntry(conversationId, next);
        }
    }

    private void storeEntry(@NonNull String conversationId, @NonNull Entry entry) {
        // Re-insert so eviction keeps the most recently reported conversations.
        entries.remove(conversationId);
        entries.put(conversationId, entry);
        if (preferences != null) {
            preferences.edit()
                    .putString(KEY_PREFIX + conversationId, entry.seq + "|" + entry.senderId)
                    .apply();
        }
        evictOverflow();
    }

    private void removeEntry(@NonNull String conversationId) {
        if (entries.remove(conversationId) != null && preferences != null) {
            preferences.edit().remove(KEY_PREFIX + conversationId).apply();
        }
    }

    /** Returns the sender id only when it belongs to the row's current sequence. */
    @Nullable
    public synchronized String senderIdFor(@Nullable String conversationId, long seq) {
        ensureLoaded();
        if (conversationId == null || seq <= 0L) {
            return null;
        }
        Entry entry = entries.get(conversationId);
        return entry != null && entry.seq == seq ? entry.senderId : null;
    }

    /** Wipes every remembered identity, including the persisted sidecar (logout/account deletion). */
    public synchronized void clear() {
        // Mark loaded so a cleared store cannot resurrect entries from disk.
        loaded = true;
        entries.clear();
        if (preferences != null) {
            preferences.edit().clear().apply();
        }
    }

    private void evictOverflow() {
        while (entries.size() > MAX_ENTRIES) {
            Iterator<String> oldest = entries.keySet().iterator();
            if (!oldest.hasNext()) {
                return;
            }
            String key = oldest.next();
            oldest.remove();
            if (preferences != null) {
                preferences.edit().remove(KEY_PREFIX + key).apply();
            }
        }
    }

    private record Entry(long seq, @NonNull String senderId) {
        private Entry {
            Objects.requireNonNull(senderId, "senderId");
        }
    }
}
