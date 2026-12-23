package com.nexachat.feature.group;

import androidx.annotation.Nullable;

/** Member-specific counts and preferences from the group-info endpoint. */
final class GroupInfoDto {
    @Nullable String description;
    int mediaCount;
    int starredCount;
    int scheduledCount;
    int callParticipants;
    /** Additive live-call flags; absent (null) on older servers. */
    @Nullable Boolean callActive;
    @Nullable Boolean callVideo;
    @Nullable String savePhotos;

    int activeCallParticipants() {
        return Math.max(0, callParticipants);
    }

    /**
     * Old servers only return {@code callParticipants}; when the additive
     * {@code callActive} flag is present it can veto a stale non-zero count.
     */
    boolean isCallActive() {
        return activeCallParticipants() > 0 && !Boolean.FALSE.equals(callActive);
    }

    /** Old servers omit media type, so fall back to voice. */
    boolean isCallVideo() {
        return Boolean.TRUE.equals(callVideo);
    }
}
