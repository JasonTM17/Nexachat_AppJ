package com.nexachat.feature.label.model;

/**
 * Tonal tint pairs for inline conversation label chips. Server label colours stay
 * saturated for swatches and identity dots, while the small inline chips inside
 * inbox rows use a soft tinted surface with a deep/lightened label-hue text at
 * least 4.8:1 contrast in both light and night schemes. Pure int math so plain
 * JVM tests verify every {@link LabelColor} and scheme.
 */
public final class LabelChipColors {

    private static final float LIGHT_BG_WHITE_RATIO = 0.86f;
    private static final float NIGHT_BG_DARK_RATIO = 0.76f;
    private static final int NIGHT_TINT_SURFACE = 0xFF211F22;
    private static final double MIN_TEXT_CONTRAST = 4.8d;

    private LabelChipColors() {}

    public static int backgroundArgb(int labelColorArgb, boolean night) {
        return night
                ? blend(labelColorArgb, NIGHT_TINT_SURFACE, NIGHT_BG_DARK_RATIO)
                : blend(labelColorArgb, 0xFFFFFFFF, LIGHT_BG_WHITE_RATIO);
    }

    public static int textArgb(int labelColorArgb, boolean night) {
        int bg = backgroundArgb(labelColorArgb, night);
        for (int step = 0; step <= 100; step++) {
            float ratio = night ? 0.55f + step * 0.0045f : 0.15f + step * 0.0085f;
            int candidate = blend(labelColorArgb, night ? 0xFFFFFFFF : 0xFF000000,
                    Math.min(1f, ratio));
            if (contrastRatio(candidate, bg) >= MIN_TEXT_CONTRAST) {
                return candidate;
            }
        }
        return blend(labelColorArgb, night ? 0xFFFFFFFF : 0xFF000000, 1f);
    }

    /** Accent dot colour for label filter chips sitting on neutral/tonal filter pills. */
    public static int accentDotArgb(int labelColorArgb, boolean night) {
        return night ? textArgb(labelColorArgb, true) : (labelColorArgb | 0xFF000000);
    }

    public static double contrastRatio(int first, int second) {
        double l1 = relativeLuminance(first);
        double l2 = relativeLuminance(second);
        return (Math.max(l1, l2) + 0.05d) / (Math.min(l1, l2) + 0.05d);
    }

    private static int blend(int first, int second, float towardsSecond) {
        float t = Math.max(0f, Math.min(1f, towardsSecond));
        float inverse = 1f - t;
        int alpha = Math.round(((first >>> 24) & 0xFF) * inverse + ((second >>> 24) & 0xFF) * t);
        int red = Math.round(((first >> 16) & 0xFF) * inverse + ((second >> 16) & 0xFF) * t);
        int green = Math.round(((first >> 8) & 0xFF) * inverse + ((second >> 8) & 0xFF) * t);
        int blue = Math.round((first & 0xFF) * inverse + (second & 0xFF) * t);
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }

    private static double relativeLuminance(int argb) {
        return 0.2126d * linearize((argb >> 16) & 0xFF)
                + 0.7152d * linearize((argb >> 8) & 0xFF)
                + 0.0722d * linearize(argb & 0xFF);
    }

    private static double linearize(int channel) {
        double srgb = channel / 255.0d;
        return srgb <= 0.04045d
                ? srgb / 12.92d
                : Math.pow((srgb + 0.055d) / 1.055d, 2.4d);
    }
}
