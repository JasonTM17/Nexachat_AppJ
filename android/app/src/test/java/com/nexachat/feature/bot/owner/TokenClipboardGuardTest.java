package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.support.TokenClipboardGuard;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.LongSupplier;
import org.junit.Test;

public final class TokenClipboardGuardTest {
    private static final String TOKEN = "nxb_11111111-1111-4111-8111-111111111111.owned_secret_value";

    private static final class Clock implements LongSupplier {
        long now;

        @Override
        public long getAsLong() {
            return now;
        }
    }

    private static final class FakeClipboard implements TokenClipboardGuard.ClipboardPort {
        String label = "";
        String text = "";
        boolean present;
        boolean sensitive;
        boolean api33;
        int writes;
        int clears;
        int reads;
        boolean readable = true;
        RuntimeException writeFailure;

        @Override
        public void setSensitiveText(CharSequence text, String label, boolean api33Plus) {
            if (writeFailure != null) {
                throw writeFailure;
            }
            writes++;
            this.text = text.toString();
            this.label = label;
            this.present = true;
            this.sensitive = true;
            this.api33 = api33Plus;
        }

        @Override
        public TokenClipboardGuard.Clip read() {
            reads++;
            if (!readable || !present) {
                return null;
            }
            return new TokenClipboardGuard.Clip(label, text);
        }

        @Override
        public void clear() {
            clears++;
            present = false;
            label = "";
            text = "";
        }

        void userCopies(String newText, String newLabel) {
            present = true;
            text = newText;
            label = newLabel;
            sensitive = false;
        }
    }

    @Test public void copyIsSensitiveWithOpaqueNonceOnApi33AndLiteralOlder() {
        Clock clock = new Clock();
        FakeClipboard api33Clip = new FakeClipboard();
        TokenClipboardGuard api33 = new TokenClipboardGuard(api33Clip, clock, true);
        assertTrue(api33.copy(TOKEN));
        assertTrue(api33Clip.sensitive);
        assertTrue(api33Clip.api33);
        assertEquals(TOKEN, api33Clip.text);
        assertFalse("clip label must be an opaque nonce, never the token",
                api33Clip.label.equals(TOKEN));
        assertFalse(api33Clip.label.isEmpty());
        assertFalse(api33Clip.label.contains("owned_secret"));
        assertTrue(api33.hasOwnedClip());
        assertFalse(api33.toString().contains(TOKEN));
        assertFalse(api33.toString().contains("owned_secret"));

        FakeClipboard olderClip = new FakeClipboard();
        TokenClipboardGuard older = new TokenClipboardGuard(olderClip, clock, false);
        assertTrue(older.copy(TOKEN));
        assertTrue(olderClip.sensitive);
        assertFalse("pre-API-33 copy uses the literal sensitive extra path",
                olderClip.api33);
        assertFalse(olderClip.label.equals(TOKEN));
    }

    @Test public void deadlineIs120SecondsFromLastCopyAndClearsOnlyOwnedClip() {
        Clock clock = new Clock();
        FakeClipboard clipboard = new FakeClipboard();
        TokenClipboardGuard guard = new TokenClipboardGuard(clipboard, clock, true);
        assertTrue(guard.copy(TOKEN));

        clock.now = 119_999L;
        assertFalse(guard.expireIfDue());
        assertEquals(0, clipboard.clears);
        assertTrue(guard.hasOwnedClip());

        // A second copy restarts the 120s window from this last copy.
        clock.now = 60_000L;
        assertTrue(guard.copy(TOKEN));
        clock.now = 120_000L;
        assertFalse("old deadline refreshed by last copy", guard.expireIfDue());
        clock.now = 179_999L;
        assertFalse(guard.expireIfDue());
        assertEquals(0, clipboard.clears);

        clock.now = 180_000L;
        assertTrue(guard.expireIfDue());
        assertEquals(1, clipboard.clears);
        assertFalse(clipboard.present);
        assertFalse(guard.hasOwnedClip());
        assertFalse("cleanup is one-shot", guard.expireIfDue());
        assertEquals(1, clipboard.clears);
    }

    @Test public void dismissAndBackgroundLeaveClipForExternalPaste() {
        Clock clock = new Clock();
        FakeClipboard clipboard = new FakeClipboard();
        TokenClipboardGuard guard = new TokenClipboardGuard(clipboard, clock, true);
        assertTrue(guard.copy(TOKEN));

        guard.onDismiss();
        guard.onBackground();
        assertEquals("ordinary dismiss/background never clears the clipboard",
                0, clipboard.clears);
        assertEquals("clipboard writes only from the explicit copy", 1, clipboard.writes);
        assertTrue(clipboard.present);
        assertEquals(TOKEN, clipboard.text);
        assertFalse("backgrounding must not read the clipboard", clipboard.reads > 0);

        clock.now = 30_000L;
        assertFalse(guard.expireIfDue());
        assertEquals(TOKEN, clipboard.text);
        assertTrue(guard.hasOwnedClip());
    }

