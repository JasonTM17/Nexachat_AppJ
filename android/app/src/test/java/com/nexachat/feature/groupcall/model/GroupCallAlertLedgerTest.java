package com.nexachat.feature.groupcall.model;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
public final class GroupCallAlertLedgerTest {

    @Test
    public void deduplicatesWithinTtlAndSameSessionEpoch() {
        AtomicLong now = new AtomicLong(100_000L);
        GroupCallAlertLedger ledger = new GroupCallAlertLedger(now::get);

        assertTrue(ledger.tryClaim("g1", 100_000L, 1L, GroupCallAlertLedger.Surface.IN_APP));
        assertFalse(ledger.tryClaim("g1", 100_500L, 1L, GroupCallAlertLedger.Surface.SYSTEM));
        assertTrue("different session epoch may alert",
                ledger.tryClaim("g1", 100_500L, 2L, GroupCallAlertLedger.Surface.SYSTEM));

        now.addAndGet(GroupCallAlertLedger.TTL_MS + 1L);
        assertTrue("after TTL expires, same alert can claim again",
                ledger.tryClaim("g1", 100_000L, 2L, GroupCallAlertLedger.Surface.IN_APP));
    }

    @Test
    public void releaseAllowsRetryOnlyForOwningSurface() {
        GroupCallAlertLedger ledger = new GroupCallAlertLedger(() -> 1_000L);
        assertTrue(ledger.tryClaim("g1", 1_000L, 5L, GroupCallAlertLedger.Surface.SYSTEM));
        ledger.release("g1", 1_000L, 5L, GroupCallAlertLedger.Surface.IN_APP);
        assertFalse(ledger.tryClaim("g1", 1_000L, 5L, GroupCallAlertLedger.Surface.SYSTEM));
        ledger.release("g1", 1_000L, 5L, GroupCallAlertLedger.Surface.SYSTEM);
        assertTrue(ledger.tryClaim("g1", 1_000L, 5L, GroupCallAlertLedger.Surface.SYSTEM));
    }
}
