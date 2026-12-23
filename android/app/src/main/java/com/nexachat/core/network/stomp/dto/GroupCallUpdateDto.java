package com.nexachat.core.network.stomp.dto;

import androidx.annotation.Nullable;
import java.util.Objects;

/** Reflective Moshi bean for a {@code GROUP_CALL_UPDATED} realtime payload. */
public final class GroupCallUpdateDto {
    @Nullable private final Boolean active;
    @Nullable private final Integer participants;
    @Nullable private final Boolean video;
    @Nullable private final Boolean started;
    @Nullable private final Boolean ended;
    @Nullable private final String starterUserId;
    @Nullable private final String starterName;
    @Nullable private final String groupName;
    @Nullable private final Long startedAtMs;

    public GroupCallUpdateDto() {
        this(null, null, null, null, null, null, null, null, null);
    }

    public GroupCallUpdateDto(
            @Nullable Boolean active,
            @Nullable Integer participants,
            @Nullable Boolean video,
            @Nullable Boolean started,
            @Nullable Boolean ended,
            @Nullable String starterUserId,
            @Nullable String starterName,
            @Nullable String groupName,
            @Nullable Long startedAtMs) {
        this.active = active;
        this.participants = participants;
        this.video = video;
        this.started = started;
        this.ended = ended;
        this.starterUserId = starterUserId;
        this.starterName = starterName;
        this.groupName = groupName;
        this.startedAtMs = startedAtMs;
    }

    public boolean resolvedActive() {
        return Boolean.TRUE.equals(active) && resolvedParticipants() > 0 && !Boolean.TRUE.equals(ended);
    }

    public int resolvedParticipants() {
        return participants == null ? 0 : Math.max(0, participants);
    }

    public boolean resolvedVideo() {
        return resolvedActive() && Boolean.TRUE.equals(video);
    }

    public boolean resolvedStarted() {
        return Boolean.TRUE.equals(started);
    }

    public boolean resolvedEnded() {
        return Boolean.TRUE.equals(ended) || !resolvedActive();
    }

    @Nullable public String getStarterUserId() { return starterUserId; }
    @Nullable public String getStarterName() { return starterName; }
    @Nullable public String getGroupName() { return groupName; }
    public long resolvedStartedAtMs() { return startedAtMs == null ? 0L : Math.max(0L, startedAtMs); }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof GroupCallUpdateDto that)) {
            return false;
        }
        return Objects.equals(active, that.active)
                && Objects.equals(participants, that.participants)
                && Objects.equals(video, that.video)
                && Objects.equals(started, that.started)
                && Objects.equals(ended, that.ended)
                && Objects.equals(starterUserId, that.starterUserId)
                && Objects.equals(starterName, that.starterName)
                && Objects.equals(groupName, that.groupName)
                && Objects.equals(startedAtMs, that.startedAtMs);
    }

    @Override
    public int hashCode() {
        return Objects.hash(active, participants, video, started, ended,
                starterUserId, starterName, groupName, startedAtMs);
    }
}
