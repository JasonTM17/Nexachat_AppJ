package com.nexachat.firebase.projection.service;

import com.nexachat.conversation.entity.Conversation;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.repository.ConversationRepository;
import com.nexachat.firebase.auth.support.FirebaseBridgeLock;
import com.nexachat.firebase.client.service.FirebaseRtdbClient;
import com.nexachat.user.entity.User;
import com.nexachat.user.event.UserAccountDeletedEvent;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import com.nexachat.firebase.projection.support.FirebaseProjectionMetrics;
/**
 * Writes only current, server-derived authorization mirrors to RTDB.
 *
 * <p><b>Lock order (canonical {@code users -> conversations}):</b> every
 * method takes the in-JVM {@link FirebaseBridgeLock} stripes first, then a
 * short {@link TransactionTemplate} transaction that locks the {@code users}
 * rows (sorted) BEFORE any {@code conversations} row. The transaction commits
 * — releasing every PostgreSQL row lock and the HikariCP connection — BEFORE
 * the RTDB HTTP write runs, so no network I/O is ever held inside a
 * {@code FOR UPDATE} transaction. The bridge lock (an in-JVM lock, not a DB
 * lock) still serializes same-user projections across the RTDB write, so a
 * stale overwrite cannot interleave with a fresher one.
 */
public class FirebaseAuthorizationProjectionService {

    /** Bounded roster re-read attempts when membership changes mid-projection. */
    private static final int ROSTER_ATTEMPTS = 2;

    private final UserRepository users;
    private final ConversationRepository conversations;
    private final ConversationMemberRepository members;
    private final UserBlockRepository blocks;
    private final FirebaseRtdbClient rtdb;
    private final FirebaseBridgeLock locks;
    private final FirebaseProjectionMetrics metrics;
    private final TransactionTemplate transactionTemplate;

