package com.nexachat.feature.update;

import org.junit.Test;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class AppUpdateManagerTest {

    private static final long RELEASED_MS = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();

    private static AppUpdateManager.Metadata metadata(int latestCode, int minSupportedCode) {
        return new AppUpdateManager.Metadata(
                latestCode,
                "1.3.0",
                minSupportedCode,
                "2026-12-01T00:00:00Z",
                15,
                "https://nexachat.io.vn/releases/nexachat-v1.3.0.apk",
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "Bug fixes");
    }

    @Test
    public void dayZeroShowsDismissibleGraceWithFifteenDaysRemaining() {
        AppUpdateManager.Decision decision =
                AppUpdateManager.evaluate(100, metadata(200, 90), RELEASED_MS);

        assertEquals(AppUpdateManager.Status.GRACE_PERIOD, decision.status());
        assertEquals(15, decision.graceDaysRemaining());
        assertEquals(AppUpdateManager.BlockReason.NONE, decision.blockReason());
        assertTrue(AppUpdateManager.shouldShowGraceBanner(decision, -1, 0L, RELEASED_MS));
    }

    @Test
    public void dayFourteenRemainsDismissibleWithOneDayRemaining() {
        long day14 = RELEASED_MS + TimeUnit.DAYS.toMillis(14) + TimeUnit.HOURS.toMillis(23);
        AppUpdateManager.Decision decision =
                AppUpdateManager.evaluate(100, metadata(200, 90), day14);

        assertEquals(AppUpdateManager.Status.GRACE_PERIOD, decision.status());
        assertEquals(1, decision.graceDaysRemaining());
    }

    @Test
    public void dayFifteenTriggersHardBlock() {
        long day15 = RELEASED_MS + TimeUnit.DAYS.toMillis(15);
        AppUpdateManager.Decision decision =
                AppUpdateManager.evaluate(100, metadata(200, 90), day15);

        assertEquals(AppUpdateManager.Status.REQUIRED_BLOCKED, decision.status());
        assertEquals(0, decision.graceDaysRemaining());
        assertEquals(AppUpdateManager.BlockReason.GRACE_EXPIRED, decision.blockReason());
        assertFalse(AppUpdateManager.shouldShowGraceBanner(decision, -1, 0L, day15));
    }

    @Test
    public void belowMinSupportedOverridesGracePeriodToHardBlock() {
        AppUpdateManager.Decision decision =
                AppUpdateManager.evaluate(80, metadata(200, 90), RELEASED_MS);

        assertEquals(AppUpdateManager.Status.REQUIRED_BLOCKED, decision.status());
        assertEquals(AppUpdateManager.BlockReason.MIN_SUPPORTED_VERSION, decision.blockReason());
    }

    @Test
    public void negativeClockSkewClampsCleanlyToDayZero() {
        long backwardsNow = RELEASED_MS - TimeUnit.DAYS.toMillis(3);
        AppUpdateManager.Decision decision =
                AppUpdateManager.evaluate(100, metadata(200, 90), backwardsNow);

        assertEquals(AppUpdateManager.Status.GRACE_PERIOD, decision.status());
        assertEquals(15, decision.graceDaysRemaining());
    }

    @Test
    public void snoozeSuppressesGraceBannerUntilExpiry() {
        AppUpdateManager.Decision decision =
                AppUpdateManager.evaluate(100, metadata(200, 90), RELEASED_MS);
        long snoozeUntil = RELEASED_MS + AppUpdateManager.SNOOZE_DURATION_MS;

        assertFalse(AppUpdateManager.shouldShowGraceBanner(
                decision, 200, snoozeUntil, RELEASED_MS + 1000L));
        assertTrue(AppUpdateManager.shouldShowGraceBanner(
                decision, 200, snoozeUntil, snoozeUntil));
        assertTrue(AppUpdateManager.shouldShowGraceBanner(
                decision, 199, snoozeUntil, RELEASED_MS + 1000L));
    }

    @Test
    public void upToDateBuildReturnsNoPrompt() {
        AppUpdateManager.Decision decision =
                AppUpdateManager.evaluate(200, metadata(200, 90), RELEASED_MS + TimeUnit.DAYS.toMillis(30));

        assertEquals(AppUpdateManager.Status.UP_TO_DATE, decision.status());
        assertFalse(AppUpdateManager.shouldShowGraceBanner(decision, -1, 0L, RELEASED_MS));
    }
}
