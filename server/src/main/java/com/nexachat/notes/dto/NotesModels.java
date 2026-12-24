package com.nexachat.notes.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
public final class NotesModels {
    private NotesModels() {}

    public enum Audience {
        EVERYONE, FRIENDS, CLOSE_FRIENDS
    }

    public record Note(UUID id, UUID authorId, String displayName, String avatarUrl, String text,
                       Instant expiresAt, @JsonInclude(JsonInclude.Include.NON_NULL) Audience audience,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Integer revision, boolean canReply,
                       @JsonInclude(JsonInclude.Include.NON_NULL) Boolean moderationHidden,
                       @JsonInclude(JsonInclude.Include.NON_NULL) UUID reportVersion,
                       @JsonInclude(JsonInclude.Include.NON_NULL) String imageUrl) {

        public Note(UUID id, UUID authorId, String displayName, String avatarUrl, String text,
                    Instant expiresAt, Audience audience, Integer revision, boolean canReply,
                    Boolean moderationHidden, UUID reportVersion) {
            this(id, authorId, displayName, avatarUrl, text, expiresAt, audience,
                    revision, canReply, moderationHidden, reportVersion, null);
        }
    }

    public record Feed(Instant serverNow, Note own, List<Note> notes) {}

    public record CloseFriend(UUID userId, String displayName, boolean selected) {}

    public record SaveRequest(UUID noteId, @NotBlank @Size(max = 1024) String text,
                              @NotNull Audience audience, @Positive Integer expectedRevision) {}

    public record ReplyRequest(@NotNull UUID clientMessageId, @NotBlank @Size(max = 10_000) String text) {}

    public record Reply(UUID conversationId, UUID messageId) {}
}
