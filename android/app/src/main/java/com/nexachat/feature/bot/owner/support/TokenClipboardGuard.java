package com.nexachat.feature.bot.owner.support;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.PersistableBundle;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Owned, best-effort clipboard lifetime for a freshly issued bot token. The
 * copy is marked sensitive (framework extra on API 33+, literal hint on older
 * releases), carries an opaque in-memory nonce label plus a SHA-256
 * fingerprint, and expires 120 seconds after the last copy.
 *
 * <p>No token or cleanup state is persisted. Ordinary dismiss/background leaves
 * the clipboard alone so the owner can paste into an external client; cleanup
 * only clears a clip whose nonce and fingerprint still match this copy and
 * never removes a newer user clip. Process death ends cleanup (best effort).
 */
public final class TokenClipboardGuard {
    public static final long EXPIRY_MS = 120_000L;
    public static final String EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE";

    /** Snapshot of the current primary clip; label is the opaque owner nonce. */
    public record Clip(@NonNull String label, @NonNull String text) {
        public Clip {
            Objects.requireNonNull(label, "label");
            Objects.requireNonNull(text, "text");
        }
    }

    /** Clipboard seam so ownership/deadline behavior is testable on the JVM. */
    public interface ClipboardPort {
        void setSensitiveText(@NonNull CharSequence text, @NonNull String label,
                              boolean api33Plus);
        @Nullable Clip read();
        void clear();
    }

    private static final class OwnedClip {
        final String nonce;
        final byte[] fingerprint;
        final long expiresAtMs;

        OwnedClip(String nonce, byte[] fingerprint, long expiresAtMs) {
            this.nonce = nonce;
            this.fingerprint = fingerprint;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private final Object lock = new Object();
    private final ClipboardPort clipboard;
    private final LongSupplier clockMs;
    private final boolean api33Plus;
    @Nullable private OwnedClip owned;

    public TokenClipboardGuard(@NonNull ClipboardPort clipboard, @NonNull LongSupplier clockMs,
                               boolean api33Plus) {
        this.clipboard = Objects.requireNonNull(clipboard, "clipboard");
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.api33Plus = api33Plus;
    }

    /** Android clipboard adapter using the device API level for the extra. */
    @NonNull
    public static TokenClipboardGuard forSystem(@NonNull Context context) {
        ClipboardManager manager = context.getSystemService(ClipboardManager.class);
        if (manager == null) {
            throw new IllegalStateException("Clipboard service unavailable");
        }
        return new TokenClipboardGuard(new SystemClipboardPort(manager), System::currentTimeMillis,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU);
    }

    /**
     * Writes {@code token} as a sensitive clip owned by this guard and resets
     * the 120s deadline from this last copy. Returns false for empty tokens or
     * clipboard write failures.
     */
    public boolean copy(@Nullable CharSequence token) {
        if (token == null || token.length() == 0) {
            return false;
        }
        String text = token.toString();
        byte[] fingerprint = fingerprint(text);
        String nonce = UUID.randomUUID().toString();
        long expiresAt = clockMs.getAsLong() + EXPIRY_MS;
        synchronized (lock) {
            try {
                clipboard.setSensitiveText(text, nonce, api33Plus);
            } catch (RuntimeException failure) {
                Arrays.fill(fingerprint, (byte) 0);
                return false;
            }
            replaceOwnedLocked(new OwnedClip(nonce, fingerprint, expiresAt));
            return true;
        }
    }

    /**
     * Clears the clipboard only when the deadline elapsed and the current clip
     * still carries this copy's nonce and fingerprint. A user clip is never
     * removed; when the clipboard is unreadable the owned state is kept for a
     * later resume attempt.
     */
    public boolean expireIfDue() {
        synchronized (lock) {
            OwnedClip current = owned;
            if (current == null) {
                return false;
            }
            if (clockMs.getAsLong() < current.expiresAtMs) {
                return false;
            }
            return clearIfOwnedLocked(current, true);
        }
    }

    /** Resumes foreground reading: retries a due cleanup if the clip is readable. */
    public boolean onResume() {
        return expireIfDue();
    }

    /** Ordinary dialog dismiss leaves the clip for external paste. */
    public void onDismiss() {
        // No clipboard interaction by design.
    }

    /** Backgrounding scrubs the screen elsewhere; the clip is left for paste. */
    public void onBackground() {
        // No clipboard interaction by design; do not read while backgrounded.
    }

    /**
     * Session change clears the owned clip when readable, otherwise drops the
     * in-memory ownership without touching whatever is on the clipboard.
     */
    public boolean onSessionChanged() {
        synchronized (lock) {
            OwnedClip current = owned;
            if (current == null) {
                return false;
            }
            return clearIfOwnedLocked(current, false);
        }
    }

    public boolean hasOwnedClip() {
        synchronized (lock) {
            return owned != null;
        }
    }

    private boolean clearIfOwnedLocked(OwnedClip current, boolean keepWhenUnavailable) {
        Clip snapshot;
        try {
            snapshot = clipboard.read();
        } catch (RuntimeException failure) {
            snapshot = null;
        }
        if (snapshot == null) {
            if (!keepWhenUnavailable) {
                dropOwnedLocked();
            }
            return false;
        }
        if (!current.nonce.equals(snapshot.label())
                || !MessageDigest.isEqual(current.fingerprint, fingerprint(snapshot.text()))) {
            dropOwnedLocked();
            return false;
        }
        try {
            clipboard.clear();
        } catch (RuntimeException ignored) {
            // Best effort: the clip may have become unreadable between read and clear.
        }
        dropOwnedLocked();
        return true;
    }

    private void replaceOwnedLocked(@NonNull OwnedClip next) {
        dropOwnedLocked();
        owned = next;
    }

    private void dropOwnedLocked() {
        OwnedClip current = owned;
        if (current != null) {
            Arrays.fill(current.fingerprint, (byte) 0);
        }
        owned = null;
    }

    private static byte[] fingerprint(@NonNull String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 unavailable", failure);
        }
    }

