package com.nexachat.location.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
/**
 * In-memory store of active live-location sessions. No persistence, no schema:
 * a restart drops every session and clients finalize via the absolute expiresAt.
 * {@link #reserveIfAllowed} makes the per-conversation-uniqueness and per-user-cap
 * checks atomic with insertion, so concurrent starts cannot exceed the caps.
 */
@Component
public class LiveLocationRegistry {

    public enum Status { ACTIVE, STOPPED, EXPIRED }

    public record LiveSession(UUID id, UUID conversationId, UUID sharerId, Instant expiresAt,
                              double lat, double lon, Status status, long lastUpdateMs) {
    }

    private final Map<UUID, LiveSession> sessions = new ConcurrentHashMap<>();

    /**
     * Atomically inserts {@code session} unless the sharer already has a session
     * in the same conversation or has reached {@code maxPerUser}. Single-node so
     * a global monitor is sufficient and avoids the check-then-act race.
     */
    public synchronized boolean reserveIfAllowed(LiveSession session, int maxPerUser) {
        int forUser = 0;
        for (LiveSession s : sessions.values()) {
            if (!s.sharerId().equals(session.sharerId())) continue;
            if (s.conversationId().equals(session.conversationId())) return false;
            forUser++;
        }
        if (forUser >= maxPerUser) return false;
        sessions.put(session.id(), session);
        return true;
    }

    public LiveSession get(UUID id) {
        return sessions.get(id);
    }

    public void remove(UUID id) {
        sessions.remove(id);
    }

    /**
     * Removes every session the given user shares in the given conversation
     * (membership removal / conversation teardown cleanup).
     *
     * @return the removed sessions, so callers can broadcast their terminal frame
     */
    public synchronized List<LiveSession> removeByConversationAndUser(UUID conversationId, UUID userId) {
        List<LiveSession> removed = new ArrayList<>();
        sessions.values().removeIf(session -> {
            if (session.conversationId().equals(conversationId) && session.sharerId().equals(userId)) {
                removed.add(session);
                return true;
            }
            return false;
        });
        return removed;
    }

    /**
     * Removes every session in the given conversation (conversation deleted).
     *
     * @return the removed sessions, so callers can broadcast their terminal frame
     */
    public synchronized List<LiveSession> removeByConversation(UUID conversationId) {
        List<LiveSession> removed = new ArrayList<>();
        sessions.values().removeIf(session -> {
            if (session.conversationId().equals(conversationId)) {
                removed.add(session);
                return true;
            }
            return false;
        });
        return removed;
    }

    /**
     * Removes every session shared by the given user (account deletion cleanup).
     *
     * @return the removed sessions, so callers can broadcast their terminal frame
     */
    public synchronized List<LiveSession> removeByUser(UUID userId) {
        List<LiveSession> removed = new ArrayList<>();
        sessions.values().removeIf(session -> {
            if (session.sharerId().equals(userId)) {
                removed.add(session);
                return true;
            }
            return false;
        });
        return removed;
    }

    /** Exactly-once remove: true only when the entry still matches {@code expected}. */
    public boolean removeIfSame(LiveSession expected) {
        return sessions.remove(expected.id(), expected);
    }

    /** Atomic in-place update: replace only if the current entry is still {@code expected}. */
    public boolean putFor(LiveSession next, LiveSession expected) {
        return sessions.replace(expected.id(), expected, next);
    }

    public int activeCountForUser(UUID userId) {
        synchronized (this) {
            int n = 0;
            for (LiveSession s : sessions.values()) if (s.sharerId().equals(userId)) n++;
            return n;
        }
    }

    public List<LiveSession> snapshot() {
        return List.copyOf(sessions.values());
    }

    public List<LiveSession> expired(Instant now) {
        return snapshot().stream().filter(s -> !s.expiresAt().isAfter(now)).toList();
    }

    public int clear() {
        synchronized (this) {
            int n = sessions.size();
            sessions.clear();
            return n;
        }
    }
}
