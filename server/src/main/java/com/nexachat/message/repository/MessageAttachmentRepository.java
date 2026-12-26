package com.nexachat.message.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.nexachat.message.entity.MessageAttachment;
public interface MessageAttachmentRepository extends JpaRepository<MessageAttachment, UUID> {

    /**
     * Acquires attachment claims in a stable order so concurrent sends cannot
     * both validate and bind the same upload.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT attachment FROM MessageAttachment attachment "
            + "WHERE attachment.id IN :ids ORDER BY attachment.id")
    List<MessageAttachment> findAllByIdForUpdateOrderById(@Param("ids") Collection<UUID> ids);

    /** Batch fetch for a page of messages — avoids the per-message N+1. */
    List<MessageAttachment> findByMessage_IdIn(Collection<UUID> messageIds);

    /**
     * Lookup by the UNIQUE {@code storage_key} — the authZ join for the raw
     * {@code /api/v1/files/**} serving path: a hit means the key is a message
     * attachment and the caller must pass the owner/member rule; a miss means
     * a profile-public file (e.g. avatar) with no membership concept.
     */
    Optional<MessageAttachment> findByStorageKey(String storageKey);

    /**
     * One-query authZ + serving projection for the raw {@code /api/v1/files/**}
     * path: joins the bound message (nullable — unbound uploads stay owner-only)
     * so the deleted/expired/peer-suppressed/conversation checks and the
     * response metadata (id, createdAt, mimeType, sizeBytes) never need a
     * second lookup or lazy initialization.
     */
    @Query("""
            SELECT new com.nexachat.message.dto.AttachmentServingRow(
                a.id, a.owner.id, a.storageKey, a.createdAt, a.mimeType, a.sizeBytes,
                m.id, m.createdAt, m.deletedAt, m.expiresAt, m.peerSuppressed, m.conversation.id)
            FROM MessageAttachment a
            LEFT JOIN a.message m
            WHERE a.storageKey = :storageKey
            """)
    Optional<com.nexachat.message.dto.AttachmentServingRow> findServingRowByStorageKey(
            @Param("storageKey") String storageKey);

    Optional<MessageAttachment> findByPresignUploadId(UUID uploadId);

    /**
     * Holds a key-share row lock while a group adopts a message-attachment URL.
     * The retention cleaner takes an UPDATE lock on the same row before it
     * removes the file, so one operation must observe the other's committed
     * result.
     */
    @Query(value = """
            SELECT storage_key
            FROM message_attachments
            WHERE storage_key = :storageKey
            FOR KEY SHARE
            """, nativeQuery = true)
    Optional<String> lockStorageKeyForReference(@Param("storageKey") String storageKey);

    @Query(value = """
            SELECT EXISTS (
                SELECT 1
                FROM message_attachments a
                LEFT JOIN messages m ON m.id = a.message_id
                WHERE a.storage_key = :storageKey
                  AND (
                      (a.message_id IS NULL AND a.owner_id = :callerId)
                      OR (
                          m.conversation_id = :conversationId
                          AND m.deleted_at IS NULL
                          AND (m.expires_at IS NULL OR m.expires_at > now())
                          AND NOT m.peer_suppressed
                          AND m.encryption IS NULL
                      )
                  )
            )
            """, nativeQuery = true)
    boolean isAccessibleForGroupAvatar(
            @Param("storageKey") String storageKey,
            @Param("callerId") UUID callerId,
            @Param("conversationId") UUID conversationId);

    long countByOwner_IdAndMessageIsNull(UUID ownerId);
}
