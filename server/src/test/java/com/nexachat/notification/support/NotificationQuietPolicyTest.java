package com.nexachat.notification.support;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NotificationQuietPolicyTest {

    @Test
    void quickMuteSilencesUntilExpiredRegardlessOfQuietHours() {
        Instant now = Instant.parse("2026-12-26T12:00:00Z");
        assertTrue(NotificationQuietPolicy.isSilenced(
                false, 1380, 420, "UTC", now.plusSeconds(60), now));
        assertFalse(NotificationQuietPolicy.isSilenced(
                false, 1380, 420, "UTC", now.minusSeconds(1), now));
        assertFalse(NotificationQuietPolicy.isSilenced(
                false, 1380, 420, "UTC", now, now));
    }

    @Test
    void overnightQuietHoursRespectTimezoneAndBoundaries() {
        // 23:00 -> 07:00 Asia/Ho_Chi_Minh (UTC+7)
        // 16:00Z = 23:00+07 (silenced), 15:59Z = 22:59+07 (allowed)
        // 23:59Z = 06:59+07 (silenced), 00:00Z = 07:00+07 (allowed)
        assertTrue(NotificationQuietPolicy.isSilenced(
                true, 23 * 60, 7 * 60, "Asia/Ho_Chi_Minh", null,
                Instant.parse("2026-12-26T16:00:00Z")));
        assertFalse(NotificationQuietPolicy.isSilenced(
                true, 23 * 60, 7 * 60, "Asia/Ho_Chi_Minh", null,
                Instant.parse("2026-12-26T15:59:00Z")));
        assertTrue(NotificationQuietPolicy.isSilenced(
                true, 23 * 60, 7 * 60, "Asia/Ho_Chi_Minh", null,
                Instant.parse("2026-12-26T23:59:00Z")));
        assertFalse(NotificationQuietPolicy.isSilenced(
                true, 23 * 60, 7 * 60, "Asia/Ho_Chi_Minh", null,
                Instant.parse("2026-12-26T00:00:00Z")));
    }

    @Test
    void daytimeQuietHoursAndEqualStartEndWorkProperly() {
        // 09:00 -> 17:00 UTC
        assertTrue(NotificationQuietPolicy.isSilenced(
                true, 9 * 60, 17 * 60, "UTC", null,
                Instant.parse("2026-12-26T09:00:00Z")));
        assertTrue(NotificationQuietPolicy.isSilenced(
                true, 9 * 60, 17 * 60, "UTC", null,
                Instant.parse("2026-12-26T16:59:00Z")));
        assertFalse(NotificationQuietPolicy.isSilenced(
                true, 9 * 60, 17 * 60, "UTC", null,
                Instant.parse("2026-12-26T17:00:00Z")));
        // Equal start and end means all day quiet
        assertTrue(NotificationQuietPolicy.isSilenced(
                true, 8 * 60, 8 * 60, "UTC", null,
                Instant.parse("2026-12-26T12:00:00Z")));
    }

    @Test
    void invalidTimezoneFallsBackToUtcSafely() {
        assertTrue(NotificationQuietPolicy.isSilenced(
                true, 23 * 60, 7 * 60, "Invalid/Zone", null,
                Instant.parse("2026-12-26T23:30:00Z")));
        assertFalse(NotificationQuietPolicy.isSilenced(
                true, 23 * 60, 7 * 60, "Invalid/Zone", null,
                Instant.parse("2026-12-26T12:00:00Z")));
    }
}
