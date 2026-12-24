package com.nexachat.feature.chat.live.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
/** Unit tests for the pure live-location decisions. */
public final class LiveLocationRulesTest {

    @Test
    public void onlyTheServerAllowListedDurationsAreOffered() {
        assertTrue(LiveLocationRules.isAllowedDuration(900L));
        assertTrue(LiveLocationRules.isAllowedDuration(3600L));
        assertTrue(LiveLocationRules.isAllowedDuration(28800L));
        assertFalse(LiveLocationRules.isAllowedDuration(1234L));
        assertFalse(LiveLocationRules.isAllowedDuration(0L));
        assertTrue(LiveLocationRules.isAllowedDuration(LiveLocationRules.DEFAULT_DURATION_SECONDS));
    }

    @Test
    public void coordinatesMustBeFiniteAndInsideTheWireBounds() {
        assertTrue(LiveLocationRules.isValidCoordinate(21.0285, 105.8542));
        assertTrue(LiveLocationRules.isValidCoordinate(-90.0, -180.0));
        assertTrue(LiveLocationRules.isValidCoordinate(90.0, 180.0));
        assertFalse(LiveLocationRules.isValidCoordinate(90.1, 0.0));
        assertFalse(LiveLocationRules.isValidCoordinate(0.0, 180.1));
        assertFalse(LiveLocationRules.isValidCoordinate(Double.NaN, 105.0));
        assertFalse(LiveLocationRules.isValidCoordinate(21.0, Double.POSITIVE_INFINITY));
    }

    @Test
    public void roundCoordinateKeepsSixFractionDigits() {
        assertEquals(21.028544, LiveLocationRules.roundCoordinate(21.0285437), 1e-9);
        assertEquals(105.854167, LiveLocationRules.roundCoordinate(105.8541669), 1e-9);
        assertEquals(-21.5, LiveLocationRules.roundCoordinate(-21.5), 1e-9);
        assertEquals(0.0, LiveLocationRules.roundCoordinate(Double.NaN), 1e-9);
    }

    @Test
    public void anUpdateIsRefusedUntilTheServerMinimumIntervalElapses() {
        long start = 1_000L;
        assertFalse(LiveLocationRules.canSendUpdate(start, start));
        assertFalse(LiveLocationRules.canSendUpdate(start, start + 2_999L));
        assertTrue(LiveLocationRules.canSendUpdate(start, start + 3_000L));
        assertTrue(LiveLocationRules.canSendUpdate(start, start + 30_000L));
    }

    @Test
    public void updateDelayCountsDownToZeroAndNeverGoesNegative() {
        long start = 5_000L;
        assertEquals(3_000L, LiveLocationRules.updateDelayMillis(start, start));
        assertEquals(2_999L, LiveLocationRules.updateDelayMillis(start - 1L, start));
        assertEquals(1L, LiveLocationRules.updateDelayMillis(start - 2_999L, start));
        assertEquals(0L, LiveLocationRules.updateDelayMillis(start - 3_000L, start));
        assertEquals(0L, LiveLocationRules.updateDelayMillis(start - 60_000L, start));
    }

    @Test
    public void sharingPeriodIsRaisedToASlowerServerMinimum() {
        assertEquals(5_000L, LiveLocationRules.sharingPeriodMillis(3_000L));
        assertEquals(5_000L, LiveLocationRules.sharingPeriodMillis(0L));
        assertEquals(10_000L, LiveLocationRules.sharingPeriodMillis(10_000L));
    }

    @Test
    public void expiryIsDecidedFromTheAbsoluteTimestamp() {
        long expiresAt = 10_000L;
        assertFalse(LiveLocationRules.isExpired(expiresAt, 9_999L));
        assertTrue(LiveLocationRules.isExpired(expiresAt, 10_000L));
        assertTrue(LiveLocationRules.isExpired(expiresAt, 10_001L));
    }

    @Test
    public void remainingSecondsRoundsTheLastSecondUpAndClampsAtZero() {
        assertEquals(1L, LiveLocationRules.remainingSeconds(10_000L, 9_500L));
        assertEquals(1L, LiveLocationRules.remainingSeconds(10_000L, 9_001L));
        assertEquals(2L, LiveLocationRules.remainingSeconds(10_000L, 8_000L));
        assertEquals(0L, LiveLocationRules.remainingSeconds(10_000L, 10_000L));
        assertEquals(0L, LiveLocationRules.remainingSeconds(10_000L, 11_000L));
    }

    @Test
    public void countdownFormattingSwitchesToHoursOnlyWhenNeeded() {
        assertEquals("00:00", LiveLocationRules.formatRemaining(0L));
        assertEquals("00:09", LiveLocationRules.formatRemaining(9L));
        assertEquals("15:00", LiveLocationRules.formatRemaining(900L));
        assertEquals("59:59", LiveLocationRules.formatRemaining(3_599L));
        assertEquals("1:00:00", LiveLocationRules.formatRemaining(3_600L));
        assertEquals("8:00:00", LiveLocationRules.formatRemaining(28_800L));
        assertEquals("00:00", LiveLocationRules.formatRemaining(-5L));
    }

    @Test
    public void stoppedAndExpiredFramesEndASession() {
        assertTrue(LiveLocationRules.endsSession("STOPPED"));
        assertTrue(LiveLocationRules.endsSession("EXPIRED"));
        assertFalse(LiveLocationRules.endsSession("ACTIVE"));
        assertFalse(LiveLocationRules.endsSession(null));
        assertFalse(LiveLocationRules.endsSession(""));
    }

    @Test
    public void onlyFramesOfTheActiveSessionAreApplied() {
        String active = "6f1c1a4e-6d1a-4b8f-9b0a-2f4c6a8b0c1d";
        assertTrue(LiveLocationRules.matchesSession(active, active));
        assertFalse(LiveLocationRules.matchesSession("other", active));
        assertFalse(LiveLocationRules.matchesSession(null, active));
        assertFalse(LiveLocationRules.matchesSession(active, null));
    }
}
