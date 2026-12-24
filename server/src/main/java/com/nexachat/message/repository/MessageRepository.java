package com.nexachat.message.repository;

import com.nexachat.message.dto.ConversationMaxSeq;
import com.nexachat.message.dto.ConversationSyncFence;
import com.nexachat.message.dto.MessageDeletionChange;
import com.nexachat.message.dto.MessageE2eeRow;
import com.nexachat.message.dto.MessageRow;
import com.nexachat.message.dto.MessageSearchProjection;
import com.nexachat.message.dto.ReplyRefRow;
import com.nexachat.message.dto.SyncFence;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.nexachat.message.entity.Message;
public interface MessageRepository extends JpaRepository<Message, UUID> {

    /** Whether the conversation holds encrypted rows of the given scheme. */
    boolean existsByConversation_IdAndEncryption(UUID conversationId, String encryption);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM Message m WHERE m.id = :messageId")
    Optional<Message> findByIdForUpdate(@Param("messageId") UUID messageId);

    /**
     * Read-only conversation discovery for lock ordering: a caller that must
     * lock the conversation before the message uses this projection first, so
     * the non-locking probe never leaves a managed {@link Message} behind.
     */
    @Query("SELECT m.conversation.id FROM Message m WHERE m.id = :messageId")
    Optional<UUID> findConversationIdById(@Param("messageId") UUID messageId);

    /** Serialize only identical sender/client keys before the conversation lock. */
    @Query(value = """
            WITH lock_acquired AS MATERIALIZED (
                SELECT pg_advisory_xact_lock(hashtextextended(
                    CAST(:senderId AS text) || ':' || CAST(:clientMessageId AS text), 0))
            )
            SELECT 1 FROM lock_acquired
            """, nativeQuery = true)
    Integer lockIdempotencyKey(@Param("senderId") UUID senderId,
                               @Param("clientMessageId") UUID clientMessageId);

    /** Latest caller-visible sequence within one conversation; zero when none is visible. */
    @Query("""
            SELECT COALESCE(MAX(m.seq), 0)
            FROM Message m
            WHERE m.conversation.id = :conversationId
              AND (m.peerSuppressed = false OR m.sender.id = :userId)
            """)
    long findMaxSeqByConversationId(@Param("conversationId") UUID conversationId,
                                    @Param("userId") UUID userId);

    /** Batched caller-visible latest sequence across multiple conversations in one query. */
    @Query("""
            SELECT new com.nexachat.message.dto.ConversationMaxSeq(
                       m.conversation.id, COALESCE(MAX(m.seq), 0L))
            FROM Message m
            WHERE m.conversation.id IN :conversationIds
              AND (m.peerSuppressed = false OR m.sender.id = :userId)
            GROUP BY m.conversation.id
            """)
    List<ConversationMaxSeq> findMaxSeqByConversationIds(@Param("conversationIds") Collection<UUID> conversationIds,
                                                         @Param("userId") UUID userId);

    /**
     * Batched probe for conversations with edited ({@code kind='E'}) or
     * soft-deleted ({@code kind='D'}) caller-visible messages strictly after
     * {@code since}. Uses the partial {@code idx_messages_conv_edited} and
     * {@code idx_messages_conv_deleted} indexes in a single round trip so
     * multi-conversation V1 delta syncs skip unchanged conversations.
     */
    @Query(value = """
            SELECT DISTINCT m.conversation_id AS "conversationId", 'E' AS kind
            FROM messages m
            WHERE m.conversation_id IN :conversationIds
              AND m.edited_at > :since
              AND m.deleted_at IS NULL
              AND (m.expires_at IS NULL OR m.expires_at > CURRENT_TIMESTAMP)
              AND (m.peer_suppressed = false OR m.sender_id = :userId)
              AND EXISTS (SELECT 1 FROM conversation_members member
                          WHERE member.conversation_id = m.conversation_id
                            AND member.user_id = :userId
                            AND m.created_at >= member.joined_at)
            UNION
            SELECT DISTINCT m.conversation_id AS "conversationId", 'D' AS kind
            FROM messages m
            WHERE m.conversation_id IN :conversationIds
              AND m.deleted_at > :since
              AND (m.peer_suppressed = false OR m.sender_id = :userId)
              AND EXISTS (SELECT 1 FROM conversation_members member
                          WHERE member.conversation_id = m.conversation_id
                            AND member.user_id = :userId
                            AND m.created_at >= member.joined_at)
            """, nativeQuery = true)
    List<Object[]> findConversationIdsWithMutationsSince(@Param("userId") UUID userId,
                                                         @Param("conversationIds") Collection<UUID> conversationIds,
                                                         @Param("since") Instant since);

