package com.nexachat.feature.scheduled.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Objects;
/**
 * Quick-time presets for the schedule sheet. Every value is the next local
 * occurrence computed from an injectable clock and zone, so DST transitions
 * and midnight boundaries are resolved by {@link java.time.ZonedDateTime}.
 */
public final class ScheduleTimePresets {

    /** Server clamps values beyond this horizon to now + 365 days. */
    public static final Duration MAX_LEAD_TIME = Duration.ofDays(365);

    public static final LocalTime EVENING_TIME = LocalTime.of(20, 0);
    public static final LocalTime MORNING_TIME = LocalTime.of(9, 0);

    public enum Preset {
        /** Today 20:00, or tomorrow 20:00 once it falls within the 1-minute lead floor. */
        TONIGHT_20,
        /** Tomorrow 09:00 local. */
        TOMORROW_09,
        /** Tomorrow 20:00 local. */
        TOMORROW_20
    }

    private ScheduleTimePresets() {}

    /**
     * Next local instant for {@code preset}. "Tonight 20:00" falls forward to
     * tomorrow 20:00 when today 20:00 is at or inside {@code now + 1 minute},
     * matching the server's minimum lead time.
     */
    @NonNull
    public static Instant timeFor(
            @NonNull Preset preset, @NonNull Clock clock, @NonNull ZoneId zone) {
        Objects.requireNonNull(preset, "preset");
        Objects.requireNonNull(clock, "clock");
        Objects.requireNonNull(zone, "zone");
        Instant now = clock.instant();
        LocalDate today = now.atZone(zone).toLocalDate();
        switch (preset) {
            case TONIGHT_20: {
                Instant tonight = atLocal(today, EVENING_TIME, zone);
                if (isWithinLeadTime(tonight, now)) {
                    return tonight;
                }
                return atLocal(today.plusDays(1), EVENING_TIME, zone);
            }
            case TOMORROW_09:
                return atLocal(today.plusDays(1), MORNING_TIME, zone);
            case TOMORROW_20:
            default:
                return atLocal(today.plusDays(1), EVENING_TIME, zone);
        }
    }

    /**
     * Whether the preset's computed instant still sits inside the server's
     * accepted window ({@code [now + 1 minute, now + 365 days]}).
     */
    public static boolean isAvailable(
            @NonNull Preset preset, @NonNull Clock clock, @NonNull ZoneId zone) {
        return isWithinServerWindow(timeFor(preset, clock, zone), clock);
    }

    /** Server window check shared by chip availability and tests. */
    public static boolean isWithinServerWindow(@Nullable Instant sendAt, @NonNull Clock clock) {
        Objects.requireNonNull(clock, "clock");
        if (sendAt == null) {
            return false;
        }
        if (!ScheduledMessageTime.isWithinLeadTime(sendAt, clock)) {
            return false;
        }
        return !sendAt.isAfter(clock.instant().plus(MAX_LEAD_TIME));
    }

    /** Returns the first preset whose computed instant equals {@code sendAt}, else null. */
    @Nullable
    public static Preset match(
            @Nullable Instant sendAt, @NonNull Clock clock, @NonNull ZoneId zone) {
        if (sendAt == null) {
            return null;
        }
        for (Preset preset : Preset.values()) {
            if (timeFor(preset, clock, zone).equals(sendAt)) {
                return preset;
            }
        }
        return null;
    }

    private static boolean isWithinLeadTime(Instant candidate, Instant now) {
        // "<= now + 1 minute" falls forward so the chip can never be too soon.
        return candidate.isAfter(now.plus(ScheduledMessageTime.MIN_LEAD_TIME));
    }

    private static Instant atLocal(LocalDate date, LocalTime time, ZoneId zone) {
        // ZonedDateTime resolves DST gaps forward and picks the earlier offset on overlap.
        return LocalDateTime.of(date, time).atZone(zone).toInstant();
    }
}
