package com.nexachat.location;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/**
 * In-memory store of active live-location sessions. No persistence, no schema:
 * a restart drops every session and the sweep ends them client-side via the
 * absolute expiresAt carried in each frame. All map operations are atomic enough
 * for the single-node broker this runs behind.
 */
@Component
public class LiveLocationRegistry {

    public enum Status { ACTIVE, STOPPED, EXPIRED }

    public record LiveSession(UUID id, UUID conversationId, UUID sharerId, Instant expiresAt,
                              double lat, double lon, Status status, long lastUpdateMs) {
    }

    private final Map<UUID, LiveSession> sessions = new ConcurrentHashMap<>();

    public void put(LiveSession session) {
        sessions.put(session.id(), session);
    }

    public LiveSession get(UUID id) {
        return sessions.get(id);
    }

    public void remove(UUID id) {
        sessions.remove(id);
    }

    public boolean hasActiveForUserConversation(UUID userId, UUID conversationId) {
        return sessions.values().stream()
                .anyMatch(s -> s.sharerId().equals(userId) && s.conversationId().equals(conversationId));
    }

    public int activeCountForUser(UUID userId) {
        return (int) sessions.values().stream().filter(s -> s.sharerId().equals(userId)).count();
    }

    public List<LiveSession> expired(Instant now) {
        return sessions.values().stream().filter(s -> !s.expiresAt().isAfter(now)).toList();
    }
}
