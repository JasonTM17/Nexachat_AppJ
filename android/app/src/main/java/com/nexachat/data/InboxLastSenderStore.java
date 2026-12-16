package com.nexachat.data;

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
final class InboxLastSenderStore {

    static final String PREFS_NAME = "inbox_last_senders";
    private static final String KEY_PREFIX = "sender.";
    private static final int MAX_ENTRIES = 1_000;

    private final SharedPreferences preferences;
    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private boolean loaded;

    InboxLastSenderStore(@NonNull Context context) {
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
     * Records the sender of {@code conversationId}'s message at {@code seq}.
     * Older snapshots are ignored; an absent sender id never erases a known one.
     */
    synchronized void record(
            @Nullable String conversationId, long seq, @Nullable String senderId) {
        ensureLoaded();
        if (conversationId == null || conversationId.isBlank() || seq <= 0L
                || senderId == null || senderId.isBlank()) {
            return;
        }
        Entry next = new Entry(seq, senderId);
        Entry previous = entries.get(conversationId);
        if (previous != null && previous.seq > seq) {
            return;
        }
        if (next.equals(previous)) {
            return;
        }
        // Re-insert so eviction keeps the most recently reported conversations.
        entries.remove(conversationId);
        entries.put(conversationId, next);
        if (preferences != null) {
            preferences.edit()
                    .putString(KEY_PREFIX + conversationId, seq + "|" + senderId)
                    .apply();
        }
        evictOverflow();
    }

    /** Returns the sender id only when it belongs to the row's current sequence. */
    @Nullable
    synchronized String senderIdFor(@Nullable String conversationId, long seq) {
        ensureLoaded();
        if (conversationId == null || seq <= 0L) {
            return null;
        }
        Entry entry = entries.get(conversationId);
        return entry != null && entry.seq == seq ? entry.senderId : null;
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
