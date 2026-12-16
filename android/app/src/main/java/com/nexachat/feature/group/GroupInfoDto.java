package com.nexachat.feature.group;

import androidx.annotation.Nullable;

/** Member-specific counts and preferences from the group-info endpoint. */
final class GroupInfoDto {
    @Nullable String description;
    int mediaCount;
    int starredCount;
    int scheduledCount;
    int callParticipants;
    @Nullable String savePhotos;
}
