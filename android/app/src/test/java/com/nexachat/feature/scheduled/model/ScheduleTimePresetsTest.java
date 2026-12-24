package com.nexachat.feature.scheduled.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.Test;
public final class ScheduleTimePresetsTest {

    private static final ZoneId UTC = ZoneOffset.UTC;
    private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
    private static final ZoneId SAIGON = ZoneId.of("Asia/Ho_Chi_Minh");

    private static Clock clockAt(String iso, ZoneId zone) {
        return Clock.fixed(Instant.parse(iso), zone);
    }

    private static Instant time(ScheduleTimePresets.Preset preset, String iso, ZoneId viewZone) {
        return ScheduleTimePresets.timeFor(preset, clockAt(iso, UTC), viewZone);
    }

    @Test
    public void tonightIsTodayAt2000WhileMoreThanOneMinuteAhead() {
        assertEquals(Instant.parse("2026-12-23T20:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-12-23T19:58:59Z", UTC));
        assertEquals(Instant.parse("2026-12-23T20:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-12-23T00:00:00Z", UTC));
    }

    @Test
    public void tonightFallsForwardAtTheOneMinuteLeadBoundary() {
        // 19:59:00 -> 20:00 is exactly now + 1 minute, so use tomorrow 20:00.
        assertEquals(Instant.parse("2026-12-24T20:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-12-23T19:59:00Z", UTC));
        assertEquals(Instant.parse("2026-12-24T20:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-12-23T20:00:00Z", UTC));
        assertEquals(Instant.parse("2026-12-24T20:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-12-23T22:15:00Z", UTC));
    }

    @Test
    public void tomorrowPresetsAreAlwaysNextLocalDay() {
        Instant morning = time(ScheduleTimePresets.Preset.TOMORROW_09, "2026-12-23T23:59:30Z", UTC);
        Instant night = time(ScheduleTimePresets.Preset.TOMORROW_20, "2026-12-23T23:59:30Z", UTC);
        assertEquals(Instant.parse("2026-12-24T09:00:00Z"), morning);
        assertEquals(Instant.parse("2026-12-24T20:00:00Z"), night);
        // Just after local midnight the "tomorrow" presets still target the next day.
        assertEquals(Instant.parse("2026-12-24T09:00:00Z"),
                time(ScheduleTimePresets.Preset.TOMORROW_09, "2026-12-23T00:00:30Z", UTC));
    }

    @Test
    public void aroundMidnightTonightRollsToNextDayAndAllPresetsStayValid() {
        Clock lateNight = clockAt("2026-12-23T23:59:30Z", UTC);
        assertEquals(Instant.parse("2026-12-24T20:00:00Z"),
                ScheduleTimePresets.timeFor(ScheduleTimePresets.Preset.TONIGHT_20, lateNight, UTC));
        assertEquals(Instant.parse("2026-12-24T09:00:00Z"),
                ScheduleTimePresets.timeFor(ScheduleTimePresets.Preset.TOMORROW_09, lateNight, UTC));
        for (ScheduleTimePresets.Preset preset : ScheduleTimePresets.Preset.values()) {
            assertTrue(preset.name(), ScheduleTimePresets.isAvailable(preset, lateNight, UTC));
        }
        Clock earlyMorning = clockAt("2026-12-23T00:00:30Z", UTC);
        assertEquals(Instant.parse("2026-12-23T20:00:00Z"),
                ScheduleTimePresets.timeFor(ScheduleTimePresets.Preset.TONIGHT_20, earlyMorning, UTC));
        assertEquals(Instant.parse("2026-12-24T09:00:00Z"),
                ScheduleTimePresets.timeFor(ScheduleTimePresets.Preset.TOMORROW_09, earlyMorning, UTC));
        assertEquals(Instant.parse("2026-12-24T20:00:00Z"),
                ScheduleTimePresets.timeFor(ScheduleTimePresets.Preset.TOMORROW_20, earlyMorning, UTC));
    }

    @Test
    public void localZoneOffsetsDrivePresetDates() {
        // 19:30 local (+07:00) = 12:30Z, so tonight is 20:00 local = 13:00Z.
        assertEquals(Instant.parse("2026-12-23T13:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-12-23T12:30:00Z", SAIGON));
        // 19:59 local = 12:59Z hits the lead floor and moves to tomorrow 20:00 local.
        assertEquals(Instant.parse("2026-12-24T13:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-12-23T12:59:00Z", SAIGON));
        assertEquals(Instant.parse("2026-12-24T02:00:00Z"),
                time(ScheduleTimePresets.Preset.TOMORROW_09, "2026-12-23T12:59:00Z", SAIGON));
        // 23:59 local on Dec 23 is 16:59Z; tomorrow 09:00 local is Dec 24 02:00Z.
        assertEquals(Instant.parse("2026-12-24T02:00:00Z"),
                time(ScheduleTimePresets.Preset.TOMORROW_09, "2026-12-23T16:59:00Z", SAIGON));
    }