    /**
     * Native send insert. The caller holds the idempotency advisory key and
     * conversation row lock; the unique constraint remains the final guard
     * against writers that do not use this path.
     *
     * <p>Nullable parameters are CAST so PostgreSQL can type the bind values
     * when they arrive as NULL (an uncast {@code ?} of unknown type is rejected
     * by the server for native queries).
     *
     * @return 1 when the row was inserted, 0 on a dedup hit
     */
    @Modifying
    @Query(value = """
            INSERT INTO messages
                (conversation_id, sender_id, client_message_id, type, content, reply_to_id, peer_suppressed,
                 change_version, created_at, expires_at)
            SELECT :conversationId, :senderId, :clientMessageId, :type,
                   CAST(:content AS text), CAST(:replyToId AS uuid), :peerSuppressed,
                   c.change_version, s.stamp,
                   CASE WHEN c.disappearing_seconds > 0 AND :type <> 'SYSTEM'
                        THEN s.stamp + c.disappearing_seconds * INTERVAL '1 second' END
            FROM conversations c CROSS JOIN (SELECT clock_timestamp() AS stamp) s
            WHERE c.id = :conversationId
            ON CONFLICT (sender_id, client_message_id) DO NOTHING
            """, nativeQuery = true)
    int insertIgnoringDuplicateKey(@Param("conversationId") UUID conversationId,
                                   @Param("senderId") UUID senderId,
                                   @Param("clientMessageId") UUID clientMessageId,
                                   @Param("type") String type,
                                   @Param("content") String content,
                                   @Param("replyToId") UUID replyToId,
                                   @Param("peerSuppressed") boolean peerSuppressed);

    @Modifying
    @Query(value = """
            INSERT INTO messages
                (conversation_id, sender_id, client_message_id, type, content, reply_to_id, mention_all,
                 peer_suppressed, change_version, created_at, expires_at)
            SELECT :conversationId, :senderId, :clientMessageId, :type,
                   CAST(:content AS text), CAST(:replyToId AS uuid), :mentionAll, :peerSuppressed,
                   c.change_version, s.stamp,
                   CASE WHEN c.disappearing_seconds > 0 AND :type <> 'SYSTEM'
                        THEN s.stamp + c.disappearing_seconds * INTERVAL '1 second' END
            FROM conversations c CROSS JOIN (SELECT clock_timestamp() AS stamp) s
            WHERE c.id = :conversationId
            ON CONFLICT (sender_id, client_message_id) DO NOTHING
            """, nativeQuery = true)
    int insertIgnoringDuplicateKeyWithMentionAll(@Param("conversationId") UUID conversationId,
                                                 @Param("senderId") UUID senderId,
                                                 @Param("clientMessageId") UUID clientMessageId,
                                                 @Param("type") String type,
                                                 @Param("content") String content,
                                                 @Param("replyToId") UUID replyToId,
                                                 @Param("mentionAll") boolean mentionAll,
                                                 @Param("peerSuppressed") boolean peerSuppressed);

    /** Same idempotent insert carrying the E2EE envelope array as JSONB. */
    @Modifying
    @Query(value = """
            INSERT INTO messages
                (conversation_id, sender_id, client_message_id, type, content, reply_to_id,
                 peer_suppressed, encryption, e2ee_envelopes, change_version, created_at, expires_at)
            SELECT :conversationId, :senderId, :clientMessageId, :type,
                   CAST(:content AS text), CAST(:replyToId AS uuid), :peerSuppressed,
                   CAST(:encryption AS varchar), CAST(:envelopes AS jsonb),
                   c.change_version, s.stamp,
                   CASE WHEN c.disappearing_seconds > 0 AND :type <> 'SYSTEM'
                        THEN s.stamp + c.disappearing_seconds * INTERVAL '1 second' END
            FROM conversations c CROSS JOIN (SELECT clock_timestamp() AS stamp) s
            WHERE c.id = :conversationId
            ON CONFLICT (sender_id, client_message_id) DO NOTHING
            """, nativeQuery = true)
    int insertEncryptedIgnoringDuplicateKey(@Param("conversationId") UUID conversationId,
                                            @Param("senderId") UUID senderId,
                                            @Param("clientMessageId") UUID clientMessageId,
                                            @Param("type") String type,
                                            @Param("content") String content,
                                            @Param("replyToId") UUID replyToId,
                                            @Param("encryption") String encryption,
                                            @Param("envelopes") String envelopes,
                                            @Param("peerSuppressed") boolean peerSuppressed);

