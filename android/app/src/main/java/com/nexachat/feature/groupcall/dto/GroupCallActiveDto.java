package com.nexachat.feature.groupcall.dto;

import androidx.annotation.Nullable;
/**
 * Member-visible active group-call state from
 * {@code GET /api/v1/conversations/{id}/group-call/active}.
 *
 * <p>Fields are boxed so a server that omits them, a null value, or an older
 * server without the endpoint (handled by the repository fallback) never
 * produces a parse failure or a "call active" false positive.
 */
public final class GroupCallActiveDto {
    @Nullable public Boolean active;
    @Nullable public Integer participants;
    @Nullable public Boolean video;

    public GroupCallActiveDto() {
    }

    public GroupCallActiveDto(@Nullable Boolean active, @Nullable Integer participants,
                              @Nullable Boolean video) {
        this.active = active;
        this.participants = participants;
        this.video = video;
    }

    public static GroupCallActiveDto inactive() {
        return new GroupCallActiveDto(false, 0, false);
    }

    /** Clamped count; missing or negative values are treated as zero. */
    public int getParticipants() {
        return participants == null ? 0 : Math.max(0, participants);
    }

    /** True only for a media flag explicitly reported true (old servers default to voice). */
    public boolean isVideo() {
        return Boolean.TRUE.equals(video);
    }

    /**
     * True when the response carried the boolean {@code active} field. A 2xx
     * body that is empty or old-shape leaves it null and must be treated as an
     * unusable answer rather than as an inactive room.
     */
    public boolean hasActiveFlag() {
        return active != null;
    }

    /** A room is active only when the server says so and at least one participant is present. */
    public boolean isActive() {
        return Boolean.TRUE.equals(active) && getParticipants() > 0;
    }
}
