package com.nexachat.admin.service;

import com.nexachat.auth.support.QuotaStore;
import com.nexachat.auth.service.RateLimitService;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.support.DeletedAccountPolicy;
import com.nexachat.user.entity.User;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.admin.dto.AdminAuditRequests;
import com.nexachat.admin.model.AdminLiveRole;
/**
 * ADMIN-only data-subject and account-deletion diagnostics.
 *
 * <p>The data export bundle carries profile metadata, counts, notices, feed
 * post metadata and conversation membership metadata. Message bodies (E2EE or
 * plaintext, including other users' messages), auth secrets, push tokens and
 * E2EE key material are never included.
 */
@Service
public class AdminUserDataService {

    private static final long DATA_EXPORT_PER_MINUTE = 10;
    private static final long DELETION_STATUS_PER_MINUTE = 30;
    private static final int MAX_LIST_ROWS = 500;

    private final JdbcTemplate jdbc;
    private final AdminAuditService audit;
    private final QuotaStore limits;

    public AdminUserDataService(JdbcTemplate jdbc, AdminAuditService audit,
                                QuotaStore limits) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.limits = limits;
    }

    public record DataExportRequest(String reason, String purpose) {
    }

    public record DataExportBundle(Instant generatedAt, UUID subjectUserId, UUID requestedBy,
                                   String reason, String purpose, Map<String, Object> profile,
                                   Map<String, Object> counts,
                                   List<Map<String, Object>> notices,
                                   List<Map<String, Object>> feedPosts,
                                   List<Map<String, Object>> conversations,
                                   Map<String, Object> limits, List<String> excluded) {
    }

    public record DeletionCheck(String name, boolean passed, String expected, Object actual,
                                String note) {
    }

    public record DeletionStatus(UUID userId, Instant deletedAt, boolean deleted, boolean passed,
                                 List<DeletionCheck> checks, Instant checkedAt) {
    }

    @Transactional
    public DataExportBundle dataExport(UUID actorId, UUID userId, DataExportRequest request,
                                       String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        String reason = AdminAuditRequests.requireReason(request == null ? null : request.reason());
        String purpose = AdminAuditRequests.optionalPurpose(request == null ? null : request.purpose());

        List<Map<String, Object>> profiles = jdbc.query("""
                SELECT id, phone, display_name, avatar_url, email, role, suspended_at,
                       suspended_reason, created_at, last_seen_at, deleted_at
                FROM users WHERE id = ?
                """, (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getObject("id", UUID.class));
            row.put("phone", rs.getString("phone"));
            row.put("displayName", rs.getString("display_name"));
            row.put("avatarUrl", rs.getString("avatar_url"));
            row.put("email", rs.getString("email"));
            row.put("role", rs.getString("role"));
            row.put("suspendedAt", instant(rs, "suspended_at"));
            row.put("suspendedReason", rs.getString("suspended_reason"));
            row.put("createdAt", instant(rs, "created_at"));
            row.put("lastSeenAt", instant(rs, "last_seen_at"));
            row.put("deletedAt", instant(rs, "deleted_at"));
            return row;
        }, userId);
        if (profiles.isEmpty()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        consume("admin-user-data-export:" + actorId, DATA_EXPORT_PER_MINUTE,
                "Too many user data exports");

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("activeSessions", count("""
                SELECT count(*) FROM refresh_tokens
                WHERE user_id = ? AND revoked_at IS NULL AND expires_at > now()
                """, userId));
        counts.put("totalSessions", count("SELECT count(*) FROM refresh_tokens WHERE user_id = ?", userId));
        counts.put("deviceTokens", count("SELECT count(*) FROM user_device_tokens WHERE user_id = ?", userId));
        counts.put("activeE2eeDevices", count("""
                SELECT count(*) FROM e2ee_devices WHERE user_id = ? AND revoked_at IS NULL
                """, userId));
        counts.put("sentMessages", count("SELECT count(*) FROM messages WHERE sender_id = ?", userId));
        counts.put("feedPosts", count("SELECT count(*) FROM public_posts WHERE author_id = ?", userId));
        counts.put("feedComments", count("SELECT count(*) FROM public_comments WHERE author_id = ?", userId));
        counts.put("conversations", count("SELECT count(*) FROM conversation_members WHERE user_id = ?", userId));
        counts.put("notices", count("SELECT count(*) FROM user_notices WHERE user_id = ?", userId));

        List<Map<String, Object>> notices = jdbc.query("""
                SELECT id, kind, body, alert_id, created_by, created_at, read_at
                FROM user_notices
                WHERE user_id = ?
                ORDER BY created_at DESC, id DESC
                LIMIT ?
                """, (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getObject("id", UUID.class));
            row.put("kind", rs.getString("kind"));
            row.put("body", rs.getString("body"));
            row.put("alertId", rs.getObject("alert_id", UUID.class));
            row.put("createdBy", rs.getObject("created_by", UUID.class));
            row.put("createdAt", instant(rs, "created_at"));
            row.put("readAt", instant(rs, "read_at"));
            return row;
        }, userId, MAX_LIST_ROWS);

        // Feed metadata only: bodies are public content but excluded to keep the
        // bundle strictly metadata-focused, matching the documented contract.
        List<Map<String, Object>> feedPosts = jdbc.query("""
                SELECT id, created_at, audience, deleted_at, hidden_at, comment_count,
                       (image_id IS NOT NULL) AS has_image
                FROM public_posts
                WHERE author_id = ?
                ORDER BY created_at DESC, id DESC
                LIMIT ?
                """, (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getObject("id", UUID.class));
            row.put("createdAt", instant(rs, "created_at"));
            row.put("audience", rs.getString("audience"));
            row.put("deletedAt", instant(rs, "deleted_at"));
            row.put("hiddenAt", instant(rs, "hidden_at"));
            row.put("commentCount", rs.getInt("comment_count"));
            row.put("hasImage", rs.getBoolean("has_image"));
            return row;
        }, userId, MAX_LIST_ROWS);

        List<Map<String, Object>> conversations = jdbc.query("""
                SELECT m.conversation_id, c.type, c.title, m.role, m.joined_at
                FROM conversation_members m
                JOIN conversations c ON c.id = m.conversation_id
                WHERE m.user_id = ?
                ORDER BY m.joined_at DESC, m.conversation_id
                LIMIT ?
                """, (rs, rowNum) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("conversationId", rs.getObject("conversation_id", UUID.class));
            row.put("type", rs.getString("type"));
            row.put("title", rs.getString("title"));
            row.put("role", rs.getString("role"));
            row.put("joinedAt", instant(rs, "joined_at"));
            return row;
        }, userId, MAX_LIST_ROWS);

        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("boundedLists", MAX_LIST_ROWS);
        limits.put("messageBodiesIncluded", false);
        limits.put("e2eeCiphertextIncluded", false);
        limits.put("otherUsersContentIncluded", false);
        limits.put("authSecretsIncluded", false);
        limits.put("pushTokensIncluded", false);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("purpose", purpose);
        detail.putAll(counts);
        detail.put("noticesIncluded", notices.size());
        detail.put("feedPostsIncluded", feedPosts.size());
        detail.put("conversationsIncluded", conversations.size());
        audit.record(actorId, User.Role.ADMIN, "USER_DATA_EXPORT", "USER", userId.toString(),
                reason, detail, ip);

        return new DataExportBundle(Instant.now(), userId, actorId, reason, purpose,
                profiles.getFirst(), counts, notices, feedPosts, conversations, limits,
                List.of("message_bodies", "e2ee_ciphertext", "auth_tokens_and_password_hashes",
                        "push_tokens", "e2ee_keys"));
    }

    @Transactional
    public DeletionStatus deletionStatus(UUID actorId, UUID userId, String rawPurpose, String ip) {
        AdminLiveRole.requireActiveAdminLocked(jdbc, actorId);
        String purpose = AdminAuditRequests.optionalPurpose(rawPurpose);

        List<ProfileState> rows = jdbc.query("""
                SELECT deleted_at, phone, email, display_name, avatar_url, cover_url, bio
                FROM users WHERE id = ?
                """, (rs, rowNum) -> new ProfileState(
                instant(rs, "deleted_at"),
                rs.getString("phone"),
                rs.getString("email"),
                rs.getString("display_name"),
                rs.getString("avatar_url"),
                rs.getString("cover_url"),
                rs.getString("bio")), userId);
        if (rows.isEmpty()) {
            throw ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found");
        }
        consume("admin-user-deletion-status:" + actorId, DELETION_STATUS_PER_MINUTE,
                "Too many deletion status checks");
        ProfileState profile = rows.getFirst();
        boolean deleted = profile.deletedAt() != null;
        List<DeletionCheck> checks = new ArrayList<>();
        checks.add(new DeletionCheck("deleted_at_set", deleted, "true", deleted,
                "Account tombstone stamped in users.deleted_at"));
        boolean scrubbed = deleted
                && profile.phone() == null
                && profile.email() == null
                && profile.avatarUrl() == null
                && profile.coverUrl() == null
                && profile.bio() == null
                && DeletedAccountPolicy.DISPLAY_NAME.equals(profile.displayName());
        checks.add(new DeletionCheck("profile_scrubbed", scrubbed, "true", scrubbed,
                "phone/email/bio/avatar/cover cleared and display name tombstoned"));

        checks.add(zeroCheck("active_refresh_tokens", """
                SELECT count(*) FROM refresh_tokens WHERE user_id = ? AND revoked_at IS NULL
                """, userId, "All refresh sessions must be revoked"));
        checks.add(zeroCheck("device_tokens", "SELECT count(*) FROM user_device_tokens WHERE user_id = ?",
                userId, "Push registrations removed"));
        checks.add(zeroCheck("contacts", """
                SELECT count(*) FROM contacts WHERE owner_id = ? OR contact_user_id = ?
                """, userId, "Both contact directions removed"));
        checks.add(zeroCheck("user_blocks", """
                SELECT count(*) FROM user_blocks WHERE blocker_id = ? OR blocked_id = ?
                """, userId, "Both block directions removed"));
        checks.add(zeroCheck("active_e2ee_devices", """
                SELECT count(*) FROM e2ee_devices WHERE user_id = ? AND revoked_at IS NULL
                """, userId, "E2EE devices revoked"));
        checks.add(zeroCheck("user_identities", "SELECT count(*) FROM user_identities WHERE user_id = ?",
                userId, "Linked Google identities removed"));
        checks.add(zeroCheck("email_otps", "SELECT count(*) FROM email_otps WHERE user_id = ?",
                userId, "Recovery email OTP rows removed"));
        checks.add(zeroCheck("group_join_requests", "SELECT count(*) FROM group_join_requests WHERE user_id = ?",
                userId, "Pending join requests removed"));
        checks.add(zeroCheck("conversation_labels", "SELECT count(*) FROM conversation_labels WHERE user_id = ?",
                userId, "Personal conversation labels removed"));
        checks.add(zeroCheck("conversation_reminders", "SELECT count(*) FROM conversation_reminders WHERE created_by = ?",
                userId, "Personal reminders removed"));
        checks.add(zeroCheck("account_notes", "SELECT count(*) FROM account_notes WHERE author_id = ?",
                userId, "Ephemeral notes removed"));
        checks.add(zeroCheck("friend_requests", """
                SELECT count(*) FROM friend_requests WHERE sender_id = ? OR recipient_id = ?
                """, userId, "Friend requests removed"));
        checks.add(zeroCheck("user_follows", """
                SELECT count(*) FROM user_follows WHERE follower_id = ? OR followee_id = ?
                """, userId, "Follow edges removed"));
        checks.add(zeroCheck("hidden_friend_suggestions", """
                SELECT count(*) FROM hidden_friend_suggestions WHERE viewer_id = ? OR peer_id = ?
                """, userId, "Hidden suggestion rows removed"));
        checks.add(zeroCheck("user_notices", "SELECT count(*) FROM user_notices WHERE user_id = ?",
                userId, "Moderation notices removed on account deletion"));
        checks.add(zeroCheck("pending_scheduled_messages", """
                SELECT count(*) FROM scheduled_messages WHERE sender_id = ? AND status = 'PENDING'
                """, userId, "Pending scheduled sends canceled"));
        checks.add(zeroCheck("message_stars", "SELECT count(*) FROM message_stars WHERE user_id = ?",
                userId, "Starred-message rows removed"));
        checks.add(zeroCheck("personal_wallpapers", "SELECT count(*) FROM personal_wallpapers WHERE user_id = ?",
                userId, "Personal wallpaper row removed"));
        checks.add(zeroCheck("user_streaks", "SELECT count(*) FROM user_streaks WHERE user_id = ?",
                userId, "Streak state removed"));
        checks.add(zeroCheck("pending_presigned_uploads", """
                SELECT count(*) FROM pending_presigned_uploads WHERE owner_id = ?
                """, userId, "Pending upload reservations removed"));
        checks.add(zeroCheck("group_memberships", """
                SELECT count(*) FROM conversation_members m
                JOIN conversations c ON c.id = m.conversation_id
                WHERE m.user_id = ? AND c.type = 'GROUP'
                """, userId, "Group memberships left; direct conversations are retained"));

        // Informational retained-data checks (never fail the audit).
        long retainedMessages = count("SELECT count(*) FROM messages WHERE sender_id = ?", userId);
        checks.add(new DeletionCheck("retained_sent_messages", true, "retained", retainedMessages,
                "Sent messages stay for other members' conversation continuity; sender resolves "
                        + "to the deleted-account display name"));
        long retainedDirectMemberships = count("""
                SELECT count(*) FROM conversation_members m
                JOIN conversations c ON c.id = m.conversation_id
                WHERE m.user_id = ? AND c.type = 'DIRECT'
                """, userId);
        checks.add(new DeletionCheck("retained_direct_memberships", true, "retained",
                retainedDirectMemberships,
                "Direct conversation membership rows are retained for peers"));
        long retainedFeedRows = count("""
                SELECT (SELECT count(*) FROM public_posts WHERE author_id = ?)
                     + (SELECT count(*) FROM public_comments WHERE author_id = ?)
                """, userId, userId);
        checks.add(new DeletionCheck("retained_soft_deleted_feed_rows", true, "retained",
                retainedFeedRows + " (soft-deleted)",
                "Feed rows are soft-deleted and purged later by the retention job"));

        boolean passed = checks.stream().allMatch(DeletionCheck::passed);
        List<String> failedChecks = checks.stream()
                .filter(check -> !check.passed())
                .map(DeletionCheck::name)
                .toList();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("deleted", deleted);
        detail.put("passed", passed);
        detail.put("failedChecks", failedChecks);
        audit.record(actorId, User.Role.ADMIN, "USER_DELETION_STATUS_VIEW", "USER",
                userId.toString(), purpose, detail, ip);
        return new DeletionStatus(userId, profile.deletedAt(), deleted, passed, checks, Instant.now());
    }

    private DeletionCheck zeroCheck(String name, String sql, UUID userId, String note) {
        int placeholders = 0;
        for (int i = 0; i < sql.length(); i++) {
            if (sql.charAt(i) == '?') {
                placeholders++;
            }
        }
        Object[] args = new Object[placeholders];
        java.util.Arrays.fill(args, userId);
        long count = count(sql, args);
        return new DeletionCheck(name, count == 0, "0", count, note);
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private void consume(String bucket, long capacity, String message) {
        RateLimitService.Consumption consumption = limits.tryConsume(
                bucket, capacity, Duration.ofMinutes(1));
        if (!consumption.allowed()) {
            throw ApiException.of(ApiErrorCode.RATE_LIMITED, message,
                    Map.of("retryAfterSeconds", consumption.retryAfterSeconds()));
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }

    private record ProfileState(Instant deletedAt, String phone, String email, String displayName,
                                String avatarUrl, String coverUrl, String bio) {
    }
}
