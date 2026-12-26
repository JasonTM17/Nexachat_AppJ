package com.nexachat.notification.support;

import com.nexachat.notification.model.PushSilenceConfig;
import com.nexachat.user.entity.User;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/**
 * Evaluates whether non-call push notifications should be silenced for a user
 * due to an active quick mute ({@code pushMutedUntil}) or scheduled quiet hours.
 * Calls are never silenced by this policy.
 */
public final class NotificationQuietPolicy {

    public static final int DEFAULT_START_MINUTE = 1380; // 23:00
    public static final int DEFAULT_END_MINUTE = 420;    // 07:00
    public static final String DEFAULT_TIMEZONE = "UTC";

    private NotificationQuietPolicy() {
    }

    public static boolean isSilenced(User user, Instant now) {
        if (user == null) {
            return false;
        }
        return isSilenced(
                user.isQuietHoursEnabled(),
                user.getQuietHoursStartMinute(),
                user.getQuietHoursEndMinute(),
                user.getQuietHoursTimezone(),
                user.getPushMutedUntil(),
                now);
    }

    public static boolean isSilenced(PushSilenceConfig config, Instant now) {
        if (config == null) {
            return false;
        }
        return isSilenced(
                config.quietHoursEnabled(),
                config.quietHoursStartMinute(),
                config.quietHoursEndMinute(),
                config.quietHoursTimezone(),
                config.pushMutedUntil(),
                now);
    }

    public static boolean isSilenced(boolean quietHoursEnabled,
                                     int startMinute,
                                     int endMinute,
                                     String timezone,
                                     Instant pushMutedUntil,
                                     Instant now) {
        Instant effectiveNow = now == null ? Instant.now() : now;
        if (pushMutedUntil != null && pushMutedUntil.isAfter(effectiveNow)) {
            return true;
        }
        if (!quietHoursEnabled) {
            return false;
        }
        int clampedStart = clampMinute(startMinute);
        int clampedEnd = clampMinute(endMinute);
        if (clampedStart == clampedEnd) {
            return true;
        }
        ZoneId zone = parseZoneOrUtc(timezone);
        ZonedDateTime local = effectiveNow.atZone(zone);
        int currentMinute = local.getHour() * 60 + local.getMinute();
        if (clampedStart < clampedEnd) {
            // Daytime window, e.g. 09:00 -> 17:00: [start, end)
            return currentMinute >= clampedStart && currentMinute < clampedEnd;
        }
        // Overnight window, e.g. 23:00 -> 07:00: [start, 24:00) U [00:00, end)
        return currentMinute >= clampedStart || currentMinute < clampedEnd;
    }

    public static ZoneId parseZoneOrUtc(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return ZoneOffset.UTC;
        }
        try {
            return ZoneId.of(timezone.trim());
        } catch (DateTimeException ignored) {
            return ZoneOffset.UTC;
        }
    }

    private static int clampMinute(int minute) {
        return Math.max(0, Math.min(1439, minute));
    }
}
