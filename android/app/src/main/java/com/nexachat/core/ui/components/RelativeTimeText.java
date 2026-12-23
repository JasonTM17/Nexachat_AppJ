package com.nexachat.core.ui.components;

import android.content.Context;
import android.text.format.DateUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.nexachat.R;
import java.time.Instant;

/**
 * Relative timestamps for list rows (activity, notices, feed posts, comments).
 * Fresh items use the shared localized "Just now" label instead of the platform
 * formatter's awkward "0 minutes ago"; older items keep the platform relative span.
 */
public final class RelativeTimeText {

    private static final long FUTURE_SKEW_TOLERANCE_MS = 30_000L;
    private static final java.util.concurrent.ConcurrentHashMap<java.util.Locale,
            android.icu.text.RelativeDateTimeFormatter> FORMATTERS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private RelativeTimeText() {
    }

    /** Fresh (under a minute) or within bounded future clock skew; invalid epochs are never fresh. */
    public static boolean isJustNow(long epochMs, long nowMs) {
        return epochMs > 0L && epochMs - nowMs <= FUTURE_SKEW_TOLERANCE_MS
                && ChatTimeRules.isJustNow(epochMs, nowMs);
    }

    /** The shared just-now label, or {@code null} when the caller should fall back. */
    @Nullable
    public static String justNowLabel(long epochMs, long nowMs, @NonNull String justNow) {
        return isJustNow(epochMs, nowMs) ? justNow : null;
    }

    @NonNull
    public static CharSequence format(@NonNull Context context, long epochMs) {
        if (epochMs <= 0L) {
            return "";
        }
        long now = System.currentTimeMillis();
        String justNow = justNowLabel(epochMs, now, context.getString(R.string.time_just_now));
        if (justNow != null) {
            return justNow;
        }
        // DateUtils.getRelativeTimeSpanString uses Locale.getDefault() rather than the context
        // locale, which mixes languages before Locale.setDefault catches up on API 33+.
        java.util.Locale locale = context.getResources().getConfiguration().getLocales().size() > 0
                ? context.getResources().getConfiguration().getLocales().get(0)
                : java.util.Locale.getDefault();
        long diff = now - epochMs;
        double magnitude = Math.abs(diff);
        android.icu.text.RelativeDateTimeFormatter.RelativeUnit unit;
        double value;
        if (magnitude < DateUtils.HOUR_IN_MILLIS) {
            unit = android.icu.text.RelativeDateTimeFormatter.RelativeUnit.MINUTES;
            value = Math.max(1L, Math.round(magnitude / (double) DateUtils.MINUTE_IN_MILLIS));
        } else if (magnitude < DateUtils.DAY_IN_MILLIS) {
            unit = android.icu.text.RelativeDateTimeFormatter.RelativeUnit.HOURS;
            value = Math.max(1L, Math.round(magnitude / (double) DateUtils.HOUR_IN_MILLIS));
        } else if (magnitude < 7L * DateUtils.DAY_IN_MILLIS) {
            unit = android.icu.text.RelativeDateTimeFormatter.RelativeUnit.DAYS;
            value = Math.max(1L, Math.round(magnitude / (double) DateUtils.DAY_IN_MILLIS));
        } else if (magnitude < 28L * DateUtils.DAY_IN_MILLIS) {
            unit = android.icu.text.RelativeDateTimeFormatter.RelativeUnit.WEEKS;
            value = Math.max(1L, Math.round(magnitude / (double) (7L * DateUtils.DAY_IN_MILLIS)));
        } else if (magnitude < 365L * DateUtils.DAY_IN_MILLIS) {
            unit = android.icu.text.RelativeDateTimeFormatter.RelativeUnit.MONTHS;
            value = Math.max(1L, Math.round(magnitude / (double) (30L * DateUtils.DAY_IN_MILLIS)));
        } else {
            unit = android.icu.text.RelativeDateTimeFormatter.RelativeUnit.YEARS;
            value = Math.max(1L, Math.round(magnitude / (double) (365L * DateUtils.DAY_IN_MILLIS)));
        }
        android.icu.text.RelativeDateTimeFormatter formatter =
                FORMATTERS.computeIfAbsent(locale,
                        ignored -> android.icu.text.RelativeDateTimeFormatter.getInstance(locale));
        return formatter.format(value, diff >= 0L
                ? android.icu.text.RelativeDateTimeFormatter.Direction.LAST
                : android.icu.text.RelativeDateTimeFormatter.Direction.NEXT, unit);
    }

    @NonNull
    public static CharSequence formatIso(@NonNull Context context, @Nullable String isoInstant) {
        if (isoInstant == null || isoInstant.isBlank()) {
            return "";
        }
        try {
            return format(context, Instant.parse(isoInstant).toEpochMilli());
        } catch (Exception ignored) {
            return "";
        }
    }
}