    /**
     * Suppression probe for the per-recipient outbound gate: the sender id of
     * a message whose {@code peer_suppressed} flag is set — the only durable
     * answer to "must this frame stay hidden from everyone but the sender".
     */
    @Query("SELECT m.sender.id FROM Message m WHERE m.id = :messageId AND m.peerSuppressed = true")
    Optional<UUID> findPeerSuppressedSenderId(@Param("messageId") UUID messageId);

    /**
     * Projection read-back after insert-or-skip: fetches the stored row plus
     * the sender's display name in one query (no lazy loading).
     */
    @Query("""
            SELECT new com.nexachat.message.dto.MessageRow(
                       m.id, m.conversation.id, m.seq, u.id, u.displayName, m.type,
                       m.content, m.clientMessageId, r.id, m.createdAt, m.editedAt, m.deletedAt,
                       m.mentionAll, m.changeVersion, m.conversation.syncGeneration, m.expiresAt)
            FROM Message m JOIN m.sender u LEFT JOIN m.replyTo r
            WHERE m.sender.id = :senderId AND m.clientMessageId = :clientMessageId
            """)
    Optional<MessageRow> findRowBySenderAndClientMessageId(@Param("senderId") UUID senderId,
                                                           @Param("clientMessageId") UUID clientMessageId);

    @Query("""
            SELECT new com.nexachat.message.dto.MessageRow(
                       m.id, m.conversation.id, m.seq, u.id, u.displayName, m.type,
                       m.content, m.clientMessageId, r.id, m.createdAt, m.editedAt, m.deletedAt,
                       m.mentionAll, m.changeVersion, m.conversation.syncGeneration, m.expiresAt)
            FROM Message m JOIN m.sender u LEFT JOIN m.replyTo r
            WHERE m.id = :messageId
            """)
    Optional<MessageRow> findRowById(@Param("messageId") UUID messageId);

    /**
     * Cursor page (plan §10.3): newest-first via the
     * {@code idx_msg_conv_seq (conversation_id, seq DESC)} index;
     * {@code beforeSeq} is exclusive so pages never overlap. Callers pass a
     * {@code limit + 1} page size to detect {@code hasMore} without a count query.
     */
    @Query("""
            SELECT new com.nexachat.message.dto.MessageRow(
                       m.id, m.conversation.id, m.seq, u.id, u.displayName, m.type,
                       m.content, m.clientMessageId, r.id, m.createdAt, m.editedAt, m.deletedAt,
                       m.mentionAll, m.changeVersion, m.conversation.syncGeneration, m.expiresAt)
            FROM Message m JOIN m.sender u LEFT JOIN m.replyTo r
            WHERE m.conversation.id = :conversationId
              AND (:beforeSeq IS NULL OR m.seq < :beforeSeq)
              AND (m.deletedAt IS NOT NULL OR m.expiresAt IS NULL OR m.expiresAt > CURRENT_TIMESTAMP)
              AND (m.peerSuppressed = false OR m.sender.id = :userId)
              AND EXISTS (SELECT 1 FROM ConversationMember member
                          WHERE member.conversation.id = m.conversation.id AND member.user.id = :userId
                            AND m.createdAt >= member.joinedAt)
            ORDER BY m.seq DESC
            """)
    List<MessageRow> findPageRows(@Param("userId") UUID userId,
                                  @Param("conversationId") UUID conversationId,
                                  @Param("beforeSeq") Long beforeSeq,
                                  Pageable pageable);

