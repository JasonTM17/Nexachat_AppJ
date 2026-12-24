package com.nexachat.conversation.repository;

import com.nexachat.conversation.dto.ConversationMemberView;
import com.nexachat.conversation.dto.InboxConversationRow;
import com.nexachat.conversation.dto.InboxMemberView;
import com.nexachat.conversation.dto.MemberAdmissionRow;
import com.nexachat.conversation.dto.MemberFlagsRow;
import com.nexachat.conversation.dto.MemberResponse;
import com.nexachat.conversation.dto.PushRecipientRow;
import com.nexachat.conversation.dto.UnreadCountRow;
import com.nexachat.presence.dto.DirectPeerPresenceRow;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;
import java.util.Collection;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.entity.ConversationMemberId;
public interface ConversationMemberRepository extends JpaRepository<ConversationMember, ConversationMemberId> {

    /**
     * Member read model for the conversation response: JOIN {@code users} once
     * and return the DTO projection (plan §9.3.7). Ordered by user id so the
     * array order is stable regardless of insert order.
     */
    @Query("""
            SELECT new com.nexachat.conversation.dto.ConversationMemberView(
                       u.id, u.displayName, u.deletedAt IS NOT NULL)
            FROM ConversationMember m JOIN m.user u
            WHERE m.conversation.id = :conversationId
            ORDER BY u.id
            """)
    List<ConversationMemberView> findMemberViews(@Param("conversationId") UUID conversationId);

    @Query("""
            SELECT m.conversation.id FROM ConversationMember m
            JOIN m.conversation c
            WHERE m.user.id = :userId AND c.type = com.nexachat.conversation.entity.Conversation.Type.GROUP
            """)
    List<UUID> findGroupConversationIdsForUser(@Param("userId") UUID userId);

    /**
     * THE authorization primitive for message traffic (plan §11.3.2): used by
     * the STOMP SUBSCRIBE/SEND interceptors and every message service method.
     */
    boolean existsByConversation_IdAndUser_Id(UUID conversationId, UUID userId);

    /**
     * Monotonic read-watermark advance: a watermark never moves backwards, so
     * an out-of-order or replayed {@code upToSeq} cannot "un-read" messages.
     *
     * @return 1 when the row was advanced, 0 when already at/past {@code seq}
     */
    @Modifying
    @Query("""
            UPDATE ConversationMember m SET m.lastReadSeq = :seq
            WHERE m.conversation.id = :conversationId
              AND m.user.id = :userId
              AND m.lastReadSeq < :seq
            """)
    int advanceReadWatermark(@Param("conversationId") UUID conversationId,
                             @Param("userId") UUID userId,
                             @Param("seq") long seq);

    /**
     * Writes only the archive flag so an overlapping read/delivery receipt (or
     * another preference) cannot be reverted by a stale membership snapshot.
     *
     * @return 1 for an existing member (including an identical replay), 0 otherwise
     */
    @Modifying
    @Query("""
            UPDATE ConversationMember m SET m.archived = :archived
            WHERE m.conversation.id = :conversationId AND m.user.id = :userId
            """)
    int updateArchived(@Param("conversationId") UUID conversationId,
                       @Param("userId") UUID userId,
                       @Param("archived") boolean archived);

    /**
     * Mute state is a pair: update both fields together without touching
     * receipts or other member preferences.
     */
    @Modifying
    @Query("""
            UPDATE ConversationMember m SET m.muted = :muted, m.mutedUntil = :until
            WHERE m.conversation.id = :conversationId AND m.user.id = :userId
            """)
    int updateMute(@Param("conversationId") UUID conversationId,
                   @Param("userId") UUID userId,
                   @Param("muted") boolean muted,
                   @Param("until") Instant until);

