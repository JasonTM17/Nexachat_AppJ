package com.nexachat.notification.policy;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.nexachat.core.network.client.SessionEvents;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
public final class SocialActivityAlertLedgerTest {

    @Test
    public void firstClaimWinsAndSecondSurfaceIsDeduplicatedWithinTtl() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        SocialActivityAlertLedger ledger = new SocialActivityAlertLedger(clock::get);

        assertTrue(ledger.tryClaim("activity-1", 7L, SocialActivityAlertLedger.Surface.IN_APP));
        assertFalse(ledger.tryClaim("activity-1", 7L, SocialActivityAlertLedger.Surface.SYSTEM));
        assertFalse(ledger.tryClaim("activity-1", 7L, SocialActivityAlertLedger.Surface.IN_APP));

        clock.addAndGet(SocialActivityAlertLedger.TTL_MS - 1L);
        assertFalse(ledger.tryClaim("activity-1", 7L, SocialActivityAlertLedger.Surface.SYSTEM));

        clock.addAndGet(1L);
        assertTrue(ledger.tryClaim("activity-1", 7L, SocialActivityAlertLedger.Surface.SYSTEM));
    }

    @Test
    public void systemFirstPreventsDuplicateInAppAlert() {
        AtomicLong clock = new AtomicLong(5_000L);
        SocialActivityAlertLedger ledger = new SocialActivityAlertLedger(clock::get);

        assertTrue(ledger.tryClaim("activity-2", 3L, SocialActivityAlertLedger.Surface.SYSTEM));
        assertFalse(ledger.tryClaim("activity-2", 3L, SocialActivityAlertLedger.Surface.IN_APP));
    }

    @Test
    public void differentActivityIdsAndEpochsAreIndependent() {
        AtomicLong clock = new AtomicLong(5_000L);
        SocialActivityAlertLedger ledger = new SocialActivityAlertLedger(clock::get);

        assertTrue(ledger.tryClaim("activity-1", 3L, SocialActivityAlertLedger.Surface.IN_APP));
        assertTrue(ledger.tryClaim("activity-2", 3L, SocialActivityAlertLedger.Surface.IN_APP));
        // A new session epoch never inherits a prior account's claim.
        assertTrue(ledger.tryClaim("activity-1", 4L, SocialActivityAlertLedger.Surface.SYSTEM));
    }

    @Test
    public void releaseLetsTheOtherSurfaceStillPresent() {
        AtomicLong clock = new AtomicLong(5_000L);
        SocialActivityAlertLedger ledger = new SocialActivityAlertLedger(clock::get);

        assertTrue(ledger.tryClaim("activity-3", 2L, SocialActivityAlertLedger.Surface.SYSTEM));
        ledger.release("activity-3", 2L, SocialActivityAlertLedger.Surface.SYSTEM);
        assertTrue(ledger.tryClaim("activity-3", 2L, SocialActivityAlertLedger.Surface.IN_APP));
        // A mismatched surface cannot release someone else's claim.
        ledger.release("activity-3", 2L, SocialActivityAlertLedger.Surface.SYSTEM);
        assertFalse(ledger.tryClaim("activity-3", 2L, SocialActivityAlertLedger.Surface.SYSTEM));
    }

    @Test
    public void blankActivityIdAlwaysClaims() {
        SocialActivityAlertLedger ledger =
                new SocialActivityAlertLedger(() -> 1_000L);
        assertTrue(ledger.tryClaim(null, 1L, SocialActivityAlertLedger.Surface.IN_APP));
        assertTrue(ledger.tryClaim("  ", 1L, SocialActivityAlertLedger.Surface.IN_APP));
    }

    @Test
    public void sessionEndClearsClaimsButTokenRefreshDoesNot() {
        SessionEvents events = new SessionEvents();
        SocialActivityAlertLedger ledger = new SocialActivityAlertLedger(events);

        assertTrue(ledger.tryClaim("activity-4", 5L, SocialActivityAlertLedger.Surface.IN_APP));
        events.emitSessionRefreshed();
        assertFalse(ledger.tryClaim("activity-4", 5L, SocialActivityAlertLedger.Surface.SYSTEM));

        events.emitSessionClosing();
        assertTrue(ledger.tryClaim("activity-4", 5L, SocialActivityAlertLedger.Surface.SYSTEM));

        events.emitLoggedOut();
        assertTrue(ledger.tryClaim("activity-4", 5L, SocialActivityAlertLedger.Surface.IN_APP));

        events.emitReauthenticationRequired();
        assertTrue(ledger.tryClaim("activity-4", 6L, SocialActivityAlertLedger.Surface.SYSTEM));
    }

    @Test
    public void clearRemovesAllClaims() {
        SocialActivityAlertLedger ledger =
                new SocialActivityAlertLedger(() -> 1_000L);
        assertTrue(ledger.tryClaim("a", 1L, SocialActivityAlertLedger.Surface.IN_APP));
        ledger.clear();
        assertTrue(ledger.tryClaim("a", 1L, SocialActivityAlertLedger.Surface.SYSTEM));
    }
}