    /** Sync cursors are positions, never authority to read a previous membership epoch. */
    @Query("""
            SELECT new com.nexachat.message.dto.MessageRow(
                       m.id, m.conversation.id, m.seq, u.id, u.displayName, m.type,
                       m.content, m.clientMessageId, r.id, m.createdAt, m.editedAt, m.deletedAt,
                       m.mentionAll, m.changeVersion, m.conversation.syncGeneration, m.expiresAt)
            FROM Message m JOIN m.sender u LEFT JOIN m.replyTo r
            WHERE m.conversation.id = :conversationId AND m.seq > :afterSeq
              AND (m.deletedAt IS NOT NULL OR m.expiresAt IS NULL OR m.expiresAt > CURRENT_TIMESTAMP)
              AND (m.peerSuppressed = false OR m.sender.id = :userId)
              AND EXISTS (SELECT 1 FROM ConversationMember member
                          WHERE member.conversation.id = m.conversation.id AND member.user.id = :userId
                            AND m.createdAt >= member.joinedAt)
            ORDER BY m.seq ASC
            """)
    List<MessageRow> findSyncRowsAfter(@Param("userId") UUID userId,
                                       @Param("conversationId") UUID conversationId,
                                       @Param("afterSeq") long afterSeq, Pageable pageable);

    @Query("""
            SELECT new com.nexachat.message.dto.MessageRow(
                       m.id, m.conversation.id, m.seq, u.id, u.displayName, m.type,
                       m.content, m.clientMessageId, r.id, m.createdAt, m.editedAt, m.deletedAt,
                       m.mentionAll, m.changeVersion, m.conversation.syncGeneration, m.expiresAt)
            FROM Message m JOIN m.sender u LEFT JOIN m.replyTo r
            WHERE m.conversation.id = :conversationId
              AND m.changeVersion > :changeCursor AND m.changeVersion <= :changeUpperBound
              AND (m.deletedAt IS NOT NULL OR m.expiresAt IS NULL OR m.expiresAt > CURRENT_TIMESTAMP)
              AND (m.peerSuppressed = false OR m.sender.id = :userId)
              AND EXISTS (SELECT 1 FROM ConversationMember member
                          WHERE member.conversation.id = m.conversation.id AND member.user.id = :userId
                            AND m.createdAt >= member.joinedAt)
            ORDER BY m.changeVersion ASC, m.id ASC
            """)
    List<MessageRow> findSyncChangesBetween(@Param("userId") UUID userId,
                                            @Param("conversationId") UUID conversationId,
                                            @Param("changeCursor") long changeCursor,
                                            @Param("changeUpperBound") long changeUpperBound, Pageable pageable);

    /**
     * Legacy edit pagination carries every boundary timestamp tie and one
     * later witness. Select only identities first, then project message
     * payloads for that bounded set within the same PostgreSQL snapshot.
     */
    @Query(value = """
            WITH eligible AS NOT MATERIALIZED (
                SELECT m.id, m.edited_at
                FROM messages m
                WHERE m.conversation_id = :conversationId
                  AND m.seq <= :lastSeq
                  AND m.edited_at > :since AND m.deleted_at IS NULL
                  AND (m.expires_at IS NULL OR m.expires_at > CURRENT_TIMESTAMP)
                  AND (m.peer_suppressed = false OR m.sender_id = :userId)
                  AND EXISTS (SELECT 1 FROM conversation_members member
                              WHERE member.conversation_id = m.conversation_id
                                AND member.user_id = :userId
                                AND m.created_at >= member.joined_at)
            ), page AS MATERIALIZED (
                SELECT id, edited_at FROM eligible
                ORDER BY edited_at
                FETCH FIRST (:limit) ROWS WITH TIES
            ), next_change AS (
                SELECT id, edited_at FROM eligible
                WHERE edited_at > (SELECT MAX(edited_at) FROM page)
                ORDER BY edited_at, id
                LIMIT 1
            )
            SELECT m.id AS id, m.conversation_id AS "conversationId", m.seq AS seq,
                   m.sender_id AS "senderId", u.display_name AS "senderDisplayName",
                   m.type AS type, m.content AS content,
                   m.client_message_id AS "clientMessageId", reply.id AS "replyToId",
                   m.created_at AS "createdAt", m.edited_at AS "editedAt",
                   m.deleted_at AS "deletedAt", m.mention_all AS "mentionAll",
                   m.change_version AS "changeVersion", c.sync_generation AS generation,
                   m.expires_at AS "expiresAt"
            FROM (
                SELECT id, edited_at FROM page
                UNION ALL
                SELECT id, edited_at FROM next_change
            ) edit_page
            JOIN messages m ON m.id = edit_page.id
            JOIN conversations c ON c.id = m.conversation_id
            JOIN users u ON u.id = m.sender_id
            LEFT JOIN messages reply ON reply.id = m.reply_to_id
            ORDER BY edit_page.edited_at, m.id
            """, nativeQuery = true)
    List<MessageSearchProjection> findSyncEditedRowsPage(@Param("userId") UUID userId,
                                                        @Param("conversationId") UUID conversationId,
                                                        @Param("lastSeq") long lastSeq,
                                                        @Param("since") Instant since,
                                                        @Param("limit") int limit);