    /**
     * Mark only the current latest fully-read message unread. Using the
     * persisted sequence pointer and exact equality guard, rather than a
     * managed entity snapshot, avoids rewinding newer reads or conversations
     * that already have unread messages. Delivery receipts stay monotonic.
     */
    @Modifying
    @Query(value = """
            UPDATE conversation_members m
            SET last_read_seq = c.last_message_seq - 1
            FROM conversations c
            WHERE c.id = :conversationId AND m.conversation_id = c.id
              AND m.user_id = :userId AND c.last_message_seq > 0
              AND m.last_read_seq = c.last_message_seq
            """, nativeQuery = true)
    int markLatestUnread(@Param("conversationId") UUID conversationId,
                         @Param("userId") UUID userId);

    /** Read back the persisted monotonic watermark for the post-commit event. */
    @Query("SELECT m.lastReadSeq FROM ConversationMember m "
            + "WHERE m.conversation.id = :conversationId AND m.user.id = :userId")
    long findReadWatermark(@Param("conversationId") UUID conversationId,
                           @Param("userId") UUID userId);

    /**
     * Monotonic delivery-watermark advance: a watermark never moves backwards,
     * so an out-of-order or replayed {@code upToSeq} cannot un-deliver messages.
     *
     * @return 1 when the row was advanced, 0 when already at/past {@code seq}
     */
    @Modifying
    @Query("""
            UPDATE ConversationMember m SET m.lastDeliveredSeq = :seq
            WHERE m.conversation.id = :conversationId
              AND m.user.id = :userId
              AND m.lastDeliveredSeq < :seq
            """)
    int advanceDeliveredWatermark(@Param("conversationId") UUID conversationId,
                                  @Param("userId") UUID userId,
                                  @Param("seq") long seq);

    /** Read back the persisted monotonic delivery watermark for post-commit event. */
    @Query("SELECT m.lastDeliveredSeq FROM ConversationMember m "
            + "WHERE m.conversation.id = :conversationId AND m.user.id = :userId")
    long findDeliveredWatermark(@Param("conversationId") UUID conversationId,
                                @Param("userId") UUID userId);

    /** True when the user was a member at {@code at}: the admission test for content created then. */
    @Query("SELECT COUNT(m) > 0 FROM ConversationMember m WHERE m.conversation.id = :conversationId"
            + " AND m.user.id = :userId AND m.joinedAt <= :at")
    boolean existsAdmittedAt(@Param("conversationId") UUID conversationId,
                             @Param("userId") UUID userId, @Param("at") java.time.Instant at);

    /**
     * True when the caller is a current member of a GROUP conversation whose
     * avatar references the given storage key — the read grant that keeps a
     * group avatar visible to members who joined after the source message.
     */
    @Query(value = """
            SELECT EXISTS (
                SELECT 1
                FROM conversation_members cm
                JOIN conversations c ON c.id = cm.conversation_id
                WHERE cm.user_id = :userId
                  AND c.type = 'GROUP'
                  AND (
                      c.avatar_url = '/api/v1/files/' || :storageKey
                      OR left(c.avatar_url, length('/api/v1/files/' || :storageKey) + 1)
                          IN ('/api/v1/files/' || :storageKey || '?',
                              '/api/v1/files/' || :storageKey || '#')
                  )
            )
            """, nativeQuery = true)
    boolean isGroupAvatarReferenceForMember(@Param("storageKey") String storageKey,
                                            @Param("userId") UUID userId);

    /** Members who may read content created at {@code at} (joined no later than that instant). */
    @Query("SELECT m.user.id FROM ConversationMember m WHERE m.conversation.id = :conversationId"
            + " AND m.joinedAt <= :at")
    List<UUID> findAdmittedUserIds(@Param("conversationId") UUID conversationId,
                                   @Param("at") java.time.Instant at);

    /** Alias for Phase 3 batched STOMP admission checks. */
    @Query("SELECT m.user.id FROM ConversationMember m WHERE m.conversation.id = :conversationId"
            + " AND m.joinedAt <= :at")
    List<UUID> findAdmittedMemberIds(@Param("conversationId") UUID conversationId,
                                     @Param("at") java.time.Instant at);

