package com.nexachat.feature.groupcall.model;

import android.webkit.WebView;
import androidx.annotation.Nullable;
import java.util.Locale;
/**
 * Debug-only diagnostics for the group-call WebView. Release builds
 * ({@code BuildConfig.DEBUG == false}) never enable WebView remote debugging
 * and never forward script console messages to logcat.
 */
public final class GroupCallDiagnostics {
    public static final int MAX_CONSOLE_CHARS = 240;
    public static final int MAX_LEVEL_CHARS = 16;
    public static final int MAX_SOURCE_CHARS = 48;
    public static final int CONSOLE_BURST = 12;
    public static final long CONSOLE_WINDOW_MS = 1_000L;

    private final boolean debug;
    private long windowStartMs = Long.MIN_VALUE;
    private int windowCount;

    public GroupCallDiagnostics(boolean debug) {
        this.debug = debug;
    }

    public boolean enabled() {
        return debug;
    }

    /** Enables Chrome DevTools inspection of the WebView; a no-op in release builds. */
    public void enableWebViewDebugging() {
        if (!debug) return;
        WebView.setWebContentsDebuggingEnabled(true);
    }

    /**
     * Formats one script console message for {@link GroupCallLog}, or returns
     * {@code null} in release builds, for null messages, or when the burst rate
     * limit is exceeded. Whitespace is collapsed, control characters are
     * dropped, and fields are capped so a message cannot flood or spoof logcat.
     */
    @Nullable
    public String consoleLine(
            @Nullable String level,
            @Nullable String message,
            @Nullable String source,
            int line) {
        return consoleLine(level, message, source, line, System.currentTimeMillis());
    }

    @Nullable
    public String consoleLine(
            @Nullable String level,
            @Nullable String message,
            @Nullable String source,
            int line,
            long nowMs) {
        if (!debug || message == null) return null;
        if (windowStartMs == Long.MIN_VALUE || nowMs < windowStartMs
                || nowMs - windowStartMs >= CONSOLE_WINDOW_MS) {
            windowStartMs = nowMs;
            windowCount = 0;
        }
        if (windowCount >= CONSOLE_BURST) return null;
        windowCount += 1;
        String safeLevel = level == null
                ? ""
                : bounded(level, MAX_LEVEL_CHARS).toUpperCase(Locale.ROOT);
        StringBuilder out = new StringBuilder("console");
        if (!safeLevel.isEmpty()) out.append(' ').append(safeLevel);
        String safeSource = sourceName(source);
        if (!safeSource.isEmpty()) {
            out.append(" @").append(safeSource).append(':').append(Math.max(0, line));
        }
        out.append(": ").append(bounded(message, MAX_CONSOLE_CHARS));
        return out.toString();
    }

    private static String sourceName(@Nullable String source) {
        if (source == null || source.isBlank()) return "";
        String value = source.trim();
        int separator = Math.max(value.lastIndexOf('/'), value.lastIndexOf('\\'));
        if (separator >= 0 && separator + 1 < value.length()) {
            value = value.substring(separator + 1);
        }
        return bounded(value, MAX_SOURCE_CHARS);
    }

    /** Collapses whitespace/control characters and caps length with an ASCII ellipsis. */
    private static String bounded(String text, int maxChars) {
        StringBuilder out = new StringBuilder();
        boolean pendingSpace = false;
        boolean truncated = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                if (out.length() > 0) pendingSpace = true;
                continue;
            }
            int needed = (pendingSpace ? 1 : 0) + 1;
            if (out.length() + needed > maxChars) {
                truncated = true;
                break;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.append(c);
        }
        if (truncated) {
            if (maxChars >= 3) out.setLength(Math.min(out.length(), maxChars - 3));
            out.append("...");
        }
        return out.toString();
    }
}
