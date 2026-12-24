package com.nexachat.message.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.UUID;
import com.nexachat.message.entity.PinnedMessage;
import com.nexachat.message.entity.PinnedMessageId;
public interface PinnedMessageRepository extends JpaRepository<PinnedMessage, PinnedMessageId> {

    /**
     * Race-safe pin write: re-pinning an already-pinned (conversation,
     * message) pair conflicts on the composite PK and inserts nothing — the
     * same {@code ON CONFLICT DO NOTHING} discipline as the message-send path.
     *
     * @return 1 when the pin was created, 0 when it already existed
     */
    @Modifying
    @Query(value = """
            INSERT INTO pinned_messages (conversation_id, message_id, pinned_by)
            VALUES (:conversationId, :messageId, :pinnedBy)
            ON CONFLICT DO NOTHING
            """, nativeQuery = true)
    int insertIgnoringConflict(@Param("conversationId") UUID conversationId,
                               @Param("messageId") UUID messageId,
                               @Param("pinnedBy") UUID pinnedBy);

    /**
     * Unpin: removes exactly the (conversation, message) pin row.
     *
     * @return 1 when a pin was removed, 0 when the message was not pinned
     */
    @Modifying
    @Query("""
            DELETE FROM PinnedMessage p
            WHERE p.conversation.id = :conversationId AND p.message.id = :messageId
            """)
    int deleteOne(@Param("conversationId") UUID conversationId,
                  @Param("messageId") UUID messageId);

    /** {@code true} when the message is already pinned in this conversation. */
    boolean existsByConversation_IdAndMessage_Id(UUID conversationId, UUID messageId);

    /** Pin count for the ≤ 3 ceiling — read under the conversation row lock. */
    long countByConversation_Id(UUID conversationId);

    /**
     * Pins the {@code viewerId} can actually see: every pin whose message is
     * not peer-suppressed, plus suppressed messages the viewer authored. This
     * is the count the ≤ 3 ceiling is enforced against for a normal pin, so a
     * silently blocked peer's suppressed pins never consume the victim's budget.
     */
    @Query(value = """
            SELECT COUNT(*) FROM pinned_messages p
            JOIN messages m ON m.id = p.message_id
            WHERE p.conversation_id = :conversationId
              AND (m.peer_suppressed = false OR m.sender_id = :viewerId)
            """, nativeQuery = true)
    long countVisibleByConversation(@Param("conversationId") UUID conversationId,
                                     @Param("viewerId") UUID viewerId);

    /**
     * Pins on peer-suppressed messages in the conversation. Enforced against
     * the same ≤ 3 ceiling when the pinner is the suppressed sender, so the
     * sender cannot either stockpile hidden pins (silent-block opacity is
     * preserved — the victim never sees them — but the budget stays bounded).
     */
    @Query(value = """
            SELECT COUNT(*) FROM pinned_messages p
            JOIN messages m ON m.id = p.message_id
            WHERE p.conversation_id = :conversationId
              AND m.peer_suppressed = true
            """, nativeQuery = true)
    long countSuppressedByConversation(@Param("conversationId") UUID conversationId);

    @Modifying
    @Query(value = """
            DELETE FROM pinned_messages p
            USING messages m
            WHERE p.message_id = m.id
              AND p.conversation_id = :conversationId
              AND (m.deleted_at IS NOT NULL
                   OR (m.expires_at IS NOT NULL AND m.expires_at <= :now))
            """, nativeQuery = true)
    int deleteExpiredForConversation(@Param("conversationId") UUID conversationId,
                                     @Param("now") java.time.Instant now);

    /** Pinned-list read for {@code GET /conversations/{id}/pins}, newest pin first. */
    List<PinnedMessage> findByConversation_IdOrderByPinnedAtDesc(UUID conversationId);
}
