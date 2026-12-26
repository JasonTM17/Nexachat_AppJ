package com.nexachat.core.ui.theme;

import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import androidx.annotation.ColorRes;
import androidx.annotation.StringRes;
import com.nexachat.R;
import com.nexachat.data.model.ChatColor;
/** Independent app accent and bubble choices share the same named swatches. */
public final class AppPalette {
    private AppPalette() {}

    public static void apply(Context context, ChatColor color) {
        int overlay = switch (color) {
            case PLUM -> 0;
            case INDIGO -> R.style.ThemeOverlay_NexaChat_Accent_Indigo;
            case BLUE -> R.style.ThemeOverlay_NexaChat_Accent_Blue;
            case TEAL -> R.style.ThemeOverlay_NexaChat_Accent_Teal;
            case GREEN -> R.style.ThemeOverlay_NexaChat_Accent_Green;
            case AMBER -> R.style.ThemeOverlay_NexaChat_Accent_Amber;
            case ROSE -> R.style.ThemeOverlay_NexaChat_Accent_Rose;
            case SLATE -> R.style.ThemeOverlay_NexaChat_Accent_Slate;
        };
        if (overlay != 0) context.getTheme().applyStyle(overlay, true);
    }

    @StringRes
    public static int label(ChatColor color) {
        return switch (color) {
            case PLUM -> R.string.chat_color_plum;
            case INDIGO -> R.string.chat_color_indigo;
            case BLUE -> R.string.chat_color_blue;
            case TEAL -> R.string.chat_color_teal;
            case GREEN -> R.string.chat_color_green;
            case AMBER -> R.string.chat_color_amber;
            case ROSE -> R.string.chat_color_rose;
            case SLATE -> R.string.chat_color_slate;
        };
    }

    /**
     * Day/night accent fill for the app-color and chat-color swatch grids. Resolves
     * to the same palette the selected overlay applies to {@code colorPrimary}: deep
     * accents in light, pastel variants in dark (values-night/colors_app_accent.xml
     * and values-night/colors_nexachat.xml for Plum). Chat bubbles themselves keep
     * the true {@link ChatColor} bubble fill; only the picker circle uses this
     * night-tinted variant so every swatch stays >= 3:1 on the card.
     */
    @ColorRes
    public static int swatchColorRes(ChatColor color) {
        return switch (color) {
            case PLUM -> R.color.brand_indigo;
            case INDIGO -> R.color.accent_indigo_primary;
            case BLUE -> R.color.accent_blue_primary;
            case TEAL -> R.color.accent_teal_primary;
            case GREEN -> R.color.accent_green_primary;
            case AMBER -> R.color.accent_amber_primary;
            case ROSE -> R.color.accent_rose_primary;
            case SLATE -> R.color.accent_slate_primary;
        };
    }

    /**
     * Ink paired with {@link #swatchColorRes} for the selected check mark on both
     * swatch grids: white on the deep day accents, dark ink (#11151b) on the pastel
     * night accents so the glyph keeps at least 4.5:1 contrast in both schemes.
     */
    @ColorRes
    public static int swatchOnColorRes() {
        return R.color.accent_on_primary;
    }

    public static CharSequence preview(ChatColor color, String label, boolean night) {
        SpannableString preview = new SpannableString("●  " + label);
        int fill = color.getDayArgb();
        if (night) fill = androidx.core.graphics.ColorUtils.blendARGB(fill, android.graphics.Color.WHITE, .46f);
        preview.setSpan(new ForegroundColorSpan(fill), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return preview;
    }
}
