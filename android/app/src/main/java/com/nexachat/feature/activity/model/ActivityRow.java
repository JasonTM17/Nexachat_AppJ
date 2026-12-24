package com.nexachat.feature.activity.model;

import androidx.annotation.Nullable;
/** Immutable list snapshot. Retrofit's mutable DTO never reaches the adapter. */
public record ActivityRow(
        String id, @Nullable String kind, @Nullable String actorId,
        @Nullable String actorName, @Nullable String actorAvatarUrl, @Nullable String targetId,
        @Nullable String secondaryId, @Nullable String snippet, boolean read, @Nullable String createdAt) {
    public ActivityRow asRead() {
        return read ? this : new ActivityRow(id, kind, actorId, actorName, actorAvatarUrl,
                targetId, secondaryId, snippet, true, createdAt);
    }
}
