package com.nexachat.core.common;

import androidx.annotation.Nullable;
import java.util.Locale;
/**
 * A selectable per-app language. {@link #getTag()} is the BCP-47 value sent to
 * the platform; an empty tag means follow the system.
 */
public enum LanguageOption {
    SYSTEM(""),
    VIETNAMESE("vi"),
    ENGLISH("en"),
    JAPANESE("ja"),
    KOREAN("ko"),
    CHINESE("zh-CN"),
    SPANISH("es");

    private final String tag;

    LanguageOption(String tag) {
        this.tag = tag;
    }

    public String getTag() {
        return tag;
    }

    /** Maps a stored or system tag back to an option; unknown or blank becomes {@link #SYSTEM}. */
    public static LanguageOption fromTag(@Nullable String tag) {
        if (tag == null || tag.isBlank()) {
            return SYSTEM;
        }
        String normalized = tag.trim().replace('_', '-').toLowerCase(Locale.ROOT);
        for (LanguageOption option : values()) {
            if (!option.tag.isEmpty() && option.tag.toLowerCase(Locale.ROOT).equals(normalized)) {
                return option;
            }
        }
        int dash = normalized.indexOf('-');
        String primary = dash > 0 ? normalized.substring(0, dash) : normalized;
        return switch (primary) {
            case "vi" -> VIETNAMESE;
            case "en" -> ENGLISH;
            case "ja" -> JAPANESE;
            case "ko" -> KOREAN;
            case "zh" -> normalized.equals("zh")
                    || normalized.startsWith("zh-cn")
                    || normalized.startsWith("zh-sg")
                    || normalized.startsWith("zh-hans")
                    ? CHINESE
                    : SYSTEM;
            case "es" -> SPANISH;
            default -> SYSTEM;
        };
    }
}
