package com.nexachat.summary.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import java.util.Locale;
public enum SummaryLanguage {
    AUTO,
    VI,
    EN;

    @JsonCreator
    public static SummaryLanguage fromJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return AUTO;
        }
        String normalized = raw.trim().replace('_', '-').toLowerCase(Locale.ROOT);
        if ("auto".equals(normalized)) {
            return AUTO;
        }
        if ("vi".equals(normalized) || normalized.startsWith("vi-")) {
            return VI;
        }
        if ("en".equals(normalized) || normalized.startsWith("en-")) {
            return EN;
        }
        throw new IllegalArgumentException("Unsupported summary language: " + raw);
    }
}