    /** Batch projection of all member ids and admission timestamps for one conversation frame. */
    @Query("SELECT new com.nexachat.conversation.dto.MemberAdmissionRow(m.user.id, m.joinedAt)"
            + " FROM ConversationMember m WHERE m.conversation.id = :conversationId")
    List<MemberAdmissionRow> findMemberAdmissionRows(@Param("conversationId") UUID conversationId);

    /** Member id list for broadcast fan-out (inbox pushes). */
    @Query("SELECT m.user.id FROM ConversationMember m WHERE m.conversation.id = :conversationId")
    List<UUID> findMemberUserIds(@Param("conversationId") UUID conversationId);

    /** Every member except {@code userId} — the direct-peer lookup (DIRECT ⇒ exactly one). */
    @Query("SELECT m.user.id FROM ConversationMember m WHERE m.conversation.id = :conversationId"
            + " AND m.user.id <> :userId")
    List<UUID> findOtherMemberIds(@Param("conversationId") UUID conversationId,
                                @Param("userId") UUID userId);

    /** Current conversation ids for privacy cleanup after an account's realtime bridges are revoked. */
    @Query("SELECT m.conversation.id FROM ConversationMember m WHERE m.user.id = :userId")
    List<UUID> findConversationIdsByUserId(@Param("userId") UUID userId);

    /** Direct peers whose reverse presence-reader edges must be removed when a user is deleted. */
    @Query("""
            SELECT DISTINCT peer.user.id
            FROM ConversationMember peer
            WHERE peer.user.id <> :userId
              AND peer.conversation.id IN (
                  SELECT own.conversation.id
                  FROM ConversationMember own
                  WHERE own.user.id = :userId
                    AND own.conversation.type = com.nexachat.conversation.entity.Conversation.Type.DIRECT
              )
            ORDER BY peer.user.id
            """)
    List<UUID> findDirectPeerUserIdsByUserId(@Param("userId") UUID userId);

    /** Current members admitted when the message was created, with effective mutes. */
    @Query("""
            SELECT new com.nexachat.conversation.dto.PushRecipientRow(
                       m.user.id, CASE WHEN m.muted = true
                           AND (m.mutedUntil IS NULL OR m.mutedUntil > :now)
                           THEN true ELSE false END)
            FROM ConversationMember m
            WHERE m.conversation.id = :conversationId
              AND m.joinedAt <= :createdAt
            """)
    List<PushRecipientRow> findPushRecipients(@Param("conversationId") UUID conversationId,
                                             @Param("createdAt") Instant createdAt,
                                             @Param("now") Instant now);

    /**
     * The caller's own mute/archive/pin flags for a set of conversations,
     * carried by delta sync so a preference changed on one device reaches the
     * others.
     */
    @Query("""
            SELECT new com.nexachat.conversation.dto.MemberFlagsRow(
                       m.conversation.id, m.muted, m.mutedUntil, m.archived,
                       m.pinned, m.pinnedAt, c.disappearingSeconds)
            FROM ConversationMember m JOIN m.conversation c
            WHERE m.user.id = :userId AND m.conversation.id IN :conversationIds
            """)
    List<MemberFlagsRow> findMemberFlags(@Param("userId") UUID userId,
                                         @Param("conversationIds") Collection<UUID> conversationIds);

    /**
     * The caller's current pin count — the per-user ceiling check. Serialized
     * by the user-row lock taken in {@code ConversationPinService}.
     */
    @Query("SELECT COUNT(m) FROM ConversationMember m "
            + "WHERE m.user.id = :userId AND m.pinned = true")
    long countPinnedByUserId(@Param("userId") UUID userId);

    @Query("""
            SELECT DISTINCT peer.user.id
            FROM ConversationMember own, ConversationMember peer
            WHERE own.conversation.id = peer.conversation.id
              AND own.user.id = :userId
              AND own.conversation.type = com.nexachat.conversation.entity.Conversation.Type.DIRECT
              AND peer.user.id <> :userId
            """)
    List<UUID> findDirectPeerUserIds(@Param("userId") UUID userId);

