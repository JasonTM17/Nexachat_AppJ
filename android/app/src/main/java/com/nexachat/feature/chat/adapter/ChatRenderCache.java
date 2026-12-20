package com.nexachat.feature.chat.adapter;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import androidx.annotation.ColorInt;
import androidx.annotation.ColorRes;
import androidx.annotation.DimenRes;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import com.nexachat.R;
import com.nexachat.core.ui.components.MessageGroupPosition;
import com.nexachat.data.ChatColor;
import com.nexachat.feature.chat.ChatBubbleColors;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-binder render cache for chat rows. Keeps resolved theme colours,
 * colour state lists, dimensions, bubble corner arrays and derived bubble
 * palettes for one (theme, resources, night mode, density, font scale)
 * bucket. Any bucket change or explicit account/theme invalidation drops the
 * entries, so a night-mode, configuration, accent or account switch never
 * reuses stale colours. Only immutable values are cached; drawables remain
 * per-row so no two rows share a mutable drawable instance.
 */
final class ChatRenderCache {

    private Resources cachedResources;
    private Resources.Theme cachedTheme;
    private int cachedUiMode = -1;
    private int cachedDensityDpi = -1;
    private float cachedFontScale = -1f;
    private float cachedDensity = 1f;
    private boolean cachedNight;
    private boolean bucketValid;

    private final TypedValue typedValue = new TypedValue();
    private final Map<Integer, Integer> themeColors = new HashMap<>();
    private final Map<Integer, Integer> colorResources = new HashMap<>();
    private final Map<Integer, ColorStateList> colorStateLists = new HashMap<>();
    private final Map<Integer, Float> dimensions = new HashMap<>();
    private final Map<Integer, Integer> dimensionPixels = new HashMap<>();
    private final Map<Integer, float[]> bubbleRadii = new HashMap<>();
    private final Map<Long, int[]> outgoingPalettes = new HashMap<>();
    private int[] peerPalette;

    /** Drops every cached value; used when the account or chat palette changes. */
    void invalidate() {
        clearBucket();
    }

    private void clearBucket() {
        bucketValid = false;
        cachedResources = null;
        cachedTheme = null;
        cachedUiMode = -1;
        cachedDensityDpi = -1;
        cachedFontScale = -1f;
        cachedDensity = 1f;
        themeColors.clear();
        colorResources.clear();
        colorStateLists.clear();
        dimensions.clear();
        dimensionPixels.clear();
        bubbleRadii.clear();
        outgoingPalettes.clear();
        peerPalette = null;
    }

