package com.nexachat.feature.group.model;

import androidx.annotation.Nullable;
import com.nexachat.feature.groupcall.dto.GroupCallActiveDto;
import com.nexachat.feature.group.dto.GroupInfoDto;
/** Resolves the group-info join row from the live active-call status with a group-info fallback. */
public final class GroupInfoCallStatus {
    private final boolean active;
    private final int participants;
    private final boolean video;

    private GroupInfoCallStatus(boolean active, int participants, boolean video) {
        this.active = active;
        this.participants = participants;
        this.video = video;
    }

    public static GroupInfoCallStatus resolve(@Nullable GroupCallActiveDto live, @Nullable GroupInfoDto info) {
        if (live != null) {
            return new GroupInfoCallStatus(live.isActive(), live.getParticipants(), live.isVideo());
        }
        if (info != null) {
            return new GroupInfoCallStatus(info.isCallActive(), info.activeCallParticipants(),
                    info.isCallVideo());
        }
        return inactive();
    }

    public static GroupInfoCallStatus inactive() {
        return new GroupInfoCallStatus(false, 0, false);
    }

    public boolean isActive() {
        return active;
    }

    public int participants() {
        return Math.max(0, participants);
    }

    public boolean isVideo() {
        return active && video;
    }
}
