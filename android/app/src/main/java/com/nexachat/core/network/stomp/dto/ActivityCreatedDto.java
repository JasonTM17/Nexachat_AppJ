package com.nexachat.core.network.stomp.dto;

import androidx.annotation.Nullable;
import java.util.Objects;

/** Reflective Moshi bean for an {@code ACTIVITY_CREATED} realtime payload. */
public final class ActivityCreatedDto {
    @Nullable private final String id;
    @Nullable private final String kind;
    @Nullable private final String actorId;
    @Nullable private final String actorName;
    @Nullable private final String actorAvatarUrl;
    @Nullable private final String targetId;
    @Nullable private final String createdAt;

    public ActivityCreatedDto() {
        this(null, null, null, null, null, null, null);
    }

    public ActivityCreatedDto(
            @Nullable String id,
            @Nullable String kind,
            @Nullable String actorId,
            @Nullable String actorName,
            @Nullable String actorAvatarUrl,
            @Nullable String targetId,
            @Nullable String createdAt) {
        this.id = id;
        this.kind = kind;
        this.actorId = actorId;
        this.actorName = actorName;
        this.actorAvatarUrl = actorAvatarUrl;
        this.targetId = targetId;
        this.createdAt = createdAt;
    }

    @Nullable public String getId() { return id; }
    @Nullable public String getKind() { return kind; }
    @Nullable public String getActorId() { return actorId; }
    @Nullable public String getActorName() { return actorName; }
    @Nullable public String getActorAvatarUrl() { return actorAvatarUrl; }
    @Nullable public String getTargetId() { return targetId; }
    @Nullable public String getCreatedAt() { return createdAt; }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ActivityCreatedDto that)) {
            return false;
        }
        return Objects.equals(id, that.id)
                && Objects.equals(kind, that.kind)
                && Objects.equals(actorId, that.actorId)
                && Objects.equals(actorName, that.actorName)
                && Objects.equals(actorAvatarUrl, that.actorAvatarUrl)
                && Objects.equals(targetId, that.targetId)
                && Objects.equals(createdAt, that.createdAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, kind, actorId, actorName, actorAvatarUrl, targetId, createdAt);
    }
}
