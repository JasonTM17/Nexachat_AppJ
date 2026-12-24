package com.nexachat.user.repository;

import com.nexachat.rag.support.VectorCache;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
/** JDBC cleanup for tables without JPA repositories. */
@Component
public class AccountDeletionJdbcSupport {

    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;
    private final ObjectProvider<VectorCache> vectorCacheProvider;

    public AccountDeletionJdbcSupport(ObjectProvider<JdbcTemplate> jdbcTemplateProvider) {
        this(jdbcTemplateProvider, null);
    }

    @Autowired
    public AccountDeletionJdbcSupport(
            ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
            ObjectProvider<VectorCache> vectorCacheProvider) {
        this.jdbcTemplateProvider = jdbcTemplateProvider;
        this.vectorCacheProvider = vectorCacheProvider;
    }

    private JdbcTemplate jdbc() {
        return jdbcTemplateProvider.getIfAvailable();
    }

    public Integer lockedActiveAdminCount() {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return null;
        }
        List<java.sql.Timestamp> suspendedTimestamps = jdbcTemplate.query(
                "SELECT suspended_at FROM users WHERE role = 'ADMIN' AND deleted_at IS NULL ORDER BY id FOR UPDATE",
                (rs, rowNum) -> rs.getTimestamp("suspended_at"));
        int active = 0;
        for (java.sql.Timestamp suspendedAt : suspendedTimestamps) {
            if (suspendedAt == null) {
                active++;
            }
        }
        return active;
    }

    public void scrubAiData(UUID userId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return;
        }
        // Pre-lock every conversation touched by opt-outs, memberships, or sent
        // messages in canonical id order before deleting child rows or updating
        // users.deleted_at, so concurrent deletions or message writes never invert
        // lock order with leaveAllGroups() or user_deleted_ai_context_changed.
        List<UUID> affectedConversationIds = jdbcTemplate.queryForList("""
                SELECT conv.id FROM conversations conv
                WHERE conv.id IN (
                    SELECT conversation_id FROM conversation_ai_opt_outs WHERE user_id = ?
                    UNION
                    SELECT conversation_id FROM conversation_members WHERE user_id = ?
                    UNION
                    SELECT conversation_id FROM messages WHERE sender_id = ?
                )
                ORDER BY conv.id FOR UPDATE
                """, UUID.class, userId, userId, userId);
        jdbcTemplate.update("DELETE FROM conversation_ai_opt_outs WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM summary_request_limits WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM rag_ask_request_limits WHERE user_id = ?", userId);
        VectorCache vectorCache = vectorCacheProvider != null ? vectorCacheProvider.getIfAvailable() : null;
        List<UUID> deletedMessageIds = vectorCache == null ? List.of() : jdbcTemplate.queryForList("""
                SELECT DISTINCT m.id
                FROM messages m
                JOIN message_embeddings e ON e.message_id = m.id
                WHERE m.sender_id = ?
                """, UUID.class, userId);
        jdbcTemplate.update("""
                DELETE FROM message_embeddings
                WHERE message_id IN (
                    SELECT id FROM messages WHERE sender_id = ?
                )
                """, userId);
        if (vectorCache != null && !deletedMessageIds.isEmpty()) {
            List<UUID> copy = List.copyOf(deletedMessageIds);
            vectorCache.removeMessageIds(copy);
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        vectorCache.removeMessageIds(copy);
                    }
                });
            }
        }
        jdbcTemplate.update("""
                DELETE FROM message_summaries
                WHERE conversation_id IN (
                    SELECT conversation_id FROM conversation_members WHERE user_id = ?
                )
                """, userId);
        jdbcTemplate.update("""
                DELETE FROM rag_ask_cache
                WHERE conversation_id IN (
                    SELECT conversation_id FROM conversation_members WHERE user_id = ?
                )
                """, userId);
        if (!affectedConversationIds.isEmpty()) {
            String placeholders = String.join(", ", Collections.nCopies(affectedConversationIds.size(), "?"));
            jdbcTemplate.update("""
                    UPDATE conversations
                    SET ai_context_version = ai_context_version + 1,
                        ai_context_seq = ai_context_seq + 1
                    WHERE id IN (""" + placeholders + ")", affectedConversationIds.toArray());
        }
    }

    public void deleteGroupJoinRequests(UUID userId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM group_join_requests WHERE user_id = ?", userId);
    }

    public void deleteLabels(UUID userId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM conversation_labels WHERE user_id = ?", userId);
    }

    public void deleteGoogleIdentityData(UUID userId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM google_signin_nonces WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM user_identities WHERE user_id = ?", userId);
    }

    public void deleteEmailOtps(UUID userId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return;
        }
        jdbcTemplate.update("DELETE FROM email_otps WHERE user_id = ?", userId);
    }

    /**
     * Cancels the account's still-PENDING scheduled messages. Users are
     * tombstoned, never row-deleted, so the sender FK's cascade can never
     * clean these up — without this the dispatcher would keep retrying a
     * ghost's queue until each row dead-letters (Wukong amendment 1). The
     * update also drops the claim pair and scrubs the body, matching every
     * other terminal transition; a row mid-dispatch holds its row lock, and
     * the serialised outcome (send commits -> PENDING predicate misses, or
     * this wins -> the claim token dies with it) is safe either way.
     */
    public void cancelPendingScheduledMessages(UUID userId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return;
        }
        jdbcTemplate.update("""
                UPDATE scheduled_messages
                SET status = 'CANCELED', failure_code = 'ACCOUNT_DELETED', body = '',
                    claimed_at = NULL, claim_token = NULL, next_attempt_at = NULL,
                    updated_at = now()
                WHERE sender_id = ? AND status = 'PENDING'
                """, userId);
    }

    /**
     * Soft-deletes the account's public feed content and drops its reactions.
     *
     * <p>The rows stay for the retention job, which purges them together with
     * their stored images once the window has passed. Until then the feed's
     * visibility predicate already hides them, because it requires a live
     * author. Reactions are removed outright: they are the account's own
     * personal data and carry no content anyone else needs.</p>
     */
    public void softDeleteFeedContent(UUID userId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return;
        }
        // Canonical order matches AdminFeedService.hideComment / FeedService.deleteComment:
        // lock/update public_comments BEFORE public_posts so concurrent moderation cannot AB-BA deadlock
        // or double-decrement comment_count under READ COMMITTED, and lock all affected public_posts rows
        // (both commented and authored) in a single ORDER BY id FOR UPDATE pass so concurrent deletions cannot deadlock.
        jdbcTemplate.update("""
                WITH target_comments AS (
                    SELECT id
                    FROM public_comments
                    WHERE author_id = ? AND deleted_at IS NULL
                    ORDER BY id
                    FOR UPDATE
                ),
                deleted AS (
                    UPDATE public_comments c
                    SET deleted_at = now()
                    FROM target_comments tc
                    WHERE c.id = tc.id
                    RETURNING c.post_id, c.hidden_at
                ),
                counts AS (
                    SELECT post_id, COUNT(*)::int AS cnt
                    FROM deleted
                    WHERE hidden_at IS NULL
                    GROUP BY post_id
                ),
                locked_posts AS (
                    SELECT id
                    FROM public_posts
                    WHERE id IN (SELECT post_id FROM counts)
                       OR (author_id = ? AND deleted_at IS NULL)
                    ORDER BY id
                    FOR UPDATE
                )
                UPDATE public_posts p
                SET comment_count = GREATEST(0, p.comment_count - COALESCE(c.cnt, 0)),
                    deleted_at = CASE
                        WHEN p.author_id = ? AND p.deleted_at IS NULL THEN now()
                        ELSE p.deleted_at
                    END
                FROM locked_posts lp
                LEFT JOIN counts c ON c.post_id = lp.id
                WHERE p.id = lp.id
                """, userId, userId, userId);
        jdbcTemplate.update("DELETE FROM public_comment_reactions WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM public_post_reactions WHERE user_id = ?", userId);
    }

    /** Deletes or clears per-user auxiliary rows that would otherwise outlive account deletion. */
    public List<String> deleteRemainingUserRecords(UUID userId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return Collections.emptyList();
        }
        // Canonical global lock order: reports -> message_alerts -> account_notes
        // (AdminFeedService.setNoteHidden locks reports before account_notes).
        jdbcTemplate.update("""
                WITH target_reports AS (
                    SELECT id FROM reports WHERE assignee_id = ? ORDER BY id FOR UPDATE
                )
                UPDATE reports r
                SET assignee_id = NULL, assignment_revision = r.assignment_revision + 1
                FROM target_reports t
                WHERE r.id = t.id
                """, userId);
        jdbcTemplate.update("""
                WITH target_alerts AS (
                    SELECT id FROM message_alerts WHERE assignee_id = ? ORDER BY id FOR UPDATE
                )
                UPDATE message_alerts a
                SET assignee_id = NULL, assigned_at = NULL,
                    assignment_revision = a.assignment_revision + 1, updated_at = now()
                FROM target_alerts t
                WHERE a.id = t.id
                """, userId);
        jdbcTemplate.update("DELETE FROM conversation_reminders WHERE created_by = ?", userId);
        List<String> noteImageKeys = jdbcTemplate.queryForList(
                "SELECT image_key FROM account_notes WHERE author_id = ? AND image_key IS NOT NULL AND btrim(image_key) <> '' FOR UPDATE",
                String.class, userId);
        jdbcTemplate.update("DELETE FROM account_notes WHERE author_id = ?", userId);
        jdbcTemplate.update("DELETE FROM notes_close_friends WHERE first_id = ? OR second_id = ?", userId, userId);
        jdbcTemplate.update("DELETE FROM translation_glossary_terms WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM conversation_translate_prefs WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM translate_request_limits WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM friend_requests WHERE sender_id = ? OR recipient_id = ?", userId, userId);
        jdbcTemplate.update("DELETE FROM hidden_friend_suggestions WHERE viewer_id = ? OR peer_id = ?", userId, userId);
        jdbcTemplate.update("DELETE FROM user_follows WHERE follower_id = ? OR followee_id = ?", userId, userId);
        jdbcTemplate.update("DELETE FROM user_blocks WHERE blocker_id = ? OR blocked_id = ?", userId, userId);
        // Social activity pushes and admin notices are the account's own data;
        // presigned-upload reservations are queried and deleted inside the
        // account transaction, then their storage keys are returned for
        // post-commit object cleanup alongside note images.
        jdbcTemplate.update(
                "DELETE FROM activity_notifications WHERE recipient_id = ? OR actor_id = ?", userId, userId);
        jdbcTemplate.update("DELETE FROM user_notices WHERE user_id = ?", userId);
        List<String> pendingPresignedKeys = jdbcTemplate.queryForList("""
                WITH candidates AS (
                    SELECT upload_id
                    FROM pending_presigned_uploads
                    WHERE owner_id = ?
                    ORDER BY upload_id
                    FOR UPDATE SKIP LOCKED
                )
                DELETE FROM pending_presigned_uploads p
                USING candidates c
                WHERE p.upload_id = c.upload_id
                RETURNING p.storage_key
                """, String.class, userId);
        jdbcTemplate.update("DELETE FROM message_stars WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM request_idempotency WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM personal_wallpapers WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM user_streaks WHERE user_id = ?", userId);
        List<String> keysToDelete = new java.util.ArrayList<>();
        if (noteImageKeys != null) {
            keysToDelete.addAll(noteImageKeys);
        }
        if (pendingPresignedKeys != null) {
            for (String key : pendingPresignedKeys) {
                if (key != null && !key.isBlank()) {
                    keysToDelete.add(key);
                }
            }
        }
        return keysToDelete;
    }

    /**
     * The peers this account blocked (both directions, distinct, canonical id
     * order). Read BEFORE {@link #deleteRemainingUserRecords} removes the
     * {@code user_blocks} rows, so the deletion event can carry them for RTDB
     * projection cleanup.
     */
    public List<UUID> findBlockedPeerIds(UUID userId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return Collections.emptyList();
        }
        List<UUID> peers = jdbcTemplate.queryForList(
                "SELECT blocked_id FROM user_blocks WHERE blocker_id = ? "
                        + "UNION SELECT blocker_id FROM user_blocks WHERE blocked_id = ?",
                UUID.class, userId, userId);
        return peers == null ? Collections.emptyList()
                : peers.stream().distinct().sorted().toList();
    }

    /**
     * Deletes uploads that were never bound to a message and returns the
     * storage keys whose rows this call actually removed.
     *
     * <p>{@code SKIP LOCKED} is the lock-order guard: a send that is claiming
     * one of these rows already holds its row lock and will reference the
     * sender row next. Deleting must not wait for such a row (the sender row
     * is held by the deletion transaction), and the returned keys must not
     * include a row that survived, or post-commit cleanup would delete a file
     * a message now owns. Skipped rows stay for the retention job.</p>
     */
    public List<String> deleteUnboundAttachments(UUID ownerId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return Collections.emptyList();
        }
        return jdbcTemplate.queryForList("""
                WITH candidates AS (
                    SELECT id
                    FROM message_attachments
                    WHERE owner_id = ? AND message_id IS NULL
                    FOR UPDATE SKIP LOCKED
                )
                DELETE FROM message_attachments attachment
                USING candidates
                WHERE attachment.id = candidates.id
                RETURNING attachment.storage_key
                """, String.class, ownerId);
    }

    /**
     * Deletes feed uploads that were never bound to a post and returns the
     * storage keys whose rows this call actually removed. Same lock-order
     * contract as {@link #deleteUnboundAttachments}: {@code SKIP LOCKED} lets
     * a concurrent post bind its image instead of making deletion wait.
     */
    public List<String> deleteUnboundFeedImages(UUID ownerId) {
        JdbcTemplate jdbcTemplate = jdbc();
        if (jdbcTemplate == null) {
            return Collections.emptyList();
        }
        return jdbcTemplate.queryForList("""
                WITH candidates AS (
                    SELECT id
                    FROM public_images
                    WHERE owner_id = ? AND bound_at IS NULL
                    FOR UPDATE SKIP LOCKED
                )
                DELETE FROM public_images image
                USING candidates
                WHERE image.id = candidates.id
                RETURNING image.storage_key
                """, String.class, ownerId);
    }
}