    private boolean ensureBucket(@NonNull Context context) {
        Resources resources = context.getResources();
        if (resources == null) {
            bucketValid = false;
            return false;
        }
        Resources.Theme theme = context.getTheme();
        Configuration configuration = resources.getConfiguration();
        if (configuration == null) {
            bucketValid = false;
            return false;
        }
        int uiMode = configuration.uiMode;
        int densityDpi = configuration.densityDpi;
        float fontScale = configuration.fontScale;
        if (bucketValid
                && resources == cachedResources
                && theme == cachedTheme
                && uiMode == cachedUiMode
                && densityDpi == cachedDensityDpi
                && fontScale == cachedFontScale) {
            return true;
        }
        clearBucket();
        cachedResources = resources;
        cachedTheme = theme;
        cachedUiMode = uiMode;
        cachedDensityDpi = densityDpi;
        cachedFontScale = fontScale;
        cachedNight = (uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        DisplayMetrics metrics = resources.getDisplayMetrics();
        cachedDensity = metrics == null ? densityDpi / 160f : metrics.density;
        bucketValid = true;
        return true;
    }

    @ColorInt
    int colorResource(@NonNull Context context, @ColorRes int resId) {
        if (!ensureBucket(context)) {
            return ContextCompat.getColor(context, resId);
        }
        Integer cached = colorResources.get(resId);
        if (cached != null) {
            return cached;
        }
        int resolved = ContextCompat.getColor(context, resId);
        colorResources.put(resId, resolved);
        return resolved;
    }

    @ColorInt
    int themeColor(@NonNull Context context, int attr) {
        if (!ensureBucket(context)) {
            return ContextCompat.getColor(context, R.color.bubble_other);
        }
        Integer cached = themeColors.get(attr);
        if (cached != null) {
            return cached;
        }
        int resolved;
        Resources.Theme theme = context.getTheme();
        if (theme == null || !theme.resolveAttribute(attr, typedValue, true)) {
            resolved = colorResource(context, R.color.bubble_other);
        } else if (typedValue.resourceId != 0) {
            resolved = ContextCompat.getColor(context, typedValue.resourceId);
        } else {
            resolved = typedValue.data;
        }
        themeColors.put(attr, resolved);
        return resolved;
    }

    @NonNull
    ColorStateList colorStateList(int color) {
        ColorStateList cached = colorStateLists.get(color);
        if (cached != null) {
            return cached;
        }
        ColorStateList created = ColorStateList.valueOf(color);
        colorStateLists.put(color, created);
        return created;
    }

    boolean isNight(@NonNull Context context) {
        if (ensureBucket(context)) {
            return cachedNight;
        }
        return ChatBubbleColors.isNight(context);
    }

    float density(@NonNull Context context) {
        return ensureBucket(context) ? cachedDensity : defaultDensity(context);
    }

    private static float defaultDensity(@NonNull Context context) {
        Resources resources = context.getResources();
        if (resources == null) {
            return 1f;
        }
        DisplayMetrics metrics = resources.getDisplayMetrics();
        return metrics == null ? 1f : metrics.density;
    }

    float dimension(@NonNull Context context, @DimenRes int id) {
        if (!ensureBucket(context)) {
            return context.getResources().getDimension(id);
        }
        Float cached = dimensions.get(id);
        if (cached != null) {
            return cached;
        }
        float value = context.getResources().getDimension(id);
        dimensions.put(id, value);
        return value;
    }

    int dimensionPixelSize(@NonNull Context context, @DimenRes int id) {
        if (!ensureBucket(context)) {
            return context.getResources().getDimensionPixelSize(id);
        }
        Integer cached = dimensionPixels.get(id);
        if (cached != null) {
            return cached;
        }
        int value = context.getResources().getDimensionPixelSize(id);
        dimensionPixels.put(id, value);
        return value;
    }

    /**
     * Cached corner radius array for one bubble position / tail side. The
     * array is only read by listeners and copied into each row's own
     * drawable; callers must never mutate the returned array.
     */
    @NonNull
    float[] bubbleRadii(
            @NonNull Context context,
            @NonNull MessageGroupPosition position,
            boolean tailOnRight,
            @NonNull boolean[] merged,
            float radius,
            float joinRadius) {
        ensureBucket(context);
        int key = position.ordinal() * 2 + (tailOnRight ? 1 : 0);
        float[] cached = bubbleRadii.get(key);
        if (cached != null) {
            return cached;
        }
        float[] radii = new float[8];
        for (int corner = 0; corner < merged.length; corner++) {
            float cornerRadius = merged[corner] ? joinRadius : radius;
            radii[corner * 2] = cornerRadius;
            radii[corner * 2 + 1] = cornerRadius;
        }
        bubbleRadii.put(key, radii);
        return radii;
    }

    /**
     * Palette for an outgoing bubble-derived block: [container, accent, content].
     * Cached per selected {@link ChatColor} and night flag; callers only read.
     */
    @NonNull
    int[] outgoingQuotePalette(@NonNull Context context, @NonNull ChatColor color) {
        boolean night = isNight(context);
        long key = ((long) color.ordinal() << 1) | (night ? 1L : 0L);
        int[] cached = outgoingPalettes.get(key);
        if (cached != null) {
            return cached;
        }
        int bubble = ChatBubbleColors.bubbleArgb(color, night);
        int[] palette = {
                ChatBubbleColors.quoteContainerArgb(bubble, night),
                ChatBubbleColors.quoteAccentArgb(bubble, night),
                ChatBubbleColors.quoteContentArgb(bubble, night)};
        outgoingPalettes.put(key, palette);
        return palette;
    }

    /** Incoming quote/shared-card palette: [container, accent, content]. */
    @NonNull
    int[] peerPalette(@NonNull Context context) {
        ensureBucket(context);
        if (peerPalette != null) {
            return peerPalette;
        }
        peerPalette = new int[] {
                themeColor(context, com.google.android.material.R.attr.colorPrimaryContainer),
                themeColor(context, androidx.appcompat.R.attr.colorPrimary),
                themeColor(context, com.google.android.material.R.attr.colorOnPrimaryContainer)};
        return peerPalette;
    }
}
