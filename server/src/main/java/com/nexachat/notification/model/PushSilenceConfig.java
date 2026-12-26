package com.nexachat.notification.model;

import java.time.Instant;
import java.util.UUID;

/** Lightweight projection of per-user push silencing settings (quiet hours & quick mute). */
public record PushSilenceConfig(
        UUID userId,
        boolean quietHoursEnabled,
        int quietHoursStartMinute,
        int quietHoursEndMinute,
        String quietHoursTimezone,
        Instant pushMutedUntil
) {
}
