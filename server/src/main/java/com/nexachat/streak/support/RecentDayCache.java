package com.nexachat.streak.support;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
/**
 * Bounded, best-effort memory of "this (scope, user) pair already recorded
 * streak day D". It only ever skips work that is idempotent in the database,
 * so a miss, an eviction or another instance's write is harmless. Entries are
 * written strictly after the owning transaction commits.
 */
public final class RecentDayCache {

    /** {@code scopeId} is the conversation id, or {@code null} for the user-level streak. */
    public record Key(UUID scopeId, UUID userId) {
    }

    private final Map<Key, LocalDate> entries;

    public RecentDayCache(int maxEntries) {
        this.entries = Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Key, LocalDate> eldest) {
                return size() > maxEntries;
            }
        });
    }

    public boolean recorded(Key key, LocalDate day) {
        return day.equals(entries.get(key));
    }

    public void remember(Key key, LocalDate day) {
        entries.merge(key, day, (old, next) -> next.isAfter(old) ? next : old);
    }

    public void clear() {
        entries.clear();
    }

    public int size() {
        return entries.size();
    }
}