    public FirebaseAuthorizationProjectionService(UserRepository users,
                                                  ConversationRepository conversations,
                                                  ConversationMemberRepository members,
                                                  UserBlockRepository blocks,
                                                  FirebaseRtdbClient rtdb,
                                                  FirebaseBridgeLock locks,
                                                  FirebaseProjectionMetrics metrics,
                                                  TransactionTemplate transactionTemplate) {
        this.users = users;
        this.conversations = conversations;
        this.members = members;
        this.blocks = blocks;
        this.rtdb = rtdb;
        this.locks = locks;
        this.metrics = metrics;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Legacy wiring kept for tests that drive the service against mocked
     * repositories: no {@link TransactionTemplate} (work runs inline — no real
     * locks exist there) and no {@link UserBlockRepository} (block-edge
     * projection is not exercised on this path).
     */
    public FirebaseAuthorizationProjectionService(UserRepository users,
                                                  ConversationRepository conversations,
                                                  ConversationMemberRepository members,
                                                  FirebaseRtdbClient rtdb,
                                                  FirebaseBridgeLock locks,
                                                  FirebaseProjectionMetrics metrics) {
        this(users, conversations, members, null, rtdb, locks, metrics, null);
    }

    /** Re-reads and locks the durable account row before updating privacy mirrors. */
    public void refreshAccount(UUID userId) {
        locks.withUserLock(userId, () -> {
            Map<String, Object> updates = inShortTransaction(() -> {
                User user = users.findByIdForUpdate(userId).orElse(null);
                Object value = user != null && user.getDeletedAt() == null ? accountValue(user) : null;
                Map<String, Object> projection = new LinkedHashMap<>();
                projection.put(accountPath(userId), value);
                return projection;
            });
            metrics.write("account", () -> rtdb.applyAuthorizationProjection(updates));
        });
    }

    /**
     * Rebuilds both direct-reader edges from current PostgreSQL membership.
     * Group conversations never create peer-visibility edges.
     *
     * <p>Lock order is strictly {@code users -> conversations}: the member
     * candidates are read unlocked, then the user rows are locked FOR UPDATE
     * in UUID order, and only then is the conversation row locked. The
     * membership roster is re-verified under those locks; if it changed
     * concurrently the whole step retries once with the fresh roster.
     */
    public void reconcileConversation(UUID conversationId) {
        List<UUID> candidateIds = members.findMemberUserIds(conversationId)
                .stream().distinct().sorted().toList();
        for (int attempt = 0; attempt < ROSTER_ATTEMPTS; attempt++) {
            final List<UUID> lockIds = candidateIds;
            Map<String, Object> updates = new LinkedHashMap<>();
            boolean[] rosterChanged = { false };
            locks.withUserLocks(lockIds, () -> {
                inShortTransaction(() -> {
                    // users FIRST, in stable UUID order (the query orders by id).
                    List<User> activeUsers = lockIds.isEmpty()
                            ? List.of() : users.findActiveUsersByIdsForUpdate(lockIds);
                    // conversations only AFTER every user row is locked.
                    Conversation conversation = conversations.findByIdForUpdate(conversationId).orElse(null);
                    if (conversation == null || conversation.getType() != Conversation.Type.DIRECT) {
                        return null;
                    }
                    List<UUID> currentMembers = members.findMemberUserIds(conversationId)
                            .stream().distinct().sorted().toList();
                    if (!currentMembers.equals(lockIds)) {
                        // The roster moved between the unlocked read and the user
                        // locks — retry once with the fresh candidate set.
                        rosterChanged[0] = true;
                        return null;
                    }
                    if (currentMembers.size() != 2 || activeUsers.size() != currentMembers.size()) {
                        // Not a two-member direct chat, or a member account is
                        // tombstoned — no peer-visibility edge is created.
                        return null;
                    }
                    Map<String, String> directReader = Map.of("cid", conversationId.toString(), "type", "DIRECT");
                    updates.put(readerPath(currentMembers.get(0), currentMembers.get(1)), directReader);
                    updates.put(readerPath(currentMembers.get(1), currentMembers.get(0)), directReader);
                    return null;
                });
                if (!rosterChanged[0] && !updates.isEmpty()) {
                    // The DB transaction has committed (locks + connection
                    // released) before this RTDB HTTP write runs.
                    metrics.write("direct-readers", () -> rtdb.applyAuthorizationProjection(updates));
                }
            });
            if (rosterChanged[0]) {
                candidateIds = members.findMemberUserIds(conversationId)
                        .stream().distinct().sorted().toList();
                continue;
            }
            return;
        }
    }

    /** Invalidates stale authorization and typing immediately after a member leaves or is removed. */
    public void revokeMember(UUID conversationId, UUID userId) {
        locks.withUserLock(userId, () -> {
            inShortTransaction(() -> {
                users.findByIdForUpdate(userId);
                return null;
            });
            Map<String, Object> updates = new LinkedHashMap<>();
            updates.put(memberPath(conversationId, userId), null);
            updates.put(typingPath(conversationId, userId), null);
            metrics.write("member-revoke", () -> rtdb.applyAuthorizationProjection(updates));
        });
    }

    /**
     * Projects one {@code blocked/{blockerId}/{blockedId}} edge from the
     * durable {@code user_blocks} state: {@code true} while the edge exists,
     * removed ({@code null}) once the block is gone. Both user rows are
     * locked first (sorted), so the edge read cannot race a concurrent
     * block/unblock in either direction.
     */
    public void syncBlockEdge(UUID blockerId, UUID blockedId) {
        if (blocks == null) {
            throw new IllegalStateException("Block-edge projection requires a UserBlockRepository");
        }
        List<UUID> sortedUserIds = List.of(blockerId, blockedId).stream().sorted().toList();
        locks.withUserLocks(sortedUserIds, () -> {
            Map<String, Object> updates = inShortTransaction(() -> {
                for (UUID userId : sortedUserIds) {
                    users.findByIdForUpdate(userId);
                }
                boolean blocked = blocks.existsByBlocker_IdAndBlocked_Id(blockerId, blockedId);
                Map<String, Object> projection = new LinkedHashMap<>();
                projection.put("blocked/" + blockerId + "/" + blockedId, blocked ? Boolean.TRUE : null);
                return projection;
            });
            metrics.write("block-edge", () -> rtdb.applyAuthorizationProjection(updates));
        });
    }

    /** Removes every known server-owned authorization edge for a deleted account. */
    public void deleteAccount(UserAccountDeletedEvent event) {
        locks.withUserLock(event.userId(), () -> {
            Map<String, Object> updates = new LinkedHashMap<>();
            UUID userId = event.userId();
            updates.put(accountPath(userId), null);
            updates.put("sessions/" + userId, null);
            updates.put("presence/" + userId, null);
            updates.put("presenceReaders/" + userId, null);
            updates.put("blocked/" + userId, null);
            for (UUID conversationId : event.conversationIds()) {
                updates.put(memberPath(conversationId, userId), null);
                updates.put(typingPath(conversationId, userId), null);
            }
            for (UUID peerId : event.directPeerUserIds()) {
                updates.put(readerPath(peerId, userId), null);
            }
            for (UUID peerId : event.blockedPeerUserIds()) {
                updates.put("blocked/" + peerId + "/" + userId, null);
            }
            for (UUID callId : event.callIds()) {
                updates.put("calls/" + callId, null);
            }
            metrics.write("account-delete", () -> rtdb.applyAuthorizationProjection(updates));
        });
    }

    /**
     * Runs {@code work} in a short, always-new transaction when a
     * {@link TransactionTemplate} is wired; the template commits (and
     * releases locks + connection) before this returns, so callers can
     * safely perform RTDB HTTP writes afterwards. Legacy test wiring runs the
     * work inline.
     */
    private <T> T inShortTransaction(Supplier<T> work) {
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> work.get());
        }
        return work.get();
    }

    private static Map<String, Object> accountValue(User user) {
        return Map.of("active", true, "showPresence", user.isShowPresence());
    }

    private static String accountPath(UUID userId) {
        return "accounts/" + userId;
    }

    private static String readerPath(UUID subjectId, UUID viewerId) {
        return "presenceReaders/" + subjectId + "/" + viewerId;
    }

    private static String memberPath(UUID conversationId, UUID userId) {
        return "members/" + conversationId + "/" + userId;
    }

    private static String typingPath(UUID conversationId, UUID userId) {
        return "typing/" + conversationId + "/" + userId;
    }
}