    /**
     * Legacy recalls use a timestamp cursor: every tie at the page boundary
     * must be returned, plus one later witness to distinguish a full tie from
     * a truncated stream. Both reads share one PostgreSQL statement snapshot.
     */
    @Query(value = """
            WITH eligible AS NOT MATERIALIZED (
                SELECT m.id, m.deleted_at
                FROM messages m
                WHERE m.conversation_id = :conversationId
                  AND m.seq <= :lastSeq
                  AND m.deleted_at > :since
                  AND (m.peer_suppressed = false OR m.sender_id = :userId)
                  AND EXISTS (SELECT 1 FROM conversation_members member
                              WHERE member.conversation_id = m.conversation_id
                                AND member.user_id = :userId
                                AND m.created_at >= member.joined_at)
            ), page AS MATERIALIZED (
                SELECT id, deleted_at FROM eligible
                ORDER BY deleted_at
                FETCH FIRST (:limit) ROWS WITH TIES
            ), next_change AS (
                SELECT id, deleted_at FROM eligible
                WHERE deleted_at > (SELECT MAX(deleted_at) FROM page)
                ORDER BY deleted_at, id
                LIMIT 1
            )
            SELECT id AS "messageId", deleted_at AS "deletedAt"
            FROM (
                SELECT id, deleted_at FROM page
                UNION ALL
                SELECT id, deleted_at FROM next_change
            ) recall_page
            ORDER BY deleted_at, id
            """, nativeQuery = true)
    List<MessageDeletionChange> findSyncDeletedChangesPage(@Param("userId") UUID userId,
                                                             @Param("conversationId") UUID conversationId,
                                                             @Param("lastSeq") long lastSeq,
                                                             @Param("since") Instant since,
                                                             @Param("limit") int limit);

    /** Capture H/G and maxSeq from the same snapshot that proves current membership. */
    @Query("""
            SELECT new com.nexachat.message.dto.SyncFence(
                       c.changeVersion, c.syncGeneration,
                       COALESCE((SELECT MAX(m.seq) FROM Message m
                           WHERE m.conversation.id = c.id
                             AND (m.peerSuppressed = false OR m.sender.id = :userId)), 0L))
            FROM Conversation c, ConversationMember member
            WHERE c.id = :conversationId
              AND member.conversation.id = c.id
              AND member.user.id = :userId
            """)
    Optional<SyncFence> findSyncFence(@Param("userId") UUID userId,
                                      @Param("conversationId") UUID conversationId);

    /** Batched V2 fence snapshots for multiple conversations in one query. */
    @Query("""
            SELECT new com.nexachat.message.dto.ConversationSyncFence(
                       c.id, c.changeVersion, c.syncGeneration,
                       COALESCE((SELECT MAX(m.seq) FROM Message m
                           WHERE m.conversation.id = c.id
                             AND (m.peerSuppressed = false OR m.sender.id = :userId)), 0L))
            FROM Conversation c, ConversationMember member
            WHERE c.id IN :conversationIds
              AND member.conversation.id = c.id
              AND member.user.id = :userId
            """)
    List<ConversationSyncFence> findSyncFences(@Param("userId") UUID userId,
                                               @Param("conversationIds") Collection<UUID> conversationIds);