    @Query("""
            SELECT new com.nexachat.presence.dto.DirectPeerPresenceRow(
                       own.conversation.id, peer.user.id, peer.user.showPresence, peer.user.lastSeenAt)
            FROM ConversationMember own, ConversationMember peer
            WHERE own.conversation.id = peer.conversation.id
              AND own.user.id = :userId
              AND own.conversation.type = com.nexachat.conversation.entity.Conversation.Type.DIRECT
              AND own.conversation.id IN :conversationIds
              AND peer.user.id <> :userId
            """)
    List<DirectPeerPresenceRow> findDirectPeerPresence(
            @Param("userId") UUID userId, @Param("conversationIds") Collection<UUID> conversationIds);

    /**
     * Membership row fetch (group phase): the role-aware variant of
     * {@link #existsByConversation_IdAndUser_Id} — member ops need the actual
     * row to check {@code role = 'ADMIN'} and to delete on remove/leave.
     */
    Optional<ConversationMember> findByConversation_IdAndUser_Id(UUID conversationId, UUID userId);

    /** Fresh authority read after the conversation lock; bypasses managed membership snapshots. */
    /** The member's current admission time; empty when the user is not a member. */
    @Query("SELECT m.joinedAt FROM ConversationMember m WHERE m.conversation.id = :conversationId AND m.user.id = :userId")
    Optional<java.time.Instant> findJoinedAt(@Param("conversationId") UUID conversationId,
                                             @Param("userId") UUID userId);

    @Query("SELECT m.role FROM ConversationMember m WHERE m.conversation.id = :conversationId AND m.user.id = :userId")
    Optional<ConversationMember.Role> findCurrentRole(@Param("conversationId") UUID conversationId,
                                                     @Param("userId") UUID userId);

    /** Serialize assignment-cap writes with membership deletion for this caller/conversation. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM ConversationMember m "
            + "WHERE m.conversation.id = :conversationId AND m.user.id = :userId")
    Optional<ConversationMember> findByConversation_IdAndUser_IdForUpdate(
            @Param("conversationId") UUID conversationId, @Param("userId") UUID userId);

    /** Role histogram for the last-admin invariant (group remove/leave guard). */
    long countByConversation_IdAndRole(UUID conversationId, ConversationMember.Role role);

    /** Total headcount — distinguishes "sole admin with members" from "last member". */
    long countByConversation_Id(UUID conversationId);

    /**
     * Role-carrying member read model for GROUP surfaces (group detail and the
     * {@code CONVERSATION_UPDATED} payload) — same single-JOIN projection style
     * as {@link #findMemberViews}, ordered by user id for a stable array.
     */
    @Query("""
            SELECT new com.nexachat.conversation.dto.MemberResponse(
                       u.id, u.displayName, u.avatarUrl, m.role, m.joinedAt)
            FROM ConversationMember m JOIN m.user u
            WHERE m.conversation.id = :conversationId
            ORDER BY u.id
            """)
    List<MemberResponse> findMembers(@Param("conversationId") UUID conversationId);

    /**
     * Successor pick for account-deletion admin hand-over: earliest
     * {@code joined_at}, tie-broken by user id (PostgreSQL ordering).
     */
    @Query(value = """
            SELECT user_id FROM conversation_members
            WHERE conversation_id = :conversationId AND user_id <> :excludeUserId
            ORDER BY joined_at ASC, user_id ASC
            LIMIT 1
            """, nativeQuery = true)
    Optional<UUID> findSuccessorUserIdForAccountDeletion(
            @Param("conversationId") UUID conversationId,
            @Param("excludeUserId") UUID excludeUserId);

