package com.nexachat.message.repository;

import com.nexachat.message.dto.ReactionEventId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import com.nexachat.message.entity.ReactionEvent;
public interface ReactionEventRepository extends JpaRepository<ReactionEvent, Long> {

    /**
     * Serializes reaction-event inserts and delta reads for one conversation.
     * The transaction-scoped key ensures event ids are allocated only after
     * the preceding holder commits or rolls back.
     */
    @Query(value = """
            WITH lock_acquired AS MATERIALIZED (
                SELECT pg_advisory_xact_lock(hashtextextended(CAST(:conversationId AS text), 0))
            )
            SELECT 1 FROM lock_acquired
            """, nativeQuery = true)
    Integer lockConversationEvents(@Param("conversationId") UUID conversationId);

    /**
     * Serializes reaction-event delta reads across multiple conversations in
     * one round trip. Acquiring locks in PostgreSQL UUID order matches the
     * canonical lock order used by multi-conversation sync callers.
     */
    @Query(value = """
            WITH locked AS MATERIALIZED (
                SELECT pg_advisory_xact_lock(hashtextextended(CAST(c.id AS text), 0))
                FROM (SELECT id FROM conversations WHERE id IN :conversationIds ORDER BY id) c
            )
            SELECT COUNT(*) FROM locked
            """, nativeQuery = true)
    Integer lockConversationEventsBatch(@Param("conversationIds") Collection<UUID> conversationIds);

    /**
     * Batched probe for conversations that have at least one caller-visible
     * reaction event strictly after {@code since}. Multi-conversation syncs
     * call this after acquiring conversation reaction locks so unchanged
     * conversations skip per-conversation event scans.
     */
    @Query(value = """
            SELECT DISTINCT event.conversation_id
            FROM reaction_events event
            JOIN conversation_members member ON member.conversation_id = event.conversation_id
                                              AND member.user_id = :userId
            JOIN messages message ON message.id = event.message_id
            WHERE event.conversation_id IN :conversationIds
              AND event.created_at > :since
              AND event.created_at >= member.joined_at
              AND message.created_at >= member.joined_at
              AND (message.peer_suppressed = false OR message.sender_id = :userId)
            """, nativeQuery = true)
    Set<UUID> findConversationIdsWithEventsSince(@Param("userId") UUID userId,
                                                 @Param("conversationIds") Collection<UUID> conversationIds,
                                                 @Param("since") Instant since);

    /**
     * Append one reaction change. {@code clock_timestamp()} is evaluated
     * after the conversation lock is acquired, rather than at transaction start.
     *
     * @return 1 when the row was inserted
     */
    @Modifying
    @Query(value = """
            INSERT INTO reaction_events (conversation_id, message_id, user_id, emoji, action, created_at)
            VALUES (:conversationId, :messageId, :userId, :emoji, :action, clock_timestamp())
            """, nativeQuery = true)
    int insert(@Param("conversationId") UUID conversationId,
               @Param("messageId") UUID messageId,
               @Param("userId") UUID userId,
               @Param("emoji") String emoji,
               @Param("action") String action);

    /**
     * Apply current membership to both event and target before the cursor
     * lookahead/limit. A peer-suppressed message is invisible to everyone but
     * its sender, so its reaction events must not leak to the blocked peer
     * through the sync feed either: the viewer sees events on suppressed
     * rows only when the viewer is the sender.
     */
    @Query(value = """
            SELECT event.id, event.message_id AS "messageId"
            FROM reaction_events event
            JOIN conversation_members member ON member.conversation_id=event.conversation_id
                                              AND member.user_id=:userId
            JOIN messages message ON message.id=event.message_id
            WHERE event.conversation_id=:conversationId
              AND event.created_at >= member.joined_at AND message.created_at >= member.joined_at
              AND (message.peer_suppressed = false OR message.sender_id = :userId)
              AND (CAST(:cursor AS bigint) IS NOT NULL OR event.created_at > :since)
              AND event.id > COALESCE(CAST(:cursor AS bigint),0)
            ORDER BY event.id ASC
            LIMIT :limit
            """, nativeQuery = true)
    List<ReactionEventId> findSyncEventIdsSince(@Param("userId") UUID userId,
                                                @Param("conversationId") UUID conversationId,
                                                @Param("since") Instant since,
                                                @Param("cursor") Long cursor, @Param("limit") int limit);
}
