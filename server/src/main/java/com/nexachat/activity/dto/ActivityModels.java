package com.nexachat.activity.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
public final class ActivityModels {

    private ActivityModels() {
    }

    public enum ActivityKind {
        POST_REACTION,
        POST_COMMENT,
        NOTE_REPLY,
        CONTACT_ADDED,
        FRIEND_REQUEST,
        FRIEND_ACCEPTED,
        USER_FOLLOWED
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ActivityItem(
            UUID id,
            ActivityKind kind,
            UUID actorId,
            String actorName,
            String actorAvatarUrl,
            UUID targetId,
            UUID secondaryId,
            String snippet,
            boolean read,
            Instant createdAt) {
    }

    /**
     * Realtime {@code ACTIVITY_CREATED} payload on {@code /user/queue/activity}.
     * Mirrors {@link ActivityItem} without read state, snippet or secondary id;
     * the actor avatar is a relative URL or omitted when unset.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ActivityRealtimePayload(
            UUID id,
            ActivityKind kind,
            UUID actorId,
            String actorName,
            String actorAvatarUrl,
            UUID targetId,
            Instant createdAt) {
    }

    public record ActivityPage(
            List<ActivityItem> items,
            String nextCursor,
            long unreadCount) {
    }

    public record UnreadCount(long count) {
    }

    public record MarkReadRequest(@Size(max = 200) List<@NotNull UUID> ids) {
    }

    public record ActivityCreatedEvent(
            UUID notificationId,
            UUID recipientId,
            UUID actorId,
            ActivityKind kind,
            UUID targetId) {
    }

    public record CursorPosition(Instant createdAt, UUID id) {
    }

    public static String encodeCursor(CursorPosition position) {
        String raw = "a1|" + position.createdAt() + "|" + position.id();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static CursorPosition decodeCursor(String token) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            String[] fields = raw.split("\\|", -1);
            if (fields.length != 3 || !"a1".equals(fields[0])) {
                throw new IllegalArgumentException("invalid cursor version");
            }
            return new CursorPosition(Instant.parse(fields[1]), UUID.fromString(fields[2]));
        } catch (RuntimeException error) {
            throw ApiException.of(ApiErrorCode.VALIDATION_FAILED, "Invalid activity cursor");
        }
    }
}
