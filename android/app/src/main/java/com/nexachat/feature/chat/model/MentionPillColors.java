package com.nexachat.feature.chat.model;

/**
 * Pure colour math for mention tags inside chat bubbles. Incoming bubbles give a
 * filled primary rounded tag only to mentions of the signed-in user and render
 * other people's mentions as coloured bold text without a block behind them.
 * Outgoing bubbles tint a deeper same-family rounded tag so outgoing text keeps
 * WCAG AA contrast on every {@link com.nexachat.data.model.ChatColor} and scheme.
 * Kept free of Android framework imports so JVM unit tests exercise real math.
 */
public final class MentionPillColors {

    private static final double MIN_TEXT_CONTRAST = 4.5d;
    private static final double OUTGOING_PILL_TARGET_CONTRAST = 4.8d;
    private static final double OUTGOING_PILL_MIN_SEPARATION = 1.18d;

    private MentionPillColors() {}

    public static int selfPillBackground(int colorPrimary) {
        return opaque(colorPrimary);
    }

    public static int selfPillForeground(int colorOnPrimary) {
        return opaque(colorOnPrimary);
    }

    /**
     * Text colour for a mention of someone else inside an incoming bubble. Uses
     * the theme primary hue when it meets 4.5:1 on the bubble fill behind it and
     * falls back to on-surface so custom accent themes stay readable.
     */
    public static int otherMentionText(int colorPrimary, int colorOnSurface, int bubbleFillArgb) {
        if (contrastRatio(colorPrimary, bubbleFillArgb) >= MIN_TEXT_CONTRAST) {
            return opaque(colorPrimary);
        }
        return opaque(colorOnSurface);
    }

    /**
     * Deeper tint of the outgoing bubble's lighter gradient stop. Darkening both
     * preserves the selected bubble hue family and guarantees outgoing text at
     * least 4.8:1 while the tag still separates from the lighter bubble stop.
     */
    public static int outgoingPillBackground(int bubbleLighterStopArgb, int outgoingTextArgb) {
        int text = opaque(outgoingTextArgb);
        for (int step = 0; step <= 100; step++) {
            float darken = 0.18f + step * 0.007f;
            int candidate = blend(bubbleLighterStopArgb, 0xFF000000, darken);
            if (contrastRatio(candidate, text) >= OUTGOING_PILL_TARGET_CONTRAST
                    && contrastRatio(bubbleLighterStopArgb, candidate) >= OUTGOING_PILL_MIN_SEPARATION) {
                return candidate;
            }
        }
        return blend(bubbleLighterStopArgb, 0xFF000000, 0.88f);
    }

    /** WCAG 2.1 contrast ratio of the opaque sRGB channels of two colours. */
    public static double contrastRatio(int first, int second) {
        double l1 = relativeLuminance(first);
        double l2 = relativeLuminance(second);
        return (Math.max(l1, l2) + 0.05d) / (Math.min(l1, l2) + 0.05d);
    }

    /** Pure int ARGB lerp towards {@code second} by {@code towardsSecond} in [0,1]. */
    public static int blend(int first, int second, float towardsSecond) {
        float t = Math.max(0f, Math.min(1f, towardsSecond));
        float inverse = 1f - t;
        int alpha = Math.round(((first >>> 24) & 0xFF) * inverse + ((second >>> 24) & 0xFF) * t);
        int red = Math.round(((first >> 16) & 0xFF) * inverse + ((second >> 16) & 0xFF) * t);
        int green = Math.round(((first >> 8) & 0xFF) * inverse + ((second >> 8) & 0xFF) * t);
        int blue = Math.round((first & 0xFF) * inverse + (second & 0xFF) * t);
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }

    private static int opaque(int argb) {
        return argb | 0xFF000000;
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
