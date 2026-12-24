package com.nexachat.feature.bot.owner.support;

import android.view.Window;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Per-window owned {@code FLAG_SECURE} leases shared by credential surfaces
 * (fresh-token receipt and the transient secret editor). The original secure
 * bit is captured once per window; overlapping owners share a refcount so no
 * owner can clear the flag while another still holds a lease. Only the bit
 * this guard added is ever restored, and other window flags are always kept.
 */
public final class TokenWindowGuard {
    /** WindowManager.LayoutParams.FLAG_SECURE; kept local so pure JVM seams work. */
    public static final int FLAG_SECURE = 0x00002000;

    private static final TokenWindowGuard SHARED = new TokenWindowGuard();

    /** Minimal window seam for JVM ownership tests. */
    public interface SecureWindow {
        int getFlags();
        void setFlags(int flags);
    }

    private static final class WindowState {
        final boolean originallySecure;
        int leases;

        WindowState(boolean originallySecure) {
            this.originallySecure = originallySecure;
        }
    }

    private final Object lock = new Object();
    private final Map<SecureWindow, WindowState> states = new HashMap<>();

    public TokenWindowGuard() {
    }

    /** Shared guard used by every credential surface in the process. */
    @NonNull
    public static TokenWindowGuard shared() {
        return SHARED;
    }

    /** Adapts an Android {@link Window} to the guard seam. */
    @NonNull
    public static SecureWindow forWindow(@NonNull Window window) {
        return new AndroidWindow(window);
    }

    /**
     * Acquires an owned secure lease and applies {@code FLAG_SECURE} before the
     * caller binds credential material. Re-entrant/overlapping leases reuse the
     * originally captured secure bit.
     */
    @NonNull
    public Lease acquire(@NonNull SecureWindow window) {
        Objects.requireNonNull(window, "window");
        synchronized (lock) {
            WindowState state = states.get(window);
            int current = window.getFlags();
            if (state == null) {
                state = new WindowState((current & FLAG_SECURE) != 0);
                states.put(window, state);
            }
            if ((current & FLAG_SECURE) == 0) {
                window.setFlags(current | FLAG_SECURE);
            }
            state.leases++;
            return new Lease(this, window);
        }
    }

    private void release(@NonNull Lease lease) {
        synchronized (lock) {
            if (lease.released || lease.owner != this) {
                return;
            }
            lease.released = true;
            WindowState state = states.get(lease.window);
            if (state == null) {
                return;
            }
            state.leases--;
            if (state.leases > 0) {
                return;
            }
            states.remove(lease.window);
            int current = lease.window.getFlags();
            int restored = state.originallySecure
                    ? (current | FLAG_SECURE)
                    : (current & ~FLAG_SECURE);
            if (restored != current) {
                lease.window.setFlags(restored);
            }
        }
    }

    /** Number of active owned leases for {@code window}; zero when untracked. */
    public int activeLeases(@NonNull SecureWindow window) {
        synchronized (lock) {
            WindowState state = states.get(window);
            return state == null ? 0 : state.leases;
        }
    }

    public boolean hasActiveLeases() {
        synchronized (lock) {
            return !states.isEmpty();
        }
    }

    /** An owned lease; releasing it twice or after the guard is exhausted is a no-op. */
    public static final class Lease implements AutoCloseable {
        private final TokenWindowGuard owner;
        private final SecureWindow window;
        private boolean released;

        private Lease(TokenWindowGuard owner, SecureWindow window) {
            this.owner = owner;
            this.window = window;
        }

        public SecureWindow getWindow() {
            return window;
        }

        public boolean isReleased() {
            return released;
        }

        @Override
        public void close() {
            release();
        }

        public void release() {
            owner.release(this);
        }
    }

    private static final class AndroidWindow implements SecureWindow {
        private final Window window;

        AndroidWindow(@NonNull Window window) {
            this.window = Objects.requireNonNull(window, "window");
        }

        @Override
        public int getFlags() {
            return window.getAttributes().flags;
        }

        @Override
        public void setFlags(int flags) {
            window.setFlags(flags, 0xFFFFFFFF);
        }

        @Override
        public boolean equals(@Nullable Object other) {
            return other instanceof AndroidWindow && ((AndroidWindow) other).window == window;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(window);
        }
    }
}
