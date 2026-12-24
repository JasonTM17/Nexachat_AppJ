package com.nexachat.feature.chat.live.model;

import java.util.Locale;
/**
 * Pure decisions for ephemeral live-location sharing, mirroring the server
 * contract: three allow-listed session durations, a minimum interval between
 * position updates, an absolute expiry a client can finalize from without a
 * round-trip after a server restart, and the frame statuses that end a session.
 * No Android types, so every rule is unit-testable on the JVM.
 */
public final class LiveLocationRules {

    /** The durations the server accepts, shortest first. */
    public static final long[] ALLOWED_DURATIONS_SECONDS = {900L, 3600L, 28800L};
    public static final long DEFAULT_DURATION_SECONDS = 900L;
    /** Server default of {@code nexachat.location-live.update-min-interval-ms}. */
    public static final long UPDATE_MIN_INTERVAL_MILLIS = 3000L;
    /** How often a sharing client offers a new position; never below the server minimum. */
    public static final long UPDATE_CADENCE_MILLIS = 5000L;
    /** The server rejects a coordinate outside these bounds or a non-finite one. */
    private static final double MAX_LATITUDE = 90.0;
    private static final double MAX_LONGITUDE = 180.0;
    private static final int COORDINATE_FRACTION_DIGITS = 6;
    private static final long MILLIS_PER_SECOND = 1000L;

    private LiveLocationRules() {
        // Rules only.
    }

    public static boolean isAllowedDuration(long durationSeconds) {
        for (long allowed : ALLOWED_DURATIONS_SECONDS) {
            if (allowed == durationSeconds) {
                return true;
            }
        }
        return false;
    }

    public static boolean isValidCoordinate(double lat, double lon) {
        return Double.isFinite(lat) && Double.isFinite(lon)
                && Math.abs(lat) <= MAX_LATITUDE && Math.abs(lon) <= MAX_LONGITUDE;
    }

    /** Rounds to the six fraction digits the wire format carries. */
    public static double roundCoordinate(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        double scale = Math.pow(10, COORDINATE_FRACTION_DIGITS);
        return Math.round(value * scale) / scale;
    }

    /** True once the server minimum interval has elapsed since the last update. */
    public static boolean canSendUpdate(long lastUpdateMillis, long nowMillis) {
        return nowMillis - lastUpdateMillis >= UPDATE_MIN_INTERVAL_MILLIS;
    }

    /** How long to wait before the next update is allowed; 0 when it is due now. */
    public static long updateDelayMillis(long lastUpdateMillis, long nowMillis) {
        long elapsed = nowMillis - lastUpdateMillis;
        return elapsed >= UPDATE_MIN_INTERVAL_MILLIS ? 0L : UPDATE_MIN_INTERVAL_MILLIS - elapsed;
    }

    /**
     * The sharing loop period for a server-configured minimum interval: the
     * cadence, raised to the server minimum when an operator configured a
     * longer one, so a client never polls straight into a 429.
     */
    public static long sharingPeriodMillis(long serverUpdateMinIntervalMillis) {
        return Math.max(UPDATE_CADENCE_MILLIS, serverUpdateMinIntervalMillis);
    }

    /** The session is over at the absolute expiry, without asking the server. */
    public static boolean isExpired(long expiresAtEpochMillis, long nowMillis) {
        return nowMillis >= expiresAtEpochMillis;
    }

    /** Whole seconds left, rounded up so the final second reads 1 rather than 0. */
    public static long remainingSeconds(long expiresAtEpochMillis, long nowMillis) {
        long millis = expiresAtEpochMillis - nowMillis;
        if (millis <= 0L) {
            return 0L;
        }
        return (millis + MILLIS_PER_SECOND - 1L) / MILLIS_PER_SECOND;
    }

    /** Digits-only countdown, so no localized string is needed for the timer. */
    public static String formatRemaining(long remainingSeconds) {
        long bounded = Math.max(0L, remainingSeconds);
        long hours = bounded / 3600L;
        long minutes = (bounded % 3600L) / 60L;
        long seconds = bounded % 60L;
        return hours > 0L
                ? String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
                : String.format(Locale.ROOT, "%02d:%02d", minutes, seconds);
    }

    /** A STOPPED or EXPIRED frame ends the session; ACTIVE keeps it running. */
    public static boolean endsSession(String status) {
        return "STOPPED".equals(status) || "EXPIRED".equals(status);
    }

    /** Frames of another session (or of another sharer) must not move this one. */
    public static boolean matchesSession(String frameSessionId, String activeSessionId) {
        return activeSessionId != null && activeSessionId.equals(frameSessionId);
    }
}
