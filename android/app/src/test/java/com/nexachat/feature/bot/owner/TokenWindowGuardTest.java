package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.support.TokenWindowGuard;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public final class TokenWindowGuardTest {
    private static final int OTHER_FLAG = 0x00000400;

    private static final class FakeWindow implements TokenWindowGuard.SecureWindow {
        int flags;
        final List<Integer> setCalls = new ArrayList<>();

        FakeWindow(int flags) {
            this.flags = flags;
        }

        @Override
        public int getFlags() {
            return flags;
        }

        @Override
        public void setFlags(int flags) {
            this.flags = flags;
            setCalls.add(flags);
        }
    }

    @Test public void acquireSetsSecureBeforeRestoringOnlyTheOwnedBit() {
        TokenWindowGuard guard = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(OTHER_FLAG);
        TokenWindowGuard.Lease lease = guard.acquire(window);
        assertEquals(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, window.flags);
        assertEquals(1, guard.activeLeases(window));

        lease.release();
        assertEquals("only FLAG_SECURE is restored; other flags stay intact",
                OTHER_FLAG, window.flags);
        assertEquals(0, guard.activeLeases(window));
        assertFalse(guard.hasActiveLeases());
        for (int flags : window.setCalls) {
            assertTrue("guard never wipes unrelated window flags", (flags & OTHER_FLAG) != 0);
        }
    }

    @Test public void overlappingOwnersCannotClearSecurePrematurely() {
        TokenWindowGuard guard = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(OTHER_FLAG);

        TokenWindowGuard.Lease first = guard.acquire(window);
        TokenWindowGuard.Lease second = guard.acquire(window);
        assertEquals(2, guard.activeLeases(window));
        assertEquals(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, window.flags);

        first.release();
        assertEquals("second owner still holds the lease",
                OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, window.flags);
        assertEquals(1, guard.activeLeases(window));

        second.release();
        assertEquals(OTHER_FLAG, window.flags);
        assertEquals(0, guard.activeLeases(window));
    }

    @Test public void preexistingSecureBitIsPreservedAfterLastRelease() {
        TokenWindowGuard guard = new TokenWindowGuard();
        int initial = OTHER_FLAG | TokenWindowGuard.FLAG_SECURE;
        FakeWindow window = new FakeWindow(initial);

        TokenWindowGuard.Lease lease = guard.acquire(window);
        assertEquals(initial, window.flags);
        assertTrue("already-secure window needs no write", window.setCalls.isEmpty());

        lease.release();
        assertEquals("original secure bit stays set", initial, window.flags);
        assertTrue("release cannot clear a preexisting secure flag", window.setCalls.isEmpty());
    }

    @Test public void releaseRestoresPreexistingSecureBitIfClearedWhileLeased() {
        TokenWindowGuard guard = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(TokenWindowGuard.FLAG_SECURE | OTHER_FLAG);
        TokenWindowGuard.Lease lease = guard.acquire(window);

        window.flags = OTHER_FLAG;
        lease.release();
        assertEquals("original secure bit is restored on last release",
                TokenWindowGuard.FLAG_SECURE | OTHER_FLAG, window.flags);
    }

    @Test public void windowsAreTrackedIndependently() {
        TokenWindowGuard guard = new TokenWindowGuard();
        FakeWindow first = new FakeWindow(OTHER_FLAG);
        FakeWindow second = new FakeWindow(0);

        TokenWindowGuard.Lease firstLease = guard.acquire(first);
        TokenWindowGuard.Lease secondLease = guard.acquire(second);
        assertEquals(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, first.flags);
        assertEquals(TokenWindowGuard.FLAG_SECURE, second.flags);

        firstLease.release();
        assertEquals(OTHER_FLAG, first.flags);
        assertEquals("second window remains secure", TokenWindowGuard.FLAG_SECURE, second.flags);
        assertEquals(1, guard.activeLeases(second));

        secondLease.release();
        assertEquals(0, second.flags);
        assertFalse(guard.hasActiveLeases());
    }

    @Test public void doubleReleaseAndStaleLeaseAreNoOps() {
        TokenWindowGuard guard = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(OTHER_FLAG);

        TokenWindowGuard.Lease first = guard.acquire(window);
        first.release();
        assertTrue(first.isReleased());
        int callsAfterRelease = window.setCalls.size();
        first.release();
        first.close();
        assertEquals(callsAfterRelease, window.setCalls.size());
        assertEquals(OTHER_FLAG, window.flags);

        TokenWindowGuard.Lease fresh = guard.acquire(window);
        first.release();
        assertEquals("stale lease cannot release a new owner's flag",
                OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, window.flags);
        fresh.release();
        assertEquals(OTHER_FLAG, window.flags);
    }

    @Test public void overlappingAcquireReappliesSecureIfExternallyCleared() {
        TokenWindowGuard guard = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(OTHER_FLAG);

        TokenWindowGuard.Lease first = guard.acquire(window);
        window.flags = OTHER_FLAG;
        TokenWindowGuard.Lease second = guard.acquire(window);
        assertEquals(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, window.flags);
        assertEquals(2, guard.activeLeases(window));

        first.release();
        assertEquals(OTHER_FLAG | TokenWindowGuard.FLAG_SECURE, window.flags);
        second.release();
        assertEquals(OTHER_FLAG, window.flags);
    }

    @Test public void closeReleasesLeaseAndSharedGuardIsSingleton() {
        TokenWindowGuard guard = new TokenWindowGuard();
        FakeWindow window = new FakeWindow(OTHER_FLAG);
        TokenWindowGuard.Lease lease = guard.acquire(window);
        assertNotNull(lease.getWindow());
        assertSame(window, lease.getWindow());
        lease.close();
        assertTrue(lease.isReleased());
        assertEquals(OTHER_FLAG, window.flags);

        assertSame(TokenWindowGuard.shared(), TokenWindowGuard.shared());
    }

    @Test public void distinctGuardInstancesDoNotShareOwnershipState() {
        FakeWindow window = new FakeWindow(OTHER_FLAG);
        TokenWindowGuard first = new TokenWindowGuard();
        TokenWindowGuard second = new TokenWindowGuard();
        assertNotSame(first, second);
        TokenWindowGuard.Lease firstLease = first.acquire(window);
        assertEquals(1, first.activeLeases(window));
        assertEquals(0, second.activeLeases(window));

        firstLease.release();
        assertEquals(0, first.activeLeases(window));
        assertEquals(OTHER_FLAG, window.flags);
    }
}
