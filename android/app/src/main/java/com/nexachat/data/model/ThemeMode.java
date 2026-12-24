package com.nexachat.data.model;

import androidx.annotation.Nullable;
/** App-wide appearance. SYSTEM follows the device; LIGHT/DARK pin one scheme. */
public enum ThemeMode {
    SYSTEM,
    LIGHT,
    DARK;

    public static final ThemeMode DEFAULT = LIGHT;

    /** Only an explicit SYSTEM choice follows the device. */
    public static ThemeMode fromName(@Nullable String value) {
        if (value == null) {
            return DEFAULT;
        }
        for (ThemeMode mode : values()) {
            if (mode.name().equals(value)) {
                return mode;
            }
        }
        return DEFAULT;
    }
}
