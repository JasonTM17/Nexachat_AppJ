package com.nexachat.feature.chat.live.service;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.core.network.stomp.dto.LiveLocationFrameDto;
import io.reactivex.rxjava3.core.BackpressureStrategy;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.subjects.BehaviorSubject;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import com.nexachat.feature.chat.live.model.LiveLocationRules;
/**
 * In-memory view of who is currently sharing a live position in each
 * conversation, driven only by {@code LOCATION_LIVE_UPDATED} frames. Nothing is
 * written to the database: a frame whose status ends the session, or whose
 * absolute expiry has passed, is dropped here so a stale marker can never
 * outlive the server-side session that produced it.
 */
public final class LiveLocationTracker {

    /** One live position. {@code expiresAtEpochMillis} is the server's absolute deadline. */
    public record LiveSession(
            @NonNull String sessionId,
            @NonNull String userId,
            double lat,
            double lon,
            long expiresAtEpochMillis,
            @NonNull String status) {

        public long remainingSeconds(long nowMillis) {
            return LiveLocationRules.remainingSeconds(expiresAtEpochMillis, nowMillis);
        }
    }

    private final Map<String, Map<String, LiveSession>> byConversation = new ConcurrentHashMap<>();
    private final BehaviorSubject<Map<String, List<LiveSession>>> state =
            BehaviorSubject.createDefault(Collections.emptyMap());

    /** Applies one inbound frame; frames without a session, sharer or expiry are ignored. */
    public void onFrame(@Nullable String conversationId, @Nullable LiveLocationFrameDto frame,
                        long nowMillis) {
        if (conversationId == null || frame == null) {
            return;
        }
        String sessionId = frame.getSessionId();
        String userId = frame.getUserId();
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()) {
            return;
        }
        Map<String, LiveSession> sessions =
                byConversation.computeIfAbsent(conversationId, key -> new ConcurrentHashMap<>());
        String status = frame.getStatus() == null ? "" : frame.getStatus();
        long expiresAt = parseExpiresAt(frame.getExpiresAt());
        boolean ended = LiveLocationRules.endsSession(status) || expiresAt == 0L
                || LiveLocationRules.isExpired(expiresAt, nowMillis);
        if (ended) {
            sessions.remove(sessionId);
        } else {
            sessions.put(sessionId, new LiveSession(
                    sessionId, userId,
                    frame.getLat() == null ? 0.0 : frame.getLat(),
                    frame.getLon() == null ? 0.0 : frame.getLon(),
                    expiresAt, status));
        }
        publish();
    }

    /** Drops every marker of a conversation, e.g. when the chat screen goes away. */
    public void clear(@NonNull String conversationId) {
        if (byConversation.remove(conversationId) != null) {
            publish();
        }
    }

    /**
     * Session boundary (logout or account switch): drops every tracked sharer
     * of every conversation so the next account never sees stale positions.
     */
    public void clearAll() {
        if (byConversation.isEmpty()) {
            return;
        }
        byConversation.clear();
        publish();
    }

    /** Emits the live sessions of one conversation, newest state first. */
    @NonNull
    public Flowable<List<LiveSession>> observe(@NonNull String conversationId) {
        return state.map(sessions -> sessions.getOrDefault(conversationId, List.of()))
                .toFlowable(BackpressureStrategy.LATEST);
    }

    @NonNull
    public List<LiveSession> current(@NonNull String conversationId) {
        Map<String, LiveSession> sessions = byConversation.get(conversationId);
        return sessions == null ? List.of() : snapshot(sessions);
    }

    /** True while the given user is sharing in that conversation. */
    public boolean isSharing(@NonNull String conversationId, @NonNull String userId) {
        for (LiveSession session : current(conversationId)) {
            if (session.userId().equals(userId)) {
                return true;
            }
        }
        return false;
    }

    private void publish() {
        Map<String, List<LiveSession>> snapshot = new ConcurrentHashMap<>();
        for (Map.Entry<String, Map<String, LiveSession>> entry : byConversation.entrySet()) {
            List<LiveSession> sessions = snapshot(entry.getValue());
            if (!sessions.isEmpty()) {
                snapshot.put(entry.getKey(), sessions);
            }
        }
        state.onNext(Collections.unmodifiableMap(snapshot));
    }

    private static List<LiveSession> snapshot(Map<String, LiveSession> sessions) {
        List<LiveSession> ordered = new ArrayList<>(sessions.values());
        ordered.sort((left, right) -> left.userId().compareTo(right.userId()));
        return Collections.unmodifiableList(ordered);
    }

    /** Returns 0 for a missing or malformed expiry, which callers treat as ended. */
    private static long parseExpiresAt(@Nullable String expiresAt) {
        if (expiresAt == null || expiresAt.isBlank()) {
            return 0L;
        }
        try {
            return Instant.parse(expiresAt).toEpochMilli();
        } catch (DateTimeParseException malformed) {
            return 0L;
        }
    }
}
