package com.nexachat.feature.group.dto;

import androidx.annotation.Nullable;
/** Member-specific counts and preferences from the group-info endpoint. */
public final class GroupInfoDto {
    @Nullable public String description;
    public int mediaCount;
    public int starredCount;
    public int scheduledCount;
    public int callParticipants;
    /** Additive live-call flags; absent (null) on older servers. */
    @Nullable public Boolean callActive;
    @Nullable public Boolean callVideo;
    @Nullable public String savePhotos;

    public int activeCallParticipants() {
        return Math.max(0, callParticipants);
    }

    /**
     * Old servers only return {@code callParticipants}; when the additive
     * {@code callActive} flag is present it can veto a stale non-zero count.
     */
    public boolean isCallActive() {
        return activeCallParticipants() > 0 && !Boolean.FALSE.equals(callActive);
    }

    /** Old servers omit media type, so fall back to voice. */
    public boolean isCallVideo() {
        return Boolean.TRUE.equals(callVideo);
    }
}
