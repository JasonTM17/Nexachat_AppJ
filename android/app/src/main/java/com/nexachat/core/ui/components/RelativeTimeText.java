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

    private RelativeTimeText() {
    }

    /** Fresh (under a minute) or slightly-ahead timestamps; invalid epochs are never fresh. */
    public static boolean isJustNow(long epochMs, long nowMs) {
        return epochMs > 0L && ChatTimeRules.isJustNow(epochMs, nowMs);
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
        return DateUtils.getRelativeTimeSpanString(epochMs, now, DateUtils.MINUTE_IN_MILLIS);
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
