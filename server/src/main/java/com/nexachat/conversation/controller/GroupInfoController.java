package com.nexachat.conversation.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;
/** Member-scoped overview. Never cache private counts on a shared conversation row. */
@RestController
@RequestMapping("/api/v1/conversations/{conversationId}/group-info")
public class GroupInfoController {
    private final JdbcTemplate jdbc;

    public GroupInfoController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public enum Photos { DEFAULT, ALWAYS, NEVER }

    public record Patch(@Size(max = 512) String description, Photos savePhotos) {}

    public record Info(String description, String savePhotos, int mediaCount,
                       int starredCount, int scheduledCount, int callParticipants,
                       boolean callActive, boolean callVideo) {}

    @GetMapping
    public Info get(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID conversationId) {
        UUID user = principal.userId();
        requireGroupMember(conversationId, user);
        return load(conversationId, user);
    }

    @PatchMapping
    @Transactional
    public Info update(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID conversationId,
                       @Valid @RequestBody Patch body) {
        UUID user = principal.userId();
        // Same lock order as member removal: conversation row first, then the membership
        // row. A demotion must not race the description write. Existing conversations
        // outside a group are rejected as NOT_A_GROUP once membership is established;
        // unknown ids and non-members keep the neutral NOT_MEMBER response.
        String type = jdbc.query("SELECT type FROM conversations WHERE id=? FOR UPDATE",
                rs -> rs.next() ? rs.getString(1) : null, conversationId);
        if (type == null) throw notMember();
        if (!"GROUP".equals(type)) {
            if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM conversation_members
                                   WHERE conversation_id=? AND user_id=?)
                    """, Boolean.class, conversationId, user))) {
                throw notMember();
            }
            throw notAGroup();
        }
        String role = jdbc.query("""
                SELECT role FROM conversation_members
                WHERE conversation_id=? AND user_id=? FOR UPDATE
                """, rs -> rs.next() ? rs.getString(1) : null, conversationId, user);
        if (role == null) throw notMember();
        if (body.description() != null) {
            if (!"ADMIN".equals(role)) throw ApiException.of(ApiErrorCode.NOT_ADMIN, "Admin role required");
            if (body.description().indexOf(0) >= 0) throw invalid();
            jdbc.update("UPDATE conversations SET group_description=? WHERE id=?",
                    body.description().strip(), conversationId);
        } else if (body.savePhotos() == null) {
            throw invalid();
        }
        if (body.savePhotos() != null) {
            jdbc.update("UPDATE conversation_members SET save_photos=? WHERE conversation_id=? AND user_id=?",
                    body.savePhotos().name(), conversationId, user);
        }
        return load(conversationId, user);
    }

    /**
     * Resolves the caller's role for a GROUP conversation. Unknown conversations and
     * non-members are NOT_MEMBER; a member of a DIRECT conversation gets NOT_A_GROUP,
     * because group settings are a group-only surface rather than a membership refusal.
     */
    private String requireGroupMember(UUID group, UUID user) {
        return jdbc.query("""
                SELECT c.type, cm.role FROM conversations c
                LEFT JOIN conversation_members cm ON cm.conversation_id=c.id AND cm.user_id=?
                WHERE c.id=?
                """, rs -> {
            if (!rs.next()) throw notMember();
            String role = rs.getString(2);
            if (role == null) throw notMember();
            if (!"GROUP".equals(rs.getString(1))) throw notAGroup();
            return role;
        }, user, group);
    }

    private Info load(UUID group, UUID user) {
        return jdbc.query("""
                SELECT c.group_description, cm.save_photos,
                  (SELECT count(*) FROM message_attachments a JOIN messages m ON m.id=a.message_id
                   WHERE m.conversation_id=c.id AND m.created_at>=cm.joined_at
                     AND (NOT m.peer_suppressed OR m.sender_id=cm.user_id)
                     AND m.deleted_at IS NULL AND (m.expires_at IS NULL OR m.expires_at>now())
                     AND m.encryption IS NULL AND m.type<>'AUDIO'
                     AND (a.mime_type LIKE 'image/%' OR a.mime_type LIKE 'video/%')) AS media,
                  (SELECT count(*) FROM message_stars s JOIN messages m ON m.id=s.message_id
                   WHERE s.user_id=cm.user_id AND m.conversation_id=c.id AND m.created_at>=cm.joined_at
                     AND (NOT m.peer_suppressed OR m.sender_id=cm.user_id)
                     AND (m.deleted_at IS NOT NULL OR m.expires_at IS NULL OR m.expires_at>now())) AS stars,
                  (SELECT count(*) FROM scheduled_messages x WHERE x.sender_id=cm.user_id
                     AND x.conversation_id=c.id AND x.status='PENDING') AS scheduled,
                  -- Same live-room rule as GET ./group-call/active: unexpired sessions
                  -- of non-deleted, non-suspended accounts, hiding either-direction blocks.
                  (SELECT count(*) FROM group_call_sessions g
                   JOIN users gu ON gu.id=g.user_id
                   WHERE g.conversation_id=c.id AND g.expires_at>now()
                     AND gu.deleted_at IS NULL AND gu.suspended_at IS NULL
                     AND NOT EXISTS (SELECT 1 FROM user_blocks b
                         WHERE (b.blocker_id=cm.user_id AND b.blocked_id=g.user_id)
                            OR (b.blocker_id=g.user_id AND b.blocked_id=cm.user_id))) AS participants,
                  (SELECT COALESCE(bool_or(g.video), false) FROM group_call_sessions g
                   JOIN users gu ON gu.id=g.user_id
                   WHERE g.conversation_id=c.id AND g.expires_at>now()
                     AND gu.deleted_at IS NULL AND gu.suspended_at IS NULL
                     AND NOT EXISTS (SELECT 1 FROM user_blocks b
                         WHERE (b.blocker_id=cm.user_id AND b.blocked_id=g.user_id)
                            OR (b.blocker_id=g.user_id AND b.blocked_id=cm.user_id))) AS video
                FROM conversations c JOIN conversation_members cm ON cm.conversation_id=c.id
                WHERE c.id=? AND cm.user_id=? AND c.type='GROUP'
                """, rs -> {
            if (!rs.next()) throw notMember();
            int participants = rs.getInt(6);
            return new Info(rs.getString(1), rs.getString(2), rs.getInt(3),
                    rs.getInt(4), rs.getInt(5), participants,
                    participants > 0, rs.getBoolean(7));
        }, group, user);
    }

    public static ApiException notMember() {
        return ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this group");
    }

    public static ApiException notAGroup() {
        return ApiException.of(ApiErrorCode.NOT_A_GROUP, "Not a group conversation");
    }

    public static ApiException invalid() {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid group request");
    }
}
