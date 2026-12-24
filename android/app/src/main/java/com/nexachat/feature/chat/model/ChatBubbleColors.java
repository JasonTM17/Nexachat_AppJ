package com.nexachat.feature.chat.model;

import android.content.Context;
import android.content.res.Configuration;
import androidx.annotation.NonNull;
import com.nexachat.data.model.ChatColor;
/**
 * Resolves the outgoing-bubble surfaces from the selected {@link ChatColor} and
 * the live night mode. {@link #bubbleArgb(ChatColor, boolean)} stays the solid
 * base fill (also kept for back-compat); the outgoing surface renders the
 * two-stop {@link #bubbleGradientArgb(ChatColor, boolean)} derived from it, with
 * a lighter top-start stop capped so every stop keeps the outgoing text above
 * 4.5:1, and a deeper end stop. The embedded reply quote derives its container,
 * accent and text tones from the base fill so the quote stays in the same color
 * family while keeping WCAG contrast — light schemes tint the block toward
 * white, dark schemes lift it slightly off the bubble.
 */
public final class ChatBubbleColors {

    /** Upper bound for how far the top-start stop lifts the base fill. */
    private static final float GRADIENT_START_MAX_LIGHTEN = 0.18f;
    private static final float GRADIENT_START_MAX_LIGHTEN_NIGHT = 0.14f;
    /** End-stop depth toward black. */
    private static final float GRADIENT_END_DARKEN = 0.18f;
    private static final float GRADIENT_END_DARKEN_NIGHT = 0.16f;
    /** Contrast the lighter stop must keep against the outgoing text token. */
    private static final double GRADIENT_STOP_MIN_CONTRAST = 4.6d;
    /**
     * Relative luminance of {@code chat_bubble_outgoing_text} day (#FFFFFCFF)
     * and night (#FFF6DFF0); gradient tests also check the XML tokens directly.
     */
    private static final double OUTGOING_TEXT_LUMINANCE_DAY = 0.981d;
    private static final double OUTGOING_TEXT_LUMINANCE_NIGHT = 0.7866d;

    private ChatBubbleColors() {}

    /** Solid base bubble fill for the selected color in the given scheme. */
    public static int bubbleArgb(@NonNull ChatColor color, boolean night) {
        return color.bubbleArgb(night);
    }

    /** Lighter top-start gradient stop derived from the selected bubble color. */
    public static int bubbleGradientStartArgb(@NonNull ChatColor color, boolean night) {
        int base = color.bubbleArgb(night);
        double textLuminance = night ? OUTGOING_TEXT_LUMINANCE_NIGHT : OUTGOING_TEXT_LUMINANCE_DAY;
        double maxBubbleLuminance = (textLuminance + 0.05d) / GRADIENT_STOP_MIN_CONTRAST - 0.05d;
        if (relativeLuminance(base) >= maxBubbleLuminance) {
            return base;
        }
        float cap = night ? GRADIENT_START_MAX_LIGHTEN_NIGHT : GRADIENT_START_MAX_LIGHTEN;
        int atCap = blend(base, 0xFFFFFFFF, cap);
        if (relativeLuminance(atCap) <= maxBubbleLuminance) {
            return atCap;
        }
        float low = 0f;
        float high = cap;
        int resolved = base;
        for (int step = 0; step < 10; step++) {
            float mid = (low + high) * 0.5f;
            int candidate = blend(base, 0xFFFFFFFF, mid);
            if (relativeLuminance(candidate) <= maxBubbleLuminance) {
                resolved = candidate;
                low = mid;
            } else {
                high = mid;
            }
        }
        return resolved;
    }

    /** Deeper bottom-end gradient stop derived from the selected bubble color. */
    public static int bubbleGradientEndArgb(@NonNull ChatColor color, boolean night) {
        float darken = night ? GRADIENT_END_DARKEN_NIGHT : GRADIENT_END_DARKEN;
        return blend(color.bubbleArgb(night), 0xFF000000, darken);
    }

    /** Two-stop outgoing gradient: {@code [lighter top-start, deeper bottom-end]}. */
    public static int[] bubbleGradientArgb(@NonNull ChatColor color, boolean night) {
        return new int[] {
                bubbleGradientStartArgb(color, night),
                bubbleGradientEndArgb(color, night)
        };
    }

    /** Fill of the reply-quote block inside an outgoing bubble. */
    public static int quoteContainerArgb(int bubbleArgb, boolean night) {
        return blend(bubbleArgb, 0xFFFFFFFF, night ? 0.08f : 0.85f);
    }

    /** Accent bar color of the reply-quote block inside an outgoing bubble. */
    public static int quoteAccentArgb(int bubbleArgb, boolean night) {
        return night
                ? blend(bubbleArgb, 0xFFFFFFFF, 0.68f)
                : blend(bubbleArgb, 0xFF000000, 0.10f);
    }

    /** Text color inside the reply-quote block on an outgoing bubble. */
    public static int quoteContentArgb(int bubbleArgb, boolean night) {
        return night
                ? blend(bubbleArgb, 0xFFFFFFFF, 0.92f)
                : blend(bubbleArgb, 0xFF000000, 0.30f);
    }

    /** Whether the context currently renders the dark scheme. */
    public static boolean isNight(@NonNull Context context) {
        return (context.getResources().getConfiguration().uiMode
                & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Relative luminance of the opaque sRGB channels of {@code argb}. */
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

    /** ARGB lerp kept in raw int math so unit tests exercise the same code. */
    private static int blend(int first, int second, float towardsSecond) {
        float inverse = 1f - towardsSecond;
        int alpha = Math.round(((first >>> 24) & 0xFF) * inverse + ((second >>> 24) & 0xFF) * towardsSecond);
        int red = Math.round(((first >> 16) & 0xFF) * inverse + ((second >> 16) & 0xFF) * towardsSecond);
        int green = Math.round(((first >> 8) & 0xFF) * inverse + ((second >> 8) & 0xFF) * towardsSecond);
        int blue = Math.round((first & 0xFF) * inverse + (second & 0xFF) * towardsSecond);
        return (alpha << 24) | (red << 16) | (green << 8) | blue;
    }
}
