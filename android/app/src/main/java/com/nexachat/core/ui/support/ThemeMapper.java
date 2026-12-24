package com.nexachat.core.ui.support;

import androidx.appcompat.app.AppCompatDelegate;
import com.nexachat.data.model.ThemeMode;
/**
 * Pure presentation logic for Theme mode mapping (F6, D4).
 * Written in Java per the project owner language rule.
 */
public final class ThemeMapper {

    private ThemeMapper() {}

    public static int nightMode(ThemeMode mode) {
        if (mode == ThemeMode.SYSTEM) return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        return mode == ThemeMode.DARK ? AppCompatDelegate.MODE_NIGHT_YES : AppCompatDelegate.MODE_NIGHT_NO;
    }

    /**
     * Resolves whether dark theme should be rendered given the current [ThemeMode]
     * and the platform system dark theme state.
     */
    public static boolean resolveIsDarkTheme(ThemeMode themeMode, boolean isSystemInDarkTheme) {
        if (themeMode == null || themeMode == ThemeMode.SYSTEM) {
            return isSystemInDarkTheme;
        }
        return themeMode == ThemeMode.DARK;
    }

    /**
     * Resolves whether the system bars (status & navigation bar) should use dark/light icons (D4).
     * When dark theme is active, icons must be light (isAppearanceLight = false).
     * When light theme is active, icons must be dark (isAppearanceLight = true).
     */
    public static boolean resolveAppearanceLightBars(ThemeMode themeMode, boolean isSystemInDarkTheme) {
        return !resolveIsDarkTheme(themeMode, isSystemInDarkTheme);
    }

    /**
     * The pure-black overlay applies only while the effective theme is dark;
     * a disabled preference or a light effective theme keeps the regular palette.
     */
    public static boolean shouldApplyAmoledBlack(
            boolean amoledEnabled, ThemeMode themeMode, boolean isSystemInDarkTheme) {
        return amoledEnabled && resolveIsDarkTheme(themeMode, isSystemInDarkTheme);
    }

    /**
     * Maps [ThemeMode] to its localized display label.
     */
    public static String resolveThemeLabel(
            ThemeMode themeMode,
            String systemLabel,
            String lightLabel,
            String darkLabel
    ) {
        if (themeMode == null) {
            return systemLabel;
        }
        switch (themeMode) {
            case LIGHT:
                return lightLabel;
            case DARK:
                return darkLabel;
            case SYSTEM:
            default:
                return systemLabel;
        }
    }
}
