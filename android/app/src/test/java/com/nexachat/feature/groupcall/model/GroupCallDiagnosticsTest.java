package com.nexachat.feature.groupcall.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Test;
/** JVM contract for the debug-only group-call WebView diagnostics gate. */
public final class GroupCallDiagnosticsTest {

    @Test
    public void releaseGateDisablesDebuggingAndConsoleForwarding() {
        GroupCallDiagnostics release = new GroupCallDiagnostics(false);
        assertFalse(release.enabled());
        // Must be a no-op: invoking the stubbed Android WebView API would throw.
        release.enableWebViewDebugging();
        assertNull(release.consoleLine("ERROR", "boom", "group-call.js", 12, 0L));
        assertNull(release.consoleLine("LOG", "joined", null, -1, 0L));
    }

    @Test
    public void debugGateFormatsConciseSingleLineConsoleMessages() {
        GroupCallDiagnostics debug = new GroupCallDiagnostics(true);
        assertTrue(debug.enabled());
        String line = debug.consoleLine("error", "  peer\n\tfailed   now  ",
                "https://appassets.androidplatform.net/group-call/group-call.js", 42, 0L);
        assertEquals("console ERROR @group-call.js:42: peer failed now", line);
        assertNull(debug.consoleLine("LOG", null, "group-call.js", 1, 0L));
        String noSource = debug.consoleLine("warn", "no source", "  ", -4, 0L);
        assertEquals("console WARN: no source", noSource);
        String noLevel = debug.consoleLine(null, "only message", "group-call.js", 7, 0L);
        assertEquals("console @group-call.js:7: only message", noLevel);
    }

    @Test
    public void debugGateCapsMessageAndSourceLength() {
        GroupCallDiagnostics debug = new GroupCallDiagnostics(true);
        String longMessage = "x".repeat(GroupCallDiagnostics.MAX_CONSOLE_CHARS + 80);
        String line = debug.consoleLine("LOG", longMessage, "group-call.js", 1, 0L);
        String prefix = "console LOG @group-call.js:1: ";
        assertNotNull(line);
        assertTrue(line.startsWith(prefix));
        String body = line.substring(prefix.length());
        assertEquals(GroupCallDiagnostics.MAX_CONSOLE_CHARS, body.length());
        assertTrue(body.endsWith("..."));

        String longSource = "s".repeat(GroupCallDiagnostics.MAX_SOURCE_CHARS + 20) + ".js";
        String sourced = debug.consoleLine("LOG", "m", "/assets/" + longSource, 2, 0L);
        assertNotNull(sourced);
        int sourceStart = sourced.indexOf('@') + 1;
        int sourceEnd = sourced.indexOf(':', sourceStart);
        assertTrue(sourceEnd > sourceStart);
        assertEquals(GroupCallDiagnostics.MAX_SOURCE_CHARS, sourceEnd - sourceStart);
        assertTrue(sourced.substring(sourceStart, sourceEnd).endsWith("..."));
    }

    @Test
    public void debugGateRateLimitsConsoleBurstPerWindow() {
        GroupCallDiagnostics debug = new GroupCallDiagnostics(true);
        int accepted = 0;
        for (int i = 0; i < GroupCallDiagnostics.CONSOLE_BURST + 5; i++) {
            if (debug.consoleLine("LOG", "m" + i, "group-call.js", 1, 5_000L) != null) {
                accepted++;
            }
        }
        assertEquals(GroupCallDiagnostics.CONSOLE_BURST, accepted);

        long nextWindow = 5_000L + GroupCallDiagnostics.CONSOLE_WINDOW_MS;
        for (int i = 0; i < GroupCallDiagnostics.CONSOLE_BURST; i++) {
            assertNotNull("burst " + i + " in new window",
                    debug.consoleLine("LOG", "n" + i, "group-call.js", 1, nextWindow));
        }
        assertNull(debug.consoleLine("LOG", "over", "group-call.js", 1, nextWindow));
    }
}