    @Test public void newerUserClipIsNeverClearedOnExpiryOrSessionChange() {
        Clock clock = new Clock();
        FakeClipboard clipboard = new FakeClipboard();
        TokenClipboardGuard guard = new TokenClipboardGuard(clipboard, clock, true);
        assertTrue(guard.copy(TOKEN));

        clipboard.userCopies("user note", "user-label");
        clock.now = TokenClipboardGuard.EXPIRY_MS + 1;
        assertFalse("changed clip is not owned", guard.expireIfDue());
        assertEquals(0, clipboard.clears);
        assertEquals("user note", clipboard.text);
        assertFalse(guard.hasOwnedClip());

        assertTrue(guard.copy(TOKEN));
        clipboard.userCopies(TOKEN, "different-label");
        clock.now += TokenClipboardGuard.EXPIRY_MS;
        assertFalse("same text with another label is not owned", guard.expireIfDue());
        assertEquals(0, clipboard.clears);
        assertFalse(guard.hasOwnedClip());

        assertTrue(guard.copy(TOKEN));
        clipboard.userCopies("fresh user clip", "another-user-label");
        assertFalse(guard.onSessionChanged());
        assertEquals(0, clipboard.clears);
        assertEquals("fresh user clip", clipboard.text);
        assertFalse(guard.hasOwnedClip());
    }

    @Test public void unreadableClipOnExpiryRetriesOnResume() {
        Clock clock = new Clock();
        FakeClipboard clipboard = new FakeClipboard();
        TokenClipboardGuard guard = new TokenClipboardGuard(clipboard, clock, true);
        assertTrue(guard.copy(TOKEN));

        clipboard.readable = false;
        clock.now = TokenClipboardGuard.EXPIRY_MS;
        assertFalse("background/unreadable clipboard cannot be cleared yet",
                guard.expireIfDue());
        assertTrue("owned state is retained for resume retry", guard.hasOwnedClip());
        assertEquals(0, clipboard.clears);

        assertFalse(guard.onResume());
        assertTrue(guard.hasOwnedClip());

        clipboard.readable = true;
        assertTrue("resume clears the still-owned expired clip", guard.onResume());
        assertEquals(1, clipboard.clears);
        assertFalse(guard.hasOwnedClip());
        assertEquals("", clipboard.text);
    }

    @Test public void sessionChangeClearsOwnedClipAndDropsUnreadableState() {
        Clock clock = new Clock();
        FakeClipboard clipboard = new FakeClipboard();
        TokenClipboardGuard guard = new TokenClipboardGuard(clipboard, clock, true);
        assertTrue(guard.copy(TOKEN));
        assertTrue(guard.onSessionChanged());
        assertEquals(1, clipboard.clears);
        assertFalse(clipboard.present);
        assertFalse(guard.hasOwnedClip());
        assertFalse("nothing to clear twice", guard.onSessionChanged());

        assertTrue(guard.copy(TOKEN));
        clipboard.readable = false;
        assertFalse(guard.onSessionChanged());
        assertFalse("unreadable session cleanup drops ownership best-effort",
                guard.hasOwnedClip());
        assertEquals(1, clipboard.clears);
        clipboard.readable = true;
        assertFalse("ownership is gone; later expiry cannot clear anything",
                guard.expireIfDue());
    }

    @Test public void emptyTokenAndWriteFailureNeverOwnClip() {
        Clock clock = new Clock();
        FakeClipboard clipboard = new FakeClipboard();
        TokenClipboardGuard guard = new TokenClipboardGuard(clipboard, clock, true);
        assertFalse(guard.copy(null));
        assertFalse(guard.copy(""));
        assertEquals(0, clipboard.writes);
        assertFalse(guard.hasOwnedClip());

        clipboard.writeFailure = new SecurityException("clipboard denied");
        assertFalse(guard.copy(TOKEN));
        assertFalse(guard.hasOwnedClip());
        assertEquals(0, clipboard.writes);

        clipboard.writeFailure = null;
        assertTrue(guard.copy(TOKEN));
        clipboard.writeFailure = new RuntimeException("denied");
        assertFalse(guard.copy("second_token"));
        assertTrue("failed rewrite leaves the previous owned clip tracked",
                guard.hasOwnedClip());
        assertEquals(TOKEN, clipboard.text);
    }

    @Test public void noPersistedStateOrTokenStorage() throws Exception {
        assertFalse(java.io.Serializable.class.isAssignableFrom(TokenClipboardGuard.class));
        for (Field field : TokenClipboardGuard.class.getDeclaredFields()) {
            String type = field.getType().getName();
            String name = field.getName().toLowerCase(java.util.Locale.ROOT);
            assertFalse("no persisted preferences field", type.contains("SharedPreferences"));
            assertFalse("no file-backed cleanup state", type.contains("File"));
            assertFalse("no token storage field", name.contains("token"));
            assertFalse("no static owned cleanup state",
                    Modifier.isStatic(field.getModifiers())
                            && name.contains("owned"));
        }
        for (Field field : Class.forName(
                TokenClipboardGuard.class.getName() + "$OwnedClip")
                .getDeclaredFields()) {
            assertFalse("owned state stores no token string",
                    field.getName().toLowerCase(java.util.Locale.ROOT).contains("token"));
            assertFalse("fingerprint must be raw bytes, not token text",
                    field.getType() == String.class && field.getName().contains("fingerprint"));
        }

        String source = readSource("src/main/java/com/nexachat/feature/bot/owner/support/TokenClipboardGuard.java");
        assertFalse(source.contains("SharedPreferences"));
        assertFalse(source.contains("getSharedPreferences"));
        assertFalse(source.contains("FileOutputStream"));
        assertFalse(source.contains("DataStore"));
        assertFalse(source.contains("android.util.Log"));
        assertTrue(source.contains("EXTRA_IS_SENSITIVE"));
        assertTrue(source.contains("android.content.extra.IS_SENSITIVE"));
        assertTrue(source.contains("120_000L"));
    }

    private static String readSource(String relative) throws Exception {
        for (String prefix : new String[] {"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