    /**
     * Inbox rows for {@code GET /conversations}: the caller's pinned rows
     * first, then everything by the denormalized {@code lastMessageSeq} (NULL
     * sorts last via {@code COALESCE}). {@code archived} selects the default
     * (non-archived) or archived view.
     */
    @Query("""
            SELECT new com.nexachat.conversation.dto.InboxConversationRow(
                       c.id, c.type, c.title, c.avatarUrl, c.lastMessageId,
                       c.lastMessageSeq, c.createdAt, m.lastReadSeq,
                       m.muted, m.mutedUntil, m.archived, m.pinned, m.pinnedAt,
                       c.e2eeEnabled, m.joinedAt, c.disappearingSeconds,
                       c.wallpaperKey, c.wallpaperDim)
            FROM ConversationMember m JOIN m.conversation c
            WHERE m.user.id = :userId AND m.archived = :archived
            ORDER BY m.pinned DESC, COALESCE(c.lastMessageSeq, 0) DESC,
                     c.createdAt DESC, c.id ASC
            """)
    List<InboxConversationRow> findInboxConversations(@Param("userId") UUID userId,
                                                      @Param("archived") boolean archived);

    /** Caller-scoped inbox filtered to conversations carrying one of that caller's labels. */
    @Query("""
            SELECT new com.nexachat.conversation.dto.InboxConversationRow(
                       c.id, c.type, c.title, c.avatarUrl, c.lastMessageId,
                       c.lastMessageSeq, c.createdAt, m.lastReadSeq,
                       m.muted, m.mutedUntil, m.archived, m.pinned, m.pinnedAt,
                       c.e2eeEnabled, m.joinedAt, c.disappearingSeconds,
                       c.wallpaperKey, c.wallpaperDim)
            FROM ConversationMember m JOIN m.conversation c
            WHERE m.user.id = :userId AND m.archived = :archived
              AND EXISTS (SELECT a.id FROM ConversationLabelAssignment a
                          WHERE a.conversationId = c.id AND a.userId = :userId
                            AND a.labelId = :labelId)
            ORDER BY m.pinned DESC, COALESCE(c.lastMessageSeq, 0) DESC,
                     c.createdAt DESC, c.id ASC
            """)
    List<InboxConversationRow> findInboxConversationsByLabel(
            @Param("userId") UUID userId,
            @Param("archived") boolean archived,
            @Param("labelId") UUID labelId);

    /**
     * Keyset-paged inbox query with a unique final tie-breaker for stable
     * cursors. The cursor carries the pinned rank: when the cursor row was
     * pinned, every unpinned row follows it; when it was unpinned, only lower
     * activity rows follow. A unique id keeps the page boundary stable.
     */
    @Query("""
            SELECT new com.nexachat.conversation.dto.InboxConversationRow(
                       c.id, c.type, c.title, c.avatarUrl, c.lastMessageId,
                       c.lastMessageSeq, c.createdAt, m.lastReadSeq,
                       m.muted, m.mutedUntil, m.archived, m.pinned, m.pinnedAt,
                       c.e2eeEnabled, m.joinedAt, c.disappearingSeconds,
                       c.wallpaperKey, c.wallpaperDim)
            FROM ConversationMember m JOIN m.conversation c
            WHERE m.user.id = :userId
              AND m.archived = :archived
              AND (:cursorId IS NULL
                   OR (:cursorPinned = true AND m.pinned = false)
                   OR (m.pinned = :cursorPinned
                       AND (COALESCE(c.lastMessageSeq, 0) < :cursorSeq
                            OR (COALESCE(c.lastMessageSeq, 0) = :cursorSeq
                                AND c.createdAt < :cursorCreatedAt)
                            OR (COALESCE(c.lastMessageSeq, 0) = :cursorSeq
                                AND c.createdAt = :cursorCreatedAt
                                AND c.id > :cursorId))))
            ORDER BY m.pinned DESC, COALESCE(c.lastMessageSeq, 0) DESC,
                     c.createdAt DESC, c.id ASC
            """)
    List<InboxConversationRow> findInboxConversationsPage(
            @Param("userId") UUID userId,
            @Param("cursorPinned") Boolean cursorPinned,
            @Param("cursorSeq") Long cursorSeq,
            @Param("cursorCreatedAt") Instant cursorCreatedAt,
            @Param("cursorId") UUID cursorId,
            @Param("archived") boolean archived,
            Pageable pageable);

