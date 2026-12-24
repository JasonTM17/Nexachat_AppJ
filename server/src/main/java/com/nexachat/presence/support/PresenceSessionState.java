package com.nexachat.presence.support;

import org.springframework.stereotype.Component;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
/**
 * In-memory active-user view used by inbox hydration and push admission on
 * this single node. Beyond bare socket presence, members report the
 * conversation they are actively viewing; the notification gate suppresses a
 * {@code NEW_MESSAGE} push only while that report is fresh, so a half-open
 * socket whose reports stopped flowing can never silently swallow a push.
 */
@Component
public class PresenceSessionState {

    /** Default freshness window for an active-conversation report. */
    public static final long ACTIVE_CONVERSATION_TTL_MS = 90_000;
    public static final int MAX_ACTIVE_CONVERSATIONS = 10_000;

    private final Set<UUID> onlineUsers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, ActiveConversation> activeConversations =
            new ConcurrentHashMap<>();

    public boolean isOnline(UUID userId) {
        return onlineUsers.contains(userId);
    }

    public void setOnline(UUID userId, boolean online) {
        if (userId == null) {
            return;
        }
        if (online) {
            onlineUsers.add(userId);
        } else {
            onlineUsers.remove(userId);
            activeConversations.remove(userId);
        }
    }

    /** Records (or refreshes) the conversation the member is currently viewing. */
    public void markActiveConversation(UUID userId, UUID conversationId) {
        markActiveConversation(userId, conversationId, System.currentTimeMillis());
    }

    public void markActiveConversation(UUID userId, UUID conversationId, long nowMillis) {
        if (userId == null || conversationId == null) {
            return;
        }
        if (activeConversations.size() >= MAX_ACTIVE_CONVERSATIONS
                && !activeConversations.containsKey(userId)) {
            pruneExpiredActive(nowMillis);
            if (activeConversations.size() >= MAX_ACTIVE_CONVERSATIONS) {
                return;
            }
        }
        activeConversations.put(userId,
                new ActiveConversation(conversationId, nowMillis));
    }

    /** Drops stale entries whose TTL has passed or whose owner is offline. */
    public void pruneExpiredActive(long nowMillis) {
        activeConversations.entrySet().removeIf(entry ->
                !onlineUsers.contains(entry.getKey())
                        || nowMillis - entry.getValue().reportedAtMillis() > ACTIVE_CONVERSATION_TTL_MS);
    }

    public int activeConversationCount() {
        return activeConversations.size();
    }

    /** Clears the viewing record, e.g. when the member leaves the chat screen. */
    public void clearActiveConversation(UUID userId) {
        if (userId != null) {
            activeConversations.remove(userId);
        }
    }

    /**
     * True only while the member is online AND their freshest report names this
     * exact conversation within {@code ttlMillis}. Online-but-elsewhere,
     * unreported, stale, or offline members all return false so their push
     * flows.
     */
    public boolean isActiveIn(UUID userId, UUID conversationId, long ttlMillis) {
        return isActiveIn(userId, conversationId, ttlMillis, System.currentTimeMillis());
    }

    /** Clock-aware core so the push gate can evaluate against its own clock. */
    public boolean isActiveIn(UUID userId, UUID conversationId, long ttlMillis, long nowMillis) {
        if (userId == null || conversationId == null || !onlineUsers.contains(userId)) {
            return false;
        }
        ActiveConversation active = activeConversations.get(userId);
        return active != null
                && conversationId.equals(active.conversationId())
                && nowMillis - active.reportedAtMillis() <= ttlMillis;
    }

    private record ActiveConversation(UUID conversationId, long reportedAtMillis) {
    }
}
