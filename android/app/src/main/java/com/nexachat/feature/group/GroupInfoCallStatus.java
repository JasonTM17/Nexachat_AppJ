package com.nexachat.feature.group;

import androidx.annotation.Nullable;
import com.nexachat.feature.groupcall.GroupCallActiveDto;

/** Resolves the group-info join row from the live active-call status with a group-info fallback. */
final class GroupInfoCallStatus {
    private final boolean active;
    private final int participants;
    private final boolean video;

    private GroupInfoCallStatus(boolean active, int participants, boolean video) {
        this.active = active;
        this.participants = participants;
        this.video = video;
    }

    static GroupInfoCallStatus resolve(@Nullable GroupCallActiveDto live, @Nullable GroupInfoDto info) {
        if (live != null) {
            return new GroupInfoCallStatus(live.isActive(), live.getParticipants(), live.isVideo());
        }
        if (info != null) {
            return new GroupInfoCallStatus(info.isCallActive(), info.activeCallParticipants(),
                    info.isCallVideo());
        }
        return inactive();
    }

    static GroupInfoCallStatus inactive() {
        return new GroupInfoCallStatus(false, 0, false);
    }

    boolean isActive() {
        return active;
    }

    int participants() {
        return Math.max(0, participants);
    }

    boolean isVideo() {
        return active && video;
    }
}