    /** Keyset-paged inbox variant that filters before applying the page limit. */
    @Query("""
            SELECT new com.nexachat.conversation.dto.InboxConversationRow(
                       c.id, c.type, c.title, c.avatarUrl, c.lastMessageId,
                       c.lastMessageSeq, c.createdAt, m.lastReadSeq,
                       m.muted, m.mutedUntil, m.archived, m.pinned, m.pinnedAt,
                       c.e2eeEnabled, m.joinedAt, c.disappearingSeconds,
                       c.wallpaperKey, c.wallpaperDim)
            FROM ConversationMember m JOIN m.conversation c
            WHERE m.user.id = :userId
              AND m.archived = :archived
              AND EXISTS (SELECT a.id FROM ConversationLabelAssignment a
                          WHERE a.conversationId = c.id AND a.userId = :userId
                            AND a.labelId = :labelId)
              AND (:cursorId IS NULL
                   OR (:cursorPinned = true AND m.pinned = false)
                   OR (m.pinned = :cursorPinned
                       AND (COALESCE(c.lastMessageSeq, 0) < :cursorSeq
                            OR (COALESCE(c.lastMessageSeq, 0) = :cursorSeq
                                AND c.createdAt < :cursorCreatedAt)
                            OR (COALESCE(c.lastMessageSeq, 0) = :cursorSeq
                                AND c.createdAt = :cursorCreatedAt
                                AND c.id > :cursorId))))
            ORDER BY m.pinned DESC, COALESCE(c.lastMessageSeq, 0) DESC,
                     c.createdAt DESC, c.id ASC
            """)
    List<InboxConversationRow> findInboxConversationsPageByLabel(
            @Param("userId") UUID userId,
            @Param("cursorPinned") Boolean cursorPinned,
            @Param("cursorSeq") Long cursorSeq,
            @Param("cursorCreatedAt") Instant cursorCreatedAt,
            @Param("cursorId") UUID cursorId,
            @Param("archived") boolean archived,
            @Param("labelId") UUID labelId,
            Pageable pageable);

    /** Batch member fetch for the inbox — one IN query, no N+1. */
    @Query("""
            SELECT new com.nexachat.conversation.dto.InboxMemberView(
                       m.conversation.id, u.id, u.displayName, u.avatarUrl, m.role,
                       m.lastReadSeq, m.lastDeliveredSeq, u.showSeen)
            FROM ConversationMember m JOIN m.user u
            WHERE m.conversation.id IN :conversationIds
            ORDER BY u.id
            """)
    List<InboxMemberView> findInboxMemberViews(@Param("conversationIds") Collection<UUID> conversationIds);

    /**
     * Unread counts for a set of the caller's conversations in one grouped
     * query: {@code COUNT(messages.seq > lastReadSeq AND NOT deleted)} per
     * conversation (watermark model, plan §9.3.4). Conversations with zero
     * unread simply return no row.
     *
     * <p>The {@code msg.createdAt >= m.joinedAt} predicate is the admission
     * invariant: a member admitted late never gets an unread badge for
     * messages sent before their admission — the same scope history and sync
     * apply. For original members (direct chats and group creators) the
     * predicate is a no-op because {@code joined_at} predates every message.
     */
    @Query("""
            SELECT new com.nexachat.conversation.dto.UnreadCountRow(
                       m.conversation.id, COUNT(msg))
            FROM ConversationMember m, Message msg
            WHERE m.user.id = :userId
              AND m.conversation.id IN :conversationIds
              AND msg.conversation.id = m.conversation.id
              AND msg.seq > m.lastReadSeq
              AND msg.deletedAt IS NULL
              AND (msg.expiresAt IS NULL OR msg.expiresAt > CURRENT_TIMESTAMP)
              AND (msg.peerSuppressed = false OR msg.sender.id = :userId)
              AND msg.createdAt >= m.joinedAt
            GROUP BY m.conversation.id
            """)
    List<UnreadCountRow> countUnreadByConversation(@Param("userId") UUID userId,
                                                   @Param("conversationIds") Collection<UUID> conversationIds);
}
