package com.nexachat.feature.feed.model;

import java.util.Locale;
/** Compact count formatting for the Shorts engagement rail (pure, locale-stable). */
public final class ShortVideoFormat {
    private ShortVideoFormat() { }

    /**
     * 0..999 stay exact; larger counts use a compact suffix (1.2K, 12K, 1.2M, 12M) so the
     * right rail never widens or wraps under a clip.
     */
    public static String compactCount(int count) {
        if (count < 0) {
            return "0";
        }
        if (count < 1_000) {
            return Integer.toString(count);
        }
        if (count < 1_000_000) {
            return thousands(count);
        }
        return millions(count);
    }

    private static String thousands(int count) {
        if (count < 9_950) {
            int tenths = count / 100;
            return tenths % 10 == 0
                    ? (tenths / 10) + "K"
                    : String.format(Locale.US, "%d.%dK", tenths / 10, tenths % 10);
        }
        long rounded = Math.round(count / 1000.0);
        return rounded >= 1000 ? "1M" : rounded + "K";
    }

    private static String millions(int count) {
        if (count < 9_950_000) {
            int tenths = count / 100_000;
            return tenths % 10 == 0
                    ? (tenths / 10) + "M"
                    : String.format(Locale.US, "%d.%dM", tenths / 10, tenths % 10);
        }
        return Math.round(count / 1_000_000.0) + "M";
    }
}
