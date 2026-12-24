package com.nexachat.conversation.repository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.conversation.entity.ConversationMember;
import com.nexachat.conversation.entity.ConversationMemberId;
/**
 * Pin-only membership access. Keep both pin columns in the same statement
 * without flushing a stale membership snapshot over read/delivery receipts.
 */
public interface ConversationPinWriteRepository
        extends Repository<ConversationMember, ConversationMemberId> {

    /** Scalar read of current database state after the caller's user lock. */
    @Query("""
            SELECT m.pinned FROM ConversationMember m
            WHERE m.conversation.id = :conversationId AND m.user.id = :userId
            """)
    Optional<Boolean> findPinned(@Param("conversationId") UUID conversationId,
                                 @Param("userId") UUID userId);

    /** Updates exactly the paired pin columns; returns zero if membership vanished. */
    @Modifying
    @Query("""
            UPDATE ConversationMember m
            SET m.pinned = :pinned, m.pinnedAt = :pinnedAt
            WHERE m.conversation.id = :conversationId AND m.user.id = :userId
            """)
    int updatePin(@Param("conversationId") UUID conversationId,
                  @Param("userId") UUID userId,
                  @Param("pinned") boolean pinned,
                  @Param("pinnedAt") Instant pinnedAt);
}