    /**
     * Conversation-scoped literal substring search, ordered through
     * idx_msg_conv_seq. The {@code f_unaccent} wrapper is the IMMUTABLE form
     * the trigram index is built on — calling the STABLE {@code unaccent}
     * directly would make the index unusable for this predicate.
     */
    @Query(value = """
            SELECT m.id AS id, m.conversation_id AS "conversationId", m.seq AS seq,
                   m.sender_id AS "senderId", u.display_name AS "senderDisplayName",
                   m.type AS type, m.content AS content,
                   m.client_message_id AS "clientMessageId", reply.id AS "replyToId",
                   m.created_at AS "createdAt", m.edited_at AS "editedAt",
                   m.deleted_at AS "deletedAt", m.mention_all AS "mentionAll",
                   m.change_version AS "changeVersion", c.sync_generation AS generation,
                   m.expires_at AS "expiresAt"
            FROM messages m
            JOIN conversations c ON c.id = m.conversation_id
            JOIN users u ON u.id = m.sender_id
            LEFT JOIN messages reply ON reply.id = m.reply_to_id
            WHERE m.conversation_id = :conversationId
              AND m.type = 'TEXT'
              AND m.deleted_at IS NULL
              AND m.encryption IS NULL
              AND (m.expires_at IS NULL OR m.expires_at > now())
              AND (m.peer_suppressed = false OR m.sender_id = :userId)
              AND (:beforeSeq IS NULL OR m.seq < :beforeSeq)
              AND EXISTS (SELECT 1 FROM conversation_members cm
                          WHERE cm.conversation_id = m.conversation_id AND cm.user_id = :userId
                            AND m.created_at >= cm.joined_at)
              AND public.f_unaccent(m.content) ILIKE public.f_unaccent(:pattern) ESCAPE chr(92)
            ORDER BY m.seq DESC
            """, nativeQuery = true)
    List<MessageSearchProjection> searchTextRows(@Param("userId") UUID userId,
                                                 @Param("conversationId") UUID conversationId,
                                                 @Param("pattern") String pattern,
                                                 @Param("beforeSeq") Long beforeSeq,
                                                 Pageable pageable);

    /** Batch projection fetch for inbox {@code lastMessage} hydration — one IN query. */
    @Query("""
            SELECT new com.nexachat.message.dto.MessageRow(
                       m.id, m.conversation.id, m.seq, u.id, u.displayName, m.type,
                       m.content, m.clientMessageId, r.id, m.createdAt, m.editedAt, m.deletedAt,
                       m.mentionAll, m.changeVersion, m.conversation.syncGeneration, m.expiresAt)
            FROM Message m JOIN m.sender u LEFT JOIN m.replyTo r
            WHERE m.id IN :ids
            """)
    List<MessageRow> findRowsByIdIn(@Param("ids") Collection<UUID> ids);

    /**
     * Starred-list hydration (V38): one IN query over the viewer's starred
     * ids, filtered by the same read boundary as history — peer-suppressed
     * rows only reach their sender, expired rows hide until the purge turns
     * them into tombstones, and a conversation the viewer left stops
     * surfacing its starred rows.
     */
    @Query("""
            SELECT new com.nexachat.message.dto.MessageRow(
                       m.id, m.conversation.id, m.seq, u.id, u.displayName, m.type,
                       m.content, m.clientMessageId, r.id, m.createdAt, m.editedAt, m.deletedAt,
                       m.mentionAll, m.changeVersion, m.conversation.syncGeneration, m.expiresAt)
            FROM Message m JOIN m.sender u LEFT JOIN m.replyTo r
            WHERE m.id IN :ids
              AND (m.deletedAt IS NOT NULL OR m.expiresAt IS NULL OR m.expiresAt > CURRENT_TIMESTAMP)
              AND (m.peerSuppressed = false OR m.sender.id = :userId)
              AND EXISTS (SELECT 1 FROM ConversationMember member
                          WHERE member.conversation.id = m.conversation.id
                            AND member.user.id = :userId
                            AND member.joinedAt <= m.createdAt)
            """)
    List<MessageRow> findStarredRowsByIdIn(@Param("ids") Collection<UUID> ids,
                                           @Param("userId") UUID userId);

    /** Batch encryption sidecar for {@code MessageResponse} hydration. */
    @Query("""
            SELECT new com.nexachat.message.dto.MessageE2eeRow(
                       m.id, m.encryption, m.e2eeEnvelopes)
            FROM Message m
            WHERE m.id IN :ids AND m.encryption IS NOT NULL
            """)
    List<MessageE2eeRow> findE2eeByIdIn(@Param("ids") Collection<UUID> ids);