    @Test
    public void dstSpringForwardUsesTheNewOffsetForTomorrow() {
        // 2026-03-08 02:00 in New York jumps from EST (-05:00) to EDT (-04:00).
        // At 23:00 EST on Mar 7 (04:00Z Mar 8), tomorrow 09:00 is 09:00 EDT = 13:00Z.
        ZoneId ny = NEW_YORK;
        assertEquals(Instant.parse("2026-03-08T13:00:00Z"),
                time(ScheduleTimePresets.Preset.TOMORROW_09, "2026-03-08T04:00:00Z", ny));
        assertEquals(Instant.parse("2026-03-09T00:00:00Z"),
                time(ScheduleTimePresets.Preset.TOMORROW_20, "2026-03-08T04:00:00Z", ny));
        assertEquals(Instant.parse("2026-03-09T00:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-03-08T04:00:00Z", ny));
        // 18:00 EDT on Mar 8 (22:00Z): tonight is 20:00 EDT = 00:00Z Mar 9.
        assertEquals(Instant.parse("2026-03-09T00:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-03-08T22:00:00Z", ny));
        assertEquals(Instant.parse("2026-03-09T13:00:00Z"),
                time(ScheduleTimePresets.Preset.TOMORROW_09, "2026-03-08T22:00:00Z", ny));
        // 19:59 EDT on Mar 8 (23:59Z) hits the lead floor and moves to Mar 9 20:00 EDT.
        assertEquals(Instant.parse("2026-03-10T00:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-03-08T23:59:00Z", ny));
    }

    @Test
    public void dstFallBackUsesTheStandardOffsetForTomorrow() {
        // 2026-11-01 02:00 in New York falls back from EDT (-04:00) to EST (-05:00).
        // At 23:00 EDT Oct 31 (03:00Z Nov 1), tomorrow 09:00 is 09:00 EST = 14:00Z.
        ZoneId ny = NEW_YORK;
        assertEquals(Instant.parse("2026-11-01T14:00:00Z"),
                time(ScheduleTimePresets.Preset.TOMORROW_09, "2026-11-01T03:00:00Z", ny));
        assertEquals(Instant.parse("2026-11-02T01:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-11-01T03:00:00Z", ny));
        // 01:30 EDT on Nov 1 (05:30Z): tonight is 20:00 EST = 01:00Z Nov 2.
        assertEquals(Instant.parse("2026-11-02T01:00:00Z"),
                time(ScheduleTimePresets.Preset.TONIGHT_20, "2026-11-01T05:30:00Z", ny));
        assertEquals(Instant.parse("2026-11-02T14:00:00Z"),
                time(ScheduleTimePresets.Preset.TOMORROW_09, "2026-11-01T05:30:00Z", ny));
    }

    @Test
    public void serverWindowRequiresOneMinuteLeadAndAtMost365Days() {
        Clock clock = clockAt("2026-12-23T10:00:00Z", UTC);
        Instant now = clock.instant();
        assertFalse(ScheduleTimePresets.isWithinServerWindow(null, clock));
        assertFalse(ScheduleTimePresets.isWithinServerWindow(now, clock));
        assertFalse(ScheduleTimePresets.isWithinServerWindow(now.plusSeconds(59), clock));
        assertTrue(ScheduleTimePresets.isWithinServerWindow(now.plusSeconds(60), clock));
        assertTrue(ScheduleTimePresets.isWithinServerWindow(now.plus(Duration.ofDays(365)), clock));
        assertFalse(ScheduleTimePresets.isWithinServerWindow(
                now.plus(Duration.ofDays(365)).plusSeconds(1), clock));
    }

    @Test
    public void presetsAreAlwaysAvailableWithinServerWindow() {
        for (String iso : new String[]{
                "2026-12-23T00:00:30Z", "2026-12-23T19:59:00Z",
                "2026-12-23T23:59:30Z", "2026-03-08T23:59:00Z"}) {
            ZoneId zone = iso.startsWith("2026-03-08") ? NEW_YORK : UTC;
            Clock clock = clockAt(iso, zone);
            for (ScheduleTimePresets.Preset preset : ScheduleTimePresets.Preset.values()) {
                assertTrue(iso + " " + preset,
                        ScheduleTimePresets.isAvailable(preset, clock, zone));
                assertTrue(ScheduleTimePresets.isWithinServerWindow(
                        ScheduleTimePresets.timeFor(preset, clock, zone), clock));
            }
        }
    }

    @Test
    public void matchFindsPresetByExactInstant() {
        Clock clock = clockAt("2026-12-23T10:00:00Z", UTC);
        assertEquals(ScheduleTimePresets.Preset.TONIGHT_20,
                ScheduleTimePresets.match(Instant.parse("2026-12-23T20:00:00Z"), clock, UTC));
        assertEquals(ScheduleTimePresets.Preset.TOMORROW_09,
                ScheduleTimePresets.match(Instant.parse("2026-12-24T09:00:00Z"), clock, UTC));
        assertEquals(ScheduleTimePresets.Preset.TOMORROW_20,
                ScheduleTimePresets.match(Instant.parse("2026-12-24T20:00:00Z"), clock, UTC));
        assertNull(ScheduleTimePresets.match(Instant.parse("2026-12-23T20:01:00Z"), clock, UTC));
        assertNull(ScheduleTimePresets.match(null, clock, UTC));
    }

    @Test
    public void lateNightTonightAndTomorrowNightShareTheNextEveningInstant() {
        Clock clock = clockAt("2026-12-23T23:00:00Z", UTC);
        Instant tonight = ScheduleTimePresets.timeFor(ScheduleTimePresets.Preset.TONIGHT_20, clock, UTC);
        Instant tomorrowNight = ScheduleTimePresets.timeFor(
                ScheduleTimePresets.Preset.TOMORROW_20, clock, UTC);
        assertEquals(Instant.parse("2026-12-24T20:00:00Z"), tonight);
        assertEquals(tonight, tomorrowNight);
        // Match resolves to the first preset; the sheet highlights only the tapped chip.
        assertEquals(ScheduleTimePresets.Preset.TONIGHT_20,
                ScheduleTimePresets.match(tomorrowNight, clock, UTC));
    }
}
