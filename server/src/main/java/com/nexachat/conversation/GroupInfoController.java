package com.nexachat.conversation;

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
                       int starredCount, int scheduledCount, int callParticipants) {}

    @GetMapping
    public Info get(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID conversationId) {
        return load(conversationId, principal.userId());
    }

    @PatchMapping
    @Transactional
    public Info update(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID conversationId,
                       @Valid @RequestBody Patch body) {
        UUID user = principal.userId();
        // Same lock order as member removal. A demotion must not race the description write.
        String role = jdbc.query("""
                SELECT cm.role FROM conversations c JOIN conversation_members cm ON cm.conversation_id=c.id
                WHERE c.id=? AND c.type='GROUP' AND cm.user_id=? FOR UPDATE OF c, cm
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

    private Info load(UUID group, UUID user) {
        return jdbc.query("""
                SELECT c.group_description, cm.save_photos,
                  (SELECT count(*) FROM message_attachments a JOIN messages m ON m.id=a.message_id
                   WHERE m.conversation_id=c.id AND m.created_at>=cm.joined_at
                     AND (NOT m.peer_suppressed OR m.sender_id=cm.user_id)
                     AND m.deleted_at IS NULL AND (m.expires_at IS NULL OR m.expires_at>now())
                     AND m.encryption IS NULL AND m.type<>'AUDIO') AS media,
                  (SELECT count(*) FROM message_stars s JOIN messages m ON m.id=s.message_id
                   WHERE s.user_id=cm.user_id AND m.conversation_id=c.id AND m.created_at>=cm.joined_at
                     AND (NOT m.peer_suppressed OR m.sender_id=cm.user_id)
                     AND (m.deleted_at IS NOT NULL OR m.expires_at IS NULL OR m.expires_at>now())) AS stars,
                  (SELECT count(*) FROM scheduled_messages x WHERE x.sender_id=cm.user_id
                     AND x.conversation_id=c.id AND x.status='PENDING') AS scheduled,
                  (SELECT count(*) FROM group_call_sessions g
                   WHERE g.conversation_id=c.id AND g.expires_at>now()
                     AND NOT EXISTS (SELECT 1 FROM user_blocks b
                         WHERE (b.blocker_id=cm.user_id AND b.blocked_id=g.user_id)
                            OR (b.blocker_id=g.user_id AND b.blocked_id=cm.user_id))) AS participants
                FROM conversations c JOIN conversation_members cm ON cm.conversation_id=c.id
                WHERE c.id=? AND cm.user_id=? AND c.type='GROUP'
                """, rs -> {
            if (!rs.next()) throw notMember();
            return new Info(rs.getString(1), rs.getString(2), rs.getInt(3),
                    rs.getInt(4), rs.getInt(5), rs.getInt(6));
        }, group, user);
    }

    static ApiException notMember() {
        return ApiException.of(ApiErrorCode.NOT_MEMBER, "Not a member of this group");
    }

    static ApiException invalid() {
        return ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid group request");
    }
}
