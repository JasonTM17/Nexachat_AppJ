package com.nexachat.core.ui.theme;

import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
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

    public static CharSequence preview(ChatColor color, String label, boolean night) {
        SpannableString preview = new SpannableString("●  " + label);
        int fill = color.getDayArgb();
        if (night) fill = androidx.core.graphics.ColorUtils.blendARGB(fill, android.graphics.Color.WHITE, .46f);
        preview.setSpan(new ForegroundColorSpan(fill), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return preview;
    }
}