    @Override
    public String toString() {
        synchronized (lock) {
            return "TokenClipboardGuard[owned=" + (owned != null)
                    + ", api33Plus=" + api33Plus + "]";
        }
    }

    private static final class SystemClipboardPort implements ClipboardPort {
        private static final String LEGACY_SENSITIVE_EXTRA = "android.content.extra.IS_SENSITIVE";
        private final ClipboardManager manager;

        SystemClipboardPort(@NonNull ClipboardManager manager) {
            this.manager = manager;
        }

        @Override
        public void setSensitiveText(@NonNull CharSequence text, @NonNull String label,
                                     boolean api33Plus) {
            ClipData clip = ClipData.newPlainText(label, text);
            PersistableBundle extras = new PersistableBundle();
            if (api33Plus) {
                extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            } else {
                extras.putBoolean(LEGACY_SENSITIVE_EXTRA, true);
            }
            clip.getDescription().setExtras(extras);
            manager.setPrimaryClip(clip);
        }

        @Nullable
        @Override
        public Clip read() {
            try {
                if (!manager.hasPrimaryClip()) {
                    return null;
                }
                ClipData clip = manager.getPrimaryClip();
                if (clip == null || clip.getItemCount() == 0) {
                    return null;
                }
                CharSequence text = clip.getItemAt(0).getText();
                if (text == null) {
                    return null;
                }
                CharSequence label = clip.getDescription().getLabel();
                return new Clip(label == null ? "" : label.toString(), text.toString());
            } catch (RuntimeException unavailable) {
                return null;
            }
        }

        @Override
        public void clear() {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    manager.clearPrimaryClip();
                } else {
                    manager.setPrimaryClip(ClipData.newPlainText("", ""));
                }
            } catch (RuntimeException ignored) {
                // Best effort only.
            }
        }
    }
}