    /** Inbox only needs the encryption flag, not the raw envelope payload. */
    @Query("SELECT m.id FROM Message m WHERE m.id IN :ids AND m.encryption IS NOT NULL")
    Set<UUID> findEncryptedIdsByIdIn(@Param("ids") Collection<UUID> ids);

    /**
     * Batch reply-target fetch for shared realtime frames — deliberately
     * viewer-blind. A broadcast {@code MessageResponse} cannot carry one
     * admission answer for every member; the outbound membership interceptor
     * and the inbox fan-out strip {@code replyTo} per recipient against this
     * {@code createdAt}, so the event payload must hydrate the full ref.
     * REST/read-model callers use {@link #findAdmittedReplyRefsByIdIn}.
     */
    @Query("""
            SELECT new com.nexachat.message.dto.ReplyRefRow(
                       m.id, u.id, u.displayName, m.type, m.content, m.deletedAt, m.createdAt,
                       m.encryption, m.expiresAt)
            FROM Message m JOIN m.sender u
            WHERE m.id IN :ids
            """)
    List<ReplyRefRow> findReplyRefsByIdIn(@Param("ids") Collection<UUID> ids);

    /**
     * Batch reply-target fetch for the {@code replyTo} preview (phase-10):
     * one IN query hydrates every {@code replyToId} on a message page — same
     * projection discipline as the {@link MessageRow} queries.
     *
     * <p>Admission invariant: a target the viewer was not a member for when it
     * was sent does not exist for them, exactly as the realtime fan-out strips
     * the quote for recipients outside the quoted message's window — every
     * read model scopes refs the same way history scopes messages.
     */
    @Query("""
            SELECT new com.nexachat.message.dto.ReplyRefRow(
                       m.id, u.id, u.displayName, m.type, m.content, m.deletedAt, m.createdAt,
                       m.encryption, m.expiresAt)
            FROM Message m JOIN m.sender u
            WHERE m.id IN :ids
              AND (m.peerSuppressed = false OR m.sender.id = :userId)
              AND EXISTS (SELECT 1 FROM ConversationMember member
                          WHERE member.conversation.id = m.conversation.id AND member.user.id = :userId
                            AND m.createdAt >= member.joinedAt)
            """)
    List<ReplyRefRow> findAdmittedReplyRefsByIdIn(@Param("userId") UUID userId,
                                                @Param("ids") Collection<UUID> ids);

    /** Rows by id, limited to messages the viewer was a member for (pins, previews). */
    @Query("""
            SELECT new com.nexachat.message.dto.MessageRow(
                       m.id, m.conversation.id, m.seq, u.id, u.displayName, m.type,
                       m.content, m.clientMessageId, r.id, m.createdAt, m.editedAt, m.deletedAt,
                       m.mentionAll, m.changeVersion, m.conversation.syncGeneration, m.expiresAt)
            FROM Message m JOIN m.sender u LEFT JOIN m.replyTo r
            WHERE m.id IN :ids
              AND (m.deletedAt IS NOT NULL OR m.expiresAt IS NULL OR m.expiresAt > CURRENT_TIMESTAMP)
              AND (m.peerSuppressed = false OR m.sender.id = :userId)
              AND EXISTS (SELECT 1 FROM ConversationMember member
                          WHERE member.conversation.id = m.conversation.id AND member.user.id = :userId
                            AND m.createdAt >= member.joinedAt)
            """)
    List<MessageRow> findAdmittedRowsByIdIn(@Param("userId") UUID userId, @Param("ids") Collection<UUID> ids);

    /**
     * Disappearing-message purge scan: live rows past their expiry instant,
     * oldest first, bounded by the caller's page size. The purge job re-locks
     * each row inside its own transaction, so this read needs no lock clause.
     */
    @Query("""
            SELECT m.id FROM Message m
            WHERE m.expiresAt IS NOT NULL AND m.expiresAt <= :now AND m.deletedAt IS NULL
            ORDER BY m.expiresAt ASC, m.id ASC
            """)
    List<UUID> findExpiredIds(@Param("now") Instant now, Pageable pageable);
}
